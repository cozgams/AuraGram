package org.auragram;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.ApplicationLoader;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Modern JSON-RPC 2.0 Streamable-HTTP MCP Client (2025-03-26) for Aura AI:
 * - Supports keyless, Bearer API Key, Custom HTTP Header, and OAuth 2.1 + PKCE remote MCP servers
 * - Discovers tools with compact inputSchema parameter hints so AI calls tools accurately
 * - Searches the live Official MCP Registry (registry.modelcontextprotocol.io), filtered to mobile-compatible remotes
 */
public final class AuraMcpClient {

    private static final String PREFS = "auragram_mcp_servers";
    private static final String KEY_LIST = "servers_v1";
    private static final String KEY_PENDING_OAUTH = "pending_oauth_v1";
    private static final String MCP_KEY_ALIAS = "auragram_mcp_aes_v2";
    public static final String OAUTH_REDIRECT_URI = "auragram://mcp-oauth";
    private static final String REGISTRY_BASE = "https://registry.modelcontextprotocol.io/v0.1/servers";
    private static final Object OAUTH_REFRESH_LOCK = new Object();
    private static final long PENDING_OAUTH_TTL_MS = 15L * 60_000L;

    private static boolean isSafeOAuthUrl(String rawUrl) {
        if (TextUtils.isEmpty(rawUrl)) return false;
        if (!AuraCloudBrowserEngine.isSafePublicUrl(rawUrl)) return false;
        try {
            URL u = new URL(rawUrl.trim());
            String sch = u.getProtocol() != null ? u.getProtocol().toLowerCase(java.util.Locale.US) : "";
            if (!"https".equals(sch)) return false;
            if (!TextUtils.isEmpty(u.getUserInfo())) return false;
            String host = u.getHost();
            if (TextUtils.isEmpty(host)) return false;
            while (host.endsWith(".")) host = host.substring(0, host.length() - 1);
            if (TextUtils.isEmpty(host)) return false;
            String lh = host.toLowerCase(java.util.Locale.US);
            if ("localhost".equals(lh) || lh.endsWith(".localhost") || lh.endsWith(".local") || lh.endsWith(".internal")) return false;
            InetAddress[] addrs = InetAddress.getAllByName(host);
            if (addrs == null || addrs.length == 0) return false;
            for (InetAddress a : addrs) {
                if (!AuraAiWorkspace.isPublicAddress(a)) return false;
            }
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    private static final ExecutorService EXEC = Executors.newFixedThreadPool(3);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ConcurrentHashMap<String, CachedSession> SESSION_CACHE = new ConcurrentHashMap<>();
    private static final AtomicInteger RPC_ID = new AtomicInteger(1);

    public interface ServerChangeListener {
        void onServersChanged();
    }

    private static final java.util.Set<ServerChangeListener> CHANGE_LISTENERS =
            java.util.Collections.newSetFromMap(new ConcurrentHashMap<>());

    public static void addServerChangeListener(ServerChangeListener l) {
        if (l != null) CHANGE_LISTENERS.add(l);
    }

    public static void removeServerChangeListener(ServerChangeListener l) {
        if (l != null) CHANGE_LISTENERS.remove(l);
    }

    private static void notifyServersChanged() {
        if (CHANGE_LISTENERS.isEmpty()) return;
        MAIN.post(() -> {
            for (ServerChangeListener l : new ArrayList<>(CHANGE_LISTENERS)) {
                try {
                    l.onServersChanged();
                } catch (Throwable ignore) {
                }
            }
        });
    }

    private static String optJsonStr(JSONObject o, String key, String def) {
        if (o == null || !o.has(key) || o.isNull(key)) return def;
        String v = o.optString(key, def);
        return TextUtils.isEmpty(v) ? def : v;
    }

    private static final class CachedSession {
        final String id;
        final long expiresMs;

        CachedSession(String id, long expiresMs) {
            this.id = id;
            this.expiresMs = expiresMs;
        }
    }

    public static final String[][] FREE_PRESETS = new String[][]{
            {"DeepWiki MCP", "https://mcp.deepwiki.com/mcp", "Ask questions about any public GitHub repo (free, no key)"},
            {"Cloudflare Docs MCP", "https://docs.mcp.cloudflare.com/mcp", "Search official Cloudflare Workers/D1/Pages docs (free, no key)"},
            {"Context7 Coding Docs", "https://mcp.context7.com/mcp", "Up-to-date docs for React, Android, Python, JS libraries (free, no key)"},
            {"HuggingFace MCP", "https://huggingface.co/mcp", "Search HF models, datasets, Spaces & papers (free, no key)"},
            {"Exa AI Search MCP", "https://mcp.exa.ai/mcp", "Neural web & code search for AI agents (free, no key)"},
            {"AgentApiGate Research", "https://mcp.agentapigate.ai/mcp", "GitHub trending, HuggingFace models & arXiv search (free, no key)"}
    };

    public static final class McpResource {
        public String uri;
        public String name;
        public String description;
        public String mimeType;

        public McpResource(String uri, String name, String description, String mimeType) {
            this.uri = uri != null ? uri : "";
            this.name = name != null ? name : "";
            this.description = description != null ? description : "";
            this.mimeType = mimeType != null ? mimeType : "";
        }
    }

    public static final class McpPrompt {
        public String name;
        public String description;
        public String argsSummary;

        public McpPrompt(String name, String description, String argsSummary) {
            this.name = name != null ? name : "";
            this.description = description != null ? description : "";
            this.argsSummary = argsSummary != null ? argsSummary : "";
        }
    }

    public static final class McpTool {
        public String name;
        public String description;
        public String inputSchemaSummary;

        public McpTool(String name, String description) {
            this(name, description, "");
        }

        public McpTool(String name, String description, String inputSchemaSummary) {
            this.name = name;
            this.description = description != null ? description : "";
            this.inputSchemaSummary = inputSchemaSummary != null ? inputSchemaSummary : "";
        }
    }

    public static final class McpServer {
        public String id;
        public String name;
        public String url;
        public String authToken;
        public String authType = "none"; // "none", "bearer", "header", "oauth"
        public String customHeaderName = "";
        public String refreshToken = "";
        public String tokenEndpoint = "";
        public String clientId = "";
        public String clientSecret = "";
        public String description = "";
        public String category = "";
        public int accentColor = 0xFF1E88E5;
        public boolean enabled = true;
        public String lastStatus = "Not tested";
        public List<McpTool> tools = new ArrayList<>();
        public List<McpResource> resources = new ArrayList<>();
        public List<McpPrompt> prompts = new ArrayList<>();

        public JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("name", name != null ? name : "");
            o.put("url", url != null ? url : "");
            o.put("authToken", authToken != null ? authToken : "");
            o.put("authType", authType != null ? authType : "none");
            o.put("customHeaderName", customHeaderName != null ? customHeaderName : "");
            o.put("refreshToken", refreshToken != null ? refreshToken : "");
            o.put("tokenEndpoint", tokenEndpoint != null ? tokenEndpoint : "");
            o.put("clientId", clientId != null ? clientId : "");
            o.put("clientSecret", clientSecret != null ? clientSecret : "");
            o.put("description", description != null ? description : "");
            o.put("category", category != null ? category : "");
            o.put("accentColor", accentColor);
            o.put("enabled", enabled);
            o.put("lastStatus", lastStatus != null ? lastStatus : "Not tested");
            JSONArray tArr = new JSONArray();
            for (McpTool t : tools) {
                tArr.put(new JSONObject()
                        .put("name", t.name)
                        .put("description", t.description)
                        .put("schema", t.inputSchemaSummary));
            }
            o.put("tools", tArr);
            JSONArray rArr = new JSONArray();
            for (McpResource r : resources) {
                rArr.put(new JSONObject()
                        .put("uri", r.uri)
                        .put("name", r.name)
                        .put("description", r.description)
                        .put("mimeType", r.mimeType));
            }
            o.put("resources", rArr);
            JSONArray pArr = new JSONArray();
            for (McpPrompt p : prompts) {
                pArr.put(new JSONObject()
                        .put("name", p.name)
                        .put("description", p.description)
                        .put("args", p.argsSummary));
            }
            o.put("prompts", pArr);
            return o;
        }

        public static McpServer fromJson(JSONObject o) {
            McpServer s = new McpServer();
            s.id = o.optString("id", UUID.randomUUID().toString());
            s.name = o.optString("name", "MCP Server");
            s.url = o.optString("url", "");
            s.authToken = o.optString("authToken", "");
            s.authType = o.optString("authType", TextUtils.isEmpty(s.authToken) ? "none" : "bearer");
            s.customHeaderName = o.optString("customHeaderName", "");
            s.refreshToken = optJsonStr(o, "refreshToken", "");
            s.tokenEndpoint = optJsonStr(o, "tokenEndpoint", "");
            s.clientId = optJsonStr(o, "clientId", "");
            s.clientSecret = optJsonStr(o, "clientSecret", "");
            s.description = optJsonStr(o, "description", "");
            s.category = o.optString("category", "");
            s.accentColor = o.optInt("accentColor", 0xFF1E88E5);
            s.enabled = o.optBoolean("enabled", true);
            s.lastStatus = o.optString("lastStatus", "Not tested");
            JSONArray tArr = o.optJSONArray("tools");
            if (tArr != null) {
                for (int i = 0; i < tArr.length(); i++) {
                    JSONObject t = tArr.optJSONObject(i);
                    if (t != null) {
                        s.tools.add(new McpTool(
                                t.optString("name", ""),
                                t.optString("description", ""),
                                t.optString("schema", "")
                        ));
                    }
                }
            }
            JSONArray rArr = o.optJSONArray("resources");
            if (rArr != null) {
                for (int i = 0; i < rArr.length(); i++) {
                    JSONObject r = rArr.optJSONObject(i);
                    if (r != null) {
                        s.resources.add(new McpResource(
                                r.optString("uri", ""),
                                r.optString("name", ""),
                                r.optString("description", ""),
                                r.optString("mimeType", "")
                        ));
                    }
                }
            }
            JSONArray pArr = o.optJSONArray("prompts");
            if (pArr != null) {
                for (int i = 0; i < pArr.length(); i++) {
                    JSONObject p = pArr.optJSONObject(i);
                    if (p != null) {
                        s.prompts.add(new McpPrompt(
                                p.optString("name", ""),
                                p.optString("description", ""),
                                p.optString("args", "")
                        ));
                    }
                }
            }
            return s;
        }
    }

    public static final class RegistryItem {
        public String idName;
        public String title;
        public String description;
        public String remoteUrl;
        public String websiteUrl;
        public String version;
    }

    public interface DiscoverCallback {
        void onDone(boolean ok, String summary, List<McpTool> tools);
    }

    public interface BatchTestCallback {
        void onDone(int okCount, int totalCount, String summaryReport);
    }

    public interface CallToolCallback {
        void onResult(String output);
    }

    public interface RegistryCallback {
        void onDone(boolean ok, String error, List<RegistryItem> items);
    }

    public interface OAuthStartCallback {
        void onLaunchedBrowser();
        void onNeedsManualKey(String reason);
    }

    public interface OAuthDoneCallback {
        void onComplete(boolean ok, String message, McpServer server);
    }

    private AuraMcpClient() {
    }

    private static SharedPreferences prefs(Context ctx) {
        Context app = ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
        return app != null ? app.getSharedPreferences(PREFS, Context.MODE_PRIVATE) : null;
    }

    private static synchronized List<McpServer> loadServersOrNull(Context ctx) {
        SharedPreferences p = prefs(ctx);
        if (p == null) return null;
        String raw = AuraSecretStore.readPrefSecret(p, KEY_LIST, MCP_KEY_ALIAS);
        if (raw == null) return null;
        List<McpServer> list = new ArrayList<>();
        if (raw.isEmpty()) return list;
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                list.add(McpServer.fromJson(arr.getJSONObject(i)));
            }
        } catch (Throwable ignore) {
        }
        return list;
    }

    public static synchronized List<McpServer> loadServers(Context ctx) {
        List<McpServer> list = loadServersOrNull(ctx);
        return list != null ? list : new ArrayList<>();
    }

    public static synchronized void saveServers(Context ctx, List<McpServer> list) {
        saveServers(ctx, list, true);
    }

    private static synchronized void saveServers(Context ctx, List<McpServer> list, boolean clearSessionCache) {
        SharedPreferences p = prefs(ctx);
        if (p == null) return;
        try {
            JSONArray arr = new JSONArray();
            for (McpServer s : list) arr.put(s.toJson());
            AuraSecretStore.writePrefSecret(p, KEY_LIST, MCP_KEY_ALIAS, arr.toString());
            if (clearSessionCache) SESSION_CACHE.clear();
        } catch (Throwable ignore) {
        }
    }

    public static synchronized void upsertServer(Context ctx, McpServer server) {
        List<McpServer> list = loadServersOrNull(ctx);
        if (list == null) return;
        if (TextUtils.isEmpty(server.id)) server.id = UUID.randomUUID().toString();
        String normUrl = server.url != null ? server.url.trim().toLowerCase(java.util.Locale.US) : "";
        boolean replaced = false;
        for (int i = list.size() - 1; i >= 0; i--) {
            McpServer cur = list.get(i);
            String curUrl = cur.url != null ? cur.url.trim().toLowerCase(java.util.Locale.US) : "";
            boolean sameId = server.id.equals(cur.id);
            boolean sameUrl = !normUrl.isEmpty() && normUrl.equals(curUrl);
            if (sameId || sameUrl) {
                boolean credsChanged = !TextUtils.equals(cur.url, server.url)
                        || !TextUtils.equals(cur.authType, server.authType)
                        || !TextUtils.equals(cur.authToken, server.authToken)
                        || !TextUtils.equals(cur.customHeaderName, server.customHeaderName);
                if (credsChanged) {
                    if (!TextUtils.isEmpty(cur.url)) SESSION_CACHE.remove(cur.url.trim());
                    if (!TextUtils.isEmpty(server.url)) SESSION_CACHE.remove(server.url.trim());
                }
                if (!replaced) {
                    if (!sameId && !TextUtils.isEmpty(cur.id)) server.id = cur.id;
                    list.set(i, server);
                    replaced = true;
                } else {
                    list.remove(i);
                }
            }
        }
        if (!replaced) list.add(server);
        saveServers(ctx, list, false);
        notifyServersChanged();
    }

    /** Updates an existing server entry only if it has not been deleted while an async test was in flight. */
    public static synchronized void updateServerIfExists(Context ctx, McpServer server) {
        if (ctx == null || server == null || TextUtils.isEmpty(server.id)) return;
        List<McpServer> list = loadServersOrNull(ctx);
        if (list == null) return;
        for (int i = 0; i < list.size(); i++) {
            if (server.id.equals(list.get(i).id)) {
                list.set(i, server);
                saveServers(ctx, list, false);
                return;
            }
        }
    }

    /** Field-scoped discovery update so async tests never clobber concurrent auth/URL/enabled edits. */
    public static synchronized void updateDiscoveryState(
            Context ctx,
            String serverId,
            String lastStatus,
            List<McpTool> tools,
            List<McpResource> resources,
            List<McpPrompt> prompts
    ) {
        if (ctx == null || TextUtils.isEmpty(serverId)) return;
        List<McpServer> list = loadServersOrNull(ctx);
        if (list == null) return;
        for (McpServer cur : list) {
            if (serverId.equals(cur.id)) {
                if (lastStatus != null) cur.lastStatus = lastStatus;
                if (tools != null) cur.tools = new ArrayList<>(tools);
                if (resources != null) cur.resources = new ArrayList<>(resources);
                if (prompts != null) cur.prompts = new ArrayList<>(prompts);
                saveServers(ctx, list, false);
                notifyServersChanged();
                return;
            }
        }
    }

    /** Field-scoped OAuth token update so token refreshes never clobber concurrent metadata edits. */
    public static synchronized void updateOAuthTokens(Context ctx, String serverId, String authToken, String refreshToken) {
        if (ctx == null || TextUtils.isEmpty(serverId)) return;
        List<McpServer> list = loadServersOrNull(ctx);
        if (list == null) return;
        for (McpServer cur : list) {
            if (serverId.equals(cur.id)) {
                if (!TextUtils.isEmpty(authToken)) cur.authToken = authToken;
                if (!TextUtils.isEmpty(refreshToken)) cur.refreshToken = refreshToken;
                if (!TextUtils.isEmpty(cur.url)) SESSION_CACHE.remove(cur.url.trim());
                saveServers(ctx, list, false);
                return;
            }
        }
    }

    public static synchronized void deleteServer(Context ctx, String id) {
        List<McpServer> list = loadServersOrNull(ctx);
        if (list == null) return;
        for (int i = list.size() - 1; i >= 0; i--) {
            if (id.equals(list.get(i).id)) {
                String u = list.get(i).url;
                if (!TextUtils.isEmpty(u)) SESSION_CACHE.remove(u.trim());
                list.remove(i);
            }
        }
        saveServers(ctx, list, false);
        notifyServersChanged();
    }

    public static McpServer findByUrl(Context ctx, String url) {
        if (TextUtils.isEmpty(url)) return null;
        String clean = url.trim();
        for (McpServer s : loadServers(ctx)) {
            if (s.url != null && clean.equalsIgnoreCase(s.url.trim())) return s;
        }
        return null;
    }

    public static int countActiveTools(Context ctx) {
        int n = 0;
        for (McpServer s : loadServers(ctx)) {
            if (s.enabled) n += s.tools.size();
        }
        return n;
    }

    public static int countEnabledServers(Context ctx) {
        int n = 0;
        for (McpServer s : loadServers(ctx)) {
            if (s.enabled) n++;
        }
        return n;
    }

    public static void discoverToolsAsync(Context ctx, McpServer server, DiscoverCallback cb) {
        final Context app = ctx.getApplicationContext();
        EXEC.execute(() -> {
            try {
                discoverToolsInternal(app, server, true, cb);
            } catch (Throwable e) {
                String err = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                if (err.length() > 80) err = err.substring(0, 80);
                server.lastStatus = "Error: " + err;
                updateDiscoveryState(app, server.id, server.lastStatus, null, null, null);
                final String finalErr = server.lastStatus;
                if (cb != null) MAIN.post(() -> cb.onDone(false, finalErr, server.tools));
            }
        });
    }

    private static void discoverToolsInternal(Context app, McpServer server, boolean allowRefresh, DiscoverCallback cb) throws Exception {
        try {
            JSONObject initParams = new JSONObject();
            initParams.put("protocolVersion", "2025-03-26");
            initParams.put("capabilities", new JSONObject());
            initParams.put("clientInfo", new JSONObject().put("name", "AuraGram").put("version", "13.4.6"));
            String sessionId = sendRpcGetSession(server, "initialize", initParams);
            sendNotificationQuiet(server, "notifications/initialized", sessionId);
            if (!TextUtils.isEmpty(sessionId) && !TextUtils.isEmpty(server.url)) {
                SESSION_CACHE.put(server.url.trim(), new CachedSession(sessionId, System.currentTimeMillis() + 300_000L));
            }

            List<McpTool> discovered = new ArrayList<>();
            String cursor = "";
            for (int page = 0; page < 5; page++) {
                JSONObject lp = new JSONObject();
                if (!TextUtils.isEmpty(cursor)) lp.put("cursor", cursor);
                JSONObject res = sendRpc(server, "tools/list", lp, sessionId);
                JSONObject rpcErr = res.optJSONObject("error");
                if (rpcErr != null) {
                    throw new Exception("MCP tools/list error: " + rpcErr.optString("message", rpcErr.toString()));
                }
                JSONObject result = res.optJSONObject("result");
                if (result == null) break;
                JSONArray arr = result.optJSONArray("tools");
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject t = arr.getJSONObject(i);
                        String name = optJsonStr(t, "name", "");
                        String desc = optJsonStr(t, "description", "");
                        String schemaSummary = summarizeSchema(t.optJSONObject("inputSchema"));
                        if (!name.isEmpty()) discovered.add(new McpTool(name, desc, schemaSummary));
                    }
                }
                cursor = optJsonStr(result, "nextCursor", "");
                if (TextUtils.isEmpty(cursor)) break;
            }
            server.tools = discovered;

            // Quietly probe optional MCP Resources & Prompts capabilities
            List<McpResource> discResources = new ArrayList<>();
            try {
                JSONObject rRes = sendRpc(server, "resources/list", new JSONObject(), sessionId);
                JSONObject rResult = rRes != null && rRes.optJSONObject("error") == null ? rRes.optJSONObject("result") : null;
                JSONArray rArr = rResult != null ? rResult.optJSONArray("resources") : null;
                if (rArr != null) {
                    for (int i = 0; i < Math.min(30, rArr.length()); i++) {
                        JSONObject item = rArr.optJSONObject(i);
                        if (item == null) continue;
                        String uri = optJsonStr(item, "uri", "");
                        if (!uri.isEmpty()) {
                            discResources.add(new McpResource(
                                    uri,
                                    optJsonStr(item, "name", uri),
                                    optJsonStr(item, "description", ""),
                                    optJsonStr(item, "mimeType", "")));
                        }
                    }
                }
            } catch (Throwable ignore) {
            }
            server.resources = discResources;

            List<McpPrompt> discPrompts = new ArrayList<>();
            try {
                JSONObject pRes = sendRpc(server, "prompts/list", new JSONObject(), sessionId);
                JSONObject pResult = pRes != null && pRes.optJSONObject("error") == null ? pRes.optJSONObject("result") : null;
                JSONArray pArr = pResult != null ? pResult.optJSONArray("prompts") : null;
                if (pArr != null) {
                    for (int i = 0; i < Math.min(30, pArr.length()); i++) {
                        JSONObject item = pArr.optJSONObject(i);
                        if (item == null) continue;
                        String pName = optJsonStr(item, "name", "");
                        if (!pName.isEmpty()) {
                            discPrompts.add(new McpPrompt(
                                    pName,
                                    optJsonStr(item, "description", ""),
                                    summarizePromptArgs(item.optJSONArray("arguments"))));
                        }
                    }
                }
            } catch (Throwable ignore) {
            }
            server.prompts = discPrompts;

            StringBuilder st = new StringBuilder("Connected \u00B7 ").append(discovered.size()).append(" tools");
            if (!discResources.isEmpty()) st.append(" \u00B7 ").append(discResources.size()).append(" res");
            if (!discPrompts.isEmpty()) st.append(" \u00B7 ").append(discPrompts.size()).append(" prompts");
            server.lastStatus = st.toString();
            updateDiscoveryState(app, server.id, server.lastStatus, discovered, discResources, discPrompts);
            final String summary = server.lastStatus;
            if (cb != null) MAIN.post(() -> cb.onDone(true, summary, discovered));
        } catch (Exception e) {
            if (allowRefresh && e.getMessage() != null && e.getMessage().contains("HTTP 401")
                    && tryRefreshOAuthTokenSync(app, server)) {
                discoverToolsInternal(app, server, false, cb);
                return;
            }
            throw e;
        }
    }

    private static String summarizeSchema(JSONObject schema) {
        if (schema == null) return "";
        JSONObject props = schema.optJSONObject("properties");
        if (props == null || props.length() == 0) return "";
        Set<String> req = new HashSet<>();
        JSONArray reqArr = schema.optJSONArray("required");
        if (reqArr != null) {
            for (int i = 0; i < reqArr.length(); i++) {
                req.add(reqArr.optString(i, ""));
            }
        }
        StringBuilder sb = new StringBuilder();
        Iterator<String> keys = props.keys();
        int count = 0;
        while (keys.hasNext() && count < 6) {
            String k = keys.next();
            JSONObject def = props.optJSONObject(k);
            String type = def != null ? def.optString("type", "any") : "any";
            if (sb.length() > 0) sb.append(", ");
            sb.append(k).append(req.contains(k) ? "*" : "").append(":").append(type);
            count++;
        }
        if (keys.hasNext()) sb.append(", ...");
        return sb.toString();
    }

    private static String summarizePromptArgs(JSONArray args) {
        if (args == null || args.length() == 0) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(5, args.length()); i++) {
            JSONObject a = args.optJSONObject(i);
            if (a == null) continue;
            String n = a.optString("name", "");
            if (n.isEmpty()) continue;
            if (sb.length() > 0) sb.append(", ");
            sb.append(n);
            if (a.optBoolean("required", false)) sb.append("*");
        }
        return sb.toString();
    }

    public static void testAllServersAsync(Context ctx, BatchTestCallback cb) {
        final Context app = ctx.getApplicationContext();
        EXEC.execute(() -> {
            List<McpServer> enabled = new ArrayList<>();
            for (McpServer s : loadServers(app)) {
                if (s.enabled) enabled.add(s);
            }
            if (enabled.isEmpty()) {
                if (cb != null) MAIN.post(() -> cb.onDone(0, 0, "No enabled MCP connectors to test."));
                return;
            }
            StringBuilder report = new StringBuilder();
            int okCount = 0;
            for (McpServer s : enabled) {
                try {
                    discoverToolsInternal(app, s, true, null);
                    okCount++;
                    report.append("\u2713 ").append(s.name).append(": ").append(s.lastStatus).append("\n");
                } catch (Throwable e) {
                    String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                    if (msg.length() > 70) msg = msg.substring(0, 70);
                    s.lastStatus = "Error: " + msg;
                    updateDiscoveryState(app, s.id, s.lastStatus, null, null, null);
                    report.append("\u2717 ").append(s.name).append(": ").append(s.lastStatus).append("\n");
                }
            }
            final int fOk = okCount;
            final int fTot = enabled.size();
            final String fRep = report.toString().trim();
            if (cb != null) MAIN.post(() -> cb.onDone(fOk, fTot, fRep));
        });
    }

    public static void callToolAsync(Context ctx, String serverNameOrId, String toolName, JSONObject args, CallToolCallback cb) {
        final Context app = ctx.getApplicationContext();
        EXEC.execute(() -> {
            String out = callToolSync(app, serverNameOrId, toolName, args);
            if (cb != null) MAIN.post(() -> cb.onResult(out));
        });
    }

    public static String callToolSync(Context ctx, String serverNameOrId, String toolName, JSONObject args) {
        try {
            JSONObject params = new JSONObject();
            params.put("name", toolName);
            params.put("arguments", args != null ? args : new JSONObject());
            RpcOutcome out = executeServerRpcInternal(ctx, serverNameOrId, "tools/call", params, true);
            if (out.error != null) return out.error;
            JSONObject result = out.result;
            if (result == null) return "{}";
            boolean isErr = result.optBoolean("isError", false);
            StringBuilder sb = new StringBuilder();
            JSONArray content = result.optJSONArray("content");
            if (content != null) {
                for (int i = 0; i < content.length(); i++) {
                    JSONObject item = content.optJSONObject(i);
                    if (item == null) continue;
                    String txt = optJsonStr(item, "text", "");
                    if (txt.isEmpty() && item.optJSONObject("resource") != null) {
                        txt = optJsonStr(item.optJSONObject("resource"), "text", "");
                    }
                    if (!txt.isEmpty()) {
                        if (sb.length() > 0) sb.append("\n");
                        sb.append(txt);
                    }
                }
            }
            if (sb.length() == 0 && result.has("structuredContent") && !result.isNull("structuredContent")) {
                sb.append(result.opt("structuredContent").toString());
            }
            String outStr = sb.length() > 0 ? sb.toString() : result.toString();
            return isErr ? ("MCP_ERROR: " + outStr) : outStr;
        } catch (Throwable e) {
            return "MCP_ERROR: " + e.getMessage();
        }
    }

    public static String listResourcesSync(Context ctx, String serverNameOrId) {
        McpServer target = findEnabledServer(ctx, serverNameOrId);
        if (target == null) return "MCP_ERROR: Server not found or disabled: " + serverNameOrId;
        try {
            RpcOutcome out = executeServerRpcInternal(ctx, serverNameOrId, "resources/list", new JSONObject(), true);
            if (out.error != null) return out.error;
            JSONArray arr = out.result != null ? out.result.optJSONArray("resources") : null;
            List<McpResource> list = new ArrayList<>();
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject item = arr.optJSONObject(i);
                    if (item == null) continue;
                    String uri = optJsonStr(item, "uri", "");
                    if (!uri.isEmpty()) {
                        list.add(new McpResource(uri, optJsonStr(item, "name", uri),
                                optJsonStr(item, "description", ""), optJsonStr(item, "mimeType", "")));
                    }
                }
            }
            McpServer latest = findEnabledServer(ctx, serverNameOrId);
            if (latest != null) {
                updateDiscoveryState(ctx, latest.id, null, null, list, null);
            }
            String displayName = latest != null ? latest.name : target.name;
            if (list.isEmpty()) return "Server '" + displayName + "' exposes 0 resources.";
            StringBuilder sb = new StringBuilder("Resources on " + displayName + " (" + list.size() + "):\n");
            for (McpResource r : list) {
                sb.append("- ").append(r.uri);
                if (!TextUtils.isEmpty(r.name) && !r.name.equals(r.uri)) sb.append(" (").append(r.name).append(")");
                if (!TextUtils.isEmpty(r.description)) sb.append("\n  ").append(r.description);
                sb.append("\n");
            }
            return sb.toString().trim();
        } catch (Throwable e) {
            return "MCP_ERROR: " + e.getMessage();
        }
    }

    public static String readResourceSync(Context ctx, String serverNameOrId, String uri) {
        if (TextUtils.isEmpty(uri)) return "MCP_ERROR: Resource URI is required.";
        try {
            RpcOutcome out = executeServerRpcInternal(ctx, serverNameOrId, "resources/read",
                    new JSONObject().put("uri", uri.trim()), true);
            if (out.error != null) return out.error;
            if (out.result == null) return "(Empty resource)";
            JSONArray contents = out.result.optJSONArray("contents");
            if (contents != null && contents.length() > 0) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < contents.length(); i++) {
                    JSONObject c = contents.optJSONObject(i);
                    if (c == null) continue;
                    String txt = optJsonStr(c, "text", "");
                    if (!txt.isEmpty()) {
                        if (sb.length() > 0) sb.append("\n");
                        sb.append(txt);
                    } else if (!TextUtils.isEmpty(optJsonStr(c, "blob", ""))) {
                        sb.append("[Binary blob: ").append(optJsonStr(c, "mimeType", "application/octet-stream")).append("]");
                    }
                }
                if (sb.length() > 0) return sb.toString();
            }
            return out.result.toString();
        } catch (Throwable e) {
            return "MCP_ERROR: " + e.getMessage();
        }
    }

    public static String listPromptsSync(Context ctx, String serverNameOrId) {
        McpServer target = findEnabledServer(ctx, serverNameOrId);
        if (target == null) return "MCP_ERROR: Server not found or disabled: " + serverNameOrId;
        try {
            RpcOutcome out = executeServerRpcInternal(ctx, serverNameOrId, "prompts/list", new JSONObject(), true);
            if (out.error != null) return out.error;
            JSONArray arr = out.result != null ? out.result.optJSONArray("prompts") : null;
            List<McpPrompt> list = new ArrayList<>();
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject item = arr.optJSONObject(i);
                    if (item == null) continue;
                    String n = optJsonStr(item, "name", "");
                    if (!n.isEmpty()) {
                        list.add(new McpPrompt(n, optJsonStr(item, "description", ""),
                                summarizePromptArgs(item.optJSONArray("arguments"))));
                    }
                }
            }
            McpServer latest = findEnabledServer(ctx, serverNameOrId);
            if (latest != null) {
                updateDiscoveryState(ctx, latest.id, null, null, null, list);
            }
            String displayName = latest != null ? latest.name : target.name;
            if (list.isEmpty()) return "Server '" + displayName + "' exposes 0 prompts.";
            StringBuilder sb = new StringBuilder("Prompts on " + displayName + " (" + list.size() + "):\n");
            for (McpPrompt p : list) {
                sb.append("- ").append(p.name);
                if (!TextUtils.isEmpty(p.argsSummary)) sb.append("(").append(p.argsSummary).append(")");
                if (!TextUtils.isEmpty(p.description)) sb.append("\n  ").append(p.description);
                sb.append("\n");
            }
            return sb.toString().trim();
        } catch (Throwable e) {
            return "MCP_ERROR: " + e.getMessage();
        }
    }

    public static String getPromptSync(Context ctx, String serverNameOrId, String promptName, JSONObject args) {
        if (TextUtils.isEmpty(promptName)) return "MCP_ERROR: Prompt name is required.";
        try {
            JSONObject params = new JSONObject().put("name", promptName.trim());
            if (args != null && args.length() > 0) params.put("arguments", args);
            RpcOutcome out = executeServerRpcInternal(ctx, serverNameOrId, "prompts/get", params, true);
            if (out.error != null) return out.error;
            if (out.result == null) return "(Empty prompt)";
            JSONArray msgs = out.result.optJSONArray("messages");
            if (msgs != null && msgs.length() > 0) {
                StringBuilder sb = new StringBuilder();
                String desc = optJsonStr(out.result, "description", "");
                if (!desc.isEmpty()) sb.append(desc).append("\n\n");
                for (int i = 0; i < msgs.length(); i++) {
                    JSONObject m = msgs.optJSONObject(i);
                    if (m == null) continue;
                    String role = optJsonStr(m, "role", "user");
                    Object cObj = m.opt("content");
                    String txt = "";
                    if (cObj instanceof JSONObject) txt = optJsonStr((JSONObject) cObj, "text", cObj.toString());
                    else if (cObj != null) txt = String.valueOf(cObj);
                    sb.append("[").append(role).append("] ").append(txt).append("\n");
                }
                return sb.toString().trim();
            }
            return out.result.toString();
        } catch (Throwable e) {
            return "MCP_ERROR: " + e.getMessage();
        }
    }

    private static final class RpcOutcome {
        final JSONObject result;
        final String error;

        RpcOutcome(JSONObject result, String error) {
            this.result = result;
            this.error = error;
        }
    }

    private static McpServer findEnabledServer(Context ctx, String serverNameOrId) {
        if (TextUtils.isEmpty(serverNameOrId)) return null;
        for (McpServer s : loadServers(ctx)) {
            if (!s.enabled) continue;
            if (s.id.equals(serverNameOrId) || s.name.equalsIgnoreCase(serverNameOrId)
                    || sanitize(s.name).equalsIgnoreCase(serverNameOrId)) {
                return s;
            }
        }
        return null;
    }

    private static RpcOutcome executeServerRpcInternal(Context ctx, String serverNameOrId, String method, JSONObject params, boolean allowRefresh) {
        McpServer target = findEnabledServer(ctx, serverNameOrId);
        if (target == null) {
            return new RpcOutcome(null, "MCP_ERROR: Server not found or disabled: " + serverNameOrId);
        }
        String urlKey = target.url != null ? target.url.trim() : "";
        try {
            CachedSession cached = !TextUtils.isEmpty(urlKey) ? SESSION_CACHE.get(urlKey) : null;
            String sessionId = (cached != null && cached.expiresMs > System.currentTimeMillis()) ? cached.id : null;
            final boolean usedCachedSession = !TextUtils.isEmpty(sessionId);
            if (!usedCachedSession) {
                try {
                    JSONObject initParams = new JSONObject();
                    initParams.put("protocolVersion", "2025-03-26");
                    initParams.put("capabilities", new JSONObject());
                    initParams.put("clientInfo", new JSONObject().put("name", "AuraGram").put("version", "13.4.6"));
                    sessionId = sendRpcGetSession(target, "initialize", initParams);
                    sendNotificationQuiet(target, "notifications/initialized", sessionId);
                    if (!TextUtils.isEmpty(sessionId) && !TextUtils.isEmpty(urlKey)) {
                        SESSION_CACHE.put(urlKey, new CachedSession(sessionId, System.currentTimeMillis() + 300_000L));
                    }
                } catch (Throwable initErr) {
                    if (allowRefresh && initErr.getMessage() != null && initErr.getMessage().contains("HTTP 401")
                            && tryRefreshOAuthTokenSync(ctx, target)) {
                        return executeServerRpcInternal(ctx, serverNameOrId, method, params, false);
                    }
                }
            }
            JSONObject res;
            try {
                res = sendRpc(target, method, params != null ? params : new JSONObject(), sessionId);
            } catch (Throwable callErr) {
                String msg = callErr.getMessage();
                if (usedCachedSession && !TextUtils.isEmpty(urlKey) && isSessionExpiredError(msg)) {
                    SESSION_CACHE.remove(urlKey);
                    return executeServerRpcInternal(ctx, serverNameOrId, method, params, allowRefresh);
                }
                throw callErr;
            }
            JSONObject err = res.optJSONObject("error");
            if (err != null) {
                String errMsg = optJsonStr(err, "message", err.toString());
                if (usedCachedSession && !TextUtils.isEmpty(urlKey) && isSessionExpiredError(errMsg)) {
                    SESSION_CACHE.remove(urlKey);
                    return executeServerRpcInternal(ctx, serverNameOrId, method, params, allowRefresh);
                }
                return new RpcOutcome(null, "MCP_ERROR: " + errMsg);
            }
            return new RpcOutcome(res.optJSONObject("result"), null);
        } catch (Throwable e) {
            if (allowRefresh && e.getMessage() != null && e.getMessage().contains("HTTP 401")
                    && tryRefreshOAuthTokenSync(ctx, target)) {
                return executeServerRpcInternal(ctx, serverNameOrId, method, params, false);
            }
            return new RpcOutcome(null, "MCP_ERROR: " + e.getMessage());
        }
    }

    // ---- Official MCP Registry Search (Filtered Strictly to Phone-Compatible Streamable HTTP Remotes) ----
    public static void searchOfficialRegistryAsync(String query, RegistryCallback cb) {
        EXEC.execute(() -> {
            HttpURLConnection conn = null;
            try {
                StringBuilder urlStr = new StringBuilder(REGISTRY_BASE).append("?version=latest&limit=30");
                if (!TextUtils.isEmpty(query)) {
                    urlStr.append("&search=").append(URLEncoder.encode(query.trim(), "UTF-8"));
                }
                conn = (HttpURLConnection) new URL(urlStr.toString()).openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(12000);
                conn.setRequestProperty("User-Agent", "AuraGram/42.7");
                int code = conn.getResponseCode();
                String body = readBody(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream());
                if (code < 200 || code >= 300) {
                    throw new Exception("HTTP " + code);
                }
                JSONObject root = new JSONObject(body);
                JSONArray arr = root.optJSONArray("servers");
                List<RegistryItem> out = new ArrayList<>();
                Set<String> seenUrls = new HashSet<>();
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject wrap = arr.optJSONObject(i);
                        JSONObject sv = wrap != null ? wrap.optJSONObject("server") : null;
                        if (sv == null) continue;
                        JSONArray remotes = sv.optJSONArray("remotes");
                        if (remotes == null || remotes.length() == 0) continue;
                        String pickedUrl = "";
                        for (int r = 0; r < remotes.length(); r++) {
                            JSONObject rm = remotes.optJSONObject(r);
                            if (rm == null) continue;
                            String type = rm.optString("type", "");
                            String rUrl = rm.optString("url", "");
                            if (rUrl.startsWith("https://") && AuraCloudBrowserEngine.isSafePublicUrl(rUrl)
                                    && ("streamable-http".equalsIgnoreCase(type) || "http".equalsIgnoreCase(type))) {
                                pickedUrl = rUrl;
                                if ("streamable-http".equalsIgnoreCase(type)) break;
                            }
                        }
                        if (TextUtils.isEmpty(pickedUrl) || !seenUrls.add(pickedUrl)) continue;
                        RegistryItem item = new RegistryItem();
                        item.idName = optJsonStr(sv, "name", "");
                        String title = optJsonStr(sv, "title", "");
                        item.title = !TextUtils.isEmpty(title) ? title : humanizeRegistryName(item.idName);
                        item.description = optJsonStr(sv, "description", "Remote Streamable-HTTP MCP Server");
                        item.remoteUrl = pickedUrl;
                        item.websiteUrl = optJsonStr(sv, "websiteUrl", "");
                        item.version = optJsonStr(sv, "version", "1.0");
                        out.add(item);
                    }
                }
                if (cb != null) MAIN.post(() -> cb.onDone(true, "", out));
            } catch (Throwable e) {
                final String msg = e.getMessage() != null ? e.getMessage() : "Registry unavailable";
                if (cb != null) MAIN.post(() -> cb.onDone(false, msg, new ArrayList<>()));
            } finally {
                if (conn != null) conn.disconnect();
            }
        });
    }

    private static String humanizeRegistryName(String idName) {
        if (TextUtils.isEmpty(idName)) return "MCP Server";
        int slash = idName.lastIndexOf('/');
        String s = slash >= 0 && slash + 1 < idName.length() ? idName.substring(slash + 1) : idName;
        s = s.replace("-", " ").replace("_", " ").trim();
        if (s.isEmpty()) return "MCP Server";
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    // ---- OAuth 2.1 + PKCE Discovery & Browser Sign-In ----
    public static void startOAuthFlowAsync(Context ctx, McpServer server, OAuthStartCallback cb) {
        final Context app = ctx.getApplicationContext();
        EXEC.execute(() -> {
            try {
                if (server == null || !isSafeOAuthUrl(server.url)) {
                    if (cb != null) MAIN.post(() -> cb.onNeedsManualKey("OAuth requires a valid public https:// MCP server URL."));
                    return;
                }
                URL u = new URL(server.url.trim());
                String origin = u.getProtocol() + "://" + u.getAuthority();
                String authServerOrigin = origin;
                String rawPath = u.getPath();

                JSONObject pr = null;
                String wwwResourceMeta = probeResourceMetadataUrl(server.url.trim());
                if (!TextUtils.isEmpty(wwwResourceMeta) && isSafeOAuthUrl(wwwResourceMeta)) {
                    pr = fetchJsonQuiet(wwwResourceMeta);
                }
                if (pr == null && !TextUtils.isEmpty(rawPath) && !"/".equals(rawPath)) {
                    pr = fetchJsonQuiet(origin + "/.well-known/oauth-protected-resource" + rawPath);
                }
                if (pr == null) {
                    pr = fetchJsonQuiet(origin + "/.well-known/oauth-protected-resource");
                }
                String scopeStr = "";
                if (pr != null) {
                    JSONArray authServers = pr.optJSONArray("authorization_servers");
                    if (authServers != null && authServers.length() > 0 && !authServers.isNull(0)) {
                        String candOrigin = authServers.optString(0, "").trim().replaceAll("/+$", "");
                        if (!TextUtils.isEmpty(candOrigin) && !"null".equalsIgnoreCase(candOrigin) && isSafeOAuthUrl(candOrigin)) {
                            authServerOrigin = candOrigin;
                        }
                    }
                    scopeStr = joinScopes(pr.optJSONArray("scopes_supported"));
                }

                JSONObject asMeta = isSafeOAuthUrl(authServerOrigin) ? fetchAuthorizationServerMetadata(authServerOrigin) : null;
                if (asMeta == null) {
                    if (cb != null) MAIN.post(() -> cb.onNeedsManualKey("No public OAuth metadata found; paste API key or Bearer token instead."));
                    return;
                }
                if (TextUtils.isEmpty(scopeStr)) {
                    scopeStr = joinScopes(asMeta.optJSONArray("scopes_supported"));
                }

                String authEp = optJsonStr(asMeta, "authorization_endpoint", "");
                String tokenEp = optJsonStr(asMeta, "token_endpoint", "");
                String regEp = optJsonStr(asMeta, "registration_endpoint", "");
                if (!isSafeOAuthUrl(authEp) || !isSafeOAuthUrl(tokenEp)) {
                    if (cb != null) MAIN.post(() -> cb.onNeedsManualKey("OAuth endpoints unavailable or insecure; use API key or Bearer token."));
                    return;
                }

                String clientId = "";
                String clientSecret = "";
                if (!TextUtils.isEmpty(regEp) && isSafeOAuthUrl(regEp)) {
                    JSONObject regReq = new JSONObject();
                    regReq.put("client_name", "AuraGram Android");
                    regReq.put("redirect_uris", new JSONArray().put(OAUTH_REDIRECT_URI));
                    regReq.put("grant_types", new JSONArray().put("authorization_code").put("refresh_token"));
                    regReq.put("response_types", new JSONArray().put("code"));
                    regReq.put("token_endpoint_auth_method", "none");
                    JSONObject regRes = postJsonQuiet(regEp, regReq.toString());
                    if (regRes != null) {
                        clientId = optJsonStr(regRes, "client_id", "");
                        clientSecret = optJsonStr(regRes, "client_secret", "");
                    }
                }
                if (TextUtils.isEmpty(clientId)) {
                    if (cb != null) MAIN.post(() -> cb.onNeedsManualKey("Server does not allow open app registration; paste your API key or personal token."));
                    return;
                }

                String codeVerifier = generatePkceVerifier();
                String codeChallenge = generatePkceChallenge(codeVerifier);
                String state = UUID.randomUUID().toString().replace("-", "");

                if (TextUtils.isEmpty(server.id)) server.id = UUID.randomUUID().toString();
                server.tokenEndpoint = tokenEp;
                server.clientId = clientId;
                server.clientSecret = clientSecret;
                JSONObject pending = new JSONObject();
                pending.put("state", state);
                pending.put("clientId", clientId);
                pending.put("clientSecret", clientSecret);
                pending.put("tokenEndpoint", tokenEp);
                pending.put("codeVerifier", codeVerifier);
                pending.put("createdMs", System.currentTimeMillis());
                pending.put("server", server.toJson());
                SharedPreferences p = prefs(app);
                if (p != null) AuraSecretStore.writePrefSecret(p, KEY_PENDING_OAUTH, MCP_KEY_ALIAS, pending.toString());

                Uri.Builder authBuilder = Uri.parse(authEp).buildUpon()
                        .appendQueryParameter("response_type", "code")
                        .appendQueryParameter("client_id", clientId)
                        .appendQueryParameter("redirect_uri", OAUTH_REDIRECT_URI)
                        .appendQueryParameter("state", state)
                        .appendQueryParameter("code_challenge", codeChallenge)
                        .appendQueryParameter("code_challenge_method", "S256")
                        .appendQueryParameter("resource", server.url.trim());
                if (!TextUtils.isEmpty(scopeStr)) {
                    authBuilder.appendQueryParameter("scope", scopeStr);
                }
                Uri authUri = authBuilder.build();

                MAIN.post(() -> {
                    try {
                        Intent intent = new Intent(Intent.ACTION_VIEW, authUri);
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        app.startActivity(intent);
                        if (cb != null) cb.onLaunchedBrowser();
                    } catch (Throwable err) {
                        if (cb != null) cb.onNeedsManualKey("Could not open browser: " + err.getMessage());
                    }
                });
            } catch (Throwable e) {
                if (cb != null) MAIN.post(() -> cb.onNeedsManualKey("Use API key / Bearer token (" + e.getMessage() + ")"));
            }
        });
    }

    public static void handleOAuthCallbackAsync(Context ctx, Uri uri, OAuthDoneCallback cb) {
        final Context app = ctx.getApplicationContext();
        EXEC.execute(() -> {
            HttpURLConnection conn = null;
            SharedPreferences p = prefs(app);
            try {
                if (uri == null) throw new Exception("Missing redirect URI");
                String error = uri.getQueryParameter("error");
                String state = uri.getQueryParameter("state");
                String rawPending = p != null ? AuraSecretStore.readPrefSecret(p, KEY_PENDING_OAUTH, MCP_KEY_ALIAS) : "";
                if (rawPending == null) throw new Exception("Secure storage temporarily locked. Try again.");
                if (!TextUtils.isEmpty(error)) {
                    if (!TextUtils.isEmpty(rawPending) && !TextUtils.isEmpty(state)) {
                        try {
                            JSONObject pendErr = new JSONObject(rawPending);
                            if (state.equals(pendErr.optString("state", "")) && p != null) {
                                p.edit().remove(KEY_PENDING_OAUTH).apply();
                            }
                        } catch (Throwable ignore) {
                        }
                    }
                    throw new Exception("OAuth denied: " + error);
                }
                String code = uri.getQueryParameter("code");
                if (TextUtils.isEmpty(code) || TextUtils.isEmpty(state)) {
                    throw new Exception("Missing authorization code");
                }

                if (TextUtils.isEmpty(rawPending)) throw new Exception("No pending OAuth session");
                JSONObject pending = new JSONObject(rawPending);
                long createdMs = pending.optLong("createdMs", 0L);
                if (createdMs > 0L && (System.currentTimeMillis() - createdMs) > PENDING_OAUTH_TTL_MS) {
                    if (p != null) p.edit().remove(KEY_PENDING_OAUTH).apply();
                    throw new Exception("OAuth session expired. Please retry Connect.");
                }
                if (!state.equals(pending.optString("state", ""))) {
                    throw new Exception("OAuth state mismatch");
                }

                String tokenEp = pending.getString("tokenEndpoint");
                if (!isSafeOAuthUrl(tokenEp)) {
                    if (p != null) p.edit().remove(KEY_PENDING_OAUTH).apply();
                    throw new Exception("Insecure OAuth token endpoint");
                }
                String clientId = pending.getString("clientId");
                String clientSecret = optJsonStr(pending, "clientSecret", "");
                String verifier = pending.getString("codeVerifier");
                McpServer server = McpServer.fromJson(pending.getJSONObject("server"));
                if (!TextUtils.isEmpty(clientSecret)) {
                    server.clientSecret = clientSecret;
                }
                if (p != null) p.edit().remove(KEY_PENDING_OAUTH).apply();

                StringBuilder form = new StringBuilder();
                form.append("grant_type=authorization_code");
                form.append("&code=").append(URLEncoder.encode(code, "UTF-8"));
                form.append("&redirect_uri=").append(URLEncoder.encode(OAUTH_REDIRECT_URI, "UTF-8"));
                form.append("&client_id=").append(URLEncoder.encode(clientId, "UTF-8"));
                form.append("&code_verifier=").append(URLEncoder.encode(verifier, "UTF-8"));
                if (!TextUtils.isEmpty(clientSecret)) {
                    form.append("&client_secret=").append(URLEncoder.encode(clientSecret, "UTF-8"));
                }
                if (!TextUtils.isEmpty(server.url)) {
                    form.append("&resource=").append(URLEncoder.encode(server.url.trim(), "UTF-8"));
                }

                conn = (HttpURLConnection) new URL(tokenEp).openConnection();
                conn.setRequestMethod("POST");
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(12000);
                conn.setReadTimeout(15000);
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                conn.setRequestProperty("Accept", "application/json");
                conn.setRequestProperty("User-Agent", "AuraGram/42.7");
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(form.toString().getBytes(StandardCharsets.UTF_8));
                }
                int httpCode = conn.getResponseCode();
                String body = readBody(httpCode >= 200 && httpCode < 300 ? conn.getInputStream() : conn.getErrorStream());
                if (httpCode < 200 || httpCode >= 300) {
                    throw new Exception("Token exchange HTTP " + httpCode);
                }
                JSONObject tok = new JSONObject(body);
                String accessToken = optJsonStr(tok, "access_token", "");
                if (TextUtils.isEmpty(accessToken)) throw new Exception("Empty access_token");
                server.authType = "oauth";
                server.authToken = accessToken;
                server.refreshToken = optJsonStr(tok, "refresh_token", "");
                server.tokenEndpoint = tokenEp;
                server.clientId = clientId;
                server.enabled = true;
                upsertServer(app, server);
                if (p != null) p.edit().remove(KEY_PENDING_OAUTH).apply();

                discoverToolsAsync(app, server, (ok, summary, tools) -> {
                    if (cb != null) cb.onComplete(ok, server.name + ": " + summary, server);
                });
            } catch (Throwable e) {
                final String msg = e.getMessage() != null ? e.getMessage() : "OAuth failed";
                if (cb != null) MAIN.post(() -> cb.onComplete(false, msg, null));
            } finally {
                if (conn != null) conn.disconnect();
            }
        });
    }

    private static String generatePkceVerifier() {
        byte[] b = new byte[32];
        new SecureRandom().nextBytes(b);
        return Base64.encodeToString(b, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }

    private static String generatePkceChallenge(String verifier) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] digest = md.digest(verifier.getBytes(StandardCharsets.US_ASCII));
        return Base64.encodeToString(digest, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }

    private static String probeResourceMetadataUrl(String serverUrl) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(serverUrl).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(5000);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("Accept", "application/json, text/event-stream");
            conn.setRequestProperty("User-Agent", "AuraGram/42.7");
            int code = conn.getResponseCode();
            if (code == 401) {
                String wwwAuth = conn.getHeaderField("WWW-Authenticate");
                if (!TextUtils.isEmpty(wwwAuth)) {
                    java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                            "resource_metadata\\s*=\\s*\"([^\"]+)\"",
                            java.util.regex.Pattern.CASE_INSENSITIVE
                    ).matcher(wwwAuth);
                    if (m.find()) {
                        String rawMeta = m.group(1).trim();
                        return new URL(new URL(serverUrl), rawMeta).toString();
                    }
                }
            }
        } catch (Throwable ignore) {
        } finally {
            if (conn != null) conn.disconnect();
        }
        return "";
    }

    private static JSONObject fetchAuthorizationServerMetadata(String authServerUrl) {
        try {
            URL u = new URL(authServerUrl);
            String origin = u.getProtocol() + "://" + u.getAuthority();
            String path = u.getPath() != null ? u.getPath().replaceAll("/+$", "") : "";
            List<String> candidates = new ArrayList<>();
            if (!TextUtils.isEmpty(path) && !"/".equals(path)) {
                candidates.add(origin + "/.well-known/oauth-authorization-server" + path);
                candidates.add(origin + "/.well-known/openid-configuration" + path);
                candidates.add(origin + path + "/.well-known/openid-configuration");
            }
            candidates.add(origin + "/.well-known/oauth-authorization-server");
            candidates.add(origin + "/.well-known/openid-configuration");
            for (String url : candidates) {
                JSONObject obj = fetchJsonQuiet(url);
                if (obj != null) return obj;
            }
        } catch (Throwable ignore) {
        }
        return null;
    }

    private static boolean isSessionExpiredError(String msg) {
        if (TextUtils.isEmpty(msg)) return false;
        String lower = msg.toLowerCase(java.util.Locale.US);
        return lower.contains("http 404") || lower.contains("http 400")
                || lower.contains("session") || lower.contains("expired");
    }

    private static JSONObject fetchJsonQuiet(String urlStr) {
        String current = urlStr;
        for (int hop = 0; hop < 3; hop++) {
            if (!isSafeOAuthUrl(current)) return null;
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(current).openConnection();
                conn.setRequestMethod("GET");
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(6000);
                conn.setReadTimeout(8000);
                conn.setRequestProperty("Accept", "application/json");
                conn.setRequestProperty("User-Agent", "AuraGram/42.7");
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    if (TextUtils.isEmpty(loc)) return null;
                    current = new URL(new URL(current), loc).toString();
                    continue;
                }
                if (code >= 200 && code < 300) {
                    return new JSONObject(readBody(conn.getInputStream()));
                }
                return null;
            } catch (Throwable ignore) {
                return null;
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        return null;
    }

    private static JSONObject postJsonQuiet(String urlStr, String jsonBody) {
        if (!isSafeOAuthUrl(urlStr)) return null;
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod("POST");
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(8000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("User-Agent", "AuraGram/42.7");
            try (OutputStream os = conn.getOutputStream()) {
                os.write(jsonBody.getBytes(StandardCharsets.UTF_8));
            }
            if (conn.getResponseCode() >= 200 && conn.getResponseCode() < 300) {
                return new JSONObject(readBody(conn.getInputStream()));
            }
        } catch (Throwable ignore) {
        } finally {
            if (conn != null) conn.disconnect();
        }
        return null;
    }

    public static String sanitize(String s) {
        if (s == null) return "mcp";
        return s.toLowerCase().replaceAll("[^a-z0-9]+", "_").replaceAll("^_+|_+$", "");
    }

    private static String joinScopes(JSONArray arr) {
        if (arr == null || arr.length() == 0) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(8, arr.length()); i++) {
            String s = arr.optString(i, "").trim();
            if (!s.isEmpty()) {
                if (sb.length() > 0) sb.append(" ");
                sb.append(s);
            }
        }
        return sb.toString();
    }

    public static boolean tryRefreshOAuthTokenSync(Context ctx, McpServer server) {
        if (ctx == null || server == null) return false;
        final Context app = ctx.getApplicationContext();
        synchronized (OAUTH_REFRESH_LOCK) {
            McpServer stored = !TextUtils.isEmpty(server.url) ? findByUrl(app, server.url) : null;
            if (stored != null && !TextUtils.isEmpty(stored.authToken)
                    && !TextUtils.equals(stored.authToken, server.authToken)) {
                server.authToken = stored.authToken;
                server.refreshToken = stored.refreshToken;
                return true;
            }
            if (stored != null && !TextUtils.isEmpty(stored.refreshToken)) {
                server.refreshToken = stored.refreshToken;
            }
            if (!"oauth".equalsIgnoreCase(server.authType)
                    || TextUtils.isEmpty(server.refreshToken) || !isSafeOAuthUrl(server.tokenEndpoint)) {
                return false;
            }
            HttpURLConnection conn = null;
            try {
                StringBuilder form = new StringBuilder();
                form.append("grant_type=refresh_token");
                form.append("&refresh_token=").append(URLEncoder.encode(server.refreshToken, "UTF-8"));
                if (!TextUtils.isEmpty(server.clientId)) {
                    form.append("&client_id=").append(URLEncoder.encode(server.clientId, "UTF-8"));
                }
                if (!TextUtils.isEmpty(server.clientSecret)) {
                    form.append("&client_secret=").append(URLEncoder.encode(server.clientSecret, "UTF-8"));
                }
                if (!TextUtils.isEmpty(server.url)) {
                    form.append("&resource=").append(URLEncoder.encode(server.url.trim(), "UTF-8"));
                }
                conn = (HttpURLConnection) new URL(server.tokenEndpoint).openConnection();
                conn.setRequestMethod("POST");
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(12000);
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                conn.setRequestProperty("Accept", "application/json");
                conn.setRequestProperty("User-Agent", "AuraGram/42.7");
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(form.toString().getBytes(StandardCharsets.UTF_8));
                }
                int httpCode = conn.getResponseCode();
                if (httpCode < 200 || httpCode >= 300) return false;
                JSONObject tok = new JSONObject(readBody(conn.getInputStream()));
                String nextAccess = optJsonStr(tok, "access_token", "");
                if (TextUtils.isEmpty(nextAccess)) return false;
                server.authToken = nextAccess;
                String nextRefresh = optJsonStr(tok, "refresh_token", "");
                if (!TextUtils.isEmpty(nextRefresh)) {
                    server.refreshToken = nextRefresh;
                }
                if (!TextUtils.isEmpty(server.url)) SESSION_CACHE.remove(server.url.trim());
                updateOAuthTokens(app, server.id, server.authToken, server.refreshToken);
                return true;
            } catch (Throwable ignore) {
                return false;
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
    }

    private static String sendRpcGetSession(McpServer server, String method, JSONObject params) throws Exception {
        final int rpcId = RPC_ID.getAndIncrement();
        JSONObject req = new JSONObject();
        req.put("jsonrpc", "2.0");
        req.put("id", rpcId);
        req.put("method", method);
        req.put("params", params);
        HttpURLConnection conn = openPostFollowingRedirect(server, null, req.toString());
        try {
            int code = conn.getResponseCode();
            String sid = conn.getHeaderField("Mcp-Session-Id");
            String ctype = conn.getContentType();
            boolean isSse = ctype != null && ctype.toLowerCase(java.util.Locale.US).contains("text/event-stream");
            if (code < 200 || code >= 300) {
                throw new Exception("HTTP " + code);
            }
            if (isSse) {
                JSONObject obj = readSseUntilRpcResult(conn.getInputStream(), rpcId);
                if (obj != null) {
                    JSONObject errObj = obj.optJSONObject("error");
                    if (errObj != null) {
                        throw new Exception("MCP init error: " + optJsonStr(errObj, "message", errObj.toString()));
                    }
                }
                return sid;
            }
            String body = readBody(conn.getInputStream());
            if (!TextUtils.isEmpty(body) && body.trim().startsWith("{")) {
                JSONObject errObj = new JSONObject(body.trim()).optJSONObject("error");
                if (errObj != null) {
                    throw new Exception("MCP init error: " + optJsonStr(errObj, "message", errObj.toString()));
                }
            }
            return sid;
        } finally {
            conn.disconnect();
        }
    }

    private static void sendNotificationQuiet(McpServer server, String method, String sessionId) {
        HttpURLConnection conn = null;
        try {
            JSONObject req = new JSONObject();
            req.put("jsonrpc", "2.0");
            req.put("method", method);
            conn = openPostFollowingRedirect(server, sessionId, req.toString());
            conn.getResponseCode();
        } catch (Throwable ignore) {
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static JSONObject parseRpcPayload(String payload) {
        if (TextUtils.isEmpty(payload) || !payload.startsWith("{")) return null;
        try {
            return new JSONObject(payload);
        } catch (Throwable ignore) {
            return null;
        }
    }

    private static JSONObject readSseUntilRpcResult(InputStream is, int expectedId) {
        if (is == null) return null;
        JSONObject lastJson = null;
        StringBuilder sseData = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String rawLine;
            while ((rawLine = br.readLine()) != null) {
                if (rawLine.startsWith("data:")) {
                    if (sseData.length() < 262_144) {
                        if (sseData.length() > 0) sseData.append("\n");
                        sseData.append(rawLine.substring(5).trim());
                    }
                    String maybe = sseData.toString().trim();
                    if (maybe.endsWith("}")) {
                        JSONObject obj = parseRpcPayload(maybe);
                        if (obj != null && obj.optInt("id", -1) == expectedId && (obj.has("result") || obj.has("error"))) {
                            return obj;
                        }
                    }
                } else if (rawLine.trim().isEmpty() && sseData.length() > 0) {
                    JSONObject obj = parseRpcPayload(sseData.toString().trim());
                    sseData.setLength(0);
                    if (obj != null) {
                        lastJson = obj;
                        if ((obj.optInt("id", -1) == expectedId || !obj.has("id")) && (obj.has("result") || obj.has("error"))) {
                            return obj;
                        }
                    }
                }
            }
        } catch (Throwable ignore) {
            // Fall through and return any complete JSON object already received
        }
        if (sseData.length() > 0) {
            JSONObject obj = parseRpcPayload(sseData.toString().trim());
            if (obj != null) lastJson = obj;
        }
        return lastJson;
    }

    private static JSONObject sendRpc(McpServer server, String method, JSONObject params, String sessionId) throws Exception {
        final int rpcId = RPC_ID.getAndIncrement();
        JSONObject req = new JSONObject();
        req.put("jsonrpc", "2.0");
        req.put("id", rpcId);
        req.put("method", method);
        req.put("params", params);
        HttpURLConnection conn = openPostFollowingRedirect(server, sessionId, req.toString());
        try {
            int code = conn.getResponseCode();
            String ctype = conn.getContentType();
            boolean isSse = ctype != null && ctype.toLowerCase(java.util.Locale.US).contains("text/event-stream");
            if (code < 200 || code >= 300) {
                String errBody = readBody(conn.getErrorStream());
                throw new Exception("HTTP " + code + " " + errBody.substring(0, Math.min(80, errBody.length())));
            }
            if (isSse) {
                JSONObject obj = readSseUntilRpcResult(conn.getInputStream(), rpcId);
                if (obj != null) return obj;
                throw new Exception("Invalid MCP SSE response");
            }
            String body = readBody(conn.getInputStream());
            String trimmed = body.trim();
            if (trimmed.startsWith("{")) {
                return new JSONObject(trimmed);
            }
            JSONObject lastJson = null;
            StringBuilder sseData = new StringBuilder();
            for (String rawLine : trimmed.split("\\r?\\n")) {
                if (rawLine.startsWith("data:")) {
                    if (sseData.length() > 0) sseData.append("\n");
                    sseData.append(rawLine.substring(5).trim());
                } else if (rawLine.trim().isEmpty() && sseData.length() > 0) {
                    JSONObject obj = parseRpcPayload(sseData.toString().trim());
                    sseData.setLength(0);
                    if (obj != null) {
                        lastJson = obj;
                        if (obj.has("result") || obj.has("error")) return obj;
                    }
                }
            }
            if (sseData.length() > 0) {
                JSONObject obj = parseRpcPayload(sseData.toString().trim());
                if (obj != null) {
                    lastJson = obj;
                    if (obj.has("result") || obj.has("error")) return obj;
                }
            }
            if (lastJson != null) return lastJson;
            throw new Exception("Invalid MCP response");
        } finally {
            conn.disconnect();
        }
    }

    private static boolean isSameOrigin(URL a, URL b) {
        if (a == null || b == null) return false;
        if (!a.getProtocol().equalsIgnoreCase(b.getProtocol())) return false;
        if (!a.getHost().equalsIgnoreCase(b.getHost())) return false;
        int pa = a.getPort() > 0 ? a.getPort() : a.getDefaultPort();
        int pb = b.getPort() > 0 ? b.getPort() : b.getDefaultPort();
        return pa == pb;
    }

    private static HttpURLConnection openPostFollowingRedirect(McpServer server, String sessionId, String jsonPayload) throws Exception {
        URL initialUrl = new URL(server.url.trim());
        String targetUrl = server.url.trim();
        for (int attempt = 0; attempt < 3; attempt++) {
            URL nextUrl = new URL(targetUrl);
            if ("https".equalsIgnoreCase(initialUrl.getProtocol()) && "http".equalsIgnoreCase(nextUrl.getProtocol())) {
                throw new Exception("Blocked insecure HTTPS to HTTP redirect");
            }
            boolean sameOrigin = isSameOrigin(initialUrl, nextUrl);
            HttpURLConnection conn = openPostUrl(server, targetUrl, sameOrigin);
            try {
                if (!TextUtils.isEmpty(sessionId) && sameOrigin) {
                    conn.setRequestProperty("Mcp-Session-Id", sessionId);
                }
                conn.setInstanceFollowRedirects(false);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(jsonPayload.getBytes(StandardCharsets.UTF_8));
                }
                int code = conn.getResponseCode();
                if (attempt < 2 && (code == 301 || code == 302 || code == 307 || code == 308)) {
                    String loc = conn.getHeaderField("Location");
                    conn.disconnect();
                    if (!TextUtils.isEmpty(loc)) {
                        String candidate = new URL(nextUrl, loc).toString();
                        URL candUrl = new URL(candidate);
                        if (!isSameOrigin(initialUrl, candUrl) && !AuraCloudBrowserEngine.isSafePublicUrl(candidate)) {
                            throw new Exception("Blocked unsafe cross-origin redirect");
                        }
                        targetUrl = candidate;
                        continue;
                    }
                    throw new Exception("Redirect without Location header");
                }
                return conn;
            } catch (Throwable e) {
                conn.disconnect();
                throw e;
            }
        }
        throw new Exception("Too many HTTP redirects");
    }

    private static HttpURLConnection openPostUrl(McpServer server, String urlStr, boolean sendAuth) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(12000);
        conn.setReadTimeout(30000);
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        conn.setRequestProperty("Accept", "application/json, text/event-stream");
        conn.setRequestProperty("User-Agent", "AuraGram/42.7");
        if (sendAuth && !TextUtils.isEmpty(server.authToken)) {
            String tok = server.authToken.trim();
            if ("header".equalsIgnoreCase(server.authType) && !TextUtils.isEmpty(server.customHeaderName)) {
                conn.setRequestProperty(server.customHeaderName.trim(), tok);
            } else {
                conn.setRequestProperty("Authorization", tok.startsWith("Bearer ") ? tok : ("Bearer " + tok));
            }
        }
        return conn;
    }

    private static String readBody(InputStream is) {
        if (is == null) return "";
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[4096];
            int n;
            while ((n = br.read(buf)) > 0) {
                sb.append(buf, 0, n);
                if (sb.length() > 131_072) break;
            }
            return sb.toString();
        } catch (Throwable e) {
            return "";
        }
    }
}
