package org.auragram;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.ApplicationLoader;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Real JSON-RPC 2.0 Streamable-HTTP MCP (Model Context Protocol) Client for Aura AI.
 * Supports: initialize, tools/list, tools/call, plus live tool discovery & server persistence.
 */
public final class AuraMcpClient {

    private static final String PREFS = "auragram_mcp_servers";
    private static final String KEY_LIST = "servers_v1";
    private static final ExecutorService EXEC = Executors.newFixedThreadPool(3);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    public static final String[][] FREE_PRESETS = new String[][]{
            {"DeepWiki MCP", "https://mcp.deepwiki.com/mcp", "Ask questions about any public GitHub repo (free, no key)"},
            {"Cloudflare Docs MCP", "https://docs.mcp.cloudflare.com/mcp", "Search official Cloudflare Workers/D1/Pages docs (free, no key)"},
            {"Context7 Coding Docs", "https://mcp.context7.com/mcp", "Up-to-date docs for React, Android, Python, JS libraries (free, no key)"}
    };

    public static final class McpTool {
        public String name;
        public String description;

        public McpTool(String name, String description) {
            this.name = name;
            this.description = description != null ? description : "";
        }
    }

    public static final class McpServer {
        public String id;
        public String name;
        public String url;
        public String authToken; // optional Bearer token (kept local only)
        public boolean enabled = true;
        public String lastStatus = "Not tested";
        public List<McpTool> tools = new ArrayList<>();

        public JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("name", name != null ? name : "");
            o.put("url", url != null ? url : "");
            o.put("authToken", authToken != null ? authToken : "");
            o.put("enabled", enabled);
            o.put("lastStatus", lastStatus != null ? lastStatus : "Not tested");
            JSONArray tArr = new JSONArray();
            for (McpTool t : tools) {
                tArr.put(new JSONObject().put("name", t.name).put("description", t.description));
            }
            o.put("tools", tArr);
            return o;
        }

        public static McpServer fromJson(JSONObject o) {
            McpServer s = new McpServer();
            s.id = o.optString("id", UUID.randomUUID().toString());
            s.name = o.optString("name", "MCP Server");
            s.url = o.optString("url", "");
            s.authToken = o.optString("authToken", "");
            s.enabled = o.optBoolean("enabled", true);
            s.lastStatus = o.optString("lastStatus", "Not tested");
            JSONArray tArr = o.optJSONArray("tools");
            if (tArr != null) {
                for (int i = 0; i < tArr.length(); i++) {
                    JSONObject t = tArr.optJSONObject(i);
                    if (t != null) {
                        s.tools.add(new McpTool(t.optString("name", ""), t.optString("description", "")));
                    }
                }
            }
            return s;
        }
    }

    public interface DiscoverCallback {
        void onDone(boolean ok, String summary, List<McpTool> tools);
    }

    private AuraMcpClient() {
    }

    private static SharedPreferences prefs(Context ctx) {
        Context app = ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
        return app != null ? app.getSharedPreferences(PREFS, Context.MODE_PRIVATE) : null;
    }

    public static synchronized List<McpServer> loadServers(Context ctx) {
        List<McpServer> list = new ArrayList<>();
        SharedPreferences p = prefs(ctx);
        if (p == null) return list;
        try {
            JSONArray arr = new JSONArray(p.getString(KEY_LIST, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                list.add(McpServer.fromJson(arr.getJSONObject(i)));
            }
        } catch (Throwable ignore) {
        }
        return list;
    }

    public static synchronized void saveServers(Context ctx, List<McpServer> list) {
        SharedPreferences p = prefs(ctx);
        if (p == null) return;
        try {
            JSONArray arr = new JSONArray();
            for (McpServer s : list) arr.put(s.toJson());
            p.edit().putString(KEY_LIST, arr.toString()).apply();
        } catch (Throwable ignore) {
        }
    }

    public static synchronized void upsertServer(Context ctx, McpServer server) {
        List<McpServer> list = loadServers(ctx);
        if (TextUtils.isEmpty(server.id)) server.id = UUID.randomUUID().toString();
        boolean replaced = false;
        for (int i = 0; i < list.size(); i++) {
            if (server.id.equals(list.get(i).id)) {
                list.set(i, server);
                replaced = true;
                break;
            }
        }
        if (!replaced) list.add(server);
        saveServers(ctx, list);
    }

    public static synchronized void deleteServer(Context ctx, String id) {
        List<McpServer> list = loadServers(ctx);
        for (int i = list.size() - 1; i >= 0; i--) {
            if (id.equals(list.get(i).id)) list.remove(i);
        }
        saveServers(ctx, list);
    }

    public static int countActiveTools(Context ctx) {
        int n = 0;
        for (McpServer s : loadServers(ctx)) {
            if (s.enabled) n += s.tools.size();
        }
        return n;
    }

    public static void discoverToolsAsync(Context ctx, McpServer server, DiscoverCallback cb) {
        EXEC.execute(() -> {
            try {
                // 1. MCP initialize handshake
                JSONObject initParams = new JSONObject();
                initParams.put("protocolVersion", "2024-11-05");
                initParams.put("capabilities", new JSONObject());
                initParams.put("clientInfo", new JSONObject().put("name", "AuraGram").put("version", "24.0"));
                String sessionId = sendRpcGetSession(server, "initialize", initParams);

                // 2. tools/list
                JSONObject res = sendRpc(server, "tools/list", new JSONObject(), sessionId);
                JSONObject result = res.optJSONObject("result");
                List<McpTool> discovered = new ArrayList<>();
                if (result != null) {
                    JSONArray arr = result.optJSONArray("tools");
                    if (arr != null) {
                        for (int i = 0; i < arr.length(); i++) {
                            JSONObject t = arr.getJSONObject(i);
                            String name = t.optString("name", "");
                            String desc = t.optString("description", "");
                            if (!name.isEmpty()) discovered.add(new McpTool(name, desc));
                        }
                    }
                }
                server.tools = discovered;
                server.lastStatus = "Connected · " + discovered.size() + " tools";
                upsertServer(ctx, server);
                String summary = server.lastStatus;
                if (cb != null) MAIN.post(() -> cb.onDone(true, summary, discovered));
            } catch (Throwable e) {
                String err = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                if (err.length() > 80) err = err.substring(0, 80);
                server.lastStatus = "Error: " + err;
                upsertServer(ctx, server);
                final String finalErr = server.lastStatus;
                if (cb != null) MAIN.post(() -> cb.onDone(false, finalErr, server.tools));
            }
        });
    }

    public interface CallToolCallback {
        void onResult(String output);
    }

    public static void callToolAsync(Context ctx, String serverNameOrId, String toolName, JSONObject args, CallToolCallback cb) {
        EXEC.execute(() -> {
            String out = callToolSync(ctx, serverNameOrId, toolName, args);
            if (cb != null) MAIN.post(() -> cb.onResult(out));
        });
    }

    /**
     * Synchronous tool call invoked from AuraAiAgent background thread.
     */
    public static String callToolSync(Context ctx, String serverNameOrId, String toolName, JSONObject args) {
        McpServer target = null;
        for (McpServer s : loadServers(ctx)) {
            if (!s.enabled) continue;
            if (s.id.equals(serverNameOrId) || s.name.equalsIgnoreCase(serverNameOrId) || sanitize(s.name).equalsIgnoreCase(serverNameOrId)) {
                target = s;
                break;
            }
        }
        if (target == null) {
            return "MCP server not found or disabled: " + serverNameOrId;
        }
        try {
            String sessionId = null;
            try {
                JSONObject initParams = new JSONObject();
                initParams.put("protocolVersion", "2024-11-05");
                initParams.put("capabilities", new JSONObject());
                initParams.put("clientInfo", new JSONObject().put("name", "AuraGram").put("version", "24.0"));
                sessionId = sendRpcGetSession(target, "initialize", initParams);
            } catch (Throwable ignore) {
            }
            JSONObject params = new JSONObject();
            params.put("name", toolName);
            params.put("arguments", args != null ? args : new JSONObject());
            JSONObject res = sendRpc(target, "tools/call", params, sessionId);
            JSONObject err = res.optJSONObject("error");
            if (err != null) {
                return "MCP error: " + err.optString("message", err.toString());
            }
            JSONObject result = res.optJSONObject("result");
            if (result == null) return res.toString();
            JSONArray content = result.optJSONArray("content");
            if (content != null) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < content.length(); i++) {
                    JSONObject item = content.optJSONObject(i);
                    if (item != null) {
                        String txt = item.optString("text", "");
                        if (!txt.isEmpty()) {
                            if (sb.length() > 0) sb.append("\n");
                            sb.append(txt);
                        }
                    }
                }
                if (sb.length() > 0) return sb.toString();
            }
            return result.toString();
        } catch (Throwable e) {
            return "MCP call failed: " + e.getMessage();
        }
    }

    public static String sanitize(String s) {
        if (s == null) return "mcp";
        return s.toLowerCase().replaceAll("[^a-z0-9]+", "_").replaceAll("^_+|_+$", "");
    }

    private static String sendRpcGetSession(McpServer server, String method, JSONObject params) throws Exception {
        HttpURLConnection conn = openPost(server);
        try {
            JSONObject req = new JSONObject();
            req.put("jsonrpc", "2.0");
            req.put("id", 1);
            req.put("method", method);
            req.put("params", params);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(req.toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = conn.getResponseCode();
            String sid = conn.getHeaderField("Mcp-Session-Id");
            readBody(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream());
            if (code < 200 || code >= 300) {
                throw new Exception("HTTP " + code);
            }
            return sid;
        } finally {
            conn.disconnect();
        }
    }

    private static JSONObject sendRpc(McpServer server, String method, JSONObject params, String sessionId) throws Exception {
        HttpURLConnection conn = openPost(server);
        try {
            if (!TextUtils.isEmpty(sessionId)) {
                conn.setRequestProperty("Mcp-Session-Id", sessionId);
            }
            JSONObject req = new JSONObject();
            req.put("jsonrpc", "2.0");
            req.put("id", 2);
            req.put("method", method);
            req.put("params", params);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(req.toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = conn.getResponseCode();
            String body = readBody(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream());
            if (code < 200 || code >= 300) {
                throw new Exception("HTTP " + code + " " + body.substring(0, Math.min(80, body.length())));
            }
            // Handle both plain JSON and SSE-wrapped JSON-RPC ("data: {...}")
            String trimmed = body.trim();
            if (trimmed.startsWith("{")) {
                return new JSONObject(trimmed);
            }
            JSONObject lastJson = null;
            for (String line : trimmed.split("\n")) {
                if (line.startsWith("data:")) {
                    String d = line.substring(5).trim();
                    if (d.startsWith("{")) {
                        try {
                            JSONObject obj = new JSONObject(d);
                            lastJson = obj;
                            if (obj.has("result") || obj.has("error")) {
                                return obj;
                            }
                        } catch (Throwable ignore) {
                        }
                    }
                }
            }
            if (lastJson != null) return lastJson;
            throw new Exception("Invalid MCP response");
        } finally {
            conn.disconnect();
        }
    }

    private static HttpURLConnection openPost(McpServer server) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(server.url.trim()).openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(12000);
        conn.setReadTimeout(30000);
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        conn.setRequestProperty("Accept", "application/json, text/event-stream");
        if (!TextUtils.isEmpty(server.authToken)) {
            String tok = server.authToken.trim();
            conn.setRequestProperty("Authorization", tok.startsWith("Bearer ") ? tok : ("Bearer " + tok));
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
