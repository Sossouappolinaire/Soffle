package com.solfege.master;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lecture du solfège chiffré (tonic sol-fa) : d r m f s l t, ' = octave haute, , = octave basse,
 * ':' sépare les temps, '-' prolonge la note, '|' sépare les mesures, temps vide ou '0' = silence.
 * Dans un temps, un point '.' sépare des fractions égales du temps (d.r = deux demi-temps ;
 * d.-.-.r = trois quarts de temps puis un quart) ; '-' y prolonge la note, '0' y marque un silence.
 * Comme dans le cours : croche = point (1/2 temps), double croche = virgule (1/4 de temps) : dans un temps qui
 * contient un point, une virgule suivie d'une note, d'un '-' ou d'un '0' sépare des quarts de temps
 * (d,r.m,f = quatre doubles croches). Ailleurs, une virgule après une lettre reste « octave en dessous » (s,) ;
 * dans un temps à points, '_' marque alors l'octave en dessous (s_).
 * Aucune dépendance Android.
 */
public final class SolfaParser {
    private SolfaParser() {}

    public static final String[] TONIC_NAMES = {"Do", "Do♯", "Ré", "Mi♭", "Mi", "Fa", "Fa♯", "Sol", "La♭", "La", "Si♭", "Si"};
    private static final int[] SEMIS = {0, 2, 4, 5, 7, 9, 11};
    /** Do non marqué de chaque voix (S, A, T, B), pour la tonalité de Do. */
    private static final int[] BASE_MIDI = {60, 60, 48, 48};

    private static final Pattern NOTE = Pattern.compile(
            "(sol|do|ré|re|mi|fa|la|si|ti|[drmfslt1-7])([#♯♭b]?)((?:['’‘ʼ`´^]|,|_)*)",
            Pattern.CASE_INSENSITIVE);

    private static final class Cell {
        static final int NOTES = 0, HOLD = 1, REST = 2, SUB = 3;
        int type;
        final List<int[]> notes = new ArrayList<>();   // {degré 0..6, altération, octave}
        final List<Cell> sub = new ArrayList<>();       // fractions de temps (type SUB), de durées égales
    }

    private static List<List<Cell>> parseVoice(String text) {
        List<List<Cell>> measures = new ArrayList<>();
        if (text == null) return measures;
        String norm = text.replace('\n', ' ').replace('\r', ' ').replace('/', '|').replace('｜', '|');
        for (String mraw : norm.split("\\|", -1)) {
            String m = mraw.replaceAll("\\s+", "");
            List<Cell> cells = new ArrayList<>();
            if (!m.isEmpty()) {
                String[] parts = m.split(":", -1);
                int last = parts.length;
                if (parts[last - 1].isEmpty()) last--;          // « d: » final : pas de temps vide
                for (int i = 0; i < last; i++) cells.add(parseCell(parts[i]));
            }
            measures.add(cells);
        }
        // retirer les mesures vides à la fin
        while (!measures.isEmpty() && measures.get(measures.size() - 1).isEmpty()) measures.remove(measures.size() - 1);
        return measures;
    }

    private static Cell parseCell(String s) {
        s = s.replace('·', '.').replace('•', '.');
        if (s.indexOf('.') >= 0) {
            // fractions de temps ; les fractions vides aux deux bouts (point de ponctuation) sont ignorées
            List<String> parts = new ArrayList<>(java.util.Arrays.asList(s.split("\\.", -1)));
            while (!parts.isEmpty() && parts.get(0).isEmpty()) parts.remove(0);
            while (!parts.isEmpty() && parts.get(parts.size() - 1).isEmpty()) parts.remove(parts.size() - 1);
            if (parts.size() >= 2) {
                Cell c = new Cell();
                c.type = Cell.SUB;
                for (String part : parts) c.sub.add(parseHalf(part));
                return c;
            }
            s = parts.isEmpty() ? "" : parts.get(0);
        }
        return parseSimple(s);
    }

    /** Une moitié de temps : des quarts séparés par une virgule suivie d'une note, d'un '-' ou d'un '0'. */
    private static Cell parseHalf(String s) {
        String[] q = s.split(",(?=[drmfsltDRMFSLT0-7\\-–—])", -1);
        if (q.length < 2) return parseSimple(s);
        Cell c = new Cell();
        c.type = Cell.SUB;
        for (String x : q) c.sub.add(parseSimple(x));
        return c;
    }

    private static Cell parseSimple(String s) {
        Cell c = new Cell();
        if (s.isEmpty()) { c.type = Cell.REST; return c; }
        if (s.matches("[-–—_=]+")) { c.type = Cell.HOLD; return c; }
        Matcher mt = NOTE.matcher(s);
        while (mt.find()) {
            String n = mt.group(1).toLowerCase();
            int deg;
            switch (n) {
                case "d": case "do": case "1": deg = 0; break;
                case "r": case "re": case "ré": case "2": deg = 1; break;
                case "m": case "mi": case "3": deg = 2; break;
                case "f": case "fa": case "4": deg = 3; break;
                case "s": case "sol": case "5": deg = 4; break;
                case "l": case "la": case "6": deg = 5; break;
                default: deg = 6; break;            // t, si, ti, 7
            }
            String acc = mt.group(2);
            int alter = acc.isEmpty() ? 0 : (acc.equals("#") || acc.equals("♯")) ? 1 : -1;
            int oct = 0;
            for (char ch : mt.group(3).toCharArray()) {
                if (ch == ',' || ch == '_') oct--;
                else oct++;
            }
            c.notes.add(new int[]{deg, alter, oct});
        }
        c.type = c.notes.isEmpty() ? Cell.REST : Cell.NOTES;
        return c;
    }

    /** Tonalité (0..11, Do = 0) à partir d'un nom comme « Do », « Sol », « Mib », « F# »… ; -1 si inconnu. */
    public static int tonicFromName(String name) {
        if (name == null) return -1;
        String n = Normalizer.normalize(name.toLowerCase().trim(), Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        n = n.replace("♯", "#").replace("♭", "b").replace("majeur", "").replace("major", "").replace(" ", "");
        String[] keys = {"do", "do#", "re", "mib", "mi", "fa", "fa#", "sol", "lab", "la", "sib", "si"};
        String[] alt = {"c", "c#", "d", "eb", "e", "f", "f#", "g", "ab", "a", "bb", "b"};
        String[] enh = {"si#", "reb", "re#", "mib", "fab", "mi#", "solb", "sol#", "lab", "la#", "sib", "dob"};
        for (int i = 0; i < 12; i++) if (n.equals(keys[i]) || n.equals(alt[i]) || n.equals(enh[i])) return i;
        return -1;
    }

    /**
     * Construit les 4 voix à partir des 4 textes (S, A, T, B).
     * Les mesures sont alignées entre les voix : une mesure dure autant que la plus longue de ses versions.
     */
    public static List<ScoreModel.Voice> build(String[] texts, int tonicPc, int[] octaveShift) {
        List<ScoreModel.Voice> voices = new ArrayList<>();
        List<List<List<Cell>>> parsed = new ArrayList<>();
        int nMeas = 0;
        for (int v = 0; v < 4; v++) {
            voices.add(new ScoreModel.Voice(ScoreModel.VOICE_NAMES[v], ScoreModel.VOICE_FEMALE[v]));
            List<List<Cell>> p = parseVoice(v < texts.length ? texts[v] : "");
            parsed.add(p);
            nMeas = Math.max(nMeas, p.size());
        }
        double[] offset = new double[nMeas + 1];
        for (int k = 0; k < nMeas; k++) {
            int len = 0;
            for (int v = 0; v < 4; v++) if (k < parsed.get(v).size()) len = Math.max(len, parsed.get(v).get(k).size());
            offset[k + 1] = offset[k] + len;
        }
        int pc = tonicPc > 6 ? tonicPc - 12 : tonicPc;
        for (int v = 0; v < 4; v++) {
            int base = BASE_MIDI[v] + pc + 12 * (octaveShift == null ? 0 : octaveShift[v]);
            ScoreModel.PNote[] last = {null};
            double[] lastEnd = {-1};
            List<List<Cell>> meas = parsed.get(v);
            for (int k = 0; k < meas.size(); k++) {
                List<Cell> cells = meas.get(k);
                for (int i = 0; i < cells.size(); i++) {
                    place(voices.get(v), cells.get(i), offset[k] + i, 1.0, base, last, lastEnd);
                }
            }
        }
        return voices;
    }

    /** Place une case (un temps entier ou une fraction de temps de largeur {@code width}) dans la voix. */
    private static void place(ScoreModel.Voice voice, Cell c, double start, double width, int base,
                              ScoreModel.PNote[] last, double[] lastEnd) {
        if (c.type == Cell.SUB) {   // fractions de temps (éventuellement imbriquées : moitiés puis quarts)
            double w = width / c.sub.size();
            for (int j = 0; j < c.sub.size(); j++) place(voice, c.sub.get(j), start + j * w, w, base, last, lastEnd);
        } else if (c.type == Cell.HOLD) {
            if (last[0] != null && Math.abs(lastEnd[0] - start) < 1e-6) { last[0].dur += width; lastEnd[0] += width; }
            else last[0] = null;
        } else if (c.type == Cell.REST) {
            last[0] = null;
        } else {
            int n = c.notes.size();
            for (int j = 0; j < n; j++) {
                int[] nt = c.notes.get(j);
                ScoreModel.PNote pn = new ScoreModel.PNote();
                pn.start = start + width * j / n;
                pn.dur = width / n;
                pn.midi = base + 12 * nt[2] + SEMIS[nt[0]] + nt[1];
                pn.syl = nt[0];
                voice.notes.add(pn);
                voice.present = true;
                last[0] = pn;
                lastEnd[0] = pn.start + pn.dur;
            }
        }
    }

    /** Exemple court (début d'« Il m'a sauvé », mesures de 4 temps) pour essayer la lecture sans image. */
    public static String[] example() {
        return new String[]{
                ":s:s:s | d':-:-:- | s:-:-:- | r':-:-:-",
                ":m:m:m | m:-:-:- | m:-:-:- | t,:-:-:-",
                "| d:m:s:d' | d':d':d':d' | s:s:s:s",
                "| d:d:d:d | d:d:d:d | s,:s,:s,:s,"};
    }
}
