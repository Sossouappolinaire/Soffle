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
 * Récupère les syllabes du solfège (Do Ré Mi Fa Sol La Si) prononcées par la voix Google du téléphone
 * (moteur « Synthèse vocale Google », français), une fois pour toutes, et les garde dans le téléphone
 * (files/gvoice). Pour une prononciation propre, rien n'est déformé après coup : c'est le moteur Google lui-même
 * qui prononce chaque syllabe à 5 hauteurs et 3 vitesses (normale = celle du cours, lente, très lente pour les
 * notes longues). SampleVoice choisit ensuite la bonne version pour chaque note.
 */
public final class GoogleVoice {
    private GoogleVoice() {}

    public static final String[] NAMES = {"do", "re", "mi", "fa", "sol", "la", "si"};
    // texte envoyé à Google : exactement celui du cours (MainActivity.NOTE_DISPLAY)
    private static final String[] TEXT = {"Do", "Ré", "Mi", "Fa", "Sol", "La", "Si"};
    private static final String GOOGLE_ENGINE = "com.google.android.tts";

    /** Vitesses : 0 = celle du cours, 1 = lente, 2 = très lente (voyelle longue naturelle pour les notes tenues). */
    public static final float[] RATES = {0.9f, 0.5f, 0.28f};
    /** Hauteurs demandées au moteur, en demi-tons autour de la voix normale du cours (indice 2 = voix du cours). */
    public static final int[] LEVEL_ST = {-8, -4, 0, 4, 8};
    public static final int TOTAL = RATES.length * LEVEL_ST.length * NAMES.length;

    public interface Progress { void onStep(String message); }

    public static File dir(Context ctx) {
        File d = new File(ctx.getFilesDir(), "gvoice");
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    public static File variantFile(Context ctx, int speed, int level, int syl) {
        return new File(dir(ctx), "v_s" + speed + "_p" + level + "_" + NAMES[syl] + ".wav");
    }

    public static boolean isInstalled(Context ctx) {
        for (int sp = 0; sp < RATES.length; sp++)
            for (int pi = 0; pi < LEVEL_ST.length; pi++)
                for (int i = 0; i < NAMES.length; i++)
                    if (!variantFile(ctx, sp, pi, i).exists()) return false;
        return true;
    }

    public static void remove(Context ctx) {
        File[] fs = dir(ctx).listFiles();
        if (fs != null) for (File f : fs) //noinspection ResultOfMethodCallIgnored
            f.delete();
    }

    /** Télécharge toutes les syllabes (7 × 5 hauteurs × 3 vitesses). À appeler hors du thread principal. */
    public static void downloadAll(Context ctx, Progress p) throws Exception {
        // on écrit d'abord dans des fichiers temporaires : on ne remplace rien tant que tout n'est pas là
        File tmp = new File(ctx.getCacheDir(), "gvoice_new");
        //noinspection ResultOfMethodCallIgnored
        tmp.mkdirs();
        try {
            engineAll(ctx, tmp, p);
            remove(ctx);   // supprime aussi les fichiers des anciennes versions
            for (int sp = 0; sp < RATES.length; sp++)
                for (int pi = 0; pi < LEVEL_ST.length; pi++)
                    for (int i = 0; i < NAMES.length; i++) {
                        File from = new File(tmp, variantFile(ctx, sp, pi, i).getName());
                        File to = variantFile(ctx, sp, pi, i);
                        if (!from.exists()) throw new IllegalStateException("syllabe manquante : " + from.getName());
                        if (!from.renameTo(to)) {
                            write(to, readFile(from));
                            //noinspection ResultOfMethodCallIgnored
                            from.delete();
                        }
                    }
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
            int done = 0;
            for (int sp = 0; sp < RATES.length; sp++) {
                tts.setSpeechRate(RATES[sp]);
                for (int pi = 0; pi < LEVEL_ST.length; pi++) {
                    tts.setPitch((float) Math.pow(2.0, LEVEL_ST[pi] / 12.0));
                    for (int i = 0; i < NAMES.length; i++) {
                        if (p != null) p.onStep("Voix Google du téléphone : " + TEXT[i] + " (" + (++done) + "/" + TOTAL + ")…");
                        File out = new File(outDir, variantFile(ctx, sp, pi, i).getName());
                        synthToFile(tts, TEXT[i], out);
                        if (!out.exists() || out.length() < 2000) throw new Exception("le moteur n'a rien produit pour « " + TEXT[i] + " ».");
                    }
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
