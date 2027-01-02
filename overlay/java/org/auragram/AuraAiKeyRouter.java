package org.auragram;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;

import android.util.Base64;
import android.util.Base64OutputStream;
import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.ApplicationLoader;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Multi-Provider & Multi-Key API Router with Automatic Failover, Cooldown,
 * Fast/Smart model tiers, Live Key Tester, Multimodal Vision & Real SSE Streaming.
 *
 * Raw API keys live strictly in private local SharedPreferences ("auragram_ai_keys")
 * and are never logged or uploaded unencrypted.
 */
public final class AuraAiKeyRouter {

    private static final String PREFS_KEYS = "auragram_ai_keys";
    private static final String KEY_ENTRIES_JSON = "entries_json_v1";
    private static final String AI_KEY_ALIAS = "auragram_ai_aes_v2";
    private static final String KEY_ROUTING_MODE = "routing_mode";
    public static final String DEFAULT_AI_GATEWAY_URL = "https://auragram-ai.aaateam2.workers.dev";
    public static final String DEFAULT_HUB_GATEWAY_URL = "https://auragram-hub.aaateam2.workers.dev";
    public static final String BUILTIN_CF_VISION_MODEL = "@cf/google/gemma-4-26b-a4b-it";
    private static final String KEY_AI_GATEWAY_URL = "ai_gateway_url";
    private static final String KEY_HUB_GATEWAY_URL = "hub_gateway_url";
    private static final String KEY_AI_GATEWAY_TOKEN = "ai_gateway_token";
    private static final ScheduledExecutorService CANCEL_WATCH = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "AuraCancelWatch");
        t.setDaemon(true);
        return t;
    });

    private static final int MAX_STREAM_CHARS = 524_288;
    private static final int MAX_REASONING_CHARS = 131_072;

    private static String optJsonStr(JSONObject o, String key, String fallback) {
        if (o == null || o.isNull(key)) return fallback;
        String v = o.optString(key, fallback);
        return v != null ? v : fallback;
    }

    private static ScheduledFuture<?> watchCancel(HttpURLConnection conn, AtomicBoolean cancelled) {
        if (conn == null || cancelled == null) return null;
        final AtomicBoolean disconnected = new AtomicBoolean(false);
        return CANCEL_WATCH.scheduleAtFixedRate(() -> {
            if (cancelled.get() && disconnected.compareAndSet(false, true)) {
                try { conn.disconnect(); } catch (Throwable ignore) {}
            }
        }, 250L, 250L, TimeUnit.MILLISECONDS);
    }

    public static final int ROUTE_PRIORITY = 0;
    public static final int ROUTE_ROUND_ROBIN = 1;
    public static final int ROUTE_FASTEST = 2;

    public static final int TIER_ANY = 0;
    public static final int TIER_FAST = 1;
    public static final int TIER_SMART = 2;

    public static final String[] ROUTING_LABELS = new String[]{
            "Priority Failover", "Round-Robin", "Fastest Latency"
    };

    public static final String[] TIER_LABELS = new String[]{
            "All Modes (Fast + Smart)", "Fast Tier (Chat / Quick)", "Smart Tier (Plan / Code)"
    };

    public static final class ProviderPreset {
        public final String id;
        public final String name;
        public final String baseUrl;
        public final String defaultModel;
        public final boolean isGemini;
        public final String freeHint;

        public ProviderPreset(String id, String name, String baseUrl, String defaultModel, boolean isGemini, String freeHint) {
            this.id = id;
            this.name = name;
            this.baseUrl = baseUrl;
            this.defaultModel = defaultModel;
            this.isGemini = isGemini;
            this.freeHint = freeHint;
        }
    }

    public static final ProviderPreset[] PRESETS = new ProviderPreset[]{
            new ProviderPreset("opencode", "OpenCode Free", "https://opencode.ai/inference/openai/v1/chat/completions", "", false, "0-key · live free models"),
            new ProviderPreset("cloudflare", "Cloudflare Free AI", "https://auragram-ai.aaateam2.workers.dev/v1/chat/completions", "@cf/meta/llama-3.3-70b-instruct-fp8-fast", false, "0-key · dedicated AI gateway"),
            new ProviderPreset("meta", "Meta Model API (Muse)", "https://api.meta.ai/v1/chat/completions", "muse-spark-1.3", false, "Official Muse Spark · key from dev.meta.ai"),
            new ProviderPreset("gemini", "Google Gemini", "https://generativelanguage.googleapis.com/v1beta", "gemini-2.5-flash", true, "Free API key · aistudio.google.com"),
            new ProviderPreset("groq", "Groq", "https://api.groq.com/openai/v1/chat/completions", "llama-3.3-70b-versatile", false, "Free fast key · console.groq.com"),
            new ProviderPreset("openrouter", "OpenRouter", "https://openrouter.ai/api/v1/chat/completions", "meta-llama/llama-3.3-70b-instruct:free", false, "Free :free models · openrouter.ai"),
            new ProviderPreset("cerebras", "Cerebras", "https://api.cerebras.ai/v1/chat/completions", "llama-3.3-70b", false, "Free ultra-fast · cloud.cerebras.ai"),
            new ProviderPreset("sambanova", "SambaNova Cloud", "https://api.sambanova.ai/v1/chat/completions", "DeepSeek-R1-0528", false, "Free 671B R1 · cloud.sambanova.ai"),
            new ProviderPreset("pollinations", "Pollinations Free AI", "https://text.pollinations.ai/openai", "openai-fast", false, "0-key or free key · enter.pollinations.ai"),
            new ProviderPreset("chutes", "Chutes AI", "https://llm.chutes.ai/v1/chat/completions", "", false, "Free daily R1/Qwen/Gemma · chutes.ai"),
            new ProviderPreset("mistral", "Mistral AI", "https://api.mistral.ai/v1/chat/completions", "mistral-small-latest", false, "Free tier · console.mistral.ai"),
            new ProviderPreset("cohere", "Cohere", "https://api.cohere.ai/compatibility/v1/chat/completions", "", false, "Free Trial key · dashboard.cohere.com"),
            new ProviderPreset("zai", "Z.AI (GLM Free)", "https://api.z.ai/api/paas/v4/chat/completions", "", false, "Free GLM Flash · z.ai"),
            new ProviderPreset("huggingface", "HuggingFace", "https://router.huggingface.co/v1/chat/completions", "Qwen/Qwen2.5-72B-Instruct", false, "Free inference · huggingface.co"),
            new ProviderPreset("nvidia", "NVIDIA NIM", "https://integrate.api.nvidia.com/v1/chat/completions", "meta/llama-3.3-70b-instruct", false, "Free credits · build.nvidia.com"),
            new ProviderPreset("siliconflow", "SiliconFlow", "https://api.siliconflow.com/v1/chat/completions", "", false, "Free Qwen/DeepSeek · cloud.siliconflow.com"),
            new ProviderPreset("dashscope", "Alibaba Qwen (DashScope)", "https://dashscope-intl.aliyuncs.com/compatible-mode/v1/chat/completions", "", false, "1M free tokens · modelstudio.console.alibabacloud.com"),
            new ProviderPreset("scaleway", "Scaleway AI", "https://api.scaleway.ai/v1/chat/completions", "", false, "1M free tokens · console.scaleway.com"),
            new ProviderPreset("together", "Together AI", "https://api.together.xyz/v1/chat/completions", "", false, "Free credits & models · api.together.ai"),
            new ProviderPreset("fireworks", "Fireworks AI", "https://api.fireworks.ai/inference/v1/chat/completions", "", false, "Free starter credits · fireworks.ai"),
            new ProviderPreset("novita", "Novita AI", "https://api.novita.ai/v3/openai/chat/completions", "", false, "Free trial credits · novita.ai"),
            new ProviderPreset("moonshot", "Moonshot / Kimi", "https://api.moonshot.ai/v1/chat/completions", "", false, "Free starter credits · platform.moonshot.ai"),
            new ProviderPreset("nebius", "Nebius Studio", "https://api.studio.nebius.com/v1/chat/completions", "", false, "Free credits · studio.nebius.com"),
            new ProviderPreset("deepseek", "DeepSeek", "https://api.deepseek.com/v1/chat/completions", "deepseek-chat", false, "Direct API · platform.deepseek.com"),
            new ProviderPreset("custom", "Custom Base URL + API Key", "https://api.openai.com/v1/chat/completions", "", false, "Any OpenAI proxy, relay, Ollama, or LM Studio")
    };

    public static final class KeyEntry {
        public String id;
        public String label;
        public String providerId;
        public String apiKey;
        public String baseUrl;
        public String model;
        public boolean isGemini;
        public boolean enabled = true;
        public int tier = TIER_ANY;
        public int priority = 10;
        public long lastLatencyMs = 0;
        public String lastStatus = "Untested";
        public long cooldownUntilMs = 0;
        public int requestCount = 0;

        public String maskedKey() {
            if (TextUtils.isEmpty(apiKey)) return "No key";
            if (apiKey.length() <= 8) return "••••";
            return apiKey.substring(0, 4) + "••••" + apiKey.substring(apiKey.length() - 4);
        }

        public String displayName() {
            if (!TextUtils.isEmpty(label)) return label;
            ProviderPreset p = findPreset(providerId);
            return (p != null ? p.name : providerId) + " · " + model;
        }

        public JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("label", label != null ? label : "");
            o.put("providerId", providerId != null ? providerId : "custom");
            o.put("apiKey", apiKey != null ? apiKey : "");
            o.put("baseUrl", baseUrl != null ? baseUrl : "");
            o.put("model", model != null ? model : "");
            o.put("isGemini", isGemini);
            o.put("enabled", enabled);
            o.put("tier", tier);
            o.put("priority", priority);
            o.put("lastLatencyMs", lastLatencyMs);
            o.put("lastStatus", lastStatus != null ? lastStatus : "Untested");
            o.put("cooldownUntilMs", cooldownUntilMs);
            o.put("requestCount", requestCount);
            return o;
        }

        public static KeyEntry fromJson(JSONObject o) {
            KeyEntry e = new KeyEntry();
            e.id = optJsonStr(o, "id", UUID.randomUUID().toString());
            e.label = optJsonStr(o, "label", "");
            e.providerId = optJsonStr(o, "providerId", "custom");
            e.apiKey = optJsonStr(o, "apiKey", "");
            e.baseUrl = optJsonStr(o, "baseUrl", "");
            e.model = optJsonStr(o, "model", "");
            e.isGemini = o.optBoolean("isGemini", "gemini".equals(e.providerId));
            e.enabled = o.optBoolean("enabled", true);
            e.tier = o.optInt("tier", TIER_ANY);
            e.priority = o.optInt("priority", 10);
            e.lastLatencyMs = o.optLong("lastLatencyMs", 0);
            e.lastStatus = optJsonStr(o, "lastStatus", "Untested");
            e.cooldownUntilMs = o.optLong("cooldownUntilMs", 0);
            e.requestCount = o.optInt("requestCount", 0);
            return e;
        }
    }

    public static final class ChatMsg {
        public final String role; // "system", "user", "assistant"
        public final String text;
        public final String imageBase64; // optional JPEG base64
        public final String imageMime;

        public ChatMsg(String role, String text) {
            this(role, text, null, null);
        }

        public ChatMsg(String role, String text, String imageBase64, String imageMime) {
            this.role = role;
            this.text = text != null ? text : "";
            this.imageBase64 = imageBase64;
            this.imageMime = imageMime;
        }
    }

    public static final class CompletionResult {
        public final boolean ok;
        public final String text;
        public final String error;
        public final String usedKeyLabel;
        public final String usedModel;
        public final long latencyMs;
        public final int estimatedTokens;

        public CompletionResult(boolean ok, String text, String error, String usedKeyLabel, String usedModel, long latencyMs, int estimatedTokens) {
            this.ok = ok;
            this.text = text;
            this.error = error;
            this.usedKeyLabel = usedKeyLabel;
            this.usedModel = usedModel;
            this.latencyMs = latencyMs;
            this.estimatedTokens = estimatedTokens;
        }
    }

    public interface StreamListener {
        void onDelta(String chunk, String accumulated);
    }

    public interface TestCallback {
        void onResult(boolean ok, long latencyMs, String message);
    }

    public interface FetchModelsCallback {
        void onModelsFetched(boolean ok, List<String> modelIds, String statusMessage);
    }

    public static boolean supportsPublicModelList(String providerId) {
        return "openrouter".equals(providerId)
                || "cloudflare".equals(providerId)
                || "opencode".equals(providerId)
                || "pollinations".equals(providerId)
                || "sambanova".equals(providerId)
                || "chutes".equals(providerId)
                || "novita".equals(providerId);
    }

    public static boolean isKeylessAllowed(String providerId, String baseUrl) {
        if ("opencode".equals(providerId) || "pollinations".equals(providerId)) return true;
        if (TextUtils.isEmpty(baseUrl)) return false;
        String lower = baseUrl.toLowerCase(Locale.US);
        return lower.contains("127.0.0.1")
                || lower.contains("localhost")
                || lower.contains("192.168.")
                || lower.contains("10.0.");
    }

    public static String normalizeOpenAiChatUrl(String baseUrl) {
        if (TextUtils.isEmpty(baseUrl)) return "";
        String trimmed = baseUrl.trim();
        int qIdx = trimmed.indexOf('?');
        String base = (qIdx >= 0 ? trimmed.substring(0, qIdx) : trimmed).replaceAll("/+$", "");
        String query = qIdx >= 0 ? trimmed.substring(qIdx) : "";
        if (base.contains("text.pollinations.ai")) {
            if (base.endsWith("/openai")) {
                return base + query;
            }
            try {
                String path = new URL(base).getPath();
                if (TextUtils.isEmpty(path) || "/".equals(path)) {
                    return base + "/openai" + query;
                }
            } catch (Throwable ignore) {
            }
        }
        if (base.endsWith("/chat/completions") || base.endsWith("/completions")) {
            return base + query;
        }
        try {
            String path = new URL(base).getPath();
            if (TextUtils.isEmpty(path) || "/".equals(path)) {
                return base + "/v1/chat/completions" + query;
            }
        } catch (Throwable ignore) {
        }
        return base + "/chat/completions" + query;
    }

    /**
     * Dynamically fetches the latest live list of chat/reasoning/coding models directly from
     * the provider's official API (Gemini, OpenRouter, Groq, Cerebras, Mistral, DeepSeek,
     * Pollinations Free AI, SambaNova, HuggingFace, NVIDIA NIM, Cloudflare Free AI, or any Custom OpenAI URL).
     * Never relies on stale hardcoded model lists!
     */
    public static void fetchModelsAsync(Context ctx, String providerId, String baseUrl, String apiKey, boolean isGemini, FetchModelsCallback cb) {
        TEST_EXEC.execute(() -> {
            long t0 = System.currentTimeMillis();
            try {
                String cleanUrl = baseUrl != null ? baseUrl.trim() : "";
                String cleanKey = apiKey != null ? apiKey.trim() : "";
                if ("cloudflare".equals(providerId) && TextUtils.isEmpty(cleanKey)) {
                    cleanKey = getOrCreateAiGatewayToken(ctx);
                }
                if ("cloudflare".equals(providerId) && TextUtils.isEmpty(cleanUrl)) {
                    cleanUrl = getAiGatewayUrl(ctx) + "/v1/chat/completions";
                }
                List<String> models;
                if (isGemini || "gemini".equals(providerId)) {
                    models = fetchGeminiModelsSync(cleanUrl, cleanKey);
                } else {
                    models = fetchOpenAiCompatModelsSync(providerId, cleanUrl, cleanKey);
                }
                long ms = Math.max(1L, System.currentTimeMillis() - t0);
                if (models.isEmpty()) {
                    if (cb != null) MAIN.post(() -> cb.onModelsFetched(false, models, "No chat models returned (" + ms + " ms)"));
                } else {
                    String msg = "Fetched " + models.size() + " live model" + (models.size() == 1 ? "" : "s") + " (" + ms + " ms)";
                    if (cb != null) MAIN.post(() -> cb.onModelsFetched(true, models, msg));
                }
            } catch (Throwable e) {
                String finalErr = AuraUiHelper.friendlyNetworkError(e, "Could not load live models");
                if (finalErr.length() > 90) finalErr = finalErr.substring(0, 90);
                final String msgOut = finalErr;
                if (cb != null) MAIN.post(() -> cb.onModelsFetched(false, new ArrayList<>(), msgOut));
            }
        });
    }

    private static List<String> fetchGeminiModelsSync(String baseUrl, String apiKey) throws Exception {
        if (TextUtils.isEmpty(apiKey)) throw new Exception("Paste your Gemini API key to load live models");
        String base = TextUtils.isEmpty(baseUrl) ? "https://generativelanguage.googleapis.com/v1beta" : baseUrl.replaceAll("/+$", "");
        String urlStr = base + "/models?pageSize=200";
        if (AuraMcpClient.isBlockedSelfMcpUrl(urlStr)) {
            throw new Exception("Blocked internal AuraGram endpoint URL");
        }
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        try {
            conn.setRequestMethod("GET");
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(20000);
            conn.setRequestProperty("x-goog-api-key", apiKey.trim());
            conn.setRequestProperty("User-Agent", "AuraGram/45.7");
            int code = conn.getResponseCode();
            String raw = readAllLimited(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream(), 3_500_000);
            if (code < 200 || code >= 300) {
                throw new Exception(extractShortError(code, raw));
            }
            JSONObject root = new JSONObject(raw);
            JSONArray arr = root.optJSONArray("models");
            List<String> out = new ArrayList<>();
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject m = arr.optJSONObject(i);
                    if (m == null) continue;
                    String name = optJsonStr(m, "name", "");
                    if (name.startsWith("models/")) name = name.substring(7);
                    if (TextUtils.isEmpty(name)) continue;
                    JSONArray methods = m.optJSONArray("supportedGenerationMethods");
                    boolean canChat = false;
                    if (methods != null) {
                        for (int j = 0; j < methods.length(); j++) {
                            if (!methods.isNull(j) && "generateContent".equals(methods.optString(j, ""))) {
                                canChat = true;
                                break;
                            }
                        }
                    }
                    if (!canChat || isNonChatModel(name)) continue;
                    out.add(name);
                }
            }
            sortLiveModels(out, "gemini");
            return out;
        } finally {
            conn.disconnect();
        }
    }

    private static List<String> fetchOpenAiCompatModelsSync(String providerId, String baseUrl, String apiKey) throws Exception {
        String urlStr = deriveModelsUrl(providerId, baseUrl, apiKey);
        if (TextUtils.isEmpty(urlStr)) throw new Exception("Enter a valid Base URL first");
        String[] resPair = fetchModelsHttpGet(providerId, urlStr, apiKey);
        int code = Integer.parseInt(resPair[0]);
        String raw = resPair[1];
        // Fallback: if proxy baseUrl had a subpath like /api and models actually live at /api/v1/models (preserving query string)
        int qIdx = urlStr.indexOf('?');
        String basePart = qIdx >= 0 ? urlStr.substring(0, qIdx) : urlStr;
        String queryPart = qIdx >= 0 ? urlStr.substring(qIdx) : "";
        if (code == 404 && !basePart.contains("/v1/models") && basePart.endsWith("/models")) {
            String altUrl = basePart.substring(0, basePart.length() - "/models".length()) + "/v1/models" + queryPart;
            String[] altPair = fetchModelsHttpGet(providerId, altUrl, apiKey);
            int altCode = Integer.parseInt(altPair[0]);
            if (altCode >= 200 && altCode < 300) {
                code = altCode;
                raw = altPair[1];
            }
        }
        if (code < 200 || code >= 300) {
            throw new Exception(extractShortError(code, raw));
        }
        String trimmed = raw.trim();
        JSONArray arr = null;
        if (trimmed.startsWith("[")) {
            arr = new JSONArray(trimmed);
        } else if (trimmed.startsWith("{")) {
            JSONObject root = new JSONObject(trimmed);
            arr = root.optJSONArray("data");
            if (arr == null) arr = root.optJSONArray("models");
        }
        List<ModelRankItem> items = new ArrayList<>();
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String id = (!o.isNull("id") ? o.optString("id", "") : (!o.isNull("name") ? o.optString("name", "") : "")).trim();
                if (TextUtils.isEmpty(id) || isNonChatModel(id)) continue;
                if ("opencode".equals(providerId) && !isFreeOpenCodeModel(o)) continue;
                long created = o.optLong("created", 0L);
                items.add(new ModelRankItem(id, created, optJsonStr(o, "release_date", "")));
            }
        }
        Collections.sort(items, (a, b) -> {
            if ("opencode".equals(providerId)) {
                int byRelease = b.release.compareTo(a.release);
                if (byRelease != 0) return byRelease;
            }
            int sa = scoreModel(a.id, providerId);
            int sb = scoreModel(b.id, providerId);
            if (sa != sb) return Integer.compare(sb, sa);
            if (a.created != b.created) return Long.compare(b.created, a.created);
            return b.id.compareToIgnoreCase(a.id);
        });
        List<String> out = new ArrayList<>(items.size());
        for (ModelRankItem it : items) {
            if (!out.contains(it.id)) out.add(it.id);
        }
        return out;
    }

    private static final class ModelRankItem {
        final String id;
        final long created;
        final String release;
        ModelRankItem(String id, long created, String release) {
            this.id = id;
            this.created = created;
            this.release = release != null ? release : "";
        }
    }

    /**
     * OpenCode's catalog marks free models with zero text input/output cost.
     * This keeps the list live and avoids a hardcoded model table.
     */
    private static boolean isFreeOpenCodeModel(JSONObject o) {
        JSONObject cost = o.optJSONObject("cost");
        if (cost == null) return false;
        JSONObject text = cost.optJSONObject("text");
        if (text == null) return false;
        JSONObject input = text.optJSONObject("input");
        JSONObject output = text.optJSONObject("output");
        double in = input != null ? input.optDouble("price", -1) : -1;
        double out = output != null ? output.optDouble("price", -1) : -1;
        String type = optJsonStr(o, "type", "");
        return in == 0 && out == 0 && (TextUtils.isEmpty(type) || "chat".equals(type));
    }

    private static String deriveModelsUrl(String providerId, String baseUrl) {
        return deriveModelsUrl(providerId, baseUrl, "");
    }

    private static String deriveModelsUrl(String providerId, String baseUrl, String apiKey) {
        if ("opencode".equals(providerId)) {
            return "https://opencode.ai/zen/v1/models";
        }
        if ("pollinations".equals(providerId) || (baseUrl != null && baseUrl.contains("pollinations.ai"))) {
            return !TextUtils.isEmpty(apiKey)
                    ? "https://gen.pollinations.ai/v1/models"
                    : "https://text.pollinations.ai/models";
        }
        if ("openrouter".equals(providerId) && TextUtils.isEmpty(baseUrl)) {
            return "https://openrouter.ai/api/v1/models";
        }
        if (TextUtils.isEmpty(baseUrl)) return "";
        String trimmed = baseUrl.trim();
        int qIdx = trimmed.indexOf('?');
        String queryPart = qIdx >= 0 ? trimmed.substring(qIdx) : "";
        String u = (qIdx >= 0 ? trimmed.substring(0, qIdx) : trimmed).replaceAll("/+$", "");
        if (u.endsWith("/chat/completions")) {
            return u.substring(0, u.length() - "/chat/completions".length()) + "/models" + queryPart;
        }
        if (u.endsWith("/completions")) {
            return u.substring(0, u.length() - "/completions".length()) + "/models" + queryPart;
        }
        if (u.endsWith("/models")) return u + queryPart;
        try {
            String path = new URL(u).getPath();
            if (TextUtils.isEmpty(path) || "/".equals(path)) {
                return u + "/v1/models" + queryPart;
            }
        } catch (Throwable ignore) {
        }
        return u + "/models" + queryPart;
    }

    private static boolean isNonChatModel(String id) {
        String l = id.toLowerCase(Locale.US);
        return l.contains("whisper") || l.contains("tts") || l.contains("embed")
                || l.contains("rerank") || l.contains("moderation") || l.contains("guard")
                || l.contains("dall-e") || l.contains("imagen") || l.contains("veo")
                || l.contains("aqa") || l.contains("bison") || l.contains("gecko")
                || l.contains("text-similarity") || l.contains("flux") || l.contains("midjourney") || l.contains("stable-diffusion")
                || l.contains("gptimage") || l.contains("gpt-image") || l.contains("kontext")
                || l.contains("seedream") || l.contains("nanobanana") || l.contains("zimage")
                || l.contains("sora") || l.contains("openai-audio")
                || l.contains("transcribe") || l.contains("audio-preview") || l.contains("realtime");
    }

    private static int scoreModel(String id, String providerId) {
        String l = id.toLowerCase(Locale.US);
        int score = 0;
        if ("openrouter".equals(providerId) && l.endsWith(":free")) score += 500;
        if (l.startsWith("muse-spark")) score += 360;
        else if (l.startsWith("muse-wonder")) score += 340;
        else if (l.startsWith("muse-ember")) score += 300;
        if (l.contains("gemini-3")) score += 350;
        else if (l.contains("gemini-2.5-pro")) score += 320;
        else if (l.contains("gemini-2.5-flash") && !l.contains("lite")) score += 310;
        else if (l.contains("gemini-2.5")) score += 290;
        else if (l.contains("gemini-2.0")) score += 200;
        if (l.contains("gpt-5") || l.contains("o4-") || l.contains("o3-")) score += 300;
        if (l.contains("gpt-4.1") || l.contains("claude-4") || l.contains("claude-3.7")) score += 260;
        if (l.contains("deepseek-r1")) score += 240;
        if (l.contains("deepseek-v3") || l.contains("deepseek-chat")) score += 220;
        if (l.contains("llama-4") || l.contains("llama-3.3-70b")) score += 230;
        if (l.contains("qwen3") || l.contains("qwen2.5-coder") || l.contains("qwen2.5-72b")) score += 210;
        if (l.contains("mistral-large") || l.contains("mistral-small-3")) score += 190;
        if (l.contains("latest")) score += 60;
        if (l.contains("deprecated") || l.contains("legacy") || l.contains("001") || l.contains("1.0")) score -= 200;
        return score;
    }

    private static void sortLiveModels(List<String> list, String providerId) {
        Collections.sort(list, (a, b) -> {
            int sa = scoreModel(a, providerId);
            int sb = scoreModel(b, providerId);
            if (sa != sb) return Integer.compare(sb, sa);
            return b.compareToIgnoreCase(a);
        });
    }

    private static final ExecutorService TEST_EXEC = Executors.newFixedThreadPool(3, r -> {
        Thread t = new Thread(r, "AuraKeyTest");
        t.setDaemon(true);
        return t;
    });
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final AtomicInteger RR_COUNTER = new AtomicInteger(0);

    private AuraAiKeyRouter() {
    }

    public static ProviderPreset findPreset(String id) {
        for (ProviderPreset p : PRESETS) {
            if (p.id.equals(id)) return p;
        }
        return PRESETS[PRESETS.length - 1];
    }

    private static SharedPreferences prefs(Context ctx) {
        Context app = ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
        return app != null ? app.getSharedPreferences(PREFS_KEYS, Context.MODE_PRIVATE) : null;
    }

    private static synchronized List<KeyEntry> loadKeysOrNull(Context ctx) {
        SharedPreferences p = prefs(ctx);
        if (p == null) return null;
        String raw = AuraSecretStore.readPrefSecret(p, KEY_ENTRIES_JSON, AI_KEY_ALIAS);
        if (raw == null) return null;
        List<KeyEntry> list = new ArrayList<>();
        if (raw.isEmpty()) return list;
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                list.add(KeyEntry.fromJson(arr.getJSONObject(i)));
            }
        } catch (Throwable ignore) {
        }
        return list;
    }

    public static synchronized List<KeyEntry> loadKeys(Context ctx) {
        List<KeyEntry> list = loadKeysOrNull(ctx);
        return list != null ? list : new ArrayList<>();
    }

    public static synchronized void saveKeys(Context ctx, List<KeyEntry> list) {
        SharedPreferences p = prefs(ctx);
        if (p == null) return;
        try {
            JSONArray arr = new JSONArray();
            for (KeyEntry e : list) {
                arr.put(e.toJson());
            }
            AuraSecretStore.writePrefSecret(p, KEY_ENTRIES_JSON, AI_KEY_ALIAS, arr.toString());
        } catch (Throwable ignore) {
        }
    }

    public static synchronized void upsertKey(Context ctx, KeyEntry entry) {
        List<KeyEntry> list = loadKeysOrNull(ctx);
        if (list == null) return;
        if (TextUtils.isEmpty(entry.id)) {
            entry.id = UUID.randomUUID().toString();
        }
        boolean found = false;
        for (int i = 0; i < list.size(); i++) {
            if (entry.id.equals(list.get(i).id)) {
                list.set(i, entry);
                found = true;
                break;
            }
        }
        if (!found) {
            entry.priority = list.size() + 1;
            list.add(entry);
        }
        saveKeys(ctx, list);
    }

    public static synchronized void deleteKey(Context ctx, String id) {
        List<KeyEntry> list = loadKeysOrNull(ctx);
        if (list == null) return;
        for (int i = list.size() - 1; i >= 0; i--) {
            if (id.equals(list.get(i).id)) {
                list.remove(i);
            }
        }
        for (int i = 0; i < list.size(); i++) {
            list.get(i).priority = i + 1;
        }
        saveKeys(ctx, list);
    }

    public static synchronized boolean moveKey(Context ctx, String id, int delta) {
        if (TextUtils.isEmpty(id) || delta == 0) return false;
        List<KeyEntry> list = loadKeysOrNull(ctx);
        if (list == null) return false;
        int idx = -1;
        for (int i = 0; i < list.size(); i++) {
            if (id.equals(list.get(i).id)) {
                idx = i;
                break;
            }
        }
        if (idx < 0) return false;
        int target = idx + delta;
        if (target < 0 || target >= list.size()) return false;
        Collections.swap(list, idx, target);
        for (int i = 0; i < list.size(); i++) {
            list.get(i).priority = i + 1;
        }
        saveKeys(ctx, list);
        return true;
    }

    public static int getRoutingMode(Context ctx) {
        SharedPreferences p = prefs(ctx);
        return p != null ? p.getInt(KEY_ROUTING_MODE, ROUTE_PRIORITY) : ROUTE_PRIORITY;
    }

    public static void setRoutingMode(Context ctx, int mode) {
        SharedPreferences p = prefs(ctx);
        if (p != null) {
            p.edit().putInt(KEY_ROUTING_MODE, mode).apply();
        }
    }

    public static int getEnabledCount(Context ctx) {
        int c = 0;
        for (KeyEntry e : loadKeys(ctx)) {
            if (e.enabled && (!TextUtils.isEmpty(e.apiKey) || isKeylessAllowed(e.providerId, e.baseUrl))) c++;
        }
        return c;
    }

    public static KeyEntry buildBuiltInCloudflareEntry(Context ctx) {
        return buildBuiltInCloudflareModel(ctx, "@cf/meta/llama-3.3-70b-instruct-fp8-fast", "Cloudflare Free AI");
    }

    public static synchronized String getAiGatewayUrl(Context ctx) {
        SharedPreferences p = prefs(ctx);
        String u = p != null ? p.getString(KEY_AI_GATEWAY_URL, DEFAULT_AI_GATEWAY_URL) : DEFAULT_AI_GATEWAY_URL;
        if (TextUtils.isEmpty(u)) return DEFAULT_AI_GATEWAY_URL;
        return u.trim().replaceAll("/+$", "");
    }

    public static synchronized boolean setAiGatewayUrlChecked(Context ctx, String url) {
        SharedPreferences p = prefs(ctx);
        if (p == null) return false;
        String clean = url != null ? url.trim().replaceAll("/+$", "") : "";
        if (clean.isEmpty()) {
            p.edit().putString(KEY_AI_GATEWAY_URL, DEFAULT_AI_GATEWAY_URL).apply();
            return true;
        }
        if (!AuraCloudBrowserEngine.isSafePublicUrl(clean) || AuraMcpClient.isBlockedSelfMcpUrl(clean)) {
            return false;
        }
        p.edit().putString(KEY_AI_GATEWAY_URL, clean).apply();
        return true;
    }

    public static synchronized void setAiGatewayUrl(Context ctx, String url) {
        setAiGatewayUrlChecked(ctx, url);
    }

    public static synchronized String getHubGatewayUrl(Context ctx) {
        SharedPreferences p = prefs(ctx);
        String u = p != null ? p.getString(KEY_HUB_GATEWAY_URL, DEFAULT_HUB_GATEWAY_URL) : DEFAULT_HUB_GATEWAY_URL;
        if (TextUtils.isEmpty(u)) return DEFAULT_HUB_GATEWAY_URL;
        return u.trim().replaceAll("/+$", "");
    }

    public static synchronized void setHubGatewayUrl(Context ctx, String url) {
        SharedPreferences p = prefs(ctx);
        if (p == null) return;
        String clean = url != null ? url.trim().replaceAll("/+$", "") : "";
        if (!TextUtils.isEmpty(clean)) {
            String low = clean.toLowerCase(Locale.US);
            if ((!low.startsWith("https://") && !low.startsWith("http://"))
                    || AuraMcpClient.isBlockedSelfMcpUrl(clean)) {
                return;
            }
        }
        p.edit().putString(KEY_HUB_GATEWAY_URL, TextUtils.isEmpty(clean) ? DEFAULT_HUB_GATEWAY_URL : clean).apply();
    }

    private static volatile String cachedGatewayToken = null;

    private static String[] fetchModelsHttpGet(String providerId, String startUrl, String apiKey) throws Exception {
        String curUrl = startUrl;
        String origOrigin = extractOrigin(startUrl);
        boolean sendAuth = !TextUtils.isEmpty(apiKey);
        for (int hop = 0; hop < 4; hop++) {
            if (AuraMcpClient.isBlockedSelfMcpUrl(curUrl)) {
                throw new Exception("Blocked internal port 8765 URL while fetching models");
            }
            HttpURLConnection conn = (HttpURLConnection) new URL(curUrl).openConnection();
            try {
                conn.setRequestMethod("GET");
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(12000);
                conn.setReadTimeout(20000);
                conn.setRequestProperty("Accept", "application/json");
                conn.setRequestProperty("User-Agent", "AuraGram/45.7");
                if (sendAuth && !TextUtils.isEmpty(apiKey)) {
                    conn.setRequestProperty("Authorization", "Bearer " + apiKey);
                }
                if ("openrouter".equals(providerId)) {
                    conn.setRequestProperty("HTTP-Referer", "https://github.com/cozgams/AuraGram");
                    conn.setRequestProperty("X-Title", "AuraGram AI");
                }
                int code = conn.getResponseCode();
                if ((code == 301 || code == 302 || code == 303 || code == 307 || code == 308) && hop < 3) {
                    String loc = conn.getHeaderField("Location");
                    if (TextUtils.isEmpty(loc)) return new String[]{String.valueOf(code), ""};
                    String nextUrl = new URL(new URL(curUrl), loc).toString();
                    if (!AuraCloudBrowserEngine.isSafePublicUrl(nextUrl)) {
                        throw new Exception("Blocked unsafe redirect while fetching models");
                    }
                    if (!origOrigin.equals(extractOrigin(nextUrl))) {
                        sendAuth = false;
                    }
                    curUrl = nextUrl;
                    continue;
                }
                String raw = readAllLimited(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream(), 3_500_000);
                return new String[]{String.valueOf(code), raw};
            } finally {
                conn.disconnect();
            }
        }
        throw new Exception("Too many redirects while fetching models");
    }

    private static String extractOrigin(String urlStr) {
        try {
            URL u = new URL(urlStr);
            int p = u.getPort();
            if (p < 0) p = u.getDefaultPort();
            return (u.getProtocol() != null ? u.getProtocol().toLowerCase(Locale.US) : "") + "://"
                    + (u.getHost() != null ? u.getHost().toLowerCase(Locale.US) : "") + ":" + p;
        } catch (Throwable e) {
            return "";
        }
    }

    public static synchronized String getOrCreateAiGatewayToken(Context ctx) {
        if (!TextUtils.isEmpty(cachedGatewayToken)) return cachedGatewayToken;
        SharedPreferences p = prefs(ctx);
        if (p == null) return "aura_ai_default_token";
        String tok = AuraSecretStore.readPrefSecret(p, KEY_AI_GATEWAY_TOKEN, AI_KEY_ALIAS);
        if (tok == null) return "";
        if (TextUtils.isEmpty(tok) || tok.trim().length() < 12) {
            byte[] buf = new byte[16];
            new SecureRandom().nextBytes(buf);
            StringBuilder sb = new StringBuilder("aura_ai_");
            for (byte b : buf) {
                sb.append(String.format(Locale.US, "%02x", b));
            }
            tok = sb.toString();
            AuraSecretStore.writePrefSecret(p, KEY_AI_GATEWAY_TOKEN, AI_KEY_ALIAS, tok);
        }
        cachedGatewayToken = tok.trim();
        return cachedGatewayToken;
    }

    public static synchronized void setAiGatewayToken(Context ctx, String token) {
        cachedGatewayToken = null;
        SharedPreferences p = prefs(ctx);
        if (p == null) return;
        String clean = token != null ? token.trim() : "";
        if (clean.isEmpty()) {
            p.edit().remove(KEY_AI_GATEWAY_TOKEN).apply();
        } else if (clean.length() >= 12) {
            AuraSecretStore.writePrefSecret(p, KEY_AI_GATEWAY_TOKEN, AI_KEY_ALIAS, clean);
            cachedGatewayToken = clean;
        }
    }

    public static synchronized void resetAllCooldowns(Context ctx) {
        List<KeyEntry> list = loadKeysOrNull(ctx);
        if (list == null) return;
        boolean changed = false;
        for (KeyEntry e : list) {
            if (e.cooldownUntilMs > 0L) {
                e.cooldownUntilMs = 0L;
                changed = true;
            }
        }
        if (changed) saveKeys(ctx, list);
    }

    public static KeyEntry buildBuiltInCloudflareModel(Context ctx, String model, String label) {
        KeyEntry e = new KeyEntry();
        e.id = "builtin_cloudflare_" + (model != null ? model.hashCode() : 0);
        e.label = !TextUtils.isEmpty(label) ? label : "Cloudflare Free AI";
        e.providerId = "cloudflare";
        e.apiKey = getOrCreateAiGatewayToken(ctx);
        e.baseUrl = getAiGatewayUrl(ctx) + "/v1/chat/completions";
        e.model = !TextUtils.isEmpty(model) ? model : "@cf/meta/llama-3.3-70b-instruct-fp8-fast";
        e.isGemini = false;
        e.enabled = true;
        e.priority = 999;
        return e;
    }

    public static String prettyModelName(String model) {
        if (TextUtils.isEmpty(model)) return "Aura AI";
        String m = model.trim();
        String lower = m.toLowerCase(Locale.US);
        if (lower.contains("llama-3.3-70b")) return "Llama 3.3 70B";
        if (lower.contains("llama-4-scout")) return "Llama 4 Scout";
        if (lower.contains("gpt-oss-120b")) return "GPT-OSS 120B";
        if (lower.contains("gpt-oss-20b")) return "GPT-OSS 20B";
        if (lower.contains("glm-4.7-flash")) return "GLM 4.7 Flash";
        if (lower.contains("gemma-4-26b")) return "Gemma 4 26B";
        if (lower.contains("qwen3.8-27b")) return "Qwen 3.8 27B";
        if (lower.contains("flux-2-klein")) return "Flux 2 Klein";
        if (lower.contains("gemini-2.5-flash")) return "Gemini 2.5 Flash";
        if (lower.contains("gemini-2.5-pro")) return "Gemini 2.5 Pro";
        if (lower.contains("qwen2.5-coder")) return "Qwen 2.5 Coder";
        if (lower.contains("qwen2.5-72b")) return "Qwen 2.5 72B";
        if (lower.contains("deepseek-r1-0528")) return "DeepSeek R1 671B";
        if (lower.contains("deepseek-r1")) return "DeepSeek R1";
        if (lower.contains("deepseek-chat")) return "DeepSeek Chat";
        if (lower.contains("gpt-4.1")) return "GPT-4.1";
        if (lower.contains("gpt-4o-mini")) return "GPT-4o Mini";
        if (lower.contains("gpt-4o")) return "GPT-4o";
        if (lower.contains("o3-mini")) return "o3-mini";
        if (lower.contains("mistral-small-3.1")) return "Mistral Small 3.1";
        if (lower.contains("mistral-small")) return "Mistral Small";
        int slash = m.lastIndexOf('/');
        if (slash >= 0 && slash < m.length() - 1) m = m.substring(slash + 1);
        int colon = m.indexOf(':');
        if (colon > 0) m = m.substring(0, colon);
        if (m.length() > 22) m = m.substring(0, 22);
        return m;
    }

    public static String getActiveSummary(Context ctx) {
        List<KeyEntry> keys = loadKeys(ctx);
        int enabled = 0;
        KeyEntry first = null;
        for (KeyEntry e : keys) {
            if (e.enabled && (!TextUtils.isEmpty(e.apiKey) || isKeylessAllowed(e.providerId, e.baseUrl))) {
                if (first == null || e.priority < first.priority) first = e;
                enabled++;
            }
        }
        if (enabled == 0) {
            return "Cloudflare · Llama 3.3";
        }
        String pretty = prettyModelName(first.model);
        if (enabled == 1) {
            return pretty + " · 1 key";
        }
        return pretty + " · " + enabled + " keys";
    }

    private static List<KeyEntry> buildCandidateOrder(Context ctx, int preferredTier) {
        List<KeyEntry> all = loadKeys(ctx);
        long now = System.currentTimeMillis();
        List<KeyEntry> readyPreferred = new ArrayList<>();
        List<KeyEntry> readyOther = new ArrayList<>();
        List<KeyEntry> cooling = new ArrayList<>();

        for (KeyEntry e : all) {
            if (!e.enabled || (TextUtils.isEmpty(e.apiKey) && !isKeylessAllowed(e.providerId, e.baseUrl))) continue;
            // OpenCode discovers its model from the live catalog; an empty
            // model is valid there but not for the fixed-model providers.
            if (TextUtils.isEmpty(e.model) && !"opencode".equals(e.providerId)) continue;
            boolean tierMatch = (preferredTier == TIER_ANY) || (e.tier == TIER_ANY) || (e.tier == preferredTier);
            if (e.cooldownUntilMs > now) {
                cooling.add(e);
            } else if (tierMatch) {
                readyPreferred.add(e);
            } else {
                readyOther.add(e);
            }
        }

        int mode = getRoutingMode(ctx);
        int rrShift = mode == ROUTE_ROUND_ROBIN ? Math.abs(RR_COUNTER.getAndIncrement()) : 0;
        sortCandidates(readyPreferred, mode, rrShift);
        sortCandidates(readyOther, mode, rrShift);
        Collections.sort(cooling, (a, b) -> Long.compare(a.cooldownUntilMs, b.cooldownUntilMs));

        List<KeyEntry> ordered = new ArrayList<>();
        Set<String> seenKeys = new HashSet<>();
        for (KeyEntry e : readyPreferred) {
            String sig = (e.baseUrl != null ? e.baseUrl.trim() : "") + "|" + (e.model != null ? e.model.trim() : "")
                    + "|" + (e.apiKey != null ? e.apiKey.trim() : "");
            if (seenKeys.add(sig)) ordered.add(e);
        }
        for (KeyEntry e : readyOther) {
            String sig = (e.baseUrl != null ? e.baseUrl.trim() : "") + "|" + (e.model != null ? e.model.trim() : "")
                    + "|" + (e.apiKey != null ? e.apiKey.trim() : "");
            if (seenKeys.add(sig)) ordered.add(e);
        }
        // Always include built-in free Cloudflare Workers AI (10,000 free neurons/day) BEFORE cooling user keys
        KeyEntry cfBuiltin = buildBuiltInCloudflareEntry(ctx);
        String cfSig = (cfBuiltin.baseUrl != null ? cfBuiltin.baseUrl.trim() : "") + "|" + (cfBuiltin.model != null ? cfBuiltin.model.trim() : "")
                + "|" + (cfBuiltin.apiKey != null ? cfBuiltin.apiKey.trim() : "");
        if (seenKeys.add(cfSig)) {
            ordered.add(cfBuiltin);
        }
        for (KeyEntry e : cooling) {
            String sig = (e.baseUrl != null ? e.baseUrl.trim() : "") + "|" + (e.model != null ? e.model.trim() : "")
                    + "|" + (e.apiKey != null ? e.apiKey.trim() : "");
            if (seenKeys.add(sig)) ordered.add(e);
        }
        return ordered;
    }

    private static void sortCandidates(List<KeyEntry> list, int mode, int rrShift) {
        if (list.size() <= 1) return;
        if (mode == ROUTE_FASTEST) {
            Collections.sort(list, (a, b) -> {
                long la = a.lastLatencyMs > 0 ? a.lastLatencyMs : 1200L;
                long lb = b.lastLatencyMs > 0 ? b.lastLatencyMs : 1200L;
                return Long.compare(la, lb);
            });
        } else if (mode == ROUTE_ROUND_ROBIN) {
            Collections.sort(list, (a, b) -> Integer.compare(a.priority, b.priority));
            int shift = Math.abs(rrShift) % list.size();
            if (shift > 0) {
                Collections.rotate(list, -shift);
            }
        } else {
            Collections.sort(list, (a, b) -> Integer.compare(a.priority, b.priority));
        }
    }

    private static boolean isCloudflareGatewayKey(Context ctx, KeyEntry e) {
        if (e == null || !"cloudflare".equals(e.providerId)) return false;
        if (e.id != null && e.id.startsWith("builtin_cloudflare_")) return true;
        String gw = getAiGatewayUrl(ctx);
        return !TextUtils.isEmpty(gw) && e.baseUrl != null && e.baseUrl.startsWith(gw);
    }

    private static boolean isVisionCapable(Context ctx, KeyEntry e) {
        if (e == null) return false;
        if (e.isGemini || "gemini".equals(e.providerId)) return true;
        if ("opencode".equals(e.providerId)) return false;
        String m = e.model != null ? e.model.toLowerCase(Locale.US) : "";
        return m.matches(".*(gemini|gemma-4|gemma-3|qwen3\\.8|qwen.*vl|vision|gpt-4o|gpt-4\\.1|gpt-5|o3|o4-|claude-(?:3|4|sonnet-4|opus-4|haiku-4)|glm-4v|internvl|llava|pixtral|mistral-small-3\\.1|llama-4|omni).*");
    }

    private static long cooldownForHttpCode(int httpCode) {
        if (httpCode == 0) return 0L;
        long now = System.currentTimeMillis();
        if (httpCode == 429) return now + 65_000L;
        if (httpCode == 401 || httpCode == 402 || httpCode == 403) return now + 300_000L;
        if (httpCode >= 500) return now + 30_000L;
        return now + 15_000L;
    }

    /**
     * Sends a completion request through the multi-key failover router.
     * Automatically retries on the next key/provider when encountering HTTP 429/401/5xx/network errors.
     */
    public static CompletionResult complete(Context ctx, List<ChatMsg> messages, int preferredTier, boolean stream, StreamListener streamListener, AtomicBoolean cancelled) {
        List<KeyEntry> candidates = buildCandidateOrder(ctx, preferredTier);
        if (candidates.isEmpty()) {
            return new CompletionResult(false, "", "No active API keys configured. Open AI Settings -> API Keys & Router to add a free Gemini, Groq, or OpenRouter key.", "", "", 0, 0);
        }
        boolean hasImage = false;
        if (messages != null) {
            for (ChatMsg m : messages) {
                if (m != null && !TextUtils.isEmpty(m.imageBase64)) {
                    hasImage = true;
                    break;
                }
            }
        }
        if (hasImage && candidates.size() > 1) {
            List<KeyEntry> visionFirst = new ArrayList<>();
            List<KeyEntry> textOnly = new ArrayList<>();
            for (KeyEntry k : candidates) {
                if (isVisionCapable(ctx, k) || isCloudflareGatewayKey(ctx, k)) visionFirst.add(k);
                else textOnly.add(k);
            }
            visionFirst.addAll(textOnly);
            candidates = visionFirst;
        }

        StringBuilder errorTrail = new StringBuilder();
        java.util.HashSet<String> seenExec = new java.util.HashSet<>();
        for (KeyEntry key : candidates) {
            if (cancelled != null && cancelled.get()) {
                return new CompletionResult(false, "", "Cancelled by user.", key.displayName(), key.model, 0, 0);
            }
            if (hasImage && "opencode".equalsIgnoreCase(key.providerId) && !isVisionCapable(ctx, key)) {
                continue;
            }
            KeyEntry execKey = (hasImage && isCloudflareGatewayKey(ctx, key) && !isVisionCapable(ctx, key))
                    ? buildBuiltInCloudflareModel(ctx, BUILTIN_CF_VISION_MODEL, "Cloudflare Vision (Gemma 4)")
                    : key;
            String execSig = (execKey.baseUrl != null ? execKey.baseUrl : "") + "|"
                    + (execKey.model != null ? execKey.model : "") + "|"
                    + (execKey.apiKey != null ? execKey.apiKey : "");
            if (!seenExec.add(execSig)) continue;
            long t0 = System.currentTimeMillis();
            CallOutcome out = executeSingleKey(execKey, messages, stream, streamListener, cancelled);
            long elapsed = Math.max(1L, System.currentTimeMillis() - t0);

            if (cancelled != null && cancelled.get()) {
                return new CompletionResult(false, "", "Cancelled by user.", execKey.displayName(), execKey.model, elapsed, 0);
            }

            String actualModel = !TextUtils.isEmpty(out.usedModel) ? out.usedModel : execKey.model;
            if (out.ok) {
                if (execKey.id == null || !execKey.id.startsWith("builtin_cloudflare_")) {
                    updateKeyHealth(ctx, execKey.id, elapsed, "OK · " + elapsed + " ms", 0L, true);
                    updateKeyModel(ctx, execKey.id, actualModel);
                }
                int estTokens = Math.max(1, out.text.length() / 4);
                return new CompletionResult(true, out.text, "", execKey.displayName(), actualModel, elapsed, estTokens);
            } else {
                long nowErr = System.currentTimeMillis();
                long cooldown;
                if (out.httpCode == 429 && out.retryAfterMs > 0L) {
                    cooldown = nowErr + out.retryAfterMs;
                } else if (out.httpCode == 0 && candidates.size() > 1) {
                    cooldown = nowErr + 30_000L;
                } else {
                    cooldown = cooldownForHttpCode(out.httpCode);
                }
                String statusTag;
                if (out.httpCode == 429) {
                    long secWait = out.retryAfterMs > 0L ? (out.retryAfterMs / 1000L) : 65L;
                    statusTag = "429 Rate Limit (cooldown " + secWait + "s)";
                } else if (out.httpCode == 401 || out.httpCode == 403) {
                    statusTag = "HTTP " + out.httpCode + " Auth Error";
                } else if (out.httpCode >= 500) {
                    statusTag = "HTTP " + out.httpCode + " Server Busy";
                } else {
                    statusTag = out.shortError;
                }
                if (execKey.id == null || !execKey.id.startsWith("builtin_cloudflare_")) {
                    boolean visionReject = hasImage && out.httpCode == 400
                            && (!isVisionCapable(ctx, execKey) || (out.shortError != null && out.shortError.toLowerCase(Locale.US).matches(".*(image|vision|multimodal|unsupported).*")));
                    if (!visionReject) {
                        updateKeyHealth(ctx, execKey.id, 0L, statusTag, cooldown, false);
                    }
                }
                if (errorTrail.length() > 0) errorTrail.append(" | ");
                errorTrail.append(key.displayName()).append(": ").append(out.shortError);
            }
        }
        return new CompletionResult(false, "", "All routed keys failed (" + errorTrail + ")", "", "", 0, 0);
    }

    public static CompletionResult callSpecificKey(Context ctx, KeyEntry key, List<ChatMsg> messages) {
        return callSpecificKey(ctx, key, messages, null);
    }

    /**
     * Calls one specific KeyEntry directly (used by AuraAiTeam to run distinct specialist models in parallel).
     */
    public static CompletionResult callSpecificKey(Context ctx, KeyEntry key, List<ChatMsg> messages, AtomicBoolean cancelled) {
        if (key == null) {
            return complete(ctx, messages, TIER_ANY, false, null, cancelled);
        }
        if (cancelled != null && cancelled.get()) {
            return new CompletionResult(false, "", "Cancelled by user.", key.displayName(), key.model, 0, 0);
        }
        long t0 = System.currentTimeMillis();
        CallOutcome out = executeSingleKey(key, messages, false, null, cancelled);
        long elapsed = Math.max(1L, System.currentTimeMillis() - t0);
        if (cancelled != null && cancelled.get()) {
            return new CompletionResult(false, "", "Cancelled by user.", key.displayName(), key.model, elapsed, 0);
        }
        String actualModel = !TextUtils.isEmpty(out.usedModel) ? out.usedModel : key.model;
        if (out.ok) {
            if (key.id != null && !key.id.startsWith("builtin_cloudflare_")) {
                updateKeyHealth(ctx, key.id, elapsed, "OK · " + elapsed + " ms", 0L, true);
                updateKeyModel(ctx, key.id, actualModel);
            }
            return new CompletionResult(true, out.text, "", key.displayName(), actualModel, elapsed, Math.max(1, out.text.length() / 4));
        }
        if (key.id != null && !key.id.startsWith("builtin_cloudflare_")) {
            long cooldown = cooldownForHttpCode(out.httpCode);
            updateKeyHealth(ctx, key.id, 0L, out.shortError, cooldown, false);
        }
        return new CompletionResult(false, "", out.shortError, key.displayName(), actualModel, elapsed, 0);
    }

    /**
     * Routes image generation across real flagship AI providers using any configured user API key first:
     *   1) Enabled user keys (Google Gemini Nano Banana 2.1 / 3.1 / 2.5 Flash Image, OpenRouter,
     *      HuggingFace FLUX.1-dev, OpenAI / Together / SiliconFlow / Nebius / Custom, keyed Pollinations)
     *   2) Cloudflare Flux 2 Klein 4B ($0 zero-key upgraded default)
     *   3) Cloudflare Flux 1 Schnell ($0 fallback)
     *   4) Pollinations Flux ($0 fallback)
     *
     * Returns String[]{relPathOrError, engineUsed}.
     */
    public static String[] generateFreeImageWithFallback(Context ctx, String prompt, String provider) {
        return generateImageWithRouting(ctx, prompt, provider, "", "auto");
    }

    public static String[] generateImageWithRouting(Context ctx, String prompt, String provider, String aspectRatio, String format) {
        return generateImageWithRouting(ctx, prompt, provider, aspectRatio, format, null);
    }

    public static String[] generateImageWithRouting(Context ctx, String prompt, String provider, String aspectRatio, String format, AtomicBoolean cancelled) {
        if (cancelled != null && cancelled.get()) return new String[]{"ERROR: Cancelled by user.", ""};
        String cleanPrompt = prompt != null ? prompt.trim() : "";
        if (TextUtils.isEmpty(cleanPrompt)) return new String[]{"ERROR: Prompt is required.", ""};
        String mode = provider != null ? provider.trim().toLowerCase(Locale.US) : "auto";
        String ar = aspectRatio != null ? aspectRatio.trim() : "";
        String fmt = format != null ? format.trim().toLowerCase(Locale.US) : "auto";

        if ("gemini".equals(mode) || "nano_banana".equals(mode) || "nano-banana".equals(mode)
                || "nano-banana-2.1".equals(mode) || "gemini-image".equals(mode) || "imagen".equals(mode)) {
            KeyEntry k = findImageKey(ctx, "gemini");
            if (k == null) return new String[]{"ERROR: No enabled Google Gemini API key configured in Aura AI Keys.", ""};
            return generateGeminiImage(ctx, k, cleanPrompt, ar, fmt, cancelled);
        }
        if ("openrouter".equals(mode)) {
            KeyEntry k = findImageKey(ctx, "openrouter");
            if (k == null) return new String[]{"ERROR: No enabled OpenRouter API key configured in Aura AI Keys.", ""};
            return generateOpenRouterImage(ctx, k, cleanPrompt, ar, fmt, cancelled);
        }
        if ("huggingface".equals(mode) || "hf".equals(mode)) {
            KeyEntry k = findImageKey(ctx, "huggingface");
            if (k == null) return new String[]{"ERROR: No enabled HuggingFace API key configured in Aura AI Keys.", ""};
            return generateHuggingFaceImage(ctx, k, cleanPrompt, fmt, cancelled);
        }
        if ("fireworks".equals(mode)) {
            KeyEntry k = findImageKey(ctx, "fireworks");
            if (k == null) return new String[]{"ERROR: No enabled Fireworks AI API key configured in Aura AI Keys.", ""};
            return generateFireworksImage(ctx, k, cleanPrompt, ar, fmt, cancelled);
        }
        if ("openai".equals(mode) || "custom".equals(mode) || "together".equals(mode)
                || "siliconflow".equals(mode) || "nebius".equals(mode)) {
            String targetPid = "openai".equals(mode) ? "custom" : mode;
            KeyEntry k = findImageKey(ctx, targetPid);
            if (k == null && "openai".equals(mode)) k = findOpenAiKeyInAnyCustom(ctx);
            if (k == null) {
                String label = "openai".equals(mode) ? "OpenAI / Custom" : mode;
                return new String[]{"ERROR: No enabled " + label + " API key configured in Aura AI Keys.", ""};
            }
            return generateOpenAiCompatImage(ctx, k, cleanPrompt, ar, fmt, cancelled);
        }
        if ("pollinations".equals(mode)) {
            KeyEntry pk = findImageKey(ctx, "pollinations");
            String pRes = generatePollinationsImage(ctx, cleanPrompt, pk != null ? pk.apiKey : null, ar, fmt, cancelled);
            return new String[]{pRes, pk != null ? "Pollinations Flux (API Key)" : "Pollinations Flux"};
        }
        if ("flux2".equals(mode) || "flux-2".equals(mode)) {
            String f2Res = generateCloudflareImage(ctx, cleanPrompt, "@cf/black-forest-labs/flux-2-klein-4b", fmt, cancelled);
            return new String[]{f2Res, f2Res.startsWith("ERROR:") ? "" : "Cloudflare Flux 2 Klein 4B"};
        }
        if ("flux1".equals(mode) || "flux-1".equals(mode) || "schnell".equals(mode)) {
            String f1Res = generateCloudflareImage(ctx, cleanPrompt, "@cf/black-forest-labs/flux-1-schnell", fmt, cancelled);
            return new String[]{f1Res, f1Res.startsWith("ERROR:") ? "" : "Cloudflare Flux 1 Schnell"};
        }
        if ("cloudflare".equals(mode) || "flux".equals(mode)) {
            String f2Res = generateCloudflareImage(ctx, cleanPrompt, "@cf/black-forest-labs/flux-2-klein-4b", fmt, cancelled);
            if (!f2Res.startsWith("ERROR:")) {
                return new String[]{f2Res, "Cloudflare Flux 2 Klein 4B"};
            }
            if (cancelled != null && cancelled.get()) return new String[]{"ERROR: Cancelled by user.", ""};
            String f1Res = generateCloudflareImage(ctx, cleanPrompt, "@cf/black-forest-labs/flux-1-schnell", fmt, cancelled);
            if (!f1Res.startsWith("ERROR:")) {
                return new String[]{f1Res, "Cloudflare Flux 1 Schnell"};
            }
            return new String[]{f2Res + " | Fallback: " + f1Res, ""};
        }

        // AUTO routing: 1) User's own flagship API keys in priority order
        StringBuilder errs = new StringBuilder();
        long now = System.currentTimeMillis();
        for (KeyEntry e : loadKeys(ctx)) {
            if (cancelled != null && cancelled.get()) return new String[]{"ERROR: Cancelled by user.", ""};
            if (e == null || !e.enabled || TextUtils.isEmpty(e.apiKey) || e.cooldownUntilMs > now) continue;
            String pid = e.providerId != null ? e.providerId.trim().toLowerCase(Locale.US) : "";
            String[] attempt = null;
            if (e.isGemini || "gemini".equals(pid)) {
                attempt = generateGeminiImage(ctx, e, cleanPrompt, ar, fmt, cancelled);
            } else if ("openrouter".equals(pid)) {
                attempt = generateOpenRouterImage(ctx, e, cleanPrompt, ar, fmt, cancelled);
            } else if ("huggingface".equals(pid)) {
                attempt = generateHuggingFaceImage(ctx, e, cleanPrompt, fmt, cancelled);
            } else if ("fireworks".equals(pid)) {
                attempt = generateFireworksImage(ctx, e, cleanPrompt, ar, fmt, cancelled);
            } else if ("together".equals(pid) || "siliconflow".equals(pid) || "nebius".equals(pid) || "custom".equals(pid)) {
                if ("custom".equals(pid) && !isLikelyImageCapableCustomKey(e)) continue;
                attempt = generateOpenAiCompatImage(ctx, e, cleanPrompt, ar, fmt, cancelled);
            } else if ("pollinations".equals(pid)) {
                String pr = generatePollinationsImage(ctx, cleanPrompt, e.apiKey, ar, fmt, cancelled);
                attempt = new String[]{pr, "Pollinations Flux (API Key)"};
            }
            if (attempt != null) {
                if (!attempt[0].startsWith("ERROR:")) return attempt;
                if (errs.length() > 0) errs.append(" | ");
                errs.append(attempt[0]);
            }
        }

        if (cancelled != null && cancelled.get()) return new String[]{"ERROR: Cancelled by user.", ""};
        // 2) Upgraded $0 zero-key default: Cloudflare Flux 2 Klein 4B
        String f2Res = generateCloudflareImage(ctx, cleanPrompt, "@cf/black-forest-labs/flux-2-klein-4b", fmt, cancelled);
        if (!f2Res.startsWith("ERROR:")) {
            return new String[]{f2Res, "Cloudflare Flux 2 Klein 4B"};
        }
        if (cancelled != null && cancelled.get()) return new String[]{"ERROR: Cancelled by user.", ""};
        // 3) $0 fallback: Cloudflare Flux 1 Schnell
        String f1Res = generateCloudflareImage(ctx, cleanPrompt, "@cf/black-forest-labs/flux-1-schnell", fmt, cancelled);
        if (!f1Res.startsWith("ERROR:")) {
            return new String[]{f1Res, "Cloudflare Flux 1 Schnell"};
        }
        if (cancelled != null && cancelled.get()) return new String[]{"ERROR: Cancelled by user.", ""};
        // 4) $0 fallback: Pollinations Flux
        String pRes = generatePollinationsImage(ctx, cleanPrompt, null, ar, fmt, cancelled);
        if (!pRes.startsWith("ERROR:")) {
            return new String[]{pRes, "Pollinations Flux"};
        }
        String allErr = f2Res + " | " + f1Res + " | " + pRes;
        if (errs.length() > 0) allErr = errs + " | " + allErr;
        return new String[]{allErr, ""};
    }

    private static boolean isLikelyImageCapableCustomKey(KeyEntry e) {
        if (e == null || TextUtils.isEmpty(e.baseUrl)) return false;
        String l = e.baseUrl.toLowerCase(Locale.US);
        if (AuraMcpClient.isBlockedSelfMcpUrl(e.baseUrl)) return false;
        return l.contains("api.openai.com") || l.contains("/images/generations")
                || l.contains("together") || l.contains("siliconflow") || l.contains("nebius");
    }

    private static KeyEntry findImageKey(Context ctx, String providerId) {
        long now = System.currentTimeMillis();
        KeyEntry coolingFallback = null;
        for (KeyEntry e : loadKeys(ctx)) {
            if (e == null || !e.enabled || TextUtils.isEmpty(e.apiKey)) continue;
            boolean match = ("gemini".equalsIgnoreCase(providerId) && e.isGemini)
                    || providerId.equalsIgnoreCase(e.providerId);
            if (!match) continue;
            if (e.cooldownUntilMs <= now) return e;
            if (coolingFallback == null) coolingFallback = e;
        }
        return coolingFallback;
    }

    private static KeyEntry findOpenAiKeyInAnyCustom(Context ctx) {
        for (KeyEntry e : loadKeys(ctx)) {
            if (e != null && e.enabled && !TextUtils.isEmpty(e.apiKey) && e.baseUrl != null
                    && e.baseUrl.toLowerCase(Locale.US).contains("api.openai.com")) {
                return e;
            }
        }
        return null;
    }

    private static int[] dimensionsForAspect(String ar) {
        if ("16:9".equals(ar)) return new int[]{1280, 720};
        if ("9:16".equals(ar)) return new int[]{720, 1280};
        if ("4:3".equals(ar)) return new int[]{1024, 768};
        if ("3:4".equals(ar)) return new int[]{768, 1024};
        return new int[]{1024, 1024};
    }

    private static String openAiSizeForAspect(String ar, boolean isOpenAiOfficial) {
        if ("16:9".equals(ar)) return isOpenAiOfficial ? "1536x1024" : "1024x576";
        if ("9:16".equals(ar)) return isOpenAiOfficial ? "1024x1536" : "576x1024";
        return "1024x1024";
    }

    private static String deriveImagesUrl(String baseUrl) {
        if (TextUtils.isEmpty(baseUrl)) return "";
        String trimmed = baseUrl.trim();
        int qIdx = trimmed.indexOf('?');
        String base = (qIdx >= 0 ? trimmed.substring(0, qIdx) : trimmed).replaceAll("/+$", "");
        if (base.endsWith("/images/generations")) return base;
        if (base.endsWith("/chat/completions")) {
            return base.substring(0, base.length() - "/chat/completions".length()) + "/images/generations";
        }
        if (base.endsWith("/completions")) {
            return base.substring(0, base.length() - "/completions".length()) + "/images/generations";
        }
        if (base.endsWith("/v1")) return base + "/images/generations";
        try {
            String path = new URL(base).getPath();
            if (TextUtils.isEmpty(path) || "/".equals(path)) return base + "/v1/images/generations";
        } catch (Throwable ignore) {
        }
        return base + "/images/generations";
    }

    private static String[] generateGeminiImage(Context ctx, KeyEntry key, String prompt, String aspectRatio, String format, AtomicBoolean cancelled) {
        if (cancelled != null && cancelled.get()) return new String[]{"ERROR: Cancelled by user.", ""};
        String base = TextUtils.isEmpty(key.baseUrl) ? "https://generativelanguage.googleapis.com/v1beta" : key.baseUrl.replaceAll("/+$", "");
        String apiKey = key.apiKey != null ? key.apiKey.trim() : "";
        if (TextUtils.isEmpty(apiKey) || AuraMcpClient.isBlockedSelfMcpUrl(base)) {
            return new String[]{"ERROR: Invalid Google Gemini key or endpoint.", ""};
        }
        String lastErr = "Gemini image request failed";
        // Attempt 1: Modern Gemini Interactions API (Nano Banana 2.1)
        HttpURLConnection conn = null;
        ScheduledFuture<?> cw = null;
        try {
            String urlStr = base + "/interactions";
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            cw = watchCancel(conn, cancelled);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(60000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("x-goog-api-key", apiKey);
            conn.setRequestProperty("Api-Revision", "2026-05-20");
            conn.setRequestProperty("User-Agent", "AuraGram/45.7");

            JSONObject fmtObj = new JSONObject();
            fmtObj.put("type", "image");
            fmtObj.put("mime_type", ("jpg".equals(format) || "jpeg".equals(format)) ? "image/jpeg" : "image/png");
            if (!TextUtils.isEmpty(aspectRatio) && aspectRatio.matches("^\\d+:\\d+$")) {
                fmtObj.put("aspect_ratio", aspectRatio);
            }
            JSONObject body = new JSONObject();
            body.put("model", "gemini-nano-banana-2.1");
            body.put("input", new JSONArray().put(new JSONObject().put("type", "text").put("text", prompt)));
            body.put("response_format", fmtObj);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = conn.getResponseCode();
            String raw = readAllLimited(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream(), 8_000_000);
            if (cancelled != null && cancelled.get()) return new String[]{"ERROR: Cancelled by user.", ""};
            if (code >= 200 && code < 300) {
                String b64 = extractGeminiInteractionImageB64(new JSONObject(raw));
                if (!TextUtils.isEmpty(b64)) {
                    byte[] bytes = Base64.decode(b64, Base64.DEFAULT);
                    String rel = saveImageBytesFormatted(ctx, bytes, prompt, format);
                    return new String[]{rel, "Google Gemini (gemini-nano-banana-2.1)"};
                }
                lastErr = "Gemini Nano Banana returned empty image";
            } else {
                lastErr = extractShortError(code, raw);
                if (code == 401 || code == 403) {
                    return new String[]{"ERROR: " + lastErr, ""};
                }
            }
        } catch (Throwable e) {
            if (cancelled != null && cancelled.get()) return new String[]{"ERROR: Cancelled by user.", ""};
            lastErr = AuraUiHelper.friendlyNetworkError(e, "Gemini Nano Banana failed");
        } finally {
            if (cw != null) cw.cancel(false);
            if (conn != null) conn.disconnect();
        }

        // Attempt 2 & 3: Classic generateContent fallback (gemini-3.1-flash-image -> gemini-2.5-flash-image)
        String[] models = new String[]{"gemini-3.1-flash-image", "gemini-2.5-flash-image"};
        for (String model : models) {
            if (cancelled != null && cancelled.get()) return new String[]{"ERROR: Cancelled by user.", ""};
            HttpURLConnection c2 = null;
            ScheduledFuture<?> cw2 = null;
            try {
                String urlStr = base + "/models/" + model + ":generateContent";
                c2 = (HttpURLConnection) new URL(urlStr).openConnection();
                cw2 = watchCancel(c2, cancelled);
                c2.setInstanceFollowRedirects(false);
                c2.setRequestMethod("POST");
                c2.setConnectTimeout(15000);
                c2.setReadTimeout(60000);
                c2.setDoOutput(true);
                c2.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                c2.setRequestProperty("x-goog-api-key", apiKey);
                c2.setRequestProperty("User-Agent", "AuraGram/45.7");

                JSONObject body = new JSONObject();
                body.put("contents", new JSONArray().put(
                        new JSONObject().put("parts", new JSONArray().put(new JSONObject().put("text", prompt)))));
                JSONObject genCfg = new JSONObject();
                genCfg.put("responseModalities", new JSONArray().put("IMAGE").put("TEXT"));
                if (!TextUtils.isEmpty(aspectRatio) && aspectRatio.matches("^\\d+:\\d+$")) {
                    genCfg.put("imageConfig", new JSONObject().put("aspectRatio", aspectRatio));
                }
                body.put("generationConfig", genCfg);
                try (OutputStream os = c2.getOutputStream()) {
                    os.write(body.toString().getBytes(StandardCharsets.UTF_8));
                }
                int code = c2.getResponseCode();
                String raw = readAllLimited(code >= 200 && code < 300 ? c2.getInputStream() : c2.getErrorStream(), 8_000_000);
                if (cancelled != null && cancelled.get()) return new String[]{"ERROR: Cancelled by user.", ""};
                if (code >= 200 && code < 300) {
                    String b64 = extractGeminiGenerateContentImageB64(new JSONObject(raw));
                    if (!TextUtils.isEmpty(b64)) {
                        byte[] bytes = Base64.decode(b64, Base64.DEFAULT);
                        String rel = saveImageBytesFormatted(ctx, bytes, prompt, format);
                        return new String[]{rel, "Google Gemini (" + model + ")"};
                    }
                    lastErr = "Gemini " + model + " returned empty image";
                } else {
                    lastErr = extractShortError(code, raw);
                    if (code == 401 || code == 403) break;
                }
            } catch (Throwable e) {
                if (cancelled != null && cancelled.get()) return new String[]{"ERROR: Cancelled by user.", ""};
                lastErr = AuraUiHelper.friendlyNetworkError(e, "Gemini " + model + " failed");
            } finally {
                if (cw2 != null) cw2.cancel(false);
                if (c2 != null) c2.disconnect();
            }
        }
        return new String[]{"ERROR: " + lastErr, ""};
    }

    private static String extractGeminiInteractionImageB64(JSONObject root) {
        if (root == null) return "";
        JSONArray steps = root.optJSONArray("steps");
        if (steps != null) {
            for (int i = steps.length() - 1; i >= 0; i--) {
                JSONObject st = steps.optJSONObject(i);
                if (st == null) continue;
                JSONArray content = st.optJSONArray("content");
                if (content != null) {
                    for (int j = content.length() - 1; j >= 0; j--) {
                        JSONObject item = content.optJSONObject(j);
                        if (item != null && "image".equalsIgnoreCase(optJsonStr(item, "type", ""))) {
                            String d = optJsonStr(item, "data", "");
                            if (!TextUtils.isEmpty(d)) return d;
                        }
                    }
                }
            }
        }
        JSONArray outputs = root.optJSONArray("outputs");
        if (outputs != null) {
            for (int i = outputs.length() - 1; i >= 0; i--) {
                JSONObject item = outputs.optJSONObject(i);
                if (item != null && "image".equalsIgnoreCase(optJsonStr(item, "type", ""))) {
                    String d = optJsonStr(item, "data", "");
                    if (!TextUtils.isEmpty(d)) return d;
                }
            }
        }
        return "";
    }

    private static String extractGeminiGenerateContentImageB64(JSONObject root) {
        if (root == null) return "";
        JSONArray cands = root.optJSONArray("candidates");
        if (cands == null || cands.length() == 0) return "";
        JSONObject content = cands.optJSONObject(0) != null ? cands.optJSONObject(0).optJSONObject("content") : null;
        JSONArray parts = content != null ? content.optJSONArray("parts") : null;
        if (parts == null) return "";
        for (int i = 0; i < parts.length(); i++) {
            JSONObject p = parts.optJSONObject(i);
            if (p == null) continue;
            JSONObject inline = p.optJSONObject("inlineData");
            if (inline == null) inline = p.optJSONObject("inline_data");
            if (inline != null) {
                String d = optJsonStr(inline, "data", "");
                if (!TextUtils.isEmpty(d)) return d;
            }
        }
        return "";
    }

    private static String[] generateOpenRouterImage(Context ctx, KeyEntry key, String prompt, String aspectRatio, String format, AtomicBoolean cancelled) {
        if (cancelled != null && cancelled.get()) return new String[]{"ERROR: Cancelled by user.", ""};
        HttpURLConnection conn = null;
        ScheduledFuture<?> cw = null;
        try {
            String apiKey = key.apiKey != null ? key.apiKey.trim() : "";
            conn = (HttpURLConnection) new URL("https://openrouter.ai/api/v1/chat/completions").openConnection();
            cw = watchCancel(conn, cancelled);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(60000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Authorization", "Bearer " + apiKey);
            conn.setRequestProperty("HTTP-Referer", "https://github.com/cozgams/AuraGram");
            conn.setRequestProperty("X-Title", "AuraGram AI");
            conn.setRequestProperty("User-Agent", "AuraGram/45.7");

            JSONObject body = new JSONObject();
            body.put("model", "google/gemini-2.5-flash-image");
            body.put("modalities", new JSONArray().put("image").put("text"));
            if (!TextUtils.isEmpty(aspectRatio) && aspectRatio.matches("^\\d+:\\d+$")) {
                body.put("image_config", new JSONObject().put("aspect_ratio", aspectRatio));
            }
            body.put("messages", new JSONArray().put(
                    new JSONObject().put("role", "user").put("content", prompt)));
            try (OutputStream os = conn.getOutputStream()) {
                os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = conn.getResponseCode();
            String raw = readAllLimited(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream(), 8_000_000);
            if (code < 200 || code >= 300) {
                return new String[]{"ERROR: OpenRouter " + extractShortError(code, raw), ""};
            }
            JSONObject root = new JSONObject(raw);
            JSONArray choices = root.optJSONArray("choices");
            JSONObject msg = (choices != null && choices.length() > 0 && choices.optJSONObject(0) != null)
                    ? choices.optJSONObject(0).optJSONObject("message") : null;
            JSONArray images = msg != null ? msg.optJSONArray("images") : null;
            String dataUrl = "";
            if (images != null && images.length() > 0) {
                JSONObject first = images.optJSONObject(0);
                JSONObject iu = first != null ? first.optJSONObject("image_url") : null;
                dataUrl = optJsonStr(iu, "url", "");
            }
            if (TextUtils.isEmpty(dataUrl) && msg != null) {
                JSONArray contentArr = msg.optJSONArray("content");
                if (contentArr != null) {
                    for (int i = 0; i < contentArr.length(); i++) {
                        JSONObject item = contentArr.optJSONObject(i);
                        if (item != null && "image_url".equalsIgnoreCase(optJsonStr(item, "type", ""))) {
                            JSONObject iu = item.optJSONObject("image_url");
                            dataUrl = optJsonStr(iu, "url", "");
                            if (!TextUtils.isEmpty(dataUrl)) break;
                        }
                    }
                }
            }
            if (TextUtils.isEmpty(dataUrl)) {
                return new String[]{"ERROR: OpenRouter returned no image payload.", ""};
            }
            byte[] bytes;
            if (dataUrl.startsWith("data:") && dataUrl.contains("base64,")) {
                String b64 = dataUrl.substring(dataUrl.indexOf("base64,") + 7).trim();
                bytes = Base64.decode(b64, Base64.DEFAULT);
            } else {
                String dl = downloadImageUrlSafe(ctx, dataUrl, null, prompt, format, "OpenRouter", cancelled);
                if (dl.startsWith("ERROR:")) return new String[]{dl, ""};
                return new String[]{dl, "OpenRouter (gemini-2.5-flash-image)"};
            }
            String rel = saveImageBytesFormatted(ctx, bytes, prompt, format);
            return new String[]{rel, "OpenRouter (gemini-2.5-flash-image)"};
        } catch (Throwable e) {
            if (cancelled != null && cancelled.get()) return new String[]{"ERROR: Cancelled by user.", ""};
            return new String[]{"ERROR: " + AuraUiHelper.friendlyNetworkError(e, "OpenRouter image failed"), ""};
        } finally {
            if (cw != null) cw.cancel(false);
            if (conn != null) conn.disconnect();
        }
    }

    private static String[] generateHuggingFaceImage(Context ctx, KeyEntry key, String prompt, String format, AtomicBoolean cancelled) {
        String apiKey = key.apiKey != null ? key.apiKey.trim() : "";
        String[] models = new String[]{"black-forest-labs/FLUX.1-dev", "black-forest-labs/FLUX.1-schnell"};
        String lastErr = "HuggingFace image failed";
        for (String model : models) {
            if (cancelled != null && cancelled.get()) return new String[]{"ERROR: Cancelled by user.", ""};
            HttpURLConnection conn = null;
            ScheduledFuture<?> cw = null;
            try {
                String urlStr = "https://router.huggingface.co/hf-inference/models/" + model;
                conn = (HttpURLConnection) new URL(urlStr).openConnection();
                cw = watchCancel(conn, cancelled);
                conn.setInstanceFollowRedirects(false);
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(60000);
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                conn.setRequestProperty("Authorization", "Bearer " + apiKey);
                conn.setRequestProperty("User-Agent", "AuraGram/45.7");

                JSONObject body = new JSONObject();
                body.put("inputs", prompt);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(body.toString().getBytes(StandardCharsets.UTF_8));
                }
                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) {
                    String errRaw = readAllLimited(conn.getErrorStream(), 4096);
                    lastErr = "HuggingFace " + extractShortError(code, errRaw);
                    if (code == 401 || code == 403) break;
                    continue;
                }
                byte[] bytes = readBytesLimited(conn.getInputStream(), 8_000_000);
                if (cancelled != null && cancelled.get()) return new String[]{"ERROR: Cancelled by user.", ""};
                if (bytes.length >= 8_000_000) {
                    lastErr = "HuggingFace image exceeded 8 MB limit.";
                    continue;
                }
                String rel = saveImageBytesFormatted(ctx, bytes, prompt, format);
                return new String[]{rel, "HuggingFace (" + model + ")"};
            } catch (Throwable e) {
                if (cancelled != null && cancelled.get()) return new String[]{"ERROR: Cancelled by user.", ""};
                lastErr = AuraUiHelper.friendlyNetworkError(e, "HuggingFace image failed");
            } finally {
                if (cw != null) cw.cancel(false);
                if (conn != null) conn.disconnect();
            }
        }
        return new String[]{"ERROR: " + lastErr, ""};
    }

    private static String[] generateFireworksImage(Context ctx, KeyEntry key, String prompt, String aspectRatio, String format, AtomicBoolean cancelled) {
        if (cancelled != null && cancelled.get()) return new String[]{"ERROR: Cancelled by user.", ""};
        HttpURLConnection conn = null;
        ScheduledFuture<?> cw = null;
        try {
            String apiKey = key.apiKey != null ? key.apiKey.trim() : "";
            String urlStr = "https://api.fireworks.ai/inference/v1/workflows/accounts/fireworks/models/flux-1-schnell-fp8/text_to_image";
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            cw = watchCancel(conn, cancelled);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(60000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Accept", "image/jpeg");
            conn.setRequestProperty("Authorization", "Bearer " + apiKey);
            conn.setRequestProperty("User-Agent", "AuraGram/45.7");

            String ar = (!TextUtils.isEmpty(aspectRatio) && aspectRatio.matches("^\\d+:\\d+$")) ? aspectRatio : "1:1";
            JSONObject body = new JSONObject();
            body.put("prompt", prompt);
            body.put("aspect_ratio", ar);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                String errRaw = readAllLimited(conn.getErrorStream(), 4096);
                return new String[]{"ERROR: Fireworks " + extractShortError(code, errRaw), ""};
            }
            byte[] bytes = readBytesLimited(conn.getInputStream(), 8_000_000);
            if (cancelled != null && cancelled.get()) return new String[]{"ERROR: Cancelled by user.", ""};
            if (bytes.length >= 8_000_000) {
                return new String[]{"ERROR: Fireworks image exceeded 8 MB limit.", ""};
            }
            String rel = saveImageBytesFormatted(ctx, bytes, prompt, format);
            return new String[]{rel, "Fireworks (flux-1-schnell-fp8)"};
        } catch (Throwable e) {
            if (cancelled != null && cancelled.get()) return new String[]{"ERROR: Cancelled by user.", ""};
            return new String[]{"ERROR: " + AuraUiHelper.friendlyNetworkError(e, "Fireworks image failed"), ""};
        } finally {
            if (cw != null) cw.cancel(false);
            if (conn != null) conn.disconnect();
        }
    }

    private static String[] generateOpenAiCompatImage(Context ctx, KeyEntry key, String prompt, String aspectRatio, String format, AtomicBoolean cancelled) {
        if (cancelled != null && cancelled.get()) return new String[]{"ERROR: Cancelled by user.", ""};
        HttpURLConnection conn = null;
        ScheduledFuture<?> cw = null;
        try {
            String urlStr = deriveImagesUrl(key.baseUrl);
            if (TextUtils.isEmpty(urlStr) || AuraMcpClient.isBlockedSelfMcpUrl(urlStr)) {
                return new String[]{"ERROR: Invalid OpenAI-compatible image endpoint.", ""};
            }
            String lowUrl = urlStr.toLowerCase(Locale.US);
            String pid = key.providerId != null ? key.providerId.trim().toLowerCase(Locale.US) : "custom";
            boolean isOpenAi = lowUrl.contains("api.openai.com");
            String model = isOpenAi ? "gpt-image-1"
                    : ("together".equals(pid) ? "black-forest-labs/FLUX.1-dev"
                    : ("siliconflow".equals(pid) ? "black-forest-labs/FLUX.1-schnell"
                    : ("nebius".equals(pid) ? "black-forest-labs/flux-dev" : "gpt-image-1")));
            String label = isOpenAi ? "OpenAI (" + model + ")" : (key.displayName() + " (" + model + ")");

            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            cw = watchCancel(conn, cancelled);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(60000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Authorization", "Bearer " + (key.apiKey != null ? key.apiKey.trim() : ""));
            conn.setRequestProperty("User-Agent", "AuraGram/45.7");

            int[] dims = dimensionsForAspect(aspectRatio);
            JSONObject body = new JSONObject();
            body.put("model", model);
            body.put("prompt", prompt);
            if ("together".equals(pid) || "nebius".equals(pid)) {
                body.put("width", dims[0]);
                body.put("height", dims[1]);
                if ("together".equals(pid)) {
                    body.put("response_format", "b64_json");
                }
            } else if ("siliconflow".equals(pid)) {
                body.put("image_size", dims[0] + "x" + dims[1]);
            } else {
                body.put("n", 1);
                body.put("size", openAiSizeForAspect(aspectRatio, isOpenAi));
            }
            try (OutputStream os = conn.getOutputStream()) {
                os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = conn.getResponseCode();
            String raw = readAllLimited(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream(), 8_000_000);
            if (code < 200 || code >= 300) {
                return new String[]{"ERROR: " + extractShortError(code, raw), ""};
            }
            JSONObject root = new JSONObject(raw);
            JSONArray data = root.optJSONArray("data");
            JSONObject first = (data != null && data.length() > 0) ? data.optJSONObject(0) : null;
            String b64 = optJsonStr(first, "b64_json", "");
            if (!TextUtils.isEmpty(b64)) {
                byte[] bytes = Base64.decode(b64, Base64.DEFAULT);
                String rel = saveImageBytesFormatted(ctx, bytes, prompt, format);
                return new String[]{rel, label};
            }
            String imgUrl = optJsonStr(first, "url", "");
            if (!TextUtils.isEmpty(imgUrl)) {
                String rel = downloadImageUrlSafe(ctx, imgUrl, null, prompt, format, label, cancelled);
                if (rel.startsWith("ERROR:")) return new String[]{rel, ""};
                return new String[]{rel, label};
            }
            return new String[]{"ERROR: Image endpoint returned neither b64_json nor url.", ""};
        } catch (Throwable e) {
            if (cancelled != null && cancelled.get()) return new String[]{"ERROR: Cancelled by user.", ""};
            return new String[]{"ERROR: " + AuraUiHelper.friendlyNetworkError(e, "Image generation failed"), ""};
        } finally {
            if (cw != null) cw.cancel(false);
            if (conn != null) conn.disconnect();
        }
    }

    private static String downloadImageUrlSafe(Context ctx, String startUrl, String bearerToken, String prompt, String format, String label, AtomicBoolean cancelled) {
        HttpURLConnection conn = null;
        ScheduledFuture<?> cw = null;
        try {
            String curUrl = startUrl;
            String origOrigin = extractOrigin(startUrl);
            boolean sendAuth = !TextUtils.isEmpty(bearerToken);
            int code = 0;
            for (int hop = 0; hop < 4; hop++) {
                if (cancelled != null && cancelled.get()) return "ERROR: Cancelled by user.";
                if (!AuraCloudBrowserEngine.isSafePublicUrlResolved(curUrl)) {
                    return "ERROR: " + label + " blocked unsafe URL/redirect";
                }
                conn = (HttpURLConnection) new URL(curUrl).openConnection();
                cw = watchCancel(conn, cancelled);
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(60000);
                conn.setInstanceFollowRedirects(false);
                conn.setRequestProperty("User-Agent", "AuraGram/45.7");
                if (sendAuth && !TextUtils.isEmpty(bearerToken)) {
                    conn.setRequestProperty("Authorization", "Bearer " + bearerToken.trim());
                }
                code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    if (cw != null) { cw.cancel(false); cw = null; }
                    conn.disconnect();
                    conn = null;
                    if (TextUtils.isEmpty(loc)) return "ERROR: " + label + " empty redirect";
                    String nextUrl = new URL(new URL(curUrl), loc).toString();
                    if (!origOrigin.equals(extractOrigin(nextUrl))) sendAuth = false;
                    curUrl = nextUrl;
                    continue;
                }
                break;
            }
            if (cancelled != null && cancelled.get()) return "ERROR: Cancelled by user.";
            if (conn == null || code < 200 || code >= 300) {
                return "ERROR: " + label + " HTTP " + code;
            }
            byte[] bytes = readBytesLimited(conn.getInputStream(), 8_000_000);
            if (cancelled != null && cancelled.get()) return "ERROR: Cancelled by user.";
            if (bytes.length >= 8_000_000) {
                return "ERROR: " + label + " image exceeded 8 MB limit (truncated).";
            }
            return saveImageBytesFormatted(ctx, bytes, prompt, format);
        } catch (Throwable e) {
            if (cancelled != null && cancelled.get()) return "ERROR: Cancelled by user.";
            return "ERROR: " + AuraUiHelper.friendlyNetworkError(e, label + " failed");
        } finally {
            if (cw != null) cw.cancel(false);
            if (conn != null) conn.disconnect();
        }
    }

    /**
     * Free or keyed AI image generation via Pollinations Flux.
     */
    public static String generatePollinationsImage(Context ctx, String prompt) {
        return generatePollinationsImage(ctx, prompt, null, "", "auto", null);
    }

    public static String generatePollinationsImage(Context ctx, String prompt, String apiKey, String aspectRatio, String format) {
        return generatePollinationsImage(ctx, prompt, apiKey, aspectRatio, format, null);
    }

    public static String generatePollinationsImage(Context ctx, String prompt, String apiKey, String aspectRatio, String format, AtomicBoolean cancelled) {
        if (TextUtils.isEmpty(prompt)) return "ERROR: Prompt is required.";
        try {
            long seed = Math.abs(System.currentTimeMillis() % 1_000_000L);
            int[] dims = dimensionsForAspect(aspectRatio);
            String encodedPrompt = URLEncoder.encode(prompt.trim(), "UTF-8").replace("+", "%20");
            boolean hasKey = !TextUtils.isEmpty(apiKey);
            String url = (hasKey
                    ? "https://gen.pollinations.ai/image/"
                    : "https://image.pollinations.ai/prompt/")
                    + encodedPrompt
                    + "?model=flux&width=" + dims[0] + "&height=" + dims[1] + "&nologo=true&seed=" + seed;
            return downloadImageUrlSafe(ctx, url, hasKey ? apiKey : null, prompt, format, "Pollinations Flux", cancelled);
        } catch (Throwable e) {
            return "ERROR: " + AuraUiHelper.friendlyNetworkError(e, "Pollinations Flux failed");
        }
    }

    /**
     * Generates a free image using Cloudflare Workers AI (defaults to upgraded Flux 2 Klein 4B)
     * and saves it into aura_workspace/projects/images/.
     */
    public static String generateCloudflareImage(Context ctx, String prompt) {
        return generateCloudflareImage(ctx, prompt, "@cf/black-forest-labs/flux-2-klein-4b", "auto", null);
    }

    public static String generateCloudflareImage(Context ctx, String prompt, String modelId) {
        return generateCloudflareImage(ctx, prompt, modelId, "auto", null);
    }

    public static String generateCloudflareImage(Context ctx, String prompt, String modelId, String format) {
        return generateCloudflareImage(ctx, prompt, modelId, format, null);
    }

    public static String generateCloudflareImage(Context ctx, String prompt, String modelId, String format, AtomicBoolean cancelled) {
        if (cancelled != null && cancelled.get()) return "ERROR: Cancelled by user.";
        if (TextUtils.isEmpty(prompt)) return "ERROR: Prompt is required.";
        HttpURLConnection conn = null;
        ScheduledFuture<?> cw = null;
        try {
            String urlStr = getAiGatewayUrl(ctx) + "/v1/images/generations";
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            cw = watchCancel(conn, cancelled);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(60000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Authorization", "Bearer " + getOrCreateAiGatewayToken(ctx));
            conn.setRequestProperty("User-Agent", "AuraGram/45.7");

            JSONObject body = new JSONObject();
            body.put("prompt", prompt.trim());
            body.put("steps", 4);
            if (!TextUtils.isEmpty(modelId)) {
                body.put("model", modelId.trim());
            }
            try (OutputStream os = conn.getOutputStream()) {
                os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = conn.getResponseCode();
            String raw = readAllLimited(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream(), 8_000_000);
            if (cancelled != null && cancelled.get()) return "ERROR: Cancelled by user.";
            if (code < 200 || code >= 300) {
                return "ERROR: " + extractShortError(code, raw);
            }
            JSONObject root = new JSONObject(raw);
            JSONArray data = root.optJSONArray("data");
            String b64 = (data != null && data.length() > 0) ? optJsonStr(data.optJSONObject(0), "b64_json", "") : "";
            if (TextUtils.isEmpty(b64)) {
                return "ERROR: Empty image returned by Cloudflare Flux.";
            }
            byte[] bytes = Base64.decode(b64, Base64.DEFAULT);
            return saveImageBytesFormatted(ctx, bytes, prompt, format);
        } catch (Throwable e) {
            if (cancelled != null && cancelled.get()) return "ERROR: Cancelled by user.";
            return "ERROR: " + AuraUiHelper.friendlyNetworkError(e, "Image generation failed");
        } finally {
            if (cw != null) cw.cancel(false);
            if (conn != null) conn.disconnect();
        }
    }

    private static String saveImageBytesFormatted(Context ctx, byte[] bytes, String prompt, String format) throws Exception {
        if (bytes == null || bytes.length < 512) {
            throw new Exception("Returned invalid/tiny image payload (" + (bytes != null ? bytes.length : 0) + " bytes).");
        }
        boolean isJpg = (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xD8;
        boolean isPng = bytes.length >= 4 && (bytes[0] & 0xFF) == 0x89 && bytes[1] == 'P' && bytes[2] == 'N' && bytes[3] == 'G';
        boolean isWebp = bytes.length >= 12 && bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F'
                && bytes[8] == 'W' && bytes[9] == 'E' && bytes[10] == 'B' && bytes[11] == 'P';
        if (!isJpg && !isPng && !isWebp) {
            throw new Exception("Provider did not return a JPEG/PNG/WebP image.");
        }
        String fmt = format != null ? format.trim().toLowerCase(Locale.US) : "auto";
        String ext = isPng ? ".png" : (isWebp ? ".webp" : ".jpg");
        byte[] finalBytes = bytes;
        if ("png".equals(fmt) && !isPng) {
            Bitmap bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
            if (bmp != null) {
                try {
                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    if (bmp.compress(Bitmap.CompressFormat.PNG, 100, baos) && baos.size() > 512) {
                        finalBytes = baos.toByteArray();
                        ext = ".png";
                    }
                } finally {
                    if (!bmp.isRecycled()) bmp.recycle();
                }
            }
        } else if (("jpg".equals(fmt) || "jpeg".equals(fmt)) && !isJpg) {
            Bitmap bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
            if (bmp != null) {
                Bitmap rgb = null;
                try {
                    rgb = Bitmap.createBitmap(bmp.getWidth(), bmp.getHeight(), Bitmap.Config.ARGB_8888);
                    android.graphics.Canvas c = new android.graphics.Canvas(rgb);
                    c.drawColor(android.graphics.Color.WHITE);
                    c.drawBitmap(bmp, 0f, 0f, null);
                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    if (rgb.compress(Bitmap.CompressFormat.JPEG, 92, baos) && baos.size() > 512) {
                        finalBytes = baos.toByteArray();
                        ext = ".jpg";
                    }
                } finally {
                    if (rgb != null && !rgb.isRecycled()) rgb.recycle();
                    if (!bmp.isRecycled()) bmp.recycle();
                }
            }
        }
        return saveImageBytesToWorkspace(ctx, finalBytes, ext, prompt);
    }

    private static String saveImageBytesToWorkspace(Context ctx, byte[] bytes, String ext, String prompt) throws Exception {
        long ts = System.currentTimeMillis();
        String relPath = "projects/images/img_" + ts + ext;
        File outFile = AuraAiWorkspace.resolveSafe(ctx, relPath);
        if (outFile.getParentFile() != null) outFile.getParentFile().mkdirs();
        try (FileOutputStream fos = new FileOutputStream(outFile)) {
            fos.write(bytes);
        }
        String htmlRel = "projects/images/img_" + ts + ".html";
        String safePrompt = prompt.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
        String html = "<!doctype html><html><head><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'>"
                + "<style>body{margin:0;padding:16px;font-family:system-ui,sans-serif;background:#F5F7FA;color:#111;text-align:center}"
                + ".card{background:#fff;border-radius:16px;padding:14px;box-shadow:0 2px 12px rgba(0,0,0,.06);max-width:560px;margin:0 auto}"
                + "img{width:100%;border-radius:12px;display:block}p{font-size:14px;color:#444;margin:12px 4px 4px}</style></head>"
                + "<body><div class='card'><img src='" + outFile.getName() + "' alt='Generated'><p>" + safePrompt + "</p></div></body></html>";
        AuraAiWorkspace.writeFileInternal(ctx, htmlRel, html, false);
        AuraAiWorkspace.writeFileInternal(ctx, "projects/images/index.html", html, false);
        return relPath;
    }

    /**
     * Returns true when On-Device Voice-to-Text is enabled and at least one offline
     * Telegram TinyASR language pack (plus Silero VAD) is already downloaded on this phone.
     */
    public static boolean hasOfflineTinyAsrPack() {
        try {
            return AuraConfig.unlockLocalStt && org.telegram.ui.Dictation.DictationAsr.anyDownloaded();
        } catch (Throwable ignore) {
            return false;
        }
    }

    /**
     * Attempts offline on-device transcription using Telegram's built-in TinyASR engine
     * strictly when a matching language pack is already downloaded (never auto-downloads packs).
     * Returns null on miss, timeout, cancel, or decoder error so callers fall back to cloud Whisper.
     */
    private static String tryTranscribeTinyAsrSync(File audioFile, String isoLang, AtomicBoolean cancelled) {
        if (Looper.myLooper() == Looper.getMainLooper()) return null;
        if (!hasOfflineTinyAsrPack() || audioFile == null || !audioFile.isFile()) return null;
        if (cancelled != null && cancelled.get()) return null;
        try {
            if (!TextUtils.isEmpty(isoLang) && !org.telegram.ui.Dictation.DictationAsr.isLanguageDownloaded(isoLang)) {
                return null;
            }
            List<String> cands = !TextUtils.isEmpty(isoLang) ? Collections.singletonList(isoLang) : null;
            org.telegram.ui.Dictation.DictationAsr.Route route = org.telegram.ui.Dictation.DictationAsr.route(cands);
            if (route == null || route.model == null || !org.telegram.ui.Dictation.DictationAsr.isDownloaded(route.model)) {
                return null;
            }

            final CountDownLatch doneLatch = new CountDownLatch(1);
            final AtomicReference<String> finalText = new AtomicReference<>(null);
            final AtomicBoolean failed = new AtomicBoolean(false);
            final AtomicReference<Runnable> cancelHandle = new AtomicReference<>(null);

            org.telegram.ui.Dictation.DictationAsr.FileListener listener = new org.telegram.ui.Dictation.DictationAsr.FileListener() {
                @Override
                public void onText(String text, int[] words, boolean done) {
                    if (done) {
                        if (text == null) {
                            failed.set(true);
                        } else {
                            finalText.set(text.trim());
                        }
                        doneLatch.countDown();
                    }
                }

                @Override
                public void onModelMissing() {
                    failed.set(true);
                    doneLatch.countDown();
                }

                @Override
                public void onModelMissing(String lang) {
                    failed.set(true);
                    doneLatch.countDown();
                }

                @Override
                public void onUnknownLanguage() {
                    failed.set(true);
                    doneLatch.countDown();
                }

                @Override
                public void onDownload(String lang, boolean downloading, long read, long total) {
                    if (downloading) {
                        failed.set(true);
                        Runnable c = cancelHandle.get();
                        if (c != null) {
                            try { c.run(); } catch (Throwable ignore) {}
                        }
                        doneLatch.countDown();
                    }
                }
            };

            Runnable cancelFn = org.telegram.ui.Dictation.DictationAsr.transcribeFile(audioFile.getAbsolutePath(), route, listener);
            cancelHandle.set(cancelFn);
            if (failed.get() || (cancelled != null && cancelled.get())) {
                if (cancelFn != null) { try { cancelFn.run(); } catch (Throwable ignore) {} }
                return null;
            }

            long deadline = System.currentTimeMillis() + 45_000L;
            while (System.currentTimeMillis() < deadline) {
                if (cancelled != null && cancelled.get()) {
                    if (cancelFn != null) { try { cancelFn.run(); } catch (Throwable ignore) {} }
                    return null;
                }
                if (doneLatch.await(250L, TimeUnit.MILLISECONDS)) {
                    break;
                }
            }
            if (doneLatch.getCount() > 0) {
                if (cancelFn != null) { try { cancelFn.run(); } catch (Throwable ignore) {} }
                return null;
            }
            if (!failed.get() && !TextUtils.isEmpty(finalText.get())) {
                return finalText.get();
            }
            return null;
        } catch (Throwable ignore) {
            return null;
        }
    }

    /**
     * Transcribes an audio file using:
     *   0. On-Device Telegram TinyASR (offline-first, up to 25 MB, when a matching pack is already downloaded)
     *   1. Groq Whisper Large v3 Turbo (if a Groq key is configured)
     *   2. Built-in free Cloudflare Whisper on auragram-ai (zero API key required)
     */
    public static String transcribeAudioFile(Context ctx, File audioFile, String language) {
        return transcribeAudioFile(ctx, audioFile, language, null);
    }

    public static String transcribeAudioFile(Context ctx, File audioFile, String language, AtomicBoolean cancelled) {
        if (cancelled != null && cancelled.get()) return "[Audio transcription cancelled]";
        if (audioFile == null || !audioFile.isFile()) return "ERROR: Audio file not found.";
        long len = audioFile.length();
        if (len <= 0) return "ERROR: Audio file is empty.";
        if (len > 25_000_000L) return "ERROR: Audio file exceeds 25 MB limit.";

        String rawLang = !TextUtils.isEmpty(language) ? language.trim() : "";
        String isoLang = "";
        if (!rawLang.isEmpty()) {
            String candidate = rawLang.split("[-_]")[0].trim().toLowerCase(Locale.US);
            if (candidate.matches("^[a-z]{2}$")) {
                isoLang = candidate;
            }
        }

        // 0. Try On-Device Telegram TinyASR first (offline, zero network, no rate limits)
        String localTxt = tryTranscribeTinyAsrSync(audioFile, isoLang, cancelled);
        if (cancelled != null && cancelled.get()) return "[Audio transcription cancelled]";
        if (!TextUtils.isEmpty(localTxt)) {
            return "[On-Device TinyASR]\n" + localTxt;
        }

        if (len > 3_500_000L) {
            return "ERROR: Audio file exceeds 3.5 MB cloud limit. Download an offline TinyASR pack in Performance & Privacy to transcribe larger files offline.";
        }

        byte[] audioBytes;
        try (FileInputStream fis = new FileInputStream(audioFile)) {
            audioBytes = readBytesLimited(fis, 3_600_000);
        } catch (Throwable e) {
            return "ERROR: Could not read audio file: " + AuraUiHelper.friendlyNetworkError(e, "Please try again.");
        }
        long now = System.currentTimeMillis();

        // 1. Try all active non-cooling Groq Whisper keys
        for (KeyEntry k : loadKeys(ctx)) {
            if (cancelled != null && cancelled.get()) return "[Audio transcription cancelled]";
            if (!k.enabled || !"groq".equals(k.providerId) || TextUtils.isEmpty(k.apiKey)) continue;
            if (k.cooldownUntilMs > now) continue;
            HttpURLConnection conn = null;
            ScheduledFuture<?> cw = null;
            try {
                String boundary = "----AuraGramBoundary" + UUID.randomUUID().toString().replace("-", "");
                conn = (HttpURLConnection) new URL("https://api.groq.com/openai/v1/audio/transcriptions").openConnection();
                conn.setInstanceFollowRedirects(false);
                cw = watchCancel(conn, cancelled);
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(60000);
                conn.setDoOutput(true);
                conn.setRequestProperty("Authorization", "Bearer " + k.apiKey.trim());
                conn.setRequestProperty("User-Agent", "AuraGram/45.7");
                conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
                try (OutputStream os = conn.getOutputStream()) {
                    writeMultipartField(os, boundary, "model", "whisper-large-v3-turbo");
                    if (!isoLang.isEmpty()) {
                        writeMultipartField(os, boundary, "language", isoLang);
                    }
                    String fname = audioFile.getName().replaceAll("[^A-Za-z0-9._-]", "_");
                    String fl = fname.toLowerCase(Locale.US);
                    String mime = (fl.endsWith(".ogg") || fl.endsWith(".oga") || fl.endsWith(".opus")) ? "audio/ogg"
                            : (fl.endsWith(".mp3") ? "audio/mpeg"
                            : (fl.endsWith(".m4a") || fl.endsWith(".mp4") ? "audio/mp4"
                            : (fl.endsWith(".webm") ? "audio/webm"
                            : (fl.endsWith(".flac") ? "audio/flac" : "audio/wav"))));
                    os.write(("--" + boundary + "\r\n"
                            + "Content-Disposition: form-data; name=\"file\"; filename=\"" + fname + "\"\r\n"
                            + "Content-Type: " + mime + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                    os.write(audioBytes);
                    os.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
                }
                int code = conn.getResponseCode();
                if (cancelled != null && cancelled.get()) return "[Audio transcription cancelled]";
                String raw = readAllLimited(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream(), 262_144);
                if (code >= 200 && code < 300) {
                    String txt = optJsonStr(new JSONObject(raw), "text", "").trim();
                    return "[Groq Whisper]\n" + (txt.isEmpty() ? "(No speech detected)" : txt);
                }
            } catch (Throwable ignore) {
            } finally {
                if (cw != null) cw.cancel(false);
                if (conn != null) conn.disconnect();
            }
        }

        if (cancelled != null && cancelled.get()) return "[Audio transcription cancelled]";
        // 2. Fallback / default: built-in Free Cloudflare Whisper on dedicated AI Gateway
        HttpURLConnection conn = null;
        ScheduledFuture<?> cw2 = null;
        try {
            String urlStr = getAiGatewayUrl(ctx) + "/v1/audio/transcriptions";
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setInstanceFollowRedirects(false);
            cw2 = watchCancel(conn, cancelled);
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(60000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Authorization", "Bearer " + getOrCreateAiGatewayToken(ctx));
            conn.setRequestProperty("User-Agent", "AuraGram/45.7");

            JSONObject body = new JSONObject();
            body.put("audio", Base64.encodeToString(audioBytes, Base64.NO_WRAP));
            if (!isoLang.isEmpty()) {
                body.put("language", isoLang);
            }
            try (OutputStream os = conn.getOutputStream()) {
                os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = conn.getResponseCode();
            if (cancelled != null && cancelled.get()) return "[Audio transcription cancelled]";
            String raw = readAllLimited(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream(), 262_144);
            if (code < 200 || code >= 300) {
                return "ERROR: Transcription failed: " + extractShortError(code, raw);
            }
            String txt = optJsonStr(new JSONObject(raw), "text", "").trim();
            return "[Cloudflare Whisper]\n" + (txt.isEmpty() ? "(No speech detected)" : txt);
        } catch (Throwable e) {
            if (cancelled != null && cancelled.get()) return "[Audio transcription cancelled]";
            return "ERROR: " + AuraUiHelper.friendlyNetworkError(e, "Transcription failed");
        } finally {
            if (cw2 != null) cw2.cancel(false);
            if (conn != null) conn.disconnect();
        }
    }

    // ---- Free Cloudflare Natural AI Voice TTS (Deepgram Aura-2) ----
    public static byte[] synthesizeSpeechSync(Context ctx, String text, String lang) {
        if (TextUtils.isEmpty(text)) return null;
        HttpURLConnection conn = null;
        try {
            String urlStr = getAiGatewayUrl(ctx) + "/v1/audio/speech";
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(35000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Authorization", "Bearer " + getOrCreateAiGatewayToken(ctx));
            conn.setRequestProperty("User-Agent", "AuraGram/45.7");

            String clean = text.trim();
            if (clean.length() > 1500) clean = clean.substring(0, 1500);
            String voice = (lang != null && lang.trim().toLowerCase(Locale.US).startsWith("es")) ? "es" : "en";
            JSONObject body = new JSONObject().put("input", clean).put("voice", voice);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) return null;
            byte[] mp3 = readBytesLimited(conn.getInputStream(), 4_000_000);
            return (mp3 != null && mp3.length > 64) ? mp3 : null;
        } catch (Throwable e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    public static String generateSpeechToWorkspace(Context ctx, String text, String voice, String lang) {
        if (TextUtils.isEmpty(text)) return "ERROR: Text is required.";
        byte[] mp3 = synthesizeSpeechSync(ctx, text, !TextUtils.isEmpty(lang) ? lang : voice);
        if (mp3 == null || mp3.length == 0) {
            return "ERROR: Speech synthesis failed or offline.";
        }
        try {
            long ts = System.currentTimeMillis();
            String rel = "projects/audio/voice_" + ts + ".mp3";
            File out = AuraAiWorkspace.resolveSafe(ctx, rel);
            if (out.getParentFile() != null) out.getParentFile().mkdirs();
            try (FileOutputStream fos = new FileOutputStream(out)) {
                fos.write(mp3);
            }
            return "Generated natural AI voice (" + (mp3.length / 1024) + " KB MP3) -> " + rel;
        } catch (Throwable e) {
            return "ERROR: " + AuraUiHelper.friendlyNetworkError(e, "Could not save audio");
        }
    }

    // ---- Free Cloudflare Document-to-Markdown Converter ----
    public static String extractDocumentMarkdownSync(Context ctx, String filename, byte[] fileBytes, String mimeType) {
        if (fileBytes == null || fileBytes.length == 0) return "ERROR: Empty file.";
        if (fileBytes.length > 4_800_000) return "ERROR: File exceeds 4.8 MB free conversion limit.";
        HttpURLConnection conn = null;
        try {
            String urlStr = getAiGatewayUrl(ctx) + "/v1/documents/markdown";
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(45000);
            conn.setDoOutput(true);
            conn.setChunkedStreamingMode(16384);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Authorization", "Bearer " + getOrCreateAiGatewayToken(ctx));
            conn.setRequestProperty("User-Agent", "AuraGram/45.7");

            String safeFn = !TextUtils.isEmpty(filename) ? filename : "document.pdf";
            StringBuilder prefix = new StringBuilder();
            prefix.append("{\"filename\":").append(JSONObject.quote(safeFn));
            if (!TextUtils.isEmpty(mimeType)) {
                prefix.append(",\"mime_type\":").append(JSONObject.quote(mimeType));
            }
            prefix.append(",\"data_base64\":\"");
            try (OutputStream os = conn.getOutputStream()) {
                os.write(prefix.toString().getBytes(StandardCharsets.UTF_8));
                Base64OutputStream b64 = new Base64OutputStream(os, Base64.NO_WRAP | Base64.NO_CLOSE);
                b64.write(fileBytes);
                b64.close();
                os.write("\"}".getBytes(StandardCharsets.UTF_8));
            }
            int code = conn.getResponseCode();
            String raw = readAllLimited(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream(), 262_144);
            if (code < 200 || code >= 300) {
                return "ERROR: " + extractShortError(code, raw);
            }
            JSONObject res = new JSONObject(raw);
            String md = optJsonStr(res, "markdown", "").trim();
            return md.isEmpty() ? "(No text content extracted from document)" : md;
        } catch (Throwable e) {
            return "ERROR: " + AuraUiHelper.friendlyNetworkError(e, "Document conversion failed");
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    // ---- Cloudflare Hub Client (Live Site Publisher, 24/7 Cloud Crons, Browser Rendering) ----
    private static JSONObject hubRequestJson(Context ctx, String method, String path, JSONObject payload) throws Exception {
        HttpURLConnection conn = null;
        try {
            String urlStr = getHubGatewayUrl(ctx) + path;
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod(method);
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(30000);
            conn.setRequestProperty("Authorization", "Bearer " + getOrCreateAiGatewayToken(ctx));
            conn.setRequestProperty("User-Agent", "AuraGram/45.7");
            if (payload != null) {
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(payload.toString().getBytes(StandardCharsets.UTF_8));
                }
            }
            int code = conn.getResponseCode();
            String raw = readAllLimited(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream(), 262_144);
            JSONObject parsed;
            try {
                parsed = !TextUtils.isEmpty(raw) ? new JSONObject(raw) : new JSONObject();
            } catch (Throwable ignore) {
                parsed = new JSONObject();
            }
            if (code < 200 || code >= 300) {
                String err = optJsonStr(parsed, "error", "");
                if (TextUtils.isEmpty(err)) err = "HTTP " + code;
                parsed.put("_httpOk", false);
                parsed.put("_httpCode", code);
                parsed.put("error", err);
            } else {
                parsed.put("_httpOk", true);
                parsed.put("_httpCode", code);
            }
            return parsed;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    public static String publishSiteSync(Context ctx, String html, String title, String slug) {
        if (TextUtils.isEmpty(html)) return "ERROR: HTML content is empty.";
        if (html.getBytes(StandardCharsets.UTF_8).length > 524_288) {
            return "ERROR: HTML content exceeds 512 KB publish limit.";
        }
        try {
            JSONObject req = new JSONObject().put("html", html);
            if (!TextUtils.isEmpty(title)) req.put("title", title.trim());
            if (!TextUtils.isEmpty(slug)) req.put("slug", slug.trim());
            JSONObject res = hubRequestJson(ctx, "POST", "/sites/publish", req);
            if (!res.optBoolean("_httpOk", false) || !res.optBoolean("ok", false)) {
                return "ERROR: " + optJsonStr(res, "error", "Publish failed");
            }
            int kb = Math.max(1, (res.optInt("sizeBytes", 0) + 512) / 1024);
            return "Published live site: " + optJsonStr(res, "url", "")
                    + "\nSlug: " + optJsonStr(res, "slug", "")
                    + "\nSize: " + kb + " KB";
        } catch (Throwable e) {
            return "ERROR: " + AuraUiHelper.friendlyNetworkError(e, "Publish failed");
        }
    }

    public static JSONArray listSitesJsonSync(Context ctx) throws Exception {
        JSONObject res = hubRequestJson(ctx, "GET", "/sites/list", null);
        if (!res.optBoolean("_httpOk", false)) {
            throw new Exception(optJsonStr(res, "error", "Failed to list sites"));
        }
        JSONArray arr = res.optJSONArray("sites");
        return arr != null ? arr : new JSONArray();
    }

    public static String listSitesFormattedSync(Context ctx) {
        try {
            JSONArray arr = listSitesJsonSync(ctx);
            if (arr.length() == 0) return "No live published sites yet.";
            StringBuilder sb = new StringBuilder("Published Live Sites (" + arr.length() + "):\n");
            for (int i = 0; i < arr.length(); i++) {
                JSONObject s = arr.getJSONObject(i);
                String slug = optJsonStr(s, "slug", "");
                String title = optJsonStr(s, "title", "");
                if (TextUtils.isEmpty(title)) title = slug;
                sb.append("- ").append(title)
                        .append(" [").append(slug).append("] -> ")
                        .append(optJsonStr(s, "url", "")).append("\n");
            }
            return sb.toString().trim();
        } catch (Throwable e) {
            return "ERROR: " + AuraUiHelper.friendlyNetworkError(e, "Could not list sites");
        }
    }

    public static String deleteSiteSync(Context ctx, String slug) {
        if (TextUtils.isEmpty(slug)) return "ERROR: Site slug is required.";
        try {
            JSONObject res = hubRequestJson(ctx, "DELETE", "/sites/" + URLEncoder.encode(slug.trim(), "UTF-8"), null);
            if (!res.optBoolean("_httpOk", false)) {
                return "ERROR: " + optJsonStr(res, "error", "Delete failed");
            }
            return "Deleted live site: " + slug.trim();
        } catch (Throwable e) {
            return "ERROR: " + AuraUiHelper.friendlyNetworkError(e, "Could not delete site");
        }
    }

    public static String createCloudCronSync(Context ctx, String name, String type, String target,
                                             String condition, String ntfyTopic, int intervalMinutes) {
        if (TextUtils.isEmpty(name) || TextUtils.isEmpty(type) || TextUtils.isEmpty(target)) {
            return "ERROR: name, type (url_watch|crypto_alert|ai_digest), and target are required.";
        }
        try {
            JSONObject req = new JSONObject()
                    .put("name", name.trim())
                    .put("type", type.trim())
                    .put("target", target.trim())
                    .put("intervalMinutes", Math.min(1440, Math.max(15, intervalMinutes)));
            if (!TextUtils.isEmpty(condition)) req.put("condition", condition.trim());
            if (!TextUtils.isEmpty(ntfyTopic)) req.put("ntfyTopic", ntfyTopic.trim());
            JSONObject res = hubRequestJson(ctx, "POST", "/cron/create", req);
            if (!res.optBoolean("_httpOk", false) || !res.optBoolean("ok", false)) {
                return "ERROR: " + optJsonStr(res, "error", "Create cron failed");
            }
            return "Created 24/7 Cloud Cron [" + optJsonStr(res, "id", "") + "] '" + optJsonStr(res, "name", "")
                    + "' (" + optJsonStr(res, "type", "") + " · every " + res.optInt("intervalMinutes") + "m)";
        } catch (Throwable e) {
            return "ERROR: " + AuraUiHelper.friendlyNetworkError(e, "Could not create automation");
        }
    }

    public static JSONArray listCloudCronsJsonSync(Context ctx) throws Exception {
        JSONObject res = hubRequestJson(ctx, "GET", "/cron/list", null);
        if (!res.optBoolean("_httpOk", false)) {
            throw new Exception(optJsonStr(res, "error", "Failed to list cloud crons"));
        }
        JSONArray arr = res.optJSONArray("crons");
        return arr != null ? arr : new JSONArray();
    }

    public static String listCloudCronsFormattedSync(Context ctx) {
        try {
            JSONArray arr = listCloudCronsJsonSync(ctx);
            if (arr.length() == 0) return "No 24/7 Cloud Automations configured.";
            StringBuilder sb = new StringBuilder("24/7 Cloud Automations (" + arr.length() + "):\n");
            for (int i = 0; i < arr.length(); i++) {
                JSONObject c = arr.getJSONObject(i);
                String lastStatus = optJsonStr(c, "last_status", "Pending");
                if (TextUtils.isEmpty(lastStatus)) lastStatus = "Pending";
                sb.append("- [").append(optJsonStr(c, "id", "")).append("] ")
                        .append(optJsonStr(c, "name", "")).append(" (").append(optJsonStr(c, "job_type", ""))
                        .append(" · ").append(c.optInt("interval_minutes")).append("m)\n  Target: ")
                        .append(optJsonStr(c, "target", "")).append(" · ")
                        .append(lastStatus).append("\n");
            }
            return sb.toString().trim();
        } catch (Throwable e) {
            return "ERROR: " + AuraUiHelper.friendlyNetworkError(e, "Could not list automations");
        }
    }

    public static String deleteCloudCronSync(Context ctx, String id) {
        if (TextUtils.isEmpty(id)) return "ERROR: Cloud cron ID is required.";
        try {
            JSONObject res = hubRequestJson(ctx, "DELETE", "/cron/" + URLEncoder.encode(id.trim(), "UTF-8"), null);
            if (!res.optBoolean("_httpOk", false)) {
                return "ERROR: " + optJsonStr(res, "error", "Delete failed");
            }
            return "Deleted 24/7 Cloud Cron: " + id.trim();
        } catch (Throwable e) {
            return "ERROR: " + AuraUiHelper.friendlyNetworkError(e, "Could not delete automation");
        }
    }

    public static String runCloudCronSync(Context ctx, String id) {
        if (TextUtils.isEmpty(id)) return "ERROR: Cloud cron ID is required.";
        try {
            JSONObject res = hubRequestJson(ctx, "POST", "/cron/run/" + URLEncoder.encode(id.trim(), "UTF-8"), new JSONObject());
            if (!res.optBoolean("_httpOk", false)) {
                return "ERROR: " + optJsonStr(res, "error", "Run failed");
            }
            String detail = optJsonStr(res, "detail", "");
            return "Cloud Cron [" + id.trim() + "]: " + optJsonStr(res, "status", "OK")
                    + (!TextUtils.isEmpty(detail) ? ("\n" + detail) : "");
        } catch (Throwable e) {
            return "ERROR: " + AuraUiHelper.friendlyNetworkError(e, "Could not run automation");
        }
    }

    public static float[][] computeEmbeddingsSync(Context ctx, List<String> texts) {
        if (ctx == null || texts == null || texts.isEmpty()) return null;
        int n = Math.min(16, texts.size());
        HttpURLConnection conn = null;
        try {
            JSONArray inputs = new JSONArray();
            for (int i = 0; i < n; i++) {
                String t = texts.get(i);
                String s = t != null ? t.trim() : "";
                if (s.isEmpty()) s = " ";
                if (s.length() > 2000) s = s.substring(0, 2000);
                inputs.put(s);
            }
            String urlStr = getAiGatewayUrl(ctx) + "/v1/embeddings";
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(10_000);
            conn.setReadTimeout(20_000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Authorization", "Bearer " + getOrCreateAiGatewayToken(ctx));
            conn.setRequestProperty("User-Agent", "AuraGram/45.7");

            JSONObject body = new JSONObject().put("input", inputs);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                return null;
            }
            String raw = readAllLimited(conn.getInputStream(), 1_500_000);
            JSONObject root = new JSONObject(raw);
            JSONArray data = root.optJSONArray("data");
            if (data == null || data.length() < n) return null;
            float[][] out = new float[n][];
            for (int i = 0; i < data.length(); i++) {
                JSONObject item = data.optJSONObject(i);
                if (item == null) continue;
                int idx = item.optInt("index", i);
                if (idx < 0 || idx >= n) continue;
                JSONArray vec = item.optJSONArray("embedding");
                if (vec == null || vec.length() == 0) continue;
                float[] fv = new float[vec.length()];
                for (int j = 0; j < vec.length(); j++) {
                    fv[j] = (float) vec.optDouble(j, 0.0);
                }
                out[idx] = fv;
            }
            for (int i = 0; i < n; i++) {
                if (out[i] == null || out[i].length == 0) return null;
            }
            return out;
        } catch (Throwable ignore) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    public static String renderBrowserMarkdownSync(Context ctx, String url) {
        if (TextUtils.isEmpty(url)) return "";
        try {
            String localMd = AuraCloudBrowserEngine.extractLocalMarkdownSync(ctx, url);
            if (!TextUtils.isEmpty(localMd)) return localMd;
        } catch (Throwable ignore) {
        }
        try {
            JSONObject res = hubRequestJson(ctx, "POST", "/browser/render", new JSONObject().put("url", url.trim()));
            if (res.optBoolean("_httpOk", false) && res.optBoolean("ok", false)) {
                String md = optJsonStr(res, "markdown", "").trim();
                if (!md.isEmpty()) {
                    if (md.length() > 10_000) md = md.substring(0, 10_000) + "\n... [truncated]";
                    return "[Cloudflare Browser Rendering]\n" + md;
                }
            }
        } catch (Throwable ignore) {
        }
        return "";
    }

    private static void writeMultipartField(OutputStream os, String boundary, String name, String value) throws Exception {
        os.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n" + value + "\r\n")
                .getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] readBytesLimited(InputStream is, int maxBytes) throws Exception {
        if (is == null) return new byte[0];
        try (InputStream stream = is) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = stream.read(buf)) > 0) {
                int room = maxBytes - bos.size();
                if (room <= 0) break;
                bos.write(buf, 0, Math.min(n, room));
            }
            return bos.toByteArray();
        }
    }

    public static void testKeyAsync(Context ctx, KeyEntry entry, TestCallback cb) {
        TEST_EXEC.execute(() -> {
            long t0 = System.currentTimeMillis();
            List<ChatMsg> ping = new ArrayList<>();
            ping.add(new ChatMsg("user", "Reply with exactly: OK"));
            CallOutcome out = executeSingleKey(entry, ping, false, null, null);
            long ms = Math.max(1L, System.currentTimeMillis() - t0);
            if (out.ok) {
                String msg = "OK · " + ms + " ms";
                String actualModel = !TextUtils.isEmpty(out.usedModel) ? out.usedModel : entry.model;
                updateKeyHealth(ctx, entry.id, ms, msg, 0L, false);
                updateKeyModel(ctx, entry.id, actualModel);
                if (cb != null) MAIN.post(() -> cb.onResult(true, ms, msg));
            } else {
                updateKeyHealth(ctx, entry.id, 0L, out.shortError, cooldownForHttpCode(out.httpCode), false);
                if (cb != null) MAIN.post(() -> cb.onResult(false, ms, out.shortError));
            }
        });
    }

    public static void testAllKeysAsync(Context ctx, Runnable onEachDone, Runnable onAllDone) {
        List<KeyEntry> keys = loadKeys(ctx);
        if (keys.isEmpty()) {
            if (onAllDone != null) MAIN.post(onAllDone);
            return;
        }
        AtomicInteger remaining = new AtomicInteger(keys.size());
        for (KeyEntry k : keys) {
            testKeyAsync(ctx, k, (ok, ms, msg) -> {
                if (onEachDone != null) onEachDone.run();
                if (remaining.decrementAndGet() == 0 && onAllDone != null) {
                    onAllDone.run();
                }
            });
        }
    }

    private static synchronized void updateKeyHealth(Context ctx, String id, long latencyMs, String status, long cooldownUntil, boolean incReq) {
        if (TextUtils.isEmpty(id)) return;
        List<KeyEntry> list = loadKeysOrNull(ctx);
        if (list == null) return;
        for (KeyEntry e : list) {
            if (id.equals(e.id)) {
                if (latencyMs > 0) e.lastLatencyMs = latencyMs;
                e.lastStatus = status;
                e.cooldownUntilMs = cooldownUntil;
                if (incReq) e.requestCount++;
                saveKeys(ctx, list);
                return;
            }
        }
    }

    public static synchronized void updateKeyModel(Context ctx, String id, String model) {
        updateKeyModel(ctx, id, model, false);
    }

    public static synchronized void updateKeyModel(Context ctx, String id, String model, boolean overwrite) {
        if (TextUtils.isEmpty(id) || TextUtils.isEmpty(model)) return;
        List<KeyEntry> list = loadKeysOrNull(ctx);
        if (list == null) return;
        for (KeyEntry e : list) {
            if (id.equals(e.id)) {
                if (!overwrite && ("opencode".equals(e.providerId) || !TextUtils.isEmpty(e.model))) {
                    return; // Preserve OpenCode auto-discover blank model and existing explicit model
                }
                e.model = model;
                if (overwrite) {
                    e.cooldownUntilMs = 0L;
                    if (e.lastStatus != null && (e.lastStatus.startsWith("429") || e.lastStatus.startsWith("404") || e.lastStatus.startsWith("HTTP ") || e.lastStatus.startsWith("Error"))) {
                        e.lastStatus = "";
                    }
                }
                saveKeys(ctx, list);
                return;
            }
        }
    }

    private static long parseRetryAfterMs(HttpURLConnection conn, int httpCode) {
        if (conn == null || httpCode != 429) return 0L;
        try {
            String ra = conn.getHeaderField("Retry-After");
            if (TextUtils.isEmpty(ra)) return 0L;
            String t = ra.trim();
            if (t.matches("\\d{1,4}")) {
                long ms = Long.parseLong(t) * 1000L;
                return Math.max(5_000L, Math.min(300_000L, ms));
            }
        } catch (Throwable ignore) {
        }
        return 0L;
    }

    private static final class CallOutcome {
        final boolean ok;
        final int httpCode;
        final String text;
        final String shortError;
        final String usedModel;
        final long retryAfterMs;

        CallOutcome(boolean ok, int httpCode, String text, String shortError) {
            this(ok, httpCode, text, shortError, "", 0L);
        }

        CallOutcome(boolean ok, int httpCode, String text, String shortError, String usedModel) {
            this(ok, httpCode, text, shortError, usedModel, 0L);
        }

        CallOutcome(boolean ok, int httpCode, String text, String shortError, String usedModel, long retryAfterMs) {
            this.ok = ok;
            this.httpCode = httpCode;
            this.text = text;
            this.shortError = shortError;
            this.usedModel = usedModel != null ? usedModel : "";
            this.retryAfterMs = retryAfterMs;
        }
    }

    private static CallOutcome executeSingleKey(KeyEntry key, List<ChatMsg> messages, boolean stream, StreamListener streamListener, AtomicBoolean cancelled) {
        try {
            if ("opencode".equals(key.providerId)) {
                return callOpenCode(key, messages, streamListener, cancelled);
            } else if (key.isGemini || "gemini".equals(key.providerId)) {
                return callGemini(key, messages, stream, streamListener, cancelled);
            } else {
                return callOpenAiCompat(key, messages, stream, streamListener, cancelled);
            }
        } catch (Throwable e) {
            String msg = AuraUiHelper.friendlyNetworkError(e, "Connection failed");
            if (msg.length() > 90) msg = msg.substring(0, 90);
            return new CallOutcome(false, 0, "", msg);
        }
    }

    private static boolean isRetryableOpenCodeFailure(int code) {
        return code == 400 || code == 403 || code == 404 || code == 429
                || code == 500 || code == 502 || code == 503 || code == 504;
    }

    /**
     * OpenCode Free uses its own TLS/HTTP wire, so it cannot go through
     * HttpURLConnection. The native client discovers the live model catalog and
     * never ships a fixed model list.
     */
    private static CallOutcome callOpenCode(KeyEntry key, List<ChatMsg> messages,
                                            StreamListener streamListener, AtomicBoolean cancelled) {
        try {
            String requested = key.model != null ? key.model.trim() : "";
            boolean auto = TextUtils.isEmpty(requested) || "auto".equalsIgnoreCase(requested);
            List<String> candidates = new ArrayList<>();
            if (!auto) {
                candidates.add(requested);
            } else {
                candidates.addAll(fetchOpenAiCompatModelsSync("opencode", key.baseUrl, ""));
            }
            if (candidates.isEmpty()) {
                return new CallOutcome(false, 0, "", "No OpenCode free model available");
            }

            List<AuraOpenCodeClient.Msg> msgs = new ArrayList<>();
            for (ChatMsg m : messages) {
                msgs.add(new AuraOpenCodeClient.Msg(m.role, m.text));
            }
            final StreamListener listener = streamListener;
            final AtomicBoolean gotDelta = new AtomicBoolean(false);
            AuraOpenCodeClient.Listener relay = listener == null ? null
                    : (delta, accumulated) -> {
                        gotDelta.set(true);
                        MAIN.post(() -> listener.onDelta(delta, accumulated));
                    };
            String sessionKey = !TextUtils.isEmpty(key.id) ? key.id : "opencode-default";

            // The free allowance is per model. Try the selected model first,
            // then fall back across the live catalog if it is rate-limited.
            AuraOpenCodeClient.Result last = null;
            for (int i = 0; i < candidates.size(); i++) {
                String model = candidates.get(i);
                if (cancelled != null && cancelled.get()) {
                    return new CallOutcome(false, 0, "", "Cancelled");
                }
                if (TextUtils.isEmpty(model)) continue;
                last = AuraOpenCodeClient.complete(model, msgs, sessionKey, relay, cancelled);
                if (last.ok) {
                    return new CallOutcome(true, last.httpCode, last.text, "", model);
                }
                // If a model already streamed text, retrying would duplicate
                // the answer. A transport failure means the next model will
                // fail the same way.
                if (gotDelta.get() || last.httpCode == 0) break;
                if (i == 0 && !auto && isRetryableOpenCodeFailure(last.httpCode)) {
                    try {
                        for (String m : fetchOpenAiCompatModelsSync("opencode", key.baseUrl, "")) {
                            if (!candidates.contains(m)) candidates.add(m);
                        }
                    } catch (Throwable ignore) {
                    }
                }
            }
            if (last == null) {
                return new CallOutcome(false, 0, "", "No OpenCode free model available");
            }
            return new CallOutcome(false, last.httpCode, "", last.error);
        } catch (Throwable e) {
            String msg = AuraUiHelper.friendlyNetworkError(e, "Connection failed");
            if (msg.length() > 90) msg = msg.substring(0, 90);
            return new CallOutcome(false, 0, "", msg);
        }
    }

    private static CallOutcome callGemini(KeyEntry key, List<ChatMsg> messages, boolean stream, StreamListener streamListener, AtomicBoolean cancelled) throws Exception {
        String base = TextUtils.isEmpty(key.baseUrl) ? "https://generativelanguage.googleapis.com/v1beta" : key.baseUrl.replaceAll("/+$", "");
        String gemModel = key.model != null ? key.model.trim() : "";
        if (gemModel.startsWith("models/")) gemModel = gemModel.substring(7);
        if (TextUtils.isEmpty(gemModel)) {
            return new CallOutcome(false, 400, "", "No Gemini model selected");
        }
        String action = (stream && streamListener != null) ? ":streamGenerateContent?alt=sse" : ":generateContent";
        String urlStr = base + "/models/" + gemModel + action;

        JSONObject body = new JSONObject();
        StringBuilder sysBuf = new StringBuilder();
        JSONArray contents = new JSONArray();

        for (ChatMsg m : messages) {
            if ("system".equals(m.role)) {
                if (sysBuf.length() > 0) sysBuf.append("\n\n");
                sysBuf.append(m.text);
                continue;
            }
            String role = "assistant".equals(m.role) ? "model" : "user";
            JSONArray parts = new JSONArray();
            if (!TextUtils.isEmpty(m.text)) {
                parts.put(new JSONObject().put("text", m.text));
            }
            if (!TextUtils.isEmpty(m.imageBase64)) {
                JSONObject inline = new JSONObject();
                inline.put("mime_type", !TextUtils.isEmpty(m.imageMime) ? m.imageMime : "image/jpeg");
                inline.put("data", m.imageBase64);
                parts.put(new JSONObject().put("inline_data", inline));
            }
            if (parts.length() == 0) {
                parts.put(new JSONObject().put("text", " "));
            }
            if (contents.length() > 0) {
                JSONObject prev = contents.getJSONObject(contents.length() - 1);
                if (role.equals(prev.optString("role"))) {
                    JSONArray prevParts = prev.getJSONArray("parts");
                    for (int i = 0; i < parts.length(); i++) {
                        prevParts.put(parts.get(i));
                    }
                    continue;
                }
            }
            JSONObject turn = new JSONObject();
            turn.put("role", role);
            turn.put("parts", parts);
            contents.put(turn);
        }

        if (contents.length() == 0) {
            JSONObject firstUser = new JSONObject();
            firstUser.put("role", "user");
            firstUser.put("parts", new JSONArray().put(new JSONObject().put("text", "Hello")));
            contents.put(firstUser);
        } else if ("model".equals(contents.getJSONObject(0).optString("role"))) {
            JSONArray fixed = new JSONArray();
            JSONObject seedUser = new JSONObject();
            seedUser.put("role", "user");
            seedUser.put("parts", new JSONArray().put(new JSONObject().put("text", "Continue from the conversation checkpoint below.")));
            fixed.put(seedUser);
            for (int i = 0; i < contents.length(); i++) {
                fixed.put(contents.get(i));
            }
            contents = fixed;
        }

        if (sysBuf.length() > 0) {
            JSONObject sysObj = new JSONObject();
            sysObj.put("parts", new JSONArray().put(new JSONObject().put("text", sysBuf.toString())));
            body.put("system_instruction", sysObj);
        }
        body.put("contents", contents);

        if (AuraMcpClient.isBlockedSelfMcpUrl(urlStr)) {
            return new CallOutcome(false, 0, "", "Blocked internal AuraGram endpoint URL", "", 0L);
        }
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        ScheduledFuture<?> cancelWatch = watchCancel(conn, cancelled);
        try {
            conn.setRequestMethod("POST");
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(60000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("User-Agent", "AuraGram/45.7");
            if (!TextUtils.isEmpty(key.apiKey)) {
                conn.setRequestProperty("x-goog-api-key", key.apiKey.trim());
            }

            byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(payload);
            }

            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                String err = readAll(conn.getErrorStream());
                return new CallOutcome(false, code, "", extractShortError(code, err), "", parseRetryAfterMs(conn, code));
            }

            if (stream && streamListener != null) {
                StringBuilder full = new StringBuilder();
                StringBuilder thoughtFallback = new StringBuilder();
                try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        if (cancelled != null && cancelled.get()) break;
                        if (!line.startsWith("data:")) continue;
                        String jsonStr = line.substring(5).trim();
                        if (jsonStr.isEmpty() || "[DONE]".equals(jsonStr)) continue;
                        try {
                            JSONObject chunkObj = new JSONObject(jsonStr);
                            String chunkErr = extractJsonErrorField(chunkObj);
                            if (!TextUtils.isEmpty(chunkErr) && full.length() == 0) {
                                return new CallOutcome(false, extractJsonErrorCode(chunkObj, code), "", clipShortError(chunkErr));
                            }
                            StringBuilder chunkVis = new StringBuilder();
                            StringBuilder chunkThought = new StringBuilder();
                            extractGeminiParts(chunkObj, chunkVis, chunkThought);
                            if (chunkVis.length() > 0) {
                                String delta = chunkVis.toString();
                                int room = MAX_STREAM_CHARS - full.length();
                                if (room <= 0) break;
                                if (delta.length() > room) {
                                    delta = delta.substring(0, room);
                                }
                                full.append(delta);
                                final String d = delta;
                                final String acc = full.toString();
                                MAIN.post(() -> streamListener.onDelta(d, acc));
                                if (full.length() >= MAX_STREAM_CHARS) break;
                            } else if (chunkThought.length() > 0 && thoughtFallback.length() < MAX_REASONING_CHARS) {
                                int room = MAX_REASONING_CHARS - thoughtFallback.length();
                                thoughtFallback.append(chunkThought.length() > room ? chunkThought.substring(0, room) : chunkThought);
                            }
                        } catch (Throwable ignore) {
                        }
                    }
                }
                if (cancelled != null && cancelled.get()) {
                    return new CallOutcome(false, 0, full.toString().trim(), "Cancelled by user.");
                }
                String res = full.toString().trim();
                if (res.isEmpty()) {
                    return new CallOutcome(false, code, "", thoughtFallback.length() > 0
                            ? "Model hit token limit during reasoning"
                            : "Empty response from Gemini");
                }
                return new CallOutcome(true, code, res, "");
            } else {
                String raw = readAll(conn.getInputStream());
                String text = extractGeminiText(new JSONObject(raw), false).trim();
                if (text.isEmpty()) {
                    return new CallOutcome(false, code, "", "Empty response from Gemini");
                }
                return new CallOutcome(true, code, text, "");
            }
        } finally {
            if (cancelWatch != null) cancelWatch.cancel(false);
            conn.disconnect();
        }
    }

    private static void extractGeminiParts(JSONObject root, StringBuilder visibleOut, StringBuilder thoughtOut) {
        JSONArray cands = root.optJSONArray("candidates");
        if (cands != null && cands.length() > 0) {
            JSONObject first = cands.optJSONObject(0);
            JSONObject content = first != null ? first.optJSONObject("content") : null;
            if (content != null) {
                JSONArray parts = content.optJSONArray("parts");
                if (parts != null) {
                    for (int i = 0; i < parts.length(); i++) {
                        JSONObject part = parts.optJSONObject(i);
                        if (part == null || part.isNull("text")) continue;
                        String t = part.optString("text", "");
                        if (t.isEmpty()) continue;
                        if (part.optBoolean("thought", false)) {
                            thoughtOut.append(t);
                        } else {
                            visibleOut.append(t);
                        }
                    }
                }
            }
        }
    }

    private static String extractGeminiText(JSONObject root, boolean allowThoughtFallback) {
        StringBuilder sb = new StringBuilder();
        StringBuilder thoughtBuf = new StringBuilder();
        extractGeminiParts(root, sb, thoughtBuf);
        if (sb.length() > 0) return sb.toString();
        return allowThoughtFallback ? thoughtBuf.toString() : "";
    }

    private static CallOutcome callOpenAiCompat(KeyEntry key, List<ChatMsg> messages, boolean stream, StreamListener streamListener, AtomicBoolean cancelled) throws Exception {
        String urlStr = normalizeOpenAiChatUrl(key.baseUrl);
        if ("pollinations".equals(key.providerId) && !TextUtils.isEmpty(key.apiKey) && urlStr.contains("text.pollinations.ai")) {
            urlStr = "https://gen.pollinations.ai/v1/chat/completions";
        }

        JSONObject body = new JSONObject();
        body.put("model", key.model != null ? key.model.trim() : "");
        body.put("stream", stream && streamListener != null);
        JSONArray msgs = new JSONArray();
        for (ChatMsg m : messages) {
            String role = m.role != null ? m.role : "user";
            if (!"system".equals(role) && msgs.length() > 0) {
                JSONObject prev = msgs.optJSONObject(msgs.length() - 1);
                if (prev != null && role.equals(prev.optString("role", ""))) {
                    Object prevContent = prev.opt("content");
                    if (TextUtils.isEmpty(m.imageBase64)) {
                        if (prevContent instanceof String) {
                            prev.put("content", ((String) prevContent) + "\n\n" + (m.text != null ? m.text : ""));
                            continue;
                        } else if (prevContent instanceof JSONArray && !TextUtils.isEmpty(m.text)) {
                            ((JSONArray) prevContent).put(new JSONObject().put("type", "text").put("text", m.text));
                            continue;
                        }
                    } else {
                        JSONArray mergedArr;
                        if (prevContent instanceof JSONArray) {
                            mergedArr = (JSONArray) prevContent;
                        } else {
                            mergedArr = new JSONArray();
                            String pText = prevContent instanceof String ? (String) prevContent : "";
                            if (!TextUtils.isEmpty(pText)) {
                                mergedArr.put(new JSONObject().put("type", "text").put("text", pText));
                            }
                            prev.put("content", mergedArr);
                        }
                        if (!TextUtils.isEmpty(m.text)) {
                            mergedArr.put(new JSONObject().put("type", "text").put("text", m.text));
                        }
                        String mime = !TextUtils.isEmpty(m.imageMime) ? m.imageMime : "image/jpeg";
                        mergedArr.put(new JSONObject().put("type", "image_url")
                                .put("image_url", new JSONObject().put("url", "data:" + mime + ";base64," + m.imageBase64)));
                        continue;
                    }
                }
            }
            JSONObject obj = new JSONObject();
            obj.put("role", role);
            if (!TextUtils.isEmpty(m.imageBase64)) {
                JSONArray contentArr = new JSONArray();
                if (!TextUtils.isEmpty(m.text)) {
                    contentArr.put(new JSONObject().put("type", "text").put("text", m.text));
                }
                String mime = !TextUtils.isEmpty(m.imageMime) ? m.imageMime : "image/jpeg";
                JSONObject imgUrl = new JSONObject().put("url", "data:" + mime + ";base64," + m.imageBase64);
                contentArr.put(new JSONObject().put("type", "image_url").put("image_url", imgUrl));
                obj.put("content", contentArr);
            } else {
                obj.put("content", m.text);
            }
            msgs.put(obj);
        }
        // Strict OpenAI-compatible providers reject [system, assistant, ...] after /compact checkpoints
        int firstNonSys = -1;
        for (int i = 0; i < msgs.length(); i++) {
            JSONObject mo = msgs.optJSONObject(i);
            if (mo != null && !"system".equals(mo.optString("role", ""))) {
                firstNonSys = i;
                break;
            }
        }
        if (firstNonSys >= 0) {
            JSONObject fObj = msgs.optJSONObject(firstNonSys);
            if (fObj != null && "assistant".equals(fObj.optString("role", ""))) {
                JSONArray patched = new JSONArray();
                for (int i = 0; i < firstNonSys; i++) patched.put(msgs.opt(i));
                patched.put(new JSONObject().put("role", "user").put("content", "Continue from the conversation checkpoint below."));
                for (int i = firstNonSys; i < msgs.length(); i++) patched.put(msgs.opt(i));
                msgs = patched;
            }
        }
        body.put("messages", msgs);

        if (AuraMcpClient.isBlockedSelfMcpUrl(urlStr)) {
            return new CallOutcome(false, 0, "", "Blocked internal AuraGram endpoint URL", "", 0L);
        }
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        ScheduledFuture<?> cancelWatch2 = watchCancel(conn, cancelled);
        try {
            conn.setRequestMethod("POST");
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(60000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("User-Agent", "AuraGram/45.7");
            if (!TextUtils.isEmpty(key.apiKey)) {
                conn.setRequestProperty("Authorization", "Bearer " + key.apiKey.trim());
            }
            if ("openrouter".equals(key.providerId)) {
                conn.setRequestProperty("HTTP-Referer", "https://github.com/cozgams/AuraGram");
                conn.setRequestProperty("X-Title", "AuraGram AI");
            }

            byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(payload);
            }

            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                String err = readAll(conn.getErrorStream());
                return new CallOutcome(false, code, "", extractShortError(code, err), "", parseRetryAfterMs(conn, code));
            }

            if (stream && streamListener != null) {
                StringBuilder full = new StringBuilder();
                StringBuilder reasoningFallback = new StringBuilder();
                StringBuilder rawFallback = new StringBuilder();
                boolean sawSse = false;
                try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        if (cancelled != null && cancelled.get()) break;
                        if (line.startsWith("data:")) {
                            sawSse = true;
                            String jsonStr = line.substring(5).trim();
                            if (jsonStr.isEmpty() || "[DONE]".equals(jsonStr)) continue;
                            try {
                                JSONObject chunk = new JSONObject(jsonStr);
                                String chunkErr = extractJsonErrorField(chunk);
                                if (!TextUtils.isEmpty(chunkErr) && full.length() == 0) {
                                    return new CallOutcome(false, extractJsonErrorCode(chunk, code), "", clipShortError(chunkErr));
                                }
                                JSONArray choices = chunk.optJSONArray("choices");
                                if (choices != null && choices.length() > 0) {
                                    JSONObject delta = choices.getJSONObject(0).optJSONObject("delta");
                                    if (delta != null) {
                                        if (!delta.isNull("content")) {
                                            String content = delta.optString("content", "");
                                            if (!content.isEmpty()) {
                                                int room = MAX_STREAM_CHARS - full.length();
                                                if (room <= 0) break;
                                                if (content.length() > room) {
                                                    content = content.substring(0, room);
                                                }
                                                full.append(content);
                                                final String d = content;
                                                final String acc = full.toString();
                                                MAIN.post(() -> streamListener.onDelta(d, acc));
                                                if (full.length() >= MAX_STREAM_CHARS) break;
                                            }
                                        }
                                        if (!delta.isNull("reasoning_content") && reasoningFallback.length() < MAX_REASONING_CHARS) {
                                            String rc = delta.optString("reasoning_content", "");
                                            if (!rc.isEmpty()) {
                                                int room = MAX_REASONING_CHARS - reasoningFallback.length();
                                                reasoningFallback.append(rc.length() > room ? rc.substring(0, room) : rc);
                                            }
                                        } else if (!delta.isNull("reasoning") && reasoningFallback.length() < MAX_REASONING_CHARS) {
                                            String rc = delta.optString("reasoning", "");
                                            if (!rc.isEmpty()) {
                                                int room = MAX_REASONING_CHARS - reasoningFallback.length();
                                                reasoningFallback.append(rc.length() > room ? rc.substring(0, room) : rc);
                                            }
                                        }
                                    }
                                }
                            } catch (Throwable ignore) {
                            }
                        } else if (!sawSse && rawFallback.length() < 262_144) {
                            rawFallback.append(line).append('\n');
                        }
                    }
                }
                if (cancelled != null && cancelled.get()) {
                    return new CallOutcome(false, 0, full.toString().trim(), "Cancelled by user.");
                }
                if (!sawSse && rawFallback.length() > 0) {
                    try {
                        JSONObject fbObj = new JSONObject(rawFallback.toString());
                        String fbErr = extractJsonErrorField(fbObj);
                        if (!TextUtils.isEmpty(fbErr)) {
                            return new CallOutcome(false, extractJsonErrorCode(fbObj, code), "", clipShortError(fbErr));
                        }
                        String parsed = extractOpenAiText(fbObj);
                        if (!parsed.isEmpty()) {
                            MAIN.post(() -> streamListener.onDelta(parsed, parsed));
                            return new CallOutcome(true, code, parsed.trim(), "");
                        }
                    } catch (Throwable ignore) {
                    }
                }
                String res = full.toString().trim();
                if (res.isEmpty()) {
                    return new CallOutcome(false, code, "", reasoningFallback.length() > 0
                            ? "Model hit token limit during reasoning"
                            : "Empty streamed response");
                }
                return new CallOutcome(true, code, res, "");
            } else {
                String raw = readAll(conn.getInputStream());
                JSONObject root = new JSONObject(raw);
                String bodyErr = extractJsonErrorField(root);
                if (!TextUtils.isEmpty(bodyErr)) {
                    return new CallOutcome(false, extractJsonErrorCode(root, code), "", clipShortError(bodyErr));
                }
                String text = extractOpenAiText(root).trim();
                if (text.isEmpty()) {
                    return new CallOutcome(false, code, "", "Empty response");
                }
                return new CallOutcome(true, code, text, "");
            }
        } finally {
            if (cancelWatch2 != null) cancelWatch2.cancel(false);
            conn.disconnect();
        }
    }

    private static int extractJsonErrorCode(JSONObject obj, int fallbackCode) {
        if (obj == null || !obj.has("error") || obj.isNull("error")) return fallbackCode;
        JSONObject errObj = obj.optJSONObject("error");
        if (errObj != null && errObj.has("code") && !errObj.isNull("code")) {
            int c = errObj.optInt("code", -1);
            if (c >= 400 && c < 600) return c;
            try {
                int parsed = Integer.parseInt(String.valueOf(errObj.opt("code")).trim());
                if (parsed >= 400 && parsed < 600) return parsed;
            } catch (Throwable ignore) {
            }
        }
        return fallbackCode;
    }

    private static String extractJsonErrorField(JSONObject obj) {
        if (obj == null || !obj.has("error") || obj.isNull("error")) return "";
        JSONObject errObj = obj.optJSONObject("error");
        if (errObj != null) {
            String msg = optJsonStr(errObj, "message", "");
            return !TextUtils.isEmpty(msg) ? msg : errObj.toString();
        }
        Object raw = obj.opt("error");
        if (raw instanceof String) return (String) raw;
        return raw != null ? String.valueOf(raw) : "";
    }

    private static String clipShortError(String err) {
        if (TextUtils.isEmpty(err)) return "Unknown API error";
        String clean = err.replaceAll("\\s+", " ").trim();
        return clean.length() > 90 ? clean.substring(0, 90) : clean;
    }

    private static String extractOpenAiText(JSONObject root) {
        JSONArray choices = root.optJSONArray("choices");
        if (choices != null && choices.length() > 0) {
            JSONObject first = choices.optJSONObject(0);
            if (first != null) {
                JSONObject msg = first.optJSONObject("message");
                if (msg != null) {
                    if (!msg.isNull("content")) {
                        Object rawC = msg.opt("content");
                        if (rawC instanceof String) {
                            String c = ((String) rawC);
                            if (!TextUtils.isEmpty(c)) return c;
                        } else if (rawC instanceof JSONArray) {
                            JSONArray arr = (JSONArray) rawC;
                            StringBuilder sb = new StringBuilder();
                            for (int i = 0; i < arr.length(); i++) {
                                JSONObject part = arr.optJSONObject(i);
                                String partText = optJsonStr(part, "text", "");
                                if (!TextUtils.isEmpty(partText)) {
                                    if (sb.length() > 0) sb.append("\n");
                                    sb.append(partText);
                                }
                            }
                            if (sb.length() > 0) return sb.toString();
                        } else if (rawC != null) {
                            String c = String.valueOf(rawC);
                            if (!TextUtils.isEmpty(c)) return c;
                        }
                    }
                    if (!msg.isNull("reasoning_content")) {
                        String r = msg.optString("reasoning_content", "");
                        if (!TextUtils.isEmpty(r)) return r;
                    } else if (!msg.isNull("reasoning")) {
                        String r = msg.optString("reasoning", "");
                        if (!TextUtils.isEmpty(r)) return r;
                    }
                }
                if (!first.isNull("text")) {
                    String t = first.optString("text", "");
                    if (!TextUtils.isEmpty(t)) return t;
                }
            }
        }
        return "";
    }

    private static String extractShortError(int code, String raw) {
        try {
            JSONObject o = new JSONObject(raw);
            JSONObject err = o.optJSONObject("error");
            if (err != null) {
                String m = optJsonStr(err, "message", "");
                if (!m.isEmpty()) {
                    if (m.length() > 80) m = m.substring(0, 80);
                    return "HTTP " + code + ": " + m;
                }
            }
        } catch (Throwable ignore) {
        }
        if (code == 401) return "HTTP 401 Invalid API Key";
        if (code == 403) return "HTTP 403 Forbidden / Key Blocked";
        if (code == 404) return "HTTP 404 Model Not Found";
        if (code == 429) return "HTTP 429 Rate Limit";
        return "HTTP " + code;
    }

    private static String readAll(InputStream is) {
        return readAllLimited(is, 262_144);
    }

    private static String readAllLimited(InputStream is, int maxChars) {
        if (is == null) return "";
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[8192];
            int n;
            while ((n = br.read(buf)) > 0) {
                sb.append(buf, 0, n);
                if (sb.length() > maxChars) break;
            }
            return sb.toString();
        } catch (Throwable e) {
            return "";
        }
    }
}
