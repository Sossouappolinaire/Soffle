package com.solfege.master;

import android.content.Intent;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.widget.TextView;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Onglet Paramètres : import du fichier licence « clicence.kop » et vérification de la clé. */
public class SettingsController {
    private final AppCompatActivity act;
    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ActivityResultLauncher<String[]> picker;
    private final TextView tvStatus, btnCheck, btnRemove;
    private Runnable onChange = () -> { };

    public SettingsController(AppCompatActivity act) {
        this.act = act;
        picker = act.registerForActivityResult(new ActivityResultContracts.OpenDocument() {
            @Override
            public Intent createIntent(Context context, String[] input) {
                Intent i = super.createIntent(context, input);
                // demande aussi le droit d'écriture pour pouvoir supprimer le fichier après activation
                i.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                return i;
            }
        }, this::onPicked);
        tvStatus = act.findViewById(R.id.tvLicenceStatus);
        btnCheck = act.findViewById(R.id.btnLicenceCheck);
        btnRemove = act.findViewById(R.id.btnLicenceRemove);
        act.findViewById(R.id.btnLicenceImport).setOnClickListener(v -> picker.launch(new String[]{"*/*"}));
        btnCheck.setOnClickListener(v -> recheck());
        btnRemove.setOnClickListener(v -> {
            LicenseManager.clear(act);
            boolean gone = AppFolder.deleteLicence(act);
            show("Licence retirée de cet appareil" + (gone ? " et supprimée du dossier SolfegeMaster/licence." : "."), false);
            onChange.run();
        });
        refresh();
    }

    public void setOnChange(Runnable r) { onChange = r; }

    /**
     * Dossier SolfegeMaster accessible : s'il contient une licence et que l'application n'en a pas
     * (réinstallation), elle est importée toute seule ; sinon la licence actuelle y est sauvegardée.
     */
    public void autoRestore() {
        if (!AppFolder.hasAccess(act)) return;
        if (LicenseManager.hasKey(act)) {
            AppFolder.syncLicence(act);
            return;
        }
        final byte[] data = AppFolder.readLicence(act);
        if (data == null) return;
        show("📁 Licence trouvée dans SolfegeMaster/licence : activation automatique…", false);
        exec.submit(() -> {
            try {
                final LicenseManager.Licence l = LicenseManager.parse(data);
                final LicenseManager.Check c = LicenseManager.verify(l.key, l.model);
                final LicenseManager.Check vc = l.voiceKey.isEmpty() || !(c.ok || c.network)
                        ? null : LicenseManager.verifyVoice(l.voiceKey);
                ui.post(() -> {
                    if (c.ok || c.network) {
                        LicenseManager.save(act, l);
                        LicenseManager.setOk(act, c.ok);
                        if (!l.voiceKey.isEmpty()) {
                            LicenseManager.saveVoice(act, l);
                            if (vc == null || !vc.ok) LicenseManager.setVoiceOk(act, false);
                        }
                        refresh();
                        tvStatus.append(c.ok ? "\n📁 Licence restaurée automatiquement depuis le dossier SolfegeMaster."
                                : "\n⚠️ Licence restaurée, mais non vérifiée (pas de connexion) : touchez « Vérifier la licence ».");
                        onChange.run();
                    } else {
                        show("❌ La licence du dossier SolfegeMaster n'est plus valable : " + c.message, false);
                    }
                });
            } catch (Exception e) {
                ui.post(() -> show("❌ Licence du dossier SolfegeMaster illisible : " + e.getMessage(), false));
            }
        });
    }

    public void release() { exec.shutdownNow(); }

    /** Met l'affichage à jour selon l'état enregistré. */
    public void refresh() {
        if (LicenseManager.isActive(act)) {
            show("Licence IA activée ✅✅" + voiceLine(), true);
        } else if (LicenseManager.hasKey(act)) {
            show("⚠️ Une clé est enregistrée mais n'est pas vérifiée. Touchez « Vérifier la licence »." + voiceLine(), false);
        } else {
            show("Aucune licence. Touchez « Importer la licence » et choisissez le fichier clicence.kop.", false);
        }
        boolean has = LicenseManager.hasKey(act);
        btnCheck.setVisibility(has ? android.view.View.VISIBLE : android.view.View.GONE);
        btnRemove.setVisibility(has ? android.view.View.VISIBLE : android.view.View.GONE);
    }

    private String voiceLine() {
        if (LicenseManager.isVoiceActive(act)) return "\nVoix humaine (chant) activée ✅✅";
        if (LicenseManager.hasVoiceKey(act)) return "\n⚠️ Clé voix enregistrée mais non vérifiée.";
        return "\nVoix humaine : aucune clé voix dans la licence (voix synthétique utilisée).";
    }

    private void show(String s, boolean good) {
        tvStatus.setText(s);
        tvStatus.setTextColor(good ? act.getResources().getColor(R.color.success_green)
                : act.getResources().getColor(R.color.text_dark));
    }

    private void onPicked(Uri uri) {
        if (uri == null) return;
        String name = displayName(uri);
        if (name != null && !name.toLowerCase().endsWith(".kop")) {
            show("❌ Fichier « " + name + " » refusé : choisissez le fichier clicence.kop.", false);
            return;
        }
        final byte[] data;
        try {
            data = readLimited(uri);
        } catch (Exception e) {
            show("❌ Impossible de lire le fichier : " + e.getMessage(), false);
            return;
        }
        show("Vérification de la licence (clé et quota)…", false);
        exec.submit(() -> {
            try {
                LicenseManager.Licence l = LicenseManager.parse(data);
                LicenseManager.Check c = LicenseManager.verify(l.key, l.model);
                final LicenseManager.Check vc = !c.ok || l.voiceKey.isEmpty() ? null : LicenseManager.verifyVoice(l.voiceKey);
                ui.post(() -> {
                    if (c.ok) {
                        LicenseManager.save(act, l);
                        if (vc != null && vc.ok) LicenseManager.saveVoice(act, l);
                        boolean deleted = deleteFile(uri);
                        refresh();
                        if (vc != null && !vc.ok)
                            tvStatus.append("\n❌ Clé voix non activée : " + vc.message);
                        tvStatus.append(deleted
                                ? "\n🗑 Le fichier d'origine a été supprimé."
                                : "\n⚠️ Le fichier d'origine n'a pas pu être supprimé automatiquement : supprimez-le vous-même si vous le souhaitez.");
                        tvStatus.append(AppFolder.syncLicence(act)
                                ? "\n📁 Licence sauvegardée dans SolfegeMaster/licence : elle sera réimportée toute seule si vous réinstallez l'application."
                                : "\n⚠️ Licence non sauvegardée dans le dossier SolfegeMaster : autorisez l'accès aux fichiers (réouvrez l'application).");
                        onChange.run();
                    } else {
                        show("❌ Licence non activée : " + c.message, false);
                    }
                });
            } catch (Exception e) {
                ui.post(() -> show("❌ Fichier licence invalide : " + e.getMessage(), false));
            }
        });
    }

    private void recheck() {
        final String key = LicenseManager.key(act), model = LicenseManager.model(act);
        final String vkey = LicenseManager.voiceKey(act);
        show("Vérification de la licence (clé et quota)…", false);
        exec.submit(() -> {
            LicenseManager.Check c = LicenseManager.verify(key, model);
            final LicenseManager.Check vc = vkey.isEmpty() ? null : LicenseManager.verifyVoice(vkey);
            ui.post(() -> {
                if (vc != null) {
                    if (vc.ok) LicenseManager.setVoiceOk(act, true);
                    else if (!vc.network) LicenseManager.setVoiceOk(act, false);
                }
                if (c.ok) {
                    LicenseManager.setOk(act, true);
                    refresh();
                    if (vc != null && !vc.ok) tvStatus.append("\n❌ Clé voix : " + vc.message);
                } else if (c.network) {
                    show("⚠️ Vérification impossible : " + c.message, false);
                } else {
                    LicenseManager.setOk(act, false);
                    show("❌ Licence non valide : " + c.message, false);
                    btnCheck.setVisibility(android.view.View.VISIBLE);
                }
                onChange.run();
            });
        });
    }

    private boolean deleteFile(Uri uri) {
        try {
            if (DocumentsContract.deleteDocument(act.getContentResolver(), uri)) return true;
        } catch (Exception ignored) { }
        try {
            return act.getContentResolver().delete(uri, null, null) > 0;
        } catch (Exception ignored) { }
        return false;
    }

    private String displayName(Uri uri) {
        try (Cursor c = act.getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (i >= 0) return c.getString(i);
            }
        } catch (Exception ignored) { }
        return null;
    }

    private byte[] readLimited(Uri uri) throws Exception {
        try (InputStream is = act.getContentResolver().openInputStream(uri)) {
            if (is == null) throw new Exception("fichier inaccessible");
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n, total = 0;
            while ((n = is.read(buf)) > 0) {
                total += n;
                if (total > 16 * 1024) throw new Exception("fichier trop volumineux pour une licence");
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        }
    }
}
