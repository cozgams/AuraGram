package org.auragram;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;

import com.google.zxing.EncodeHintType;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.TelegramQRCodeWriter;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Real Free Built-In API Plugins for Aura AI (Zero API keys required):
 * - Web Search (DuckDuckGo + Wikipedia)
 * - Web Page Reader (clean text extraction)
 * - YouTube Research (metadata, channel, description lookup via oEmbed/watch page)
 * - Scientific Research (arXiv preprints + PubMed biomedical abstracts)
 * - Crypto & Market Prices (CoinGecko real-time USD + 24h change)
 * - Weather & Forecast (Open-Meteo worldwide geocoding + 3-day outlook)
 * - GitHub Public Explorer (repos, stars, latest releases via GitHub API)
 */
public final class AuraBuiltInPlugins {

    public static final String ID_WEB_SEARCH = "web_search";
    public static final String ID_WEB_FETCH = "web_fetch";
    public static final String ID_YOUTUBE = "youtube_research";
    public static final String ID_PAPERS = "research_papers";
    public static final String ID_CRYPTO = "crypto_prices";
    public static final String ID_WEATHER = "weather_forecast";
    public static final String ID_GITHUB = "github_public";
    public static final String ID_CURRENCY = "currency_convert";
    public static final String ID_WIKIPEDIA = "wikipedia_search";
    public static final String ID_CHARTS = "chart_generate";
    public static final String ID_QR = "qr_generate";

    public static final String[] ALL_IDS = new String[]{
            ID_WEB_SEARCH, ID_WEB_FETCH, ID_YOUTUBE, ID_PAPERS, ID_CRYPTO, ID_WEATHER, ID_GITHUB,
            ID_CURRENCY, ID_WIKIPEDIA, ID_CHARTS, ID_QR
    };

    private static final String PREFS = "auragram_builtin_plugins";
    private static final String KEY_GITHUB_PAT = "github_optional_pat";
    private static final String KEY_TAVILY_API_KEY = "tavily_api_key";
    private static final String KEY_BRAVE_API_KEY = "brave_api_key";
    private static final String KEY_JINA_API_KEY = "jina_api_key";
    private static final String KEY_ONLINECOMPILER_KEY = "onlinecompiler_api_key";
    private static final String KEY_NTFY_SERVER = "ntfy_server_url";
    private static final String KEY_NTFY_TOPIC = "ntfy_topic";
    public static final String DEFAULT_NTFY_SERVER = "https://ntfy.sh";
    private static final ExecutorService EXEC = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "AuraPluginExec");
        t.setDaemon(true);
        return t;
    });
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static final Map<String, String> COIN_ALIASES = new HashMap<>();
    private static final Map<String, String> COIN_TO_SYMBOL = new HashMap<>();
    static {
        COIN_ALIASES.put("btc", "bitcoin");
        COIN_ALIASES.put("eth", "ethereum");
        COIN_ALIASES.put("ton", "the-open-network");
        COIN_ALIASES.put("toncoin", "the-open-network");
        COIN_ALIASES.put("sol", "solana");
        COIN_ALIASES.put("not", "notcoin");
        COIN_ALIASES.put("dogs", "dogs-2");
        COIN_ALIASES.put("usdt", "tether");
        COIN_ALIASES.put("bnb", "binancecoin");
        COIN_ALIASES.put("trx", "tron");
        COIN_ALIASES.put("doge", "dogecoin");
        COIN_ALIASES.put("xrp", "ripple");
        COIN_ALIASES.put("ada", "cardano");
        COIN_ALIASES.put("avax", "avalanche-2");
        COIN_ALIASES.put("ltc", "litecoin");
        COIN_ALIASES.put("link", "chainlink");
        COIN_ALIASES.put("sui", "sui");
        COIN_ALIASES.put("pepe", "pepe");
        COIN_ALIASES.put("shib", "shiba-inu");
        COIN_ALIASES.put("dot", "polkadot");
        COIN_ALIASES.put("pol", "matic-network");
        COIN_ALIASES.put("matic", "matic-network");
        COIN_ALIASES.put("uni", "uniswap");
        COIN_ALIASES.put("near", "near");
        COIN_ALIASES.put("apt", "aptos");
        COIN_ALIASES.put("arb", "arbitrum");
        COIN_ALIASES.put("op", "optimism");
        COIN_ALIASES.put("xlm", "stellar");
        COIN_ALIASES.put("hbar", "hedera-hashgraph");
        COIN_ALIASES.put("bch", "bitcoin-cash");

        COIN_TO_SYMBOL.put("bitcoin", "BTC");
        COIN_TO_SYMBOL.put("ethereum", "ETH");
        COIN_TO_SYMBOL.put("the-open-network", "TON");
        COIN_TO_SYMBOL.put("solana", "SOL");
        COIN_TO_SYMBOL.put("notcoin", "NOT");
        COIN_TO_SYMBOL.put("dogs-2", "DOGS");
        COIN_TO_SYMBOL.put("tether", "USDT");
        COIN_TO_SYMBOL.put("binancecoin", "BNB");
        COIN_TO_SYMBOL.put("tron", "TRX");
        COIN_TO_SYMBOL.put("dogecoin", "DOGE");
        COIN_TO_SYMBOL.put("ripple", "XRP");
        COIN_TO_SYMBOL.put("cardano", "ADA");
        COIN_TO_SYMBOL.put("avalanche-2", "AVAX");
        COIN_TO_SYMBOL.put("litecoin", "LTC");
        COIN_TO_SYMBOL.put("chainlink", "LINK");
        COIN_TO_SYMBOL.put("sui", "SUI");
        COIN_TO_SYMBOL.put("pepe", "PEPE");
        COIN_TO_SYMBOL.put("shiba-inu", "SHIB");
        COIN_TO_SYMBOL.put("polkadot", "DOT");
        COIN_TO_SYMBOL.put("matic-network", "POL");
        COIN_TO_SYMBOL.put("uniswap", "UNI");
        COIN_TO_SYMBOL.put("near", "NEAR");
        COIN_TO_SYMBOL.put("aptos", "APT");
        COIN_TO_SYMBOL.put("arbitrum", "ARB");
        COIN_TO_SYMBOL.put("optimism", "OP");
        COIN_TO_SYMBOL.put("stellar", "XLM");
        COIN_TO_SYMBOL.put("hedera-hashgraph", "HBAR");
        COIN_TO_SYMBOL.put("bitcoin-cash", "BCH");
    }

    public interface TestCallback {
        void onResult(String output);
    }

    private AuraBuiltInPlugins() {
    }

    private static SharedPreferences prefs(Context ctx) {
        Context app = ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
        return app != null ? app.getSharedPreferences(PREFS, Context.MODE_PRIVATE) : null;
    }

    public static boolean isEnabled(Context ctx, String pluginId) {
        if (ID_WEB_SEARCH.equals(pluginId)) return AuraAiWorkspace.isWebSearchEnabled(ctx);
        if (ID_WEB_FETCH.equals(pluginId)) return AuraAiWorkspace.isWebFetchEnabled(ctx);
        boolean defaultOn = ID_CURRENCY.equals(pluginId) || ID_WIKIPEDIA.equals(pluginId)
                || ID_CHARTS.equals(pluginId) || ID_QR.equals(pluginId);
        SharedPreferences p = prefs(ctx);
        if (p == null) return defaultOn;
        return p.getBoolean("on_" + pluginId, defaultOn);
    }

    public static void setEnabled(Context ctx, String pluginId, boolean on) {
        if (ID_WEB_SEARCH.equals(pluginId)) {
            AuraAiWorkspace.setWebSearchEnabled(ctx, on);
            return;
        }
        if (ID_WEB_FETCH.equals(pluginId)) {
            AuraAiWorkspace.setWebFetchEnabled(ctx, on);
            return;
        }
        SharedPreferences p = prefs(ctx);
        if (p != null) p.edit().putBoolean("on_" + pluginId, on).apply();
    }

    public static int countEnabled(Context ctx) {
        int n = 0;
        for (String id : ALL_IDS) {
            if (isEnabled(ctx, id)) n++;
        }
        return n;
    }

    private static final String PLUG_KEY_ALIAS = "auragram_plug_aes_v2";

    public static String getGitHubToken(Context ctx) {
        String v = AuraSecretStore.readPrefSecret(prefs(ctx), KEY_GITHUB_PAT, PLUG_KEY_ALIAS);
        return v != null ? v : "";
    }

    public static void setGitHubToken(Context ctx, String pat) {
        AuraSecretStore.writePrefSecret(prefs(ctx), KEY_GITHUB_PAT, PLUG_KEY_ALIAS, pat != null ? pat.trim() : "");
    }

    public static String getTavilyApiKey(Context ctx) {
        String v = AuraSecretStore.readPrefSecret(prefs(ctx), KEY_TAVILY_API_KEY, PLUG_KEY_ALIAS);
        return v != null ? v : "";
    }

    public static void setTavilyApiKey(Context ctx, String key) {
        AuraSecretStore.writePrefSecret(prefs(ctx), KEY_TAVILY_API_KEY, PLUG_KEY_ALIAS, key != null ? key.trim() : "");
    }

    public static String getJinaApiKey(Context ctx) {
        String v = AuraSecretStore.readPrefSecret(prefs(ctx), KEY_JINA_API_KEY, PLUG_KEY_ALIAS);
        return v != null ? v : "";
    }

    public static void setJinaApiKey(Context ctx, String key) {
        AuraSecretStore.writePrefSecret(prefs(ctx), KEY_JINA_API_KEY, PLUG_KEY_ALIAS, key != null ? key.trim() : "");
    }

    public static String getBraveApiKey(Context ctx) {
        String v = AuraSecretStore.readPrefSecret(prefs(ctx), KEY_BRAVE_API_KEY, PLUG_KEY_ALIAS);
        return v != null ? v : "";
    }

    public static void setBraveApiKey(Context ctx, String key) {
        AuraSecretStore.writePrefSecret(prefs(ctx), KEY_BRAVE_API_KEY, PLUG_KEY_ALIAS, key != null ? key.trim() : "");
    }

    public static String getOnlineCompilerApiKey(Context ctx) {
        String v = AuraSecretStore.readPrefSecret(prefs(ctx), KEY_ONLINECOMPILER_KEY, PLUG_KEY_ALIAS);
        return v != null ? v : "";
    }

    public static void setOnlineCompilerApiKey(Context ctx, String key) {
        AuraSecretStore.writePrefSecret(prefs(ctx), KEY_ONLINECOMPILER_KEY, PLUG_KEY_ALIAS, key != null ? key.trim() : "");
    }

    public static String getNtfyServerUrl(Context ctx) {
        SharedPreferences p = prefs(ctx);
        String raw = p != null ? p.getString(KEY_NTFY_SERVER, DEFAULT_NTFY_SERVER) : DEFAULT_NTFY_SERVER;
        if (TextUtils.isEmpty(raw)) return DEFAULT_NTFY_SERVER;
        return raw.trim().replaceAll("/+$", "");
    }

    public static String getNtfyTopic(Context ctx) {
        SharedPreferences p = prefs(ctx);
        return p != null ? p.getString(KEY_NTFY_TOPIC, "") : "";
    }

    public static boolean isValidNtfyTopic(String topic) {
        if (TextUtils.isEmpty(topic)) return false;
        String t = topic.trim();
        return !t.contains("..") && t.matches("^[A-Za-z0-9][A-Za-z0-9._-]{1,63}$");
    }

    public static boolean isValidNtfyServerUrl(String serverUrl) {
        if (TextUtils.isEmpty(serverUrl)) return false;
        try {
            URL u = new URL(serverUrl.trim());
            String sch = u.getProtocol() != null ? u.getProtocol().toLowerCase(Locale.US) : "";
            if (!"http".equals(sch) && !"https".equals(sch)) return false;
            if (TextUtils.isEmpty(u.getHost()) || !TextUtils.isEmpty(u.getUserInfo())) return false;
            String h = u.getHost().toLowerCase(Locale.US).replaceAll("^\\[|\\]$", "").replaceAll("\\.+$", "");
            int port = u.getPort();
            if (port == 8765) return false;
            if ("localhost".equals(h) || h.endsWith(".localhost") || h.startsWith("127.")
                    || "0.0.0.0".equals(h) || "::1".equals(h) || "0:0:0:0:0:0:0:1".equals(h)) {
                return false;
            }
            return TextUtils.isEmpty(u.getQuery()) && TextUtils.isEmpty(u.getRef());
        } catch (Throwable e) {
            return false;
        }
    }

    public static void setNtfyConfig(Context ctx, String serverUrl, String topic) {
        SharedPreferences p = prefs(ctx);
        if (p == null) return;
        String rawSrv = !TextUtils.isEmpty(serverUrl) ? serverUrl.trim().replaceAll("/+$", "") : DEFAULT_NTFY_SERVER;
        String srv = isValidNtfyServerUrl(rawSrv) ? rawSrv : DEFAULT_NTFY_SERVER;
        String t = topic != null ? topic.trim() : "";
        p.edit().putString(KEY_NTFY_SERVER, srv).putString(KEY_NTFY_TOPIC, t).apply();
    }

    /**
     * Sends a free cross-device push notification via ntfy.sh JSON publish API (UTF-8 / emoji safe).
     */
    public static String sendNtfyPush(Context ctx, String topicOverride, String title, String message, String priority) {
        if (TextUtils.isEmpty(message)) return "ERROR: Message is required.";
        String topic = !TextUtils.isEmpty(topicOverride) ? topicOverride.trim() : getNtfyTopic(ctx);
        if (!isValidNtfyTopic(topic)) {
            return "ERROR: Set a valid ntfy.sh topic (2-64 letters/numbers/._-, no '..') in Aura AI Settings -> Push Alerts or pass topic.";
        }
        String srv = getNtfyServerUrl(ctx);
        if (!isValidNtfyServerUrl(srv)) {
            return "ERROR: Invalid ntfy server URL.";
        }
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(srv).openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(12000);
            conn.setInstanceFollowRedirects(false);
            conn.setDoOutput(true);
            conn.setRequestProperty("User-Agent", "AuraGram/45.1");
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");

            String cleanTitle = !TextUtils.isEmpty(title) ? title.replaceAll("[\\r\\n]+", " ").trim() : "AuraGram AI";
            if (cleanTitle.length() > 120) cleanTitle = cleanTitle.substring(0, 120);

            String prRaw = priority != null ? priority.trim().toLowerCase(Locale.US) : "default";
            int prioInt = 3;
            if ("1".equals(prRaw) || "min".equals(prRaw)) prioInt = 1;
            else if ("2".equals(prRaw) || "low".equals(prRaw)) prioInt = 2;
            else if ("4".equals(prRaw) || "high".equals(prRaw)) prioInt = 4;
            else if ("5".equals(prRaw) || "max".equals(prRaw) || "urgent".equals(prRaw)) prioInt = 5;

            String msg = message.trim();
            if (msg.length() > 4000) msg = msg.substring(0, 4000);

            JSONObject payload = new JSONObject();
            payload.put("topic", topic);
            payload.put("title", cleanTitle);
            payload.put("message", msg);
            payload.put("priority", prioInt);
            payload.put("tags", new JSONArray().put("robot"));

            try (OutputStream os = conn.getOutputStream()) {
                os.write(payload.toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = conn.getResponseCode();
            if (code >= 200 && code < 300) {
                return "Sent ntfy push to " + topic + " (HTTP " + code + ").";
            }
            InputStream es = conn.getErrorStream();
            StringBuilder eb = new StringBuilder();
            if (es != null) {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(es, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null && eb.length() < 200) eb.append(line);
                }
            }
            return "Push failed (HTTP " + code + "): " + eb;
        } catch (Throwable e) {
            return "ERROR: " + AuraUiHelper.friendlyNetworkError(e, "Push notification failed");
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    public static JSONObject exportSettingsJson(Context ctx) {
        JSONObject o = new JSONObject();
        try {
            for (String id : ALL_IDS) {
                o.put(id, isEnabled(ctx, id));
            }
            o.put("githubPat", getGitHubToken(ctx));
            o.put("tavilyKey", getTavilyApiKey(ctx));
            o.put("braveKey", getBraveApiKey(ctx));
            o.put("jinaKey", getJinaApiKey(ctx));
            o.put("onlineCompilerKey", getOnlineCompilerApiKey(ctx));
            o.put("ntfyServer", getNtfyServerUrl(ctx));
            o.put("ntfyTopic", getNtfyTopic(ctx));
        } catch (Throwable ignore) {
        }
        return o;
    }

    public static void importSettingsJson(Context ctx, JSONObject o) {
        if (ctx == null || o == null) return;
        for (String id : ALL_IDS) {
            if (o.has(id) && !o.isNull(id)) {
                setEnabled(ctx, id, o.optBoolean(id, false));
            }
        }
        if (o.has("githubPat") && !o.isNull("githubPat")) setGitHubToken(ctx, o.optString("githubPat", ""));
        if (o.has("tavilyKey") && !o.isNull("tavilyKey")) setTavilyApiKey(ctx, o.optString("tavilyKey", ""));
        if (o.has("braveKey") && !o.isNull("braveKey")) setBraveApiKey(ctx, o.optString("braveKey", ""));
        if (o.has("jinaKey") && !o.isNull("jinaKey")) setJinaApiKey(ctx, o.optString("jinaKey", ""));
        if (o.has("onlineCompilerKey") && !o.isNull("onlineCompilerKey")) setOnlineCompilerApiKey(ctx, o.optString("onlineCompilerKey", ""));
        boolean hasSrv = o.has("ntfyServer") && !o.isNull("ntfyServer");
        boolean hasTop = o.has("ntfyTopic") && !o.isNull("ntfyTopic");
        if (hasSrv || hasTop) {
            String srv = hasSrv ? o.optString("ntfyServer", DEFAULT_NTFY_SERVER) : getNtfyServerUrl(ctx);
            String top = hasTop ? o.optString("ntfyTopic", "") : getNtfyTopic(ctx);
            setNtfyConfig(ctx, srv, top);
        }
    }

    public static void testPluginAsync(Context ctx, String pluginId, String sampleQuery, TestCallback cb) {
        final Context app = ctx.getApplicationContext();
        EXEC.execute(() -> {
            String out;
            if (ID_WEB_SEARCH.equals(pluginId)) {
                out = AuraAiWorkspace.webSearch(TextUtils.isEmpty(sampleQuery) ? "Telegram Mini Apps" : sampleQuery);
            } else if (ID_WEB_FETCH.equals(pluginId)) {
                out = AuraAiWorkspace.webFetch(TextUtils.isEmpty(sampleQuery) ? "https://core.telegram.org/bots/webapps" : sampleQuery);
            } else if (ID_YOUTUBE.equals(pluginId)) {
                out = youtubeResearch(TextUtils.isEmpty(sampleQuery) ? "https://www.youtube.com/watch?v=dQw4w9WgXcQ" : sampleQuery);
            } else if (ID_PAPERS.equals(pluginId)) {
                out = researchPapers(TextUtils.isEmpty(sampleQuery) ? "large language model agents" : sampleQuery, "both");
            } else if (ID_CRYPTO.equals(pluginId)) {
                out = cryptoPrices(TextUtils.isEmpty(sampleQuery) ? "bitcoin,toncoin" : sampleQuery);
            } else if (ID_WEATHER.equals(pluginId)) {
                out = weatherForecast(TextUtils.isEmpty(sampleQuery) ? "Dhaka" : sampleQuery);
            } else if (ID_GITHUB.equals(pluginId)) {
                out = githubPublic(app, TextUtils.isEmpty(sampleQuery) ? "telegram android" : sampleQuery, "");
            } else if (ID_CURRENCY.equals(pluginId)) {
                out = currencyConvert(100.0, "USD", TextUtils.isEmpty(sampleQuery) ? "BDT" : sampleQuery.trim().toUpperCase(Locale.US));
            } else if (ID_WIKIPEDIA.equals(pluginId)) {
                out = wikipediaSearch(TextUtils.isEmpty(sampleQuery) ? "Telegram" : sampleQuery, "en");
            } else if (ID_CHARTS.equals(pluginId)) {
                JSONArray lbls = new JSONArray().put("Mon").put("Tue").put("Wed");
                JSONArray vals = new JSONArray().put(12).put(19).put(27);
                String[] res = generateChart(app, null, "bar", "Sample Weekly Progress", lbls, vals, "Tasks");
                out = res[0].startsWith("ERROR:") ? res[0] : ("Saved chart image -> " + res[0] + "\nPreview HTML -> " + res[1]);
            } else if (ID_QR.equals(pluginId)) {
                String[] res = generateQrCode(app, TextUtils.isEmpty(sampleQuery) ? "https://auragram-dl.pages.dev" : sampleQuery, "auragram_qr_test.png", 512);
                out = res[0].startsWith("ERROR:") ? res[0] : ("Saved offline QR -> " + res[0] + "\nPreview HTML -> " + res[1]);
            } else {
                out = "Unknown built-in plugin: " + pluginId;
            }
            if (cb != null) MAIN.post(() -> cb.onResult(out));
        });
    }

    // ---- 1. YouTube Research (Zero-Key Search + Stats + Full Transcripts) ----
    private static final String YT_DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36";
    private static final String YT_ANDROID_UA = "com.google.android.youtube/20.10.38 (Linux; U; Android 14) gzip";

    public static String youtubeResearch(String urlOrQuery) {
        if (TextUtils.isEmpty(urlOrQuery)) return "ERROR: Provide a YouTube URL or search query.";
        String q = urlOrQuery.trim();
        String qLow = q.toLowerCase(Locale.US);
        if (qLow.startsWith("youtube.com/") || qLow.startsWith("www.youtube.com/")
                || qLow.startsWith("m.youtube.com/") || qLow.startsWith("youtu.be/")
                || qLow.startsWith("music.youtube.com/") || qLow.startsWith("youtube-nocookie.com/")
                || qLow.startsWith("www.youtube-nocookie.com/")) {
            q = "https://" + q;
        }
        if (!q.startsWith("http://") && !q.startsWith("https://")) {
            // Native YouTube InnerTube search (zero API key!)
            try {
                JSONObject body = new JSONObject();
                body.put("context", new JSONObject().put("client", new JSONObject()
                        .put("clientName", "WEB")
                        .put("clientVersion", "2.20250501.00.00")
                        .put("hl", "en")
                        .put("gl", "US")));
                body.put("query", q);
                String raw = httpPostJson("https://www.youtube.com/youtubei/v1/search?prettyPrint=false", body.toString(), YT_DESKTOP_UA, 2_000_000);
                JSONObject root = new JSONObject(raw);
                List<String> results = new ArrayList<>();
                collectYoutubeSearchVideos(root, results, 6);
                if (!results.isEmpty()) {
                    StringBuilder sb = new StringBuilder("YouTube Search Results for \"").append(q).append("\":\n");
                    for (int i = 0; i < results.size(); i++) {
                        sb.append(i + 1).append(". ").append(results.get(i)).append("\n");
                    }
                    return sb.toString().trim();
                }
            } catch (Throwable ignore) {
            }
            return "YouTube search via web:\n" + AuraAiWorkspace.webSearch("site:youtube.com " + q);
        }
        try {
            URL ytUrl = new URL(q);
            String host = ytUrl.getHost() != null ? ytUrl.getHost().toLowerCase(Locale.US) : "";
            if (!"youtube.com".equals(host) && !"www.youtube.com".equals(host)
                    && !"m.youtube.com".equals(host) && !"youtu.be".equals(host)
                    && !"music.youtube.com".equals(host)
                    && !"youtube-nocookie.com".equals(host) && !"www.youtube-nocookie.com".equals(host)) {
                return "YouTube lookup failed: Provide a valid youtube.com or youtu.be URL.";
            }
            String videoId = extractYoutubeVideoId(q);
            if (!TextUtils.isEmpty(videoId)) {
                try {
                    JSONObject body = new JSONObject();
                    body.put("context", new JSONObject().put("client", new JSONObject()
                            .put("clientName", "ANDROID")
                            .put("clientVersion", "20.10.38")
                            .put("hl", "en")
                            .put("gl", "US")));
                    body.put("videoId", videoId);
                    String raw = httpPostJson("https://www.youtube.com/youtubei/v1/player?prettyPrint=false", body.toString(), YT_ANDROID_UA, 1_500_000);
                    JSONObject pr = new JSONObject(raw);
                    JSONObject vd = pr.optJSONObject("videoDetails");
                    if (vd != null) {
                        StringBuilder sb = new StringBuilder("YouTube Video:\n");
                        sb.append("- Title: ").append(optJsonStr(vd, "title", "Unknown")).append("\n");
                        String author = optJsonStr(vd, "author", "");
                        if (!author.isEmpty()) sb.append("- Channel: ").append(author).append("\n");
                        long lenSec = 0L;
                        try { lenSec = Long.parseLong(optJsonStr(vd, "lengthSeconds", "0")); } catch (Throwable ignore) {}
                        if (lenSec > 0) sb.append("- Duration: ").append(formatDurationSec(lenSec)).append("\n");
                        long views = 0L;
                        try { views = Long.parseLong(optJsonStr(vd, "viewCount", "0")); } catch (Throwable ignore) {}
                        if (views > 0) sb.append("- Views: ").append(formatCompactCount(views)).append("\n");
                        sb.append("- URL: https://www.youtube.com/watch?v=").append(videoId).append("\n");
                        String desc = optJsonStr(vd, "shortDescription", "").trim();
                        if (!desc.isEmpty()) {
                            if (desc.length() > 1000) desc = desc.substring(0, 1000) + "...";
                            sb.append("- Description:\n").append(desc).append("\n");
                        }
                        String transcript = fetchYoutubeTranscript(pr);
                        if (!TextUtils.isEmpty(transcript)) {
                            sb.append("- Transcript:\n").append(transcript);
                        }
                        return sb.toString().trim();
                    }
                } catch (Throwable ignore) {
                }
            }

            // Fallback: oEmbed + watch HTML shortDescription
            String oeUrl = "https://www.youtube.com/oembed?url=" + URLEncoder.encode(q, "UTF-8") + "&format=json";
            String oeRaw = httpGet(oeUrl, 16_384, null);
            JSONObject oe = new JSONObject(oeRaw);
            StringBuilder sb = new StringBuilder();
            sb.append("YouTube Video:\n");
            sb.append("- Title: ").append(optJsonStr(oe, "title", "Unknown")).append("\n");
            sb.append("- Channel: ").append(optJsonStr(oe, "author_name", "")).append("\n");
            sb.append("- Channel URL: ").append(optJsonStr(oe, "author_url", "")).append("\n");
            try {
                String html = httpGet(q, 512 * 1024, null);
                Matcher dm = Pattern.compile("\"shortDescription\":\"((?:\\\\.|[^\"\\\\])*)\"").matcher(html);
                if (dm.find()) {
                    String desc = unescapeJsonString(dm.group(1));
                    if (desc.length() > 1400) desc = desc.substring(0, 1400) + "...";
                    sb.append("- Description:\n").append(desc);
                }
            } catch (Throwable ignore) {
            }
            return sb.toString().trim();
        } catch (Throwable e) {
            return "ERROR: " + AuraUiHelper.friendlyNetworkError(e, "YouTube lookup failed");
        }
    }

    private static String extractYoutubeVideoId(String url) {
        if (TextUtils.isEmpty(url)) return "";
        Matcher m = Pattern.compile("(?:[?&]v=|youtu\\.be/|/shorts/|/embed/|/live/)([A-Za-z0-9_-]{11})").matcher(url);
        return m.find() ? m.group(1) : "";
    }

    private static String formatCompactCount(long n) {
        if (n >= 1_000_000_000L) return String.format(Locale.US, "%.2fB", n / 1_000_000_000.0);
        if (n >= 1_000_000L) return String.format(Locale.US, "%.1fM", n / 1_000_000.0);
        if (n >= 1_000L) return String.format(Locale.US, "%.1fK", n / 1_000.0);
        return String.valueOf(n);
    }

    private static String formatDurationSec(long sec) {
        long h = sec / 3600L;
        long m = (sec % 3600L) / 60L;
        long s = sec % 60L;
        return h > 0 ? String.format(Locale.US, "%d:%02d:%02d", h, m, s) : String.format(Locale.US, "%d:%02d", m, s);
    }

    private static String extractRunsText(JSONObject obj) {
        if (obj == null) return "";
        String simple = optJsonStr(obj, "simpleText", "");
        if (!simple.isEmpty()) return simple;
        JSONArray runs = obj.optJSONArray("runs");
        if (runs == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < runs.length(); i++) {
            JSONObject r = runs.optJSONObject(i);
            if (r != null) sb.append(optJsonStr(r, "text", ""));
        }
        return sb.toString().trim();
    }

    private static void collectYoutubeSearchVideos(Object node, List<String> out, int max) {
        if (node == null || out.size() >= max) return;
        if (node instanceof JSONObject) {
            JSONObject obj = (JSONObject) node;
            JSONObject vr = obj.optJSONObject("videoRenderer");
            if (vr != null) {
                String vid = optJsonStr(vr, "videoId", "");
                String title = extractRunsText(vr.optJSONObject("title"));
                if (!vid.isEmpty() && !title.isEmpty()) {
                    String chan = extractRunsText(vr.optJSONObject("ownerText"));
                    String dur = extractRunsText(vr.optJSONObject("lengthText"));
                    String views = extractRunsText(vr.optJSONObject("shortViewCountText"));
                    if (views.isEmpty()) views = extractRunsText(vr.optJSONObject("viewCountText"));
                    StringBuilder line = new StringBuilder(title);
                    StringBuilder meta = new StringBuilder();
                    if (!chan.isEmpty()) meta.append(chan);
                    if (!dur.isEmpty()) meta.append(meta.length() > 0 ? " \u00B7 " : "").append(dur);
                    if (!views.isEmpty()) meta.append(meta.length() > 0 ? " \u00B7 " : "").append(views);
                    if (meta.length() > 0) line.append("\n   ").append(meta);
                    line.append("\n   https://www.youtube.com/watch?v=").append(vid);
                    out.add(line.toString());
                }
                return;
            }
            java.util.Iterator<String> keys = obj.keys();
            while (keys.hasNext() && out.size() < max) {
                collectYoutubeSearchVideos(obj.opt(keys.next()), out, max);
            }
        } else if (node instanceof JSONArray) {
            JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.length() && out.size() < max; i++) {
                collectYoutubeSearchVideos(arr.opt(i), out, max);
            }
        }
    }

    private static String fetchYoutubeTranscript(JSONObject playerResp) {
        try {
            JSONObject caps = playerResp.optJSONObject("captions");
            JSONObject renderer = caps != null ? caps.optJSONObject("playerCaptionsTracklistRenderer") : null;
            JSONArray tracks = renderer != null ? renderer.optJSONArray("captionTracks") : null;
            if (tracks == null || tracks.length() == 0) return "";
            JSONObject chosen = null;
            for (int i = 0; i < tracks.length(); i++) {
                JSONObject tr = tracks.optJSONObject(i);
                if (tr == null) continue;
                String lc = optJsonStr(tr, "languageCode", "").toLowerCase(Locale.US);
                String kind = optJsonStr(tr, "kind", "");
                if (lc.startsWith("en") && !"asr".equalsIgnoreCase(kind)) {
                    chosen = tr;
                    break;
                }
                if (lc.startsWith("en") && chosen == null) {
                    chosen = tr;
                }
            }
            if (chosen == null) chosen = tracks.optJSONObject(0);
            String capUrl = optJsonStr(chosen, "baseUrl", "");
            if (capUrl.isEmpty()) return "";
            if (capUrl.startsWith("/")) capUrl = "https://www.youtube.com" + capUrl;
            if (!AuraCloudBrowserEngine.isSafePublicUrl(capUrl)) return "";
            String xml = httpGet(capUrl, 512 * 1024, null);
            Matcher m = Pattern.compile("<(?:p|text)\\b[^>]*>([\\s\\S]*?)</(?:p|text)>").matcher(xml);
            StringBuilder sb = new StringBuilder();
            while (m.find() && sb.length() < 4200) {
                String seg = m.group(1)
                        .replaceAll("<[^>]+>", " ")
                        .replace("&amp;", "&")
                        .replace("&#39;", "'")
                        .replace("&#x27;", "'")
                        .replace("&apos;", "'")
                        .replace("&quot;", "\"")
                        .replace("&lt;", "<")
                        .replace("&gt;", ">")
                        .replace("&nbsp;", " ")
                        .replace("&#10;", " ")
                        .replace("&#13;", " ")
                        .replaceAll("\\s+", " ")
                        .trim();
                if (!seg.isEmpty()) {
                    if (sb.length() > 0) sb.append(" ");
                    sb.append(seg);
                }
            }
            String out = sb.toString().trim();
            if (out.length() > 4000) out = out.substring(0, 4000) + "...";
            return out;
        } catch (Throwable ignore) {
            return "";
        }
    }

    private static String httpPostJson(String urlStr, String jsonBody, String userAgent, int maxChars) throws Exception {
        HttpURLConnection conn = null;
        try {
            URL targetUrl = new URL(urlStr);
            conn = (HttpURLConnection) targetUrl.openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(15000);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("Accept-Language", "en-US,en;q=0.9");
            conn.setRequestProperty("User-Agent", !TextUtils.isEmpty(userAgent) ? userAgent : "AuraGram/45.1");
            byte[] payload = jsonBody.getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(payload);
            }
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) throw new Exception("HTTP " + code);
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                char[] buf = new char[4096];
                int n;
                while ((n = br.read(buf)) != -1 && sb.length() < maxChars) {
                    sb.append(buf, 0, Math.min(n, maxChars - sb.length()));
                }
            }
            return sb.toString();
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    // ---- 2. Scientific Research (arXiv + PubMed) ----
    public static String researchPapers(String query, String source) {
        if (TextUtils.isEmpty(query)) return "ERROR: Provide a scientific research query.";
        String src = source != null ? source.trim().toLowerCase(Locale.US) : "both";
        StringBuilder sb = new StringBuilder();

        if (!"pubmed".equals(src)) {
            boolean gotPapers = false;
            String arxivErr = "";
            try {
                String url = "https://export.arxiv.org/api/query?search_query=all:"
                        + URLEncoder.encode(query.trim(), "UTF-8") + "&max_results=4";
                String xml = httpGet(url, 65_536, null, 6000, 7000);
                Matcher entryM = Pattern.compile("<entry>([\\s\\S]*?)</entry>").matcher(xml);
                int idx = 0;
                StringBuilder axSb = new StringBuilder("arXiv Papers:\n");
                while (entryM.find() && idx < 4) {
                    idx++;
                    String block = entryM.group(1);
                    String title = extractXmlTag(block, "title").replaceAll("\\s+", " ");
                    String id = extractXmlTag(block, "id");
                    String sum = extractXmlTag(block, "summary").replaceAll("\\s+", " ");
                    if (sum.length() > 260) sum = sum.substring(0, 260) + "...";
                    axSb.append(idx).append(". ").append(title).append("\n   ").append(id).append("\n   ").append(sum).append("\n");
                }
                if (idx > 0) {
                    sb.append(axSb);
                    gotPapers = true;
                }
            } catch (Throwable e) {
                arxivErr = AuraUiHelper.friendlyNetworkError(e, "unavailable");
            }
            if (!gotPapers) {
                // Fallback 1: OpenAlex (zero-key fast academic index)
                try {
                    String oaUrl = "https://api.openalex.org/works?search="
                            + URLEncoder.encode(query.trim(), "UTF-8")
                            + "&per-page=4&select=id,title,publication_year,doi,primary_location";
                    JSONObject oa = new JSONObject(httpGet(oaUrl, 65_536, null, 6000, 8000));
                    JSONArray resArr = oa.optJSONArray("results");
                    if (resArr != null && resArr.length() > 0) {
                        StringBuilder oaSb = new StringBuilder("Academic Papers (OpenAlex):\n");
                        int idx = 0;
                        for (int i = 0; i < resArr.length() && idx < 4; i++) {
                            JSONObject it = resArr.optJSONObject(i);
                            if (it == null) continue;
                            String title = optJsonStr(it, "title", "Untitled").trim();
                            int year = it.optInt("publication_year", 0);
                            String paperUrl = optJsonStr(it, "doi", "");
                            if (paperUrl.isEmpty()) {
                                JSONObject loc = it.optJSONObject("primary_location");
                                paperUrl = loc != null ? optJsonStr(loc, "landing_page_url", "") : "";
                            }
                            if (paperUrl.isEmpty()) paperUrl = optJsonStr(it, "id", "");
                            idx++;
                            oaSb.append(idx).append(". ").append(title)
                                    .append(year > 0 ? (" (" + year + ")") : "")
                                    .append(paperUrl.isEmpty() ? "" : ("\n   " + paperUrl)).append("\n");
                        }
                        if (idx > 0) {
                            sb.append(oaSb);
                            gotPapers = true;
                        }
                    }
                } catch (Throwable ignore) {
                }
            }
            if (!gotPapers) {
                // Fallback 2: Europe PMC
                try {
                    String epUrl = "https://www.ebi.ac.uk/europepmc/webservices/rest/search?query="
                            + URLEncoder.encode(query.trim(), "UTF-8") + "&format=json&pageSize=4";
                    JSONObject ep = new JSONObject(httpGet(epUrl, 65_536, null, 6000, 8000));
                    JSONObject rl = ep.optJSONObject("resultList");
                    JSONArray items = rl != null ? rl.optJSONArray("result") : null;
                    if (items != null && items.length() > 0) {
                        StringBuilder epSb = new StringBuilder("Academic Papers (Europe PMC):\n");
                        int idx = 0;
                        for (int i = 0; i < items.length() && idx < 4; i++) {
                            JSONObject it = items.optJSONObject(i);
                            if (it == null) continue;
                            String title = optJsonStr(it, "title", "Untitled").trim();
                            String journal = optJsonStr(it, "journalTitle", "").trim();
                            String year = optJsonStr(it, "pubYear", "").trim();
                            String pmid = optJsonStr(it, "pmid", "").trim();
                            String doi = optJsonStr(it, "doi", "").trim();
                            String paperUrl = !pmid.isEmpty()
                                    ? ("https://pubmed.ncbi.nlm.nih.gov/" + pmid + "/")
                                    : (!doi.isEmpty() ? ("https://doi.org/" + doi) : "");
                            idx++;
                            epSb.append(idx).append(". ").append(title);
                            if (!journal.isEmpty() || !year.isEmpty()) {
                                epSb.append(" (").append(journal).append((!journal.isEmpty() && !year.isEmpty()) ? " " : "").append(year).append(")");
                            }
                            if (!paperUrl.isEmpty()) epSb.append("\n   ").append(paperUrl);
                            epSb.append("\n");
                        }
                        if (idx > 0) {
                            sb.append(epSb);
                            gotPapers = true;
                        }
                    }
                } catch (Throwable ignore) {
                }
            }
            if (!gotPapers) {
                sb.append(!TextUtils.isEmpty(arxivErr) ? ("arXiv error: " + arxivErr) : "(No arXiv matches)").append("\n");
            }
        }

        if (!"arxiv".equals(src)) {
            try {
                String esUrl = "https://eutils.ncbi.nlm.nih.gov/entrez/eutils/esearch.fcgi?db=pubmed&term="
                        + URLEncoder.encode(query.trim(), "UTF-8") + "&retmax=4&retmode=json";
                JSONObject es = new JSONObject(httpGet(esUrl, 32_768, null));
                JSONArray ids = es.optJSONObject("esearchresult") != null
                        ? es.optJSONObject("esearchresult").optJSONArray("idlist") : null;
                if (ids != null && ids.length() > 0) {
                    StringBuilder joined = new StringBuilder();
                    for (int i = 0; i < ids.length(); i++) {
                        if (ids.isNull(i)) continue;
                        String idTok = ids.optString(i, "").trim();
                        if (idTok.isEmpty()) continue;
                        if (joined.length() > 0) joined.append(",");
                        joined.append(idTok);
                    }
                    if (joined.length() > 0) {
                        String sumUrl = "https://eutils.ncbi.nlm.nih.gov/entrez/eutils/esummary.fcgi?db=pubmed&id="
                                + joined + "&retmode=json";
                        JSONObject sumObj = new JSONObject(httpGet(sumUrl, 65_536, null)).optJSONObject("result");
                        if (sb.length() > 0) sb.append("\n");
                        sb.append("PubMed Literature:\n");
                        for (int i = 0; i < ids.length(); i++) {
                            if (ids.isNull(i)) continue;
                            String pid = ids.optString(i, "").trim();
                            if (pid.isEmpty()) continue;
                            JSONObject item = sumObj != null ? sumObj.optJSONObject(pid) : null;
                            if (item == null) continue;
                            sb.append(i + 1).append(". ").append(optJsonStr(item, "title", "Untitled"))
                                    .append(" (").append(optJsonStr(item, "source", "")).append(" ")
                                    .append(optJsonStr(item, "pubdate", "")).append(")")
                                    .append("\n   https://pubmed.ncbi.nlm.nih.gov/").append(pid).append("/\n");
                        }
                    }
                }
            } catch (Throwable e) {
                sb.append("PubMed error: ").append(AuraUiHelper.friendlyNetworkError(e, "unavailable")).append("\n");
            }
        }
        String res = sb.toString().trim();
        return res.isEmpty() ? ("No " + src + " matches found for: " + query) : res;
    }

    // ---- 3. Crypto & Market Prices (CoinGecko + Binance Data / Coinbase fallback) ----
    public static String cryptoPrices(String coins) {
        String input = TextUtils.isEmpty(coins) ? "bitcoin,ethereum,the-open-network,solana" : coins.trim().toLowerCase(Locale.US);
        String[] parts = input.split("[,\\s]+");
        List<String> requestedIds = new ArrayList<>();
        StringBuilder resolved = new StringBuilder();
        for (String p : parts) {
            if (p.isEmpty()) continue;
            String clean = p.replaceAll("^\\$+", "").replaceAll("/(usd|usdt)$", "").replaceAll("-(usd|usdt)$", "");
            if (clean.isEmpty()) continue;
            String mapped = COIN_ALIASES.containsKey(clean) ? COIN_ALIASES.get(clean) : clean;
            if (!requestedIds.contains(mapped)) {
                requestedIds.add(mapped);
                if (resolved.length() > 0) resolved.append(",");
                resolved.append(mapped);
            }
        }
        if (requestedIds.isEmpty()) return "ERROR: Provide valid coin symbols or IDs (e.g. btc, eth, ton, sol).";

        Throwable cgError = null;
        try {
            String url = "https://api.coingecko.com/api/v3/simple/price?ids="
                    + URLEncoder.encode(resolved.toString(), "UTF-8")
                    + "&vs_currencies=usd&include_24hr_change=true";
            JSONObject obj = new JSONObject(httpGet(url, 32_768, null, 6000, 7000));
            if (obj.length() > 0) {
                StringBuilder sb = new StringBuilder("Live Crypto Prices (USD):\n");
                Iterator<String> keys = obj.keys();
                int count = 0;
                while (keys.hasNext()) {
                    String k = keys.next();
                    JSONObject row = obj.optJSONObject(k);
                    if (row == null || !row.has("usd") || row.isNull("usd")) continue;
                    double price = row.optDouble("usd", Double.NaN);
                    if (Double.isNaN(price) || Double.isInfinite(price)) continue;
                    double chg = row.optDouble("usd_24h_change", 0.0);
                    sb.append("- ").append(k).append(": $")
                            .append(price >= 1.0 ? String.format(Locale.US, "%,.2f", price) : String.format(Locale.US, "%.6f", price))
                            .append(String.format(Locale.US, " (%+.2f%% 24h)", chg)).append("\n");
                    count++;
                }
                if (count > 0) return sb.toString().trim();
            }
        } catch (Throwable e) {
            cgError = e;
        }

        // Fallback 1: Binance Market Data CDN + Fallback 2: Coinbase Spot
        Map<String, double[]> fallbackMap = new java.util.LinkedHashMap<>();
        boolean usedBinance = false;
        boolean usedCoinbase = false;
        Map<String, String> pairToId = new HashMap<>();
        JSONArray pairArr = new JSONArray();
        List<String> pairList = new ArrayList<>();
        for (String cid : requestedIds) {
            String sym = COIN_TO_SYMBOL.containsKey(cid) ? COIN_TO_SYMBOL.get(cid) : cid.toUpperCase(Locale.US);
            if ("tether".equals(cid) || "USDT".equals(sym)) {
                fallbackMap.put(cid, new double[]{1.0, 0.0, 1.0});
                continue;
            }
            if (sym.matches("^[A-Z0-9]{2,12}$")) {
                String pair = sym + "USDT";
                if (!pairToId.containsKey(pair)) {
                    pairToId.put(pair, cid);
                    pairList.add(pair);
                    pairArr.put(pair);
                }
            }
        }
        if (!pairList.isEmpty()) {
            try {
                String bUrl = "https://data-api.binance.vision/api/v3/ticker/24hr?symbols="
                        + URLEncoder.encode(pairArr.toString(), "UTF-8");
                JSONArray rows = new JSONArray(httpGet(bUrl, 65_536, null, 6000, 7000));
                for (int i = 0; i < rows.length(); i++) {
                    JSONObject row = rows.optJSONObject(i);
                    if (row == null) continue;
                    String cid = pairToId.get(optJsonStr(row, "symbol", "").toUpperCase(Locale.US));
                    if (cid == null) continue;
                    double price = Double.parseDouble(optJsonStr(row, "lastPrice", "NaN"));
                    double chg = Double.parseDouble(optJsonStr(row, "priceChangePercent", "0"));
                    if (!Double.isNaN(price) && price > 0) {
                        fallbackMap.put(cid, new double[]{price, Double.isNaN(chg) ? 0.0 : chg, 1.0});
                        usedBinance = true;
                    }
                }
            } catch (Throwable batchErr) {
                for (int i = 0; i < Math.min(pairList.size(), 5); i++) {
                    String pair = pairList.get(i);
                    try {
                        JSONObject row = new JSONObject(httpGet("https://data-api.binance.vision/api/v3/ticker/24hr?symbol=" + URLEncoder.encode(pair, "UTF-8"), 16_384, null, 5000, 6000));
                        String cid = pairToId.get(pair);
                        double price = Double.parseDouble(optJsonStr(row, "lastPrice", "NaN"));
                        double chg = Double.parseDouble(optJsonStr(row, "priceChangePercent", "0"));
                        if (cid != null && !Double.isNaN(price) && price > 0) {
                            fallbackMap.put(cid, new double[]{price, Double.isNaN(chg) ? 0.0 : chg, 1.0});
                            usedBinance = true;
                        }
                    } catch (Throwable ignore) {
                    }
                }
            }
        }
        int cbTried = 0;
        for (String cid : requestedIds) {
            if (fallbackMap.containsKey(cid) || cbTried >= 5) continue;
            String sym = COIN_TO_SYMBOL.containsKey(cid) ? COIN_TO_SYMBOL.get(cid) : cid.toUpperCase(Locale.US);
            if (!sym.matches("^[A-Z0-9]{2,12}$")) continue;
            cbTried++;
            try {
                JSONObject j = new JSONObject(httpGet("https://api.coinbase.com/v2/prices/" + URLEncoder.encode(sym, "UTF-8") + "-USD/spot", 16_384, null, 5000, 6000));
                JSONObject data = j.optJSONObject("data");
                double price = data != null ? Double.parseDouble(optJsonStr(data, "amount", "NaN")) : Double.NaN;
                if (!Double.isNaN(price) && price > 0) {
                    fallbackMap.put(cid, new double[]{price, 0.0, 0.0});
                    usedCoinbase = true;
                }
            } catch (Throwable ignore) {
            }
        }
        if (!fallbackMap.isEmpty()) {
            String srcLabel = usedBinance && usedCoinbase ? "Binance/Coinbase" : (usedBinance ? "Binance" : "Coinbase");
            StringBuilder sb = new StringBuilder("Live Crypto Prices (USD) (via " + srcLabel + " fallback):\n");
            for (Map.Entry<String, double[]> en : fallbackMap.entrySet()) {
                double price = en.getValue()[0];
                double chg = en.getValue()[1];
                boolean hasChg = en.getValue()[2] > 0.5;
                sb.append("- ").append(en.getKey()).append(": $")
                        .append(price >= 1.0 ? String.format(Locale.US, "%,.2f", price) : String.format(Locale.US, "%.6f", price));
                if (hasChg) sb.append(String.format(Locale.US, " (%+.2f%% 24h)", chg));
                sb.append("\n");
            }
            return sb.toString().trim();
        }
        if (cgError != null) {
            return "ERROR: " + AuraUiHelper.friendlyNetworkError(cgError, "Crypto price lookup failed");
        }
        return "No crypto price results for: " + resolved;
    }

    // ---- 4. Weather & Forecast (Open-Meteo) ----
    public static String weatherForecast(String city) {
        if (TextUtils.isEmpty(city)) return "ERROR: Provide a city name (e.g. Dhaka, London, Tokyo).";
        try {
            String geoUrl = "https://geocoding-api.open-meteo.com/v1/search?name="
                    + URLEncoder.encode(city.trim(), "UTF-8") + "&count=1&format=json";
            JSONObject geo = new JSONObject(httpGet(geoUrl, 16_384, null));
            JSONArray results = geo.optJSONArray("results");
            if (results == null || results.length() == 0) return "City not found: " + city;
            JSONObject loc = results.getJSONObject(0);
            double lat = loc.getDouble("latitude");
            double lon = loc.getDouble("longitude");
            String cityName = optJsonStr(loc, "name", city);
            String countryName = optJsonStr(loc, "country", "");
            String place = !countryName.isEmpty() ? (cityName + ", " + countryName) : cityName;

            String fcUrl = String.format(Locale.US,
                    "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f&current_weather=true&daily=temperature_2m_max,temperature_2m_min,precipitation_sum&timezone=auto&forecast_days=3",
                    lat, lon);
            JSONObject fc = new JSONObject(httpGet(fcUrl, 32_768, null));
            JSONObject cur = fc.optJSONObject("current_weather");
            JSONObject daily = fc.optJSONObject("daily");
            StringBuilder sb = new StringBuilder("Weather for " + place + ":\n");
            if (cur != null) {
                double temp = cur.optDouble("temperature", Double.NaN);
                double wind = cur.optDouble("windspeed", Double.NaN);
                int wcode = cur.optInt("weathercode", -1);
                sb.append("- Now: ").append(Double.isNaN(temp) ? "N/A" : (temp + " C"))
                        .append(" · ").append(describeWmoCode(wcode))
                        .append(" · Wind ").append(Double.isNaN(wind) ? "N/A" : (wind + " km/h")).append("\n");
            }
            if (daily != null) {
                JSONArray dates = daily.optJSONArray("time");
                JSONArray highs = daily.optJSONArray("temperature_2m_max");
                JSONArray lows = daily.optJSONArray("temperature_2m_min");
                JSONArray rain = daily.optJSONArray("precipitation_sum");
                if (dates != null && highs != null && lows != null) {
                    for (int i = 0; i < dates.length(); i++) {
                        double lo = lows.optDouble(i, Double.NaN);
                        double hi = highs.optDouble(i, Double.NaN);
                        double pr = rain != null ? rain.optDouble(i, 0.0) : 0.0;
                        String dStr = dates.isNull(i) ? "" : dates.optString(i, "");
                        if (TextUtils.isEmpty(dStr)) continue;
                        sb.append("- ").append(dStr).append(": ")
                                .append(Double.isNaN(lo) ? "?" : lo).append("..").append(Double.isNaN(hi) ? "?" : hi)
                                .append(" C · Rain ").append(String.format(Locale.US, "%.1f", Double.isNaN(pr) ? 0.0 : pr)).append(" mm\n");
                    }
                }
            }
            return sb.toString().trim();
        } catch (Throwable e) {
            return "ERROR: " + AuraUiHelper.friendlyNetworkError(e, "Weather lookup failed");
        }
    }

    private static String describeWmoCode(int code) {
        if (code == 0) return "Clear";
        if (code >= 1 && code <= 3) return "Cloudy";
        if (code == 45 || code == 48) return "Fog";
        if (code >= 51 && code <= 67) return "Rain";
        if (code >= 71 && code <= 77) return "Snow";
        if (code >= 80 && code <= 82) return "Showers";
        if (code >= 95) return "Thunderstorm";
        return "Code " + code;
    }

    // ---- 5. GitHub Public Explorer ----
    public static String githubPublic(Context ctx, String query, String repo) {
        try {
            String pat = getGitHubToken(ctx);
            if (!TextUtils.isEmpty(repo)) {
                String cleanRepo = repo.trim()
                        .replaceFirst("(?i)^https?://(?:www\\.)?github\\.com/", "")
                        .replaceFirst("(?i)\\.git$", "")
                        .replaceAll("^/+|/+$", "");
                if (!cleanRepo.matches("^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$")) {
                    return "Invalid GitHub repository format. Use owner/repo.";
                }
                JSONObject rObj = new JSONObject(httpGet("https://api.github.com/repos/" + cleanRepo, 65_536, pat));
                StringBuilder sb = new StringBuilder();
                sb.append("GitHub Repo: ").append(optJsonStr(rObj, "full_name", cleanRepo)).append("\n");
                sb.append("- Stars: ").append(rObj.optInt("stargazers_count", 0))
                        .append(" · Forks: ").append(rObj.optInt("forks_count", 0))
                        .append(" · Language: ").append(optJsonStr(rObj, "language", "N/A")).append("\n");
                String desc = optJsonStr(rObj, "description", "");
                if (!desc.isEmpty()) {
                    sb.append("- Description: ").append(desc).append("\n");
                }
                try {
                    JSONObject rel = new JSONObject(httpGet("https://api.github.com/repos/" + cleanRepo + "/releases/latest", 32_768, pat));
                    sb.append("- Latest Release: ").append(optJsonStr(rel, "tag_name", ""))
                            .append(" (").append(optJsonStr(rel, "published_at", "")).append(")");
                } catch (Throwable ignore) {
                }
                return sb.toString().trim();
            }
            String url = "https://api.github.com/search/repositories?q="
                    + URLEncoder.encode(!TextUtils.isEmpty(query) ? query.trim() : "telegram", "UTF-8")
                    + "&per_page=5";
            JSONObject res = new JSONObject(httpGet(url, 65_536, pat));
            JSONArray items = res.optJSONArray("items");
            if (items == null || items.length() == 0) return "No GitHub repos found.";
            StringBuilder sb = new StringBuilder("GitHub Search Results:\n");
            for (int i = 0; i < items.length(); i++) {
                JSONObject it = items.getJSONObject(i);
                String desc = optJsonStr(it, "description", "");
                sb.append(i + 1).append(". ").append(optJsonStr(it, "full_name", ""))
                        .append(" (").append(it.optInt("stargazers_count")).append(" stars)\n   ")
                        .append(desc).append("\n   ")
                        .append(optJsonStr(it, "html_url", "")).append("\n");
            }
            return sb.toString().trim();
        } catch (Throwable e) {
            return "ERROR: " + AuraUiHelper.friendlyNetworkError(e, "GitHub query failed");
        }
    }

    // ---- 6. Live Currency Converter (Zero-Key ExchangeRate-API + Frankfurter fallback) ----
    public static String currencyConvert(double amount, String fromCurrency, String toCurrency) {
        String from = fromCurrency != null ? fromCurrency.trim().toUpperCase(Locale.US) : "";
        String to = toCurrency != null ? toCurrency.trim().toUpperCase(Locale.US) : "";
        if (!from.matches("^[A-Z]{3}$") || !to.matches("^[A-Z]{3}$")) {
            return "ERROR: Use 3-letter ISO currency codes (e.g. from='USD', to='BDT').";
        }
        double amt = (Double.isNaN(amount) || Double.isInfinite(amount) || amount <= 0) ? 1.0 : amount;
        if (from.equals(to)) {
            return String.format(Locale.US, "%.2f %s = %.2f %s (rate 1.00)", amt, from, amt, to);
        }
        try {
            String raw = httpGet("https://open.er-api.com/v6/latest/" + from, 32_768, null);
            JSONObject obj = new JSONObject(raw);
            JSONObject rates = obj.optJSONObject("rates");
            if (rates != null && rates.has(to)) {
                double rate = rates.getDouble(to);
                double converted = amt * rate;
                String updated = optJsonStr(obj, "time_last_update_utc", "");
                String fmt = converted >= 1.0 ? "%.2f" : "%.6f";
                String rateFmt = rate >= 1.0 ? "%.4f" : "%.6f";
                return String.format(Locale.US, "%.2f %s = " + fmt + " %s\nRate: 1 %s = " + rateFmt + " %s%s",
                        amt, from, converted, to, from, rate, to,
                        !TextUtils.isEmpty(updated) ? ("\nUpdated: " + updated) : "");
            }
        } catch (Throwable ignore) {
        }
        try {
            String fUrl = String.format(Locale.US, "https://api.frankfurter.app/latest?amount=%.4f&from=%s&to=%s", amt, from, to);
            JSONObject fObj = new JSONObject(httpGet(fUrl, 16_384, null));
            JSONObject rates = fObj.optJSONObject("rates");
            if (rates != null && rates.has(to)) {
                double converted = rates.getDouble(to);
                double rate = converted / amt;
                String fmt = converted >= 1.0 ? "%.2f" : "%.6f";
                String rateFmt = rate >= 1.0 ? "%.4f" : "%.6f";
                return String.format(Locale.US, "%.2f %s = " + fmt + " %s\nRate: 1 %s = " + rateFmt + " %s (ECB %s)",
                        amt, from, converted, to, from, rate, to, optJsonStr(fObj, "date", ""));
            }
            return "ERROR: Currency pair not supported: " + from + " -> " + to;
        } catch (Throwable e) {
            return "ERROR: " + AuraUiHelper.friendlyNetworkError(e, "Currency lookup failed");
        }
    }

    // ---- 7. Wikipedia Encyclopedia Research (Zero-Key) ----
    public static String wikipediaSearch(String query, String lang) {
        if (TextUtils.isEmpty(query)) return "ERROR: Provide a Wikipedia search query.";
        String cleanLang = (lang != null ? lang.trim().toLowerCase(Locale.US) : "en");
        if (!cleanLang.matches("^[a-z]{2,3}$")) cleanLang = "en";
        try {
            String opUrl = "https://" + cleanLang + ".wikipedia.org/w/api.php?action=opensearch&limit=5&format=json&search="
                    + URLEncoder.encode(query.trim(), "UTF-8");
            JSONArray arr = new JSONArray(httpGet(opUrl, 32_768, null));
            JSONArray titlesArr = arr.optJSONArray(1);
            java.util.List<String> titles = new java.util.ArrayList<>();
            if (titlesArr != null) {
                for (int i = 0; i < titlesArr.length(); i++) {
                    if (!titlesArr.isNull(i)) {
                        String t = titlesArr.optString(i, "").trim();
                        if (!t.isEmpty()) titles.add(t);
                    }
                }
            }
            // Fallback to full-text search when title-prefix OpenSearch misses natural-language queries
            if (titles.isEmpty()) {
                String ftUrl = "https://" + cleanLang + ".wikipedia.org/w/api.php?action=query&list=search&srsearch="
                        + URLEncoder.encode(query.trim(), "UTF-8") + "&utf8=&format=json&srlimit=5";
                JSONObject ftRoot = new JSONObject(httpGet(ftUrl, 49_152, null));
                JSONObject qObj = ftRoot.optJSONObject("query");
                JSONArray searchArr = qObj != null ? qObj.optJSONArray("search") : null;
                if (searchArr != null) {
                    for (int i = 0; i < searchArr.length(); i++) {
                        JSONObject it = searchArr.optJSONObject(i);
                        String t = optJsonStr(it, "title", "").trim();
                        if (!t.isEmpty()) titles.add(t);
                    }
                }
            }
            if (titles.isEmpty()) {
                return "No Wikipedia articles found for: " + query;
            }
            String topTitle = titles.get(0);
            StringBuilder sb = new StringBuilder();
            if (!topTitle.isEmpty()) {
                try {
                    String slug = URLEncoder.encode(topTitle.replace(' ', '_'), "UTF-8").replace("+", "%20");
                    JSONObject sum = new JSONObject(httpGet("https://" + cleanLang + ".wikipedia.org/api/rest_v1/page/summary/" + slug, 32_768, null));
                    sb.append(optJsonStr(sum, "title", topTitle));
                    String desc = optJsonStr(sum, "description", "");
                    if (!desc.isEmpty()) sb.append(" — ").append(desc);
                    sb.append("\n");
                    String extract = optJsonStr(sum, "extract", "").trim();
                    if (!extract.isEmpty()) sb.append(extract).append("\n");
                    JSONObject urls = sum.optJSONObject("content_urls");
                    JSONObject desk = urls != null ? urls.optJSONObject("desktop") : null;
                    String pageUrl = optJsonStr(desk, "page", "");
                    if (!pageUrl.isEmpty()) sb.append("URL: ").append(pageUrl).append("\n");
                } catch (Throwable ignore) {
                }
            }
            if (titles.size() > 1) {
                sb.append("\nRelated results:");
                for (int i = 1; i < titles.size(); i++) {
                    sb.append("\n- ").append(titles.get(i));
                }
            }
            return sb.length() > 0 ? sb.toString().trim() : ("Top Wikipedia hit: " + topTitle);
        } catch (Throwable e) {
            return "ERROR: " + AuraUiHelper.friendlyNetworkError(e, "Wikipedia lookup failed");
        }
    }

    // ---- 8. Data Chart Generator (QuickChart PNG + Live Preview HTML) ----
    public static String[] generateChart(Context ctx, JSONObject chartJson, String type, String title,
                                         JSONArray labels, JSONArray values, String datasetLabel) {
        if (ctx == null) return new String[]{"ERROR: Context unavailable.", ""};
        HttpURLConnection conn = null;
        try {
            JSONObject cfg;
            if (chartJson != null && chartJson.length() > 0) {
                cfg = chartJson;
            } else {
                String cType = !TextUtils.isEmpty(type) ? type.trim().toLowerCase(Locale.US) : "bar";
                JSONArray lbls = (labels != null && labels.length() > 0) ? labels : new JSONArray().put("A").put("B").put("C");
                JSONArray vals = (values != null && values.length() > 0) ? values : new JSONArray().put(10).put(20).put(15);
                JSONObject ds = new JSONObject()
                        .put("label", !TextUtils.isEmpty(datasetLabel) ? datasetLabel : (!TextUtils.isEmpty(title) ? title : "Series 1"))
                        .put("data", vals);
                JSONObject data = new JSONObject().put("labels", lbls).put("datasets", new JSONArray().put(ds));
                cfg = new JSONObject().put("type", cType).put("data", data);
                if (!TextUtils.isEmpty(title)) {
                    cfg.put("options", new JSONObject()
                            .put("title", new JSONObject().put("display", true).put("text", title.trim())));
                }
            }
            JSONObject req = new JSONObject()
                    .put("width", 720)
                    .put("height", 460)
                    .put("backgroundColor", "white")
                    .put("format", "png")
                    .put("chart", cfg);

            conn = (HttpURLConnection) new URL("https://quickchart.io/chart").openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(20000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("User-Agent", "AuraGram/45.1");
            try (OutputStream os = conn.getOutputStream()) {
                os.write(req.toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                return new String[]{"ERROR: QuickChart HTTP " + code, ""};
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (InputStream is = conn.getInputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) > 0 && bos.size() < 4_000_000) {
                    bos.write(buf, 0, n);
                }
            }
            byte[] png = bos.toByteArray();
            if (png.length < 32 || (png[0] & 0xFF) != 0x89 || png[1] != 'P' || png[2] != 'N' || png[3] != 'G') {
                return new String[]{"ERROR: Invalid PNG returned by chart engine.", ""};
            }
            long ts = System.currentTimeMillis();
            String pngRel = "projects/charts/chart_" + ts + ".png";
            String htmlRel = "projects/charts/chart_" + ts + ".html";
            File pngFile = AuraAiWorkspace.resolveSafe(ctx, pngRel);
            if (pngFile.getParentFile() != null) pngFile.getParentFile().mkdirs();
            try (FileOutputStream fos = new FileOutputStream(pngFile)) {
                fos.write(png);
            }
            String safeTitle = (!TextUtils.isEmpty(title) ? title : "Generated Chart")
                    .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
            String html = "<!doctype html><html><head><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'>"
                    + "<style>body{margin:0;padding:16px;font-family:system-ui,sans-serif;background:#F5F7FA;color:#111;text-align:center}"
                    + ".card{background:#fff;border-radius:16px;padding:14px;box-shadow:0 2px 12px rgba(0,0,0,.06);max-width:640px;margin:0 auto}"
                    + "img{width:100%;border-radius:10px;display:block}h3{margin:0 0 12px;font-size:16px}</style></head>"
                    + "<body><div class='card'><h3>" + safeTitle + "</h3><img src='" + pngFile.getName() + "' alt='Chart'></div></body></html>";
            AuraAiWorkspace.writeFileInternal(ctx, htmlRel, html, false);
            AuraAiWorkspace.writeFileInternal(ctx, "projects/charts/index.html", html, false);
            return new String[]{pngRel, htmlRel};
        } catch (Throwable e) {
            return new String[]{"ERROR: " + AuraUiHelper.friendlyNetworkError(e, "Chart generation failed"), ""};
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    // ---- 9. Offline PNG QR Code Generator (Zero Network, TelegramZXing) ----
    public static String[] generateQrCode(Context ctx, String content, String filename, int size) {
        if (ctx == null || TextUtils.isEmpty(content)) {
            return new String[]{"ERROR: QR code content is required.", ""};
        }
        try {
            int sz = Math.max(256, Math.min(1024, size > 0 ? size : 512));
            HashMap<EncodeHintType, Object> hints = new HashMap<>();
            hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M);
            hints.put(EncodeHintType.MARGIN, 2);
            TelegramQRCodeWriter writer = new TelegramQRCodeWriter();
            Bitmap bmp = writer.encode(content.trim(), sz, sz, hints, null);
            if (bmp == null) {
                return new String[]{"ERROR: Failed to encode QR matrix.", ""};
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            bmp.compress(Bitmap.CompressFormat.PNG, 100, bos);
            bmp.recycle();
            byte[] png = bos.toByteArray();

            String baseName = !TextUtils.isEmpty(filename)
                    ? filename.trim().replaceAll("[^A-Za-z0-9._-]", "_").replaceFirst("(?i)\\.png$", "").replaceAll("^\\.+", "")
                    : ("qr_" + System.currentTimeMillis());
            if (baseName.isEmpty()) baseName = "qr_" + System.currentTimeMillis();
            String pngRel = "projects/qr/" + baseName + ".png";
            String htmlRel = "projects/qr/" + baseName + ".html";
            File pngFile = AuraAiWorkspace.resolveSafe(ctx, pngRel);
            if (pngFile.getParentFile() != null) pngFile.getParentFile().mkdirs();
            try (FileOutputStream fos = new FileOutputStream(pngFile)) {
                fos.write(png);
            }
            String safeText = content.trim().replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
            if (safeText.length() > 140) safeText = safeText.substring(0, 140) + "...";
            String html = "<!doctype html><html><head><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'>"
                    + "<style>body{margin:0;padding:20px;font-family:system-ui,sans-serif;background:#F5F7FA;color:#111;text-align:center}"
                    + ".card{background:#fff;border-radius:16px;padding:20px;box-shadow:0 2px 12px rgba(0,0,0,.06);max-width:420px;margin:0 auto}"
                    + "img{width:100%;max-width:300px;border-radius:10px}p{font-size:13px;color:#555;word-break:break-all;margin:12px 0 0}</style></head>"
                    + "<body><div class='card'><img src='" + pngFile.getName() + "' alt='QR Code'><p>" + safeText + "</p></div></body></html>";
            AuraAiWorkspace.writeFileInternal(ctx, htmlRel, html, false);
            AuraAiWorkspace.writeFileInternal(ctx, "projects/qr/index.html", html, false);
            return new String[]{pngRel, htmlRel};
        } catch (Throwable e) {
            return new String[]{"ERROR: " + AuraUiHelper.friendlyNetworkError(e, "QR generation failed"), ""};
        }
    }

    private static String extractXmlTag(String block, String tag) {
        Matcher m = Pattern.compile("<" + Pattern.quote(tag) + "[^>]*>([\\s\\S]*?)</" + Pattern.quote(tag) + ">").matcher(block);
        if (!m.find()) return "";
        String s = m.group(1).trim();
        if (s.startsWith("<![CDATA[") && s.endsWith("]]>")) {
            s = s.substring(9, s.length() - 3).trim();
        }
        return s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'");
    }

    private static String unescapeJsonString(String s) {
        if (s == null) return "";
        try {
            return new JSONObject("{\"v\":\"" + s + "\"}").getString("v");
        } catch (Throwable ignore) {
            return s.replace("\\n", "\n").replace("\\\"", "\"").replace("\\\\", "\\");
        }
    }

    private static String optJsonStr(JSONObject o, String key, String def) {
        if (o == null || !o.has(key) || o.isNull(key)) return def;
        String v = o.optString(key, def);
        return TextUtils.isEmpty(v) ? def : v;
    }

    private static String httpGet(String urlStr, int maxChars, String bearerPat) throws Exception {
        return httpGet(urlStr, maxChars, bearerPat, 10000, 15000);
    }

    private static String httpGet(String urlStr, int maxChars, String bearerPat, int connectMs, int readMs) throws Exception {
        HttpURLConnection conn = null;
        try {
            URL initialUrl = new URL(urlStr);
            String curUrl = urlStr;
            int initPort = initialUrl.getPort() != -1 ? initialUrl.getPort() : initialUrl.getDefaultPort();
            int code = 0;
            for (int hop = 0; hop < 5; hop++) {
                URL targetUrl = new URL(curUrl);
                String tScheme = targetUrl.getProtocol() != null ? targetUrl.getProtocol().toLowerCase(Locale.US) : "";
                if (!"http".equals(tScheme) && !"https".equals(tScheme)) {
                    throw new Exception("Unsupported URL scheme: " + tScheme);
                }
                conn = (HttpURLConnection) targetUrl.openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(connectMs);
                conn.setReadTimeout(readMs);
                conn.setInstanceFollowRedirects(false);
                conn.setRequestProperty("User-Agent", "AuraGram/45.1");
                int tPort = targetUrl.getPort() != -1 ? targetUrl.getPort() : targetUrl.getDefaultPort();
                if (!TextUtils.isEmpty(bearerPat)
                        && "https".equals(tScheme)
                        && "https".equalsIgnoreCase(initialUrl.getProtocol())
                        && targetUrl.getHost() != null
                        && targetUrl.getHost().equalsIgnoreCase(initialUrl.getHost())
                        && tPort == initPort) {
                    conn.setRequestProperty("Authorization", "Bearer " + bearerPat.trim());
                }
                code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    conn.disconnect();
                    conn = null;
                    if (TextUtils.isEmpty(loc)) {
                        throw new Exception("Redirect without Location header");
                    }
                    String nextUrl = new URL(targetUrl, loc).toString();
                    if (!AuraCloudBrowserEngine.isSafePublicUrl(nextUrl)) {
                        throw new Exception("Blocked unsafe redirect target");
                    }
                    curUrl = nextUrl;
                    continue;
                }
                break;
            }
            if (conn == null) throw new Exception("Too many redirects");
            InputStream is = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
            if (is == null) throw new Exception("HTTP " + code);
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                char[] buf = new char[4096];
                int n;
                while ((n = br.read(buf)) > 0 && sb.length() < maxChars) {
                    sb.append(buf, 0, Math.min(n, maxChars - sb.length()));
                }
            }
            if (code < 200 || code >= 300) {
                String detail = sb.toString().replaceAll("\\s+", " ").trim();
                if (detail.length() > 140) detail = detail.substring(0, 140);
                throw new Exception("HTTP " + code + (detail.isEmpty() ? "" : (": " + detail)));
            }
            return sb.toString();
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
