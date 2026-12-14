package com.solfege.master;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.UriPermission;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.json.JSONObject;

/**
 * Dossier « solfak » : chaque chant enregistré est un fichier « nom.zip » contenant
 *  - meta.json : titre, tempo, tonalité, texte des 4 voix, paroles ;
 *  - S.wav, A.wav, T.wav, B.wav : le chant déjà synthétisé de chaque voix (lisible sans Internet).
 * L'utilisateur choisit une seule fois un emplacement (Documents par exemple) ; l'appli y crée « solfak ».
 * Accès par le sélecteur de dossiers Android (aucune permission de stockage nécessaire).
 */
public final class SolfakStore {
    private SolfakStore() {}

    public static final String DIR = "solfak";
    public static final String EXT = ".zip";
    private static final String PREFS = "solfege_prefs";
    private static final String K_TREE = "solfak_tree";
    private static final String KEYS = "SATB";

    public static final class Entry {
        public String name = "";
        public Uri uri;
        public long modified, size;
    }

    public static final class Song {
        public JSONObject meta;
        public final float[][] voices = new float[4][];   // null = voix absente
    }

    // ------------------------------------------------------------ emplacement choisi

    public static Uri tree(Context c) {
        String s = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(K_TREE, "");
        return s.isEmpty() ? null : Uri.parse(s);
    }

    /** Vrai si un emplacement a été choisi et que l'application a toujours le droit d'y écrire. */
    /** Mode simple : dossier SolfegeMaster/solfak à la racine du téléphone (si l'accès aux fichiers est accordé). */
    private static boolean files(Context c) {
        return AppFolder.hasAccess(c) && AppFolder.ensureDirs();
    }

    public static boolean hasFolder(Context c) {
        if (files(c)) return true;
        Uri t = tree(c);
        if (t == null) return false;
        for (UriPermission p : c.getContentResolver().getPersistedUriPermissions()) {
            if (p.getUri().equals(t) && p.isReadPermission() && p.isWritePermission()) return true;
        }
        return false;
    }

    public static void setTree(Context c, Uri t) {
        try {
            c.getContentResolver().takePersistableUriPermission(t,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (Exception ignored) { }
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(K_TREE, t.toString()).apply();
    }

    // ------------------------------------------------------------ parcours du dossier

    private static Uri docUri(Uri tree, String docId) {
        return DocumentsContract.buildDocumentUriUsingTree(tree, docId);
    }

    /** Enfants d'un dossier : {id, nom, type, date de modification, taille}. */
    private static List<String[]> children(Context c, Uri tree, String parentId) {
        List<String[]> out = new ArrayList<>();
        Uri cu = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId);
        try (Cursor q = c.getContentResolver().query(cu, new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                DocumentsContract.Document.COLUMN_SIZE}, null, null, null)) {
            if (q != null) {
                while (q.moveToNext()) {
                    String id = q.getString(0), nm = q.getString(1), mt = q.getString(2);
                    out.add(new String[]{id == null ? "" : id, nm == null ? "" : nm, mt == null ? "" : mt,
                            String.valueOf(q.getLong(3)), String.valueOf(q.getLong(4))});
                }
            }
        }
        return out;
    }

    /** Identifiant du dossier « solfak » (créé si besoin) ; null s'il n'existe pas et create est faux. */
    private static String dirId(Context c, boolean create) throws Exception {
        Uri tree = tree(c);
        if (tree == null) throw new Exception("aucun dossier choisi");
        String rootId = DocumentsContract.getTreeDocumentId(tree);
        String last = rootId.substring(Math.max(rootId.lastIndexOf('/'), rootId.lastIndexOf(':')) + 1);
        if (DIR.equalsIgnoreCase(last)) return rootId;     // l'utilisateur a choisi directement un dossier « solfak »
        for (String[] ch : children(c, tree, rootId)) {
            if (DIR.equalsIgnoreCase(ch[1]) && DocumentsContract.Document.MIME_TYPE_DIR.equals(ch[2])) return ch[0];
        }
        if (!create) return null;
        Uri d = DocumentsContract.createDocument(c.getContentResolver(), docUri(tree, rootId),
                DocumentsContract.Document.MIME_TYPE_DIR, DIR);
        if (d == null) throw new Exception("impossible de créer le dossier « solfak » à cet endroit");
        return DocumentsContract.getDocumentId(d);
    }

    /** Liste des chants du dossier (le plus récent d'abord). À appeler hors du thread principal. */
    public static List<Entry> list(Context c) throws Exception {
        List<Entry> out = new ArrayList<>();
        if (files(c)) {
            java.io.File[] fs = AppFolder.savesDir().listFiles();
            if (fs != null) {
                for (java.io.File f : fs) {
                    if (!f.isFile() || !f.getName().toLowerCase(Locale.ROOT).endsWith(EXT)) continue;
                    Entry e = new Entry();
                    e.name = f.getName().substring(0, f.getName().length() - EXT.length());
                    e.uri = Uri.fromFile(f);
                    e.modified = f.lastModified();
                    e.size = f.length();
                    out.add(e);
                }
            }
            Collections.sort(out, (a, b) -> Long.compare(b.modified, a.modified));
            return out;
        }
        String dir = dirId(c, false);
        if (dir == null) return out;
        Uri tree = tree(c);
        for (String[] ch : children(c, tree, dir)) {
            if (!ch[1].toLowerCase(Locale.ROOT).endsWith(EXT)) continue;
            Entry e = new Entry();
            e.name = ch[1].substring(0, ch[1].length() - EXT.length());
            e.uri = docUri(tree, ch[0]);
            e.modified = Long.parseLong(ch[3]);
            e.size = Long.parseLong(ch[4]);
            out.add(e);
        }
        Collections.sort(out, (a, b) -> Long.compare(b.modified, a.modified));
        return out;
    }

    // ------------------------------------------------------------ écriture, lecture, suppression

    public static String safeName(String name) {
        String s = name == null ? "" : name.replaceAll("[\\\\/:*?\"<>|\\r\\n\\t]", "_").trim();
        if (s.length() > 60) s = s.substring(0, 60).trim();
        return s.isEmpty() ? "chant" : s;
    }

    /** Ouvre en écriture le fichier « nom.zip » du dossier solfak (remplace un chant de même nom). */
    public static OutputStream openWrite(Context c, String name) throws Exception {
        if (files(c)) {
            java.io.File f = new java.io.File(AppFolder.savesDir(), safeName(name) + EXT);
            return new java.io.FileOutputStream(f, false);
        }
        ContentResolver cr = c.getContentResolver();
        Uri tree = tree(c);
        String dir = dirId(c, true);
        String file = safeName(name) + EXT;
        for (String[] ch : children(c, tree, dir)) {
            if (file.equalsIgnoreCase(ch[1])) {
                try { DocumentsContract.deleteDocument(cr, docUri(tree, ch[0])); } catch (Exception ignored) { }
            }
        }
        Uri f = DocumentsContract.createDocument(cr, docUri(tree, dir), "application/zip", file);
        if (f == null) throw new Exception("impossible de créer le fichier dans le dossier solfak");
        OutputStream os = cr.openOutputStream(f, "wt");
        if (os == null) throw new Exception("impossible d'écrire dans le dossier solfak");
        return os;
    }

    public static boolean delete(Context c, Uri doc) {
        if ("file".equals(doc.getScheme())) {
            try { return new java.io.File(doc.getPath()).delete(); } catch (Exception e) { return false; }
        }
        try { return DocumentsContract.deleteDocument(c.getContentResolver(), doc); } catch (Exception e) { return false; }
    }

    /** Lit un chant enregistré (aucune connexion nécessaire). */
    public static Song read(Context c, Uri doc) throws Exception {
        InputStream raw = "file".equals(doc.getScheme())
                ? new java.io.FileInputStream(doc.getPath())
                : c.getContentResolver().openInputStream(doc);
        if (raw == null) throw new Exception("fichier inaccessible");
        Song s = new Song();
        short[][] pcm = new short[4][];
        try (ZipInputStream zi = new ZipInputStream(new BufferedInputStream(raw))) {
            ZipEntry e;
            while ((e = zi.getNextEntry()) != null) {
                String n = e.getName();
                byte[] b = readAll(zi);
                if (n.equals("meta.json")) {
                    s.meta = new JSONObject(new String(b, "UTF-8"));
                } else if (n.endsWith(".wav") && b.length > 44 && n.length() > 0) {
                    int idx = KEYS.indexOf(n.charAt(0));
                    if (idx < 0) continue;
                    short[] sh = new short[(b.length - 44) / 2];
                    for (int i = 0; i < sh.length; i++) sh[i] = (short) ((b[44 + 2 * i] & 0xFF) | (b[45 + 2 * i] << 8));
                    pcm[idx] = sh;
                }
            }
        }
        if (s.meta == null) throw new Exception("ce fichier n'est pas un chant solfak (meta.json absent)");
        JSONObject au = s.meta.optJSONObject("audio");
        for (int v = 0; v < 4; v++) {
            if (pcm[v] == null) continue;
            double sc = au == null ? 1.0 : au.optDouble(String.valueOf(KEYS.charAt(v)), 1.0);
            float[] f = new float[pcm[v].length];
            for (int i = 0; i < f.length; i++) f[i] = (float) (pcm[v][i] / 32767.0 * sc);
            s.voices[v] = f;
        }
        return s;
    }

    private static byte[] readAll(InputStream is) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }

    // ------------------------------------------------------------ audio : flottants ↔ WAV 16 bits

    public static double peak(float[] f) {
        double p = 0;
        for (float x : f) p = Math.max(p, Math.abs(x));
        return p < 1e-6 ? 1.0 : p;
    }

    /** WAV mono 16 bits à VoiceSynth.SR ; le signal est ramené à son maximum (scale = valeur à restituer). */
    public static byte[] wav(float[] f, double scale) {
        int n = f.length, sr = VoiceSynth.SR;
        byte[] b = new byte[44 + 2 * n];
        put(b, 0, "RIFF"); le32(b, 4, 36 + 2 * n); put(b, 8, "WAVE"); put(b, 12, "fmt ");
        le32(b, 16, 16); b[20] = 1; b[22] = 1; le32(b, 24, sr); le32(b, 28, sr * 2); b[32] = 2; b[34] = 16;
        put(b, 36, "data"); le32(b, 40, 2 * n);
        for (int i = 0; i < n; i++) {
            int v = (int) Math.round(f[i] / scale * 32767.0);
            v = Math.max(-32768, Math.min(32767, v));
            b[44 + 2 * i] = (byte) v;
            b[45 + 2 * i] = (byte) (v >> 8);
        }
        return b;
    }

    private static void put(byte[] b, int off, String s) {
        for (int i = 0; i < s.length(); i++) b[off + i] = (byte) s.charAt(i);
    }

    private static void le32(byte[] b, int off, int v) {
        b[off] = (byte) v; b[off + 1] = (byte) (v >> 8); b[off + 2] = (byte) (v >> 16); b[off + 3] = (byte) (v >> 24);
    }
}
