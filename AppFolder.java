package com.solfege.master;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.Settings;
import android.util.Base64;
import androidx.appcompat.app.AlertDialog;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import org.json.JSONObject;

/**
 * Dossier « SolfegeMaster » à la racine du téléphone, créé automatiquement :
 *   SolfegeMaster/licence/clicence.kop   la licence (réimportée toute seule après une réinstallation)
 *   SolfegeMaster/solfak/                les chants enregistrés
 * Ces fichiers restent sur le téléphone quand on désinstalle l'application.
 * Il faut pour cela autoriser une seule fois « l'accès à tous les fichiers » (Android 11 et plus)
 * ou le stockage (Android 10 et moins).
 */
public final class AppFolder {
    private AppFolder() {}

    public static final String ROOT = "SolfegeMaster";
    public static final String LICENCE_DIR = "licence";
    public static final String SAVES_DIR = "solfak";
    public static final String LICENCE_FILE = "clicence.kop";
    private static boolean asked = false;

    public static File root() { return new File(Environment.getExternalStorageDirectory(), ROOT); }
    public static File licenceDir() { return new File(root(), LICENCE_DIR); }
    public static File savesDir() { return new File(root(), SAVES_DIR); }
    public static File licenceFile() { return new File(licenceDir(), LICENCE_FILE); }

    public static boolean hasAccess(Context c) {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        return c.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    /** Ouvre l'écran Android où l'on autorise l'accès aux fichiers. */
    public static void requestAccess(Activity a) {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                a.startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + a.getPackageName())));
            } catch (Exception e) {
                try { a.startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)); }
                catch (Exception ignored) { }
            }
        } else {
            a.requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE,
                    Manifest.permission.READ_EXTERNAL_STORAGE}, 77);
        }
    }

    /** Crée SolfegeMaster/licence et SolfegeMaster/solfak ; vrai si les dossiers existent. */
    public static boolean ensureDirs() {
        try {
            licenceDir().mkdirs();
            savesDir().mkdirs();
            return licenceDir().isDirectory() && savesDir().isDirectory();
        } catch (Exception e) {
            return false;
        }
    }

    /** À l'ouverture de l'application : propose l'autorisation (une fois par lancement) ou crée les dossiers. */
    public static void onResume(final Activity a) {
        if (hasAccess(a)) { ensureDirs(); return; }
        if (asked) return;
        asked = true;
        new AlertDialog.Builder(a)
                .setTitle("📁 Dossier SolfegeMaster")
                .setMessage("Pour créer le dossier SolfegeMaster sur votre téléphone (licence et chants enregistrés, "
                        + "conservés même si vous désinstallez l'application), autorisez l'accès aux fichiers.")
                .setPositiveButton("Autoriser", (d, w) -> requestAccess(a))
                .setNegativeButton("Plus tard", null)
                .show();
    }

    // ------------------------------------------------------------ licence

    /** Écrit la licence actuelle dans SolfegeMaster/licence/clicence.kop. Faux si impossible. */
    public static boolean syncLicence(Context c) {
        try {
            if (!hasAccess(c) || !ensureDirs()) return false;
            String key = LicenseManager.key(c);
            if (key.isEmpty()) return false;
            JSONObject o = new JSONObject()
                    .put("cle", key)
                    .put("modele", LicenseManager.model(c))
                    .put("voix_cle", LicenseManager.voiceKey(c))
                    .put("voix_femme", LicenseManager.voiceFemale(c))
                    .put("voix_homme", LicenseManager.voiceMale(c));
            byte[] data = Base64.encode(o.toString().getBytes("UTF-8"), Base64.NO_WRAP);
            try (FileOutputStream os = new FileOutputStream(licenceFile())) { os.write(data); }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Contenu du fichier licence du dossier, ou null s'il n'y en a pas. */
    public static byte[] readLicence(Context c) {
        try {
            if (!hasAccess(c)) return null;
            File f = licenceFile();
            if (!f.isFile() || f.length() == 0 || f.length() > 16 * 1024) return null;
            byte[] b = new byte[(int) f.length()];
            try (FileInputStream is = new FileInputStream(f)) {
                int off = 0, n;
                while (off < b.length && (n = is.read(b, off, b.length - off)) > 0) off += n;
            }
            return b;
        } catch (Exception e) {
            return null;
        }
    }

    public static boolean deleteLicence(Context c) {
        try {
            if (!hasAccess(c)) return false;
            File f = licenceFile();
            return !f.exists() || f.delete();
        } catch (Exception e) {
            return false;
        }
    }
}
