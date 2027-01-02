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
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Universal JSON-RPC 2.0 MCP Client for Aura AI (v45.7):
 * - Supports Streamable-HTTP (2025-03-26, MCP-Protocol-Version header) AND Legacy HTTP+SSE (2024-11-05) with automatic fallback & atomic trailing-slash 404 recovery
 * - Supports keyless, Bearer API Key, Custom HTTP Header, multi-header JSON, and OAuth 2.1 + PKCE (RFC 9728 resource + CIMD fallback)
 * - Imports Claude/Cursor/Antigravity mcpServers JSON, VS Code servers JSON, OpenCode mcp JSON, CLI & URLs
 * - Searches the live Official MCP Registry (registry.modelcontextprotocol.io) for remote HTTP & SSE servers
 */
public final class AuraMcpClient {

    private static final String PREFS = "auragram_mcp_servers";
    private static final String KEY_LIST = "servers_v1";
    private static final String KEY_PENDING_OAUTH = "pending_oauth_v1";
    private static final String MCP_KEY_ALIAS = "auragram_mcp_aes_v2";
    public static final String OAUTH_REDIRECT_URI = "auragram://mcp-oauth";
    public static final String OAUTH_CLIENT_METADATA_URL = "https://auragram-dl.pages.dev/oauth-client.json";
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

    private static final ExecutorService EXEC = Executors.newFixedThreadPool(3, r -> {
        Thread t = new Thread(r, "AuraMcpExec");
        t.setDaemon(true);
        return t;
    });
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
        final String protocolVersion;
        final long expiresMs;

        CachedSession(String id, String protocolVersion, long expiresMs) {
            this.id = id;
            this.protocolVersion = !TextUtils.isEmpty(protocolVersion) ? protocolVersion : "2025-03-26";
            this.expiresMs = expiresMs;
        }
    }

    private static final class InitSessionResult {
        final String sessionId;
        final String protocolVersion;

        InitSessionResult(String sessionId, String protocolVersion) {
            this.sessionId = sessionId;
            this.protocolVersion = !TextUtils.isEmpty(protocolVersion) ? protocolVersion : "2025-03-26";
        }
    }

    public static String normalizeServerUrl(String url) {
        if (TextUtils.isEmpty(url)) return "";
        String t = url.trim();
        try {
            URL u = new URL(t);
            String sch = u.getProtocol() != null ? u.getProtocol().toLowerCase(Locale.US) : "";
            String host = u.getHost() != null ? u.getHost().toLowerCase(Locale.US) : "";
            int port = u.getPort();
            int defPort = u.getDefaultPort();
            String portPart = (port > 0 && port != defPort) ? (":" + port) : "";
            String path = u.getPath() != null ? u.getPath() : "";
            while (path.length() > 1 && path.endsWith("/")) {
                path = path.substring(0, path.length() - 1);
            }
            if ("/".equals(path)) path = "";
            String query = u.getQuery() != null ? ("?" + u.getQuery()) : "";
            if (!sch.isEmpty() && !host.isEmpty()) {
                return sch + "://" + host + portPart + path + query;
            }
        } catch (Throwable ignore) {
        }
        String lower = t.toLowerCase(Locale.US);
        while (lower.length() > 8 && lower.endsWith("/")) {
            lower = lower.substring(0, lower.length() - 1);
        }
        return lower;
    }

    public static boolean isBlockedSelfMcpUrl(String rawUrl) {
        if (TextUtils.isEmpty(rawUrl)) return true;
        try {
            URL u = new URL(rawUrl.trim());
            String sch = u.getProtocol() != null ? u.getProtocol().toLowerCase(Locale.US) : "";
            if (!"http".equals(sch) && !"https".equals(sch)) return true;
            String host = u.getHost() != null ? u.getHost().toLowerCase(Locale.US) : "";
            if (TextUtils.isEmpty(host)) return true;
            if (host.startsWith("[") && host.endsWith("]") && host.length() > 2) {
                host = host.substring(1, host.length() - 1);
            }
            while (host.endsWith(".")) host = host.substring(0, host.length() - 1);
            if (TextUtils.isEmpty(host)) return true;
            int port = u.getPort() > 0 ? u.getPort() : u.getDefaultPort();
            boolean isLoopback = "127.0.0.1".equals(host) || "localhost".equals(host)
                    || "::1".equals(host) || "0:0:0:0:0:0:0:1".equals(host)
                    || "0.0.0.0".equals(host) || host.endsWith(".localhost")
                    || host.startsWith("::ffff:127.") || host.startsWith("127.");
            if (port == AuraRemoteControl.LOCAL_PORT) {
                if (isLoopback) return true;
                if (isLocalInterfaceIpLiteral(host)) return true;
                if (Looper.myLooper() != Looper.getMainLooper()) {
                    try {
                        InetAddress[] addrs = InetAddress.getAllByName(host);
                        if (addrs != null) {
                            for (InetAddress a : addrs) {
                                if (a.isLoopbackAddress() || a.isAnyLocalAddress() || isLocalInterfaceAddress(a)) {
                                    return true;
                                }
                            }
                        }
                    } catch (Throwable ignore) {
                    }
                }
            }
            return false;
        } catch (Throwable e) {
            return true;
        }
    }

    private static boolean isLocalInterfaceIpLiteral(String host) {
        if (TextUtils.isEmpty(host)) return false;
        try {
            Enumeration<NetworkInterface> nics = NetworkInterface.getNetworkInterfaces();
            while (nics != null && nics.hasMoreElements()) {
                Enumeration<InetAddress> addrs = nics.nextElement().getInetAddresses();
                while (addrs != null && addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    String ip = a.getHostAddress();
                    if (ip == null) continue;
                    int pct = ip.indexOf('%');
                    if (pct > 0) ip = ip.substring(0, pct);
                    if (host.equalsIgnoreCase(ip)) return true;
                }
            }
        } catch (Throwable ignore) {
        }
        return false;
    }

    private static boolean isLocalInterfaceAddress(InetAddress a) {
        if (a == null) return false;
        try {
            if (NetworkInterface.getByInetAddress(a) != null) return true;
        } catch (Throwable ignore) {
        }
        String ip = a.getHostAddress();
        if (ip != null) {
            int pct = ip.indexOf('%');
            if (pct > 0) ip = ip.substring(0, pct);
            return isLocalInterfaceIpLiteral(ip);
        }
        return false;
    }

    public static final String[][] FREE_PRESETS = new String[][]{
            {"Context7 Coding Docs", "https://mcp.context7.com/mcp", "Up-to-date docs for React, Android, Python, JS libraries (free, no key)"},
            {"DeepWiki MCP", "https://mcp.deepwiki.com/mcp", "Ask questions about any public GitHub repo (free, no key)"},
            {"Google Dev Docs", "https://developerknowledge.googleapis.com/mcp", "Official Android, Firebase, Chrome, Flutter & Cloud docs (free, no key)"},
            {"Microsoft Learn", "https://learn.microsoft.com/api/mcp", "Official Azure, TypeScript, .NET & VS Code docs (free, no key)"},
            {"AWS Knowledge", "https://knowledge-mcp.global.api.aws", "Official AWS docs, service guides & regions (free, no key)"},
            {"Cloudflare Docs MCP", "https://docs.mcp.cloudflare.com/mcp", "Search official Cloudflare Workers/D1/Pages docs (free, no key)"},
            {"Exa AI Search MCP", "https://mcp.exa.ai/mcp", "Neural web & code search for AI agents (free, no key)"},
            {"CoinGecko MCP", "https://mcp.api.coingecko.com/mcp", "Live crypto prices, token data & API docs (free, no key)"},
            {"HuggingFace MCP", "https://huggingface.co/mcp", "Search HF models, datasets, Spaces & papers (free, no key)"},
            {"AgentApiGate Research", "https://mcp.agentapigate.ai/mcp", "GitHub trending, HuggingFace models & arXiv search (free, no key)"},
            {"Astro Docs", "https://mcp.docs.astro.build/mcp", "Official Astro web framework documentation (free, no key)"}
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
        public String transport = "auto"; // "auto", "http", "sse"
        public String customHeaderName = "";
        public LinkedHashMap<String, String> extraHeaders = new LinkedHashMap<>();
        public String refreshToken = "";
        public String tokenEndpoint = "";
        public String clientId = "";
        public String clientSecret = "";
        public String oauthResource = "";
        public String description = "";
        public String category = "";
        public int accentColor = 0xFF1E88E5;
        public boolean enabled = true;
        public boolean allowBackground = true; // Auto by default — never interrupts /loop automations
        public LinkedHashMap<String, String> toolPermissions = new LinkedHashMap<>(); // Only explicit "block" overrides
        public String lastStatus = "Not tested";
        public List<McpTool> tools = new ArrayList<>();
        public List<McpResource> resources = new ArrayList<>();
        public List<McpPrompt> prompts = new ArrayList<>();

        public boolean isToolAllowed(String toolName) {
            if (TextUtils.isEmpty(toolName) || toolPermissions == null) return true;
            return !"block".equalsIgnoreCase(toolPermissions.get(toolName));
        }

        public void setToolAllowed(String toolName, boolean allowed) {
            if (TextUtils.isEmpty(toolName)) return;
            if (toolPermissions == null) toolPermissions = new LinkedHashMap<>();
            if (allowed) {
                toolPermissions.remove(toolName);
            } else {
                toolPermissions.put(toolName, "block");
            }
        }

        public int countBlockedTools() {
            if (toolPermissions == null || toolPermissions.isEmpty()) return 0;
            int n = 0;
            for (String v : toolPermissions.values()) {
                if ("block".equalsIgnoreCase(v)) n++;
            }
            return n;
        }

        public void allowAllTools() {
            if (toolPermissions != null) toolPermissions.clear();
            allowBackground = true;
        }

        public JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("name", name != null ? name : "");
            o.put("url", url != null ? url : "");
            o.put("authToken", authToken != null ? authToken : "");
            o.put("authType", authType != null ? authType : "none");
            o.put("transport", !TextUtils.isEmpty(transport) ? transport : "auto");
            o.put("customHeaderName", customHeaderName != null ? customHeaderName : "");
            if (extraHeaders != null && !extraHeaders.isEmpty()) {
                JSONObject eh = new JSONObject();
                for (Map.Entry<String, String> entry : extraHeaders.entrySet()) {
                    if (!TextUtils.isEmpty(entry.getKey()) && entry.getValue() != null) {
                        eh.put(entry.getKey(), entry.getValue());
                    }
                }
                if (eh.length() > 0) o.put("extraHeaders", eh);
            }
            o.put("refreshToken", refreshToken != null ? refreshToken : "");
            o.put("tokenEndpoint", tokenEndpoint != null ? tokenEndpoint : "");
            o.put("clientId", clientId != null ? clientId : "");
            o.put("clientSecret", clientSecret != null ? clientSecret : "");
            o.put("oauthResource", oauthResource != null ? oauthResource : "");
            o.put("description", description != null ? description : "");
            o.put("category", category != null ? category : "");
            o.put("accentColor", accentColor);
            o.put("enabled", enabled);
            o.put("allowBackground", allowBackground);
            if (toolPermissions != null && !toolPermissions.isEmpty()) {
                JSONObject tp = new JSONObject();
                for (Map.Entry<String, String> entry : toolPermissions.entrySet()) {
                    if (!TextUtils.isEmpty(entry.getKey()) && "block".equalsIgnoreCase(entry.getValue())) {
                        tp.put(entry.getKey(), "block");
                    }
                }
                if (tp.length() > 0) o.put("toolPermissions", tp);
            }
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
            s.id = optJsonStr(o, "id", UUID.randomUUID().toString());
            s.name = optJsonStr(o, "name", "MCP Server");
            s.url = optJsonStr(o, "url", "");
            s.authToken = optJsonStr(o, "authToken", "");
            s.authType = optJsonStr(o, "authType", TextUtils.isEmpty(s.authToken) ? "none" : "bearer");
            s.transport = optJsonStr(o, "transport", "auto");
            s.customHeaderName = optJsonStr(o, "customHeaderName", "");
            JSONObject eh = o.optJSONObject("extraHeaders");
            if (eh != null) {
                Iterator<String> keys = eh.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    String v = optJsonStr(eh, k, "");
                    if (!TextUtils.isEmpty(k) && !TextUtils.isEmpty(v)) {
                        s.extraHeaders.put(k.trim(), v);
                    }
                }
            }
            s.refreshToken = optJsonStr(o, "refreshToken", "");
            s.tokenEndpoint = optJsonStr(o, "tokenEndpoint", "");
            s.clientId = optJsonStr(o, "clientId", "");
            s.clientSecret = optJsonStr(o, "clientSecret", "");
            s.oauthResource = optJsonStr(o, "oauthResource", "");
            s.description = optJsonStr(o, "description", "");
            s.category = optJsonStr(o, "category", "");
            s.accentColor = o.optInt("accentColor", 0xFF1E88E5);
            s.enabled = o.optBoolean("enabled", true);
            s.allowBackground = o.optBoolean("allowBackground", true);
            JSONObject tp = o.optJSONObject("toolPermissions");
            if (tp != null) {
                Iterator<String> tkeys = tp.keys();
                while (tkeys.hasNext()) {
                    String tk = tkeys.next();
                    String tv = optJsonStr(tp, tk, "");
                    if (!TextUtils.isEmpty(tk) && "block".equalsIgnoreCase(tv)) {
                        s.toolPermissions.put(tk, "block");
                    }
                }
            }
            s.lastStatus = optJsonStr(o, "lastStatus", "Not tested");
            JSONArray tArr = o.optJSONArray("tools");
            if (tArr != null) {
                for (int i = 0; i < tArr.length(); i++) {
                    JSONObject t = tArr.optJSONObject(i);
                    if (t != null) {
                        s.tools.add(new McpTool(
                                optJsonStr(t, "name", ""),
                                optJsonStr(t, "description", ""),
                                optJsonStr(t, "schema", "")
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
                                optJsonStr(r, "uri", ""),
                                optJsonStr(r, "name", ""),
                                optJsonStr(r, "description", ""),
                                optJsonStr(r, "mimeType", "")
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
                                optJsonStr(p, "name", ""),
                                optJsonStr(p, "description", ""),
                                optJsonStr(p, "args", "")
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
        public String transportType = "http"; // "http" or "sse"
        public String websiteUrl;
        public String version;
    }

    public static final class ParsedMcpImport {
        public final List<McpServer> servers;
        public final List<String> skippedStdio;
        public final String error;

        public ParsedMcpImport(List<McpServer> servers, List<String> skippedStdio, String error) {
            this.servers = servers != null ? servers : new ArrayList<>();
            this.skippedStdio = skippedStdio != null ? skippedStdio : new ArrayList<>();
            this.error = error != null ? error : "";
        }
    }

    private static final class ProbeAuthResult {
        final String resourceMetadataUrl;
        final String scope;

        ProbeAuthResult(String resourceMetadataUrl, String scope) {
            this.resourceMetadataUrl = resourceMetadataUrl != null ? resourceMetadataUrl : "";
            this.scope = scope != null ? scope : "";
        }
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

    public static synchronized McpServer findServerById(Context ctx, String id) {
        if (TextUtils.isEmpty(id)) return null;
        for (McpServer s : loadServers(ctx)) {
            if (s != null && id.equals(s.id)) return s;
        }
        return null;
    }

    public static synchronized void saveServers(Context ctx, List<McpServer> list) {
        saveServers(ctx, list, true);
        notifyServersChanged();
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
        String normUrl = normalizeServerUrl(server.url);
        boolean replaced = false;
        for (int i = list.size() - 1; i >= 0; i--) {
            McpServer cur = list.get(i);
            String curUrl = normalizeServerUrl(cur.url);
            boolean sameId = server.id.equals(cur.id);
            boolean sameUrl = !normUrl.isEmpty() && normUrl.equals(curUrl);
            if (sameId || sameUrl) {
                boolean credsChanged = !TextUtils.equals(cur.url, server.url)
                        || !TextUtils.equals(cur.authType, server.authType)
                        || !TextUtils.equals(cur.authToken, server.authToken)
                        || !TextUtils.equals(cur.customHeaderName, server.customHeaderName)
                        || !TextUtils.equals(cur.transport, server.transport)
                        || !headersEqual(cur.extraHeaders, server.extraHeaders);
                if (credsChanged) {
                    if (!curUrl.isEmpty()) SESSION_CACHE.remove(curUrl);
                    if (!normUrl.isEmpty()) SESSION_CACHE.remove(normUrl);
                }
                if (!replaced) {
                    if (!sameId && !TextUtils.isEmpty(cur.id)) server.id = cur.id;
                    if (!sameId && sameUrl && server.allowBackground
                            && (server.toolPermissions == null || server.toolPermissions.isEmpty())) {
                        server.allowBackground = cur.allowBackground;
                        if (cur.toolPermissions != null && !cur.toolPermissions.isEmpty()) {
                            server.toolPermissions = new LinkedHashMap<>(cur.toolPermissions);
                        }
                    }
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
        updateDiscoveryState(ctx, serverId, lastStatus, tools, resources, prompts, null);
    }

    /** Field-scoped discovery update that can also atomically persist a recovered canonical URL. */
    public static synchronized void updateDiscoveryState(
            Context ctx,
            String serverId,
            String lastStatus,
            List<McpTool> tools,
            List<McpResource> resources,
            List<McpPrompt> prompts,
            String updatedUrl
    ) {
        if (ctx == null || TextUtils.isEmpty(serverId)) return;
        List<McpServer> list = loadServersOrNull(ctx);
        if (list == null) return;
        for (McpServer cur : list) {
            if (serverId.equals(cur.id)) {
                if (!TextUtils.isEmpty(updatedUrl)) {
                    String oldKey = normalizeServerUrl(cur.url);
                    String newKey = normalizeServerUrl(updatedUrl);
                    if (!oldKey.equals(newKey)) {
                        if (!oldKey.isEmpty()) SESSION_CACHE.remove(oldKey);
                        if (!newKey.isEmpty()) SESSION_CACHE.remove(newKey);
                    }
                    cur.url = updatedUrl;
                }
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

    /** Field-scoped server URL update (e.g. after trailing-slash 404 recovery). */
    public static synchronized void updateServerUrl(Context ctx, String serverId, String newUrl) {
        if (ctx == null || TextUtils.isEmpty(serverId) || TextUtils.isEmpty(newUrl)) return;
        List<McpServer> list = loadServersOrNull(ctx);
        if (list == null) return;
        for (McpServer cur : list) {
            if (serverId.equals(cur.id)) {
                String oldKey = normalizeServerUrl(cur.url);
                String newKey = normalizeServerUrl(newUrl);
                if (!oldKey.equals(newKey)) {
                    if (!oldKey.isEmpty()) SESSION_CACHE.remove(oldKey);
                    if (!newKey.isEmpty()) SESSION_CACHE.remove(newKey);
                }
                cur.url = newUrl;
                saveServers(ctx, list, false);
                notifyServersChanged();
                return;
            }
        }
    }

    private static String stripTrailingPathSlash(String rawUrl) {
        if (TextUtils.isEmpty(rawUrl)) return null;
        try {
            URL u = new URL(rawUrl.trim());
            String path = u.getPath();
            if (path == null || path.length() <= 1 || !path.endsWith("/")) return null;
            while (path.length() > 1 && path.endsWith("/")) {
                path = path.substring(0, path.length() - 1);
            }
            if (path.isEmpty()) path = "/";
            String query = u.getQuery();
            return u.getProtocol() + "://" + u.getAuthority() + path + (!TextUtils.isEmpty(query) ? ("?" + query) : "");
        } catch (Throwable ignore) {
            return null;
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
                String nu = normalizeServerUrl(cur.url);
                if (!nu.isEmpty()) SESSION_CACHE.remove(nu);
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
                String nu = normalizeServerUrl(list.get(i).url);
                if (!nu.isEmpty()) SESSION_CACHE.remove(nu);
                list.remove(i);
            }
        }
        saveServers(ctx, list, false);
        notifyServersChanged();
    }

    public static McpServer findByUrl(Context ctx, String url) {
        String clean = normalizeServerUrl(url);
        if (clean.isEmpty()) return null;
        for (McpServer s : loadServers(ctx)) {
            if (clean.equals(normalizeServerUrl(s.url))) return s;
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

    private static boolean headersEqual(Map<String, String> a, Map<String, String> b) {
        int sa = a != null ? a.size() : 0;
        int sb = b != null ? b.size() : 0;
        if (sa != sb) return false;
        if (sa == 0) return true;
        return a.equals(b);
    }

    private static boolean preferSseFirst(McpServer s) {
        if (s == null) return false;
        if ("sse".equalsIgnoreCase(s.transport)) return true;
        if ("http".equalsIgnoreCase(s.transport)) return false;
        if (TextUtils.isEmpty(s.url)) return false;
        String clean = s.url.trim().toLowerCase(Locale.US);
        int q = clean.indexOf('?');
        if (q >= 0) clean = clean.substring(0, q);
        int h = clean.indexOf('#');
        if (h >= 0) clean = clean.substring(0, h);
        return clean.endsWith("/sse") || clean.endsWith("/sse/");
    }

    private static boolean shouldTrySseFallback(McpServer s, Throwable err) {
        if (s == null || "http".equalsIgnoreCase(s.transport)) return false;
        String msg = err != null && err.getMessage() != null ? err.getMessage().toLowerCase(Locale.US) : "";
        if (msg.contains("http 401") || msg.contains("http 403") || msg.contains("blocked")) return false;
        return msg.contains("http 404") || msg.contains("http 405")
                || msg.contains("invalid mcp response") || msg.contains("invalid mcp sse response")
                || msg.contains("http 406");
    }

    private static boolean shouldTryHttpFallback(McpServer s, Throwable err) {
        if (s == null || "sse".equalsIgnoreCase(s.transport)) return false;
        String msg = err != null && err.getMessage() != null ? err.getMessage().toLowerCase(Locale.US) : "";
        if (msg.contains("http 401") || msg.contains("http 403") || msg.contains("blocked")) return false;
        return msg.contains("http 405") || msg.contains("http 404") || msg.contains("sse endpoint")
                || msg.contains("not text/event-stream");
    }

    public static String discoverToolsSync(Context ctx, McpServer server) {
        final Context app = ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
        if (app == null || server == null) return "MCP_ERROR: Missing context or server.";
        try {
            discoverToolsInternal(app, server, true, null);
            return server.lastStatus;
        } catch (Throwable e) {
            String err = (e instanceof java.io.IOException)
                    ? AuraUiHelper.friendlyNetworkError(e, "Connection failed")
                    : (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
            if (err.length() > 120) err = err.substring(0, 120);
            server.lastStatus = "Error: " + err;
            updateDiscoveryState(app, server.id, server.lastStatus, null, null, null);
            return server.lastStatus;
        }
    }

    public static String testAllServersSync(Context ctx) {
        final Context app = ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
        if (app == null) return "MCP_ERROR: Missing context.";
        List<McpServer> enabled = new ArrayList<>();
        for (McpServer s : loadServers(app)) {
            if (s.enabled) enabled.add(s);
        }
        if (enabled.isEmpty()) return "No enabled MCP connectors to test.";
        StringBuilder report = new StringBuilder();
        int okCount = 0;
        for (McpServer s : enabled) {
            try {
                discoverToolsInternal(app, s, true, null);
                okCount++;
                report.append("[OK] ").append(s.name).append(": ").append(s.lastStatus).append("\n");
            } catch (Throwable e) {
                String msg = (e instanceof java.io.IOException)
                        ? AuraUiHelper.friendlyNetworkError(e, "Connection failed")
                        : (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
                if (msg.length() > 80) msg = msg.substring(0, 80);
                s.lastStatus = "Error: " + msg;
                updateDiscoveryState(app, s.id, s.lastStatus, null, null, null);
                report.append("[ERR] ").append(s.name).append(": ").append(s.lastStatus).append("\n");
            }
        }
        return "MCP Health Check (" + okCount + "/" + enabled.size() + " Online):\n" + report.toString().trim();
    }

    public static String formatServersSummary(Context ctx, String serverFilter, String queryFilter) {
        List<McpServer> all = loadServers(ctx);
        if (all.isEmpty()) {
            return "No MCP connectors added yet. Use mcp_search or mcp_connect, or open Aura Store -> Connectors.";
        }
        String q = queryFilter != null ? queryFilter.trim().toLowerCase(Locale.US) : "";
        if (!TextUtils.isEmpty(serverFilter)) {
            String f = serverFilter.trim().toLowerCase(Locale.US);
            McpServer matched = null;
            for (McpServer s : all) {
                if (s.id.equalsIgnoreCase(f) || s.name.equalsIgnoreCase(f) || sanitize(s.name).equalsIgnoreCase(f)) {
                    matched = s;
                    break;
                }
            }
            if (matched == null) {
                for (McpServer s : all) {
                    if (s.name.toLowerCase(Locale.US).contains(f) || (s.url != null && s.url.toLowerCase(Locale.US).contains(f))) {
                        matched = s;
                        break;
                    }
                }
            }
            if (matched == null) {
                return "MCP_ERROR: Server not found matching '" + serverFilter + "'. Call mcp_list {} to see installed servers.";
            }
            StringBuilder sb = new StringBuilder();
            sb.append(matched.name).append(" [").append(matched.enabled ? "ON" : "PAUSED")
                    .append(" · ").append(matched.transport != null ? matched.transport.toUpperCase(Locale.US) : "AUTO")
                    .append(" · ").append(matched.authType != null ? matched.authType.toUpperCase(Locale.US) : "NONE");
            if (!matched.allowBackground) sb.append(" · BG:BLOCKED");
            int matchedBlocked = matched.countBlockedTools();
            if (matchedBlocked > 0) sb.append(" · ").append(matchedBlocked).append(" blocked");
            sb.append("]\n");
            sb.append("URL: ").append(matched.url).append("\n");
            sb.append("Status: ").append(matched.lastStatus).append("\n");
            int shown = 0;
            sb.append("Tools (").append(matched.tools.size()).append("):\n");
            for (McpTool t : matched.tools) {
                if (!q.isEmpty() && !(t.name + " " + t.description + " " + t.inputSchemaSummary).toLowerCase(Locale.US).contains(q)) {
                    continue;
                }
                sb.append("- ").append(t.name);
                if (!matched.isToolAllowed(t.name)) sb.append(" [BLOCKED]");
                if (!TextUtils.isEmpty(t.inputSchemaSummary)) sb.append("(").append(t.inputSchemaSummary).append(")");
                if (!TextUtils.isEmpty(t.description)) {
                    String d = t.description.replace('\n', ' ').trim();
                    if (d.length() > 140) d = d.substring(0, 140) + "...";
                    sb.append(" — ").append(d);
                }
                sb.append("\n");
                shown++;
                if (shown >= 80) {
                    sb.append("... (truncated; pass query filter to narrow)\n");
                    break;
                }
            }
            if (shown == 0) sb.append("(none matched)\n");
            if (!matched.resources.isEmpty()) {
                sb.append("Resources (").append(matched.resources.size()).append("): ");
                for (int i = 0; i < Math.min(10, matched.resources.size()); i++) {
                    if (i > 0) sb.append(", ");
                    sb.append(matched.resources.get(i).uri);
                }
                sb.append("\n");
            }
            if (!matched.prompts.isEmpty()) {
                sb.append("Prompts (").append(matched.prompts.size()).append("): ");
                for (int i = 0; i < Math.min(10, matched.prompts.size()); i++) {
                    if (i > 0) sb.append(", ");
                    sb.append(matched.prompts.get(i).name);
                }
                sb.append("\n");
            }
            return sb.toString().trim();
        }
        StringBuilder sb = new StringBuilder("Installed MCP Connectors (" + all.size() + "):\n");
        for (McpServer s : all) {
            if (!q.isEmpty() && !(s.name + " " + s.url + " " + s.description).toLowerCase(Locale.US).contains(q)) {
                continue;
            }
            sb.append("- ").append(s.name)
                    .append(" [").append(s.enabled ? "ON" : "PAUSED")
                    .append(" · ").append(TextUtils.isEmpty(s.transport) ? "auto" : s.transport)
                    .append(" · ").append(TextUtils.isEmpty(s.authType) ? "none" : s.authType)
                    .append("] — ").append(s.tools.size()).append(" tools");
            int blockedCnt = s.countBlockedTools();
            if (blockedCnt > 0) sb.append(" · ").append(blockedCnt).append(" blocked");
            if (!s.allowBackground) sb.append(" · bg:blocked");
            if (!s.resources.isEmpty()) sb.append(", ").append(s.resources.size()).append(" res");
            if (!s.prompts.isEmpty()) sb.append(", ").append(s.prompts.size()).append(" prompts");
            sb.append(" · ").append(s.lastStatus).append("\n");
        }
        return sb.toString().trim();
    }

    public static void discoverToolsAsync(Context ctx, McpServer server, DiscoverCallback cb) {
        final Context app = ctx.getApplicationContext();
        EXEC.execute(() -> {
            try {
                discoverToolsInternal(app, server, true, cb);
            } catch (Throwable e) {
                String err = AuraUiHelper.friendlyNetworkError(e, "Connection failed");
                if (err.length() > 80) err = err.substring(0, 80);
                server.lastStatus = "Error: " + err;
                updateDiscoveryState(app, server.id, server.lastStatus, null, null, null);
                final String finalErr = server.lastStatus;
                if (cb != null) MAIN.post(() -> cb.onDone(false, finalErr, server.tools));
            }
        });
    }

    private static void discoverToolsInternal(Context app, McpServer server, boolean allowRefresh, DiscoverCallback cb) throws Exception {
        if (server == null || isBlockedSelfMcpUrl(server.url)) {
            throw new Exception("Blocked or invalid MCP server URL");
        }
        boolean sseFirst = preferSseFirst(server);
        try {
            if (sseFirst) {
                try {
                    discoverToolsViaSse(app, server, cb);
                    return;
                } catch (Exception sseErr) {
                    if (shouldTryHttpFallback(server, sseErr)) {
                        discoverToolsViaHttp(app, server, false, cb);
                        return;
                    }
                    throw sseErr;
                }
            } else {
                try {
                    discoverToolsViaHttp(app, server, false, cb);
                    return;
                } catch (Exception httpErr) {
                    if (httpErr.getMessage() != null && httpErr.getMessage().contains("HTTP 404")) {
                        String trimmed = stripTrailingPathSlash(server.url);
                        if (trimmed != null && !isBlockedSelfMcpUrl(trimmed)) {
                            String origUrl = server.url;
                            server.url = trimmed;
                            try {
                                discoverToolsViaHttp(app, server, true, cb);
                                return;
                            } catch (Exception ignore) {
                                server.url = origUrl;
                            }
                        }
                    }
                    if (shouldTrySseFallback(server, httpErr)) {
                        discoverToolsViaSse(app, server, cb);
                        return;
                    }
                    throw httpErr;
                }
            }
        } catch (Exception e) {
            if (allowRefresh && e.getMessage() != null && e.getMessage().contains("HTTP 401")
                    && tryRefreshOAuthTokenSync(app, server)) {
                discoverToolsInternal(app, server, false, cb);
                return;
            }
            throw e;
        }
    }

    private static void finishDiscovery(Context app, McpServer server, List<McpTool> discovered,
                                        List<McpResource> discResources, List<McpPrompt> discPrompts,
                                        String suffix, boolean persistUrl, DiscoverCallback cb) {
        server.tools = discovered;
        server.resources = discResources;
        server.prompts = discPrompts;
        StringBuilder st = new StringBuilder("Connected").append(suffix).append(" \u00B7 ").append(discovered.size()).append(" tools");
        if (!discResources.isEmpty()) st.append(" \u00B7 ").append(discResources.size()).append(" res");
        if (!discPrompts.isEmpty()) st.append(" \u00B7 ").append(discPrompts.size()).append(" prompts");
        server.lastStatus = st.toString();
        updateDiscoveryState(app, server.id, server.lastStatus, discovered, discResources, discPrompts,
                persistUrl ? server.url : null);
        final String summary = server.lastStatus;
        if (cb != null) MAIN.post(() -> cb.onDone(true, summary, discovered));
    }

    private static void parseToolsPage(JSONObject result, List<McpTool> discovered) {
        JSONArray arr = result.optJSONArray("tools");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject t = arr.optJSONObject(i);
                if (t == null) continue;
                String name = optJsonStr(t, "name", "");
                String desc = optJsonStr(t, "description", "");
                String schemaSummary = summarizeSchema(t.optJSONObject("inputSchema"));
                if (!name.isEmpty()) discovered.add(new McpTool(name, desc, schemaSummary));
            }
        }
    }

    private static void parseResourcesResult(JSONObject rRes, List<McpResource> discResources) {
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
    }

    private static void parsePromptsResult(JSONObject pRes, List<McpPrompt> discPrompts) {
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
    }

    private static void discoverToolsViaHttp(Context app, McpServer server, boolean persistUrl, DiscoverCallback cb) throws Exception {
        JSONObject initParams = new JSONObject();
        initParams.put("protocolVersion", "2025-03-26");
        initParams.put("capabilities", new JSONObject());
        initParams.put("clientInfo", new JSONObject().put("name", "AuraGram").put("version", "13.4.6"));
        InitSessionResult init = sendRpcGetSession(server, "initialize", initParams);
        String sessionId = init.sessionId;
        String protocolVersion = init.protocolVersion;
        sendNotificationQuiet(server, "notifications/initialized", sessionId, protocolVersion);
        String cacheKey = normalizeServerUrl(server.url);
        if (!TextUtils.isEmpty(sessionId) && !cacheKey.isEmpty()) {
            SESSION_CACHE.put(cacheKey, new CachedSession(sessionId, protocolVersion, System.currentTimeMillis() + 300_000L));
        }

        List<McpTool> discovered = new ArrayList<>();
        String cursor = "";
        for (int page = 0; page < 5; page++) {
            JSONObject lp = new JSONObject();
            if (!TextUtils.isEmpty(cursor)) lp.put("cursor", cursor);
            JSONObject res = sendRpc(server, "tools/list", lp, sessionId, protocolVersion);
            JSONObject rpcErr = res.optJSONObject("error");
            if (rpcErr != null) {
                throw new Exception("MCP tools/list error: " + optJsonStr(rpcErr, "message", rpcErr.toString()));
            }
            JSONObject result = res.optJSONObject("result");
            if (result == null) break;
            parseToolsPage(result, discovered);
            cursor = optJsonStr(result, "nextCursor", "");
            if (TextUtils.isEmpty(cursor)) break;
        }

        List<McpResource> discResources = new ArrayList<>();
        try {
            parseResourcesResult(sendRpc(server, "resources/list", new JSONObject(), sessionId, protocolVersion), discResources);
        } catch (Throwable ignore) {
        }

        List<McpPrompt> discPrompts = new ArrayList<>();
        try {
            parsePromptsResult(sendRpc(server, "prompts/list", new JSONObject(), sessionId, protocolVersion), discPrompts);
        } catch (Throwable ignore) {
        }

        finishDiscovery(app, server, discovered, discResources, discPrompts, "", persistUrl, cb);
    }

    private static void discoverToolsViaSse(Context app, McpServer server, DiscoverCallback cb) throws Exception {
        try (SseRpcSession sse = SseRpcSession.open(server)) {
            JSONObject initParams = new JSONObject();
            initParams.put("protocolVersion", "2024-11-05");
            initParams.put("capabilities", new JSONObject());
            initParams.put("clientInfo", new JSONObject().put("name", "AuraGram").put("version", "13.4.6"));
            JSONObject initRes = sse.sendRequest("initialize", initParams, 15_000L);
            if (initRes != null && initRes.optJSONObject("error") != null) {
                JSONObject eObj = initRes.optJSONObject("error");
                throw new Exception("MCP init error: " + optJsonStr(eObj, "message", eObj.toString()));
            }
            sse.sendNotification("notifications/initialized");

            List<McpTool> discovered = new ArrayList<>();
            String cursor = "";
            for (int page = 0; page < 5; page++) {
                JSONObject lp = new JSONObject();
                if (!TextUtils.isEmpty(cursor)) lp.put("cursor", cursor);
                JSONObject res = sse.sendRequest("tools/list", lp, 20_000L);
                JSONObject rpcErr = res.optJSONObject("error");
                if (rpcErr != null) {
                    throw new Exception("MCP tools/list error: " + optJsonStr(rpcErr, "message", rpcErr.toString()));
                }
                JSONObject result = res.optJSONObject("result");
                if (result == null) break;
                parseToolsPage(result, discovered);
                cursor = optJsonStr(result, "nextCursor", "");
                if (TextUtils.isEmpty(cursor)) break;
            }

            List<McpResource> discResources = new ArrayList<>();
            try {
                parseResourcesResult(sse.sendRequest("resources/list", new JSONObject(), 10_000L), discResources);
            } catch (Throwable ignore) {
            }

            List<McpPrompt> discPrompts = new ArrayList<>();
            try {
                parsePromptsResult(sse.sendRequest("prompts/list", new JSONObject(), 10_000L), discPrompts);
            } catch (Throwable ignore) {
            }

            finishDiscovery(app, server, discovered, discResources, discPrompts, " (SSE)", false, cb);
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
                if (!reqArr.isNull(i)) req.add(reqArr.optString(i, ""));
            }
        }
        StringBuilder sb = new StringBuilder();
        Iterator<String> keys = props.keys();
        int count = 0;
        while (keys.hasNext() && count < 6) {
            String k = keys.next();
            JSONObject def = props.optJSONObject(k);
            String type = def != null ? optJsonStr(def, "type", "any") : "any";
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
            String n = optJsonStr(a, "name", "");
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

    private static final Set<String> STRONG_WRITE_TOKENS = new HashSet<>(java.util.Arrays.asList(
            "create", "write", "delete", "del", "remove", "rm", "update", "modify", "cancel",
            "send", "push", "put", "patch", "exec", "execute", "deploy", "publish", "merge",
            "archive", "insert", "replace", "approve", "reject", "invite", "revoke", "transfer",
            "charge", "refund", "destroy", "purge", "upload", "upsert"
    ));

    private static final Set<String> VERB_WRITE_TOKENS = new HashSet<>(java.util.Arrays.asList(
            "post", "book", "edit", "set", "add", "run", "close", "drop", "pay", "release",
            "reset", "clear", "save", "rename", "move", "start", "stop", "sync", "trigger",
            "submit", "enable", "disable", "toggle", "import"
    ));

    private static final Set<String> READ_VERB_TOKENS = new HashSet<>(java.util.Arrays.asList(
            "get", "list", "ls", "search", "find", "read", "view", "fetch", "query", "check",
            "describe", "show", "status", "info", "whoami", "inspect", "lookup", "resolve",
            "browse", "count", "stats", "discover", "help", "docs", "export", "preview", "verify",
            "ping", "health", "diff", "log", "logs", "history", "explain", "summarize", "analyze", "ask"
    ));

    public static boolean isReadOnlyToolName(String name) {
        if (TextUtils.isEmpty(name)) return false;
        String snake = name.replaceAll("([a-z0-9])([A-Z])", "$1_$2").toLowerCase(Locale.US);
        String[] rawTokens = snake.split("[^a-z0-9]+");
        List<String> tokens = new ArrayList<>();
        for (String tk : rawTokens) {
            if (!tk.isEmpty()) tokens.add(tk);
        }
        if (tokens.isEmpty()) return false;
        for (String tk : tokens) {
            if (STRONG_WRITE_TOKENS.contains(tk)) return false;
        }
        String first = tokens.get(0);
        if (VERB_WRITE_TOKENS.contains(first)) return false;
        if (READ_VERB_TOKENS.contains(first)) return true;
        for (String tk : tokens) {
            if (VERB_WRITE_TOKENS.contains(tk)) return false;
        }
        for (String tk : tokens) {
            if (READ_VERB_TOKENS.contains(tk)) return true;
        }
        return false;
    }

    public static String callToolSync(Context ctx, String serverNameOrId, String toolName, JSONObject args) {
        try {
            McpServer srv = findEnabledServer(ctx, serverNameOrId);
            if (srv != null && !srv.isToolAllowed(toolName)) {
                return "MCP_ERROR: Tool '" + toolName + "' is set to Block in " + srv.name + " Permissions (Aura Store).";
            }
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
            return "MCP_ERROR: " + AuraUiHelper.friendlyNetworkError(e, "MCP request failed");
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
            return "MCP_ERROR: " + AuraUiHelper.friendlyNetworkError(e, "MCP request failed");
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
            return "MCP_ERROR: " + AuraUiHelper.friendlyNetworkError(e, "MCP request failed");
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
            return "MCP_ERROR: " + AuraUiHelper.friendlyNetworkError(e, "MCP request failed");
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
            return "MCP_ERROR: " + AuraUiHelper.friendlyNetworkError(e, "MCP request failed");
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

    public static McpServer findEnabledServer(Context ctx, String serverNameOrId) {
        if (TextUtils.isEmpty(serverNameOrId)) return null;
        String q = serverNameOrId.trim();
        if (q.isEmpty()) return null;
        List<McpServer> all = loadServers(ctx);
        for (McpServer s : all) {
            if (!s.enabled) continue;
            if (s.id.equals(q) || s.name.equalsIgnoreCase(q)
                    || sanitize(s.name).equalsIgnoreCase(q)) {
                return s;
            }
        }
        String ql = q.toLowerCase(Locale.US);
        McpServer partial = null;
        for (McpServer s : all) {
            if (!s.enabled) continue;
            String nLow = s.name != null ? s.name.toLowerCase(Locale.US) : "";
            String uLow = s.url != null ? s.url.toLowerCase(Locale.US) : "";
            if (nLow.contains(ql) || uLow.contains(ql)) {
                if (partial != null) return null; // ambiguous substring match
                partial = s;
            }
        }
        return partial;
    }

    private static RpcOutcome executeServerRpcInternal(Context ctx, String serverNameOrId, String method, JSONObject params, boolean allowRefresh) {
        McpServer target = findEnabledServer(ctx, serverNameOrId);
        if (target == null) {
            return new RpcOutcome(null, "MCP_ERROR: Server not found or disabled: " + serverNameOrId);
        }
        if (isBlockedSelfMcpUrl(target.url)) {
            return new RpcOutcome(null, "MCP_ERROR: Blocked or invalid server URL.");
        }
        try {
            if (preferSseFirst(target)) {
                try {
                    return executeRpcViaSse(target, method, params);
                } catch (Throwable sseErr) {
                    if (shouldTryHttpFallback(target, sseErr)) {
                        return executeRpcViaHttp(ctx, serverNameOrId, target, method, params, allowRefresh);
                    }
                    throw sseErr;
                }
            } else {
                try {
                    return executeRpcViaHttp(ctx, serverNameOrId, target, method, params, allowRefresh);
                } catch (Throwable httpErr) {
                    if (shouldTrySseFallback(target, httpErr)) {
                        return executeRpcViaSse(target, method, params);
                    }
                    throw httpErr;
                }
            }
        } catch (Throwable e) {
            if (allowRefresh && e.getMessage() != null && e.getMessage().contains("HTTP 401")
                    && tryRefreshOAuthTokenSync(ctx, target)) {
                return executeServerRpcInternal(ctx, serverNameOrId, method, params, false);
            }
            return new RpcOutcome(null, "MCP_ERROR: " + AuraUiHelper.friendlyNetworkError(e, "MCP request failed"));
        }
    }

    private static RpcOutcome executeRpcViaSse(McpServer target, String method, JSONObject params) throws Exception {
        try (SseRpcSession sse = SseRpcSession.open(target)) {
            JSONObject initParams = new JSONObject();
            initParams.put("protocolVersion", "2024-11-05");
            initParams.put("capabilities", new JSONObject());
            initParams.put("clientInfo", new JSONObject().put("name", "AuraGram").put("version", "13.4.6"));
            JSONObject initRes = sse.sendRequest("initialize", initParams, 15_000L);
            if (initRes != null && initRes.optJSONObject("error") != null) {
                JSONObject eObj = initRes.optJSONObject("error");
                throw new Exception("MCP init error: " + optJsonStr(eObj, "message", eObj.toString()));
            }
            sse.sendNotification("notifications/initialized");
            JSONObject res = sse.sendRequest(method, params != null ? params : new JSONObject(), 28_000L);
            JSONObject err = res.optJSONObject("error");
            if (err != null) {
                return new RpcOutcome(null, "MCP_ERROR: " + optJsonStr(err, "message", err.toString()));
            }
            return new RpcOutcome(res.optJSONObject("result"), null);
        }
    }

    private static RpcOutcome executeRpcViaHttp(Context ctx, String serverNameOrId, McpServer target, String method, JSONObject params, boolean allowRefresh) throws Exception {
        String urlKey = normalizeServerUrl(target.url);
        CachedSession cached = !urlKey.isEmpty() ? SESSION_CACHE.get(urlKey) : null;
        long now = System.currentTimeMillis();
        String sessionId = (cached != null && cached.expiresMs > now && !TextUtils.isEmpty(cached.id)) ? cached.id : null;
        String protocolVersion = (cached != null && cached.expiresMs > now && !TextUtils.isEmpty(cached.protocolVersion))
                ? cached.protocolVersion : "2025-03-26";
        final boolean usedCachedSession = !TextUtils.isEmpty(sessionId);
        if (!usedCachedSession) {
            try {
                JSONObject initParams = new JSONObject();
                initParams.put("protocolVersion", "2025-03-26");
                initParams.put("capabilities", new JSONObject());
                initParams.put("clientInfo", new JSONObject().put("name", "AuraGram").put("version", "13.4.6"));
                InitSessionResult init = sendRpcGetSession(target, "initialize", initParams);
                sessionId = init.sessionId;
                protocolVersion = init.protocolVersion;
                sendNotificationQuiet(target, "notifications/initialized", sessionId, protocolVersion);
                if (!TextUtils.isEmpty(sessionId) && !urlKey.isEmpty()) {
                    SESSION_CACHE.put(urlKey, new CachedSession(sessionId, protocolVersion, System.currentTimeMillis() + 300_000L));
                }
            } catch (Throwable initErr) {
                String iMsg = initErr.getMessage() != null ? initErr.getMessage() : "";
                if (allowRefresh && iMsg.contains("HTTP 401")
                        && tryRefreshOAuthTokenSync(ctx, target)) {
                    return executeServerRpcInternal(ctx, serverNameOrId, method, params, false);
                }
                if (iMsg.contains("HTTP 401") || iMsg.contains("HTTP 403")) {
                    throw (initErr instanceof Exception) ? (Exception) initErr : new Exception(iMsg);
                }
                if (shouldTrySseFallback(target, initErr)) {
                    return executeRpcViaSse(target, method, params);
                }
                if (initErr instanceof java.net.UnknownHostException
                        || initErr instanceof java.net.ConnectException
                        || initErr instanceof java.net.SocketTimeoutException
                        || initErr instanceof javax.net.ssl.SSLException
                        || initErr instanceof IOException) {
                    throw (initErr instanceof Exception) ? (Exception) initErr : new Exception(iMsg);
                }
            }
        }
        JSONObject res;
        try {
            res = sendRpc(target, method, params != null ? params : new JSONObject(), sessionId, protocolVersion);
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
    }

    // ---- Official MCP Registry Search (Remote HTTP + SSE, filters out desktop stdio) ----
    public static List<RegistryItem> searchOfficialRegistrySync(String query, int limit) throws Exception {
        HttpURLConnection conn = null;
        try {
            int safeLim = Math.max(5, Math.min(50, limit));
            StringBuilder urlStr = new StringBuilder(REGISTRY_BASE).append("?version=latest&limit=").append(safeLim);
            if (!TextUtils.isEmpty(query)) {
                urlStr.append("&search=").append(URLEncoder.encode(query.trim(), "UTF-8"));
            }
            conn = (HttpURLConnection) new URL(urlStr.toString()).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(12000);
            conn.setRequestProperty("User-Agent", "AuraGram/45.7");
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
                    String pickedType = "http";
                    int bestRank = 0;
                    for (int r = 0; r < remotes.length(); r++) {
                        JSONObject rm = remotes.optJSONObject(r);
                        if (rm == null) continue;
                        String type = optJsonStr(rm, "type", "").toLowerCase(Locale.US);
                        String rUrl = optJsonStr(rm, "url", "").trim();
                        if (!rUrl.startsWith("https://") || !AuraCloudBrowserEngine.isSafePublicUrl(rUrl) || isBlockedSelfMcpUrl(rUrl)) {
                            continue;
                        }
                        int rank = "streamable-http".equals(type) ? 3
                                : ("http".equals(type) ? 2 : ("sse".equals(type) ? 1 : 0));
                        if (rank > bestRank) {
                            bestRank = rank;
                            pickedUrl = rUrl;
                            pickedType = rank == 1 ? "sse" : "http";
                        }
                    }
                    if (TextUtils.isEmpty(pickedUrl) || !seenUrls.add(pickedUrl)) continue;
                    RegistryItem item = new RegistryItem();
                    item.idName = optJsonStr(sv, "name", "");
                    String title = optJsonStr(sv, "title", "");
                    item.title = !TextUtils.isEmpty(title) ? title : humanizeRegistryName(item.idName);
                    item.description = optJsonStr(sv, "description", "Remote " + pickedType.toUpperCase(Locale.US) + " MCP Server");
                    item.remoteUrl = pickedUrl;
                    item.transportType = pickedType;
                    item.websiteUrl = optJsonStr(sv, "websiteUrl", "");
                    item.version = optJsonStr(sv, "version", "1.0");
                    out.add(item);
                }
            }
            return out;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    public static void searchOfficialRegistryAsync(String query, RegistryCallback cb) {
        EXEC.execute(() -> {
            try {
                List<RegistryItem> out = searchOfficialRegistrySync(query, 35);
                if (cb != null) MAIN.post(() -> cb.onDone(true, "", out));
            } catch (Throwable e) {
                final String msg = AuraUiHelper.friendlyNetworkError(e, "Registry unavailable");
                if (cb != null) MAIN.post(() -> cb.onDone(false, msg, new ArrayList<>()));
            }
        });
    }

    // ---- Universal MCP Importer (mcpServers JSON, VS Code servers, OpenCode mcp, CLI & plain URLs) ----
    public static ParsedMcpImport parseMcpImportInput(String raw) {
        List<McpServer> servers = new ArrayList<>();
        List<String> skippedStdio = new ArrayList<>();
        int[] blockedCount = new int[1];
        if (TextUtils.isEmpty(raw)) {
            return new ParsedMcpImport(servers, skippedStdio, "Paste an MCP JSON config, CLI command, or https:// URL.");
        }
        String trimmed = raw.trim();
        if (trimmed.startsWith("```")) {
            trimmed = trimmed.replaceFirst("^```[a-zA-Z0-9_-]*\\r?\\n", "");
            trimmed = trimmed.replaceFirst("\\r?\\n```\\s*$", "").trim();
        }
        try {
            if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
                if (trimmed.startsWith("[")) {
                    JSONArray arr = new JSONArray(trimmed);
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject item = arr.optJSONObject(i);
                        if (item != null) parseJsonServerEntry(optJsonStr(item, "name", ""), item, servers, skippedStdio, blockedCount);
                    }
                } else {
                    JSONObject root = new JSONObject(trimmed);
                    JSONObject mapObj = null;
                    if (root.has("mcpServers") && root.optJSONObject("mcpServers") != null) {
                        mapObj = root.optJSONObject("mcpServers");
                    } else if (root.has("servers") && root.optJSONObject("servers") != null) {
                        mapObj = root.optJSONObject("servers");
                    } else if (root.has("mcp") && root.optJSONObject("mcp") != null) {
                        mapObj = root.optJSONObject("mcp");
                    }
                    if (mapObj != null) {
                        Iterator<String> keys = mapObj.keys();
                        while (keys.hasNext()) {
                            String k = keys.next();
                            JSONObject entry = mapObj.optJSONObject(k);
                            if (entry != null) parseJsonServerEntry(k, entry, servers, skippedStdio, blockedCount);
                        }
                    } else {
                        parseJsonServerEntry(optJsonStr(root, "name", ""), root, servers, skippedStdio, blockedCount);
                    }
                }
                if (servers.isEmpty() && skippedStdio.isEmpty()) {
                    if (blockedCount[0] > 0) {
                        return new ParsedMcpImport(servers, skippedStdio, "Blocked: Internal AuraGram port 8765 MCP URLs cannot be connected.");
                    }
                    return new ParsedMcpImport(servers, skippedStdio, "No remote http/https MCP servers found in JSON.");
                }
                return new ParsedMcpImport(servers, skippedStdio, "");
            }

            // Parse line-by-line CLI commands ("claude mcp add ...", "npx mcp-remote ...") or plain URLs
            String collapsed = trimmed.replaceAll("\\\\[ \\t]*\\r?\\n[ \\t]*", " ");
            String[] lines = collapsed.split("\\r?\\n");
            for (String line : lines) {
                String l = line.trim();
                if (l.isEmpty() || l.startsWith("#")) continue;
                List<String> tokens = tokenizeShellLine(l);
                String foundUrl = "";
                String foundName = "";
                String foundTransport = "auto";
                LinkedHashMap<String, String> parsedHeaders = new LinkedHashMap<>();
                boolean sawAdd = false;
                for (int i = 0; i < tokens.size(); i++) {
                    String tok = tokens.get(i);
                    if (("--transport".equals(tok) || "-t".equals(tok)) && i + 1 < tokens.size()) {
                        String tv = tokens.get(++i).toLowerCase(Locale.US);
                        if ("sse".equals(tv)) foundTransport = "sse";
                        else if ("http".equals(tv) || "streamable-http".equals(tv)) foundTransport = "http";
                    } else if (tok.startsWith("--transport=")) {
                        String tv = tok.substring("--transport=".length()).toLowerCase(Locale.US);
                        if ("sse".equals(tv)) foundTransport = "sse";
                        else if ("http".equals(tv) || "streamable-http".equals(tv)) foundTransport = "http";
                    } else if (("--header".equals(tok) || "-H".equals(tok)) && i + 1 < tokens.size()) {
                        addHeaderLine(parsedHeaders, tokens.get(++i));
                    } else if (tok.startsWith("--header=")) {
                        addHeaderLine(parsedHeaders, tok.substring("--header=".length()));
                    } else if (("--scope".equals(tok) || "-s".equals(tok) || "--env".equals(tok) || "-e".equals(tok)
                            || "--client-id".equals(tok) || "--callback-port".equals(tok)) && i + 1 < tokens.size()) {
                        i++;
                    } else if (tok.startsWith("--scope=") || tok.startsWith("--env=") || tok.startsWith("--client-id=")
                            || tok.startsWith("--callback-port=")) {
                        continue;
                    } else if (tok.startsWith("-")) {
                        continue;
                    } else if (tok.startsWith("https://") || tok.startsWith("http://")) {
                        if (foundUrl.isEmpty()) foundUrl = tok;
                    } else if ("add".equals(tok) && !sawAdd) {
                        sawAdd = true;
                    } else if (sawAdd && foundName.isEmpty()) {
                        foundName = tok;
                    }
                }
                if (!foundUrl.isEmpty()) {
                    if (isBlockedSelfMcpUrl(foundUrl)) {
                        blockedCount[0]++;
                        continue;
                    }
                    McpServer s = new McpServer();
                    s.id = UUID.randomUUID().toString();
                    s.url = foundUrl;
                    s.name = !TextUtils.isEmpty(foundName) ? humanizeRegistryName(foundName) : humanizeUrlName(foundUrl);
                    s.transport = (!"auto".equals(foundTransport)) ? foundTransport : (foundUrl.toLowerCase(Locale.US).contains("/sse") ? "sse" : "auto");
                    applyParsedHeadersToServer(s, parsedHeaders);
                    s.enabled = true;
                    servers.add(s);
                }
            }
            if (servers.isEmpty()) {
                if (blockedCount[0] > 0) {
                    return new ParsedMcpImport(servers, skippedStdio, "Blocked: Internal AuraGram port 8765 MCP URLs cannot be connected.");
                }
                return new ParsedMcpImport(servers, skippedStdio, "Could not find any valid http(s) MCP URL or mcpServers JSON.");
            }
            return new ParsedMcpImport(servers, skippedStdio, "");
        } catch (Throwable e) {
            return new ParsedMcpImport(servers, skippedStdio, "Invalid import format — check your JSON syntax or URL and try again.");
        }
    }

    private static void parseJsonServerEntry(String keyName, JSONObject obj, List<McpServer> out, List<String> skippedStdio, int[] blockedCount) {
        String url = optJsonStr(obj, "url", "");
        if (TextUtils.isEmpty(url)) url = optJsonStr(obj, "serverUrl", "");
        if (TextUtils.isEmpty(url)) url = optJsonStr(obj, "httpUrl", "");
        if (TextUtils.isEmpty(url)) url = optJsonStr(obj, "endpoint", "");
        String label = !TextUtils.isEmpty(keyName) ? humanizeRegistryName(keyName) : humanizeUrlName(url);
        if (TextUtils.isEmpty(url)) {
            if (obj.has("command") || "local".equalsIgnoreCase(optJsonStr(obj, "type", "")) || "stdio".equalsIgnoreCase(optJsonStr(obj, "type", ""))) {
                skippedStdio.add(!TextUtils.isEmpty(keyName) ? keyName : "stdio-server");
            }
            return;
        }
        if (isBlockedSelfMcpUrl(url)) {
            if (blockedCount != null) blockedCount[0]++;
            return;
        }
        McpServer s = new McpServer();
        s.id = UUID.randomUUID().toString();
        s.name = label;
        s.url = url.trim();
        s.description = optJsonStr(obj, "description", "");
        String rawType = optJsonStr(obj, "type", optJsonStr(obj, "transport", "")).toLowerCase(Locale.US);
        if ("sse".equals(rawType)) s.transport = "sse";
        else if ("http".equals(rawType) || "streamable-http".equals(rawType) || "streamablehttp".equals(rawType) || "remote".equals(rawType)) s.transport = "http";
        else s.transport = "auto";
        LinkedHashMap<String, String> parsedHeaders = new LinkedHashMap<>();
        JSONObject hObj = obj.optJSONObject("headers");
        if (hObj != null) {
            Iterator<String> hk = hObj.keys();
            while (hk.hasNext()) {
                String k = hk.next();
                String v = optJsonStr(hObj, k, "");
                if (!TextUtils.isEmpty(k) && !TextUtils.isEmpty(v)) parsedHeaders.put(k.trim(), v.trim());
            }
        } else {
            JSONArray hArr = obj.optJSONArray("headers");
            if (hArr != null) {
                for (int i = 0; i < hArr.length(); i++) {
                    if (!hArr.isNull(i)) addHeaderLine(parsedHeaders, hArr.optString(i, ""));
                }
            }
        }
        applyParsedHeadersToServer(s, parsedHeaders);
        s.enabled = true;
        out.add(s);
    }

    private static void applyParsedHeadersToServer(McpServer s, LinkedHashMap<String, String> parsedHeaders) {
        if (parsedHeaders == null || parsedHeaders.isEmpty()) {
            s.authType = "none";
            return;
        }
        boolean assignedPrimary = false;
        for (Map.Entry<String, String> e : parsedHeaders.entrySet()) {
            String k = e.getKey().trim();
            String v = e.getValue().trim();
            if (k.isEmpty() || v.isEmpty()) continue;
            if (!assignedPrimary && "Authorization".equalsIgnoreCase(k)) {
                if (v.regionMatches(true, 0, "Bearer ", 0, 7)) {
                    s.authType = "bearer";
                    s.customHeaderName = "Authorization";
                    s.authToken = v.substring(7).trim();
                } else if (v.indexOf(' ') > 0) {
                    s.authType = "header";
                    s.customHeaderName = "Authorization";
                    s.authToken = v;
                } else {
                    s.authType = "bearer";
                    s.customHeaderName = "Authorization";
                    s.authToken = v;
                }
                assignedPrimary = true;
            } else if (!assignedPrimary && parsedHeaders.size() == 1) {
                s.authType = "header";
                s.customHeaderName = k;
                s.authToken = v;
                assignedPrimary = true;
            } else {
                s.extraHeaders.put(k, v);
            }
        }
        if (!assignedPrimary && !s.extraHeaders.isEmpty()) {
            Iterator<Map.Entry<String, String>> it = s.extraHeaders.entrySet().iterator();
            Map.Entry<String, String> first = it.next();
            s.authType = "header";
            s.customHeaderName = first.getKey();
            s.authToken = first.getValue();
            it.remove();
        }
    }

    private static void addHeaderLine(LinkedHashMap<String, String> map, String rawHeader) {
        if (TextUtils.isEmpty(rawHeader)) return;
        int colon = rawHeader.indexOf(':');
        if (colon <= 0) return;
        String k = rawHeader.substring(0, colon).trim();
        String v = rawHeader.substring(colon + 1).trim();
        if (!k.isEmpty() && !v.isEmpty()) map.put(k, v);
    }

    private static List<String> tokenizeShellLine(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        char quote = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quote != 0) {
                if (c == quote) quote = 0;
                else cur.append(c);
            } else if (c == '\'' || c == '"') {
                quote = c;
            } else if (Character.isWhitespace(c)) {
                if (cur.length() > 0) {
                    out.add(cur.toString());
                    cur.setLength(0);
                }
            } else {
                cur.append(c);
            }
        }
        if (cur.length() > 0) out.add(cur.toString());
        return out;
    }

    public static String humanizeUrlName(String rawUrl) {
        try {
            URL u = new URL(rawUrl.trim());
            String host = u.getHost() != null ? u.getHost().toLowerCase(Locale.US) : "mcp";
            if (host.startsWith("mcp.")) host = host.substring(4);
            if (host.startsWith("api.")) host = host.substring(4);
            int dot = host.indexOf('.');
            String base = dot > 0 ? host.substring(0, dot) : host;
            return humanizeRegistryName(base);
        } catch (Throwable e) {
            return "MCP Server";
        }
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
                ProbeAuthResult probe = probeResourceMetadataUrl(server.url.trim());
                if (!TextUtils.isEmpty(probe.resourceMetadataUrl) && isSafeOAuthUrl(probe.resourceMetadataUrl)) {
                    pr = fetchJsonQuiet(probe.resourceMetadataUrl);
                }
                if (pr == null && !TextUtils.isEmpty(rawPath) && !"/".equals(rawPath)) {
                    pr = fetchJsonQuiet(origin + "/.well-known/oauth-protected-resource" + rawPath);
                }
                if (pr == null) {
                    pr = fetchJsonQuiet(origin + "/.well-known/oauth-protected-resource");
                }
                String scopeStr = probe.scope;
                String oauthResource = server.url.trim();
                if (pr != null) {
                    String prRes = optJsonStr(pr, "resource", "");
                    if (!TextUtils.isEmpty(prRes) && isSafeOAuthUrl(prRes)) {
                        oauthResource = prRes;
                    }
                    JSONArray authServers = pr.optJSONArray("authorization_servers");
                    if (authServers != null && authServers.length() > 0 && !authServers.isNull(0)) {
                        String candOrigin = authServers.optString(0, "").trim().replaceAll("/+$", "");
                        if (!TextUtils.isEmpty(candOrigin) && !"null".equalsIgnoreCase(candOrigin) && isSafeOAuthUrl(candOrigin)) {
                            authServerOrigin = candOrigin;
                        }
                    }
                    if (TextUtils.isEmpty(scopeStr)) {
                        scopeStr = joinScopes(pr.optJSONArray("scopes_supported"));
                    }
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
                if (!TextUtils.isEmpty(server.clientId) && TextUtils.equals(server.tokenEndpoint, tokenEp)) {
                    clientId = server.clientId;
                    clientSecret = server.clientSecret != null ? server.clientSecret : "";
                } else if (!TextUtils.isEmpty(regEp) && isSafeOAuthUrl(regEp)) {
                    JSONObject regReq = new JSONObject();
                    regReq.put("client_name", "AuraGram Android");
                    regReq.put("client_uri", "https://auragram-dl.pages.dev");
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
                if (TextUtils.isEmpty(clientId) && asMeta.optBoolean("client_id_metadata_document_supported", false)) {
                    clientId = OAUTH_CLIENT_METADATA_URL;
                    clientSecret = "";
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
                server.oauthResource = oauthResource;
                JSONObject pending = new JSONObject();
                pending.put("state", state);
                pending.put("clientId", clientId);
                pending.put("clientSecret", clientSecret);
                pending.put("tokenEndpoint", tokenEp);
                pending.put("resource", oauthResource);
                pending.put("codeVerifier", codeVerifier);
                pending.put("createdMs", System.currentTimeMillis());
                pending.put("server", server.toJson());
                SharedPreferences p = prefs(app);
                boolean saved = p != null && AuraSecretStore.writePrefSecret(p, KEY_PENDING_OAUTH, MCP_KEY_ALIAS, pending.toString());
                if (!saved) {
                    if (cb != null) MAIN.post(() -> cb.onNeedsManualKey("Secure storage temporarily locked — retry in a moment."));
                    return;
                }

                Uri.Builder authBuilder = Uri.parse(authEp).buildUpon()
                        .appendQueryParameter("response_type", "code")
                        .appendQueryParameter("client_id", clientId)
                        .appendQueryParameter("redirect_uri", OAUTH_REDIRECT_URI)
                        .appendQueryParameter("state", state)
                        .appendQueryParameter("code_challenge", codeChallenge)
                        .appendQueryParameter("code_challenge_method", "S256")
                        .appendQueryParameter("resource", oauthResource);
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
                        if (cb != null) cb.onNeedsManualKey(AuraUiHelper.friendlyNetworkError(err, "Could not open browser"));
                    }
                });
            } catch (Throwable e) {
                if (cb != null) MAIN.post(() -> cb.onNeedsManualKey("Use API key / Bearer token (" + AuraUiHelper.friendlyNetworkError(e, "OAuth unavailable") + ")"));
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
                            if (state.equals(optJsonStr(pendErr, "state", "")) && p != null) {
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
                if (!state.equals(optJsonStr(pending, "state", ""))) {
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
                String oauthResource = optJsonStr(pending, "resource",
                        !TextUtils.isEmpty(server.oauthResource) ? server.oauthResource : (server.url != null ? server.url.trim() : ""));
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
                if (!TextUtils.isEmpty(oauthResource)) {
                    form.append("&resource=").append(URLEncoder.encode(oauthResource, "UTF-8"));
                }

                conn = (HttpURLConnection) new URL(tokenEp).openConnection();
                conn.setRequestMethod("POST");
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(12000);
                conn.setReadTimeout(15000);
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                conn.setRequestProperty("Accept", "application/json");
                conn.setRequestProperty("User-Agent", "AuraGram/45.7");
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
                McpServer latest = findServerById(app, server.id);
                if (latest != null) {
                    latest.clientSecret = !TextUtils.isEmpty(clientSecret) ? clientSecret : latest.clientSecret;
                    server = latest;
                }
                server.authType = "oauth";
                server.customHeaderName = "";
                server.authToken = accessToken;
                String nextRef = optJsonStr(tok, "refresh_token", "");
                if (!TextUtils.isEmpty(nextRef)) {
                    server.refreshToken = nextRef;
                }
                server.tokenEndpoint = tokenEp;
                server.clientId = clientId;
                server.oauthResource = oauthResource;
                server.enabled = true;
                upsertServer(app, server);
                if (p != null) p.edit().remove(KEY_PENDING_OAUTH).apply();

                final McpServer fServer = server;
                discoverToolsAsync(app, fServer, (ok, summary, tools) -> {
                    if (cb != null) cb.onComplete(ok, fServer.name + ": " + summary, fServer);
                });
            } catch (Throwable e) {
                final String msg = (e instanceof java.io.IOException)
                        ? AuraUiHelper.friendlyNetworkError(e, "OAuth sign-in failed")
                        : (e.getMessage() != null ? e.getMessage() : "OAuth failed");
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

    private static ProbeAuthResult parseWwwAuthenticateHeaders(String serverUrl, HttpURLConnection conn) {
        ProbeAuthResult fallback = new ProbeAuthResult("", "");
        if (conn == null) return fallback;
        Map<String, List<String>> hdrs = conn.getHeaderFields();
        if (hdrs == null) return parseWwwAuthenticate(serverUrl, conn.getHeaderField("WWW-Authenticate"));
        for (Map.Entry<String, List<String>> e : hdrs.entrySet()) {
            if (e.getKey() != null && "www-authenticate".equalsIgnoreCase(e.getKey()) && e.getValue() != null) {
                for (String val : e.getValue()) {
                    ProbeAuthResult res = parseWwwAuthenticate(serverUrl, val);
                    if (!TextUtils.isEmpty(res.resourceMetadataUrl)) return res;
                    if (TextUtils.isEmpty(fallback.scope) && !TextUtils.isEmpty(res.scope)) fallback = res;
                }
            }
        }
        return fallback;
    }

    private static ProbeAuthResult parseWwwAuthenticate(String serverUrl, String wwwAuth) {
        if (TextUtils.isEmpty(wwwAuth)) return new ProbeAuthResult("", "");
        String metaUrl = "";
        String scope = "";
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "resource_metadata\\s*=\\s*(?:\"([^\"]+)\"|([^\\s,;]+))",
                java.util.regex.Pattern.CASE_INSENSITIVE
        ).matcher(wwwAuth);
        if (m.find()) {
            String rawMeta = m.group(1) != null ? m.group(1) : m.group(2);
            try {
                metaUrl = new URL(new URL(serverUrl), rawMeta.trim()).toString();
            } catch (Throwable ignore) {
            }
        }
        java.util.regex.Matcher sm = java.util.regex.Pattern.compile(
                "scope\\s*=\\s*(?:\"([^\"]+)\"|([^\\s,;]+))",
                java.util.regex.Pattern.CASE_INSENSITIVE
        ).matcher(wwwAuth);
        if (sm.find()) {
            String rawScope = sm.group(1) != null ? sm.group(1) : sm.group(2);
            scope = rawScope != null ? rawScope.trim() : "";
        }
        return new ProbeAuthResult(metaUrl, scope);
    }

    private static ProbeAuthResult probeResourceMetadataUrl(String serverUrl) {
        ProbeAuthResult fallback = new ProbeAuthResult("", "");
        // 1. POST initialize probe first (servers like Figma, Tavily & Pipedream return 405 on GET)
        HttpURLConnection postConn = null;
        try {
            byte[] initBody = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-03-26\",\"capabilities\":{},\"clientInfo\":{\"name\":\"AuraGram\",\"version\":\"13.4.6\"}}}"
                    .getBytes(StandardCharsets.UTF_8);
            postConn = (HttpURLConnection) new URL(serverUrl).openConnection();
            postConn.setRequestMethod("POST");
            postConn.setConnectTimeout(4500);
            postConn.setReadTimeout(5500);
            postConn.setInstanceFollowRedirects(false);
            postConn.setDoOutput(true);
            postConn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            postConn.setRequestProperty("Accept", "application/json, text/event-stream");
            postConn.setRequestProperty("User-Agent", "AuraGram/45.7");
            try (OutputStream os = postConn.getOutputStream()) {
                os.write(initBody);
            }
            if (postConn.getResponseCode() == 401) {
                ProbeAuthResult res = parseWwwAuthenticateHeaders(serverUrl, postConn);
                if (!TextUtils.isEmpty(res.resourceMetadataUrl)) return res;
                if (!TextUtils.isEmpty(res.scope)) fallback = res;
            }
        } catch (Throwable ignore) {
        } finally {
            if (postConn != null) postConn.disconnect();
        }
        // 2. GET fallback (legacy SSE / GET-protected endpoints)
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(serverUrl).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(5000);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("Accept", "application/json, text/event-stream");
            conn.setRequestProperty("User-Agent", "AuraGram/45.7");
            if (conn.getResponseCode() == 401) {
                ProbeAuthResult res = parseWwwAuthenticateHeaders(serverUrl, conn);
                if (!TextUtils.isEmpty(res.resourceMetadataUrl)) return res;
                if (TextUtils.isEmpty(fallback.scope) && !TextUtils.isEmpty(res.scope)) fallback = res;
            }
        } catch (Throwable ignore) {
        } finally {
            if (conn != null) conn.disconnect();
        }
        return fallback;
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
                || lower.contains("session not found") || lower.contains("invalid session")
                || lower.contains("unknown session") || lower.contains("mcp-session-id");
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
                conn.setRequestProperty("User-Agent", "AuraGram/45.7");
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
            conn.setRequestProperty("User-Agent", "AuraGram/45.7");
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
        return s.toLowerCase(Locale.US).replaceAll("[^a-z0-9]+", "_").replaceAll("^_+|_+$", "");
    }

    private static String joinScopes(JSONArray arr) {
        if (arr == null || arr.length() == 0) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(8, arr.length()); i++) {
            if (arr.isNull(i)) continue;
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
            if (stored != null && !TextUtils.isEmpty(stored.oauthResource)) {
                server.oauthResource = stored.oauthResource;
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
                String resParam = !TextUtils.isEmpty(server.oauthResource) ? server.oauthResource : (server.url != null ? server.url.trim() : "");
                if (!TextUtils.isEmpty(resParam)) {
                    form.append("&resource=").append(URLEncoder.encode(resParam, "UTF-8"));
                }
                conn = (HttpURLConnection) new URL(server.tokenEndpoint).openConnection();
                conn.setRequestMethod("POST");
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(12000);
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                conn.setRequestProperty("Accept", "application/json");
                conn.setRequestProperty("User-Agent", "AuraGram/45.7");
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
                String nu = normalizeServerUrl(server.url);
                if (!nu.isEmpty()) SESSION_CACHE.remove(nu);
                updateOAuthTokens(app, server.id, server.authToken, server.refreshToken);
                return true;
            } catch (Throwable ignore) {
                return false;
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
    }

    private static InitSessionResult sendRpcGetSession(McpServer server, String method, JSONObject params) throws Exception {
        final int rpcId = RPC_ID.getAndIncrement();
        JSONObject req = new JSONObject();
        req.put("jsonrpc", "2.0");
        req.put("id", rpcId);
        req.put("method", method);
        req.put("params", params);
        HttpURLConnection conn = openPostFollowingRedirect(server, null, null, req.toString());
        try {
            int code = conn.getResponseCode();
            String sid = conn.getHeaderField("Mcp-Session-Id");
            String ctype = conn.getContentType();
            boolean isSse = ctype != null && ctype.toLowerCase(java.util.Locale.US).contains("text/event-stream");
            if (code < 200 || code >= 300) {
                throw new Exception("HTTP " + code);
            }
            String negotiatedVersion = "2025-03-26";
            if (isSse) {
                JSONObject obj = readSseUntilRpcResult(conn.getInputStream(), rpcId);
                if (obj != null) {
                    JSONObject errObj = obj.optJSONObject("error");
                    if (errObj != null) {
                        throw new Exception("MCP init error: " + optJsonStr(errObj, "message", errObj.toString()));
                    }
                    JSONObject resObj = obj.optJSONObject("result");
                    if (resObj != null) {
                        negotiatedVersion = optJsonStr(resObj, "protocolVersion", negotiatedVersion);
                    }
                }
                return new InitSessionResult(sid, negotiatedVersion);
            }
            String body = readBody(conn.getInputStream(), 2_097_152);
            if (!TextUtils.isEmpty(body) && body.trim().startsWith("{")) {
                JSONObject rootObj = new JSONObject(body.trim());
                JSONObject errObj = rootObj.optJSONObject("error");
                if (errObj != null) {
                    throw new Exception("MCP init error: " + optJsonStr(errObj, "message", errObj.toString()));
                }
                JSONObject resObj = rootObj.optJSONObject("result");
                if (resObj != null) {
                    negotiatedVersion = optJsonStr(resObj, "protocolVersion", negotiatedVersion);
                }
            }
            return new InitSessionResult(sid, negotiatedVersion);
        } finally {
            conn.disconnect();
        }
    }

    private static void sendNotificationQuiet(McpServer server, String method, String sessionId, String protocolVersion) {
        HttpURLConnection conn = null;
        try {
            JSONObject req = new JSONObject();
            req.put("jsonrpc", "2.0");
            req.put("method", method);
            conn = openPostFollowingRedirect(server, sessionId, protocolVersion, req.toString());
            conn.getResponseCode();
        } catch (Throwable ignore) {
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static JSONObject parseRpcPayload(String payload, int expectedId) {
        if (TextUtils.isEmpty(payload)) return null;
        try {
            if (payload.startsWith("[")) {
                JSONArray arr = new JSONArray(payload);
                JSONObject firstWithResult = null;
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject item = arr.optJSONObject(i);
                    if (item == null) continue;
                    if (item.has("result") || item.has("error")) {
                        if (item.optInt("id", -1) == expectedId) return item;
                        if (firstWithResult == null && !item.has("id")) firstWithResult = item;
                    }
                }
                return firstWithResult;
            }
            if (payload.startsWith("{")) return new JSONObject(payload);
        } catch (Throwable ignore) {
        }
        return null;
    }

    private static JSONObject readSseUntilRpcResult(InputStream is, int expectedId) {
        if (is == null) return null;
        JSONObject lastJson = null;
        StringBuilder sseData = new StringBuilder();
        final long deadlineMs = System.currentTimeMillis() + 30_000L;
        int linesRead = 0;
        final int maxLines = 4000;
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String rawLine;
            while ((rawLine = br.readLine()) != null) {
                if (++linesRead > maxLines || System.currentTimeMillis() > deadlineMs) {
                    break;
                }
                if (rawLine.startsWith("data:")) {
                    if (sseData.length() < 1_048_576) {
                        if (sseData.length() > 0) sseData.append("\n");
                        sseData.append(rawLine.substring(5).trim());
                    }
                    String maybe = sseData.toString().trim();
                    if (maybe.endsWith("}") || maybe.endsWith("]")) {
                        JSONObject obj = parseRpcPayload(maybe, expectedId);
                        if (obj != null && obj.optInt("id", -1) == expectedId && (obj.has("result") || obj.has("error"))) {
                            return obj;
                        }
                    }
                } else if (rawLine.trim().isEmpty() && sseData.length() > 0) {
                    JSONObject obj = parseRpcPayload(sseData.toString().trim(), expectedId);
                    sseData.setLength(0);
                    if (obj != null && (obj.has("result") || obj.has("error"))
                            && (!obj.has("id") || obj.optInt("id", -1) == expectedId)) {
                        lastJson = obj;
                        return obj;
                    }
                }
            }
        } catch (Throwable ignore) {
            // Fall through and return any matching RPC response already received
        }
        if (sseData.length() > 0) {
            JSONObject obj = parseRpcPayload(sseData.toString().trim(), expectedId);
            if (obj != null && (obj.has("result") || obj.has("error"))
                    && (!obj.has("id") || obj.optInt("id", -1) == expectedId)) {
                lastJson = obj;
            }
        }
        return lastJson;
    }

    private static JSONObject sendRpc(McpServer server, String method, JSONObject params, String sessionId, String protocolVersion) throws Exception {
        final int rpcId = RPC_ID.getAndIncrement();
        JSONObject req = new JSONObject();
        req.put("jsonrpc", "2.0");
        req.put("id", rpcId);
        req.put("method", method);
        req.put("params", params);
        HttpURLConnection conn = openPostFollowingRedirect(server, sessionId, protocolVersion, req.toString());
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
            String body = readBody(conn.getInputStream(), 2_097_152);
            String trimmed = body.trim();
            if (trimmed.startsWith("{")) {
                return new JSONObject(trimmed);
            }
            if (trimmed.startsWith("[")) {
                JSONArray batch = new JSONArray(trimmed);
                JSONObject first = null;
                for (int i = 0; i < batch.length(); i++) {
                    JSONObject item = batch.optJSONObject(i);
                    if (item == null) continue;
                    if (first == null) first = item;
                    if (item.has("id") && !item.isNull("id") && item.optInt("id", Integer.MIN_VALUE) == rpcId) {
                        return item;
                    }
                }
                if (first != null) return first;
            }
            JSONObject lastJson = null;
            StringBuilder sseData = new StringBuilder();
            for (String rawLine : trimmed.split("\\r?\\n")) {
                if (rawLine.startsWith("data:")) {
                    if (sseData.length() > 0) sseData.append("\n");
                    sseData.append(rawLine.substring(5).trim());
                } else if (rawLine.trim().isEmpty() && sseData.length() > 0) {
                    JSONObject obj = parseRpcPayload(sseData.toString().trim(), rpcId);
                    sseData.setLength(0);
                    if (obj != null) {
                        lastJson = obj;
                        if (obj.has("result") || obj.has("error")) return obj;
                    }
                }
            }
            if (sseData.length() > 0) {
                JSONObject obj = parseRpcPayload(sseData.toString().trim(), rpcId);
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

    private static HttpURLConnection openPostFollowingRedirect(McpServer server, String sessionId, String protocolVersion, String jsonPayload) throws Exception {
        if (server == null || isBlockedSelfMcpUrl(server.url)) {
            throw new Exception("Blocked or invalid MCP server URL");
        }
        URL initialUrl = new URL(server.url.trim());
        String targetUrl = server.url.trim();
        for (int attempt = 0; attempt < 3; attempt++) {
            URL nextUrl = new URL(targetUrl);
            if ("https".equalsIgnoreCase(initialUrl.getProtocol()) && "http".equalsIgnoreCase(nextUrl.getProtocol())) {
                throw new Exception("Blocked insecure HTTPS to HTTP redirect");
            }
            if (isBlockedSelfMcpUrl(targetUrl)) {
                throw new Exception("Blocked redirect to internal AuraGram endpoint");
            }
            boolean sameOrigin = isSameOrigin(initialUrl, nextUrl);
            HttpURLConnection conn = openPostUrl(server, targetUrl, sameOrigin);
            try {
                if (!TextUtils.isEmpty(sessionId) && sameOrigin) {
                    conn.setRequestProperty("Mcp-Session-Id", sessionId);
                }
                if (!TextUtils.isEmpty(protocolVersion)) {
                    conn.setRequestProperty("MCP-Protocol-Version", protocolVersion);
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
                        if (!isSameOrigin(initialUrl, candUrl) && !AuraCloudBrowserEngine.isSafePublicUrlResolved(candidate)) {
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

    private static String stripCrLf(String v) {
        return v == null ? "" : v.replaceAll("[\\r\\n]+", "").trim();
    }

    private static void applyAuthAndExtraHeaders(HttpURLConnection conn, McpServer server, boolean sendAuth) {
        if (!sendAuth || server == null) return;
        String primaryLower = "";
        if (!TextUtils.isEmpty(server.authToken)) {
            String tok = stripCrLf(server.authToken);
            if ("header".equalsIgnoreCase(server.authType) && !TextUtils.isEmpty(server.customHeaderName)) {
                String hdr = stripCrLf(server.customHeaderName);
                if (!TextUtils.isEmpty(hdr) && !TextUtils.isEmpty(tok)) {
                    conn.setRequestProperty(hdr, tok);
                    primaryLower = hdr.toLowerCase(Locale.US);
                }
            } else if (!TextUtils.isEmpty(tok)) {
                String bearer = tok.regionMatches(true, 0, "Bearer ", 0, 7)
                        ? ("Bearer " + tok.substring(7).trim())
                        : ("Bearer " + tok);
                conn.setRequestProperty("Authorization", bearer);
                primaryLower = "authorization";
            }
        }
        if (server.extraHeaders != null && !server.extraHeaders.isEmpty()) {
            for (Map.Entry<String, String> entry : server.extraHeaders.entrySet()) {
                String k = stripCrLf(entry.getKey());
                String v = stripCrLf(entry.getValue());
                if (k.isEmpty() || v.isEmpty()) continue;
                String kl = k.toLowerCase(Locale.US);
                if (kl.equals(primaryLower) || "content-type".equals(kl) || "accept".equals(kl)
                        || "user-agent".equals(kl) || "mcp-session-id".equals(kl)
                        || "mcp-protocol-version".equals(kl) || "host".equals(kl)
                        || "content-length".equals(kl)) {
                    continue;
                }
                conn.setRequestProperty(k, v);
            }
        }
    }

    private static HttpURLConnection openPostUrl(McpServer server, String urlStr, boolean sendAuth) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setInstanceFollowRedirects(false);
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(12000);
        conn.setReadTimeout(30000);
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        conn.setRequestProperty("Accept", "application/json, text/event-stream");
        conn.setRequestProperty("User-Agent", "AuraGram/45.7");
        applyAuthAndExtraHeaders(conn, server, sendAuth);
        return conn;
    }

    // ---- Legacy HTTP + SSE MCP Transport (2024-11-05, API-23-safe CountDownLatch) ----
    private static final class SseRpcSession implements AutoCloseable {
        private final McpServer server;
        private final URL initialUrl;
        private HttpURLConnection sseConn;
        private Thread readerThread;
        private final CountDownLatch endpointLatch = new CountDownLatch(1);
        private final ConcurrentHashMap<Integer, RpcSlot> pending = new ConcurrentHashMap<>();
        private volatile String endpointUrl = null;
        private volatile boolean endpointSameOrigin = true;
        private volatile String streamError = null;
        private volatile boolean closed = false;
        private volatile boolean streamEnded = false;

        private static final class RpcSlot {
            final CountDownLatch latch = new CountDownLatch(1);
            volatile JSONObject response = null;
            volatile String error = null;
        }

        private SseRpcSession(McpServer server, URL initialUrl) {
            this.server = server;
            this.initialUrl = initialUrl;
        }

        static SseRpcSession open(McpServer server) throws Exception {
            if (server == null || isBlockedSelfMcpUrl(server.url)) {
                throw new Exception("Blocked or invalid SSE server URL");
            }
            URL initUrl = new URL(server.url.trim());
            SseRpcSession sess = new SseRpcSession(server, initUrl);
            try {
                sess.connectAndWaitEndpoint();
                return sess;
            } catch (Throwable e) {
                sess.close();
                throw (e instanceof Exception) ? (Exception) e : new Exception(e.getMessage(), e);
            }
        }

        private void connectAndWaitEndpoint() throws Exception {
            String target = server.url.trim();
            HttpURLConnection conn = null;
            URL finalUrl = initialUrl;
            for (int attempt = 0; attempt < 3; attempt++) {
                URL next = new URL(target);
                if ("https".equalsIgnoreCase(initialUrl.getProtocol()) && "http".equalsIgnoreCase(next.getProtocol())) {
                    throw new Exception("Blocked insecure HTTPS to HTTP redirect");
                }
                if (isBlockedSelfMcpUrl(target)) {
                    throw new Exception("Blocked redirect to internal AuraGram endpoint");
                }
                boolean sameOrigin = isSameOrigin(initialUrl, next);
                conn = (HttpURLConnection) next.openConnection();
                try {
                    conn.setRequestMethod("GET");
                    conn.setInstanceFollowRedirects(false);
                    conn.setConnectTimeout(10000);
                    conn.setReadTimeout(35000);
                    conn.setRequestProperty("Accept", "text/event-stream");
                    conn.setRequestProperty("Cache-Control", "no-cache");
                    conn.setRequestProperty("User-Agent", "AuraGram/45.7");
                    applyAuthAndExtraHeaders(conn, server, sameOrigin);
                    int code = conn.getResponseCode();
                    if (attempt < 2 && (code == 301 || code == 302 || code == 307 || code == 308)) {
                        String loc = conn.getHeaderField("Location");
                        conn.disconnect();
                        if (TextUtils.isEmpty(loc)) throw new Exception("Redirect without Location header");
                        String cand = new URL(next, loc).toString();
                        if (!isSameOrigin(initialUrl, new URL(cand)) && !AuraCloudBrowserEngine.isSafePublicUrlResolved(cand)) {
                            throw new Exception("Blocked unsafe cross-origin redirect");
                        }
                        target = cand;
                        continue;
                    }
                    if (code < 200 || code >= 300) {
                        String err = readBody(conn.getErrorStream());
                        conn.disconnect();
                        throw new Exception("HTTP " + code + " " + err.substring(0, Math.min(80, err.length())));
                    }
                    String ctype = conn.getContentType();
                    if (ctype == null || !ctype.toLowerCase(Locale.US).contains("text/event-stream")) {
                        conn.disconnect();
                        throw new Exception("Response is not text/event-stream");
                    }
                    finalUrl = next;
                    break;
                } catch (Throwable e) {
                    try { conn.disconnect(); } catch (Throwable ignore) {}
                    throw e;
                }
            }
            if (conn == null) throw new Exception("SSE connection failed");
            this.sseConn = conn;
            final InputStream is = conn.getInputStream();
            final URL baseUrl = finalUrl;
            readerThread = new Thread(() -> readLoop(is, baseUrl), "AuraMcpSse");
            readerThread.setDaemon(true);
            readerThread.start();
            boolean got = endpointLatch.await(10_000L, TimeUnit.MILLISECONDS);
            if (!got || TextUtils.isEmpty(endpointUrl)) {
                String msg = !TextUtils.isEmpty(streamError) ? streamError : "Timed out waiting for SSE endpoint event";
                close();
                throw new Exception(msg);
            }
        }

        private void readLoop(InputStream is, URL baseUrl) {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                String eventType = "message";
                StringBuilder dataBuf = new StringBuilder();
                String line;
                while (!closed && (line = br.readLine()) != null) {
                    if (line.startsWith(":")) continue;
                    if (line.startsWith("event:")) {
                        eventType = line.substring(6).trim();
                    } else if (line.startsWith("data:")) {
                        if (dataBuf.length() < 1_048_576) {
                            if (dataBuf.length() > 0) dataBuf.append("\n");
                            dataBuf.append(line.substring(5).trim());
                        }
                    } else if (line.trim().isEmpty()) {
                        if (dataBuf.length() > 0) {
                            dispatchEvent(eventType, dataBuf.toString().trim(), baseUrl);
                            dataBuf.setLength(0);
                        }
                        eventType = "message";
                    }
                }
                if (!closed && dataBuf.length() > 0) {
                    dispatchEvent(eventType, dataBuf.toString().trim(), baseUrl);
                }
            } catch (Throwable e) {
                if (!closed) {
                    streamError = e.getMessage() != null ? e.getMessage() : "SSE stream closed";
                }
            } finally {
                if (TextUtils.isEmpty(streamError) && !closed) {
                    streamError = "SSE stream ended";
                }
                streamEnded = true;
                endpointLatch.countDown();
                for (RpcSlot slot : pending.values()) {
                    if (slot.response == null && TextUtils.isEmpty(slot.error)) {
                        slot.error = streamError;
                    }
                    slot.latch.countDown();
                }
            }
        }

        private void dispatchEvent(String eventType, String data, URL baseUrl) {
            String cleanData = data;
            if (cleanData.length() >= 2 && cleanData.startsWith("\"") && cleanData.endsWith("\"")) {
                cleanData = cleanData.substring(1, cleanData.length() - 1).trim();
            }
            if ("endpoint".equalsIgnoreCase(eventType)
                    || (endpointUrl == null && (cleanData.startsWith("/") || cleanData.startsWith("http://") || cleanData.startsWith("https://")))) {
                try {
                    URL resolved = new URL(baseUrl, cleanData);
                    String resolvedStr = resolved.toString();
                    boolean sameOrig = isSameOrigin(initialUrl, resolved);
                    if (isBlockedSelfMcpUrl(resolvedStr) || (!sameOrig && !AuraCloudBrowserEngine.isSafePublicUrlResolved(resolvedStr))) {
                        streamError = "Blocked unsafe SSE endpoint URL";
                    } else if ("https".equalsIgnoreCase(initialUrl.getProtocol()) && "http".equalsIgnoreCase(resolved.getProtocol())) {
                        streamError = "Blocked insecure HTTPS to HTTP SSE endpoint";
                    } else {
                        endpointUrl = resolvedStr;
                        endpointSameOrigin = sameOrig;
                    }
                } catch (Throwable e) {
                    streamError = "Invalid SSE endpoint URL";
                } finally {
                    endpointLatch.countDown();
                }
                return;
            }
            if (data.startsWith("{")) {
                JSONObject obj = parseRpcPayload(data, -1);
                if (obj != null && obj.has("id") && !obj.isNull("id")) {
                    int id = obj.optInt("id", Integer.MIN_VALUE);
                    RpcSlot slot = pending.remove(id);
                    if (slot != null) {
                        slot.response = obj;
                        slot.latch.countDown();
                    }
                }
            }
        }

        JSONObject sendRequest(String method, JSONObject params, long timeoutMs) throws Exception {
            if (TextUtils.isEmpty(endpointUrl)) {
                throw new Exception("No SSE message endpoint available");
            }
            if (closed || streamEnded) {
                throw new Exception(!TextUtils.isEmpty(streamError) ? streamError : "SSE stream closed");
            }
            int id = RPC_ID.getAndIncrement();
            RpcSlot slot = new RpcSlot();
            pending.put(id, slot);
            if (closed || streamEnded) {
                pending.remove(id);
                throw new Exception(!TextUtils.isEmpty(streamError) ? streamError : "SSE stream closed");
            }
            HttpURLConnection post = null;
            try {
                JSONObject req = new JSONObject();
                req.put("jsonrpc", "2.0");
                req.put("id", id);
                req.put("method", method);
                req.put("params", params != null ? params : new JSONObject());
                String postTarget = endpointUrl;
                boolean postSameOrig = endpointSameOrigin;
                String jsonBody = req.toString();
                int code = 0;
                for (int hop = 0; hop < 3; hop++) {
                    URL curUrl = new URL(postTarget);
                    if (isBlockedSelfMcpUrl(postTarget)) {
                        throw new Exception("Blocked redirect to internal AuraGram endpoint");
                    }
                    if ("https".equalsIgnoreCase(initialUrl.getProtocol()) && "http".equalsIgnoreCase(curUrl.getProtocol())) {
                        throw new Exception("Blocked insecure HTTPS to HTTP redirect");
                    }
                    post = openPostUrl(server, postTarget, postSameOrig);
                    post.setInstanceFollowRedirects(false);
                    try (OutputStream os = post.getOutputStream()) {
                        os.write(jsonBody.getBytes(StandardCharsets.UTF_8));
                    }
                    code = post.getResponseCode();
                    if (hop < 2 && (code == 301 || code == 302 || code == 307 || code == 308)) {
                        String loc = post.getHeaderField("Location");
                        post.disconnect();
                        post = null;
                        if (TextUtils.isEmpty(loc)) throw new Exception("Redirect without Location header");
                        URL nextUrl = new URL(curUrl, loc);
                        String cand = nextUrl.toString();
                        boolean nextSameOrig = isSameOrigin(initialUrl, nextUrl);
                        if (!nextSameOrig && !AuraCloudBrowserEngine.isSafePublicUrlResolved(cand)) {
                            throw new Exception("Blocked unsafe cross-origin redirect");
                        }
                        postTarget = cand;
                        postSameOrig = nextSameOrig;
                        continue;
                    }
                    break;
                }
                if (code < 200 || code >= 300) {
                    String errBody = post != null ? readBody(post.getErrorStream()) : "";
                    throw new Exception("HTTP " + code + " " + errBody.substring(0, Math.min(80, errBody.length())));
                }
                String body = post != null ? readBody(post.getInputStream()).trim() : "";
                if (body.startsWith("{")) {
                    JSONObject direct = parseRpcPayload(body, id);
                    if (direct != null && (direct.has("result") || direct.has("error"))) {
                        pending.remove(id);
                        return direct;
                    }
                }
            } catch (Throwable e) {
                pending.remove(id);
                throw e;
            } finally {
                if (post != null) post.disconnect();
            }
            boolean done = slot.latch.await(timeoutMs, TimeUnit.MILLISECONDS);
            pending.remove(id);
            if (!done) throw new Exception("Timed out waiting for SSE RPC reply to " + method);
            if (slot.response != null) return slot.response;
            throw new Exception(!TextUtils.isEmpty(slot.error) ? slot.error : "Empty SSE RPC reply");
        }

        void sendNotification(String method) {
            if (TextUtils.isEmpty(endpointUrl)) return;
            HttpURLConnection post = null;
            try {
                JSONObject req = new JSONObject();
                req.put("jsonrpc", "2.0");
                req.put("method", method);
                String postTarget = endpointUrl;
                boolean postSameOrig = endpointSameOrigin;
                String jsonBody = req.toString();
                for (int hop = 0; hop < 3; hop++) {
                    URL curUrl = new URL(postTarget);
                    if (isBlockedSelfMcpUrl(postTarget)) return;
                    if ("https".equalsIgnoreCase(initialUrl.getProtocol()) && "http".equalsIgnoreCase(curUrl.getProtocol())) return;
                    post = openPostUrl(server, postTarget, postSameOrig);
                    post.setInstanceFollowRedirects(false);
                    try (OutputStream os = post.getOutputStream()) {
                        os.write(jsonBody.getBytes(StandardCharsets.UTF_8));
                    }
                    int code = post.getResponseCode();
                    if (hop < 2 && (code == 301 || code == 302 || code == 307 || code == 308)) {
                        String loc = post.getHeaderField("Location");
                        post.disconnect();
                        post = null;
                        if (TextUtils.isEmpty(loc)) return;
                        URL nextUrl = new URL(curUrl, loc);
                        String cand = nextUrl.toString();
                        boolean nextSameOrig = isSameOrigin(initialUrl, nextUrl);
                        if (!nextSameOrig && !AuraCloudBrowserEngine.isSafePublicUrlResolved(cand)) return;
                        postTarget = cand;
                        postSameOrig = nextSameOrig;
                        continue;
                    }
                    break;
                }
            } catch (Throwable ignore) {
            } finally {
                if (post != null) post.disconnect();
            }
        }

        @Override
        public void close() {
            closed = true;
            if (sseConn != null) {
                try {
                    sseConn.disconnect();
                } catch (Throwable ignore) {
                }
            }
            if (readerThread != null) {
                readerThread.interrupt();
            }
            endpointLatch.countDown();
            for (RpcSlot slot : pending.values()) {
                slot.latch.countDown();
            }
            pending.clear();
        }
    }

    private static String readBody(InputStream is) {
        return readBody(is, 131_072);
    }

    private static String readBody(InputStream is, int maxChars) {
        if (is == null) return "";
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[4096];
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
