package com.solfege.master;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Transforme l'analyse de l'image en 4 voix (S, A, T, B) avec hauteurs MIDI et rythme alignés. */
public final class ScoreModel {
    private ScoreModel() {}

    public static final class PNote {
        public double start, dur;   // en temps (noires)
        public int midi;
        public int syl = -1;                 // 0..6 = do ré mi fa sol la si (syllabe chantée)
        public int hx = -1, hy = -1;         // position de la note sur l'image (surbrillance), -1 = inconnue
        public float hr;                     // rayon de la surbrillance
    }

    public static final class Voice {
        public final String name;
        public final boolean female;
        public boolean present;
        public final List<PNote> notes = new ArrayList<>();
        Voice(String n, boolean f) { name = n; female = f; }
        public double lengthBeats() {
            double e = 0;
            for (PNote n : notes) e = Math.max(e, n.start + n.dur);
            return e;
        }
    }

    public static final String[] VOICE_NAMES = {"Soprano", "Alto", "Ténor", "Basse"};
    public static final boolean[] VOICE_FEMALE = {true, true, false, false};

    public static final int[] CLEF_BASES = {30, 23, 18, 28, 26, 24, 22};
    public static final String[] CLEF_NAMES = {"Sol", "Sol 8vb", "Fa", "Ut 1", "Ut 2", "Ut 3", "Ut 4"};

    /** Armures proposées : nombre de dièses (+) ou de bémols (−). */
    public static final int[] KEYS = {0, 1, 2, 3, 4, 5, 6, 7, -7, -6, -5, -4, -3, -2, -1};
    private static final String[] MAJOR_SHARP = {"Do", "Sol", "Ré", "La", "Mi", "Si", "Fa♯", "Do♯"};
    private static final String[] MAJOR_FLAT = {"Do", "Fa", "Si♭", "Mi♭", "La♭", "Ré♭", "Sol♭", "Do♭"};

    public static String keyName(int ks) {
        if (ks == 0) return "Do majeur (aucune altération)";
        if (ks > 0) return MAJOR_SHARP[ks] + " majeur (" + ks + "♯)";
        return MAJOR_FLAT[-ks] + " majeur (" + (-ks) + "♭)";
    }

    public static int nextKey(int ks) {
        for (int i = 0; i < KEYS.length; i++) if (KEYS[i] == ks) return KEYS[(i + 1) % KEYS.length];
        return 0;
    }

    public static int clefIndex(int base) {
        for (int i = 0; i < CLEF_BASES.length; i++) if (CLEF_BASES[i] == base) return i;
        return 0;
    }

    public static int[] defaultClefs(ScoreOmr.Analysis a, int perSystem) {
        int[] c = new int[perSystem];
        for (int j = 0; j < perSystem; j++) {
            int base = j < a.staves.size() ? a.staves.get(j).clefBase : ScoreOmr.CLEF_G2;
            if (perSystem == 4 && j == 2 && base == ScoreOmr.CLEF_G2) base = ScoreOmr.CLEF_G2_8;
            c[j] = base;
        }
        return c;
    }

    /** Pour chaque voix 0..3 : à quelle portée (slot) elle appartient, ou -1 si absente. */
    public static int slotOfVoice(int perSystem, int voice) {
        switch (perSystem) {
            case 4: return voice;
            case 3: return voice == 0 ? 0 : voice == 1 ? 1 : voice == 3 ? 2 : -1;
            case 2: return voice / 2;
            default: return voice == 0 ? 0 : -1;
        }
    }

    private static final class Item {
        int x, y, pos, voice, slot;
        double beats, start, space;
    }

    private static int midiOf(int diatonic, int keySig) {
        int[] semis = {0, 2, 4, 5, 7, 9, 11};
        int step = diatonic % 7;
        int octave = diatonic / 7;
        int alter = 0;
        int[] sharps = {3, 0, 4, 1, 5, 2, 6};
        int[] flats = {6, 2, 5, 1, 4, 0, 3};
        if (keySig > 0) { for (int i = 0; i < keySig; i++) if (sharps[i] == step) alter = 1; }
        if (keySig < 0) { for (int i = 0; i < -keySig; i++) if (flats[i] == step) alter = -1; }
        return 12 * (octave + 1) + semis[step] + alter;
    }

    public static List<Voice> build(ScoreOmr.Analysis a, int perSystem, int[] clefBase, int keySig) {
        List<Voice> voices = new ArrayList<>();
        for (int v = 0; v < 4; v++) voices.add(new Voice(VOICE_NAMES[v], VOICE_FEMALE[v]));
        int n = a.staves.size();
        int systems = perSystem > 0 ? n / perSystem : 0;
        double offset = 0;
        for (int k = 0; k < systems; k++) {
            List<Item> items = new ArrayList<>();
            double sp = 0;
            for (int j = 0; j < perSystem; j++) {
                ScoreOmr.Staff st = a.staves.get(k * perSystem + j);
                sp += st.space;
                collect(st, j, perSystem, items);
            }
            sp /= perSystem;
            double tol = 0.9 * sp;
            Collections.sort(items, (p, q) -> Integer.compare(p.x, q.x));
            List<List<Item>> cols = new ArrayList<>();
            List<Double> means = new ArrayList<>();
            for (Item it : items) {
                int last = cols.size() - 1;
                if (last >= 0 && it.x - means.get(last) <= tol) {
                    List<Item> c = cols.get(last);
                    c.add(it);
                    double m = 0;
                    for (Item q : c) m += q.x;
                    means.set(last, m / c.size());
                } else {
                    List<Item> c = new ArrayList<>();
                    c.add(it);
                    cols.add(c);
                    means.add((double) it.x);
                }
            }
            double t = 0;
            double[] dur = new double[items.size()];
            for (List<Item> c : cols) {
                double ev = Double.MAX_VALUE;
                for (Item it : c) ev = Math.min(ev, it.beats);
                for (Item it : c) it.start = t;
                t += ev;
            }
            // durée propre à chaque note, limitée par la note suivante de la même voix
            double sysEnd = t;
            for (int v = 0; v < 4; v++) {
                List<Item> vi = new ArrayList<>();
                for (Item it : items) if (it.voice == v) vi.add(it);
                Collections.sort(vi, (p, q) -> Double.compare(p.start, q.start));
                for (int i = 0; i < vi.size(); i++) {
                    Item it = vi.get(i);
                    double d = it.beats;
                    if (i + 1 < vi.size()) {
                        double gap = vi.get(i + 1).start - it.start;
                        if (gap > 1e-6 && gap < d) d = gap;
                    }
                    PNote pn = new PNote();
                    pn.start = offset + it.start;
                    pn.dur = d;
                    int base = clefBase[Math.min(it.slot, clefBase.length - 1)];
                    int dia = Math.max(0, base + it.pos);
                    pn.midi = midiOf(dia, keySig);
                    pn.syl = dia % 7;
                    pn.hx = it.x; pn.hy = it.y; pn.hr = (float) (it.space * 0.85);
                    voices.get(v).notes.add(pn);
                    voices.get(v).present = true;
                    sysEnd = Math.max(sysEnd, it.start + d);
                }
            }
            offset += sysEnd;
        }
        return voices;
    }

    private static void collect(ScoreOmr.Staff st, int slot, int perSystem, List<Item> out) {
        List<ScoreOmr.Head> hs = new ArrayList<>(st.heads);
        Collections.sort(hs, (p, q) -> Integer.compare(p.x, q.x));
        double tol = 0.8 * st.space;
        List<List<ScoreOmr.Head>> groups = new ArrayList<>();
        for (ScoreOmr.Head h : hs) {
            if (!groups.isEmpty() && h.x - groups.get(groups.size() - 1).get(0).x <= tol) {
                groups.get(groups.size() - 1).add(h);
            } else {
                List<ScoreOmr.Head> g = new ArrayList<>();
                g.add(h);
                groups.add(g);
            }
        }
        for (List<ScoreOmr.Head> g : groups) {
            ScoreOmr.Head hi = g.get(0), lo = g.get(0);
            double mx = 0;
            for (ScoreOmr.Head h : g) {
                if (h.pos > hi.pos) hi = h;
                if (h.pos < lo.pos) lo = h;
                mx += h.x;
            }
            int x = (int) Math.round(mx / g.size());
            if (perSystem == 2) {
                out.add(item(x, hi, 2 * slot, slot, st.space));
                out.add(item(x, lo, 2 * slot + 1, slot, st.space));
            } else {
                int voice = perSystem == 4 ? slot : perSystem == 3 ? (slot == 2 ? 3 : slot) : 0;
                out.add(item(x, hi, voice, slot, st.space));
            }
        }
    }

    private static Item item(int x, ScoreOmr.Head h, int voice, int slot, double space) {
        Item it = new Item();
        it.x = x; it.y = h.y; it.space = space; it.pos = h.pos; it.beats = h.beats; it.voice = voice; it.slot = slot;
        return it;
    }
}
