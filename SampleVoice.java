package com.solfege.master;

import android.content.Context;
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
 * Lecture mélodique avec la voix Google du téléphone (moteur « Synthèse vocale Google », français).
 *
 * Pour que la prononciation reste claire et sans bruit, la voix n'est JAMAIS déformée (ni étirée ni transposée
 * par traitement du signal) : GoogleVoice a fait prononcer chaque syllabe par le moteur Google lui-même à
 * 5 hauteurs et 3 vitesses. Pour chaque note, l'appli :
 *   1. choisit la hauteur Google la plus proche de la note (le pupitre est ramené par octaves entières près de la
 *      voix naturelle : l'harmonie est conservée) et corrige le petit écart restant (±3 demi-tons au plus) ;
 *   2. choisit la vitesse selon la durée de la note : normale (celle du cours) pour une note courte, lente ou très
 *      lente pour une note tenue, ce qui allonge naturellement la voyelle ;
 *   3. joue la syllabe entière « Do », « Ré »… avec sa consonne, au bon moment, puis se tait.
 * Une note répétée redit la syllabe. Tout se fait hors ligne.
 */
public final class SampleVoice {
    private SampleVoice() {}

    static final int SR = 22050;
    static final double TARGET_RMS = 0.22;

    /** Une syllabe prononcée par le moteur Google, nettoyée (silences retirés) et normalisée. */
    static final class Clip {
        float[] x;      // signal 22050 Hz mono
        double f0;      // hauteur de la voix (Hz), mesurée sur la version à vitesse normale
        int lead;       // durée de la consonne avant la voyelle (échantillons)
    }

    /** Résultat de l'analyse d'une syllabe (hauteur et début de la voyelle). */
    static final class Sample {
        float[] x;          // signal (22050 Hz, mono)
        int vs, ve;         // zone voisée (la voyelle) : [vs, ve]
        int c0, c1;         // cœur stable de la voyelle
        int[] marks;        // marques de hauteur (une par période) dans [vs, ve]
        double[] periods;   // période locale (en échantillons) à chaque marque
        double f0;          // hauteur médiane de l'enregistrement
        float gain;         // gain de normalisation
        boolean ok;
    }

    /** [vitesse][hauteur][syllabe] */
    private static Clip[][][] clips;

    // ---------------------------------------------------------------- chargement

    /** À appeler une fois au démarrage (MainActivity.onCreate). Sans effet si les fichiers sont absents. */
    public static synchronized void init(Context ctx) {
        if (clips != null) return;
        try {
            clips = loadAll(ctx);
        } catch (Throwable t) {
            clips = null;
        }
    }

    /** Recharge les syllabes (après le téléchargement ou le retrait de la voix Google). À appeler hors du thread principal. */
    public static synchronized void reload(Context ctx) {
        clips = null;
        init(ctx);
    }

    public static boolean available() {
        return clips != null;
    }

    private static Clip[][][] loadAll(Context ctx) throws Exception {
        int ns = GoogleVoice.RATES.length, np = GoogleVoice.LEVEL_ST.length, nl = GoogleVoice.NAMES.length;
        Clip[][][] out = new Clip[ns][np][nl];
        for (int sp = 0; sp < ns; sp++) {
            for (int pi = 0; pi < np; pi++) {
                for (int i = 0; i < nl; i++) {
                    File f = GoogleVoice.variantFile(ctx, sp, pi, i);
                    if (!f.exists()) return null;
                    InputStream src = new java.io.FileInputStream(f);
                    try {
                        float[] x = decodeAudio(ctx, readAll(src));
                        out[sp][pi][i] = makeClip(x, sp == 0, GoogleVoice.LEVEL_ST[pi]);
                    } finally {
                        try { src.close(); } catch (Throwable ignored) { }
                    }
                }
            }
        }
        // les versions lentes reprennent la hauteur et la consonne de la version normale du même niveau
        for (int sp = 1; sp < ns; sp++)
            for (int pi = 0; pi < np; pi++)
                for (int i = 0; i < nl; i++) {
                    out[sp][pi][i].f0 = out[0][pi][i].f0;
                    out[sp][pi][i].lead = out[0][pi][i].lead;
                }
        return out;
    }

    /** Retire les silences autour de la syllabe, normalise le volume et mesure la hauteur (version normale). */
    static Clip makeClip(float[] x0, boolean measure, int levelSt) {
        int win = SR / 200;   // 5 ms
        int nw = x0.length / win;
        double[] r = new double[Math.max(1, nw)];
        double mx = 1e-9;
        for (int w = 0; w < nw; w++) {
            double e = 0;
            for (int i = 0; i < win; i++) { double v = x0[w * win + i]; e += v * v; }
            r[w] = Math.sqrt(e / win);
            mx = Math.max(mx, r[w]);
        }
        int first = 0, last = Math.max(0, nw - 1);
        while (first < nw - 1 && r[first] < 0.04 * mx) first++;
        while (last > first && r[last] < 0.03 * mx) last--;
        int from = Math.max(0, first * win - SR / 400);
        int to = Math.min(x0.length, (last + 1) * win + SR / 100);
        if (to - from < SR / 20) { from = 0; to = x0.length; }
        float[] x = Arrays.copyOfRange(x0, from, to);
        // volume : même niveau pour toutes les syllabes, sans écrêtage
        double e = 0;
        float pk = 1e-6f;
        for (float v : x) { e += v * v; pk = Math.max(pk, Math.abs(v)); }
        double rms = Math.sqrt(e / Math.max(1, x.length)) + 1e-9;
        double g = Math.min(TARGET_RMS / rms, 0.9 / pk);
        for (int i = 0; i < x.length; i++) x[i] = (float) (x[i] * g);
        Clip c = new Clip();
        c.x = x;
        c.f0 = 190 * Math.pow(2.0, levelSt / 12.0);   // valeur de secours si la mesure échoue
        c.lead = 0;
        if (measure) {
            try {
                Sample s = analyze(x);
                if (s.ok) {
                    c.f0 = s.f0;
                    c.lead = Math.max(0, s.vs);
                }
            } catch (Throwable ignored) { }
        }
        return c;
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

    // ---------------------------------------------------------------- lecture de la mélodie

    /** Décalage (demi-tons) du centre de chaque pupitre par rapport à la hauteur naturelle de la voix : S, A, T, B. */
    static final double[] CENTER = {4, 0, -3, -6};
    /** Écart maximal souhaité (demi-tons) entre une note et la hauteur naturelle de la voix. */
    static final double MAX_ST = 11;

    /** Valeur de x à la position fractionnaire pos (interpolation cubique : pas de souffle ajouté). */
    static float cubic(float[] x, double pos) {
        int i = (int) Math.floor(pos);
        double t = pos - i;
        double p0 = x[Math.max(0, Math.min(x.length - 1, i - 1))], p1 = x[Math.max(0, Math.min(x.length - 1, i))];
        double p2 = x[Math.max(0, Math.min(x.length - 1, i + 1))], p3 = x[Math.max(0, Math.min(x.length - 1, i + 2))];
        return (float) (p1 + 0.5 * t * (p2 - p0 + t * (2 * p0 - 5 * p1 + 4 * p2 - p3 + t * (3 * (p1 - p2) + p3 - p0))));
    }

    /**
     * Rend une voix complète (voiceIndex : 0 = Soprano, 1 = Alto, 2 = Ténor, 3 = Basse).
     * Renvoie null si la voix Google n'est pas téléchargée.
     */
    public static float[] render(List<ScoreModel.PNote> notes, int voiceIndex, double beatSec, double totalBeats) {
        Clip[][][] cl = clips;
        if (cl == null) return null;
        int total = (int) Math.ceil((totalBeats * beatSec + 1.2) * SR);
        float[] out = new float[total];
        if (notes.isEmpty()) return out;
        if (voiceIndex == 3) { renderBass(cl, notes, beatSec, out); return out; }
        int np = GoogleVoice.LEVEL_ST.length;
        int mid = GoogleVoice.LEVEL_ST.length / 2;

        // hauteur naturelle de la voix du cours (médiane des 7 syllabes), en MIDI
        double[] fs = new double[7];
        for (int i = 0; i < 7; i++) fs[i] = cl[0][mid][i].f0;
        Arrays.sort(fs);
        double f0n = fs[3];
        double ref = 69 + 12 * Math.log(f0n / 440.0) / Math.log(2);

        // octaves entières à retirer/ajouter pour que le pupitre tombe près de sa zone, autour de la voix naturelle,
        // sans qu'aucune note ne sorte trop de la zone naturelle
        int[] ms = new int[notes.size()];
        for (int i = 0; i < ms.length; i++) ms[i] = notes.get(i).midi;
        Arrays.sort(ms);
        double med = ms[ms.length / 2];
        double center = CENTER[Math.max(0, Math.min(3, voiceIndex))];
        int k0 = (int) Math.round((center - (med - ref)) / 12.0);
        int k = k0;
        double bestCost = Double.MAX_VALUE;
        for (int kk = k0 - 1; kk <= k0 + 1; kk++) {
            double cost = 0.1 * Math.pow(med - ref + 12.0 * kk - center, 2);
            for (int m : ms) {
                double over = Math.abs(m - ref + 12.0 * kk) - MAX_ST;
                if (over > 0) cost += over * over;
            }
            if (cost < bestCost) { bestCost = cost; k = kk; }
        }

        for (ScoreModel.PNote pn : notes) {
            int syl = pn.syl >= 0 && pn.syl < 7 ? pn.syl : 3;
            double st = (pn.midi - ref) + 12.0 * k;
            st = Math.max(-MAX_ST - 3, Math.min(MAX_ST + 3, st));
            int start = (int) Math.round(pn.start * beatSec * SR);
            int noteLen = Math.max((int) Math.round(pn.dur * beatSec * SR) - (int) (0.03 * SR), (int) (0.14 * SR));
            if (start >= total) continue;

            // 1) hauteur Google la plus proche, puis petite correction (jamais plus de ±3 demi-tons)
            int pi = 0;
            double bestD = 1e9, bestSt = 0;
            for (int j = 0; j < np; j++) {
                double actual = 12 * Math.log(cl[0][j][syl].f0 / f0n) / Math.log(2);
                double d = Math.abs(actual - st);
                if (d < bestD) { bestD = d; pi = j; bestSt = actual; }
            }
            double resid = Math.max(-3, Math.min(3, st - bestSt));
            double ratio = Math.pow(2.0, resid / 12.0);

            // 2) vitesse : la plus rapide dont la durée suffit à remplir la note
            int sp = 0;
            while (sp < cl.length - 1 && cl[sp][pi][syl].x.length / ratio < 0.85 * noteLen) sp++;
            Clip c = cl[sp][pi][syl];

            // 3) on joue la syllabe entière, la consonne un peu avant le temps ; coupée proprement si la note est plus courte
            int lead = (int) (0.7 * c.lead / ratio);
            int begin = start - lead;
            int avail = noteLen + lead;
            int n = (int) Math.min(c.x.length / ratio, avail + 0.03 * SR);
            int fi = (int) (0.003 * SR);
            boolean cut = c.x.length / ratio > avail + 0.03 * SR;
            int fo = (int) ((cut ? 0.02 : 0.008) * SR);
            for (int i = 0; i < n; i++) {
                int o = begin + i;
                if (o < 0 || o >= total) continue;
                double pos = i * ratio;
                if (pos >= c.x.length - 1) break;
                double env = Math.min(1.0, i / (double) fi) * Math.min(1.0, (n - i) / (double) fo);
                out[o] += (float) (cubic(c.x, pos) * env);
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- basse bien grave

    /** Abaisse un peu le timbre (les formants) pour obtenir une couleur de voix d'homme. */
    private static final double BASS_TIMBRE = 0.86;

    /**
     * Basse : la voix est descendue période par période (PSOLA) jusqu'au registre grave (autour du sol 1, ~98 Hz),
     * et la voyelle est tenue pendant toute la durée de la note.
     */
    private static void renderBass(Clip[][][] cl, List<ScoreModel.PNote> notes, double beatSec, float[] out) {
        int[] ms = new int[notes.size()];
        for (int i = 0; i < ms.length; i++) ms[i] = notes.get(i).midi;
        Arrays.sort(ms);
        int shift = 12 * (int) Math.round((43 - ms[ms.length / 2]) / 12.0);   // octaves entières : la mélodie reste juste
        Sample[][] cache = new Sample[cl.length][7];

        for (ScoreModel.PNote pn : notes) {
            int syl = pn.syl >= 0 && pn.syl < 7 ? pn.syl : 3;
            int midi = pn.midi + shift;
            while (midi < 36) midi += 12;
            while (midi > 55) midi -= 12;
            double hz = 440.0 * Math.pow(2.0, (midi - 69) / 12.0);
            int start = (int) Math.round(pn.start * beatSec * SR);
            int len = Math.max((int) Math.round(pn.dur * beatSec * SR) - (int) (0.02 * SR), (int) (0.18 * SR));

            int sp = len > SR / 2 && cl.length > 1 ? 1 : 0;
            Sample s = cache[sp][syl];
            if (s == null) {
                float[] src = cl[sp][0][syl].x;        // la hauteur Google la plus basse
                float[] low = new float[(int) (src.length / BASS_TIMBRE) - 1];
                for (int i = 0; i < low.length; i++) low[i] = cubic(src, i * BASS_TIMBRE);
                s = cache[sp][syl] = analyze(low);
            }
            float[] note = s.ok ? sing(s, hz, len) : slowDown(s.x, hz / (cl[0][0][syl].f0), len);

            double e = 0;
            for (float v : note) e += v * v;
            double g = TARGET_RMS / (Math.sqrt(e / Math.max(1, note.length)) + 1e-9);
            float pk = 1e-6f;
            for (float v : note) pk = Math.max(pk, Math.abs(v));
            g = Math.min(g, 0.95 / pk);

            int begin = start - (s.ok ? Math.min(s.vs, SR / 10) : 0);   // la consonne un peu avant le temps
            int fade = SR / 50;
            for (int i = 0; i < note.length; i++) {
                int o = begin + i;
                if (o < 0 || o >= out.length) continue;
                double env = Math.min(1.0, Math.min(i, note.length - 1 - i) / (double) fade);
                out[o] += (float) (note[i] * g * env);
            }
        }
    }

    /** Chante la syllabe à la hauteur hz : consonne, puis voyelle tenue (aller-retour dans son cœur stable). */
    static float[] sing(Sample s, double hz, int len) {
        int head = s.vs;
        float[] y = new float[head + len];
        System.arraycopy(s.x, 0, y, 0, Math.min(head, y.length));
        double t = head;
        while (t < y.length) {
            double elapsed = (t - head) / SR;
            double src = s.vs + (t - head);
            if (src > s.c1) {
                double span = Math.max(1, s.c1 - s.c0);
                double p = (src - s.c1) % (2 * span);
                src = p < span ? s.c1 - p : s.c0 + (p - span);
            }
            int m = 0;
            while (m < s.marks.length - 1 && Math.abs(s.marks[m + 1] - src) <= Math.abs(s.marks[m] - src)) m++;
            int half = (int) Math.round(s.periods[m]);
            int center = (int) Math.round(t);
            for (int i = -half; i <= half; i++) {
                int a = s.marks[m] + i, o = center + i;
                if (a < 0 || a >= s.x.length || o < 0 || o >= y.length) continue;
                y[o] += (float) (s.x[a] * (0.5 + 0.5 * Math.cos(Math.PI * i / half)));
            }
            // léger vibrato après un court instant, comme un chanteur
            double vib = elapsed > 0.3 ? 0.008 * Math.sin(2 * Math.PI * 5.0 * elapsed) : 0;
            t += SR / (hz * (1 + vib));
        }
        return y;
    }

    /**
     * Comme sing(), mais réglée pour la justesse : chaque période est posée à la fraction d'échantillon près
     * (sinon la hauteur « tremble » de ±10 cents, surtout dans l'aigu) et le vibrato est très léger (±7 cents)
     * et s'installe doucement après 0,5 s, comme un chanteur qui tient sa note.
     */
    static float[] singTuned(Sample s, double hz, int len) {
        int head = s.vs;
        float[] y = new float[head + len];
        System.arraycopy(s.x, 0, y, 0, Math.min(head, y.length));
        double t = head;
        while (t < y.length) {
            double elapsed = (t - head) / SR;
            double src = s.vs + (t - head);
            if (src > s.c1) {
                double span = Math.max(1, s.c1 - s.c0);
                double p = (src - s.c1) % (2 * span);
                src = p < span ? s.c1 - p : s.c0 + (p - span);
            }
            int m = 0;
            while (m < s.marks.length - 1 && Math.abs(s.marks[m + 1] - src) <= Math.abs(s.marks[m] - src)) m++;
            int half = (int) Math.round(s.periods[m]);
            int c = (int) Math.floor(t);
            double fr = t - c;   // partie fractionnaire : la période suivante tombe exactement à t
            for (int i = -half - 1; i <= half + 1; i++) {
                double d = i - fr;
                if (Math.abs(d) > half) continue;
                double a = s.marks[m] + d;
                int o = c + i;
                if (a < 0 || a > s.x.length - 1 || o < 0 || o >= y.length) continue;
                y[o] += (float) (cubic(s.x, a) * (0.5 + 0.5 * Math.cos(Math.PI * d / half)));
            }
            double ramp = Math.min(1.0, Math.max(0.0, (elapsed - 0.5) / 0.5));
            double vib = 0.004 * ramp * Math.sin(2 * Math.PI * 5.0 * elapsed);
            t += SR / (hz * (1 + vib));
        }
        return y;
    }

    /** Secours si la voyelle n'a pas pu être analysée : lecture ralentie. */
    private static float[] slowDown(float[] x, double ratio, int len) {
        double r = Math.max(0.6, Math.min(1.0, ratio));
        float[] y = new float[Math.max(1, Math.min(len, (int) (x.length / r) - 1))];
        for (int i = 0; i < y.length; i++) y[i] = cubic(x, i * r);
        return y;
    }

    /** Pour les tests hors Android : fixe les jeux de syllabes. */
    static void setForTest(Clip[][][] c) {
        clips = c;
    }
}
