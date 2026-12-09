package com.solfege.master;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Lecture optique simplifiée d'une partition imprimée (portées, notes, clés).
 * Aucune dépendance Android : travaille sur un tableau de niveaux de gris.
 * Limites : notes seules (pas d'altérations, de points, de silences ni de liaisons).
 */
public final class ScoreOmr {
    private ScoreOmr() {}

    /** Numéro diatonique (Do = 0, octave*7 + degré) de la ligne du bas, selon la clé. */
    public static final int CLEF_G2 = 30, CLEF_G2_8 = 23, CLEF_F4 = 18,
            CLEF_C1 = 28, CLEF_C2 = 26, CLEF_C3 = 24, CLEF_C4 = 22;

    public static final class Head {
        public int x, y, pos;          // pos = demi-interlignes au-dessus de la ligne du bas
        public double beats = 1;
        public boolean hollow;
    }

    public static final class Staff {
        public final double[] lineY = new double[5];   // 0 = ligne du haut
        public final int[] lineY0 = new int[5], lineY1 = new int[5];
        public double space;
        public int left, right;
        public int clefBase = CLEF_G2;
        public final List<Head> heads = new ArrayList<>();
        public double top() { return lineY[0]; }
        public double bottom() { return lineY[4]; }
    }

    public static final class Analysis {
        public int w, h;
        public int[] gray;
        public double skewDeg;
        public final List<Staff> staves = new ArrayList<>();
    }

    /** Nombre de portées par système le plus probable (4 = S A T B, 2 = S+A / T+B). */
    public static int guessPerSystem(int n) {
        if (n <= 0) return 1;
        if (n % 4 == 0) return 4;
        if (n % 2 == 0) return 2;
        if (n <= 4) return n;
        return 1;
    }

    public static Analysis analyze(int[] gray0, int w, int h) {
        Analysis a = new Analysis();
        a.w = w; a.h = h;
        boolean[] dark = binarize(gray0, w, h);
        double skew = estimateSkew(dark, w, h);
        int[] gray = gray0;
        if (Math.abs(skew) > 0.2) {
            gray = rotate(gray0, w, h, skew);
            dark = binarize(gray, w, h);
        } else {
            skew = 0;
        }
        a.gray = gray;
        a.skewDeg = skew;
        findStaves(a, dark);
        if (a.staves.isEmpty()) return a;
        boolean[] clean = removeStaffLines(a, dark);
        for (int i = 0; i < a.staves.size(); i++) {
            Staff st = a.staves.get(i);
            int[] b = band(a, i);
            detectHeads(a, st, clean, b[0], b[1]);
            st.clefBase = detectClef(a, st, clean, b[0], b[1]);
        }
        return a;
    }

    // ------------------------------------------------------------ binarisation

    static boolean[] binarize(int[] g, int w, int h) {
        int n = w * h;
        int thr = otsu(g);
        int win = Math.max(15, (Math.min(w, h) / 16) | 1);
        int half = win / 2;
        int[] integ = new int[(w + 1) * (h + 1)];
        for (int y = 0; y < h; y++) {
            int row = 0;
            for (int x = 0; x < w; x++) {
                row += g[y * w + x];
                integ[(y + 1) * (w + 1) + x + 1] = integ[y * (w + 1) + x + 1] + row;
            }
        }
        boolean[] dark = new boolean[n];
        for (int y = 0; y < h; y++) {
            int ya = Math.max(0, y - half), yb = Math.min(h, y + half + 1);
            for (int x = 0; x < w; x++) {
                int xa = Math.max(0, x - half), xb = Math.min(w, x + half + 1);
                int area = (xb - xa) * (yb - ya);
                long sum = (long) integ[yb * (w + 1) + xb] - integ[ya * (w + 1) + xb]
                        - integ[yb * (w + 1) + xa] + integ[ya * (w + 1) + xa];
                double mean = (double) sum / area;
                int v = g[y * w + x];
                dark[y * w + x] = v < mean * 0.86 && v <= thr + 40;
            }
        }
        return dark;
    }

    static int otsu(int[] g) {
        int[] hist = new int[256];
        for (int v : g) hist[v & 255]++;
        long total = g.length;
        double sum = 0;
        for (int i = 0; i < 256; i++) sum += (double) i * hist[i];
        double sumB = 0, wB = 0, best = -1;
        int thr = 128;
        for (int t = 0; t < 256; t++) {
            wB += hist[t];
            if (wB == 0) continue;
            double wF = total - wB;
            if (wF == 0) break;
            sumB += (double) t * hist[t];
            double mB = sumB / wB, mF = (sum - sumB) / wF;
            double between = wB * wF * (mB - mF) * (mB - mF);
            if (between > best) { best = between; thr = t; }
        }
        return thr;
    }

    // ------------------------------------------------------------ redressement

    static double estimateSkew(boolean[] dark, int w, int h) {
        int cnt = 0;
        for (boolean d : dark) if (d) cnt++;
        if (cnt < 200) return 0;
        int stride = Math.max(1, cnt / 60000);
        int[] xs = new int[cnt / stride + 2], ys = new int[cnt / stride + 2];
        int m = 0, k = 0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if (dark[y * w + x]) {
                    if (k++ % stride == 0) { xs[m] = x; ys[m] = y; m++; }
                }
            }
        }
        int[] hist = new int[h * 3 + 8];
        double score0 = skewScore(xs, ys, m, 0, w, h, hist);
        double bestScore = -1, bestA = 0;
        for (double ang = -5; ang <= 5.0001; ang += 0.25) {
            double sc = skewScore(xs, ys, m, ang, w, h, hist);
            if (sc > bestScore) { bestScore = sc; bestA = ang; }
        }
        double c = bestA;
        for (double ang = c - 0.25; ang <= c + 0.2501; ang += 0.05) {
            double sc = skewScore(xs, ys, m, ang, w, h, hist);
            if (sc > bestScore) { bestScore = sc; bestA = ang; }
        }
        if (bestScore < score0 * 1.03) return 0;
        return bestA;
    }

    private static double skewScore(int[] xs, int[] ys, int m, double deg, int w, int h, int[] hist) {
        double rad = Math.toRadians(deg), sn = Math.sin(rad), cs = Math.cos(rad);
        double cx = w / 2.0, cy = h / 2.0;
        Arrays.fill(hist, 0);
        for (int i = 0; i < m; i++) {
            double dx = xs[i] - cx, dy = ys[i] - cy;
            double yy = -sn * dx + cs * dy + cy;
            int idx = (int) (yy + h);
            if (idx >= 0 && idx < hist.length) hist[idx]++;
        }
        double s = 0;
        for (int v : hist) s += (double) v * v;
        return s;
    }

    static int[] rotate(int[] g, int w, int h, double deg) {
        double rad = Math.toRadians(deg), sn = Math.sin(rad), cs = Math.cos(rad);
        double cx = w / 2.0, cy = h / 2.0;
        int[] out = new int[w * h];
        Arrays.fill(out, 255);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                double dx = x - cx, dy = y - cy;
                double sx = cs * dx - sn * dy + cx;
                double sy = sn * dx + cs * dy + cy;
                int x0 = (int) Math.floor(sx), y0 = (int) Math.floor(sy);
                if (x0 < 0 || y0 < 0 || x0 >= w - 1 || y0 >= h - 1) continue;
                double fx = sx - x0, fy = sy - y0;
                double v = g[y0 * w + x0] * (1 - fx) * (1 - fy) + g[y0 * w + x0 + 1] * fx * (1 - fy)
                        + g[(y0 + 1) * w + x0] * (1 - fx) * fy + g[(y0 + 1) * w + x0 + 1] * fx * fy;
                out[y * w + x] = (int) Math.round(v);
            }
        }
        return out;
    }

    // ------------------------------------------------------------ portées

    private static void findStaves(Analysis a, boolean[] dark) {
        int w = a.w, h = a.h;
        int[] rowCount = new int[h];
        int maxRow = 0;
        for (int y = 0; y < h; y++) {
            int c = 0;
            for (int x = 0; x < w; x++) if (dark[y * w + x]) c++;
            rowCount[y] = c;
            if (c > maxRow) maxRow = c;
        }
        List<Staff> best = new ArrayList<>();
        for (double frac : new double[]{0.55, 0.4, 0.3, 0.22}) {
            int thr = Math.max(10, (int) (frac * maxRow));
            List<int[]> groups = new ArrayList<>();
            int y = 0;
            while (y < h) {
                if (rowCount[y] >= thr) {
                    int y0 = y;
                    while (y + 1 < h && rowCount[y + 1] >= thr) y++;
                    int[] last = groups.isEmpty() ? null : groups.get(groups.size() - 1);
                    if (last != null && y0 - last[1] <= 2) last[1] = y;
                    else groups.add(new int[]{y0, y});
                }
                y++;
            }
            List<Staff> sts = buildStaves(groups);
            if (sts.size() > best.size()) best = sts;
        }
        for (Staff st : best) {
            if (computeExtent(st, dark, w, h)) a.staves.add(st);
        }
    }

    private static List<Staff> buildStaves(List<int[]> g) {
        List<Staff> out = new ArrayList<>();
        int n = g.size();
        double[] c = new double[n];
        for (int i = 0; i < n; i++) c[i] = (g.get(i)[0] + g.get(i)[1]) / 2.0;
        int i = 0;
        while (i + 4 < n) {
            double m = (c[i + 4] - c[i]) / 4.0;
            boolean ok = m >= 5;
            for (int k = 1; k <= 4 && ok; k++) {
                double d = c[i + k] - c[i + k - 1];
                if (d < 0.78 * m || d > 1.22 * m) ok = false;
                int th = g.get(i + k)[1] - g.get(i + k)[0] + 1;
                if (th > 0.5 * m) ok = false;
            }
            if (ok) {
                Staff st = new Staff();
                for (int k = 0; k < 5; k++) {
                    st.lineY[k] = c[i + k];
                    st.lineY0[k] = g.get(i + k)[0];
                    st.lineY1[k] = g.get(i + k)[1];
                }
                st.space = m;
                out.add(st);
                i += 5;
            } else {
                i++;
            }
        }
        return out;
    }

    private static boolean dark3(boolean[] d, int w, int h, int x, int y) {
        for (int dy = -1; dy <= 1; dy++) {
            int yy = y + dy;
            if (yy >= 0 && yy < h && d[yy * w + x]) return true;
        }
        return false;
    }

    private static boolean computeExtent(Staff st, boolean[] dark, int w, int h) {
        int ya = (int) Math.round(st.lineY[0]), yb = (int) Math.round(st.lineY[2]), yc = (int) Math.round(st.lineY[4]);
        int[] pre = new int[w + 1];
        for (int x = 0; x < w; x++) {
            boolean f = dark3(dark, w, h, x, ya) && dark3(dark, w, h, x, yb) && dark3(dark, w, h, x, yc);
            pre[x + 1] = pre[x] + (f ? 1 : 0);
        }
        int win = Math.max(8, (int) (4 * st.space));
        int left = -1, right = -1;
        for (int x = 0; x + win <= w; x++) {
            if (pre[x + win] - pre[x] >= 0.9 * win) { left = x; break; }
        }
        for (int x = w; x - win >= 0; x--) {
            if (pre[x] - pre[x - win] >= 0.9 * win) { right = x - 1; break; }
        }
        if (left < 0 || right < 0 || right - left < 8 * st.space) return false;
        st.left = left;
        st.right = right;
        return true;
    }

    private static boolean[] removeStaffLines(Analysis a, boolean[] dark) {
        int w = a.w, h = a.h;
        boolean[] clean = dark.clone();
        for (Staff st : a.staves) {
            int limit = Math.max(2, (int) (0.2 * st.space));
            for (int j = 0; j < 5; j++) {
                int y0 = st.lineY0[j], y1 = st.lineY1[j];
                for (int x = Math.max(0, st.left - 2); x <= Math.min(w - 1, st.right + 2); x++) {
                    boolean any = false;
                    for (int y = y0; y <= y1; y++) if (dark[y * w + x]) { any = true; break; }
                    if (!any) continue;
                    int up = 0;
                    while (y0 - 1 - up >= 0 && dark[(y0 - 1 - up) * w + x] && up <= limit + 1) up++;
                    int down = 0;
                    while (y1 + 1 + down < h && dark[(y1 + 1 + down) * w + x] && down <= limit + 1) down++;
                    if (up + down <= limit) {
                        for (int y = y0; y <= y1; y++) clean[y * w + x] = false;
                    }
                }
            }
        }
        return clean;
    }

    private static int[] band(Analysis a, int i) {
        Staff st = a.staves.get(i);
        double s = st.space;
        double top = st.top() - 4.6 * s, bot = st.bottom() + 4.6 * s;
        if (i > 0) top = Math.max(top, (a.staves.get(i - 1).bottom() + st.top()) / 2.0);
        if (i + 1 < a.staves.size()) bot = Math.min(bot, (st.bottom() + a.staves.get(i + 1).top()) / 2.0);
        return new int[]{Math.max(0, (int) Math.floor(top)), Math.min(a.h, (int) Math.ceil(bot))};
    }

    // ------------------------------------------------------------ têtes de notes

    private static void detectHeads(Analysis a, Staff st, boolean[] clean, int y0, int y1) {
        int w = a.w, h = a.h;
        double s = st.space;
        int x0 = (int) Math.max(0, st.left + 4.0 * s);
        int x1 = Math.min(w, st.right + 1);
        int bw = x1 - x0, bh = y1 - y0;
        if (bw < 10 || bh < 10) return;
        boolean[] cl = new boolean[bw * bh];
        for (int yy = 0; yy < bh; yy++)
            System.arraycopy(clean, (y0 + yy) * w + x0, cl, yy * bw, bw);

        boolean[] filled = fillHoles(cl, bw, bh, s);
        int r = Math.max(1, (int) Math.round(0.27 * s));
        boolean[] op = open(cl, bw, bh, r);

        int n = bw * bh;
        boolean[] seen = new boolean[n];
        int[] queue = new int[n];
        for (int start = 0; start < n; start++) {
            if (!op[start] || seen[start]) continue;
            int qh = 0, qt = 0;
            queue[qt++] = start;
            seen[start] = true;
            int minX = bw, maxX = 0, minY = bh, maxY = 0, filledCnt = 0;
            long sx = 0, sy = 0;
            while (qh < qt) {
                int p = queue[qh++];
                int px = p % bw, py = p / bw;
                sx += px; sy += py;
                if (px < minX) minX = px;
                if (px > maxX) maxX = px;
                if (py < minY) minY = py;
                if (py > maxY) maxY = py;
                if (filled[p]) filledCnt++;
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        int nx = px + dx, ny = py + dy;
                        if (nx < 0 || ny < 0 || nx >= bw || ny >= bh) continue;
                        int q = ny * bw + nx;
                        if (op[q] && !seen[q]) { seen[q] = true; queue[qt++] = q; }
                    }
                }
            }
            int area = qt;
            double bwid = maxX - minX + 1, bhei = maxY - minY + 1;
            double fill = area / (bwid * bhei);
            if (bwid < 1.0 * s || bwid > 2.5 * s || fill < 0.5) continue;
            boolean hollow = filledCnt > 0.2 * area;
            double cx = x0 + (double) sx / area;
            double cy = y0 + (double) sy / area;
            if (bhei >= 0.6 * s && bhei <= 1.4 * s && bwid <= 1.95 * s) {
                addHead(st, clean, w, h, cx, cy, hollow);
            } else if (bhei > 1.4 * s && bhei <= 2.7 * s) {
                int k = Math.max(2, (int) Math.round(bhei / (0.95 * s)));
                for (int j = 0; j < k; j++) {
                    double yy = y0 + minY + (j + 0.5) * bhei / k;
                    addHead(st, clean, w, h, cx, yy, hollow);
                }
            }
        }
        st.heads.sort((p, q) -> Integer.compare(p.x, q.x));
    }

    private static void addHead(Staff st, boolean[] clean, int w, int h, double cx, double cy, boolean hollow) {
        double s = st.space;
        int pos = (int) Math.round((st.bottom() - cy) / (s / 2.0));
        if (pos < -9 || pos > 17) return;
        Head hd = new Head();
        hd.x = (int) Math.round(cx);
        hd.y = (int) Math.round(cy);
        hd.pos = pos;
        hd.hollow = hollow;
        hd.beats = duration(clean, w, h, cx, cy, s, hollow);
        st.heads.add(hd);
    }

    private static boolean[] fillHoles(boolean[] cl, int bw, int bh, double s) {
        int n = bw * bh;
        boolean[] filled = new boolean[n];
        byte[] vis = new byte[n];
        int[] queue = new int[n];
        int qh = 0, qt = 0;
        for (int x = 0; x < bw; x++) {
            int[] edge = {x, (bh - 1) * bw + x};
            for (int p : edge) if (!cl[p] && vis[p] == 0) { vis[p] = 1; queue[qt++] = p; }
        }
        for (int y = 0; y < bh; y++) {
            int[] edge = {y * bw, y * bw + bw - 1};
            for (int p : edge) if (!cl[p] && vis[p] == 0) { vis[p] = 1; queue[qt++] = p; }
        }
        int[] dxs = {1, -1, 0, 0}, dys = {0, 0, 1, -1};
        while (qh < qt) {
            int p = queue[qh++];
            int px = p % bw, py = p / bw;
            for (int d = 0; d < 4; d++) {
                int nx = px + dxs[d], ny = py + dys[d];
                if (nx < 0 || ny < 0 || nx >= bw || ny >= bh) continue;
                int q = ny * bw + nx;
                if (!cl[q] && vis[q] == 0) { vis[q] = 1; queue[qt++] = q; }
            }
        }
        for (int start = 0; start < n; start++) {
            if (cl[start] || vis[start] != 0) continue;
            qh = 0; qt = 0;
            queue[qt++] = start;
            vis[start] = 2;
            int minX = bw, maxX = 0, minY = bh, maxY = 0;
            while (qh < qt) {
                int p = queue[qh++];
                int px = p % bw, py = p / bw;
                if (px < minX) minX = px;
                if (px > maxX) maxX = px;
                if (py < minY) minY = py;
                if (py > maxY) maxY = py;
                for (int d = 0; d < 4; d++) {
                    int nx = px + dxs[d], ny = py + dys[d];
                    if (nx < 0 || ny < 0 || nx >= bw || ny >= bh) continue;
                    int q = ny * bw + nx;
                    if (!cl[q] && vis[q] == 0) { vis[q] = 2; queue[qt++] = q; }
                }
            }
            double wid = maxX - minX + 1, hei = maxY - minY + 1;
            if (qt >= 0.05 * s * s && qt <= 0.9 * s * s && wid >= 0.3 * s && wid <= 1.35 * s
                    && hei >= 0.2 * s && hei <= 1.05 * s) {
                for (int i = 0; i < qt; i++) filled[queue[i]] = true;
            }
        }
        for (int i = 0; i < n; i++) if (filled[i]) cl[i] = true;
        return filled;
    }

    /** Ouverture morphologique (érosion puis dilatation par un carré) : efface hampes, barres et lignes fines. */
    private static boolean[] open(boolean[] src, int bw, int bh, int r) {
        boolean[] er = new boolean[bw * bh];
        int[] integ = integral(src, bw, bh);
        int full = (2 * r + 1) * (2 * r + 1);
        for (int y = r; y < bh - r; y++) {
            for (int x = r; x < bw - r; x++) {
                if (window(integ, bw, x - r, y - r, x + r, y + r) == full) er[y * bw + x] = true;
            }
        }
        int[] integ2 = integral(er, bw, bh);
        boolean[] out = new boolean[bw * bh];
        for (int y = 0; y < bh; y++) {
            for (int x = 0; x < bw; x++) {
                int xa = Math.max(0, x - r), xb = Math.min(bw - 1, x + r);
                int ya = Math.max(0, y - r), yb = Math.min(bh - 1, y + r);
                if (window(integ2, bw, xa, ya, xb, yb) > 0) out[y * bw + x] = true;
            }
        }
        return out;
    }

    private static int[] integral(boolean[] b, int bw, int bh) {
        int[] in = new int[(bw + 1) * (bh + 1)];
        for (int y = 0; y < bh; y++) {
            int row = 0;
            for (int x = 0; x < bw; x++) {
                if (b[y * bw + x]) row++;
                in[(y + 1) * (bw + 1) + x + 1] = in[y * (bw + 1) + x + 1] + row;
            }
        }
        return in;
    }

    private static int window(int[] in, int bw, int xa, int ya, int xb, int yb) {
        int W = bw + 1;
        return in[(yb + 1) * W + xb + 1] - in[ya * W + xb + 1] - in[(yb + 1) * W + xa] + in[ya * W + xa];
    }

    // ------------------------------------------------------------ durée

    private static boolean px(boolean[] c, int w, int h, int x, int y) {
        return x >= 0 && y >= 0 && x < w && y < h && c[y * w + x];
    }

    private static double duration(boolean[] clean, int w, int h, double cx, double cy, double s, boolean hollow) {
        // hampe vers le haut (bord droit de la tête) ou vers le bas (bord gauche)
        int rows = (int) (2.2 * s);
        double bestUp = 0, bestDown = 0;
        int upX = 0, downX = 0;
        for (int x = (int) Math.round(cx + 0.45 * s); x <= (int) Math.round(cx + 0.9 * s); x++) {
            int c = 0;
            for (int i = 0; i < rows; i++) if (px(clean, w, h, x, (int) Math.round(cy - 0.4 * s - i))) c++;
            double f = c / (double) rows;
            if (f > bestUp) { bestUp = f; upX = x; }
        }
        for (int x = (int) Math.round(cx - 0.9 * s); x <= (int) Math.round(cx - 0.45 * s); x++) {
            int c = 0;
            for (int i = 0; i < rows; i++) if (px(clean, w, h, x, (int) Math.round(cy + 0.4 * s + i))) c++;
            double f = c / (double) rows;
            if (f > bestDown) { bestDown = f; downX = x; }
        }
        boolean up = bestUp >= 0.9 && bestUp >= bestDown;
        boolean down = !up && bestDown >= 0.9;
        boolean stem = up || down;
        if (hollow) return stem ? 2 : 4;
        if (!stem) return 1;
        int sx = up ? upX : downX;
        int dir = up ? -1 : 1;
        int y = (int) Math.round(cy + dir * 0.4 * s);
        int steps = 0, gap = 0;
        int lastDark = y;
        int maxSteps = (int) (5.0 * s);
        while (steps < maxSteps) {
            boolean d = px(clean, w, h, sx, y) || px(clean, w, h, sx - 1, y) || px(clean, w, h, sx + 1, y);
            if (d) { lastDark = y; gap = 0; } else if (++gap > 3) break;
            y += dir;
            steps++;
        }
        int tipY = lastDark;
        int reg = (int) (0.9 * s);
        int wid = (int) (1.4 * s);
        double right = regionDark(clean, w, h, sx + 2, sx + wid, Math.min(tipY, tipY - dir * reg), Math.max(tipY, tipY - dir * reg));
        double left = regionDark(clean, w, h, sx - wid, sx - 2, Math.min(tipY, tipY - dir * reg), Math.max(tipY, tipY - dir * reg));
        return (right >= 0.3 || left >= 0.3) ? 0.5 : 1;
    }

    private static double regionDark(boolean[] c, int w, int h, int xa, int xb, int ya, int yb) {
        int tot = 0, d = 0;
        for (int y = ya; y <= yb; y++) {
            for (int x = xa; x <= xb; x++) {
                tot++;
                if (px(c, w, h, x, y)) d++;
            }
        }
        return tot == 0 ? 0 : d / (double) tot;
    }

    // ------------------------------------------------------------ clé

    private static int detectClef(Analysis a, Staff st, boolean[] clean, int y0, int y1) {
        int w = a.w;
        double s = st.space;
        int xa = st.left;
        int xb = (int) Math.min(w - 1, st.left + 4.2 * s);
        int top = (int) Math.round(st.top()), bot = (int) Math.round(st.bottom());
        int fullH = bot - top + 1;
        int[] colCount = new int[xb - xa + 1];
        for (int x = xa; x <= xb; x++) {
            int c = 0;
            for (int y = top; y <= bot; y++) if (clean[y * w + x]) c++;
            colCount[x - xa] = c;
        }
        // ignorer la barre de début de système (fine, collée au bord gauche)
        int startX = xa;
        int i = 0;
        while (i < colCount.length && colCount[i] < 0.85 * fullH && i < 0.5 * s) i++;
        if (i < colCount.length && colCount[i] >= 0.85 * fullH && i < 0.5 * s) {
            int j = i;
            while (j < colCount.length && colCount[j] >= 0.85 * fullH) j++;
            if (j - i < 0.3 * s) startX = xa + j;
        }
        // barre épaisse = clé d'Ut
        boolean thickBar = false;
        int thickEnd = -1;
        int run = 0;
        int need = Math.max(3, (int) Math.round(0.3 * s));
        for (int x = startX; x <= xb; x++) {
            if (colCount[x - xa] >= 0.85 * fullH) {
                run++;
                if (run >= need) { thickBar = true; thickEnd = x; }
            } else {
                if (thickBar) break;
                run = 0;
            }
        }
        int yMin = Integer.MAX_VALUE, yMax = -1;
        int xEnd = (int) Math.min(w - 1, startX + 3.6 * s);
        for (int y = y0; y < y1; y++) {
            for (int x = startX; x <= xEnd; x++) {
                if (clean[y * w + x]) {
                    if (y < yMin) yMin = y;
                    if (y > yMax) yMax = y;
                    break;
                }
            }
        }
        if (yMax < 0) return CLEF_G2;
        double H = yMax - yMin + 1;
        if (thickBar) {
            int cxa = (int) Math.round(thickEnd + 0.6 * s), cxb = (int) Math.min(w - 1, thickEnd + 2.8 * s);
            double sumY = 0;
            int cnt = 0;
            for (int y = y0; y < y1; y++) {
                for (int x = cxa; x <= cxb; x++) {
                    if (clean[y * w + x]) { sumY += y; cnt++; }
                }
            }
            double cyC = cnt > 0 ? sumY / cnt : (top + bot) / 2.0;
            double pos = (st.bottom() - cyC) / (s / 2.0);
            int p = (int) (2 * Math.round(pos / 2.0));
            p = Math.max(0, Math.min(8, p));
            return 28 - p;
        }
        if (H >= 5.0 * s) return CLEF_G2;
        return CLEF_F4;
    }
}
