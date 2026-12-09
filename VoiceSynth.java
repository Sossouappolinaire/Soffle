package com.solfege.master;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Synthèse de voix chantée (voyelle « a ») par formants.
 * Voix féminine (soprano, alto) et masculine (ténor, basse) : formants différents.
 */
public final class VoiceSynth {
    private VoiceSynth() {}

    public static final int SR = 22050;
    private static final int N = 2048;

    private static float[] table(double f0, boolean female) {
        double[] F, A, B;
        if (female) {
            F = new double[]{850, 1220, 2810, 3300};
            A = new double[]{1.0, 0.55, 0.30, 0.15};
            B = new double[]{110, 130, 190, 250};
            if (f0 > 0.7 * F[0]) F[0] = Math.min(1250, f0 * 1.05);   // la soprano accorde F1 sur la fondamentale
        } else {
            F = new double[]{730, 1090, 2440, 3000};
            A = new double[]{1.0, 0.60, 0.35, 0.50};                  // 4e formant = « formant du chanteur »
            B = new double[]{90, 110, 160, 200};
        }
        int maxH = (int) Math.min(70, (SR / 2.0 * 0.92) / f0);
        double[] amp = new double[maxH + 1];
        for (int k = 1; k <= maxH; k++) {
            double f = k * f0, g = 0.02;
            for (int i = 0; i < 4; i++) {
                double d = (f - F[i]) / (B[i] / 2.0);
                g += A[i] / (1 + d * d);
            }
            amp[k] = g / Math.pow(k, 1.25);
        }
        float[] t = new float[N];
        double peak = 1e-9;
        double[] tmp = new double[N];
        for (int i = 0; i < N; i++) {
            double ph = 2 * Math.PI * i / N, v = 0;
            for (int k = 1; k <= maxH; k++) v += amp[k] * Math.sin(k * ph);
            tmp[i] = v;
            peak = Math.max(peak, Math.abs(v));
        }
        for (int i = 0; i < N; i++) t[i] = (float) (tmp[i] / peak);
        return t;
    }

    public static double midiToHz(int midi) {
        return 440.0 * Math.pow(2.0, (midi - 69) / 12.0);
    }

    /** Rend une voix en mono (flottants −1..1). */
    public static float[] renderVoice(List<ScoreModel.PNote> notes, boolean female, double beatSec, double totalBeats) {
        int total = (int) Math.ceil((totalBeats * beatSec + 1.2) * SR);
        float[] out = new float[total];
        Map<String, float[]> cache = new HashMap<>();
        Random rnd = new Random(7);
        for (ScoreModel.PNote pn : notes) {
            double f0 = midiToHz(pn.midi);
            String key = (female ? "F" : "M") + Math.round(f0 * 10);
            float[] tb = cache.get(key);
            if (tb == null) { tb = table(f0, female); cache.put(key, tb); }
            int start = (int) Math.round(pn.start * beatSec * SR);
            int len = (int) Math.round(pn.dur * beatSec * SR) - (int) (0.03 * SR);
            len = Math.max(len, (int) (0.12 * SR));
            double phase = rnd.nextDouble() * N;
            double vibPhase = rnd.nextDouble() * Math.PI * 2;
            int rel = (int) (0.07 * SR);
            for (int i = 0; i < len && start + i < total; i++) {
                double t = i / (double) SR;
                double vib = 1.0 + 0.004 * Math.min(1.0, t / 0.25) * Math.sin(2 * Math.PI * 5.4 * t + vibPhase);
                phase += f0 * vib * N / SR;
                double p = phase % N;
                int i0 = (int) p;
                double fr = p - i0;
                double s = tb[i0] * (1 - fr) + tb[(i0 + 1) % N] * fr;
                double env = Math.min(1.0, t / 0.04) * Math.min(1.0, (len - i) / (double) rel);
                s += (rnd.nextDouble() - 0.5) * 0.01;
                out[start + i] += (float) (s * env);
            }
        }
        return out;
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
        for (int d : delays) {
            float[] y = new float[len];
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
