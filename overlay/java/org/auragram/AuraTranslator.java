package org.auragram;

import android.content.Context;
import android.os.Build;
import android.text.TextUtils;
import android.util.LruCache;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Multi-provider free translator engine inspired by Nekogram & Nagram.
 * Supports Google Translate, Yandex Translate, Aura Free AI (Cloudflare), MyMemory, Aura AI Smart,
 * and Telegram with automatic multi-engine fallback and zero-RAM fast Unicode/Latin language detection
 * (eliminating native ML Kit TFLite crashes on x86_64/ndk_translation and saving ~20 MB RAM).
 */
public final class AuraTranslator {

    public static final int PROVIDER_GOOGLE = 0;
    public static final int PROVIDER_YANDEX = 1;
    public static final int PROVIDER_MICROSOFT = 2; // Upgraded to Aura Free AI (Cloudflare) after Edge auth 404 retirement
    public static final int PROVIDER_CLOUDFLARE_AI = 2;
    public static final int PROVIDER_MYMEMORY = 3;
    public static final int PROVIDER_LINGVA = 3; // legacy alias
    public static final int PROVIDER_AURA_AI_SMART = 4;
    public static final int PROVIDER_SIMPLY = 4; // legacy alias
    public static final int PROVIDER_TELEGRAM = 5;

    public static final String[] PROVIDER_NAMES = new String[]{
            "Google Translate",
            "Yandex Translate",
            "Aura AI (Free)",
            "MyMemory",
            "Aura AI Smart",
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

    private static final ExecutorService EXEC = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "AuraTranslatorExec");
        t.setDaemon(true);
        return t;
    });
    private static final LruCache<String, String> TRANSLATION_CACHE = new LruCache<>(256);

    /**
     * Returns true when AuraGram should use its pure-Java zero-RAM language detector instead of
     * native ML Kit TensorFlow Lite (saves ~20 MB RAM and avoids ARM64 ndk_translation SIGABRT).
     */
    public static boolean shouldUseFastDetector() {
        AuraConfig.ensureLoaded();
        if (AuraConfig.freeTranslation || AuraConfig.lowRamMode) return true;
        try {
            if (Build.SUPPORTED_ABIS != null) {
                for (String abi : Build.SUPPORTED_ABIS) {
                    if (abi != null && (abi.startsWith("x86") || abi.contains("x86"))) return true;
                }
            }
        } catch (Throwable ignore) {
        }
        return false;
    }

    /**
     * Zero-RAM, <0.1ms pure-Java language detector for chat popup & auto-translate gating.
     * Detects major Unicode scripts accurately and high-signal Latin languages; returns "und"
     * for short/ambiguous Latin messages so Telegram still offers the Translate option.
     */
    public static String detectLanguageFast(String text) {
        if (TextUtils.isEmpty(text)) return "und";
        int len = Math.min(text.length(), 600);
        int bn = 0, ar = 0, faExtra = 0, urExtra = 0, hi = 0, cyr = 0, cjk = 0, ja = 0, ko = 0, th = 0, el = 0, he = 0, vi = 0, lat = 0;
        for (int i = 0; i < len; i++) {
            char c = text.charAt(i);
            if (c >= 0x0980 && c <= 0x09FF) bn++;
            else if (c >= 0x0600 && c <= 0x06FF) {
                ar++;
                if (c == 0x067E || c == 0x0686 || c == 0x0698 || c == 0x06AF || c == 0x06A9 || c == 0x06CC) faExtra++;
                if (c == 0x0679 || c == 0x0688 || c == 0x0691 || c == 0x06BA || c == 0x06C1 || c == 0x06D2) urExtra++;
            } else if (c >= 0x0900 && c <= 0x097F) hi++;
            else if (c >= 0x0400 && c <= 0x04FF) cyr++;
            else if ((c >= 0x3040 && c <= 0x30FF) || (c >= 0x31F0 && c <= 0x31FF)) ja++;
            else if ((c >= 0xAC00 && c <= 0xD7AF) || (c >= 0x1100 && c <= 0x11FF)) ko++;
            else if (c >= 0x4E00 && c <= 0x9FFF) cjk++;
            else if (c >= 0x0E00 && c <= 0x0E7F) th++;
            else if (c >= 0x0370 && c <= 0x03FF) el++;
            else if (c >= 0x0590 && c <= 0x05FF) he++;
            else if (c >= 0x1E00 && c <= 0x1EFF) { vi++; lat++; }
            else if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= 0x00C0 && c <= 0x024F)) lat++;
        }
        int nonLatMax = Math.max(Math.max(bn, ar), Math.max(Math.max(hi, cyr), Math.max(Math.max(ja, ko), Math.max(Math.max(cjk, th), Math.max(el, he)))));
        if (nonLatMax >= 2 && nonLatMax * 3 >= lat) {
            if (ja >= 2) return "ja";
            if (ko >= 2) return "ko";
            if (bn == nonLatMax) return "bn";
            if (ar == nonLatMax) return urExtra >= 2 ? "ur" : (faExtra >= 2 ? "fa" : "ar");
            if (hi == nonLatMax) return "hi";
            if (cyr == nonLatMax) return "ru";
            if (cjk == nonLatMax) return "zh";
            if (th == nonLatMax) return "th";
            if (el == nonLatMax) return "el";
            if (he == nonLatMax) return "he";
        }
        if (vi >= 2) return "vi";
        if (lat < 4) return "und";

        String padded = " " + text.substring(0, len).replace('\u0130', 'i').toLowerCase(Locale.US).replaceAll("[^\\p{L}']+", " ") + " ";
        int en = countHits(padded, " the ", " and ", " is ", " are ", " you ", " that ", " with ", " for ", " this ", " have ", " from ", " hello ", " thanks ");
        int fr = countHits(padded, " bonjour ", " merci ", " vous ", " est ", " les ", " des ", " une ", " pour ", " avec ", " dans ", " comment ", " mon ", " ami ", " incroyable ", " aujourd'hui ", " très ", " être ", " ça ", " où ");
        int es = countHits(padded, " hola ", " gracias ", " que ", " para ", " con ", " una ", " los ", " las ", " esta ", " amigo ", " prueba ", " vivo ", " como ", " por ", " qué ", " cómo ", " también ", " más ", " está ", " dónde ");
        int de = countHits(padded, " guten ", " danke ", " und ", " ist ", " ein ", " eine ", " mein ", " freund ", " dies ", " nicht ", " mit ", " von ", " der ", " die ", " das ");
        int it = countHits(padded, " ciao ", " grazie ", " amico ", " mio ", " questo ", " sono ", " con ", " per ", " una ", " che ", " non ", " della ", " buongiorno ");
        int pt = countHits(padded, " ola ", " obrigado ", " voce ", " para ", " com ", " uma ", " nao ", " isso ", " tudo ", " bem ", " amigo ", " olá ", " você ", " não ", " também ", " está ", " obrigada ");
        int tr = countHits(padded, " merhaba ", " tesekkur ", " bir ", " icin ", " cok ", " degil ", " benim ", " nasilsin ", " teşekkür ", " için ", " çok ", " değil ", " nasılsın ", " güle ");
        int id = countHits(padded, " halo ", " terima ", " kasih ", " yang ", " dan ", " ini ", " untuk ", " dengan ", " saya ", " tidak ");

        int bestScore = 0;
        String bestLang = "und";
        Object[][] langs = new Object[][]{
                {"en", en}, {"fr", fr}, {"es", es}, {"de", de}, {"it", it}, {"pt", pt}, {"tr", tr}, {"id", id}
        };
        for (Object[] row : langs) {
            int sc = (Integer) row[1];
            if (sc > bestScore) {
                bestScore = sc;
                bestLang = (String) row[0];
            }
        }
        if (bestScore >= 2) return bestLang;
        return "und";
    }

    private static int countHits(String padded, String... needles) {
        int c = 0;
        for (String n : needles) {
            if (padded.contains(n)) c++;
        }
        return c;
    }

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

    private static String makeCacheKey(int provider, String fromLng, String targetLang, boolean withOriginal, String text) {
        String head = text.length() > 48 ? text.substring(0, 48) : text;
        String src = !TextUtils.isEmpty(fromLng) ? fromLng : "auto";
        return provider + "|" + src + "|" + targetLang + "|" + withOriginal + "|"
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

    public static boolean isDoNotTranslateLanguage(String lang) {
        AuraConfig.ensureLoaded();
        if (TextUtils.isEmpty(lang)
                || "auto".equalsIgnoreCase(lang)
                || "und".equalsIgnoreCase(lang)
                || TextUtils.isEmpty(AuraConfig.translatorDoNotTranslate)
                || "none".equalsIgnoreCase(AuraConfig.translatorDoNotTranslate)) {
            return false;
        }
        String baseFrom = lang.split("[-_]")[0];
        String[] skipTokens = AuraConfig.translatorDoNotTranslate.split("[,\\s;]+");
        for (String tok : skipTokens) {
            if (TextUtils.isEmpty(tok)) continue;
            String baseTok = tok.split("[-_]")[0];
            if (lang.equalsIgnoreCase(tok) || baseFrom.equalsIgnoreCase(baseTok)) {
                return true;
            }
        }
        return false;
    }

    public static void translate(String text, String fromLng, String toLng, Utilities.Callback2<String, Boolean> done) {
        AuraConfig.ensureLoaded();
        translateInternal(text, fromLng, toLng, AuraConfig.translatorWithOriginal, true, done);
    }

    /**
     * Explicit user-initiated message translation — honors With Original preference while
     * never silently skipping languages listed under Do Not Translate (which gates auto-translate).
     */
    public static void translateManual(String text, String fromLng, String toLng, Utilities.Callback2<String, Boolean> done) {
        AuraConfig.ensureLoaded();
        translateInternal(text, fromLng, toLng, AuraConfig.translatorWithOriginal, false, done);
    }

    /**
     * Translates outgoing composer text cleanly (returns only the translated target text without
     * appending the original message or skipping Do-Not-Translate languages).
     */
    public static void translateOutgoing(String text, String toLng, Utilities.Callback2<String, Boolean> done) {
        translateInternal(text, "auto", toLng, false, false, done);
    }

    private static void translateInternal(
            String text,
            String fromLng,
            String toLng,
            boolean withOriginal,
            boolean checkDoNotTranslate,
            Utilities.Callback2<String, Boolean> done) {
        if (done == null) return;
        if (TextUtils.isEmpty(text)) {
            AndroidUtilities.runOnUIThread(() -> done.run("", false));
            return;
        }
        AuraConfig.ensureLoaded();
        final String targetLang = (!TextUtils.isEmpty(toLng) && !"app".equals(toLng)) ? toLng : resolveTargetLanguage(null);
        // Respect "Do Not Translate" language setting (comma/whitespace-separated codes allowed)
        String effFrom = isAutoLang(fromLng) ? detectLanguageFast(text) : fromLng;
        if (checkDoNotTranslate && isDoNotTranslateLanguage(effFrom)) {
            AndroidUtilities.runOnUIThread(() -> done.run(text, false));
            return;
        }
        final int provider = AuraConfig.translatorProvider;
        final String cacheKey = makeCacheKey(provider, fromLng, targetLang, withOriginal, text);
        final String cachedHit;
        synchronized (TRANSLATION_CACHE) {
            cachedHit = TRANSLATION_CACHE.get(cacheKey);
        }
        if (!TextUtils.isEmpty(cachedHit)) {
            AndroidUtilities.runOnUIThread(() -> done.run(cachedHit, false));
            return;
        }

        EXEC.execute(() -> {
            final List<String> chunks = splitIntoChunks(text, 2400, 12_000);
            StringBuilder joined = new StringBuilder();
            boolean rateLimited = false;
            for (int ci = 0; ci < chunks.size(); ci++) {
                String chunk = chunks.get(ci);
                String part = null;
                boolean partRateLimited = false;
                if (provider == PROVIDER_CLOUDFLARE_AI) {
                    try {
                        part = translateCloudflareAi(chunk, fromLng, targetLang, "@cf/meta/llama-3.1-8b-instruct-fast");
                    } catch (Throwable e) {
                        FileLog.e(e);
                    }
                } else if (provider == PROVIDER_YANDEX) {
                    try {
                        part = translateYandex(chunk, fromLng, targetLang);
                    } catch (Throwable e) {
                        FileLog.e(e);
                    }
                } else if (provider == PROVIDER_MYMEMORY) {
                    part = translateMyMemory(chunk, fromLng, targetLang);
                } else if (provider == PROVIDER_AURA_AI_SMART) {
                    try {
                        part = translateCloudflareAi(chunk, fromLng, targetLang, "@cf/meta/llama-4-scout-17b-16e-instruct");
                    } catch (Throwable e) {
                        FileLog.e(e);
                    }
                }
                // Automatic multi-engine fallback chain (Google -> Yandex -> MyMemory -> Aura AI Free)
                if (TextUtils.isEmpty(part)) {
                    try {
                        part = translateGoogle(chunk, fromLng, targetLang);
                    } catch (RateLimitException rle) {
                        partRateLimited = true;
                    } catch (Throwable e) {
                        FileLog.e(e);
                    }
                }
                if (TextUtils.isEmpty(part) && provider != PROVIDER_YANDEX) {
                    try {
                        part = translateYandex(chunk, fromLng, targetLang);
                    } catch (Throwable e) {
                        FileLog.e(e);
                    }
                }
                if (TextUtils.isEmpty(part) && provider != PROVIDER_MYMEMORY) {
                    part = translateMyMemory(chunk, fromLng, targetLang);
                }
                if (TextUtils.isEmpty(part) && provider != PROVIDER_CLOUDFLARE_AI && provider != PROVIDER_AURA_AI_SMART) {
                    try {
                        part = translateCloudflareAi(chunk, fromLng, targetLang, "@cf/meta/llama-3.1-8b-instruct-fast");
                    } catch (Throwable e) {
                        FileLog.e(e);
                    }
                }
                if (TextUtils.isEmpty(part)) {
                    if (partRateLimited) rateLimited = true;
                    if (joined.length() == 0) {
                        final boolean isRl = rateLimited;
                        AndroidUtilities.runOnUIThread(() -> done.run(null, isRl));
                        return;
                    }
                    joined.append("\n\n").append(chunk);
                } else {
                    if (ci > 0) joined.append("\n\n");
                    joined.append(part.trim());
                }
            }
            String translated = joined.toString().trim();
            if (!TextUtils.isEmpty(translated)) {
                rateLimited = false;
            }

            String finalText = translated;
            if (!TextUtils.isEmpty(finalText) && withOriginal && !finalText.trim().equalsIgnoreCase(text.trim())) {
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

    private static List<String> splitIntoChunks(String text, int maxChunk, int maxTotal) {
        List<String> out = new ArrayList<>();
        if (TextUtils.isEmpty(text)) return out;
        String src = text.length() > maxTotal ? text.substring(0, maxTotal) : text;
        int i = 0, n = src.length();
        while (i < n) {
            int end = Math.min(n, i + maxChunk);
            if (end < n) {
                int cut = src.lastIndexOf("\n\n", end);
                if (cut <= i + maxChunk / 3) cut = src.lastIndexOf('\n', end);
                if (cut <= i + maxChunk / 3) cut = src.lastIndexOf(". ", end);
                if (cut > i + maxChunk / 3) {
                    end = (src.charAt(cut) == '.') ? (cut + 1) : cut;
                }
            }
            String seg = src.substring(i, end).trim();
            if (!seg.isEmpty()) out.add(seg);
            i = end;
            while (i < n && (src.charAt(i) == '\n' || src.charAt(i) == '\r' || src.charAt(i) == ' ')) i++;
        }
        return out;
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
        int code = -1;
        String body = null;
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setInstanceFollowRedirects(false);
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
            code = conn.getResponseCode();
            if (code == 200) {
                body = readAll(conn);
            }
        } catch (Throwable ignore) {
            body = null;
        } finally {
            if (conn != null) conn.disconnect();
        }
        if (!TextUtils.isEmpty(body)) {
            JSONArray root = new JSONArray(body);
            JSONArray sentences = root.optJSONArray(0);
            if (sentences != null) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < sentences.length(); i++) {
                    JSONArray part = sentences.optJSONArray(i);
                    if (part != null && part.length() > 0 && !part.isNull(0)) {
                        String seg = part.optString(0, "");
                        if (!TextUtils.isEmpty(seg)) sb.append(seg);
                    }
                }
                if (sb.length() > 0) return sb.toString();
            }
        }
        // Fallback to clients5 Chrome extension endpoint when gtx returns 429 or fails
        String c5 = translateGoogleClients5(text, fromLng, toLng);
        if (!TextUtils.isEmpty(c5)) return c5;
        if (code == 429) throw new RateLimitException();
        return null;
    }

    private static String translateGoogleClients5(String text, String fromLng, String toLng) {
        HttpURLConnection conn = null;
        try {
            String sl = isAutoLang(fromLng) ? "auto" : fromLng;
            String urlStr = "https://clients5.google.com/translate_a/t?client=dict-chrome-ex"
                    + "&sl=" + URLEncoder.encode(sl, "UTF-8")
                    + "&tl=" + URLEncoder.encode(toLng, "UTF-8");
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setInstanceFollowRedirects(false);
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
            if (conn.getResponseCode() != 200) return null;
            JSONArray root = new JSONArray(readAll(conn));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < root.length(); i++) {
                if (root.isNull(i)) continue;
                Object el = root.opt(i);
                if (el instanceof JSONArray) {
                    JSONArray pair = (JSONArray) el;
                    if (pair.length() > 0 && !pair.isNull(0)) {
                        String seg = pair.optString(0, "");
                        if (!TextUtils.isEmpty(seg)) sb.append(seg);
                    }
                } else if (el instanceof String) {
                    String seg = (String) el;
                    if (!TextUtils.isEmpty(seg)) sb.append(seg);
                }
            }
            return sb.length() > 0 ? sb.toString() : null;
        } catch (Throwable ignore) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String normalizeYandexLang(String lng) {
        if ("zh-CN".equalsIgnoreCase(lng) || "zh-Hans".equalsIgnoreCase(lng)) return "zh";
        return lng;
    }

    private static String translateYandex(String text, String fromLng, String toLng) throws Exception {
        String yTo = normalizeYandexLang(toLng);
        String yFrom = isAutoLang(fromLng) ? "" : normalizeYandexLang(fromLng);
        String langParam = isAutoLang(yFrom) ? yTo : (yFrom + "-" + yTo);
        String reqId = UUID.randomUUID().toString().replace("-", "") + "-0-0";
        String urlStr = "https://translate.yandex.net/api/v1/tr.json/translate?id="
                + URLEncoder.encode(reqId, "UTF-8")
                + "&srv=android&lang="
                + URLEncoder.encode(langParam, "UTF-8");
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        JSONObject obj;
        try {
            conn.setInstanceFollowRedirects(false);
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

    private static String translateCloudflareAi(String text, String fromLng, String toLng, String modelId) throws Exception {
        if (TextUtils.isEmpty(text)) return null;
        Context ctx = ApplicationLoader.applicationContext;
        if (ctx == null) return null;
        String base = AuraAiKeyRouter.getAiGatewayUrl(ctx);
        String tok = AuraAiKeyRouter.getOrCreateAiGatewayToken(ctx);
        if (TextUtils.isEmpty(base) || TextUtils.isEmpty(tok)) return null;
        String targetName = getLanguageDisplayName(toLng);
        if (TextUtils.isEmpty(targetName) || "Follow app".equals(targetName)) targetName = toLng;
        String effectiveModel = !TextUtils.isEmpty(modelId) ? modelId : "@cf/meta/llama-3.1-8b-instruct-fast";
        String clipped = text.length() > 2500 ? text.substring(0, 2500) : text;
        HttpURLConnection conn = (HttpURLConnection) new URL(base + "/v1/chat/completions").openConnection();
        try {
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(18000);
            conn.setRequestProperty("Authorization", "Bearer " + tok);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            conn.setRequestProperty("User-Agent", "AuraGram/45.7");
            JSONArray msgs = new JSONArray();
            msgs.put(new JSONObject()
                    .put("role", "system")
                    .put("content", "You are a precise translator. Translate the user's message naturally into " + targetName
                            + ". Output ONLY the translated text without quotes, labels, or explanations."));
            msgs.put(new JSONObject().put("role", "user").put("content", clipped));
            JSONObject body = new JSONObject()
                    .put("model", effectiveModel)
                    .put("messages", msgs)
                    .put("max_tokens", 1200)
                    .put("temperature", 0.1);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            if (conn.getResponseCode() != 200) return null;
            JSONObject root = new JSONObject(readAll(conn));
            JSONArray choices = root.optJSONArray("choices");
            if (choices == null || choices.length() == 0) return null;
            JSONObject c0 = choices.optJSONObject(0);
            JSONObject msg = c0 != null ? c0.optJSONObject("message") : null;
            String out = (msg != null && !msg.isNull("content")) ? msg.optString("content", "").trim() : "";
            return !TextUtils.isEmpty(out) ? out : null;
        } finally {
            conn.disconnect();
        }
    }

    private static String translateMyMemory(String text, String fromLng, String toLng) {
        if (TextUtils.isEmpty(text) || text.getBytes(StandardCharsets.UTF_8).length > 500) return null;
        HttpURLConnection conn = null;
        try {
            String sl = isAutoLang(fromLng) ? "autodetect" : fromLng;
            String urlStr = "https://api.mymemory.translated.net/get?q="
                    + URLEncoder.encode(text, "UTF-8")
                    + "&langpair=" + URLEncoder.encode(sl + "|" + toLng, "UTF-8");
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("User-Agent", "AuraGram/45.7");
            if (conn.getResponseCode() == 200) {
                JSONObject j = new JSONObject(readAll(conn));
                if (j.optBoolean("quotaFinished", false)) return null;
                if (j.optInt("responseStatus", 200) != 200) return null;
                JSONObject rd = j.optJSONObject("responseData");
                if (rd == null || rd.isNull("translatedText")) return null;
                String out = rd.optString("translatedText", "").trim();
                if (TextUtils.isEmpty(out)) return null;
                String upper = out.toUpperCase(Locale.US);
                if (upper.startsWith("MYMEMORY WARNING") || upper.startsWith("INVALID LANGUAGE")) {
                    return null;
                }
                return out.replace("&quot;", "\"")
                        .replace("&#39;", "'")
                        .replace("&amp;", "&")
                        .replace("&lt;", "<")
                        .replace("&gt;", ">");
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
