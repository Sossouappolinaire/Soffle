
package com.solfege.master;

import java.util.List;
import java.util.Random;

/**
 * Joue les voix de la partition avec des instruments au lieu d'une voix chantée :
 * Soprano (voix sèche), Alto et Ténor au piano, Basse à la basse (jouée une octave plus bas).
 *
 * Synthèse additive hors ligne, sans fichier à télécharger.
 */
public final class InstrumentSynth {
    private InstrumentSynth() {}

    private static final int SR = VoiceSynth.SR;

    // Piano : poids des harmoniques 1..10
    private static final double[] PIANO_AMP = {
        1.0, 0.75, 0.50, 0.38, 0.28,
        0.20, 0.14, 0.10, 0.07, 0.05
    };

    /** Rend une voix complète en mono −1..1. */
    public static float[] render(List<ScoreModel.PNote> notes, int voiceIndex,
                                 double beatSec, double totalBeats) {

        int total = (int) Math.ceil((totalBeats * beatSec + 1.2) * SR);
        float[] out = new float[total];

        boolean bass = voiceIndex == 3;
        Random rnd = new Random(7);

        for (ScoreModel.PNote pn : notes) {
            int start = (int) Math.round(pn.start * beatSec * SR);

            if (start < 0 || start >= total) continue;

            int len = Math.max(
                (int) Math.round(pn.dur * beatSec * SR),
                (int) (0.12 * SR)
            );

            if (bass) {
                addBass(out, start, len, pn.midi, rnd);
            } else {
                addPiano(out, start, len, pn.midi, rnd, voiceIndex == 0);
            }
        }

        return out;
    }

    /** Piano doux pour les imports. */
    public static float[] renderClean(List<ScoreModel.PNote> notes,
                                      double beatSec, double totalBeats,
                                      boolean bass) {

        float[] out = new float[
            (int) Math.ceil((totalBeats * beatSec + 1.2) * SR)
        ];

        double[] amp = bass
            ? new double[]{1.0, 0.6, 0.18, 0.05}
            : new double[]{1.0, 0.25, 0.08, 0.02};

        double[] tau = {0.30, 0.18, 0.12, 0.08};

        Random rnd = new Random(7);

        for (ScoreModel.PNote pn : notes) {
            int start = (int) Math.round(pn.start * beatSec * SR);

            if (start < 0 || start >= out.length) continue;

            int len = (int) (
                Math.min(0.45, pn.dur * beatSec * 0.75) * SR
            );

            if (bass) {
                partials(
                    out, start, len, hz(pn.midi),
                    BASS_AMP, BASS_TAU,
                    0.0004, 0.12, 0.2, 0.07, 0.004, rnd
                );
            } else {
                partials(
                    out, start, len, hz(pn.midi),
                    amp, tau,
                    0.0, 0.0, 0.2, 0.07, 0.018, rnd
                );
            }
        }

        return out;
    }

    // Basse : déclaration unique de BASS_AMP
    private static final double[] BASS_AMP = {
        0.8, 1.0, 0.75, 0.55, 0.4, 0.28, 0.18, 0.12
    };

    private static final double[] BASS_TAU = {
        0.50, 0.40, 0.30, 0.23,
        0.17, 0.13, 0.10, 0.08
    };

    private static double hz(int midi) {
        return 440.0 * Math.pow(2.0, (midi - 69) / 12.0);
    }

    /** Piano doux ou sec. */
    private static void addPiano(float[] out, int start, int noteLen,
                                 int midi, Random rnd, boolean dry) {

        double f = hz(midi);

        double tau0 = Math.max(
            0.25,
            Math.min(3.0, 1.5 * Math.pow(2.0, -(midi - 60) / 18.0))
        );

        if (dry) tau0 = Math.min(tau0, 0.45);

        double[] tau = new double[PIANO_AMP.length];

        for (int k = 0; k < tau.length; k++) {
            tau[k] = tau0 / (1.0 + 0.6 * k);
        }

        if (dry) {
            partials(
                out, start, noteLen, f, PIANO_AMP, tau,
                0.0, 0.0, 0.14, 0.035, 0.004, rnd
            );
        } else {
            partials(
                out, start, noteLen, f, PIANO_AMP, tau,
                0.0004, 0.25, 0.12, 0.09, 0.004, rnd
            );
        }
    }

    /** Basse jouée une octave plus bas. */
    private static void addBass(float[] out, int start, int noteLen,
                                int midi, Random rnd) {

        int m = midi - 12;

        while (m < 28) m += 12;

        double f = hz(m);
        double tau0 = 1.8;

        double[] tau = new double[BASS_AMP.length];

        for (int k = 0; k < tau.length; k++) {
            tau[k] = tau0 / (1.0 + 0.7 * k);
        }

        partials(
            out, start, noteLen, f, BASS_AMP, tau,
            0.0, 0.0, 0.17, 0.08, 0.006, rnd
        );
    }

    /**
     * Ajoute une note : somme d'harmoniques.
     */
    private static void partials(float[] out, int start, int noteLen,
                                 double f, double[] amp, double[] tau,
                                 double inharm, double detuneHz,
                                 double gain, double release,
                                 double attack, Random rnd) {

        int maxLen = (int) (tau[0] * SR * 6);
        int len = Math.min(noteLen, maxLen);

        int rel = (int) (release * SR);
        int n = len + rel;

        int ramp = Math.max(1, (int) (attack * SR));

        int strings = detuneHz > 0 ? 2 : 1;

        for (int k = 1; k <= amp.length; k++) {

            double fk = k * f * Math.sqrt(1.0 + inharm * k * k);

            if (fk >= SR * 0.45) break;

            double a = amp[k - 1] * gain / strings;

            double r = Math.exp(-1.0 / (tau[k - 1] * SR));
            double r2 = r * r;

            for (int s = 0; s < strings; s++) {

                double fr = strings == 1
                    ? fk
                    : fk + (s == 0 ? -detuneHz : detuneHz)
                        * 0.5 * Math.min(k, 4);

                double w = 2.0 * Math.PI * fr / SR;

                double c = 2.0 * r * Math.cos(w);

                double phi = rnd.nextDouble() * 2.0 * Math.PI;

                double y2 = a * Math.sin(phi);
                double y1 = a * r * Math.sin(w + phi);

                for (int i = 0; i < n; i++) {

                    int o = start + i;

                    if (o >= out.length) break;

                    double y = i == 0
                        ? y2
                        : (i == 1 ? y1 : c * y1 - r2 * y2);

                    if (i >= 2) {
                        y2 = y1;
                        y1 = y;
                    }

                    double env = 1.0;

                    if (i < ramp) {
                        env = i / (double) ramp;
                    }

                    if (i >= len && rel > 0) {
                        env *= 1.0 - (i - len) / (double) rel;
                    }

                    out[o] += (float) (y * env);
                }
            }
        }
    }
}
