package com.solfege.master;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Voix humaine : pour chaque note, la syllabe à chanter (paroles tapées / lues par l'IA, sinon le nom de
 * la note : do ré mi fa sol la si) est demandée à l'API voix (Speechify), puis accordée sur la hauteur et
 * la durée de la note par {@link PsolaSinger}. Voix féminine pour soprano et alto, masculine pour ténor et basse.
 * Chaque syllabe n'est demandée qu'une fois : elle est gardée sur le téléphone (cache) pour les lectures suivantes.
 */
public final class HumanVoice {
    private HumanVoice() {}

    public static final String[] SOLFA = {"do", "ré", "mi", "fa", "sol", "la", "si"};
    /**
     * Texte réellement envoyé à la voix pour dire chaque note, écrit pour être lu à la française
     * (« do » → « dô » : /do/, jamais le « doo » anglais ; « sol » → /sɔl/, « si » → /si/).
     */
    private static final String[] SPOKEN = {"dô", "ré", "mi", "fa", "sol", "la", "si"};
    private static final long MIN_GAP_MS = 1100;   // formule gratuite : 1 requête par seconde

    private static final Map<String, PsolaSinger.Analysed> MEM = new HashMap<>();
    private static long lastNetMs = 0;

    public interface Progress { void update(int done, int total, String what); }

    public static boolean available(Context c) { return LicenseManager.isVoiceActive(c); }

    /** Découpe les paroles en syllabes : espaces et tirets séparent, ponctuation et numéros de couplet retirés. */
    public static List<String> syllables(String lyrics) {
        List<String> out = new ArrayList<>();
        if (lyrics == null) return out;
        for (String w : lyrics.split("[\\s\\-–—·•_]+")) {
            String s = w.replaceAll("^[^\\p{L}\\p{N}]+|[^\\p{L}\\p{N}]+$", "");
            if (s.isEmpty() || s.matches("\\d+")) continue;
            out.add(s);
        }
        return out;
    }

    private static List<ScoreModel.PNote> sortedNotes(ScoreModel.Voice v) {
        List<ScoreModel.PNote> l = new ArrayList<>(v.notes);
        Collections.sort(l, (a, b) -> Double.compare(a.start, b.start));
        return l;
    }

    /** Texte chanté pour chaque note : syllabes des paroles, puis (ou à défaut) nom de la note. */
    static List<String> unitsFor(List<ScoreModel.PNote> notes, List<String> syl) {
        List<String> u = new ArrayList<>();
        for (int i = 0; i < notes.size(); i++) {
            if (i < syl.size()) {
                u.add(syl.get(i));
            } else if (!syl.isEmpty()) {
                u.add("la");   // plus de paroles : on chante « la » sur la mélodie (et non le nom des notes)
            } else {
                int s = notes.get(i).syl;
                u.add(SPOKEN[s >= 0 && s < 7 ? s : 3]);
            }
        }
        return u;
    }

    // ------------------------------------------------------------ choix des voix

    /** {voix féminine, voix masculine} : celles de la licence, sinon choisies dans la liste de l'API. */
    private static synchronized String[] voiceIds(Context c, String key) throws Exception {
        SharedPreferences sp = c.getSharedPreferences("solfege_prefs", Context.MODE_PRIVATE);
        if (!sp.getBoolean("voice_reset_v3", false)) {
            // anciennes versions : une voix non française pouvait avoir été choisie seule ; on repart d'un choix propre
            LicenseManager.setVoiceIds(c, "", "");
            sp.edit().putBoolean("voice_reset_v3", true).apply();
        }
        String f = LicenseManager.voiceFemale(c), m = LicenseManager.voiceMale(c);
        if (f.isEmpty() || m.isEmpty()) {
            List<SpeechifyClient.Voice> vs = SpeechifyClient.voices(key);
            if (vs.isEmpty()) throw new Exception("aucune voix disponible avec cette clé");
            if (f.isEmpty()) f = pick(vs, true, m);
            if (m.isEmpty()) m = pick(vs, false, f);
            LicenseManager.setVoiceIds(c, f, m);
        }
        return new String[]{f, m};
    }

    private static String pick(List<SpeechifyClient.Voice> vs, boolean female, String other) {
        SpeechifyClient.Voice best = null;
        int bestScore = -1;
        for (SpeechifyClient.Voice v : vs) {
            boolean g = female ? v.female() : v.male();
            String lc = v.locale.toLowerCase();
            int sc = (g ? 2 : 0) + (lc.startsWith("fr") ? 5 : lc.startsWith("en") ? 1 : 0);
            if (sc > bestScore) { bestScore = sc; best = v; }
        }
        return best == null ? other : best.id;
    }

    /**
     * Test des voix : « do, ré, mi, fa, sol, la, si » dit par la voix féminine puis la masculine,
     * sans aucune transformation (PCM 16 bits à VoiceSynth.SR). Sert à vérifier la langue et la prononciation.
     */
    public static short[] testClip(Context c) throws Exception {
        String key = LicenseManager.voiceKey(c);
        String[] ids = voiceIds(c, key);
        List<float[]> parts = new ArrayList<>();
        int total = 0;
        for (String id : ids) {
            long wait = lastNetMs + MIN_GAP_MS - System.currentTimeMillis();
            if (wait > 0) Thread.sleep(wait);
            byte[] wav;
            try {
                wav = SpeechifyClient.speak(key, id, "dô, ré, mi, fa, sol, la, si",
                        SpeechifyClient.DEFAULT_MODEL, SpeechifyClient.DEFAULT_LANG);
            } finally {
                lastNetMs = System.currentTimeMillis();
            }
            float[] d = PsolaSinger.decodeWav(wav).data;
            parts.add(d);
            total += d.length + VoiceSynth.SR / 2;
        }
        short[] out = new short[total];
        int pos = 0;
        for (float[] d : parts) {
            for (int i = 0; i < d.length; i++)
                out[pos + i] = (short) Math.max(-32768, Math.min(32767, Math.round(d[i] * 28000f)));
            pos += d.length + VoiceSynth.SR / 2;
        }
        return out;
    }

    // ------------------------------------------------------------ échantillons (réseau + cache)

    private static PsolaSinger.Analysed sample(Context c, String key, String voiceId, String text) throws Exception {
        final String mk = voiceId + "|" + text;
        synchronized (MEM) {
            PsolaSinger.Analysed a = MEM.get(mk);
            if (a != null) return a;
        }
        File dir = new File(c.getCacheDir(), "voix");
        dir.mkdirs();
        File f = new File(dir, sha1(voiceId + "|" + SpeechifyClient.DEFAULT_MODEL + "|" + text) + ".wav");
        byte[] wav = null;
        if (f.exists() && f.length() > 44) {
            try { wav = readFile(f); PsolaSinger.decodeWav(wav); } catch (Exception e) { wav = null; f.delete(); }
        }
        if (wav == null) {
            long wait = lastNetMs + MIN_GAP_MS - System.currentTimeMillis();
            if (wait > 0) Thread.sleep(wait);
            try {
                wav = SpeechifyClient.speak(key, voiceId, text, SpeechifyClient.DEFAULT_MODEL, SpeechifyClient.DEFAULT_LANG);
            } finally {
                lastNetMs = System.currentTimeMillis();
            }
            try (FileOutputStream os = new FileOutputStream(f)) { os.write(wav); } catch (Exception ignored) { }
        }
        PsolaSinger.Analysed a = PsolaSinger.analyse(PsolaSinger.decodeWav(wav).data);
        synchronized (MEM) { MEM.put(mk, a); }
        return a;
    }

    private static String sha1(String s) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-1").digest(s.getBytes("UTF-8"));
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private static byte[] readFile(File f) throws Exception {
        try (InputStream is = new FileInputStream(f)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        }
    }

    // ------------------------------------------------------------ envoi à la voix (préchargement)

    /** Demande à l'API voix toutes les syllabes dont ces voix ont besoin (celles déjà connues ne sont pas redemandées). */
    public static void prefetch(Context c, List<ScoreModel.Voice> voices, String lyrics, Progress pr) throws Exception {
        String key = LicenseManager.voiceKey(c);
        String[] ids = voiceIds(c, key);
        List<String> syl = syllables(lyrics);
        List<String[]> need = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (ScoreModel.Voice v : voices) {
            if (v == null || !v.present) continue;
            String vid = v.female ? ids[0] : ids[1];
            for (String u : unitsFor(sortedNotes(v), syl)) if (seen.add(vid + "|" + u)) need.add(new String[]{vid, u});
        }
        int done = 0;
        for (String[] n : need) {
            if (pr != null) pr.update(done, need.size(), n[1]);
            sample(c, key, n[0], n[1]);
            done++;
        }
        if (pr != null) pr.update(done, need.size(), "");
    }

    // ------------------------------------------------------------ rendu d'une voix

    /** Une voix chantée en mono (flottants −1..1), même longueur que {@link VoiceSynth#renderVoice}. */
    public static float[] renderVoice(Context c, ScoreModel.Voice voice, String lyrics, double beatSec,
                                      double totalBeats, Progress pr) throws Exception {
        String key = LicenseManager.voiceKey(c);
        String[] ids = voiceIds(c, key);
        String vid = voice.female ? ids[0] : ids[1];
        List<ScoreModel.PNote> notes = sortedNotes(voice);
        List<String> units = unitsFor(notes, syllables(lyrics));
        final int sr = VoiceSynth.SR;
        int total = (int) Math.ceil((totalBeats * beatSec + 1.2 + Math.max(0f, VoiceSynth.noteFraction - 1f) * beatSec) * sr);
        float[] out = new float[total];
        Set<String> distinct = new HashSet<>(units);
        boolean noteNames = syllables(lyrics).isEmpty();   // la voix dit le nom des notes (pas de paroles)
        double meanMidi = 0;
        for (ScoreModel.PNote q : notes) meanMidi += q.midi;
        meanMidi = notes.isEmpty() ? 60 : meanMidi / notes.size();
        int done = 0;
        for (int i = 0; i < notes.size(); i++) {
            ScoreModel.PNote pn = notes.get(i);
            if (noteNames && !VoiceRegle.spoken(pn.syl)) continue;   // Règle : note non prononcée
            if (pr != null && i == 0) pr.update(0, distinct.size(), "");
            PsolaSinger.Analysed an = sample(c, key, vid, units.get(i));
            if (!an.valid()) continue;
            int onset = an.onsetSamples();
            int start = (int) Math.round(pn.start * beatSec * sr);
            int noteLen = (int) Math.round(pn.dur * beatSec * sr);
            int lv;
            boolean held = pn.dur > 1.0 + 1e-6;
            if (held && !VoiceSynth.holdSilent) {
                // option « tenir le son » : la note prolongée (tiret « - ») est tenue presque toute sa durée
                lv = noteLen - Math.min((int) (0.06 * sr), noteLen / 8);
            } else {
                // note prononcée une seule fois, sur un temps : part réglable (20 à 80 %), puis silence
                // (jusqu'à la note suivante, y compris pendant les « - » si « se taire » est choisi)
                lv = (int) (VoiceSynth.noteFraction * Math.min(1.0, pn.dur) * beatSec * sr);
            }
            lv = Math.max(lv, Math.min(noteLen, (int) (0.10 * sr)));
            float[] seg = PsolaSinger.render(an, VoiceSynth.midiToHz(VoiceRegle.pitch(pn.midi, meanMidi)), lv);   // Règle : écart de hauteur
            int off = start - onset;
            for (int j = 0; j < seg.length; j++) {
                int idx = off + j;
                if (idx >= 0 && idx < total) out[idx] += seg[j];
            }
        }
        return out;
    }
}
