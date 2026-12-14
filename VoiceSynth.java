package com.solfege.master;

import java.util.List;
import java.util.Random;

/**
 * Synthèse de voix chantée « source-filtre » : une source glottale (dent de scie sans repliement,
 * adoucie) passe dans 4 résonateurs (formants). Chaque note est chantée sur sa syllabe de solfège
 * (do, ré, mi, fa, sol, la, si) : la voyelle (o, é, i, a, ɔ) et la consonne d'attaque changent
 * d'une syllabe à l'autre, ce qui rend la ligne vocale reconnaissable (et non un son d'orgue ou de piano).
 * Voix féminine (soprano, alto) et masculine (ténor, basse) : formants différents.
 */
public final class VoiceSynth {
    private VoiceSynth() {}

    public static final int SR = 22050;

    /** Part du temps occupée par une note simple (sans « - ») : 0,2 à 5 (20 à 500 %). Au-delà de 1, la note déborde sur les temps suivants. */
    public static volatile float noteFraction = 0.8f;

    /** Vrai : sur un tiret « - » (note prolongée), la voix se tait après le premier temps ; faux : elle tient la note. */
    public static volatile boolean holdSilent = true;

    // Formants F1..F4 (Hz) d'une voix d'homme, par syllabe : do=o, ré=é, mi=i, fa=a, sol=ɔ, la=a, si=i
    private static final double[][] FORMANTS = {
            {450, 800, 2830, 3500},
            {400, 2100, 2800, 3500},
            {290, 2250, 2900, 3500},
            {730, 1090, 2440, 3400},
            {570, 840, 2410, 3400},
            {730, 1090, 2440, 3400},
            {290, 2250, 2900, 3500}
    };
    // Consonne d'attaque : 0 = sonore douce, 1 = « d » (claquement), 2 = « m » (nasale), 3 = « f », 4 = « s »
    private static final int[] ONSET = {1, 0, 2, 3, 4, 0, 4};

    public static double midiToHz(double midi) {
        return 440.0 * Math.pow(2.0, (midi - 69) / 12.0);
    }

    private static double polyBlep(double t, double dt) {
        if (t < dt) { t /= dt; return t + t - t * t - 1.0; }
        if (t > 1.0 - dt) { t = (t - 1.0) / dt; return t * t + t + t + 1.0; }
        return 0.0;
    }

    /** Rend une voix en mono (flottants −1..1). */
    public static float[] renderVoice(List<ScoreModel.PNote> notes, boolean female, double beatSec, double totalBeats) {
        int total = (int) Math.ceil((totalBeats * beatSec + 1.2 + Math.max(0f, noteFraction - 1f) * beatSec) * SR);
        float[] out = new float[total];
        Random rnd = new Random(7);
        double meanMidi = 0;
        for (ScoreModel.PNote pn : notes) meanMidi += pn.midi;
        meanMidi = notes.isEmpty() ? 60 : meanMidi / notes.size();
        for (ScoreModel.PNote pn : notes) {
            int syl = pn.syl >= 0 && pn.syl < 7 ? pn.syl : 3;
            if (!VoiceRegle.spoken(pn.syl)) continue;   // Règle : note non prononcée
            double f0 = midiToHz(VoiceRegle.pitch(pn.midi, meanMidi));   // Règle : écart de hauteur
            int onset = ONSET[syl];
            int consLen = (int) (SR * (onset == 3 || onset == 4 ? 0.075 : onset == 2 ? 0.07 : onset == 1 ? 0.03 : 0.025));
            int start = (int) Math.round(pn.start * beatSec * SR) - (int) (consLen * 0.7);   // la consonne précède le temps
            boolean held = pn.dur > 1.0 + 1e-6;
            int len = (held && !holdSilent ? (int) Math.round(pn.dur * beatSec * SR) - (int) (0.03 * SR)
                    : (int) Math.round(noteFraction * (held ? 1.0 : pn.dur) * beatSec * SR)) + (int) (consLen * 0.7);
            len = Math.max(len, (int) (0.14 * SR));
            if (start < 0) { len += start; start = 0; }
            if (len <= consLen + 200) continue;

            // résonateurs (Klatt) : coefficients pour ce syllabe et cette voix
            double[] F = FORMANTS[syl].clone();
            double[] BW = female ? new double[]{90, 110, 160, 220} : new double[]{80, 100, 140, 200};
            if (female) { F[0] *= 1.15; for (int i = 1; i < 4; i++) F[i] *= 1.17; }
            if (f0 > 0.7 * F[0]) F[0] = Math.min(1100, f0 * 1.05);   // la soprano accorde F1 sur la fondamentale
            double[] A = new double[4], B = new double[4], C = new double[4];
            for (int i = 0; i < 4; i++) {
                C[i] = -Math.exp(-2 * Math.PI * BW[i] / SR);
                B[i] = 2 * Math.exp(-Math.PI * BW[i] / SR) * Math.cos(2 * Math.PI * F[i] / SR);
                A[i] = 1 - B[i] - C[i];
            }
            double[] y1 = new double[4], y2 = new double[4];

            float[] tmp = new float[len];
            double phase = rnd.nextDouble();
            double vibPhase = rnd.nextDouble() * Math.PI * 2;
            double drift = 0, lp = 0, prevNoise = 0;
            double k = 1 - Math.exp(-2 * Math.PI * (female ? 2600 : 1800) / SR);   // adoucit la source
            double sumSq = 0;
            int sumN = 0;
            for (int i = 0; i < len; i++) {
                double t = i / (double) SR;
                drift += 0.0008 * (rnd.nextDouble() - 0.5) - 0.02 * drift;
                double vib = 1.0 + 0.007 * Math.min(1.0, t / 0.3) * Math.sin(2 * Math.PI * 5.4 * t + vibPhase) + drift;
                double dt = f0 * vib / SR;
                phase += dt;
                if (phase >= 1.0) phase -= 1.0;
                double saw = 2 * phase - 1 - polyBlep(phase, dt);
                lp += k * (saw - lp);
                double x = lp + 0.04 * (rnd.nextDouble() - 0.5);             // souffle
                double v = x;
                for (int f = 0; f < 4; f++) {
                    double y = A[f] * v + B[f] * y1[f] + C[f] * y2[f];
                    y2[f] = y1[f];
                    y1[f] = y;
                    v = y;
                }
                tmp[i] = (float) v;
                if (i > consLen) { sumSq += v * v; sumN++; }
            }
            double rms = Math.sqrt(sumSq / Math.max(1, sumN)) + 1e-9;
            double g = 0.22 / rms;

            int rel = (int) (0.08 * SR);
            double nz = 0;
            for (int i = 0; i < len && start + i < total; i++) {
                double env;
                if (i < consLen) {
                    // consonne : amplitude de la voyelle réduite et bruit éventuel
                    double r = i / (double) consLen;
                    double vowelAmp;
                    double noise = 0;
                    double n0 = rnd.nextDouble() - 0.5;
                    double hp = n0 - nz;   // bruit passe-haut
                    nz = n0;
                    switch (onset) {
                        case 1: vowelAmp = r * r; noise = hp * 0.9 * (1 - r) * (i < consLen / 3 ? 1 : 0.2); break;   // « d »
                        case 2: vowelAmp = 0.30 + 0.25 * r; break;                                                     // « m »
                        case 3: vowelAmp = 0.05; noise = hp * 0.35 * Math.sin(Math.PI * r); break;                      // « f »
                        case 4: vowelAmp = 0.05; noise = hp * 0.55 * Math.sin(Math.PI * r); break;                      // « s »
                        default: vowelAmp = 0.45 + 0.55 * r; break;
                    }
                    out[start + i] += (float) (tmp[i] * g * vowelAmp * Math.min(1.0, i / (0.01 * SR)) + noise * 0.25);
                } else {
                    int j = i - consLen;
                    env = Math.min(1.0, j / (0.035 * SR)) * Math.min(1.0, (len - i) / (double) rel);
                    out[start + i] += (float) (tmp[i] * g * env);
                }
            }
        }
        return out;
    }

    /**
     * Battement de grosse caisse : un coup à chaque temps (tempo = 60 / beatSec), du temps 0 jusqu'à la fin.
     * Même longueur que {@link #renderVoice}. Son grave (balayage de 140 à 45 Hz) avec un léger claquement.
     */
    public static float[] kick(double beatSec, double totalBeats) {
        int total = (int) Math.ceil((totalBeats * beatSec + 1.2) * SR);
        float[] out = new float[total];
        int n = (int) (0.35 * SR);
        float[] hit = new float[n];
        Random rnd = new Random(3);
        int clickLen = (int) (0.004 * SR);
        double phase = 0, peak = 1e-9;
        for (int i = 0; i < n; i++) {
            double t = i / (double) SR;
            double f = 45 + 95 * Math.exp(-t * 28);
            phase += 2 * Math.PI * f / SR;
            double x = Math.sin(phase) * Math.exp(-t * 9);
            if (i < clickLen) x += (1.0 - i / (double) clickLen) * 0.35 * (rnd.nextDouble() - 0.5) * 2;
            hit[i] = (float) x;
            peak = Math.max(peak, Math.abs(x));
        }
        int fade = (int) (0.02 * SR);
        for (int i = 0; i < n; i++) {
            double g = 0.9 / peak;
            if (n - i < fade) g *= (n - i) / (double) fade;
            hit[i] *= (float) g;
        }
        int beats = (int) Math.ceil(totalBeats - 1e-9);
        for (int b = 0; b < beats; b++) {
            int start = (int) Math.round(b * beatSec * SR);
            for (int i = 0; i < n && start + i < total; i++) out[start + i] += hit[i];
        }
        return out;
    }

    /** Additionne plusieurs voix, ajoute un peu de réverbération et convertit en PCM 16 bits. */
    public static short[] mixToPcm(List<float[]> voices, List<Float> gains) {
        return mixToPcm(voices, gains, 1f);
    }

    /** Idem ; {@code level} règle le niveau général (1 = normal, 0,5 = deux fois moins fort). */
    public static short[] mixToPcm(List<float[]> voices, List<Float> gains, float level) {
        return mixToPcm(voices, gains, level, 0.22f);
    }

    /** Idem ; {@code reverb} = quantité d'écho (0 = aucun, 0,22 = voix synthétique habituelle). */
    public static short[] mixToPcm(List<float[]> voices, List<Float> gains, float level, float reverb) {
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
            mix[i] = mix[i] + reverb * wet[i] / 3f;
            peak = Math.max(peak, Math.abs(mix[i]));
        }
        short[] pcm = new short[len];
        double scale = 0.85 * level * 32767 / peak;
        for (int i = 0; i < len; i++) pcm[i] = (short) Math.max(-32768, Math.min(32767, Math.round(mix[i] * scale)));
        return pcm;
    }
}
