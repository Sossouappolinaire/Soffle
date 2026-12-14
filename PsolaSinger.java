package com.solfege.master;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Transforme un court extrait de voix PARLÉE (une syllabe renvoyée par l'API de synthèse vocale)
 * en voix CHANTÉE : la hauteur est portée à celle de la note et la durée à celle de la note,
 * par la méthode PSOLA (grains d'une période, recollés à l'écart voulu). Le timbre de la voix
 * (formants, donc homme / femme) est conservé. Aucune dépendance Android.
 *
 * Une syllabe = consonne d'attaque (copiée telle quelle) + voyelle (voisée, étirée par PSOLA).
 * Pour les notes longues, la partie stable de la voyelle est parcourue aller-retour (pas de « bégaiement »).
 */
public final class PsolaSinger {
    private PsolaSinger() {}

    public static final int SR = VoiceSynth.SR;
    private static final double TARGET_RMS = 0.22;

    /** Extrait analysé : prêt à être chanté sur n'importe quelle hauteur. */
    public static final class Analysed {
        float[] x;            // signal mono à SR
        int ts, vs, ve;       // début utile, début et fin de la partie voisée (indices dans x)
        int susA, susB;       // zone stable de la voyelle
        int[] marks;          // marques de hauteur (indices dans x)
        double[] localT;      // période locale à chaque marque (échantillons)
        double f0;            // hauteur médiane (Hz)
        double maxT;
        public boolean valid() { return marks != null && marks.length >= 3 && f0 > 0; }
        public double f0() { return f0; }
        /** Durée (échantillons) de la consonne placée avant le temps de la note. */
        public int onsetSamples() { return vs - ts; }
    }

    // ------------------------------------------------------------ WAV

    public static final class Pcm {
        public float[] data;
        public int rate;
    }

    /** Décode un WAV (PCM 16 bits ou flottant 32 bits), mono ou plus, et ramène à SR en mono. */
    public static Pcm decodeWav(byte[] b) throws Exception {
        if (b == null || b.length < 44 || b[0] != 'R' || b[1] != 'I' || b[2] != 'F' || b[3] != 'F')
            throw new Exception("audio reçu dans un format inattendu (WAV attendu)");
        int pos = 12, fmt = 1, ch = 1, rate = 24000, bits = 16, dataOff = -1, dataLen = 0;
        while (pos + 8 <= b.length) {
            String id = new String(b, pos, 4, "US-ASCII");
            long len = le32(b, pos + 4);
            int body = pos + 8;
            if (id.equals("fmt ")) {
                fmt = le16(b, body);
                ch = Math.max(1, le16(b, body + 2));
                rate = (int) le32(b, body + 4);
                bits = le16(b, body + 14);
                if (fmt == 0xFFFE && len >= 26) fmt = le16(b, body + 24);   // WAVE_FORMAT_EXTENSIBLE
            } else if (id.equals("data")) {
                dataOff = body;
                dataLen = (int) Math.min(len, b.length - body);
                if (len == 0xFFFFFFFFL || len == 0) dataLen = b.length - body;   // flux de longueur inconnue
                break;
            }
            pos = (int) Math.min((long) b.length, body + len + (len & 1));
        }
        if (dataOff < 0) throw new Exception("audio reçu sans données");
        int bytes = bits / 8;
        if (!((fmt == 1 && bits == 16) || (fmt == 3 && bits == 32)))
            throw new Exception("WAV non pris en charge (format " + fmt + ", " + bits + " bits)");
        int frames = dataLen / (bytes * ch);
        float[] mono = new float[frames];
        for (int i = 0; i < frames; i++) {
            double s = 0;
            for (int c = 0; c < ch; c++) {
                int o = dataOff + (i * ch + c) * bytes;
                if (fmt == 1) s += (short) ((b[o] & 0xFF) | (b[o + 1] << 8)) / 32768.0;
                else s += Float.intBitsToFloat((b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8) | ((b[o + 2] & 0xFF) << 16) | (b[o + 3] << 24));
            }
            mono[i] = (float) (s / ch);
        }
        Pcm p = new Pcm();
        p.data = resample(mono, rate, SR);
        p.rate = SR;
        return p;
    }

    private static int le16(byte[] b, int o) { return (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8); }
    private static long le32(byte[] b, int o) {
        return (b[o] & 0xFFL) | ((b[o + 1] & 0xFFL) << 8) | ((b[o + 2] & 0xFFL) << 16) | ((b[o + 3] & 0xFFL) << 24);
    }

    public static float[] resample(float[] in, int from, int to) {
        if (from == to) return in;
        float[] src = in;
        if (from > to) {   // filtre passe-bas simple (moyenne glissante) avant de sous-échantillonner
            int w = Math.max(1, (int) Math.round(from / (double) to));
            src = new float[in.length];
            double acc = 0;
            for (int i = 0; i < in.length; i++) {
                acc += in[i];
                if (i >= w) acc -= in[i - w];
                src[i] = (float) (acc / Math.min(w, i + 1));
            }
        }
        int n = (int) ((long) in.length * to / from);
        float[] out = new float[n];
        double step = from / (double) to;
        for (int i = 0; i < n; i++) {
            double p = i * step;
            int k = (int) p;
            double f = p - k;
            float a = src[Math.min(k, src.length - 1)], c = src[Math.min(k + 1, src.length - 1)];
            out[i] = (float) (a + (c - a) * f);
        }
        return out;
    }

    // ------------------------------------------------------------ analyse

    public static Analysed analyse(float[] in) {
        Analysed a = new Analysed();
        int n = in.length;
        if (n < SR / 20) { a.x = in; return a; }
        // enlever le décalage continu
        double mean = 0;
        for (float v : in) mean += v;
        mean /= n;
        float[] x = new float[n];
        for (int i = 0; i < n; i++) x[i] = (float) (in[i] - mean);
        a.x = x;

        // énergie par tranches de 5 ms → début et fin utiles
        int blk = SR / 200;
        int nb = n / blk;
        double[] e = new double[nb];
        double emax = 0;
        for (int b = 0; b < nb; b++) {
            double s = 0;
            for (int i = b * blk; i < (b + 1) * blk; i++) s += x[i] * x[i];
            e[b] = Math.sqrt(s / blk);
            emax = Math.max(emax, e[b]);
        }
        if (emax < 1e-4) return a;
        int first = 0, last = nb - 1;
        while (first < nb && e[first] < 0.07 * emax) first++;   // saute le souffle et le bruit de fond d'avant la syllabe
        while (last > first && e[last] < 0.03 * emax) last--;
        a.ts = Math.max(0, (first - 2) * blk);
        int tEnd = Math.min(n, (last + 3) * blk);

        // suivi de hauteur par autocorrélation normalisée (pas de 10 ms, fenêtre de 32 ms)
        int W = (int) (0.032 * SR), H = SR / 100;
        int minLag = SR / 450, maxLag = SR / 75;
        int nf = Math.max(0, (n - W - maxLag) / H);
        double[] per = new double[nf];
        double[] rms = new double[nf];
        double rmax = 0;
        for (int f = 0; f < nf; f++) {
            int s0 = f * H;
            double e0 = 0;
            for (int i = 0; i < W; i++) e0 += x[s0 + i] * x[s0 + i];
            rms[f] = Math.sqrt(e0 / W);
            rmax = Math.max(rmax, rms[f]);
        }
        double[] r = new double[maxLag + 2];
        for (int f = 0; f < nf; f++) {
            if (rms[f] < 0.15 * rmax) continue;
            int s0 = f * H;
            double e0 = 0;
            for (int i = 0; i < W; i++) e0 += x[s0 + i] * x[s0 + i];
            double el = 0;
            for (int i = 0; i < W; i++) el += x[s0 + minLag + i] * x[s0 + minLag + i];
            double best = 0;
            for (int lag = minLag; lag <= maxLag; lag++) {
                double c = 0;
                for (int i = 0; i < W; i++) c += x[s0 + i] * x[s0 + i + lag];
                r[lag] = c / Math.sqrt(e0 * el + 1e-12);
                best = Math.max(best, r[lag]);
                // énergie du segment décalé, mise à jour glissante
                int o1 = s0 + lag, o2 = s0 + lag + W;
                el += x[o2] * x[o2] - x[o1] * x[o1];
                if (el < 0) el = 0;
            }
            if (best < 0.6) continue;
            int pick = -1;
            for (int lag = minLag + 1; lag < maxLag; lag++) {
                if (r[lag] >= 0.88 * best && r[lag] >= r[lag - 1] && r[lag] >= r[lag + 1]) { pick = lag; break; }
            }
            if (pick < 0) continue;
            double d = r[pick - 1], m = r[pick], u = r[pick + 1];
            double den = d - 2 * m + u;
            per[f] = pick + (Math.abs(den) > 1e-9 ? 0.5 * (d - u) / den : 0);
        }
        // plus longue suite de tranches voisées
        int bestS = -1, bestL = 0, curS = -1;
        for (int f = 0; f <= nf; f++) {
            boolean v = f < nf && per[f] > 0;
            if (v && curS < 0) curS = f;
            if (!v && curS >= 0) {
                if (f - curS > bestL) { bestL = f - curS; bestS = curS; }
                curS = -1;
            }
        }
        if (bestL < 4) return a;   // pas assez de voyelle voisée
        double[] pr = Arrays.copyOfRange(per, bestS, bestS + bestL);
        double[] sorted = pr.clone();
        Arrays.sort(sorted);
        double med = sorted[sorted.length / 2];
        for (int i = 0; i < pr.length; i++) if (Math.abs(pr[i] - med) > 0.25 * med) pr[i] = med;   // sauts d'octave
        for (int i = 1; i + 1 < pr.length; i++) pr[i] = (pr[i - 1] + 2 * pr[i] + pr[i + 1]) / 4;   // lissage
        a.f0 = SR / med;
        a.maxT = 0;
        for (double v : pr) a.maxT = Math.max(a.maxT, v);

        int c0 = bestS * H + W / 2;
        a.vs = Math.max(a.ts, c0 - H / 2);
        a.ve = Math.min(tEnd, (bestS + bestL - 1) * H + W / 2 + H / 2);
        if (a.ve - a.vs < 4 * med) return a;

        // marques de hauteur : crêtes successives espacées de la période locale
        List<Integer> mk = new ArrayList<>();
        List<Double> lt = new ArrayList<>();
        int p = argMax(x, a.vs, (int) Math.min(a.ve, a.vs + 1.2 * pr[0]));
        while (p < a.ve - 0.5 * med) {
            double t = localPeriod(pr, p, bestS, H, W);
            mk.add(p);
            lt.add(t);
            int nx = (int) Math.round(p + t);
            int lo = (int) Math.round(nx - 0.25 * t), hi = (int) Math.round(nx + 0.25 * t);
            int q = argMax(x, Math.max(lo, p + 1), Math.min(hi, n - 1));
            if (q <= p + 0.5 * t) q = nx;
            p = q;
        }
        if (mk.size() < 3) return a;
        a.marks = new int[mk.size()];
        a.localT = new double[mk.size()];
        for (int i = 0; i < a.marks.length; i++) { a.marks[i] = mk.get(i); a.localT[i] = lt.get(i); }
        // zone stable : de 35 % à 75 % de la partie voisée (au moins 3 périodes)
        int len = a.ve - a.vs;
        a.susA = a.vs + (int) (0.35 * len);
        a.susB = a.vs + (int) (0.75 * len);
        if (a.susB - a.susA < 3 * med) {
            a.susA = a.vs + len / 4;
            a.susB = Math.min(a.ve, a.susA + (int) Math.max(3 * med, len / 2.0));
        }
        return a;
    }

    private static int argMax(float[] x, int lo, int hi) {
        lo = Math.max(0, lo);
        hi = Math.min(x.length - 1, hi);
        int best = lo;
        for (int i = lo; i <= hi; i++) if (x[i] > x[best]) best = i;
        return best;
    }

    private static double localPeriod(double[] pr, int pos, int firstFrame, int H, int W) {
        int f = (pos - W / 2) / H - firstFrame;
        return pr[Math.max(0, Math.min(pr.length - 1, f))];
    }

    // ------------------------------------------------------------ rendu

    /**
     * Rend la syllabe chantée à la hauteur {@code targetHz}. La voyelle (voisée) dure {@code voicedLen}
     * échantillons ; la consonne d'attaque (a.onsetSamples()) vient AVANT : le tableau rendu mesure
     * onset + voicedLen, la voyelle commençant à l'indice onset.
     */
    public static float[] render(Analysed a, double targetHz, int voicedLen) {
        int P = a.vs - a.ts;
        int M = (int) (a.maxT * 3) + 16;
        float[] buf = new float[P + voicedLen + 2 * M];
        int fadeIn = Math.min(P / 2, SR / 150), fadeOut = Math.min(P / 2, SR / 500);
        for (int i = 0; i < P; i++) {
            double g = 0.75;   // consonne un peu en retrait : moins de souffle autour de la voyelle
            if (i < fadeIn) g *= i / (double) Math.max(1, fadeIn);
            if (P - i < fadeOut) g *= (P - i) / (double) Math.max(1, fadeOut);
            buf[M + i] = (float) (a.x[a.ts + i] * g);
        }
        double vlen = a.ve - a.vs;
        double A = a.susA - a.vs, S = Math.max(1, a.susB - a.susA), R = a.ve - a.susB;
        // Tempo lent : la voyelle entière est ralentie (attaque, milieu et fin étirés ensemble, jusqu'à 3 fois),
        // le reste de la note étant tenu au milieu. Le son se prononce donc lentement jusqu'à sa fin.
        double stretch = Math.max(1.0, Math.min(3.0, voicedLen / vlen));
        double ts = 0;
        int base = M + P;
        while (ts < voicedLen) {
            double hz = targetHz;
            if (voicedLen > 0.6 * SR)   // vibrato léger sur les notes longues
                hz *= 1.0 + 0.006 * Math.min(1.0, ts / (0.3 * SR)) * Math.sin(2 * Math.PI * 5.3 * ts / SR);
            double Ts = SR / hz;
            double ta;
            if (voicedLen <= vlen) ta = ts * vlen / voicedLen;
            else if (ts < A * stretch) ta = ts / stretch;                                   // attaque ralentie
            else if (ts > voicedLen - R * stretch) ta = vlen - (voicedLen - ts) / stretch;  // fin ralentie
            else {
                // milieu tenu : on reste presque sur place (quelques périodes de part et d'autre du centre de la zone
                // stable, mouvement très lent) pour que la voyelle soit continue, sans « bégaiement » ni rebond audible
                double amp = Math.min(S / 2.0, 3.0 * SR / a.f0);
                ta = A + S / 2.0 + amp * Math.sin(2 * Math.PI * ts / (1.3 * SR));
            }
            int k = nearest(a.marks, a.vs + (int) Math.round(ta));
            double Ta = a.localT[k];
            int half = (int) Math.round(Ta);   // grain = 2 périodes, tant que la hauteur ne descend pas de plus d'une octave
            int center = a.marks[k];
            int dst = base + (int) Math.round(ts);
            for (int j = -half; j <= half; j++) {
                int si = center + j, di = dst + j;
                if (si < 0 || si >= a.x.length || di < 0 || di >= buf.length) continue;
                double w = 0.5 * (1 + Math.cos(Math.PI * j / (half + 1)));
                buf[di] += (float) (a.x[si] * w);
            }
            ts += Ts;
        }
        float[] out = Arrays.copyOfRange(buf, M, M + P + voicedLen);
        // enveloppe de la voyelle : attaque courte, relâchement
        int atk = Math.min(voicedLen / 4, (int) (0.004 * SR));   // Règle timbres : fondu d'entrée 4 ms
        int rel = Math.min(voicedLen / 2, (int) (0.04 * SR));    // Règle timbres : fondu de sortie 40 ms
        double sum = 0;
        int cnt = 0;
        for (int i = 0; i < voicedLen; i++) {
            double g = 1.0;
            if (i < atk) g = i / (double) Math.max(1, atk);
            if (voicedLen - i < rel) g = Math.min(g, (voicedLen - i) / (double) rel);
            out[P + i] *= (float) g;
            sum += (double) out[P + i] * out[P + i];
            cnt++;
        }
        // filtre passe-haut à 80 Hz : supprime les grondements graves autour des notes
        double alpha = (1.0 / (2 * Math.PI * 80)) / ((1.0 / (2 * Math.PI * 80)) + 1.0 / SR);
        double yPrev = 0, xPrev = 0;
        for (int i = 0; i < out.length; i++) {
            double xi = out[i];
            double yi = alpha * (yPrev + xi - xPrev);
            xPrev = xi;
            yPrev = yi;
            out[i] = (float) yi;
        }
        sum = 0;
        for (int i = 0; i < voicedLen; i++) sum += (double) out[P + i] * out[P + i];
        double rmsV = Math.sqrt(sum / Math.max(1, cnt)) + 1e-9;
        float gain = (float) (TARGET_RMS / rmsV);
        for (int i = 0; i < out.length; i++) out[i] *= gain;
        return out;
    }

    private static int nearest(int[] marks, int pos) {
        int lo = 0, hi = marks.length - 1;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (marks[mid] < pos) lo = mid + 1; else hi = mid;
        }
        if (lo > 0 && Math.abs(marks[lo - 1] - pos) <= Math.abs(marks[lo] - pos)) lo--;
        return lo;
    }
}
