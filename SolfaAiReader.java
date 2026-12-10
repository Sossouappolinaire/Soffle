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
 * Lecture d'une partition par une IA de vision : solfège chiffré (écrit à la main ou imprimé) ou partition sur portées
 * (photo, scan, lignes courbées) — dans les deux cas le résultat est du solfège chiffré, une ligne par voix. Clé « sk-ant-… » : API Anthropic (Claude) ; sinon API Groq.
 */
public final class SolfaAiReader {
    private SolfaAiReader() {}

    public static final String DEFAULT_GROQ_MODEL = "qwen/qwen3.8-27b";
    public static final String DEFAULT_CLAUDE_MODEL = "claude-sonnet-5-5";

    public static final class Result {
        public String tonic = "";
        public final String[] voices = new String[]{"", "", "", ""};
    }

    /** Prompt de la version 10 : solfège chiffré seul (celui qui lisait bien les images). */
    private static final String PROMPT_SOLFA =
            "Tu lis une partition chorale en SOLFÈGE CHIFFRÉ (tonic sol-fa), souvent écrite à la main, "
            + "avec 4 voix par système : S (soprano), A (alto), T (ténor), B (basse). "
            + "Notation : les notes sont d r m f s l t (do ré mi fa sol la si) ; une apostrophe après la lettre "
            + "(d') = octave au-dessus ; une virgule après la lettre (s,) = octave en dessous ; "
            + "le signe : sépare les temps ; le tiret - prolonge la note précédente ; un temps vide = silence ; "
            + "les traits verticaux entre les cases sont les barres de mesure. "
            + "Attention : à la main, la lettre r ressemble parfois à z ou 2, et l à un 1 ; la tonalité est écrite "
            + "près du titre (par exemple « do = Do »). "
            + "Recopie TOUTES les mesures, système après système, de gauche à droite et de haut en bas, "
            + "en ignorant les paroles. Pour chaque voix, donne UNE seule ligne contenant toutes ses mesures "
            + "dans l'ordre, séparées par le caractère |, en gardant exactement les : et les - . "
            + "Si une voix est vide dans une mesure, laisse cette mesure vide pour cette voix (garde le |). "
            + "Réponds UNIQUEMENT avec un objet JSON, sans texte autour et sans balises : "
            + "{\"tonalite\":\"Do\",\"S\":\"...\",\"A\":\"...\",\"T\":\"...\",\"B\":\"...\"}";

    /** Prompt pour une photo de partition sur portées (utilisé seulement si des lignes de portée ont été détectées). */
    private static final String PROMPT_STAFF =
            "Tu lis une partition chorale à 4 voix : S (soprano), A (alto), T (ténor), B (basse). Elle est de l'un de ces deux types, "
            + "souvent photographiée ou scannée (lignes parfois courbées, texte penché, marges vides, paroles sous les notes). "
            + "TYPE 1 - SOLFÈGE CHIFFRÉ (tonic sol-fa), parfois écrit à la main : les notes sont d r m f s l t ; "
            + "une apostrophe (d') = octave au-dessus, une virgule (s,) = octave en dessous ; ':' sépare les temps ; "
            + "'-' prolonge la note précédente ; un temps vide = silence ; les traits verticaux sont les barres de mesure. "
            + "À la main, r ressemble parfois à z ou 2, et l à 1. "
            + "TYPE 2 - PARTITION SUR PORTÉES (clés de sol et de fa, notes sur 5 lignes). Sur deux portées reliées par une accolade, "
            + "la portée du haut porte S (hampes vers le haut) et A (hampes vers le bas), celle du bas porte T (hampes vers le haut) "
            + "et B (hampes vers le bas) ; avec 4 portées, une portée par voix. Lis chaque note avec soin (ligne ou interligne, clé, "
            + "armure, dièses et bémols accidentels) puis CONVERTIS-LA en solfège chiffré RELATIF à la tonique de l'armure "
            + "(majeur : do = tonique ; d r m f s l t = les 7 degrés ; di/ri/fi… ne sont pas utilisés : écris la note altérée "
            + "avec # ou b après la lettre, par exemple f#). Octave : une lettre sans marque est dans l'octave du milieu pour S et A "
            + "(la tonique la plus proche du do central) et une octave plus bas pour T et B ; ajoute ' ou , si la note sort de cette octave. "
            + "RYTHME (les deux types) : un temps = une noire. Écris un temps par case séparée par ':'. Noire = 1 case ; "
            + "blanche = la note puis '-' dans la case suivante ; ronde = la note puis 3 cases '-' ; deux croches dans un temps = collées "
            + "dans la même case (dr) ; pause = case vide. Une mesure = les temps entre deux barres. "
            + "Exemple : d:r:m:- | f:s:l:t | d':-:-:- . "
            + "Recopie TOUTES les mesures, système après système, de gauche à droite et de haut en bas, en ignorant les paroles et "
            + "les indications (rit., refrain, numéro de page, titre). Pour chaque voix, donne UNE seule ligne contenant toutes ses mesures "
            + "dans l'ordre, séparées par |. Si une voix est vide dans une mesure, laisse cette mesure vide pour elle (garde le |). "
            + "La tonalité (armure ou « do = … ») se donne par le nom de la tonique majeure : Do, Sol, Ré, La, Mi, Si, Fa, Si♭, Mi♭, La♭… "
            + "Réponds UNIQUEMENT avec un objet JSON, sans texte autour et sans balises : "
            + "{\"tonalite\":\"Do\",\"S\":\"...\",\"A\":\"...\",\"T\":\"...\",\"B\":\"...\"}";

    public static Result read(String apiKey, String model, byte[] jpeg) throws Exception {
        return read(apiKey, model, jpeg, false);
    }

    /** staffHint = true : l'analyse a vu des portées (photo courbée) ; false : solfège chiffré sans portée. */
    public static Result read(String apiKey, String model, byte[] jpeg, boolean staffHint) throws Exception {
        // pas de « mode JSON » côté serveur (erreur 400 « Failed to generate JSON ») : parse() extrait l'objet lui-même,
        // et une réponse illisible est redemandée avec l'autre consigne
        Result r = null;
        try {
            r = readWith(apiKey, model, jpeg, staffHint ? PROMPT_STAFF : PROMPT_SOLFA);
        } catch (org.json.JSONException e) {
            // JSON mal formé : on réessaie
        } catch (Exception e) {
            if (!"réponse de l'IA illisible".equals(e.getMessage())) throw e;
        }
        if (r == null || isEmpty(r)) r = readWith(apiKey, model, jpeg, staffHint ? PROMPT_SOLFA : PROMPT_STAFF);
        return r;
    }

    private static boolean isEmpty(Result r) {
        for (String v : r.voices) if (v != null && v.replaceAll("[\\s|:\\-]", "").length() > 0) return false;
        return true;
    }

    private static Result readWith(String apiKey, String model, byte[] jpeg, String prompt) throws Exception {
        String b64 = Base64.encodeToString(jpeg, Base64.NO_WRAP);
        boolean claude = apiKey.startsWith("sk-ant-");
        if (claude) {
            try {
                return parse(callClaude(apiKey, model, b64, prompt));
            } catch (Exception e) {
                // modèle saisi introuvable : on réessaie avec le modèle par défaut
                if (!model.isEmpty() && !model.equals(DEFAULT_CLAUDE_MODEL) && isModelError(e)) {
                    return parse(callClaude(apiKey, DEFAULT_CLAUDE_MODEL, b64, prompt));
                }
                throw e;
            }
        }
        Exception first;
        try {
            return parse(callGroq(apiKey, model, b64, prompt));
        } catch (Exception e) {
            if (!isModelError(e)) throw e;
            first = e;
        }
        // le modèle par défaut ou saisi n'existe plus : on cherche les modèles de vision actuellement proposés
        Exception last = first;
        int tried = 0;
        for (String m : visionModels(apiKey)) {
            if (m.equals(model) || m.equals(DEFAULT_GROQ_MODEL)) continue;
            if (tried++ >= 4) break;
            try {
                return parse(callGroq(apiKey, m, b64, prompt));
            } catch (Exception e) {
                last = e;
            }
        }
        throw new Exception(first.getMessage() + " (essai automatique d'autres modèles de vision : " + last.getMessage() + ")");
    }

    private static boolean isModelError(Exception e) {
        String m = e.getMessage() == null ? "" : e.getMessage().toLowerCase();
        if (m.startsWith("erreur 429")) return false;   // quota atteint : changer de modèle n'est pas le remède
        return m.contains("modèle introuvable") || m.contains("model") || m.contains("décommission") || m.contains("decommission");
    }

    /** Modèles susceptibles de lire une image, d'après la liste que Groq propose aujourd'hui. */
    private static java.util.List<String> visionModels(String key) {
        java.util.List<String> out = new java.util.ArrayList<>();
        try {
            String resp = get("https://api.groq.com/openai/v1/models", new String[][]{{"Authorization", "Bearer " + key}});
            JSONArray data = new JSONObject(resp).getJSONArray("data");
            for (int i = 0; i < data.length(); i++) {
                String id = data.getJSONObject(i).optString("id", "");
                String l = id.toLowerCase();
                boolean bad = l.contains("whisper") || l.contains("guard") || l.contains("tts") || l.contains("embed")
                        || l.contains("allam") || l.contains("compound");
                boolean vision = l.contains("llama-4") || l.contains("vision") || l.contains("-vl") || l.contains("scout")
                        || l.contains("maverick") || l.contains("qwen");
                if (!bad && vision) out.add(id);
            }
        } catch (Exception ignored) { }
        return out;
    }

    private static String get(String url, String[][] headers) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        for (String[] h : headers) c.setRequestProperty(h[0], h[1]);
        int code = c.getResponseCode();
        if (code < 200 || code >= 300) throw new Exception("erreur " + code);
        return readAll(c.getInputStream());
    }

    private static String callGroq(String key, String model, String b64, String prompt) throws Exception {
        JSONObject img = new JSONObject().put("type", "image_url")
                .put("image_url", new JSONObject().put("url", "data:image/jpeg;base64," + b64));
        JSONObject txt = new JSONObject().put("type", "text").put("text", prompt);
        JSONObject msg = new JSONObject().put("role", "user").put("content", new JSONArray().put(txt).put(img));
        JSONObject body = new JSONObject()
                .put("model", model.isEmpty() ? DEFAULT_GROQ_MODEL : model)
                .put("temperature", 0)
                .put("max_tokens", 8000)
                .put("messages", new JSONArray().put(msg));
        String resp = null;
        for (int essai = 0; resp == null; essai++) {
            try {
                resp = post("https://api.groq.com/openai/v1/chat/completions", body.toString(),
                        new String[][]{{"Authorization", "Bearer " + key}});
            } catch (Exception e) {
                // quota gratuit par minute atteint (429) : on attend le délai demandé puis on recommence
                long attente = retryDelay(e.getMessage());
                if (attente < 0 || essai >= 4) throw e;
                Thread.sleep(attente);
            }
        }
        JSONObject choice = new JSONObject(resp).getJSONArray("choices").getJSONObject(0);
        if ("length".equals(choice.optString("finish_reason"))) {
            throw new Exception("la partition est trop longue pour une seule lecture. "
                    + "Recadrez la photo sur 1 ou 2 systèmes et réessayez dans une minute.");
        }
        return choice.getJSONObject("message").getString("content");
    }

    /** Millisecondes à attendre après une erreur 429, ou -1 si ce n'est pas une limite par minute. */
    private static long retryDelay(String message) {
        if (message == null || !message.startsWith("erreur 429")) return -1;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("try again in (?:(\\d+)m)?([\\d.]+)s").matcher(message);
        if (!m.find()) return -1;
        double sec = Double.parseDouble(m.group(2)) + (m.group(1) == null ? 0 : 60 * Integer.parseInt(m.group(1)));
        if (sec > 90) return -1;   // limite journalière : inutile d'attendre
        return (long) ((sec + 3) * 1000);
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
            if (code == 401 || code == 403) throw new Exception("clé API refusée (" + code + ")");
            if (code == 404) throw new Exception("modèle introuvable ou retiré (" + detail + "). "
                    + "Videz le champ « modèle » ou saisissez un modèle de vision actuel.");
            throw new Exception("erreur " + code + " : " + detail);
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

    static Result parse(String text) throws Exception {
        // Certains modèles (Qwen…) peuvent renvoyer leur réflexion entre <think>…</think>
        text = text.replaceAll("(?s)<think>.*?</think>", "");
        int a = text.indexOf('{'), b = text.lastIndexOf('}');
        if (a < 0 || b <= a) throw new Exception("réponse de l'IA illisible");
        JSONObject o = new JSONObject(text.substring(a, b + 1));
        Result r = new Result();
        r.tonic = o.optString("tonalite", o.optString("tonalité", o.optString("tonic", "")));
        if ("null".equals(r.tonic)) r.tonic = "";
        String[] keys = {"S", "A", "T", "B"};
        for (int i = 0; i < 4; i++) {
            Object v = o.opt(keys[i]);
            if (v == null || v == JSONObject.NULL) v = o.opt(keys[i].toLowerCase());
            if (v == null || v == JSONObject.NULL) {
                r.voices[i] = "";
            } else if (v instanceof JSONArray) {
                JSONArray arr = (JSONArray) v;
                StringBuilder sb = new StringBuilder();
                for (int j = 0; j < arr.length(); j++) {
                    if (j > 0) sb.append(" | ");
                    sb.append(arr.optString(j));
                }
                r.voices[i] = sb.toString();
            } else {
                r.voices[i] = String.valueOf(v);
            }
        }
        return r;
    }
}
