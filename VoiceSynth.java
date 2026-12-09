package com.solfege.master;

import java.util.List;

/**
 * Rendu des voix chantées. La seule source de voix est la voix Google du téléphone (moteur
 * « Synthèse vocale Google », français) : voir GoogleVoice (récupération des syllabes) et
 * SampleVoice (chant sur toutes les hauteurs). Il n'y a plus de voix de synthèse de secours :
 * tant que la voix Google n'est pas téléchargée, {@link #renderVoice} renvoie du silence.
 */
public final class VoiceSynth {
    private VoiceSynth() {}

    public static final int SR = 22050;

    public static double midiToHz(int midi) {
        return 440.0 * Math.pow(2.0, (midi - 69) / 12.0);
    }

    /** Rend une voix (0 Soprano, 1 Alto, 2 Ténor, 3 Basse) en mono (−1..1) avec la voix Google ; silence si indisponible. */
    public static float[] renderVoice(List<ScoreModel.PNote> notes, int voiceIndex, double beatSec, double totalBeats) {
        float[] sampled = SampleVoice.render(notes, voiceIndex, beatSec, totalBeats);
        if (sampled != null) return sampled;
        return new float[(int) Math.ceil((totalBeats * beatSec + 1.2) * SR)];
    }

    /** Additionne plusieurs voix, ajoute un peu de réverbération et convertit en PCM 16 bits. */
    public static short[] mixToPcm(List<float[]> voices, List<Float> gains) {
        int len = 0;
        for (float[] v : voices) len = Math.max(len, v.length);
        float[] mix = new float[len];
        for (int k = 0; k < voices.size(); k++) {
            float[] v = voices.get(k);
            float g = gains.get(k);
            for (int i = 0; i < v.length; i++) mix[i] += v[i] * g;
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
            mix[i] = mix[i] + 0.22f * wet[i] / 3f;
            peak = Math.max(peak, Math.abs(mix[i]));
        }
        short[] pcm = new short[len];
        double scale = 0.85 * 32767 / peak;
        for (int i = 0; i < len; i++) pcm[i] = (short) Math.max(-32768, Math.min(32767, Math.round(mix[i] * scale)));
        return pcm;
    }
}
