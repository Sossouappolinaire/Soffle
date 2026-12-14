package com.solfege.master;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Piano de l'accompagnement : synthèse additive reprise telle quelle du fichier timbres (Poncoe-timbres) :
 * mêmes 11 sons (piano, piano électrique, orgue, flûte, guitare, vibraphone, boîte à musique, synthé,
 * piccolo, trompette, saxophone), mêmes rapports de fréquence, amplitudes, déclins, attaques et vibratos.
 * Il joue la même mélodie que la voix, à la hauteur exacte de chaque note et pendant la même durée
 * (durée tenue réglée dans « Règle »). La prononciation reste celle de la voix humaine de Sofa.
 */
public final class PianoSynth {
    private PianoSynth() {}

    public static final String[] TIMBRES = {
            "Piano", "Piano électrique", "Orgue", "Flûte",
            "Guitare", "Vibraphone", "Boîte à musique", "Synthé",
            "Piccolo", "Trompette", "Saxophone"
    };
    private static final double[][] T_RATIO = {
            {1, 2, 3, 4, 5, 6},
            {1, 2, 3, 4, 5},
            {1, 2, 3, 4, 5, 6},
            {1, 2, 3},
            {1, 2, 3, 4, 5, 6, 7},
            {1, 4, 10},
            {1, 2.76, 5.40, 8.93},
            {1, 3, 5, 7, 9},
            {1, 2, 3},
            {1, 2, 3, 4, 5, 6, 7, 8},
            {1, 2, 3, 4, 5, 6, 7, 8}
    };
    private static final double[][] T_AMP = {
            {1.0, 0.5, 0.3, 0.2, 0.1, 0.05},
            {1.0, 0.1, 0.4, 0.05, 0.15},
            {1.0, 0.8, 0.6, 0.5, 0.3, 0.2},
            {1.0, 0.15, 0.05},
            {1.0, 0.6, 0.4, 0.25, 0.15, 0.1, 0.05},
            {1.0, 0.3, 0.1},
            {1.0, 0.6, 0.4, 0.25},
            {1.0, 0.33, 0.2, 0.14, 0.11},
            {1.0, 0.12, 0.04},
            {0.6, 1.0, 0.9, 0.7, 0.5, 0.35, 0.2, 0.1},
            {1.0, 0.5, 0.8, 0.3, 0.5, 0.2, 0.25, 0.1}
    };
    // {déclin de base, pas par harmonique, attaque (s), vibrato Hz, vibrato profondeur}
    private static final double[][] T_ENV = {
            {1.2, 1.2, 0.005, 0, 0},
            {1.5, 1.5, 0.003, 4.5, 0.15},
            {0.0, 0.0, 0.020, 0, 0},
            {0.3, 0.2, 0.060, 5.0, 0.20},
            {3.0, 1.5, 0.002, 0, 0},
            {1.5, 1.0, 0.003, 5.5, 0.30},
            {2.0, 1.0, 0.002, 0, 0},
            {0.5, 0.3, 0.010, 0, 0},
            {0.3, 0.2, 0.040, 6.0, 0.15},
            {0.4, 0.1, 0.030, 5.0, 0.08},
            {0.3, 0.1, 0.040, 5.0, 0.12}
    };

    /** Une note du piano (crête normalisée à {@code peak}), de {@code len} échantillons. */
    private static float[] tone(int timbre, double hz, int len, double peakTarget) {
        int tb = Math.max(0, Math.min(timbre, TIMBRES.length - 1));
        double[] ratio = T_RATIO[tb], amp = T_AMP[tb], env = T_ENV[tb];
        int SR = VoiceSynth.SR;
        int fade = SR / 20;   // 50 ms, comme dans timbres
        double[] raw = new double[len];
        double peak = 1e-9;
        for (int k = 0; k < len; k++) {
            double t = (double) k / SR;
            double v = 0;
            for (int h = 0; h < amp.length; h++) {
                v += amp[h] * Math.exp(-t * (env[0] + h * env[1]))
                        * Math.sin(2 * Math.PI * hz * ratio[h] * t);
            }
            double e = Math.min(1.0, t / env[2]);
            if (env[3] > 0) e *= 1.0 - env[4] + env[4] * (0.5 + 0.5 * Math.sin(2 * Math.PI * env[3] * t));
            if (k > len - fade) e *= (double) (len - k) / fade;
            raw[k] = v * e;
            if (Math.abs(raw[k]) > peak) peak = Math.abs(raw[k]);
        }
        float[] out = new float[len];
        double g = peakTarget / peak;
        for (int k = 0; k < len; k++) out[k] = (float) (raw[k] * g);
        return out;
    }

    /**
     * Piano d'une voix, même longueur que {@link VoiceSynth#renderVoice}. La durée de chaque note suit
     * la même règle que la voix (durée tenue ; tiret « - » : silence ou son tenu).
     */
    public static float[] renderVoice(List<ScoreModel.PNote> notes, double beatSec, double totalBeats, int timbre) {
        int SR = VoiceSynth.SR;
        int total = (int) Math.ceil((totalBeats * beatSec + 1.2 + Math.max(0f, VoiceSynth.noteFraction - 1f) * beatSec) * SR);
        float[] out = new float[total];
        Map<Long, float[]> cache = new HashMap<>();
        for (ScoreModel.PNote pn : notes) {
            int start = (int) Math.round(pn.start * beatSec * SR);
            boolean held = pn.dur > 1.0 + 1e-6;
            int len = held && !VoiceSynth.holdSilent
                    ? (int) Math.round(pn.dur * beatSec * SR) - (int) (0.03 * SR)
                    : (int) Math.round(VoiceSynth.noteFraction * (held ? 1.0 : pn.dur) * beatSec * SR);
            len = Math.max(len, 2000);   // comme timbres : au moins 2000 échantillons
            long key = (long) pn.midi * 10_000_000L + len;
            float[] t = cache.get(key);
            if (t == null) {
                t = tone(timbre, VoiceSynth.midiToHz(pn.midi), len, 0.4);
                cache.put(key, t);
            }
            for (int i = 0; i < t.length; i++) {
                int idx = start + i;
                if (idx >= 0 && idx < total) out[idx] += t[i];
            }
        }
        return out;
    }
}
