package com.solfege.master;

import android.content.Context;
import android.content.res.Resources;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Voix chantée à partir de VRAIES syllabes enregistrées (do, ré, mi, fa, sol, la, si).
 *
 * Les 7 fichiers sont dans res/raw : syl_f_do.wav … syl_f_si.wav (voix de femme) et/ou
 * syl_m_do.wav … syl_m_si.wav (voix d'homme). Pour chaque note, l'appli :
 *   1. joue la consonne d'attaque telle quelle (d, m, f, s…),
 *   2. change la hauteur et l'étire / la raccourcit sur la voyelle avec la méthode PSOLA
 *      (le timbre de la voix est conservé, seule la hauteur change),
 *   3. joue la fin naturelle du son si la note est assez longue.
 * Tout se fait hors ligne. Si aucun jeu complet de 7 fichiers n'existe, VoiceSynth garde l'ancienne voix de synthèse.
 */
public final class SampleVoice {
    private SampleVoice() {}

    private static final String[] NAMES = {"do", "re", "mi", "fa", "sol", "la", "si"};
    private static final int SR = 22050;
    private static final double TARGET_RMS = 0.22;

    /** Une syllabe enregistrée et son analyse. */
    static final class Sample {
        float[] x;          // signal (22050 Hz, mono)
        int vs, ve;         // zone voisée (la voyelle) : [vs, ve]
        int c0, c1;         // cœur stable de la voyelle (celui qu'on étire)
        int[] marks;        // marques de hauteur (une par période) dans [vs, ve]
        double[] periods;   // période locale (en échantillons) à chaque marque
        double f0;          // hauteur médiane de l'enregistrement
        float gain;         // gain de normalisation
        boolean ok;
    }

    private static Sample[] male;
    private static Sample[] female;

    // ---------------------------------------------------------------- chargement

    /** À appeler une fois au démarrage (MainActivity.onCreate). Sans effet si les fichiers sont absents. */
    public static synchronized void init(Context ctx) {
        if (male != null || female != null) return;
        try {
            male = loadSet(ctx, "m");
            female = loadSet(ctx, "f");
        } catch (Throwable t) {
            male = null;
            female = null;
        }
    }

    /** Recharge les syllabes (après le téléchargement ou le retrait de la voix Google). À appeler hors du thread principal. */
    public static synchronized void reload(Context ctx) {
        male = null;
        female = null;
        init(ctx);
    }

    public static boolean available() {
        return male != null || female != null;
    }

    private static Sample[] loadSet(Context ctx, String g) {
        Resources res = ctx.getResources();
        Sample[] set = new Sample[7];
        for (int i = 0; i < 7; i++) {
            // 1) syllabes de la voix Google téléchargées (prioritaires) ; 2) enregistrements fournis dans res/raw
            File gf = GoogleVoice.fileFor(ctx, g, i);
            InputStream src = null;
            try {
                if (gf.exists()) {
                    src = new java.io.FileInputStream(gf);
                } else {
                    int id = res.getIdentifier("syl_" + g + "_" + NAMES[i], "raw", ctx.getPackageName());
                    if (id == 0) return null;
                    src = res.openRawResource(id);
                }
                float[] x = decodeAudio(ctx, readAll(src));
                Sample s = analyze(x);
                if (!s.ok) return null;
                set[i] = s;
            } catch (Throwable t) {
                return null;
            } finally {
                try { if (src != null) src.close(); } catch (Throwable ignored) { }
            }
        }
        return set;
    }

    /** WAV lu directement ; tout autre format (m4a/AAC, AMR, 3gpp, ogg…) est décodé par Android (MediaCodec). */
    static float[] decodeAudio(Context ctx, byte[] data) throws Exception {
        if (data.length > 12 && data[0] == 'R' && data[1] == 'I' && data[2] == 'F' && data[3] == 'F') return readWav(data);
        File f = File.createTempFile("syl", ".bin", ctx.getCacheDir());
        MediaExtractor ex = new MediaExtractor();
        MediaCodec codec = null;
        try {
            try (FileOutputStream fo = new FileOutputStream(f)) { fo.write(data); }
            ex.setDataSource(f.getAbsolutePath());
            int track = -1;
            MediaFormat fmt = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat tf = ex.getTrackFormat(i);
                String mime = tf.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) { track = i; fmt = tf; break; }
            }
            if (track < 0) throw new IllegalArgumentException("aucune piste audio");
            ex.selectTrack(track);
            codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME));
            codec.configure(fmt, null, null, 0);
            codec.start();
            int rate = fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE) ? fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) : SR;
            int ch = fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT) ? fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 1;
            short[] pcm = new short[1 << 16];
            int np = 0;
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inDone = false, outDone = false;
            long guard = System.nanoTime() + 15_000_000_000L;
            while (!outDone && System.nanoTime() < guard) {
                if (!inDone) {
                    int ii = codec.dequeueInputBuffer(10000);
                    if (ii >= 0) {
                        ByteBuffer ib = codec.getInputBuffer(ii);
                        int n = ex.readSampleData(ib, 0);
                        if (n < 0) {
                            codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inDone = true;
                        } else {
                            codec.queueInputBuffer(ii, 0, n, ex.getSampleTime(), 0);
                            ex.advance();
                        }
                    }
                }
                int oi = codec.dequeueOutputBuffer(info, 10000);
                if (oi >= 0) {
                    ByteBuffer ob = codec.getOutputBuffer(oi);
                    if (ob != null && info.size > 0) {
                        ob.position(info.offset);
                        ob.limit(info.offset + info.size);
                        java.nio.ShortBuffer sb = ob.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer();
                        int cnt = sb.remaining();
                        if (np + cnt > pcm.length) pcm = Arrays.copyOf(pcm, Math.max(pcm.length * 2, np + cnt));
                        sb.get(pcm, np, cnt);
                        np += cnt;
                    }
                    codec.releaseOutputBuffer(oi, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outDone = true;
                } else if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = codec.getOutputFormat();
                    if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) ch = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                }
            }
            if (ch < 1) ch = 1;
            int frames = np / ch;
            if (frames < 1000) throw new IllegalStateException("décodage vide");
            float[] x = new float[frames];
            for (int i = 0; i < frames; i++) {
                int sum = 0;
                for (int c = 0; c < ch; c++) sum += pcm[i * ch + c];
                x[i] = sum / (32768f * ch);
            }
            if (rate == SR) return x;
            int n = (int) ((long) frames * SR / rate);
            float[] y = new float[n];
            for (int i = 0; i < n; i++) {
                double p = i * (double) rate / SR;
                int k = (int) p;
                double fr = p - k;
                float a = x[Math.min(k, frames - 1)], b = x[Math.min(k + 1, frames - 1)];
                y[i] = (float) (a + (b - a) * fr);
            }
            return y;
        } finally {
            try { if (codec != null) { codec.stop(); codec.release(); } } catch (Throwable ignored) {}
            ex.release();
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }

    private static byte[] readAll(InputStream in) throws java.io.IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] b = new byte[8192];
        int n;
        while ((n = in.read(b)) > 0) bo.write(b, 0, n);
        return bo.toByteArray();
    }

    /** Lit un WAV PCM 16 bits (mono ou stéréo) et le ramène à 22050 Hz mono. */
    static float[] readWav(byte[] d) {
        int pos = 12, rate = SR, ch = 1, bits = 16, dataOff = -1, dataLen = 0;
        while (pos + 8 <= d.length) {
            String id = new String(d, pos, 4);
            int len = (d[pos + 4] & 255) | (d[pos + 5] & 255) << 8 | (d[pos + 6] & 255) << 16 | (d[pos + 7] & 255) << 24;
            if (id.equals("fmt ")) {
                ch = (d[pos + 10] & 255) | (d[pos + 11] & 255) << 8;
                rate = (d[pos + 12] & 255) | (d[pos + 13] & 255) << 8 | (d[pos + 14] & 255) << 16 | (d[pos + 15] & 255) << 24;
                bits = (d[pos + 22] & 255) | (d[pos + 23] & 255) << 8;
            } else if (id.equals("data")) {
                dataOff = pos + 8;
                dataLen = Math.min(len < 0 ? Integer.MAX_VALUE : len, d.length - dataOff);
                break;
            }
            pos += 8 + len + (len & 1);
        }
        if (dataOff < 0 || bits != 16) throw new IllegalArgumentException("WAV 16 bits attendu");
        int frames = dataLen / (2 * ch);
        float[] x = new float[frames];
        for (int i = 0; i < frames; i++) {
            int sum = 0;
            for (int c = 0; c < ch; c++) {
                int o = dataOff + (i * ch + c) * 2;
                sum += (short) ((d[o] & 255) | (d[o + 1] << 8));
            }
            x[i] = sum / (32768f * ch);
        }
        if (rate == SR) return x;
        int n = (int) ((long) frames * SR / rate);
        float[] y = new float[n];
        for (int i = 0; i < n; i++) {
            double p = i * (double) rate / SR;
            int k = (int) p;
            double f = p - k;
            float a = x[Math.min(k, frames - 1)], b = x[Math.min(k + 1, frames - 1)];
            y[i] = (float) (a + (b - a) * f);
        }
        return y;
    }

    // ---------------------------------------------------------------- analyse

    private static final int WIN = 1024, HOP = 220;
    private static final int LAG_MIN = SR / 600, LAG_MAX = SR / 70;

    /** Autocorrélation normalisée : renvoie {lag, valeur} du meilleur candidat (le plus court parmi les quasi-égaux). */
    private static double[] pitchOf(float[] x, int from) {
        int n = Math.min(WIN, x.length - from - LAG_MAX);
        if (n < 400) return new double[]{0, 0};
        double mean = 0;
        for (int i = 0; i < n + LAG_MAX; i++) mean += x[from + i];
        mean /= (n + LAG_MAX);
        double e0 = 0;
        for (int i = 0; i < n; i++) { double v = x[from + i] - mean; e0 += v * v; }
        if (e0 < 1e-9) return new double[]{0, 0};
        double[] ac = new double[LAG_MAX + 2];
        for (int lag = LAG_MIN - 1; lag <= LAG_MAX + 1; lag++) {
            double s = 0, e1 = 0;
            for (int i = 0; i < n; i++) {
                double a = x[from + i] - mean, b = x[from + i + lag] - mean;
                s += a * b;
                e1 += b * b;
            }
            ac[lag] = s / Math.sqrt(e0 * e1 + 1e-12);
        }
        double best = 0;
        for (int lag = LAG_MIN; lag <= LAG_MAX; lag++) best = Math.max(best, ac[lag]);
        for (int lag = LAG_MIN; lag <= LAG_MAX; lag++) {
            if (ac[lag] >= 0.88 * best && ac[lag] >= ac[lag - 1] && ac[lag] >= ac[lag + 1]) {
                double a = ac[lag - 1], b = ac[lag], c = ac[lag + 1];
                double den = a - 2 * b + c;
                double off = Math.abs(den) < 1e-9 ? 0 : 0.5 * (a - c) / den;
                return new double[]{lag + off, b};
            }
        }
        return new double[]{0, 0};
    }

    static Sample analyze(float[] x0) {
        Sample s = new Sample();
        float[] x = x0.clone();
        s.x = x;
        int nf = Math.max(0, (x.length - WIN - LAG_MAX) / HOP);
        if (nf < 8) return s;

        double[] rms = new double[nf], lag = new double[nf], cor = new double[nf];
        double maxRms = 1e-9;
        for (int f = 0; f < nf; f++) {
            int a = f * HOP;
            double e = 0;
            for (int i = 0; i < HOP * 2; i++) e += x[a + i] * x[a + i];
            rms[f] = Math.sqrt(e / (HOP * 2));
            maxRms = Math.max(maxRms, rms[f]);
        }
        for (int f = 0; f < nf; f++) {
            if (rms[f] < 0.2 * maxRms) continue;
            double[] p = pitchOf(x, f * HOP);
            lag[f] = p[0];
            cor[f] = p[1];
        }
        // trames voisées : bonne périodicité, sans contrainte de hauteur pour l'instant
        boolean[] cand = new boolean[nf];
        for (int f = 0; f < nf; f++) cand[f] = cor[f] > 0.55 && lag[f] > 0 && rms[f] > 0.2 * maxRms;

        // on découpe en plages de hauteur continue (saut > 12 % entre deux trames = nouvelle plage),
        // puis on garde la plage la plus « lourde » (durée × énergie) : c'est la voyelle
        int bestA = -1, bestB = -1;
        double bestScore = 0;
        int ra = -1;
        double sc = 0;
        for (int f = 0; f <= nf; f++) {
            boolean cont = f < nf && cand[f] && (ra < 0 || Math.abs(lag[f] / lag[f - 1] - 1) < 0.12 && cand[f - 1]);
            if (cont) {
                if (ra < 0) { ra = f; sc = 0; }
                sc += rms[f];
            } else {
                if (ra >= 0 && sc > bestScore) { bestScore = sc; bestA = ra; bestB = f - 1; }
                ra = -1;
                sc = 0;
                if (f < nf && cand[f]) { ra = f; sc = rms[f]; }
            }
        }
        if (bestA < 0 || bestB - bestA < 6) return s;
        boolean[] v = new boolean[nf];
        List<Double> lags = new ArrayList<>();
        for (int f = bestA; f <= bestB; f++) { v[f] = true; lags.add(lag[f]); }
        double[] sorted = new double[lags.size()];
        for (int i = 0; i < sorted.length; i++) sorted[i] = lags.get(i);
        Arrays.sort(sorted);
        double medLag = sorted[sorted.length / 2];
        s.f0 = SR / medLag;
        s.vs = bestA * HOP + WIN / 2 - HOP;           // centre de la fenêtre d'analyse
        s.ve = bestB * HOP + WIN / 2 + HOP;
        s.vs = Math.max(0, Math.min(s.vs, x.length - 2));
        s.ve = Math.min(x.length - 1, s.ve);

        // période locale par trame (interpolée), pour suivre un enregistrement qui glisse un peu
        double[] loc = new double[nf];
        for (int f = 0; f < nf; f++) loc[f] = v[f] ? lag[f] : 0;
        double last = medLag;
        for (int f = 0; f < nf; f++) { if (loc[f] > 0) last = loc[f]; else loc[f] = last; }

        // signal passe-bas (≈ fondamentale seule) pour des marques stables
        int w = Math.max(3, (int) Math.round(SR / (1.2 * s.f0)));
        float[] lp = boxTwice(x, w);

        List<Integer> mk = new ArrayList<>();
        List<Double> pr = new ArrayList<>();
        int first = s.vs;
        int span = (int) Math.round(medLag * 1.1);
        int m = first;
        float bv = -1e9f;
        for (int i = first; i < Math.min(x.length, first + span); i++) if (lp[i] > bv) { bv = lp[i]; m = i; }
        while (m <= s.ve) {
            mk.add(m);
            int fr = Math.max(0, Math.min(nf - 1, (m - WIN / 2) / HOP));
            double T = loc[fr];
            pr.add(T);
            int lo = (int) Math.round(m + 0.8 * T), hi = (int) Math.round(m + 1.2 * T);
            if (hi >= x.length - 1) break;
            int nm = lo;
            float nb = -1e9f;
            for (int i = lo; i <= hi; i++) if (lp[i] > nb) { nb = lp[i]; nm = i; }
            m = nm;
        }
        if (mk.size() < 6) return s;
        s.marks = new int[mk.size()];
        s.periods = new double[mk.size()];
        for (int i = 0; i < s.marks.length; i++) {
            s.marks[i] = mk.get(i);
            // période locale = écart moyen entre voisines
            int a0 = Math.max(0, i - 1), b0 = Math.min(s.marks.length - 1, i + 1);
            double p = b0 > a0 ? (s.marks[b0] - s.marks[a0]) / (double) (b0 - a0) : pr.get(i);
            s.periods[i] = Math.max(p, 20);
        }
        s.vs = s.marks[0];
        s.ve = s.marks[s.marks.length - 1];

        // cœur stable : le milieu de la voyelle
        int L = s.ve - s.vs;
        s.c0 = s.vs + (int) (L * 0.25);
        s.c1 = s.ve - (int) (L * 0.25);
        if (s.c1 - s.c0 < (int) (0.06 * SR)) {
            int mid = (s.vs + s.ve) / 2;
            s.c0 = Math.max(s.vs, mid - (int) (0.03 * SR));
            s.c1 = Math.min(s.ve, mid + (int) (0.03 * SR));
        }

        double e = 0;
        int n = 0;
        for (int i = s.vs; i < s.ve; i++) { e += x[i] * x[i]; n++; }
        double r = Math.sqrt(e / Math.max(1, n)) + 1e-9;
        s.gain = (float) (TARGET_RMS / r);
        s.ok = true;
        return s;
    }

    private static float[] boxTwice(float[] x, int w) {
        return box(box(x, w), w);
    }

    private static float[] box(float[] x, int w) {
        float[] y = new float[x.length];
        double acc = 0;
        int h = w / 2;
        for (int i = 0; i < x.length + h; i++) {
            if (i < x.length) acc += x[i];
            if (i - w >= 0) acc -= x[i - w];
            int o = i - h;
            if (o >= 0 && o < x.length) y[o] = (float) (acc / w);
        }
        return y;
    }

    // ---------------------------------------------------------------- synthèse

    /** Ajoute une note dans out (et wsum, la somme des fenêtres, pour normaliser). */
    static void renderNote(float[] out, int startBeat, Sample s, double f0Target, int noteLen, double shift) {
        int A = s.vs;                                   // consonne d'attaque (non voisée)
        int T = Math.max(0, s.x.length - s.ve);         // fin naturelle
        int lead = (int) (A * 0.7);                     // la consonne tombe avant le temps
        int begin = startBeat - lead;
        int avail = noteLen + lead;                     // durée totale à remplir à partir de « begin »
        int minV = (int) (0.12 * SR);
        int tail = T;
        if (avail - A - tail < minV) tail = 0;
        int Dv = Math.max(minV, avail - A - tail);
        float g = s.gain;

        // 1) consonne telle quelle (avec une courte entrée en fondu)
        int fi = (int) (0.004 * SR), fo = (int) (0.010 * SR);
        for (int i = 0; i < A; i++) {
            int o = begin + i;
            if (o < 0 || o >= out.length) continue;
            double env = Math.min(1.0, i / (double) fi) * Math.min(1.0, (A - i) / (double) fo);
            out[o] += (float) (s.x[i] * g * env);
        }

        // 2) voyelle : PSOLA
        int base = begin + A;
        int len = s.ve - s.vs;
        int head = s.c0 - s.vs, tl = s.ve - s.c1, core = Math.max(1, s.c1 - s.c0);
        double ts = 0;
        float[] buf = new float[Dv + 4 * SR / 50 + 64];
        float[] ws = new float[buf.length];
        int pad = SR / 100;                              // marge à gauche pour les fenêtres
        while (ts < Dv) {
            // hauteur cible avec léger vibrato, qui s'installe après 0,25 s
            double tsec = ts / SR;
            double vib = 1.0 + 0.006 * Math.min(1.0, Math.max(0, (tsec - 0.2) / 0.3)) * Math.sin(2 * Math.PI * 5.3 * tsec);
            double Ts = SR / (f0Target * vib);

            // temps d'analyse correspondant
            double tau;
            if (Dv <= head + tl) {
                tau = s.vs + ts * len / (double) Dv;
            } else if (ts < head) {
                tau = s.vs + ts;
            } else if (ts > Dv - tl) {
                tau = s.c1 + (ts - (Dv - tl));
            } else {
                double u = (ts - head) % (2.0 * core);
                tau = s.c0 + (u < core ? u : 2.0 * core - u);
            }
            // marque d'analyse la plus proche
            int k = nearestMark(s.marks, tau);
            double Ta = s.periods[k];
            double Wo = Ta;
            if (Ts > 1.9 * Ta) Wo = Ts * 0.55;           // on baisse beaucoup la hauteur : fenêtre plus large
            int W = (int) Math.ceil(Wo);
            int centre = (int) Math.round(ts) + pad;
            for (int u = -W; u <= W; u++) {
                int o = centre + u;
                if (o < 0 || o >= buf.length) continue;
                double pos = s.marks[k] + u * shift;
                int p0 = (int) Math.floor(pos);
                if (p0 < 0 || p0 + 1 >= s.x.length) continue;
                double fr = pos - p0;
                double val = s.x[p0] + (s.x[p0 + 1] - s.x[p0]) * fr;
                double win = 0.5 + 0.5 * Math.cos(Math.PI * u / (double) W);
                buf[o] += (float) (val * win);
                ws[o] += (float) win;
            }
            ts += Ts;
        }
        // normalisation par la somme des fenêtres + enveloppe
        int rel = Math.min(Dv, (int) (0.05 * SR));
        int atk = (int) (0.006 * SR);
        for (int i = 0; i < Dv; i++) {
            int o = base + i;
            if (o < 0 || o >= out.length) continue;
            double w = Math.max(ws[i + pad], 0.35);
            double env = Math.min(1.0, i / (double) Math.max(1, atk));
            if (tail == 0) env *= Math.min(1.0, (Dv - i) / (double) Math.max(1, rel));
            out[o] += (float) (buf[i + pad] / w * g * env);
        }

        // 3) fin naturelle du son
        if (tail > 0) {
            int tb = base + Dv;
            int cf = (int) (0.01 * SR);
            for (int i = 0; i < tail; i++) {
                int o = tb + i;
                if (o < 0 || o >= out.length) continue;
                double env = Math.min(1.0, i / (double) cf) * Math.min(1.0, (tail - i) / (double) (0.02 * SR));
                out[o] += (float) (s.x[s.ve + i] * g * env);
            }
        }
    }

    private static int nearestMark(int[] marks, double tau) {
        int lo = 0, hi = marks.length - 1;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (marks[mid] < tau) lo = mid + 1; else hi = mid;
        }
        if (lo > 0 && Math.abs(marks[lo - 1] - tau) <= Math.abs(marks[lo] - tau)) lo--;
        return lo;
    }

    /** Rend une voix complète. Renvoie null si aucun enregistrement n'est disponible (on garde alors la synthèse). */
    public static float[] render(List<ScoreModel.PNote> notes, boolean wantFemale, double beatSec, double totalBeats) {
        Sample[] set;
        double shift = 1.0;
        if (wantFemale) {
            if (female != null) set = female;
            else if (male != null) { set = male; shift = 1.17; }
            else return null;
        } else {
            if (male != null) set = male;
            else if (female != null) { set = female; shift = 0.86; }
            else return null;
        }
        int total = (int) Math.ceil((totalBeats * beatSec + 1.2) * SR);
        float[] out = new float[total];
        for (ScoreModel.PNote pn : notes) {
            int syl = pn.syl >= 0 && pn.syl < 7 ? pn.syl : 3;
            double f0 = VoiceSynth.midiToHz(pn.midi);
            int start = (int) Math.round(pn.start * beatSec * SR);
            int len = (int) Math.round(pn.dur * beatSec * SR) - (int) (0.03 * SR);
            len = Math.max(len, (int) (0.14 * SR));
            if (start >= total) continue;
            renderNote(out, start, set[syl], f0, len, shift);
        }
        return out;
    }

    /** Pour les tests hors Android : fixe les jeux de syllabes. */
    static void setForTest(Sample[] m, Sample[] f) {
        male = m;
        female = f;
    }
}
