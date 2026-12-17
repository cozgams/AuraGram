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
import java.net.SocketTimeoutException;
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
import java.util.concurrent.atomic.AtomicLong;

/**
 * AuraGram Remote AI Control Engine (v30.0.0):
 * Lets Antigravity, OpenCode, Claude Code, Cursor, or any MCP client remotely control AuraGram.
 *
 * Supports two clean modes behind 1 Master Kill Switch (0 MB RAM & 0% battery when OFF):
 *   1. Local MCP Server (HTTP JSON-RPC 2.0 on port 8765 over Wi-Fi / ADB / Tailscale, 83 tools)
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
    private static final String KEY_RESUME_AFTER_SWAP = "resume_after_swap";

    public static final int LOCAL_PORT = 8765;
    public static final String DEFAULT_CLOUDFLARE_URL = "https://auragram-mcp.aaateam2.workers.dev";

    private static volatile boolean running = false;
    private static volatile long startedAtMs = 0L;
    private static volatile String lastRelayStatus = "Stopped";
    private static volatile ServerSocket serverSocket;
    private static volatile HttpURLConnection activePollConn = null;
    private static Thread localServerThread;
    private static Thread cfPollerThread;
    private static final AtomicLong POLLER_GEN = new AtomicLong(0);
    private static final ExecutorService LOCAL_CLIENT_POOL = Executors.newFixedThreadPool(4);
    private static final ExecutorService CF_CMD_POOL = Executors.newFixedThreadPool(2);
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

    public static synchronized void markResumeAfterSwapIfRunning(Context ctx) {
        if (!running) return;
        SharedPreferences p = prefs(ctx);
        if (p != null) {
            p.edit().putBoolean(KEY_RESUME_AFTER_SWAP, true).commit();
        }
    }

    public static void resumeAfterSwapIfNeeded(Context ctx) {
        SharedPreferences p = prefs(ctx);
        if (p == null || !p.getBoolean(KEY_RESUME_AFTER_SWAP, false)) return;
        p.edit().putBoolean(KEY_RESUME_AFTER_SWAP, false).commit();
        final Context app = ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
        if (app == null || isRunning()) return;
        LOCAL_CLIENT_POOL.execute(() -> {
            try {
                start(app);
            } catch (Throwable ignore) {
            }
        });
    }

    public static String getLocalIpAddress() {
        String fallbackIp = null;
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface nif = ifaces.nextElement();
                if (!nif.isUp() || nif.isLoopback()) continue;
                String ifaceName = nif.getName() != null ? nif.getName().toLowerCase(Locale.US) : "";
                boolean preferred = ifaceName.startsWith("wlan") || ifaceName.startsWith("eth")
                        || ifaceName.startsWith("ap") || ifaceName.startsWith("en");
                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        String host = addr.getHostAddress();
                        if (preferred) return host;
                        if (fallbackIp == null) fallbackIp = host;
                    }
                }
            }
        } catch (Throwable ignore) {
        }
        return fallbackIp != null ? fallbackIp : "127.0.0.1";
    }

    public static String buildMcpClientConfigJson(Context ctx, boolean useCloudflare) {
        String url = useCloudflare
                ? (getCloudflareUrl(ctx) + "/mcp")
                : ("http://" + getLocalIpAddress() + ":" + LOCAL_PORT + "/mcp");
        String tok = getOrCreateToken(ctx);
        try {
            JSONObject headers = new JSONObject().put("Authorization", "Bearer " + tok);
            JSONObject server = new JSONObject().put("url", url).put("headers", headers);
            JSONObject servers = new JSONObject().put("auragram-phone", server);
            return new JSONObject().put("mcpServers", servers).toString(2);
        } catch (Throwable e) {
            return "{\"mcpServers\":{\"auragram-phone\":{\"url\":\"" + url + "\"}}}";
        }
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
        POLLER_GEN.incrementAndGet();
        lastRelayStatus = "Stopped";
        AuraBackgroundService.setRemoteControlActive(ApplicationLoader.applicationContext, false);
        HttpURLConnection pollConn = activePollConn;
        activePollConn = null;
        if (pollConn != null) {
            try { pollConn.disconnect(); } catch (Throwable ignore) {}
        }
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
            ss.setSoTimeout(5000);
            serverSocket = ss;
            addLog("Local", "MCP Server listening on :" + LOCAL_PORT);
            while (running && !ss.isClosed()) {
                try {
                    Socket client = ss.accept();
                    if (checkAutoOff(ctx)) {
                        try { client.close(); } catch (Throwable ignore) {}
                        break;
                    }
                    LOCAL_CLIENT_POOL.execute(() -> handleLocalHttp(ctx, client));
                } catch (SocketTimeoutException ste) {
                    if (checkAutoOff(ctx)) break;
                }
            }
        } catch (Throwable e) {
            if (running) {
                addLog("Local", "Server stopped: " + e.getMessage());
            }
        }
    }

    private static String readChunkedBody(BufferedInputStream bis, int maxBytes) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        while (bos.size() < maxBytes) {
            ByteArrayOutputStream lineBuf = new ByteArrayOutputStream(32);
            int c = -1;
            while (lineBuf.size() < 256 && (c = bis.read()) != -1) {
                if (c == '\n') break;
                if (c != '\r') lineBuf.write(c);
            }
            if (lineBuf.size() == 0 && c == -1) break;
            String sizeHex = new String(lineBuf.toByteArray(), StandardCharsets.US_ASCII).trim();
            int semi = sizeHex.indexOf(';');
            if (semi >= 0) sizeHex = sizeHex.substring(0, semi).trim();
            if (sizeHex.isEmpty()) continue;
            int chunkSize = Integer.parseInt(sizeHex, 16);
            if (chunkSize <= 0) break;
            int toRead = Math.min(chunkSize, maxBytes - bos.size());
            byte[] tmp = new byte[Math.min(toRead, 8192)];
            int read = 0;
            while (read < toRead) {
                int n = bis.read(tmp, 0, Math.min(tmp.length, toRead - read));
                if (n < 0) break;
                bos.write(tmp, 0, n);
                read += n;
            }
            int next = bis.read();
            if (next == '\r') bis.read();
        }
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static boolean isToolErrorText(String out) {
        if (TextUtils.isEmpty(out)) return false;
        return out.startsWith("ERROR")
                || out.startsWith("Blocked:")
                || out.startsWith("TELEGRAM_ERROR")
                || out.startsWith("Unknown tool:")
                || out.startsWith("MCP_ERROR:")
                || out.startsWith("Tool '")
                || out.startsWith("Timed out");
    }

    private static void handleLocalHttp(Context ctx, Socket sock) {
        try {
            sock.setSoTimeout(20000);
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
            String rawTarget = parts.length > 1 ? parts[1] : "/";
            int qPos = rawTarget.indexOf('?');
            String path = qPos >= 0 ? rawTarget.substring(0, qPos) : rawTarget;

            int contentLength = 0;
            boolean isChunked = false;
            String authHeader = "";
            for (int i = 1; i < hdrLines.length; i++) {
                String line = hdrLines[i];
                if (TextUtils.isEmpty(line)) continue;
                String lower = line.toLowerCase(Locale.US);
                if (lower.startsWith("content-length:")) {
                    try { contentLength = Integer.parseInt(line.substring(15).trim()); } catch (Throwable ignore) {}
                } else if (lower.startsWith("transfer-encoding:") && lower.contains("chunked")) {
                    isChunked = true;
                } else if (lower.startsWith("authorization:")) {
                    authHeader = line.substring(14).trim();
                }
            }

            if ("OPTIONS".equalsIgnoreCase(method)) {
                writeHttp(out, 204, "");
                return;
            }
            if (path.startsWith("/health")) {
                writeHttp(out, 200, "{\"ok\":true,\"service\":\"auragram-local-mcp\",\"version\":\"30.0.0\",\"toolsCount\":" + getLocalToolsCount() + ",\"port\":" + LOCAL_PORT + "}");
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
            if (isChunked) {
                bodyStr = readChunkedBody(bis, 524_288);
            } else if (contentLength > 0 && contentLength <= 524_288) {
                byte[] bodyBytes = new byte[contentLength];
                int read = 0;
                while (read < contentLength) {
                    int n = bis.read(bodyBytes, read, contentLength - read);
                    if (n < 0) break;
                    read += n;
                }
                bodyStr = new String(bodyBytes, 0, read, StandardCharsets.UTF_8);
            }

            if (path.equals("/mcp") || path.startsWith("/mcp/")) {
                if ("GET".equalsIgnoreCase(method) || "DELETE".equalsIgnoreCase(method)) {
                    writeHttp(out, 405, "{\"error\":\"Method Not Allowed. Use POST /mcp\"}");
                    return;
                }
                if ("POST".equalsIgnoreCase(method)) {
                    try {
                        String respJson = handleLocalMcpRpc(ctx, bodyStr);
                        if (respJson == null) {
                            writeHttp(out, 202, "");
                        } else {
                            writeHttp(out, 200, respJson);
                        }
                    } catch (Throwable rpcErr) {
                        String errJson = new JSONObject()
                                .put("jsonrpc", "2.0")
                                .put("id", JSONObject.NULL)
                                .put("error", new JSONObject().put("code", -32700).put("message", "Invalid JSON-RPC request"))
                                .toString();
                        writeHttp(out, 400, errJson);
                    }
                    return;
                }
            }
            writeHttp(out, 404, "{\"error\":\"Not found\"}");
        } catch (Throwable ignore) {
        } finally {
            try { sock.close(); } catch (Throwable ignore) {}
        }
    }

    private static String handleLocalMcpRpc(Context ctx, String rawBody) throws Exception {
        JSONObject rpc = new JSONObject(rawBody);
        Object id = rpc.has("id") ? rpc.get("id") : JSONObject.NULL;
        String method = rpc.optString("method", "");

        if (method.startsWith("notifications/")) {
            return null; // Signal HTTP 202 Accepted with empty body per Streamable-HTTP MCP
        }
        if ("initialize".equals(method)) {
            JSONObject res = new JSONObject()
                    .put("protocolVersion", "2025-03-26")
                    .put("capabilities", new JSONObject().put("tools", new JSONObject()))
                    .put("serverInfo", new JSONObject().put("name", "auragram-local-mcp").put("version", "30.0.0"));
            return new JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", res).toString();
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
            JSONObject resObj = new JSONObject().put("content", content);
            if (isToolErrorText(out)) {
                resObj.put("isError", true);
            }
            return new JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", resObj).toString();
        }
        return new JSONObject().put("jsonrpc", "2.0").put("id", id)
                .put("error", new JSONObject().put("code", -32601).put("message", "Method not found: " + method)).toString();
    }

    // Format: {name, description, paramsSpec ("arg:type,..."), requiredSpec ("arg1,arg2")}
    private static final String[][] LOCAL_TOOL_DEFS = new String[][]{
            {"tg_list_chats", "List recent or unread Telegram chats (main + archived)", "limit:integer,unreadOnly:boolean", ""},
            {"tg_resolve_username", "Resolve @username to Telegram dialogId, peer type, and title", "username:string", "username"},
            {"tg_read_messages", "Read recent messages and bot buttons by dialogId or username (SQLite + MTProto)", "dialogId:integer,username:string,limit:integer", ""},
            {"tg_search_messages", "Search local chats/messages and Telegram remote history by keyword", "query:string,dialogId:integer,username:string,limit:integer,remote:boolean", "query"},
            {"tg_send_message", "Send a Telegram text message (or reply) to dialogId or username", "dialogId:integer,username:string,text:string,replyToMsgId:integer", "text"},
            {"tg_click_button", "Click an inline callback/URL/WebView button or reply keyboard button on a message", "dialogId:integer,username:string,msgId:integer,buttonText:string,row:integer,col:integer,open:boolean", ""},
            {"tg_edit_message", "Edit an existing Telegram message", "dialogId:integer,username:string,messageId:integer,text:string", "messageId,text"},
            {"tg_delete_message", "Delete a Telegram message", "dialogId:integer,username:string,messageId:integer,forEveryone:boolean", "messageId"},
            {"tg_forward_message", "Forward a message between chats", "fromDialogId:integer,toDialogId:integer,messageId:integer,noQuote:boolean", "fromDialogId,toDialogId,messageId"},
            {"tg_pin_message", "Pin or unpin a message", "dialogId:integer,username:string,messageId:integer,unpin:boolean,silent:boolean", "messageId"},
            {"tg_react_message", "React to a message with emoji", "dialogId:integer,username:string,messageId:integer,emoticon:string", "messageId,emoticon"},
            {"tg_join_chat", "Join a public @username channel/group or t.me/+ invite link", "target:string", "target"},
            {"tg_leave_chat", "Leave a Telegram group or channel", "dialogId:integer,username:string", ""},
            {"tg_mute_chat", "Mute or unmute notifications for a dialog", "dialogId:integer,username:string,mute:boolean,muteSeconds:integer", ""},
            {"tg_archive_chat", "Move a chat to or from Archive", "dialogId:integer,username:string,archive:boolean", ""},
            {"tg_mark_chat_read", "Mark a single dialog as read (respects Ghost Read Mode unless force=true)", "dialogId:integer,username:string,maxId:integer,force:boolean", ""},
            {"tg_mark_all_read", "Mark all unread chats as read (respects Ghost Read Mode unless force=true)", "force:boolean", ""},
            {"tg_get_profile", "Get active Telegram account profile", "", ""},
            {"tg_login_status", "Inspect active slots 0/1, logged-in users, and Vault status", "", ""},
            {"tg_login_send_code", "Send real Telegram MTProto login OTP code to phoneNumber", "phoneNumber:string,slot:integer", "phoneNumber"},
            {"tg_login_verify_code", "Verify Telegram OTP code and complete remote login", "phoneNumber:string,phoneCodeHash:string,code:string,slot:integer", "phoneNumber,phoneCodeHash,code"},
            {"tg_login_2fa_password", "Submit Telegram 2FA cloud password via SRP", "password:string,slot:integer", "password"},
            {"tg_last_webapp_url", "Get recently opened Mini App URLs & tgWebAppData", "", ""},
            {"tg_open_webapp", "Open a Telegram bot or Mini App deep link", "botUsernameOrUrl:string", "botUsernameOrUrl"},
            {"tg_webapp_inspect", "Inspect structured DOM state of the active Mini App WebView", "", ""},
            {"tg_webapp_interact", "Click, fill, scroll, select, or wait inside the active Mini App WebView", "action:string,selector:string,text:string,value:string,waitMs:integer", "action"},
            {"tg_webapp_eval_js", "Execute JavaScript/Promises inside the active Telegram Mini App WebView", "script:string", "script"},
            {"aura_app_context", "Get live snapshot of AuraGram active account, Vault, RAM/storage, Mini Apps, and AI Team", "", ""},
            {"aura_navigate", "Navigate app UI to a tab, chat, or any AuraGram screen", "screen:string,dialogId:integer,username:string,path:string", "screen"},
            {"aura_ui_state", "Inspect active account, fragment stack, visible tab, open Mini Apps, and services", "", ""},
            {"aura_team_run", "Run the Automatic Multi-Model AI Team (Architect + Builder + Reviewer)", "task:string", "task"},
            {"aura_get_settings", "Read all AuraGram and Aura AI settings", "", ""},
            {"aura_set_setting", "Toggle or update an AuraGram or AI setting", "key:string,value:any", "key,value"},
            {"aura_vault_list", "List accounts in 100+ Account Vault", "group:string", ""},
            {"aura_vault_switch", "Switch active Telegram account to a Vault account", "accountId:string,targetSlot:integer", "accountId"},
            {"aura_vault_next", "Cycle to the next Telegram account in the 100+ Account Vault", "group:string", ""},
            {"aura_vault_prepare_new_slot", "Park an active slot into Vault (0 MB RAM) to log in another account", "label:string,group:string,targetSlot:integer", ""},
            {"aura_vault_note", "Update note or group on a Vault account", "accountId:string,note:string,group:string", "accountId"},
            {"aura_vault_health", "Full All-Account Auto Monitor health & idle report", "", ""},
            {"aura_vault_mark_done", "Mark a Vault account daily routine done/undone", "accountId:string,done:boolean", "accountId"},
            {"aura_vault_next_undone", "Switch to next account not done today", "group:string", ""},
            {"aura_vault_clean_sleeping", "Clean bloated caches on sleeping Vault accounts", "", ""},
            {"aura_vault_batch_group", "Move multiple Vault accounts to a group", "accountIds:array,group:string", "accountIds,group"},
            {"aura_clean_cache", "Inspect or run Auto-Clean (AI workspace protected)", "cleanNow:boolean", ""},
            {"aura_cloud_sync", "Run real encrypted Firebase Cloud Sync now", "", ""},
            {"aura_cloud_restore", "Restore encrypted accounts & AI settings from Firebase Cloud", "", ""},
            {"knowledge_search", "Search personal notes and docs inside aura_workspace/knowledge/", "query:string", "query"},
            {"image_generate", "Generate a free AI image via Cloudflare Flux 1 Schnell", "prompt:string", "prompt"},
            {"workspace_switch", "Switch active Aura AI project workspace", "name:string", "name"},
            {"shell_exec", "Run shell command in AuraGram workspace or Colab bridge", "cmd:string,remote:boolean", "cmd"},
            {"file_list", "List files in AuraGram workspace", "path:string", ""},
            {"file_read", "Read a file in AuraGram workspace", "path:string", "path"},
            {"file_write", "Write a file in AuraGram workspace", "path:string,content:string", "path,content"},
            {"file_edit", "Edit text in a workspace file (records 1-tap Undo)", "path:string,target:string,replacement:string", "path,target,replacement"},
            {"file_delete", "Delete a file in AuraGram workspace", "path:string", "path"},
            {"file_undo", "Undo last workspace file edit", "", ""},
            {"preview_open", "Prepare an HTML/SVG Mini App for Live Preview Studio", "path:string", "path"},
            {"web_search", "Free live web search", "query:string", "query"},
            {"web_fetch", "Fetch clean text from URL", "url:string", "url"},
            {"youtube_research", "Lookup YouTube video metadata & description", "urlOrQuery:string", "urlOrQuery"},
            {"research_papers", "Search scientific papers on arXiv & PubMed", "query:string,source:string", "query"},
            {"crypto_prices", "Get live USD crypto & TON prices via CoinGecko", "coins:string", "coins"},
            {"weather_forecast", "Get weather & 3-day forecast via Open-Meteo", "city:string", "city"},
            {"github_public", "Search public GitHub repos & releases", "query:string,repo:string", ""},
            {"app_open", "Open YouTube, Chrome, Colab, Cloud Shell, or Drive", "target:string,queryOrUrl:string", "target"},
            {"memory_read", "Read workspace MEMORY.md & USER.md", "", ""},
            {"memory_save", "Save note to Hermes memory", "note:string,file:string", "note"},
            {"memory_forget", "Remove note from Hermes memory", "keyword:string", "keyword"},
            {"skill_list", "List installed Hermes Markdown skills", "", ""},
            {"skill_read", "Read a Hermes skill", "name:string", "name"},
            {"skill_save", "Create or update a Hermes skill", "name:string,content:string", "name,content"},
            {"skill_delete", "Delete a Hermes skill", "name:string", "name"},
            {"loop_list", "List saved /loop automations", "", ""},
            {"loop_create", "Create a repeating /loop automation", "prompt:string,intervalMinutes:integer,workspace:string,notifyOnComplete:boolean", "prompt"},
            {"loop_run", "Execute a saved /loop automation immediately", "id:string", ""},
            {"loop_delete", "Delete a /loop automation", "id:string", "id"},
            {"mcp_call", "Call an external MCP server tool", "server:string,tool:string,args:object", "server,tool"},
            {"plugin_call", "Call a custom HTTP plugin", "name:string,args:object,input:string", "name"},
            {"aura_routine_list", "List Daily Bot Routine Mini Apps and today's completion", "accountId:string", ""},
            {"aura_routine_manage", "Add, remove, mark_done, or reset Daily Bot Routine", "action:string,title:string,url:string,accountId:string", "action"},
            {"aura_routine_run", "Launch next undone (or specific) Daily Routine Mini App and mark it done", "accountId:string,url:string,resetToday:boolean", ""},
            {"aura_vault_export_csv", "Export multi-account Fleet Summary CSV (zero secrets)", "", ""},
            {"aura_workspace_backup", "Export AI Workspace ZIP or sync Workspace Cloud backup", "action:string", "action"}
    };

    public static int getLocalToolsCount() {
        return LOCAL_TOOL_DEFS.length;
    }

    private static JSONArray buildLocalToolsSchema() throws Exception {
        JSONArray arr = new JSONArray();
        for (String[] d : LOCAL_TOOL_DEFS) {
            JSONObject props = new JSONObject();
            String spec = d.length > 2 ? d[2] : "";
            if (!TextUtils.isEmpty(spec)) {
                for (String item : spec.split(",")) {
                    String[] kv = item.trim().split(":");
                    if (kv.length != 2 || kv[0].isEmpty()) continue;
                    String pName = kv[0].trim();
                    String pType = kv[1].trim();
                    JSONObject pDef = new JSONObject();
                    if ("array".equals(pType)) {
                        pDef.put("type", "array").put("items", new JSONObject().put("type", "string"));
                    } else if (!"any".equals(pType)) {
                        pDef.put("type", pType);
                    }
                    props.put(pName, pDef);
                }
            }
            JSONObject schema = new JSONObject().put("type", "object").put("properties", props);
            String reqSpec = d.length > 3 ? d[3] : "";
            if (!TextUtils.isEmpty(reqSpec)) {
                JSONArray reqArr = new JSONArray();
                for (String r : reqSpec.split(",")) {
                    String tr = r.trim();
                    if (!tr.isEmpty()) reqArr.put(tr);
                }
                if (reqArr.length() > 0) schema.put("required", reqArr);
            }
            arr.put(new JSONObject()
                    .put("name", d[0])
                    .put("description", d[1])
                    .put("inputSchema", schema));
        }
        return arr;
    }

    private static void writeHttp(OutputStream out, int code, String body) throws Exception {
        byte[] bytes = body != null ? body.getBytes(StandardCharsets.UTF_8) : new byte[0];
        String statusText;
        switch (code) {
            case 200: statusText = "OK"; break;
            case 202: statusText = "Accepted"; break;
            case 204: statusText = "No Content"; break;
            case 400: statusText = "Bad Request"; break;
            case 401: statusText = "Unauthorized"; break;
            case 404: statusText = "Not Found"; break;
            case 405: statusText = "Method Not Allowed"; break;
            default: statusText = "Error"; break;
        }
        StringBuilder hdr = new StringBuilder();
        hdr.append("HTTP/1.1 ").append(code).append(' ').append(statusText).append("\r\n");
        if (bytes.length > 0) {
            hdr.append("Content-Type: application/json; charset=utf-8\r\n");
        }
        if (code == 405) {
            hdr.append("Allow: POST, OPTIONS\r\n");
        }
        hdr.append("Access-Control-Allow-Origin: *\r\n")
                .append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
                .append("Access-Control-Allow-Headers: Content-Type, Authorization, Accept, Mcp-Session-Id\r\n")
                .append("Content-Length: ").append(bytes.length).append("\r\n")
                .append("Connection: close\r\n\r\n");
        out.write(hdr.toString().getBytes(StandardCharsets.UTF_8));
        if (bytes.length > 0) out.write(bytes);
        out.flush();
    }

    // ---- Mode 2: Cloudflare Worker Global MCP Relay Poller (Smart Adaptive Polling -> 85% fewer D1 writes) ----
    private static void runCloudflarePoller(Context ctx) {
        final long myGen = POLLER_GEN.incrementAndGet();
        String device = Build.MANUFACTURER + " " + Build.MODEL;
        addLog("Cloudflare", "Connected to " + getCloudflareUrl(ctx));
        long lastActivityMs = System.currentTimeMillis();
        long lastHeartbeatWriteMs = 0L;
        while (running && myGen == POLLER_GEN.get()) {
            try {
                if (checkAutoOff(ctx)) break;
                AuraAiAgent.runDueLoopsIfNeeded(ctx);
                final String baseUrl = getCloudflareUrl(ctx);
                final String tok = getOrCreateToken(ctx);
                long now = System.currentTimeMillis();
                boolean needHb = (now - lastHeartbeatWriteMs) > 15000L;
                String pollUrl = baseUrl + "/phone/poll?device=" + URLEncoder.encode(device, "UTF-8")
                        + (needHb ? "&hb=1" : "&hb=0");

                HttpURLConnection conn = null;
                try {
                    conn = (HttpURLConnection) new URL(pollUrl).openConnection();
                    activePollConn = conn;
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
                                final String cmdId = c.optString("id", "");
                                final String tool = c.optString("tool", "");
                                final String argsJsonStr = c.optString("args_json", "{}");
                                CF_CMD_POOL.execute(() -> {
                                    String result;
                                    try {
                                        JSONObject args = new JSONObject(argsJsonStr);
                                        addLog("Cloudflare", "tools/call -> " + tool);
                                        result = AuraAiAgent.executeRemoteTool(ctx, tool, args, isFullControl(ctx));
                                    } catch (Throwable cmdErr) {
                                        result = "ERROR: Command error (" + tool + "): " + cmdErr.getMessage();
                                    }
                                    postCloudflareResult(baseUrl, tok, cmdId, result);
                                });
                            }
                            continue; // immediately poll again if work was active
                        }
                    } else {
                        readStream(conn.getErrorStream());
                        lastRelayStatus = "Cloudflare HTTP " + code;
                    }
                } finally {
                    activePollConn = null;
                    if (conn != null) conn.disconnect();
                }
            } catch (Throwable e) {
                if (running && myGen == POLLER_GEN.get()) {
                    lastRelayStatus = "Retrying Cloudflare...";
                }
            }
            if (!running || myGen != POLLER_GEN.get()) break;
            // Adaptive backoff: 1.5s while active, 3.0s when idle (>45s since last command)
            long idleMs = System.currentTimeMillis() - lastActivityMs;
            long delayMs = idleMs < 45_000L ? 1500L : 3000L;
            try {
                Thread.sleep(delayMs);
            } catch (InterruptedException ie) {
                break;
            }
        }
    }

    private static void postCloudflareResult(String baseUrl, String tok, String id, String result) {
        for (int attempt = 0; attempt < 2; attempt++) {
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
                if (code >= 200 && code < 300) return;
            } catch (Throwable ignore) {
            } finally {
                if (conn != null) conn.disconnect();
            }
            if (attempt == 0) {
                try { Thread.sleep(1500L); } catch (InterruptedException ie) { return; }
            }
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
