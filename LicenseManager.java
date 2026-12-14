package com.solfege.master;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Licence : un fichier « clicence.kop » importé dans Paramètres contient DEUX clés :
 *  - la clé IA (Groq ou Claude) qui lit la partition ;
 *  - la clé voix (Speechify) qui chante les notes et les paroles.
 * Formats acceptés : JSON {"cle":"...","modele":"...","voix_cle":"...","voix_femme":"...","voix_homme":"..."}
 * (clair ou encodé en Base64), ou deux clés sur deux lignes (IA puis voix). La clé voix est facultative.
 */
public final class LicenseManager {
    private LicenseManager() {}

    private static final String PREFS = "solfege_prefs";
    private static final String K_KEY = "api_key";          // ancien stockage en clair (migration)
    private static final String K_KEY_ENC = "api_key_enc";  // clé chiffrée par le Keystore Android
    private static final String ALIAS = "solfege_licence_key";
    private static final String K_MODEL = "api_model";
    private static final String K_OK = "licence_ok";
    private static final String K_VKEY = "voice_key";            // repli en clair si Keystore indisponible
    private static final String K_VKEY_ENC = "voice_key_enc";
    private static final String K_VOK = "voice_ok";
    private static final String K_VF = "voice_id_f";
    private static final String K_VM = "voice_id_m";

    public static final class Licence {
        public String key = "";
        public String model = "";
        public String voiceKey = "";      // clé de l'API voix (Speechify), facultative
        public String voiceFemale = "";   // identifiant de voix féminine (facultatif)
        public String voiceMale = "";     // identifiant de voix masculine (facultatif)
    }

    public static final class Check {
        public final boolean ok;
        public final boolean network; // true = problème réseau (licence non remise en cause)
        public final String message;
        Check(boolean ok, boolean network, String message) {
            this.ok = ok; this.network = network; this.message = message;
        }
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static String key(Context c) {
        String enc = prefs(c).getString(K_KEY_ENC, "");
        if (!enc.isEmpty()) {
            try { return decrypt(enc); } catch (Exception e) { return ""; }
        }
        return prefs(c).getString(K_KEY, "");
    }
    public static String model(Context c) { return prefs(c).getString(K_MODEL, ""); }
    public static boolean hasKey(Context c) { return !key(c).isEmpty(); }
    public static boolean isActive(Context c) { return hasKey(c) && prefs(c).getBoolean(K_OK, false); }

    public static String voiceKey(Context c) {
        String enc = prefs(c).getString(K_VKEY_ENC, "");
        if (!enc.isEmpty()) {
            try { return decrypt(enc); } catch (Exception e) { return ""; }
        }
        return prefs(c).getString(K_VKEY, "");
    }
    public static boolean hasVoiceKey(Context c) { return !voiceKey(c).isEmpty(); }
    public static boolean isVoiceActive(Context c) { return hasVoiceKey(c) && prefs(c).getBoolean(K_VOK, false); }
    public static String voiceFemale(Context c) { return prefs(c).getString(K_VF, ""); }
    public static String voiceMale(Context c) { return prefs(c).getString(K_VM, ""); }
    public static void setVoiceIds(Context c, String female, String male) {
        prefs(c).edit().putString(K_VF, female).putString(K_VM, male).apply();
    }
    public static void setVoiceOk(Context c, boolean ok) { prefs(c).edit().putBoolean(K_VOK, ok).apply(); }

    /** Enregistre la clé voix (chiffrée) après vérification réussie. */
    public static void saveVoice(Context c, Licence l) {
        SharedPreferences.Editor ed = prefs(c).edit().putBoolean(K_VOK, true)
                .putString(K_VF, l.voiceFemale).putString(K_VM, l.voiceMale);
        try {
            ed.putString(K_VKEY_ENC, encrypt(l.voiceKey)).remove(K_VKEY);
        } catch (Exception e) {
            ed.putString(K_VKEY, l.voiceKey).remove(K_VKEY_ENC);
        }
        ed.apply();
    }

    public static void save(Context c, Licence l) {
        SharedPreferences.Editor ed = prefs(c).edit().putString(K_MODEL, l.model).putBoolean(K_OK, true);
        try {
            ed.putString(K_KEY_ENC, encrypt(l.key)).remove(K_KEY);
        } catch (Exception e) {
            ed.putString(K_KEY, l.key).remove(K_KEY_ENC); // Keystore indisponible : repli
        }
        ed.apply();
    }

    public static void setOk(Context c, boolean ok) {
        prefs(c).edit().putBoolean(K_OK, ok).apply();
    }

    public static void clear(Context c) {
        prefs(c).edit().remove(K_KEY).remove(K_KEY_ENC).remove(K_MODEL).remove(K_OK)
                .remove(K_VKEY).remove(K_VKEY_ENC).remove(K_VOK).remove(K_VF).remove(K_VM).apply();
    }

    // ------------------------------------------------------------ stockage chiffré (Keystore)

    private static SecretKey secret() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (!ks.containsAlias(ALIAS)) {
            KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            kg.init(new KeyGenParameterSpec.Builder(ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256).build());
            kg.generateKey();
        }
        return (SecretKey) ks.getKey(ALIAS, null);
    }

    private static String encrypt(String plain) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, secret());
        byte[] ct = c.doFinal(plain.getBytes("UTF-8"));
        return Base64.encodeToString(c.getIV(), Base64.NO_WRAP) + ":" + Base64.encodeToString(ct, Base64.NO_WRAP);
    }

    private static String decrypt(String stored) throws Exception {
        String[] p = stored.split(":");
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, secret(), new GCMParameterSpec(128, Base64.decode(p[0], Base64.NO_WRAP)));
        return new String(c.doFinal(Base64.decode(p[1], Base64.NO_WRAP)), "UTF-8");
    }

    // ------------------------------------------------------------ lecture du fichier

    public static Licence parse(byte[] data) throws Exception {
        String text = new String(data, "UTF-8").replace("\uFEFF", "").trim();
        if (text.isEmpty()) throw new Exception("le fichier est vide");
        Licence l = new Licence();
        if (!text.startsWith("{")) {
            // peut-être du Base64
            String dec = tryBase64(text);
            if (dec != null) text = dec.trim();
        }
        if (text.startsWith("{")) {
            JSONObject o = new JSONObject(text);
            l.key = firstString(o, "cle", "clé", "key", "api_key", "apikey").trim();
            l.model = firstString(o, "modele", "modèle", "model", "api_model").trim();
            l.voiceKey = firstString(o, "voix_cle", "voix_clé", "cle_voix", "clé_voix", "voice_key",
                    "speechify", "aispeech", "tts_key").trim();
            String both = firstString(o, "voix_id", "voice_id").trim();
            l.voiceFemale = firstString(o, "voix_femme", "voice_female", "femme").trim();
            l.voiceMale = firstString(o, "voix_homme", "voice_male", "homme").trim();
            if (l.voiceFemale.isEmpty()) l.voiceFemale = both;
            if (l.voiceMale.isEmpty()) l.voiceMale = both;
        } else {
            String[] tok = text.split("\\s+");
            l.key = tok[0];
            if (tok.length > 1) l.voiceKey = tok[1];
        }
        if (l.key.length() < 20 || !l.key.matches("[A-Za-z0-9_\\-.]+"))
            throw new Exception("la clé contenue dans le fichier n'a pas un format valide");
        if (!l.voiceKey.isEmpty() && (l.voiceKey.length() < 20 || !l.voiceKey.matches("[A-Za-z0-9_\\-.]+")))
            throw new Exception("la clé voix contenue dans le fichier n'a pas un format valide");
        return l;
    }

    private static String firstString(JSONObject o, String... names) {
        for (String n : names) {
            String v = o.optString(n, "");
            if (!v.isEmpty() && !"null".equals(v)) return v;
        }
        return "";
    }

    private static String tryBase64(String s) {
        try {
            byte[] b = Base64.decode(s, Base64.DEFAULT);
            String d = new String(b, "UTF-8");
            return d.startsWith("{") || d.trim().startsWith("{") ? d : null;
        } catch (Exception e) {
            return null;
        }
    }

    // ------------------------------------------------------------ vérification clé / quota

    /** À appeler hors du thread principal. */
    public static Check verify(String key, String model) {
        try {
            if (key.startsWith("sk-ant-")) return verifyClaude(key, model);
            return verifyGroq(key);
        } catch (java.io.IOException e) {
            return new Check(false, true, "pas de connexion Internet (" + e.getClass().getSimpleName() + ")");
        } catch (Exception e) {
            return new Check(false, false, String.valueOf(e.getMessage()));
        }
    }

    /** Vérifie la clé voix (liste des voix) : à appeler hors du thread principal. */
    public static Check verifyVoice(String voiceKey) {
        try {
            Object[] r = SpeechifyClient.call("GET", "/v1/voices", null, voiceKey);
            return interpret((Integer) r[0], (String) r[1]);
        } catch (java.io.IOException e) {
            return new Check(false, true, "pas de connexion Internet (" + e.getClass().getSimpleName() + ")");
        } catch (Exception e) {
            return new Check(false, false, String.valueOf(e.getMessage()));
        }
    }

    private static Check verifyClaude(String key, String model) throws Exception {
        JSONObject msg = new JSONObject().put("role", "user").put("content", "ok");
        JSONObject body = new JSONObject()
                .put("model", model.isEmpty() ? SolfaAiReader.DEFAULT_CLAUDE_MODEL : model)
                .put("max_tokens", 1)
                .put("messages", new JSONArray().put(msg));
        Object[] r = http("POST", "https://api.anthropic.com/v1/messages", body.toString(),
                new String[][]{{"x-api-key", key}, {"anthropic-version", "2023-06-01"}});
        return interpret((Integer) r[0], (String) r[1]);
    }

    private static Check verifyGroq(String key) throws Exception {
        Object[] r = http("GET", "https://api.groq.com/openai/v1/models", null,
                new String[][]{{"Authorization", "Bearer " + key}});
        return interpret((Integer) r[0], (String) r[1]);
    }

    private static Check interpret(int code, String out) {
        String detail = out;
        try {
            JSONObject e = new JSONObject(out).optJSONObject("error");
            if (e != null) detail = e.optString("message", out);
        } catch (Exception ignored) { }
        String low = detail == null ? "" : detail.toLowerCase();
        if (code >= 200 && code < 300) return new Check(true, false, "");
        if (code == 401 || code == 403) return new Check(false, false, "clé API refusée (" + code + ")");
        if (code == 429) return new Check(false, false, "quota ou limite de requêtes atteint (429)");
        if (code == 402 || low.contains("credit") || low.contains("billing") || low.contains("quota"))
            return new Check(false, false, "crédit / quota épuisé : " + detail);
        if (code == 404) return new Check(false, false, "modèle introuvable : " + detail);
        if (code >= 500) return new Check(false, true, "service IA indisponible (" + code + ")");
        return new Check(false, false, "erreur " + code + " : " + detail);
    }

    private static Object[] http(String method, String url, String json, String[][] headers) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setRequestProperty("Content-Type", "application/json");
        for (String[] h : headers) c.setRequestProperty(h[0], h[1]);
        if (json != null) {
            c.setDoOutput(true);
            try (OutputStream os = c.getOutputStream()) { os.write(json.getBytes("UTF-8")); }
        }
        int code = c.getResponseCode();
        InputStream is = code >= 200 && code < 300 ? c.getInputStream() : c.getErrorStream();
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        if (is != null) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
        }
        return new Object[]{code, bos.toString("UTF-8")};
    }
}
