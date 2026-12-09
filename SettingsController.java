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
    private final TextView tvGVoice, btnGVoiceDownload, btnGVoiceRemove;
    private boolean gvBusy = false;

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
            show("Licence retirée de cet appareil.", false);
            onChange.run();
        });
        tvGVoice = act.findViewById(R.id.tvGoogleVoiceStatus);
        btnGVoiceDownload = act.findViewById(R.id.btnGoogleVoiceDownload);
        btnGVoiceRemove = act.findViewById(R.id.btnGoogleVoiceRemove);
        btnGVoiceDownload.setOnClickListener(v -> downloadGoogleVoice());
        btnGVoiceRemove.setOnClickListener(v -> {
            if (gvBusy) return;
            GoogleVoice.remove(act);
            final Context app = act.getApplicationContext();
            exec.submit(() -> { SampleVoice.reload(app); ui.post(this::refreshGoogleVoice); });
        });
        refresh();
        refreshGoogleVoice();
    }

    private void refreshGoogleVoice() {
        boolean has = GoogleVoice.isInstalled(act);
        tvGVoice.setTextColor(act.getResources().getColor(has ? R.color.success_green : R.color.text_dark));
        tvGVoice.setText(has
                ? "Voix Google installée ✅ (lecture hors ligne)"
                : "Voix Google : pas encore téléchargée.");
        btnGVoiceRemove.setVisibility(has ? android.view.View.VISIBLE : android.view.View.GONE);
    }

    private void downloadGoogleVoice() {
        if (gvBusy) return;
        gvBusy = true;
        tvGVoice.setTextColor(act.getResources().getColor(R.color.text_dark));
        tvGVoice.setText("Envoi du solfège à Google…");
        final Context app = act.getApplicationContext();
        exec.submit(() -> {
            try {
                GoogleVoice.downloadAll(app, msg -> ui.post(() -> tvGVoice.setText(msg)));
                SampleVoice.reload(app);
                ui.post(() -> {
                    gvBusy = false;
                    refreshGoogleVoice();
                    if (!SampleVoice.available()) {
                        tvGVoice.setTextColor(Color.parseColor("#D64545"));
                        tvGVoice.setText("⚠️ Les syllabes ont été reçues mais n'ont pas pu être analysées. Réessayez.");
                    }
                });
            } catch (Throwable e) {
                ui.post(() -> {
                    gvBusy = false;
                    refreshGoogleVoice();
                    tvGVoice.setTextColor(Color.parseColor("#D64545"));
                    tvGVoice.setText("❌ Voix Google : " + e.getMessage());
                });
            }
        });
    }

    public void setOnChange(Runnable r) { onChange = r; }

    public void release() { exec.shutdownNow(); }

    /** Met l'affichage à jour selon l'état enregistré. */
    public void refresh() {
        if (LicenseManager.isActive(act)) {
            show("Licence activée ✅✅", true);
        } else if (LicenseManager.hasKey(act)) {
            show("⚠️ Une clé est enregistrée mais n'est pas vérifiée. Touchez « Vérifier la licence ».", false);
        } else {
            show("Aucune licence. Touchez « Importer la licence » et choisissez le fichier clicence.kop.", false);
        }
        boolean has = LicenseManager.hasKey(act);
        btnCheck.setVisibility(has ? android.view.View.VISIBLE : android.view.View.GONE);
        btnRemove.setVisibility(has ? android.view.View.VISIBLE : android.view.View.GONE);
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
                ui.post(() -> {
                    if (c.ok) {
                        LicenseManager.save(act, l);
                        boolean deleted = deleteFile(uri);
                        refresh();
                        tvStatus.append(deleted
                                ? "\n🗑 Le fichier clicence.kop a été supprimé du téléphone. La clé est gardée uniquement dans l'application."
                                : "\n⚠️ La clé est bien gardée dans l'application, mais le fichier n'a pas pu être supprimé automatiquement : supprimez-le vous-même (Fichiers → Téléchargements, ou l'appli où vous l'avez reçu) et videz la corbeille.");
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
        show("Vérification de la licence (clé et quota)…", false);
        exec.submit(() -> {
            LicenseManager.Check c = LicenseManager.verify(key, model);
            ui.post(() -> {
                if (c.ok) {
                    LicenseManager.setOk(act, true);
                    refresh();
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
