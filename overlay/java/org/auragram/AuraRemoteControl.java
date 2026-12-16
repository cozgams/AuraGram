package org.auragram;

import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.service.quicksettings.TileService;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.ApplicationLoader;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * AuraGram Remote AI Control Engine (v15):
 * Lets Antigravity, OpenCode, Claude Code, Cursor, or any MCP client remotely control AuraGram.
 *
 * Supports two clean modes behind 1 Master Kill Switch (0 MB RAM & 0% battery when OFF):
 *   1. Local MCP Server (HTTP JSON-RPC 2.0 on port 8765 over Wi-Fi / ADB / Tailscale)
 *   2. Cloudflare Worker Global MCP Relay (works over 4G/5G anywhere with zero PC script!)
 */
public final class AuraRemoteControl {

    private static final String PREFS = "auragram_remote_mcp";
    private static final String KEY_TOKEN = "remote_bearer_token";
    private static final String KEY_CF_URL = "cloudflare_relay_url";
    private static final String KEY_FULL_CONTROL = "remote_full_control";
    private static final String KEY_ENABLE_LOCAL = "remote_enable_local";
    private static final String KEY_ENABLE_CF = "remote_enable_cf";
    private static final String KEY_AUTO_OFF_MIN = "remote_auto_off_min";

    public static final int LOCAL_PORT = 8765;
    public static final String DEFAULT_CLOUDFLARE_URL = "https://auragram-mcp.aaateam2.workers.dev";

    private static volatile boolean running = false;
    private static volatile long startedAtMs = 0L;
    private static volatile String lastRelayStatus = "Stopped";
    private static volatile ServerSocket serverSocket;
    private static Thread localServerThread;
    private static Thread cfPollerThread;
    private static final ExecutorService LOCAL_CLIENT_POOL = Executors.newFixedThreadPool(4);
    private static final List<String> ACTIVITY_LOG = new ArrayList<>();

    private AuraRemoteControl() {
    }

    private static SharedPreferences prefs(Context ctx) {
        Context app = ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
        return app != null ? app.getSharedPreferences(PREFS, Context.MODE_PRIVATE) : null;
    }

    public static synchronized String getOrCreateToken(Context ctx) {
        SharedPreferences p = prefs(ctx);
        if (p == null) return "auragram_local_token";
        String tok = p.getString(KEY_TOKEN, "");
        if (TextUtils.isEmpty(tok) || tok.length() < 16) {
            tok = generateToken();
            p.edit().putString(KEY_TOKEN, tok).apply();
        }
        return tok;
    }

    public static synchronized String regenerateToken(Context ctx) {
        String tok = generateToken();
        SharedPreferences p = prefs(ctx);
        if (p != null) p.edit().putString(KEY_TOKEN, tok).apply();
        addLog("System", "Regenerated secret Bearer token");
        restartIfRunning(ctx);
        return tok;
    }

    public static synchronized void setToken(Context ctx, String token) {
        if (TextUtils.isEmpty(token) || token.trim().length() < 12) return;
        SharedPreferences p = prefs(ctx);
        if (p != null) p.edit().putString(KEY_TOKEN, token.trim()).apply();
    }

    public static synchronized void restartIfRunning(Context ctx) {
        if (!running) return;
        stop();
        start(ctx);
    }

    public static String testCloudflareConnection(Context ctx) {
        long t0 = System.currentTimeMillis();
        HttpURLConnection conn = null;
        try {
            String baseUrl = getCloudflareUrl(ctx);
            String tok = getOrCreateToken(ctx);
            conn = (HttpURLConnection) new URL(baseUrl + "/phone/status").openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(7000);
            conn.setReadTimeout(7000);
            conn.setRequestProperty("Authorization", "Bearer " + tok);
            int code = conn.getResponseCode();
            long ms = System.currentTimeMillis() - t0;
            if (code == 200) {
                JSONObject o = new JSONObject(readStream(conn.getInputStream()));
                boolean online = o.optBoolean("phoneOnline", false);
                int tools = o.optInt("toolsCount", getLocalToolsCount());
                boolean ai = o.optBoolean("workersAiReady", false);
                return "Cloudflare OK (" + ms + " ms)\n"
                        + "Phone Relay: " + (online ? "Online" : "Turn Master ON to connect") + "\n"
                        + "MCP Tools: " + tools + " ready\n"
                        + "Built-in Free AI: " + (ai ? "Ready (3-Model Team + Flux)" : "Off");
            }
            readStream(conn.getErrorStream());
            return "Cloudflare HTTP " + code + " (" + ms + " ms)";
        } catch (Throwable e) {
            return "Connection failed: " + e.getMessage();
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String generateToken() {
        byte[] b = new byte[18];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder("aura_");
        for (byte x : b) sb.append(String.format(Locale.US, "%02x", x & 0xff));
        return sb.toString();
    }

    public static String getCloudflareUrl(Context ctx) {
        SharedPreferences p = prefs(ctx);
        String u = p != null ? p.getString(KEY_CF_URL, DEFAULT_CLOUDFLARE_URL) : DEFAULT_CLOUDFLARE_URL;
        return TextUtils.isEmpty(u) ? DEFAULT_CLOUDFLARE_URL : u.replaceAll("/+$", "");
    }

    public static void setCloudflareUrl(Context ctx, String url) {
        SharedPreferences p = prefs(ctx);
        if (p != null) {
            String clean = url != null ? url.trim().replaceAll("/+$", "") : "";
            p.edit().putString(KEY_CF_URL, clean.isEmpty() ? DEFAULT_CLOUDFLARE_URL : clean).apply();
        }
    }

    public static boolean isFullControl(Context ctx) {
        SharedPreferences p = prefs(ctx);
        return p == null || p.getBoolean(KEY_FULL_CONTROL, true);
    }

    public static void setFullControl(Context ctx, boolean on) {
        SharedPreferences p = prefs(ctx);
        if (p != null) p.edit().putBoolean(KEY_FULL_CONTROL, on).apply();
    }

    public static boolean isLocalEnabled(Context ctx) {
        SharedPreferences p = prefs(ctx);
        return p == null || p.getBoolean(KEY_ENABLE_LOCAL, true);
    }

    public static void setLocalEnabled(Context ctx, boolean on) {
        SharedPreferences p = prefs(ctx);
        if (p != null) p.edit().putBoolean(KEY_ENABLE_LOCAL, on).apply();
    }

    public static boolean isCloudflareEnabled(Context ctx) {
        SharedPreferences p = prefs(ctx);
        return p == null || p.getBoolean(KEY_ENABLE_CF, true);
    }

    public static void setCloudflareEnabled(Context ctx, boolean on) {
        SharedPreferences p = prefs(ctx);
        if (p != null) p.edit().putBoolean(KEY_ENABLE_CF, on).apply();
    }

    public static int getAutoOffMinutes(Context ctx) {
        SharedPreferences p = prefs(ctx);
        return p != null ? p.getInt(KEY_AUTO_OFF_MIN, 120) : 120;
    }

    public static void setAutoOffMinutes(Context ctx, int mins) {
        SharedPreferences p = prefs(ctx);
        if (p != null) p.edit().putInt(KEY_AUTO_OFF_MIN, mins).apply();
    }

    public static boolean isRunning() {
        return running;
    }

    public static String getLastRelayStatus() {
        return lastRelayStatus;
    }

    public static synchronized List<String> getActivityLog() {
        return new ArrayList<>(ACTIVITY_LOG);
    }

    public static synchronized void clearActivityLog() {
        ACTIVITY_LOG.clear();
    }

    private static synchronized void addLog(String src, String msg) {
        String ts = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        ACTIVITY_LOG.add(0, "[" + ts + "] [" + src + "] " + msg);
        while (ACTIVITY_LOG.size() > 25) ACTIVITY_LOG.remove(ACTIVITY_LOG.size() - 1);
    }

    public static String getLocalIpAddress() {
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface nif = ifaces.nextElement();
                if (!nif.isUp() || nif.isLoopback()) continue;
                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        return addr.getHostAddress();
                    }
                }
            }
        } catch (Throwable ignore) {
        }
        return "127.0.0.1";
    }

    public static String buildMcpClientConfigJson(Context ctx, boolean useCloudflare) {
        String url = useCloudflare
                ? (getCloudflareUrl(ctx) + "/mcp")
                : ("http://" + getLocalIpAddress() + ":" + LOCAL_PORT + "/mcp");
        String tok = getOrCreateToken(ctx);
        return "{\n"
                + "  \"mcpServers\": {\n"
                + "    \"auragram-phone\": {\n"
                + "      \"url\": \"" + url + "\",\n"
                + "      \"headers\": {\n"
                + "        \"Authorization\": \"Bearer " + tok + "\"\n"
                + "      }\n"
                + "    }\n"
                + "  }\n"
                + "}";
    }

    public static synchronized void start(Context ctx) {
        if (running) return;
        final Context app = ctx.getApplicationContext();
        getOrCreateToken(app);
        running = true;
        startedAtMs = System.currentTimeMillis();
        lastRelayStatus = "Running · Keep-Alive ON";
        AuraBackgroundService.setRemoteControlActive(app, true);
        addLog("System", "Remote AI Control started (" + (isFullControl(app) ? "Full Control" : "Read-Only") + ")");

        if (isLocalEnabled(app)) {
            localServerThread = new Thread(() -> runLocalServer(app), "AuraLocalMcp");
            localServerThread.start();
        }
        if (isCloudflareEnabled(app)) {
            cfPollerThread = new Thread(() -> runCloudflarePoller(app), "AuraCloudflareMcp");
            cfPollerThread.start();
        }
        syncQuickSettingsTile(app);
    }

    public static synchronized void stop() {
        if (!running) return;
        running = false;
        lastRelayStatus = "Stopped";
        AuraBackgroundService.setRemoteControlActive(ApplicationLoader.applicationContext, false);
        try {
            if (serverSocket != null) {
                serverSocket.close();
                serverSocket = null;
            }
        } catch (Throwable ignore) {
        }
        if (localServerThread != null) {
            localServerThread.interrupt();
            localServerThread = null;
        }
        if (cfPollerThread != null) {
            cfPollerThread.interrupt();
            cfPollerThread = null;
        }
        addLog("System", "Remote AI Control stopped (0 MB RAM)");
        syncQuickSettingsTile(ApplicationLoader.applicationContext);
    }

    private static void syncQuickSettingsTile(Context ctx) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                Context app = ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
                if (app != null) {
                    TileService.requestListeningState(app, new ComponentName(app, AuraRemoteTileService.class));
                }
            } catch (Throwable ignore) {
            }
        }
    }

    private static boolean checkAutoOff(Context ctx) {
        int mins = getAutoOffMinutes(ctx);
        if (mins > 0 && startedAtMs > 0 && (System.currentTimeMillis() - startedAtMs) > mins * 60_000L) {
            addLog("System", "Auto-off timer reached (" + mins + "m)");
            stop();
            return true;
        }
        return false;
    }

    // ---- Mode 1: Lightweight Local HTTP MCP Server (port 8765) ----
    private static void runLocalServer(Context ctx) {
        try {
            ServerSocket ss = new ServerSocket();
            ss.setReuseAddress(true);
            ss.bind(new InetSocketAddress(LOCAL_PORT));
            serverSocket = ss;
            addLog("Local", "MCP Server listening on :" + LOCAL_PORT);
            while (running && !ss.isClosed()) {
                Socket client = ss.accept();
                if (checkAutoOff(ctx)) {
                    try { client.close(); } catch (Throwable ignore) {}
                    break;
                }
                LOCAL_CLIENT_POOL.execute(() -> handleLocalHttp(ctx, client));
            }
        } catch (Throwable e) {
            if (running) {
                addLog("Local", "Server stopped: " + e.getMessage());
            }
        }
    }

    private static void handleLocalHttp(Context ctx, Socket sock) {
        try {
            sock.setSoTimeout(15000);
            BufferedInputStream bis = new BufferedInputStream(sock.getInputStream());
            OutputStream out = sock.getOutputStream();

            ByteArrayOutputStream hdrBuf = new ByteArrayOutputStream(512);
            int ch;
            while (hdrBuf.size() < 16_384 && (ch = bis.read()) != -1) {
                hdrBuf.write(ch);
                if (ch == '\n') {
                    byte[] arr = hdrBuf.toByteArray();
                    int len = arr.length;
                    if ((len >= 4 && arr[len - 4] == '\r' && arr[len - 3] == '\n' && arr[len - 2] == '\r' && arr[len - 1] == '\n')
                            || (len >= 2 && arr[len - 2] == '\n' && arr[len - 1] == '\n')) {
                        break;
                    }
                }
            }
            String hdrText = new String(hdrBuf.toByteArray(), StandardCharsets.ISO_8859_1);
            String[] hdrLines = hdrText.split("\\r?\\n");
            String reqLine = hdrLines.length > 0 ? hdrLines[0] : "";
            if (TextUtils.isEmpty(reqLine)) return;
            String[] parts = reqLine.split(" ");
            String method = parts.length > 0 ? parts[0] : "GET";
            String path = parts.length > 1 ? parts[1] : "/";

            int contentLength = 0;
            String authHeader = "";
            for (int i = 1; i < hdrLines.length; i++) {
                String line = hdrLines[i];
                if (TextUtils.isEmpty(line)) continue;
                String lower = line.toLowerCase(Locale.US);
                if (lower.startsWith("content-length:")) {
                    try { contentLength = Integer.parseInt(line.substring(15).trim()); } catch (Throwable ignore) {}
                } else if (lower.startsWith("authorization:")) {
                    authHeader = line.substring(14).trim();
                }
            }

            if ("OPTIONS".equalsIgnoreCase(method)) {
                writeHttp(out, 204, "");
                return;
            }
            if (path.startsWith("/health")) {
                writeHttp(out, 200, "{\"ok\":true,\"service\":\"auragram-local-mcp\",\"port\":" + LOCAL_PORT + "}");
                return;
            }

            String expectedTok = getOrCreateToken(ctx);
            boolean authOk = authHeader.length() > 7
                    && authHeader.substring(0, 7).equalsIgnoreCase("Bearer ")
                    && expectedTok.equals(authHeader.substring(7).trim());
            if (!authOk) {
                writeHttp(out, 401, "{\"error\":\"Unauthorized\"}");
                return;
            }

            String bodyStr = "";
            if (contentLength > 0 && contentLength < 262_144) {
                byte[] bodyBytes = new byte[contentLength];
                int read = 0;
                while (read < contentLength) {
                    int n = bis.read(bodyBytes, read, contentLength - read);
                    if (n < 0) break;
                    read += n;
                }
                bodyStr = new String(bodyBytes, 0, read, StandardCharsets.UTF_8);
            }

            if (path.startsWith("/mcp") && "POST".equalsIgnoreCase(method)) {
                try {
                    String respJson = handleLocalMcpRpc(ctx, bodyStr);
                    writeHttp(out, 200, respJson);
                } catch (Throwable rpcErr) {
                    String errJson = new JSONObject()
                            .put("jsonrpc", "2.0")
                            .put("id", JSONObject.NULL)
                            .put("error", new JSONObject().put("code", -32700).put("message", "Invalid JSON-RPC request"))
                            .toString();
                    writeHttp(out, 400, errJson);
                }
            } else {
                writeHttp(out, 404, "{\"error\":\"Not found\"}");
            }
        } catch (Throwable ignore) {
        } finally {
            try { sock.close(); } catch (Throwable ignore) {}
        }
    }

    private static String handleLocalMcpRpc(Context ctx, String rawBody) throws Exception {
        JSONObject rpc = new JSONObject(rawBody);
        Object id = rpc.has("id") ? rpc.get("id") : JSONObject.NULL;
        String method = rpc.optString("method", "");

        if ("initialize".equals(method)) {
            JSONObject res = new JSONObject()
                    .put("protocolVersion", "2025-03-26")
                    .put("capabilities", new JSONObject().put("tools", new JSONObject()))
                    .put("serverInfo", new JSONObject().put("name", "auragram-local-mcp").put("version", "28.0.0"));
            return new JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", res).toString();
        }
        if ("notifications/initialized".equals(method)) {
            return "{\"jsonrpc\":\"2.0\",\"result\":{}}";
        }
        if ("ping".equals(method)) {
            return new JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", new JSONObject()).toString();
        }
        if ("tools/list".equals(method)) {
            return new JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", new JSONObject().put("tools", buildLocalToolsSchema())).toString();
        }
        if ("tools/call".equals(method)) {
            JSONObject params = rpc.optJSONObject("params");
            String tool = params != null ? params.optString("name", "") : "";
            JSONObject args = params != null ? params.optJSONObject("arguments") : new JSONObject();
            addLog("Local", "tools/call -> " + tool);
            String out = AuraAiAgent.executeRemoteTool(ctx, tool, args, isFullControl(ctx));
            JSONArray content = new JSONArray().put(new JSONObject().put("type", "text").put("text", out));
            return new JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", new JSONObject().put("content", content)).toString();
        }
        return new JSONObject().put("jsonrpc", "2.0").put("id", id)
                .put("error", new JSONObject().put("code", -32601).put("message", "Method not found: " + method)).toString();
    }

    private static final String[][] LOCAL_TOOL_DEFS = new String[][]{
            {"tg_list_chats", "List recent or unread Telegram chats"},
            {"tg_read_messages", "Read recent messages from dialogId"},
            {"tg_search_messages", "Search loaded chats by keyword"},
            {"tg_send_message", "Send a Telegram text message to dialogId"},
            {"tg_edit_message", "Edit an existing Telegram message"},
            {"tg_delete_message", "Delete a Telegram message"},
            {"tg_forward_message", "Forward a message between chats"},
            {"tg_pin_message", "Pin or unpin a message"},
            {"tg_react_message", "React to a message with emoji"},
            {"tg_mark_all_read", "Mark all unread chats as read"},
            {"tg_get_profile", "Get active Telegram account profile"},
            {"tg_login_status", "Inspect active slots 0/1, logged-in users, and Vault status"},
            {"tg_login_send_code", "Send real Telegram MTProto login OTP code to phoneNumber"},
            {"tg_login_verify_code", "Verify Telegram OTP code and complete remote login"},
            {"tg_login_2fa_password", "Submit Telegram 2FA cloud password via SRP"},
            {"tg_last_webapp_url", "Get recently opened Mini App URLs & tgWebAppData"},
            {"tg_open_webapp", "Open a Telegram bot or Mini App deep link"},
            {"tg_webapp_eval_js", "Execute JavaScript inside the active Telegram Mini App WebView"},
            {"aura_app_context", "Get live snapshot of AuraGram active account, Vault, RAM/storage, Mini Apps, and AI Team"},
            {"aura_team_run", "Run the Automatic Multi-Model AI Team (Architect + Builder + Reviewer)"},
            {"aura_get_settings", "Read all AuraGram settings"},
            {"aura_set_setting", "Toggle or update an AuraGram setting"},
            {"aura_vault_list", "List accounts in 100+ Account Vault"},
            {"aura_vault_switch", "Switch active Telegram account to a Vault account"},
            {"aura_vault_next", "Cycle to the next Telegram account in the 100+ Account Vault"},
            {"aura_vault_prepare_new_slot", "Park an active slot into Vault (0 MB RAM) to log in another account"},
            {"aura_vault_note", "Update note or group on a Vault account"},
            {"aura_vault_health", "Full All-Account Auto Monitor health & idle report"},
            {"aura_vault_mark_done", "Mark a Vault account daily routine done/undone"},
            {"aura_vault_next_undone", "Switch to next account not done today"},
            {"aura_vault_clean_sleeping", "Clean bloated caches on sleeping Vault accounts"},
            {"aura_vault_batch_group", "Move multiple Vault accounts to a group"},
            {"aura_clean_cache", "Inspect or run Auto-Clean (AI workspace protected)"},
            {"aura_cloud_sync", "Run real encrypted Firebase Cloud Sync now"},
            {"aura_cloud_restore", "Restore encrypted accounts & AI settings from Firebase Cloud"},
            {"knowledge_search", "Search personal notes and docs inside aura_workspace/knowledge/"},
            {"image_generate", "Generate a free AI image via Cloudflare Flux 1 Schnell"},
            {"workspace_switch", "Switch active Aura AI project workspace"},
            {"shell_exec", "Run shell command in AuraGram workspace or Colab bridge"},
            {"file_list", "List files in AuraGram workspace"},
            {"file_read", "Read a file in AuraGram workspace"},
            {"file_write", "Write a file in AuraGram workspace"},
            {"file_edit", "Edit text in a workspace file (records 1-tap Undo)"},
            {"file_delete", "Delete a file in AuraGram workspace"},
            {"file_undo", "Undo last workspace file edit"},
            {"preview_open", "Prepare an HTML Mini App for Live Preview Studio"},
            {"web_search", "Free live web search"},
            {"web_fetch", "Fetch clean text from URL"},
            {"youtube_research", "Lookup YouTube video metadata & description"},
            {"research_papers", "Search scientific papers on arXiv & PubMed"},
            {"crypto_prices", "Get live USD crypto & TON prices via CoinGecko"},
            {"weather_forecast", "Get weather & 3-day forecast via Open-Meteo"},
            {"github_public", "Search public GitHub repos & releases"},
            {"app_open", "Open YouTube, Chrome, Colab, Cloud Shell, or Drive"},
            {"memory_read", "Read workspace MEMORY.md & USER.md"},
            {"memory_save", "Save note to Hermes memory"},
            {"memory_forget", "Remove note from Hermes memory"},
            {"skill_list", "List installed Hermes Markdown skills"},
            {"skill_read", "Read a Hermes skill"},
            {"skill_save", "Create or update a Hermes skill"},
            {"skill_delete", "Delete a Hermes skill"},
            {"loop_list", "List saved /loop automations"},
            {"loop_create", "Create a repeating /loop automation"},
            {"loop_run", "Execute a saved /loop automation immediately"},
            {"loop_delete", "Delete a /loop automation"},
            {"mcp_call", "Call an external MCP server tool"},
            {"plugin_call", "Call a custom HTTP plugin"},
            {"aura_routine_list", "List Daily Bot Routine Mini Apps and today's completion"},
            {"aura_routine_manage", "Add, remove, mark_done, or reset Daily Bot Routine"},
            {"aura_vault_export_csv", "Export multi-account Fleet Summary CSV (zero secrets)"},
            {"aura_workspace_backup", "Export AI Workspace ZIP or sync Workspace Cloud backup"}
    };

    public static int getLocalToolsCount() {
        return LOCAL_TOOL_DEFS.length;
    }

    private static JSONArray buildLocalToolsSchema() throws Exception {
        JSONArray arr = new JSONArray();
        for (String[] d : LOCAL_TOOL_DEFS) {
            arr.put(new JSONObject()
                    .put("name", d[0])
                    .put("description", d[1])
                    .put("inputSchema", new JSONObject().put("type", "object").put("properties", new JSONObject())));
        }
        return arr;
    }

    private static void writeHttp(OutputStream out, int code, String body) throws Exception {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String statusText = code == 200 ? "OK" : (code == 204 ? "No Content" : (code == 400 ? "Bad Request" : (code == 401 ? "Unauthorized" : "Error")));
        String hdr = "HTTP/1.1 " + code + " " + statusText + "\r\n"
                + "Content-Type: application/json; charset=utf-8\r\n"
                + "Access-Control-Allow-Origin: *\r\n"
                + "Access-Control-Allow-Headers: Content-Type, Authorization, Accept\r\n"
                + "Content-Length: " + bytes.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.UTF_8));
        if (bytes.length > 0) out.write(bytes);
        out.flush();
    }

    // ---- Mode 2: Cloudflare Worker Global MCP Relay Poller (Smart Adaptive Polling -> 85% fewer D1 writes) ----
    private static void runCloudflarePoller(Context ctx) {
        String device = Build.MANUFACTURER + " " + Build.MODEL;
        addLog("Cloudflare", "Connected to " + getCloudflareUrl(ctx));
        long lastActivityMs = System.currentTimeMillis();
        long lastHeartbeatWriteMs = 0L;
        while (running) {
            try {
                if (checkAutoOff(ctx)) break;
                AuraAiAgent.runDueLoopsIfNeeded(ctx);
                String baseUrl = getCloudflareUrl(ctx);
                String tok = getOrCreateToken(ctx);
                long now = System.currentTimeMillis();
                boolean needHb = (now - lastHeartbeatWriteMs) > 15000L;
                String pollUrl = baseUrl + "/phone/poll?device=" + URLEncoder.encode(device, "UTF-8")
                        + (needHb ? "&hb=1" : "&hb=0");

                HttpURLConnection conn = null;
                try {
                    conn = (HttpURLConnection) new URL(pollUrl).openConnection();
                    conn.setRequestMethod("GET");
                    conn.setConnectTimeout(8000);
                    conn.setReadTimeout(10000);
                    conn.setRequestProperty("Authorization", "Bearer " + tok);

                    int code = conn.getResponseCode();
                    if (code == 200) {
                        if (needHb) lastHeartbeatWriteMs = now;
                        lastRelayStatus = "Online · Cloudflare Connected";
                        String raw = readStream(conn.getInputStream());
                        JSONObject obj = new JSONObject(raw);
                        JSONArray cmds = obj.optJSONArray("commands");
                        if (cmds != null && cmds.length() > 0) {
                            lastActivityMs = System.currentTimeMillis();
                            for (int i = 0; i < cmds.length(); i++) {
                                JSONObject c = cmds.optJSONObject(i);
                                if (c == null) continue;
                                String cmdId = c.optString("id", "");
                                String tool = c.optString("tool", "");
                                String result;
                                try {
                                    JSONObject args = new JSONObject(c.optString("args_json", "{}"));
                                    addLog("Cloudflare", "tools/call -> " + tool);
                                    result = AuraAiAgent.executeRemoteTool(ctx, tool, args, isFullControl(ctx));
                                } catch (Throwable cmdErr) {
                                    result = "Command error (" + tool + "): " + cmdErr.getMessage();
                                }
                                postCloudflareResult(baseUrl, tok, cmdId, result);
                            }
                            continue; // immediately poll again if work was active
                        }
                    } else {
                        readStream(conn.getErrorStream());
                        lastRelayStatus = "Cloudflare HTTP " + code;
                    }
                } finally {
                    if (conn != null) conn.disconnect();
                }
            } catch (Throwable e) {
                if (running) {
                    lastRelayStatus = "Retrying Cloudflare...";
                }
            }
            // Adaptive backoff: 1.5s while active, 5.5s when idle (>45s since last command)
            long idleMs = System.currentTimeMillis() - lastActivityMs;
            long delayMs = idleMs < 45_000L ? 1500L : 5500L;
            try {
                Thread.sleep(delayMs);
            } catch (InterruptedException ie) {
                break;
            }
        }
    }

    private static void postCloudflareResult(String baseUrl, String tok, String id, String result) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(baseUrl + "/phone/result").openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(12000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Authorization", "Bearer " + tok);
            JSONObject body = new JSONObject().put("id", id).put("result", result != null ? result : "");
            try (OutputStream os = conn.getOutputStream()) {
                os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = conn.getResponseCode();
            readStream(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
        } catch (Throwable ignore) {
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String readStream(InputStream is) {
        if (is == null) return "";
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[2048];
            int n;
            while ((n = br.read(buf)) > 0) sb.append(buf, 0, n);
            return sb.toString();
        } catch (Throwable e) {
            return "";
        }
    }
}
