package com.solfege.master;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.Arrays;
import java.util.List;

/**
 * « Voix nature » : la voix de l'utilisateur. Les 7 enregistrements (nature_do.wav … nature_si.wav, fournis dans
 * l'application) sont chantés sur la mélodie : pour chaque note, la syllabe est prononcée à la hauteur de la note
 * (PSOLA : le timbre de la voix reste naturel) et la voyelle est tenue pendant toute la durée de la note.
 * Tout se fait hors ligne, rien à télécharger.
 */
public final class NatureVoice {
    private NatureVoice() {}

    private static final String[] FILES = {
            "nature_do.wav", "nature_re.wav", "nature_mi.wav", "nature_fa.wav",
            "nature_sol.wav", "nature_la.wav", "nature_si.wav"};

    private static SampleVoice.Clip[] clips;
    private static SampleVoice.Sample[] samples;

    /** À appeler hors du thread principal. Sans effet si déjà chargé. */
    public static synchronized void init(Context ctx) {
        if (clips != null) return;
        try {
            SampleVoice.Clip[] c = new SampleVoice.Clip[FILES.length];
            SampleVoice.Sample[] s = new SampleVoice.Sample[FILES.length];
            for (int i = 0; i < FILES.length; i++) {
                float[] x = SampleVoice.decodeAudio(ctx, readAsset(ctx, FILES[i]));
                c[i] = SampleVoice.makeClip(x, true, 0);   // silences retirés, volume normalisé
                s[i] = SampleVoice.analyze(c[i].x);        // voyelle et marques de hauteur
            }
            clips = c;
            samples = s;
        } catch (Throwable t) {
            clips = null;
            samples = null;
        }
    }

    public static boolean available() {
        return clips != null;
    }

    private static byte[] readAsset(Context ctx, String name) throws Exception {
        try (InputStream in = ctx.getAssets().open(name)) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            return bo.toByteArray();
        }
    }

    /** Rend une voix complète (0 Soprano, 1 Alto, 2 Ténor, 3 Basse) avec la voix nature. Null si non chargée. */
    public static float[] render(List<ScoreModel.PNote> notes, int voiceIndex, double beatSec, double totalBeats) {
        final SampleVoice.Clip[] cl = clips;
        final SampleVoice.Sample[] sm = samples;
        if (cl == null || sm == null) return null;
        final int SR = SampleVoice.SR;
        int total = (int) Math.ceil((totalBeats * beatSec + 1.2) * SR);
        float[] out = new float[total];
        if (notes.isEmpty()) return out;

        // hauteur naturelle de la voix : médiane des 7 syllabes, en MIDI
        double[] fs = new double[FILES.length];
        for (int i = 0; i < fs.length; i++) fs[i] = sm[i].ok ? sm[i].f0 : cl[i].f0;
        Arrays.sort(fs);
        double ref = 69 + 12 * Math.log(fs[fs.length / 2] / 440.0) / Math.log(2);

        // octaves entières pour que le pupitre tombe près de sa zone, sans qu'une note sorte trop de la voix
        int[] ms = new int[notes.size()];
        for (int i = 0; i < ms.length; i++) ms[i] = notes.get(i).midi;
        Arrays.sort(ms);
        double med = ms[ms.length / 2];
        double center = SampleVoice.CENTER[Math.max(0, Math.min(3, voiceIndex))];
        int k0 = (int) Math.round((center - (med - ref)) / 12.0);
        int k = k0;
        double bestCost = Double.MAX_VALUE;
        for (int kk = k0 - 1; kk <= k0 + 1; kk++) {
            double cost = 0.1 * Math.pow(med - ref + 12.0 * kk - center, 2);
            for (int m : ms) {
                double over = Math.abs(m - ref + 12.0 * kk) - SampleVoice.MAX_ST;
                if (over > 0) cost += over * over;
            }
            if (cost < bestCost) { bestCost = cost; k = kk; }
        }

        for (ScoreModel.PNote pn : notes) {
            int syl = pn.syl >= 0 && pn.syl < FILES.length ? pn.syl : 3;
            double st = (pn.midi - ref) + 12.0 * k;
            // note trop loin de la voix : on change d'octave au lieu de la raboter (raboter donnerait une fausse note)
            while (st > SampleVoice.MAX_ST + 3) st -= 12.0;
            while (st < -SampleVoice.MAX_ST - 3) st += 12.0;
            double hz = 440.0 * Math.pow(2.0, (ref + st - 69) / 12.0);
            int start = (int) Math.round(pn.start * beatSec * SR);
            int len = Math.max((int) Math.round(pn.dur * beatSec * SR) - (int) (0.03 * SR), (int) (0.14 * SR));
            len = Math.min(len, SR * 97 / 100);   // une note dure 1 seconde au plus (même tenue plus longtemps dans la partition)
            if (start >= total) continue;

            SampleVoice.Sample s = sm[syl];
            float[] note;
            int lead;
            if (s != null && s.ok) {
                note = SampleVoice.singTuned(s, hz, len);
                lead = Math.min(s.vs, SR * 15 / 100);   // la consonne un peu avant le temps
            } else {
                // secours : syllabe rééchantillonnée à la hauteur voulue
                float[] x = cl[syl].x;
                double ratio = Math.max(0.5, Math.min(2.0, hz / cl[syl].f0));
                int n = Math.max(1, Math.min(len, (int) (x.length / ratio) - 1));
                note = new float[n];
                for (int i = 0; i < n; i++) note[i] = SampleVoice.cubic(x, i * ratio);
                lead = 0;
            }

            double e = 0;
            float pk = 1e-6f;
            for (float v : note) { e += v * v; pk = Math.max(pk, Math.abs(v)); }
            double g = SampleVoice.TARGET_RMS / (Math.sqrt(e / Math.max(1, note.length)) + 1e-9);
            g = Math.min(g, 0.95 / pk);

            int begin = start - lead;
            int fade = SR / 50;
            for (int i = 0; i < note.length; i++) {
                int o = begin + i;
                if (o < 0 || o >= out.length) continue;
                double env = Math.min(1.0, Math.min(i, note.length - 1 - i) / (double) fade);
                out[o] += (float) (note[i] * g * env);
            }
        }
        return out;
    }
}
