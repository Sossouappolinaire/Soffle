package com.solfege.master;

import android.content.Context;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;


import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Récupère les 7 syllabes du solfège (do ré mi fa sol la si) prononcées par la voix humaine de Google
 * (moteur « Synthèse vocale Google » du téléphone, aucune clé nécessaire), une fois pour toutes, et les garde dans
 * le téléphone (files/gvoice/syl_m_do.wav …). SampleVoice les chante ensuite sur toutes les hauteurs (PSOLA).
 */
public final class GoogleVoice {
    private GoogleVoice() {}

    public static final String[] NAMES = {"do", "re", "mi", "fa", "sol", "la", "si"};
    // texte envoyé à Google (avec accents) : « do », « ré », « mi », « fa », « sol », « la », « si »
    private static final String[] TEXT = {"do", "ré", "mi", "fa", "sol", "la", "si"};
    private static final int SR = 22050;
    private static final String GOOGLE_ENGINE = "com.google.android.tts";


    public interface Progress { void onStep(String message); }

    public static File dir(Context ctx) {
        File d = new File(ctx.getFilesDir(), "gvoice");
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    public static File fileFor(Context ctx, String gender, int syl) {
        return new File(dir(ctx), "syl_" + gender + "_" + NAMES[syl] + ".wav");
    }

    public static boolean isInstalled(Context ctx) {
        for (String g : new String[]{"m", "f"}) {
            for (int i = 0; i < 7; i++) if (!fileFor(ctx, g, i).exists()) return false;
        }
        return true;
    }

    public static void remove(Context ctx) {
        File[] fs = dir(ctx).listFiles();
        if (fs != null) for (File f : fs) //noinspection ResultOfMethodCallIgnored
            f.delete();
    }

    /** Télécharge les 14 fichiers (7 syllabes × homme/femme). À appeler hors du thread principal. */
    public static void downloadAll(Context ctx, Progress p) throws Exception {
        // on écrit d'abord dans des fichiers temporaires : on ne remplace rien tant que tout n'est pas là
        File tmp = new File(ctx.getCacheDir(), "gvoice_new");
        //noinspection ResultOfMethodCallIgnored
        tmp.mkdirs();
        try {
            engineAll(ctx, tmp, p);
            File dst = dir(ctx);
            for (String g : new String[]{"m", "f"}) {
                for (int i = 0; i < 7; i++) {
                    File from = new File(tmp, "syl_" + g + "_" + NAMES[i] + ".wav");
                    File to = fileFor(ctx, g, i);
                    if (!from.exists()) throw new IllegalStateException("syllabe manquante : " + from.getName());
                    if (to.exists() && !to.delete()) throw new IllegalStateException("remplacement impossible");
                    if (!from.renameTo(to)) {
                        write(to, readFile(from));
                        //noinspection ResultOfMethodCallIgnored
                        from.delete();
                    }
                }
            }
            if (dst == null) throw new IllegalStateException("dossier introuvable");
        } finally {
            File[] fs = tmp.listFiles();
            if (fs != null) for (File f : fs) //noinspection ResultOfMethodCallIgnored
                f.delete();
        }
    }

    // ------------------------------------------------------------ moteur « Synthèse vocale Google » du téléphone

    private static void engineAll(Context ctx, File outDir, Progress p) throws Exception {
        final CountDownLatch ready = new CountDownLatch(1);
        final AtomicBoolean ok = new AtomicBoolean(false);
        final TextToSpeech[] holder = new TextToSpeech[1];
        holder[0] = new TextToSpeech(ctx.getApplicationContext(), status -> {
            ok.set(status == TextToSpeech.SUCCESS);
            ready.countDown();
        }, GOOGLE_ENGINE);
        try {
            if (!ready.await(10, TimeUnit.SECONDS) || !ok.get()) {
                throw new Exception("le moteur « Synthèse vocale Google » n'est pas disponible sur ce téléphone. "
                        + "Installez « Services vocaux Google » depuis le Play Store.");
            }
            TextToSpeech tts = holder[0];
            int r = tts.setLanguage(Locale.FRENCH);
            if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                throw new Exception("voix française Google absente : Réglages → Synthèse vocale → Google → installer le français.");
            }
            tts.setSpeechRate(0.6f);   // lent : voyelle plus longue
            for (String g : new String[]{"m", "f"}) {
                // homme/femme : on joue sur la hauteur de la voix (PSOLA recale ensuite chaque note)
                tts.setPitch(g.equals("m") ? 0.75f : 1.25f);
                for (int i = 0; i < 7; i++) {
                    if (p != null) p.onStep("Voix Google du téléphone : " + TEXT[i] + (g.equals("m") ? " (homme)" : " (femme)") + "…");
                    File out = new File(outDir, "syl_" + g + "_" + NAMES[i] + ".wav");
                    synthToFile(tts, TEXT[i], out);
                    // le fichier du moteur peut avoir une autre fréquence : SampleVoice.readWav la ramène à 22 050 Hz
                    if (!out.exists() || out.length() < 2000) throw new Exception("le moteur n'a rien produit pour « " + TEXT[i] + " ».");
                }
            }
        } finally {
            try { holder[0].shutdown(); } catch (Throwable ignored) { }
        }
    }

    private static void synthToFile(TextToSpeech tts, String text, File out) throws Exception {
        final CountDownLatch done = new CountDownLatch(1);
        final AtomicBoolean err = new AtomicBoolean(false);
        final String id = "syl-" + System.nanoTime();
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String utteranceId) { }
            @Override public void onDone(String utteranceId) { if (id.equals(utteranceId)) done.countDown(); }
            @Override @SuppressWarnings("deprecation")
            public void onError(String utteranceId) { err.set(true); done.countDown(); }
            @Override public void onError(String utteranceId, int errorCode) { err.set(true); done.countDown(); }
        });
        Bundle params = new Bundle();
        int r = tts.synthesizeToFile(text, params, out, id);
        if (r != TextToSpeech.SUCCESS) throw new Exception("synthèse refusée pour « " + text + " ».");
        if (!done.await(20, TimeUnit.SECONDS) || err.get()) throw new Exception("la synthèse de « " + text + " » a échoué.");
    }

    // ------------------------------------------------------------ utilitaires

    private static byte[] readAll(InputStream in) throws Exception {
        if (in == null) return new byte[0];
        try (InputStream i = in) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = i.read(b)) > 0) bo.write(b, 0, n);
            return bo.toByteArray();
        }
    }

    private static byte[] readFile(File f) throws Exception {
        return readAll(new java.io.FileInputStream(f));
    }

    private static void write(File f, byte[] data) throws Exception {
        try (FileOutputStream fo = new FileOutputStream(f)) { fo.write(data); }
    }
}
