package org.auragram;

import android.text.TextUtils;
import android.util.LruCache;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.Utilities;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Multi-provider free translator engine inspired by Nekogram & Nagram.
 * Supports Google Translate, Yandex Translate, and Microsoft Translator for free on all accounts,
 * with automatic fallback to Google Translate and optional "With original text" formatting.
 */
public final class AuraTranslator {

    public static final int PROVIDER_GOOGLE = 0;
    public static final int PROVIDER_YANDEX = 1;
    public static final int PROVIDER_MICROSOFT = 2;
    public static final int PROVIDER_LINGVA = 3;
    public static final int PROVIDER_SIMPLY = 4;
    public static final int PROVIDER_TELEGRAM = 5;

    public static final String[] PROVIDER_NAMES = new String[]{
            "Google Translate",
            "Yandex Translate",
            "Microsoft Translator",
            "Lingva Translate",
            "SimplyTranslate",
            "Telegram"
    };

    public static final String[] LANG_CODES = new String[]{
            "app", "en", "bn", "ar", "hi", "id", "ru", "es", "pt", "fr", "de", "tr", "zh-CN", "ur", "fa", "vi", "ja", "ko"
    };

    public static final String[] LANG_NAMES = new String[]{
            "Follow app", "English", "Bengali", "Arabic", "Hindi", "Indonesian", "Russian", "Spanish",
            "Portuguese", "French", "German", "Turkish", "Chinese (Simplified)", "Urdu",
            "Persian", "Vietnamese", "Japanese", "Korean"
    };

    private static final ExecutorService EXEC = Executors.newFixedThreadPool(2);
    private static final LruCache<String, String> TRANSLATION_CACHE = new LruCache<>(256);
    private static volatile String cachedMsToken = null;
    private static volatile long cachedMsTokenExpiry = 0L;

    public static void clearCache() {
        synchronized (TRANSLATION_CACHE) {
            TRANSLATION_CACHE.evictAll();
        }
    }

    public static int getCacheCount() {
        synchronized (TRANSLATION_CACHE) {
            return TRANSLATION_CACHE.size();
        }
    }

    private static String makeCacheKey(int provider, String fromLng, String targetLang, String text) {
        String head = text.length() > 48 ? text.substring(0, 48) : text;
        String src = !TextUtils.isEmpty(fromLng) ? fromLng : "auto";
        return provider + "|" + src + "|" + targetLang + "|" + AuraConfig.translatorWithOriginal + "|"
                + text.length() + "|" + text.hashCode() + "|" + head;
    }

    private AuraTranslator() {
    }

    public static String getProviderName(int provider) {
        if (provider >= 0 && provider < PROVIDER_NAMES.length) {
            return PROVIDER_NAMES[provider];
        }
        return PROVIDER_NAMES[0];
    }

    public static String getLanguageDisplayName(String code) {
        if ("none".equalsIgnoreCase(code)) {
            return "None (Translate all)";
        }
        if (TextUtils.isEmpty(code) || "app".equals(code)) {
            return "Follow app";
        }
        for (int i = 0; i < LANG_CODES.length; i++) {
            if (LANG_CODES[i].equalsIgnoreCase(code)) {
                return LANG_NAMES[i];
            }
        }
        return code;
    }

    public static String resolveTargetLanguage(String requestedToLng) {
        AuraConfig.ensureLoaded();
        if (!TextUtils.isEmpty(AuraConfig.translatorTargetLang) && !"app".equals(AuraConfig.translatorTargetLang)) {
            return AuraConfig.translatorTargetLang;
        }
        if (!TextUtils.isEmpty(requestedToLng)) {
            return requestedToLng;
        }
        try {
            String lang = LocaleController.getInstance().getCurrentLocale().getLanguage();
            if (!TextUtils.isEmpty(lang)) return lang;
        } catch (Throwable ignore) {
        }
        return "en";
    }

    public static void translate(String text, String fromLng, String toLng, Utilities.Callback2<String, Boolean> done) {
        if (done == null) return;
        if (TextUtils.isEmpty(text)) {
            AndroidUtilities.runOnUIThread(() -> done.run("", false));
            return;
        }
        AuraConfig.ensureLoaded();
        final String targetLang = (!TextUtils.isEmpty(toLng) && !"app".equals(toLng)) ? toLng : resolveTargetLanguage(null);
        // Respect "Do Not Translate" language setting (comma/whitespace-separated codes allowed)
        if (!TextUtils.isEmpty(fromLng)
                && !"auto".equalsIgnoreCase(fromLng)
                && !"und".equalsIgnoreCase(fromLng)
                && !TextUtils.isEmpty(AuraConfig.translatorDoNotTranslate)
                && !"none".equalsIgnoreCase(AuraConfig.translatorDoNotTranslate)) {
            String baseFrom = fromLng.split("[-_]")[0];
            String[] skipTokens = AuraConfig.translatorDoNotTranslate.split("[,\\s;]+");
            for (String tok : skipTokens) {
                if (TextUtils.isEmpty(tok)) continue;
                String baseTok = tok.split("[-_]")[0];
                if (fromLng.equalsIgnoreCase(tok) || baseFrom.equalsIgnoreCase(baseTok)) {
                    AndroidUtilities.runOnUIThread(() -> done.run(text, false));
                    return;
                }
            }
        }
        final int provider = AuraConfig.translatorProvider;
        final String cacheKey = makeCacheKey(provider, fromLng, targetLang, text);
        final String cachedHit;
        synchronized (TRANSLATION_CACHE) {
            cachedHit = TRANSLATION_CACHE.get(cacheKey);
        }
        if (!TextUtils.isEmpty(cachedHit)) {
            AndroidUtilities.runOnUIThread(() -> done.run(cachedHit, false));
            return;
        }

        EXEC.execute(() -> {
            String translated = null;
            boolean rateLimited = false;
            if (provider == PROVIDER_MICROSOFT) {
                try {
                    translated = translateMicrosoft(text, targetLang);
                } catch (Throwable e) {
                    FileLog.e(e);
                }
            } else if (provider == PROVIDER_YANDEX) {
                try {
                    translated = translateYandex(text, fromLng, targetLang);
                } catch (Throwable e) {
                    FileLog.e(e);
                }
            } else if (provider == PROVIDER_LINGVA) {
                translated = translateLingva(text, fromLng, targetLang);
            } else if (provider == PROVIDER_SIMPLY) {
                translated = translateSimply(text, fromLng, targetLang);
            }
            // Automatic multi-engine fallback chain (Google -> Lingva -> Yandex), each isolated
            if (TextUtils.isEmpty(translated)) {
                try {
                    translated = translateGoogle(text, fromLng, targetLang);
                } catch (RateLimitException rle) {
                    rateLimited = true;
                } catch (Throwable e) {
                    FileLog.e(e);
                }
            }
            if (TextUtils.isEmpty(translated) && provider != PROVIDER_LINGVA) {
                translated = translateLingva(text, fromLng, targetLang);
            }
            if (TextUtils.isEmpty(translated) && provider != PROVIDER_YANDEX) {
                try {
                    translated = translateYandex(text, fromLng, targetLang);
                } catch (Throwable e) {
                    FileLog.e(e);
                }
            }
            if (!TextUtils.isEmpty(translated)) {
                rateLimited = false;
            }

            String finalText = translated;
            if (!TextUtils.isEmpty(finalText) && AuraConfig.translatorWithOriginal && !finalText.trim().equalsIgnoreCase(text.trim())) {
                finalText = text + "\n\n" + finalText;
            }
            if (!TextUtils.isEmpty(finalText)) {
                synchronized (TRANSLATION_CACHE) {
                    TRANSLATION_CACHE.put(cacheKey, finalText);
                }
            }
            final String deliver = finalText;
            final boolean isRateLimit = rateLimited;
            AndroidUtilities.runOnUIThread(() -> done.run(deliver, isRateLimit));
        });
    }

    private static boolean isAutoLang(String lng) {
        return TextUtils.isEmpty(lng) || "auto".equalsIgnoreCase(lng) || "und".equalsIgnoreCase(lng);
    }

    private static String translateGoogle(String text, String fromLng, String toLng) throws Exception {
        String sl = isAutoLang(fromLng) ? "auto" : fromLng;
        String urlStr = "https://translate.googleapis.com/translate_a/single?client=gtx"
                + "&sl=" + URLEncoder.encode(sl, "UTF-8")
                + "&tl=" + URLEncoder.encode(toLng, "UTF-8")
                + "&dt=t";
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        String body;
        try {
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(10000);
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36");
            byte[] post = ("q=" + URLEncoder.encode(text, "UTF-8")).getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(post);
            }
            int code = conn.getResponseCode();
            if (code == 429) throw new RateLimitException();
            if (code != 200) return null;
            body = readAll(conn);
        } finally {
            conn.disconnect();
        }
        JSONArray root = new JSONArray(body);
        JSONArray sentences = root.optJSONArray(0);
        if (sentences == null) return null;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < sentences.length(); i++) {
            JSONArray part = sentences.optJSONArray(i);
            if (part != null && part.length() > 0 && !part.isNull(0)) {
                String seg = part.optString(0, "");
                if (!TextUtils.isEmpty(seg)) sb.append(seg);
            }
        }
        return sb.toString();
    }

    private static String normalizeYandexLang(String lng) {
        if ("zh-CN".equalsIgnoreCase(lng) || "zh-Hans".equalsIgnoreCase(lng)) return "zh";
        return lng;
    }

    private static String translateYandex(String text, String fromLng, String toLng) throws Exception {
        String yTo = normalizeYandexLang(toLng);
        String yFrom = isAutoLang(fromLng) ? "" : normalizeYandexLang(fromLng);
        String langParam = isAutoLang(yFrom) ? yTo : (yFrom + "-" + yTo);
        String urlStr = "https://translate.yandex.net/api/v1/tr.json/translate?srv=android&lang="
                + URLEncoder.encode(langParam, "UTF-8");
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        JSONObject obj;
        try {
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(10000);
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            conn.setRequestProperty("User-Agent", "ru.yandex.translate/21.15.4.21402814 (Android 14)");
            byte[] post = ("text=" + URLEncoder.encode(text, "UTF-8")).getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(post);
            }
            if (conn.getResponseCode() != 200) return null;
            obj = new JSONObject(readAll(conn));
        } finally {
            conn.disconnect();
        }
        JSONArray arr = obj.optJSONArray("text");
        if (arr == null || arr.length() == 0) return null;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < arr.length(); i++) {
            if (arr.isNull(i)) continue;
            if (sb.length() > 0) sb.append("\n");
            sb.append(arr.optString(i, ""));
        }
        return sb.length() > 0 ? sb.toString() : null;
    }

    private static String translateMicrosoft(String text, String toLng) throws Exception {
        String msTarget = "zh-CN".equalsIgnoreCase(toLng) ? "zh-Hans" : toLng;
        for (int attempt = 0; attempt < 2; attempt++) {
            String token = getMicrosoftToken();
            if (TextUtils.isEmpty(token)) return null;
            String urlStr = "https://api-edge.cognitive.microsofttranslator.com/translate?api-version=3.0&to="
                    + URLEncoder.encode(msTarget, "UTF-8");
            HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
            JSONArray resp = null;
            int code;
            try {
                conn.setInstanceFollowRedirects(false);
                conn.setRequestMethod("POST");
                conn.setDoOutput(true);
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(10000);
                conn.setRequestProperty("Authorization", "Bearer " + token);
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
                conn.setRequestProperty("User-Agent", "AuraGram/42.16");
                JSONArray payload = new JSONArray();
                JSONObject item = new JSONObject();
                item.put("Text", text);
                payload.put(item);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(payload.toString().getBytes(StandardCharsets.UTF_8));
                }
                code = conn.getResponseCode();
                if (code == 200) {
                    resp = new JSONArray(readAll(conn));
                }
            } finally {
                conn.disconnect();
            }
            if (code == 401 && attempt == 0) {
                cachedMsToken = null;
                cachedMsTokenExpiry = 0L;
                continue;
            }
            if (code != 200 || resp == null || resp.length() == 0) return null;
            JSONArray translations = resp.getJSONObject(0).optJSONArray("translations");
            if (translations == null || translations.length() == 0) return null;
            JSONObject t0 = translations.optJSONObject(0);
            return (t0 != null && !t0.isNull("text")) ? t0.optString("text", null) : null;
        }
        return null;
    }

    private static synchronized String getMicrosoftToken() throws Exception {
        long now = System.currentTimeMillis();
        if (!TextUtils.isEmpty(cachedMsToken) && now < cachedMsTokenExpiry) {
            return cachedMsToken;
        }
        HttpURLConnection conn = (HttpURLConnection) new URL("https://edge.microsoft.com/translate/auth").openConnection();
        String tok;
        try {
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(6000);
            conn.setRequestProperty("User-Agent", "AuraGram/42.16");
            if (conn.getResponseCode() != 200) return null;
            tok = readAll(conn).trim();
        } finally {
            conn.disconnect();
        }
        if (!TextUtils.isEmpty(tok)) {
            cachedMsToken = tok;
            cachedMsTokenExpiry = now + 8L * 60L * 1000L;
        }
        return cachedMsToken;
    }

    private static String translateLingva(String text, String fromLng, String toLng) {
        if (TextUtils.isEmpty(text) || text.length() > 1500) return null;
        String[] hosts = new String[]{"https://lingva.ml", "https://lingva.lunar.icu"};
        String sl = isAutoLang(fromLng) ? "auto" : fromLng;
        for (String host : hosts) {
            HttpURLConnection conn = null;
            try {
                String urlStr = host + "/api/v1/" + URLEncoder.encode(sl, "UTF-8")
                        + "/" + URLEncoder.encode(toLng, "UTF-8")
                        + "/" + URLEncoder.encode(text, "UTF-8").replace("+", "%20");
                conn = (HttpURLConnection) new URL(urlStr).openConnection();
                conn.setConnectTimeout(6000);
                conn.setReadTimeout(8000);
                conn.setRequestProperty("User-Agent", "AuraGram/42.16");
                if (conn.getResponseCode() == 200) {
                    JSONObject j = new JSONObject(readAll(conn));
                    String out = !j.isNull("translation") ? j.optString("translation", "") : "";
                    if (!TextUtils.isEmpty(out)) return out;
                }
            } catch (Throwable ignore) {
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        return null;
    }

    private static String translateSimply(String text, String fromLng, String toLng) {
        if (TextUtils.isEmpty(text) || text.length() > 1500) return null;
        HttpURLConnection conn = null;
        try {
            String sl = isAutoLang(fromLng) ? "auto" : fromLng;
            String urlStr = "https://simplytranslate.org/api/translate/?engine=google"
                    + "&from=" + URLEncoder.encode(sl, "UTF-8")
                    + "&to=" + URLEncoder.encode(toLng, "UTF-8")
                    + "&text=" + URLEncoder.encode(text, "UTF-8");
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("User-Agent", "AuraGram/42.16");
            if (conn.getResponseCode() == 200) {
                JSONObject j = new JSONObject(readAll(conn));
                String out = !j.isNull("translated-text") ? j.optString("translated-text", "") : "";
                if (!TextUtils.isEmpty(out)) return out;
            }
        } catch (Throwable ignore) {
        } finally {
            if (conn != null) conn.disconnect();
        }
        return null;
    }

    private static String readAll(HttpURLConnection conn) throws Exception {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null && sb.length() < 262_144) {
                sb.append(line);
            }
        }
        return sb.toString();
    }

    private static final class RateLimitException extends Exception {
    }
}
