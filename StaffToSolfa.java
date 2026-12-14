package com.solfege.master;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Conversion d'une partition sur portées, lue par l'IA sous forme de noms de notes (Sol4, Fa#3, Si♭3…),
 * en solfège chiffré (d r m f s l t) du même type que « À l'école » : tonalité (do mobile), mesures séparées
 * par « | », temps séparés par « : », « - » pour prolonger, silences, fractions de temps séparées par « . »
 * (demi-temps, croches) et « , » (quarts de temps, doubles croches), comme dans le cours.
 * Les marques d'octave (' et ,) sont calculées pour que {@link SolfaParser} retrouve exactement
 * la hauteur écrite sur la portée. Aucune dépendance Android.
 *
 * Écriture attendue de l'IA pour une voix : mesures séparées par « | », temps séparés par « : »,
 * fractions de temps séparées par « . » ; dans une fraction : « - » (note précédente prolongée),
 * rien ou « 0 » (silence), ou une ou plusieurs notes séparées par des espaces (elles se partagent la fraction).
 */
public final class StaffToSolfa {
    private StaffToSolfa() {}

    private static final int[] SEMIS = {0, 2, 4, 5, 7, 9, 11};
    /** Do non marqué de chaque voix (S, A, T, B) en Do majeur : même table que SolfaParser. */
    private static final int[] BASE_MIDI = {60, 60, 48, 48};
    private static final Pattern NOTE = Pattern.compile("([A-Ga-g])([#♯b♭]*)(\\d)");

    /** Armure -7..+7 (dièses positifs, bémols négatifs) d'après la tonalité majeure donnée par son nom. */
    public static int keySigFromName(String name) {
        int pc = SolfaParser.tonicFromName(name);
        if (pc < 0) return 0;
        int[] ks = {0, -5, 2, -3, 4, -1, 6, 1, -4, 3, -2, 5};
        return ks[pc];
    }

    public static int tonicPc(int ks) {
        return (((7 * ks) % 12) + 12) % 12;
    }

    /** Indice (0 = do/C … 6 = si/B) de la lettre de la tonique d'après l'armure. */
    private static int tonicLetter(int ks) {
        return ks >= 0 ? (4 * ks) % 7 : (3 * -ks) % 7;
    }

    /** Une note (lettre, altérations, octave) → solfège (ex. « s♯' »). */
    static String noteToSolfa(char letter, String acc, int octave, int voice, int ks) {
        int L = "CDEFGAB".indexOf(Character.toUpperCase(letter));
        int alt = 0;
        for (char ch : acc.toCharArray()) alt += (ch == '#' || ch == '♯') ? 1 : -1;
        int midi = 12 * (octave + 1) + SEMIS[L] + alt;
        int pcT = tonicPc(ks);
        int deg = ((L - tonicLetter(ks)) % 7 + 7) % 7;
        int diff = (((midi - pcT - SEMIS[deg]) % 12) + 12) % 12;
        if (diff > 6) diff -= 12;
        int alter = Math.max(-1, Math.min(1, diff));
        int foldedPc = pcT > 6 ? pcT - 12 : pcT;   // même règle que SolfaParser.build
        int base = BASE_MIDI[voice] + foldedPc;
        int oct = (int) Math.round((midi - alter - SEMIS[deg] - base) / 12.0);
        StringBuilder sb = new StringBuilder();
        sb.append("drmfslt".charAt(deg));
        if (alter > 0) sb.append('♯');
        else if (alter < 0) sb.append('♭');
        for (int i = 0; i < Math.abs(oct); i++) sb.append(oct > 0 ? '\'' : ',');
        return sb.toString();
    }

    /** Une fraction de temps : « - », silence (chaîne vide) ou notes concaténées. */
    private static String slot(String raw, int voice, int ks) {
        String s = raw.trim();
        if (s.matches("[-–—_=]+")) return "-";
        Matcher m = NOTE.matcher(s);
        StringBuilder sb = new StringBuilder();
        while (m.find()) sb.append(noteToSolfa(m.group(1).charAt(0), m.group(2), Integer.parseInt(m.group(3)), voice, ks));
        return sb.toString();   // vide = silence
    }

    /** Texte d'une voix (mesures « | », temps « : », fractions « . ») → solfège chiffré. */
    public static String voice(String text, int voice, int ks) {
        if (text == null) return "";
        String norm = text.replace('\n', ' ').replace('\r', ' ').replace('/', '|').replace('｜', '|');
        String[] measures = norm.split("\\|", -1);
        List<String> out = new ArrayList<>();
        for (String mraw : measures) {
            String m = mraw.trim();
            if (m.isEmpty()) { out.add(""); continue; }
            String[] beats = m.split(":", -1);
            List<String> bs = new ArrayList<>();
            for (int b = 0; b < beats.length; b++) {
                String[] slots = beats[b].split("\\.", -1);
                List<String> ss = new ArrayList<>();
                for (String sl : slots) ss.add(slot(sl, voice, ks));
                String cell;
                if (ss.size() == 1) {
                    cell = ss.get(0);
                } else {
                    StringBuilder sb = new StringBuilder();
                    boolean quarters = ss.size() == 4;   // doubles croches : écriture du cours « a,b.c,d »
                    for (int i = 0; i < ss.size(); i++) {
                        if (i > 0) sb.append(quarters && i % 2 == 1 ? ',' : '.');
                        sb.append(ss.get(i).isEmpty() ? "0" : ss.get(i));   // silence explicite dans un temps
                    }
                    cell = sb.toString();
                }
                // un silence au dernier temps de la mesure s'écrit « 0 » (sinon il serait pris pour une fin de mesure)
                if (cell.isEmpty() && b == beats.length - 1) cell = "0";
                bs.add(cell);
            }
            out.add(String.join(":", bs));
        }
        // retirer les mesures vides à la fin
        while (!out.isEmpty() && out.get(out.size() - 1).isEmpty()) out.remove(out.size() - 1);
        return String.join(" | ", out);
    }
}
