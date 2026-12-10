package com.solfege.master;

import java.util.List;
import java.util.Random;

/**
 * Joue les voix de la partition avec des instruments au lieu d'une voix chantée :
 * Soprano (voix sèche), Alto et Ténor au piano, Basse à la basse (jouée une octave plus bas, comme une vraie basse).
 *
 * Tout est calculé dans l'appli (synthèse additive, hors ligne, aucun fichier à télécharger) : chaque note est
 * une somme d'harmoniques qui s'éteignent chacune à leur rythme, ce qui donne l'attaque puis la résonance
 * qui s'éteint d'un piano ou d'une corde pincée.
 */
public final class InstrumentSynth {
    private InstrumentSynth() {}

    private static final int SR = VoiceSynth.SR;

    // piano : poids des harmoniques 1..10
    private static final double[] PIANO_AMP = {1.0, 0.75, 0.50, 0.38, 0.28, 0.20, 0.14, 0.10, 0.07, 0.05};
    // basse : 2e harmonique forte (audible sur un petit haut-parleur de téléphone)
    private static final double[] BASS_AMP = {1.0, 0.9, 0.55, 0.35, 0.22, 0.14, 0.09, 0.05};

    /** Rend une voix complète (voiceIndex : 0 Soprano, 1 Alto, 2 Ténor = piano ; 3 Basse = basse), en mono −1..1. */
    public static float[] render(List<ScoreModel.PNote> notes, int voiceIndex, double beatSec, double totalBeats) {
        int total = (int) Math.ceil((totalBeats * beatSec + 1.2) * SR);
        float[] out = new float[total];
        boolean bass = voiceIndex == 3;
        Random rnd = new Random(7);
        for (ScoreModel.PNote pn : notes) {
            int start = (int) Math.round(pn.start * beatSec * SR);
            if (start < 0 || start >= total) continue;
            int len = Math.max((int) Math.round(pn.dur * beatSec * SR), (int) (0.12 * SR));
            if (bass) addBass(out, start, len, pn.midi, rnd);
            else addPiano(out, start, len, pn.midi, rnd, voiceIndex == 0);
        }
        return out;
    }

    /** Piano « doux » pour les imports : attaque légère, note ronde et courte, sans résonance ni prolongation, séparée de la suivante. */
    public static float[] renderClean(List<ScoreModel.PNote> notes, double beatSec, double totalBeats, boolean bass) {
        float[] out = new float[(int) Math.ceil((totalBeats * beatSec + 1.2) * SR)];
        double[] amp = bass ? new double[]{1.0, 0.6, 0.18, 0.05} : new double[]{1.0, 0.25, 0.08, 0.02};
        double[] tau = {0.30, 0.18, 0.12, 0.08};
        Random rnd = new Random(7);
        for (ScoreModel.PNote pn : notes) {
            int start = (int) Math.round(pn.start * beatSec * SR);
            if (start < 0 || start >= out.length) continue;
            // la note s'arrête avant la suivante, et ne dure jamais plus de 0,45 s (son doux, sans traîne)
            int len = (int) (Math.min(0.45, pn.dur * beatSec * 0.75) * SR);
            if (bass) {
                // vrai grave de piano : beaucoup d'harmoniques et attaque de marteau (pas un son de guitare basse)
                partials(out, start, len, hz(pn.midi), BASS_AMP, BASS_TAU, 0.0004, 0.12, 0.2, 0.07, 0.004, rnd);
            } else {
                partials(out, start, len, hz(pn.midi), amp, tau, 0.0, 0.0, 0.2, 0.07, 0.018, rnd);
            }
        }
        return out;
    }

    private static final double[] BASS_AMP = {0.8, 1.0, 0.75, 0.55, 0.4, 0.28, 0.18, 0.12};
    private static final double[] BASS_TAU = {0.50, 0.40, 0.30, 0.23, 0.17, 0.13, 0.10, 0.08};

    private static double hz(int midi) {
        return 440.0 * Math.pow(2.0, (midi - 69) / 12.0);
    }

    /**
     * dry = voix « sèche » (soprano) : son net, sans résonance qui traîne, sans battement entre cordes, coupé proprement
     * à la fin de la note. Aucun bruit n'est ajouté (ni toc de marteau, ni souffle).
     */
    private static void addPiano(float[] out, int start, int noteLen, int midi, Random rnd, boolean dry) {
        double f = hz(midi);
        // les notes aiguës s'éteignent plus vite, les harmoniques aiguës aussi
        double tau0 = Math.max(0.25, Math.min(3.0, 1.5 * Math.pow(2.0, -(midi - 60) / 18.0)));
        if (dry) tau0 = Math.min(tau0, 0.45);
        double[] tau = new double[PIANO_AMP.length];
        for (int k = 0; k < tau.length; k++) tau[k] = tau0 / (1.0 + 0.6 * k);
        if (dry) partials(out, start, noteLen, f, PIANO_AMP, tau, 0.0, 0.0, 0.14, 0.035, 0.004, rnd);
        else partials(out, start, noteLen, f, PIANO_AMP, tau, 0.0004, 0.25, 0.12, 0.09, 0.004, rnd);
    }

    private static void addBass(float[] out, int start, int noteLen, int midi, Random rnd) {
        int m = midi - 12;               // la basse sonne une octave sous la note écrite
        while (m < 28) m += 12;          // pas plus grave que le mi le plus bas d'une basse
        double f = hz(m);
        double tau0 = 1.8;
        double[] tau = new double[BASS_AMP.length];
        for (int k = 0; k < tau.length; k++) tau[k] = tau0 / (1.0 + 0.7 * k);
        partials(out, start, noteLen, f, BASS_AMP, tau, 0.0, 0.0, 0.17, 0.08, 0.006, rnd);
    }

    /**
     * Ajoute une note : somme d'harmoniques, chacune une sinusoïde qui s'éteint (récurrence r^n·sin, très économe).
     * detuneHz > 0 : deux « cordes » légèrement désaccordées par harmonique (battement de piano).
     */
    private static void partials(float[] out, int start, int noteLen, double f, double[] amp, double[] tau,
                                 double inharm, double detuneHz, double gain, double release, double attack, Random rnd) {
        // inutile de calculer la queue inaudible d'une longue note (6 constantes de temps ≈ −52 dB)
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
                double fr = strings == 1 ? fk : fk + (s == 0 ? -detuneHz : detuneHz) * 0.5 * Math.min(k, 4);
                double w = 2.0 * Math.PI * fr / SR;
                double c = 2.0 * r * Math.cos(w);
                double phi = rnd.nextDouble() * 2.0 * Math.PI;
                double y2 = a * Math.sin(phi);
                double y1 = a * r * Math.sin(w + phi);
                for (int i = 0; i < n; i++) {
                    int o = start + i;
                    if (o >= out.length) break;
                    double y = i == 0 ? y2 : (i == 1 ? y1 : c * y1 - r2 * y2);
                    if (i >= 2) { y2 = y1; y1 = y; }
                    double env = 1.0;
                    if (i < ramp) env = i / (double) ramp;
                    if (i >= len) env *= 1.0 - (i - len) / (double) rel;
                    out[o] += (float) (y * env);
                }
            }
        }
    }
}
