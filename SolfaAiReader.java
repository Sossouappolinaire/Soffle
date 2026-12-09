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
        public final String[] voices = new String[]{"", "", "", ""};
    }

    private static final String PROMPT =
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

    public static Result read(String apiKey, String model, byte[] jpeg) throws Exception {
        String b64 = Base64.encodeToString(jpeg, Base64.NO_WRAP);
        boolean claude = apiKey.startsWith("sk-ant-");
        String text = claude ? callClaude(apiKey, model, b64) : callGroq(apiKey, model, b64);
        return parse(text);
    }

    private static String callGroq(String key, String model, String b64) throws Exception {
        JSONObject img = new JSONObject().put("type", "image_url")
                .put("image_url", new JSONObject().put("url", "data:image/jpeg;base64," + b64));
        JSONObject txt = new JSONObject().put("type", "text").put("text", PROMPT);
        JSONObject msg = new JSONObject().put("role", "user").put("content", new JSONArray().put(txt).put(img));
        JSONObject body = new JSONObject()
                .put("model", model.isEmpty() ? DEFAULT_GROQ_MODEL : model)
                .put("temperature", 0)
                .put("max_tokens", 8000)
                .put("response_format", new JSONObject().put("type", "json_object"))
                .put("messages", new JSONArray().put(msg));
        String resp = post("https://api.groq.com/openai/v1/chat/completions", body.toString(),
                new String[][]{{"Authorization", "Bearer " + key}});
        return new JSONObject(resp).getJSONArray("choices").getJSONObject(0)
                .getJSONObject("message").getString("content");
    }

    private static String callClaude(String key, String model, String b64) throws Exception {
        JSONObject img = new JSONObject().put("type", "image").put("source", new JSONObject()
                .put("type", "base64").put("media_type", "image/jpeg").put("data", b64));
        JSONObject txt = new JSONObject().put("type", "text").put("text", PROMPT);
        JSONObject msg = new JSONObject().put("role", "user").put("content", new JSONArray().put(img).put(txt));
        JSONObject body = new JSONObject()
                .put("model", model.isEmpty() ? DEFAULT_CLAUDE_MODEL : model)
                .put("max_tokens", 4000)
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
