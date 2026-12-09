package com.solfege.master;

import java.util.List;

/**
 * Rendu des voix de la partition. Les voix sont jouées par des instruments (voir InstrumentSynth) :
 * piano pour Soprano, Alto et Ténor, basse pour la Basse. Tout est calculé dans l'appli, rien à télécharger.
 */
public final class VoiceSynth {
    private VoiceSynth() {}

    public static final int SR = 22050;

    public static double midiToHz(int midi) {
        return 440.0 * Math.pow(2.0, (midi - 69) / 12.0);
    }

    /** Rend une voix (0 Soprano, 1 Alto, 2 Ténor = piano ; 3 Basse = basse) en mono (−1..1). */
    public static float[] renderVoice(List<ScoreModel.PNote> notes, int voiceIndex, double beatSec, double totalBeats) {
        return InstrumentSynth.render(notes, voiceIndex, beatSec, totalBeats);
    }

    /** Additionne plusieurs voix, ajoute un peu de réverbération et convertit en PCM 16 bits. */
    public static short[] mixToPcm(List<float[]> voices, List<Float> gains) {
        return mixToPcm(voices, gains, null);
    }

    /**
     * Comme ci-dessus ; dry[k] = true : la voix k reste « sèche », sans réverbération (elle est ajoutée telle quelle).
     */
    public static short[] mixToPcm(List<float[]> voices, List<Float> gains, boolean[] dry) {
        int len = 0;
        for (float[] v : voices) len = Math.max(len, v.length);
        float[] mix = new float[len];      // voix qui reçoivent la réverbération
        float[] dryMix = new float[len];   // voix sèches
        for (int k = 0; k < voices.size(); k++) {
            float[] v = voices.get(k);
            float g = gains.get(k);
            float[] dst = dry != null && k < dry.length && dry[k] ? dryMix : mix;
            for (int i = 0; i < v.length; i++) dst[i] += v[i] * g;
        }
        int[] delays = {1103, 1427, 1789};
        float[] wet = new float[len];
        float[] y = new float[len];   // réutilisé : économise de la mémoire sur les longs chants
        for (int d : delays) {
            for (int i = 0; i < len; i++) {
                float v = mix[i] + (i >= d ? 0.38f * y[i - d] : 0f);
                y[i] = v;
                wet[i] += y[i] - mix[i];
            }
        }
        double peak = 1e-9;
        for (int i = 0; i < len; i++) {
            mix[i] = mix[i] + 0.22f * wet[i] / 3f + dryMix[i];
            peak = Math.max(peak, Math.abs(mix[i]));
        }
        short[] pcm = new short[len];
        double scale = 0.85 * 32767 / peak;
        for (int i = 0; i < len; i++) pcm[i] = (short) Math.max(-32768, Math.min(32767, Math.round(mix[i] * scale)));
        return pcm;
    }
}
