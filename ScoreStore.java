package com.solfege.master;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.json.JSONObject;

/**
 * Sauvegarde hors ligne des partitions importées dans le dossier « solfège kouame » du téléphone.
 *
 * - Copie de travail (toujours lue par l'appli, aucune permission) : Android/data/.../files/solfège kouame.
 * - Copie visible dans l'explorateur de fichiers : Documents/solfège kouame (Android 10 et plus).
 * Chaque partition = une image « nom.jpg » (si importée depuis une image) + un fichier « nom.json »
 * (voix, tonalité, tempo, armure, clés…).
 */
public final class ScoreStore {
    private ScoreStore() {}

    public static final String FOLDER = "solfège kouame";

    private static File dir(Context c) {
        File base = c.getExternalFilesDir(null);
        if (base == null) base = c.getFilesDir();
        File d = new File(base, FOLDER);
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    public static String sanitize(String s) {
        if (s == null) return "";
        String t = s.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", " ").replaceAll("\\s+", " ").trim();
        if (t.length() > 60) t = t.substring(0, 60).trim();
        return t;
    }

    /** Nom libre (sans .json) à partir d'un nom souhaité : ajoute « (2) », « (3) »… si besoin. */
    public static String uniqueName(Context c, String wanted) {
        String base = sanitize(wanted);
        if (base.isEmpty()) base = "Partition";
        File d = dir(c);
        String name = base;
        int n = 2;
        while (new File(d, name + ".json").exists()) name = base + " (" + (n++) + ")";
        return name;
    }

    /** Enregistre (ou met à jour) une partition. {@code jpeg} et {@code publicCopy} servent à la création. */
    public static void save(Context c, String name, byte[] jpeg, JSONObject meta, boolean publicCopy) throws IOException {
        File d = dir(c);
        byte[] json = meta.toString().getBytes(StandardCharsets.UTF_8);
        if (jpeg != null) write(new File(d, name + ".jpg"), jpeg);
        write(new File(d, name + ".json"), json);
        if (publicCopy) {
            try {
                if (jpeg != null) mirror(c, name + ".jpg", "image/jpeg", jpeg);
                mirror(c, name + ".json", "application/json", json);
            } catch (Throwable ignored) {
                // la copie visible est un plus : la copie de travail suffit pour relire hors ligne
            }
        }
    }

    public static List<String> list(Context c) {
        File[] fs = dir(c).listFiles((dd, n) -> n.endsWith(".json"));
        List<String> out = new ArrayList<>();
        if (fs == null) return out;
        Arrays.sort(fs, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        for (File f : fs) out.add(f.getName().substring(0, f.getName().length() - 5));
        return out;
    }

    public static JSONObject loadMeta(Context c, String name) throws Exception {
        return new JSONObject(new String(read(new File(dir(c), name + ".json")), StandardCharsets.UTF_8));
    }

    /** Fichier image de la partition, ou null si elle a été saisie sans image. */
    public static File image(Context c, String name) {
        File f = new File(dir(c), name + ".jpg");
        return f.exists() ? f : null;
    }

    public static void delete(Context c, String name) {
        File d = dir(c);
        //noinspection ResultOfMethodCallIgnored
        new File(d, name + ".json").delete();
        //noinspection ResultOfMethodCallIgnored
        new File(d, name + ".jpg").delete();
    }

    private static void write(File f, byte[] data) throws IOException {
        try (FileOutputStream o = new FileOutputStream(f)) {
            o.write(data);
        }
    }

    private static byte[] read(File f) throws IOException {
        try (FileInputStream in = new FileInputStream(f); ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        }
    }

    /** Copie visible dans Documents/solfège kouame (Android 10+, sans permission). */
    private static void mirror(Context c, String fileName, String mime, byte[] data) throws IOException {
        if (Build.VERSION.SDK_INT < 29) return;
        ContentResolver r = c.getContentResolver();
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
        v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, "Documents/" + FOLDER);
        Uri u = r.insert(MediaStore.Files.getContentUri("external"), v);
        if (u == null) return;
        try (OutputStream o = r.openOutputStream(u)) {
            if (o != null) o.write(data);
        }
    }
}
