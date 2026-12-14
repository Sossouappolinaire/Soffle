package com.solfege.master;

import android.util.Base64;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Client minimal de l'API Speechify (synthèse vocale) : liste des voix et « texte → WAV ».
 * Le texte envoyé est une syllabe (« do », « sau »…) : l'accord sur la note est fait ensuite
 * par {@link PsolaSinger}. Essaie l'adresse actuelle de l'API puis l'ancienne.
 */
public final class SpeechifyClient {
    private SpeechifyClient() {}

    public static final String DEFAULT_MODEL = "simba-3.0";   // simba-3.2 : voix anglaises seulement
    public static final String DEFAULT_LANG = "fr-FR";
    private static final String[] HOSTS = {"https://api.speechify.ai", "https://api.sws.speechify.com"};

    public static final class Voice {
        public String id = "", name = "", gender = "", locale = "";
        public boolean female() { return gender.toLowerCase().contains("female"); }
        public boolean male() { return !female() && gender.toLowerCase().contains("male"); }
    }

    private static volatile int preferred = 0;   // adresse qui a répondu en dernier : essayée en premier

    /**
     * Appel HTTP avec repli sur l'autre adresse (réseau ou 404) et nouvel essai en cas de coupure ou de lenteur
     * du réseau. Renvoie {code, corps}.
     */
    public static Object[] call(String method, String path, String json, String key) throws Exception {
        Exception last = null;
        Object[] lastResp = null;
        for (int h = 0; h < HOSTS.length; h++) {
            int idx = (preferred + h) % HOSTS.length;
            String host = HOSTS[idx];
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    Object[] r = http(method, host + path, json, key);
                    int code = (Integer) r[0];
                    if (code == 404 && h < HOSTS.length - 1) { lastResp = r; break; }   // autre adresse
                    preferred = idx;
                    return r;
                } catch (java.io.IOException e) {
                    last = e;
                    try { Thread.sleep(800); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
                }
            }
        }
        if (lastResp != null) return lastResp;
        throw new Exception("connexion à la voix impossible (réseau lent ou coupé) : "
                + (last != null ? last.getMessage() : "API voix injoignable"));
    }

    private static Object[] http(String method, String url, String json, String key) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(30000);
        c.setReadTimeout(60000);
        c.setRequestProperty("Authorization", "Bearer " + key);
        c.setRequestProperty("Accept", "application/json");
        if (json != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            try (OutputStream os = c.getOutputStream()) { os.write(json.getBytes("UTF-8")); }
        }
        int code = c.getResponseCode();
        InputStream is = code >= 200 && code < 300 ? c.getInputStream() : c.getErrorStream();
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        if (is != null) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
        }
        return new Object[]{code, bos.toString("UTF-8")};
    }

    public static List<Voice> voices(String key) throws Exception {
        Object[] r = call("GET", "/v1/voices", null, key);
        int code = (Integer) r[0];
        if (code < 200 || code >= 300) throw new Exception(errorText(code, (String) r[1]));
        String body = ((String) r[1]).trim();
        JSONArray arr = body.startsWith("[") ? new JSONArray(body) : new JSONObject(body).optJSONArray("voices");
        List<Voice> out = new ArrayList<>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            Voice v = new Voice();
            v.id = o.optString("id", "");
            v.name = o.optString("display_name", o.optString("name", v.id));
            v.gender = o.optString("gender", "");
            v.locale = o.optString("locale", "");
            JSONArray models = o.optJSONArray("models");
            if (v.locale.isEmpty() && models != null && models.length() > 0) {
                JSONObject m0 = models.optJSONObject(0);
                JSONArray langs = m0 == null ? null : m0.optJSONArray("languages");
                JSONObject l0 = langs == null ? null : langs.optJSONObject(0);
                if (l0 != null) v.locale = l0.optString("locale", "");
            }
            if (!v.id.isEmpty()) out.add(v);
        }
        return out;
    }

    /** Parle {@code text} avec la voix donnée ; renvoie un fichier WAV. */
    public static byte[] speak(String key, String voiceId, String text, String model, String lang) throws Exception {
        for (int attempt = 0; attempt < 4; attempt++) {
            JSONObject body = new JSONObject()
                    .put("input", text)
                    .put("voice_id", voiceId)
                    .put("audio_format", "wav")
                    .put("model", model == null || model.isEmpty() ? DEFAULT_MODEL : model);
            if (lang != null && !lang.isEmpty()) body.put("language", lang);
            Object[] r = call("POST", "/v1/audio/speech", body.toString(), key);
            int code = (Integer) r[0];
            String resp = (String) r[1];
            if (code >= 200 && code < 300) {
                String b64 = new JSONObject(resp).optString("audio_data", "");
                if (b64.isEmpty()) throw new Exception("la voix n'a renvoyé aucun son");
                return Base64.decode(b64, Base64.DEFAULT);
            }
            if (code == 429 || code >= 500) {          // limite de 1 requête/seconde : on attend et on réessaie
                Thread.sleep(1500L * (attempt + 1));
                continue;
            }
            // modèle réservé à l'anglais : on passe à simba-3.0, qui accepte les autres langues
            if (code == 400 && resp.contains("simba-3.0") && !"simba-3.0".equals(model)) { model = "simba-3.0"; continue; }
            if ((code == 400 || code == 422) && lang != null && !lang.isEmpty()) { lang = ""; continue; }   // langue refusée
            throw new Exception(errorText(code, resp));
        }
        throw new Exception("service voix occupé (limite de requêtes), réessayez dans un instant");
    }

    private static String errorText(int code, String body) {
        String detail = body;
        try {
            JSONObject o = new JSONObject(body);
            JSONObject e = o.optJSONObject("error");
            detail = e != null ? e.optString("message", body) : o.optString("message", o.optString("detail", body));
        } catch (Exception ignored) { }
        if (code == 401 || code == 403) return "clé voix refusée (" + code + ")";
        if (code == 402) return "crédit voix épuisé : " + detail;
        if (code == 429) return "limite de requêtes voix atteinte (429)";
        if (code == 404) return "service voix introuvable (404)";
        return "erreur voix " + code + " : " + detail;
    }
}
