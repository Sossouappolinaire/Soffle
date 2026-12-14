package com.solfege.master;

import android.util.Base64;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Lecture d'une partition en solfège chiffré (écrite à la main ou imprimée, sans portée)
 * par une IA de vision. Clé « sk-ant-… » : API Anthropic (Claude) ; sinon API Groq.
 */
public final class SolfaAiReader {
    private SolfaAiReader() {}

    public static final String DEFAULT_GROQ_MODEL = "qwen/qwen3.8-27b";
    public static final String DEFAULT_CLAUDE_MODEL = "claude-sonnet-5-5";

    public static final class Result {
        public String tonic = "";
        public String lyrics = "";   // paroles lues sous les notes (syllabes séparées par des espaces)
        public int tempo = 0;        // battements par minute écrits sur la partition (0 = non indiqué)
        public String meter = "";    // mesure lue, par exemple « 4/4 »
        public final String[] voices = new String[]{"", "", "", ""};
    }

    private static final String PROMPT =
            "Tu lis une partition chorale en SOLFÈGE CHIFFRÉ (tonic sol-fa), souvent écrite à la main, "
            + "avec 4 voix par système : S (soprano), A (alto), T (ténor), B (basse). "
            + "Notation : les notes sont d r m f s l t (do ré mi fa sol la si) ; une apostrophe après la lettre "
            + "(d') = octave au-dessus ; une virgule après la lettre (s,) = octave en dessous ; "
            + "le signe : sépare les temps ; le tiret - prolonge la note précédente ; un temps vide = silence ; "
            + "un point . entre deux notes d'une même case sépare des fractions de temps égales (d.r = deux demi-temps) ; une virgule placée entre deux notes, sur la ligne des notes, sépare des quarts de temps "
            + "(d,r.m,f = quatre doubles croches), à ne pas confondre avec la petite virgule écrite SOUS une lettre (s,) qui veut dire octave en dessous ; "
            + "les traits verticaux entre les cases sont les barres de mesure. "
            + "Attention : à la main, la lettre r ressemble parfois à z ou 2, et l à un 1 ; la tonalité est écrite "
            + "près du titre (par exemple « do = Do »). "
            + "Recopie TOUTES les mesures, système après système, de gauche à droite et de haut en bas, "
            + "sans jamais mélanger les paroles aux notes. Pour chaque voix, donne UNE seule ligne contenant toutes ses mesures "
            + "dans l'ordre, séparées par le caractère |, en gardant exactement les : et les - . "
            + "Si une voix est vide dans une mesure, laisse cette mesure vide pour cette voix (garde le |). "
            + "Recopie aussi les PAROLES (le texte chanté, écrit sous les notes, ou le premier couplet s'il y en a "
            + "plusieurs) dans l'ordre de lecture, dans le champ \"paroles\" : coupe les mots en syllabes séparées par "
            + "des tirets quand la partition les sépare (ex. « Je-sus m'a sau-vé »), sans numéro de couplet ni "
            + "ponctuation inutile. S'il n'y a pas de paroles, laisse \"paroles\" vide. "
            + "Réponds UNIQUEMENT avec un objet JSON, sans texte autour et sans balises : "
            + "{\"tonalite\":\"Do\",\"mesure\":\"4/4\",\"tempo\":0,\"S\":\"...\",\"A\":\"...\",\"T\":\"...\",\"B\":\"...\",\"paroles\":\"...\"} "
            + "(mesure = le chiffrage lu près du titre, tempo = nombre de temps par minute s'il est écrit, sinon 0).";

    /** Partition sur portées : l'IA lit les notes (noms de notes), le code les convertit en solfège chiffré. */
    private static final String STAFF_PROMPT =
            "Tu lis une partition chorale écrite sur PORTÉES (notation classique) à 4 voix mixtes : S (soprano), "
            + "A (alto), T (ténor), B (basse), une portée par voix (parfois deux voix sur la même portée : sépare-les, "
            + "hampes vers le haut = voix haute). Lis TOUTE la partition, système après système, de gauche à droite "
            + "et de haut en bas, mesure par mesure, SANS oublier les silences ni les barres de mesure. "
            + "Pour chaque voix, donne UNE seule ligne avec toutes ses mesures dans l'ordre, séparées par le caractère | . "
            + "Dans une mesure, écris les TEMPS séparés par : . Le temps est la noire (la noire pointée pour les mesures "
            + "6/8, 9/8, 12/8 ; la blanche pour 2/2). Un temps contient : une note écrite par son nom (voir plus bas) ; "
            + "ou - (la note précédente continue pendant ce temps : blanche, ronde, note liée) ; ou rien (silence d'un temps). "
            + "Si un temps est partagé, sépare ses fractions égales par un point . : deux croches = \"G4.A4\" ; "
            + "quatre doubles-croches = \"G4.A4.B4.C5\" ; croche pointée + double-croche = \"G4.-.-.A4\" ; "
            + "silence de croche puis croche = \"0.G4\" ; triolet de croches = \"G4.A4.B4\". "
            + "Exemples (4/4) : noire,noire,blanche = \"G4:A4:B4:-\" ; noire pointée + croche puis blanche = \"G4:-.A4:B4:-\" ; "
            + "noire, soupir, noire, soupir = \"G4::A4:\" ; mesure entière de silence = \":::\" (4 temps vides). "
            + "Si la première mesure est incomplète (anacrouse), écris seulement ses temps. Si une voix ne chante pas dans "
            + "une mesure, laisse cette mesure vide pour cette voix (garde le |). Recopie les mesures telles qu'elles sont "
            + "écrites, une seule fois (ne développe pas les reprises). "
            + "Les NOTES s'écrivent avec les lettres C D E F G A B (do ré mi fa sol la si), suivies de # ou b si la note est "
            + "altérée, puis du numéro d'octave scientifique (le do du milieu du piano = C4). Écris la hauteur RÉELLE : "
            + "applique les dièses ou bémols de l'armure (en sol majeur, un fa s'écrit F#4) et les altérations accidentelles "
            + "de la mesure. Une clé de sol avec un petit 8 dessous sonne une octave plus bas que la note écrite. "
            + "Donne aussi : \"armure\" = nombre entier de dièses (positif) ou de bémols (négatif) à la clé, \"tonalite\" = "
            + "nom de la gamme majeure correspondante, \"mesure\" = le chiffrage (ex. \"4/4\"), \"tempo\" = nombre de "
            + "temps par minute s'il est écrit (par exemple noire = 88), sinon 0. "
            + "Recopie aussi les PAROLES (texte chanté sous les portées, premier couplet) dans l'ordre de lecture, dans "
            + "le champ \"paroles\" : coupe les mots en syllabes séparées par des tirets (ex. « Lou-ez l'É-ter-nel »), "
            + "sans numéro de couplet. S'il n'y a pas de paroles, laisse \"paroles\" vide. "
            + "Réponds UNIQUEMENT avec un objet JSON, sans texte autour et sans balises : "
            + "{\"armure\":1,\"tonalite\":\"Sol\",\"mesure\":\"4/4\",\"tempo\":88,\"S\":\"...\",\"A\":\"...\",\"T\":\"...\",\"B\":\"...\",\"paroles\":\"...\"}";

    public static Result read(String apiKey, String model, byte[] jpeg) throws Exception {
        return read(apiKey, model, jpeg, false);
    }

    /** {@code staff} vrai : partition sur portées (notes + silences + mesures), convertie en solfège chiffré. */
    public static Result read(String apiKey, String model, byte[] jpeg, boolean staff) throws Exception {
        String b64 = Base64.encodeToString(jpeg, Base64.NO_WRAP);
        boolean claude = apiKey.startsWith("sk-ant-");
        String prompt = staff ? STAFF_PROMPT : PROMPT;
        String text = claude ? callClaude(apiKey, model, b64, prompt) : callGroq(apiKey, model, b64, prompt);
        return staff ? parseStaff(text) : parse(text);
    }

    /** Erreur HTTP portant le corps brut de la réponse (pour récupérer « failed_generation »). */
    static final class HttpError extends Exception {
        final int code;
        final String body;
        HttpError(int code, String message, String body) {
            super(message);
            this.code = code;
            this.body = body == null ? "" : body;
        }
    }

    private static String callGroq(String key, String model, String b64, String prompt) throws Exception {
        String m = model.isEmpty() ? DEFAULT_GROQ_MODEL : model;
        String[][] auth = new String[][]{{"Authorization", "Bearer " + key}};
        String url = "https://api.groq.com/openai/v1/chat/completions";
        // 1re tentative : mode JSON strict ; 2e : sans contrainte de format (on extrait le JSON nous-mêmes)
        String lastFailed = "";
        for (int attempt = 0; attempt < 2; attempt++) {
            JSONObject img = new JSONObject().put("type", "image_url")
                    .put("image_url", new JSONObject().put("url", "data:image/jpeg;base64," + b64));
            JSONObject txt = new JSONObject().put("type", "text").put("text", prompt);
            JSONObject msg = new JSONObject().put("role", "user")
                    .put("content", new JSONArray().put(txt).put(img));
            JSONObject body = new JSONObject()
                    .put("model", m)
                    .put("temperature", 0)
                    .put("max_tokens", 8000)
                    .put("messages", new JSONArray().put(msg));
            if (attempt == 0) body.put("response_format", new JSONObject().put("type", "json_object"));
            try {
                String resp = post(url, body.toString(), auth);
                return new JSONObject(resp).getJSONArray("choices").getJSONObject(0)
                        .getJSONObject("message").getString("content");
            } catch (HttpError e) {
                String fg = failedGeneration(e.body);
                if (e.code == 400 && fg != null) {
                    if (!fg.isEmpty()) lastFailed = fg;
                    continue; // on retente sans response_format
                }
                throw e;
            }
        }
        // Les deux tentatives ont échoué : on tente de récupérer ce que le modèle avait écrit.
        if (!lastFailed.isEmpty()) return lastFailed;
        throw new Exception("l'IA n'a pas réussi à produire une réponse exploitable. "
                + "Réessayez, ou rognez l'image sur quelques systèmes à la fois.");
    }

    /** Renvoie le texte de error.failed_generation (éventuellement vide), ou null si ce n'est pas ce type d'erreur. */
    private static String failedGeneration(String body) {
        try {
            JSONObject e = new JSONObject(body).optJSONObject("error");
            if (e == null) return null;
            if (e.has("failed_generation")) return e.optString("failed_generation", "");
            String msg = e.optString("message", "");
            if (msg.contains("Failed to generate JSON")) return "";
        } catch (Exception ignored) { }
        return null;
    }

    private static String callClaude(String key, String model, String b64, String prompt) throws Exception {
        JSONObject img = new JSONObject().put("type", "image").put("source", new JSONObject()
                .put("type", "base64").put("media_type", "image/jpeg").put("data", b64));
        JSONObject txt = new JSONObject().put("type", "text").put("text", prompt);
        JSONObject msg = new JSONObject().put("role", "user").put("content", new JSONArray().put(img).put(txt));
        JSONObject body = new JSONObject()
                .put("model", model.isEmpty() ? DEFAULT_CLAUDE_MODEL : model)
                .put("max_tokens", 8000)
                .put("messages", new JSONArray().put(msg));
        String resp = post("https://api.anthropic.com/v1/messages", body.toString(),
                new String[][]{{"x-api-key", key}, {"anthropic-version", "2023-06-01"}});
        JSONArray content = new JSONObject(resp).getJSONArray("content");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < content.length(); i++) {
            JSONObject c = content.getJSONObject(i);
            if ("text".equals(c.optString("type"))) sb.append(c.getString("text"));
        }
        return sb.toString();
    }

    private static String post(String url, String json, String[][] headers) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod("POST");
        c.setConnectTimeout(20000);
        c.setReadTimeout(120000);
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json");
        for (String[] h : headers) c.setRequestProperty(h[0], h[1]);
        try (OutputStream os = c.getOutputStream()) {
            os.write(json.getBytes("UTF-8"));
        }
        int code = c.getResponseCode();
        InputStream is = code >= 200 && code < 300 ? c.getInputStream() : c.getErrorStream();
        String out = readAll(is);
        if (code < 200 || code >= 300) {
            String detail = out;
            try {
                JSONObject e = new JSONObject(out).optJSONObject("error");
                if (e != null) detail = e.optString("message", out);
            } catch (Exception ignored) { }
            if (code == 401 || code == 403) throw new HttpError(code, "clé API refusée (" + code + ")", out);
            if (code == 404) throw new HttpError(code, "modèle introuvable ou retiré (" + detail + "). "
                    + "Videz le champ « modèle » ou saisissez un modèle de vision actuel.", out);
            throw new HttpError(code, "erreur " + code + " : " + detail, out);
        }
        return out;
    }

    private static String readAll(InputStream is) throws Exception {
        if (is == null) return "";
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toString("UTF-8");
    }

    /** Répare les défauts courants : sauts de ligne bruts dans les chaînes, virgules finales, guillemets typographiques. */
    private static String repairJson(String j) {
        StringBuilder sb = new StringBuilder();
        boolean inStr = false, esc = false;
        for (int i = 0; i < j.length(); i++) {
            char ch = j.charAt(i);
            if (inStr) {
                if (esc) { sb.append(ch); esc = false; continue; }
                if (ch == '\\') { sb.append(ch); esc = true; continue; }
                if (ch == '"') { inStr = false; sb.append(ch); continue; }
                if (ch == '\n' || ch == '\r') { sb.append(' '); continue; }
                if (ch == '\t') { sb.append(' '); continue; }
                sb.append(ch);
            } else {
                if (ch == '"') inStr = true;
                if (ch == '\u201c' || ch == '\u201d') ch = '"';
                sb.append(ch);
            }
        }
        return sb.toString().replaceAll(",\\s*([}\\]])", "$1");
    }

    private static JSONObject extractJson(String text) throws Exception {
        // Certains modèles (Qwen…) peuvent renvoyer leur réflexion entre <think>…</think>
        text = text.replaceAll("(?s)<think>.*?</think>", "");
        int a = text.indexOf('{'), b = text.lastIndexOf('}');
        if (a < 0 || b <= a) throw new Exception("réponse de l'IA illisible");
        try {
            return new JSONObject(text.substring(a, b + 1));
        } catch (Exception first) {
            return new JSONObject(repairJson(text.substring(a, b + 1)));
        }
    }

    private static String lyricsOf(JSONObject o) {
        Object pl = o.opt("paroles");
        if (pl == null || pl == JSONObject.NULL) pl = o.opt("lyrics");
        if (pl instanceof JSONArray) {
            JSONArray la = (JSONArray) pl;
            StringBuilder lb = new StringBuilder();
            for (int j = 0; j < la.length(); j++) lb.append(j > 0 ? " " : "").append(la.optString(j));
            return lb.toString().trim();
        } else if (pl != null && pl != JSONObject.NULL) {
            return String.valueOf(pl).trim();
        }
        return "";
    }

    /** Texte d'une voix : une chaîne, ou une liste de mesures. */
    private static String voiceText(JSONObject o, String key) {
        Object v = o.opt(key);
        if (v == null || v == JSONObject.NULL) v = o.opt(key.toLowerCase());
        if (v == null || v == JSONObject.NULL) return "";
        if (v instanceof JSONArray) {
            JSONArray arr = (JSONArray) v;
            StringBuilder sb = new StringBuilder();
            for (int j = 0; j < arr.length(); j++) {
                if (j > 0) sb.append(" | ");
                sb.append(arr.optString(j));
            }
            return sb.toString();
        }
        return String.valueOf(v);
    }

    private static void readExtras(JSONObject o, Result r) {
        r.tempo = Math.max(0, o.optInt("tempo", 0));
        r.meter = o.optString("mesure", "");
        if ("null".equals(r.meter)) r.meter = "";
    }

    static Result parse(String text) throws Exception {
        JSONObject o = extractJson(text);
        Result r = new Result();
        r.tonic = o.optString("tonalite", o.optString("tonalité", o.optString("tonic", "")));
        if ("null".equals(r.tonic)) r.tonic = "";
        r.lyrics = lyricsOf(o);
        readExtras(o, r);
        String[] keys = {"S", "A", "T", "B"};
        for (int i = 0; i < 4; i++) r.voices[i] = voiceText(o, keys[i]);
        return r;
    }

    /** Partition sur portées : noms de notes lus par l'IA → solfège chiffré (tonalité, mesures, silences). */
    static Result parseStaff(String text) throws Exception {
        JSONObject o = extractJson(text);
        Result r = new Result();
        String tonalite = o.optString("tonalite", o.optString("tonalité", ""));
        if ("null".equals(tonalite)) tonalite = "";
        int ks;
        String arm = o.optString("armure", "").trim();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("([+-]?\\d+)\\s*([♯#b♭])?").matcher(arm);
        if (m.find()) {
            ks = Integer.parseInt(m.group(1).replace("+", ""));
            String sign = m.group(2);
            if (sign != null && (sign.equals("♭") || sign.equals("b")) && ks > 0) ks = -ks;
            ks = Math.max(-7, Math.min(7, ks));
        } else {
            ks = StaffToSolfa.keySigFromName(tonalite);
        }
        r.tonic = SolfaParser.TONIC_NAMES[StaffToSolfa.tonicPc(ks)];
        r.lyrics = lyricsOf(o);
        readExtras(o, r);
        String[] keys = {"S", "A", "T", "B"};
        for (int i = 0; i < 4; i++) r.voices[i] = StaffToSolfa.voice(voiceText(o, keys[i]), i, ks);
        return r;
    }
}
