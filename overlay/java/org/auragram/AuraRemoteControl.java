package org.auragram;

import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.service.quicksettings.TileService;
import android.text.TextUtils;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.ApplicationLoader;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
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
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicLong;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * AuraGram Remote AI Control Engine (v45.7.0):
 * Lets Antigravity, OpenCode, Claude Code, Cursor, or any MCP client remotely control AuraGram.
 *
 * Supports two clean modes behind 1 Master Kill Switch (0 MB RAM & 0% battery when OFF):
 *   1. Local MCP Server (HTTP JSON-RPC 2.0 on port 8765 over Wi-Fi / ADB / Tailscale, 134 tools)
 *   2. Cloudflare Worker Instant WebSocket Durable Object Relay (with automatic HTTP long-poll fallback)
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
    private static final String KEY_DEVICE_ID = "remote_device_id";
    private static final String KEY_DEVICE_NAME = "remote_device_name";

    public static final int LOCAL_PORT = 8765;
    public static final String SERVER_VERSION = "45.7.0";
    private static final int MAX_TOOL_RESULT_CHARS = 60_000;
    private static final Semaphore UNAUTH_HTTP_SLOTS = new Semaphore(4);
    public static final String DEFAULT_CLOUDFLARE_URL = "https://auragram-mcp.aaateam2.workers.dev";

    private static volatile boolean running = false;
    private static volatile long startedAtMs = 0L;
    private static volatile String lastRelayStatus = "Stopped";
    private static final CopyOnWriteArraySet<Runnable> STATUS_LISTENERS = new CopyOnWriteArraySet<>();
    private static final SecureRandom RNG = new SecureRandom();
    private static volatile ServerSocket serverSocket;
    private static volatile HttpURLConnection activePollConn = null;
    private static volatile Socket activeWsSocket = null;
    private static volatile long wsCooldownUntilMs = 0L;
    private static volatile String activeCfBaseUrl = "";
    private static volatile String activeCfToken = "";
    private static Thread localServerThread;
    private static Thread cfPollerThread;
    private static final AtomicLong LOCAL_GEN = new AtomicLong(0);
    private static final AtomicLong POLLER_GEN = new AtomicLong(0);
    private static final ExecutorService LOCAL_CLIENT_POOL = Executors.newFixedThreadPool(8, AuraUiHelper.daemonFactory("AuraMcpLocal"));
    private static final ExecutorService CF_CMD_POOL = Executors.newFixedThreadPool(4, AuraUiHelper.daemonFactory("AuraMcpCf"));
    private static volatile String activeSessionId = "";
    private static final List<String> ACTIVITY_LOG = new ArrayList<>();

    private AuraRemoteControl() {
    }

    private static SharedPreferences prefs(Context ctx) {
        Context app = ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
        return app != null ? app.getSharedPreferences(PREFS, Context.MODE_PRIVATE) : null;
    }

    public static synchronized String getOrCreateToken(Context ctx) {
        SharedPreferences p = prefs(ctx);
        if (p == null) return "";
        String tok = p.getString(KEY_TOKEN, "").replaceAll("[\\r\\n]+", "").trim();
        if (TextUtils.isEmpty(tok) || tok.length() < 12) {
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

    public static synchronized String setTokenReturn(Context ctx, String token) {
        setToken(ctx, token);
        return getOrCreateToken(ctx);
    }

    public static synchronized String getOrCreateDeviceId(Context ctx) {
        SharedPreferences p = prefs(ctx);
        if (p == null) return "dev_local";
        String id = p.getString(KEY_DEVICE_ID, "");
        if (TextUtils.isEmpty(id) || id.length() < 8) {
            byte[] b = new byte[6];
            RNG.nextBytes(b);
            StringBuilder sb = new StringBuilder("dev_");
            for (byte x : b) sb.append(String.format(Locale.US, "%02x", x & 0xff));
            id = sb.toString();
            p.edit().putString(KEY_DEVICE_ID, id).apply();
        }
        return id;
    }

    public static synchronized String getDeviceName(Context ctx) {
        SharedPreferences p = prefs(ctx);
        String name = p != null ? p.getString(KEY_DEVICE_NAME, "") : "";
        if (!TextUtils.isEmpty(name)) return name.trim();
        return AuraConfig.formatHardwareModel();
    }

    public static synchronized void setDeviceName(Context ctx, String name) {
        SharedPreferences p = prefs(ctx);
        if (p == null) return;
        String clean = name != null ? name.trim() : "";
        if (clean.length() > 32) clean = clean.substring(0, 32).trim();
        if (clean.isEmpty()) {
            p.edit().remove(KEY_DEVICE_NAME).apply();
        } else {
            p.edit().putString(KEY_DEVICE_NAME, clean).apply();
        }
    }

    public static synchronized void setToken(Context ctx, String token) {
        if (TextUtils.isEmpty(token)) return;
        String clean = token.replaceAll("[\\r\\n]+", "").trim();
        if (clean.length() < 12) return;
        SharedPreferences p = prefs(ctx);
        if (p != null) p.edit().putString(KEY_TOKEN, clean).apply();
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
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(7000);
            conn.setReadTimeout(7000);
            conn.setRequestProperty("Authorization", "Bearer " + tok);
            conn.setRequestProperty("User-Agent", "AuraGram/" + SERVER_VERSION);
            int code = conn.getResponseCode();
            long ms = System.currentTimeMillis() - t0;
            if (code == 200) {
                JSONObject o = new JSONObject(readStream(conn.getInputStream()));
                boolean online = o.optBoolean("phoneOnline", false);
                String defaultTransport = online ? "connected" : "offline";
                String transport = !o.isNull("transport") ? o.optString("transport", defaultTransport) : defaultTransport;
                int tools = o.optInt("toolsCount", getLocalToolsCount());
                boolean ai = o.optBoolean("workersAiReady", false);
                boolean wsReady = o.optBoolean("wsRelayReady", false);
                return "Cloudflare OK (" + ms + " ms)\n"
                        + "Phone Relay: " + (online ? ("Online (" + transport + ")") : "Standby (turn Master ON to connect)") + "\n"
                        + "Instant WebSocket: " + (wsReady ? "Ready" : "Off") + "\n"
                        + "MCP Tools: " + tools + " ready\n"
                        + "Built-in Free AI: " + (ai ? "Ready (Gemma 4 + Llama 3.3 + Flux 2)" : "Off");
            }
            readStream(conn.getErrorStream());
            return "Cloudflare HTTP " + code + " (" + ms + " ms)";
        } catch (Throwable e) {
            return "Connection failed: " + AuraUiHelper.friendlyNetworkError(e, "Could not reach Cloudflare relay.");
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String generateToken() {
        byte[] b = new byte[18];
        RNG.nextBytes(b);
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
        setCloudflareUrlChecked(ctx, url);
    }

    public static boolean setCloudflareUrlChecked(Context ctx, String url) {
        SharedPreferences p = prefs(ctx);
        if (p == null) return false;
        String clean = url != null ? url.replaceAll("\\s+", "") : "";
        if (clean.isEmpty()) {
            p.edit().putString(KEY_CF_URL, DEFAULT_CLOUDFLARE_URL).apply();
            return true;
        }
        if (!clean.startsWith("http://") && !clean.startsWith("https://")) {
            clean = "https://" + clean;
        }
        clean = clean.replaceAll("/+$", "");
        if (clean.endsWith("/mcp")) {
            clean = clean.substring(0, clean.length() - 4).replaceAll("/+$", "");
        }
        try {
            URL parsed = new URL(clean);
            if (TextUtils.isEmpty(parsed.getHost())) return false;
        } catch (Throwable ignore) {
            return false;
        }
        if (!AuraCloudBrowserEngine.isSafePublicUrl(clean) || AuraMcpClient.isBlockedSelfMcpUrl(clean)) {
            return false;
        }
        p.edit().putString(KEY_CF_URL, clean).apply();
        return true;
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

    public static void addStatusListener(Runnable listener) {
        if (listener != null) STATUS_LISTENERS.add(listener);
    }

    public static void removeStatusListener(Runnable listener) {
        if (listener != null) STATUS_LISTENERS.remove(listener);
    }

    private static void notifyStatusListeners() {
        if (STATUS_LISTENERS.isEmpty()) return;
        org.telegram.messenger.AndroidUtilities.runOnUIThread(() -> {
            for (Runnable r : STATUS_LISTENERS) {
                try { r.run(); } catch (Throwable ignore) {}
            }
        });
    }

    private static void setRelayStatus(String status) {
        if (TextUtils.equals(lastRelayStatus, status)) return;
        lastRelayStatus = status;
        notifyStatusListeners();
    }

    public static synchronized List<String> getActivityLog() {
        return new ArrayList<>(ACTIVITY_LOG);
    }

    public static synchronized void clearActivityLog() {
        ACTIVITY_LOG.clear();
        notifyStatusListeners();
    }

    private static synchronized void addLog(String src, String msg) {
        String ts = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        ACTIVITY_LOG.add(0, "[" + ts + "] [" + src + "] " + msg);
        while (ACTIVITY_LOG.size() > 25) ACTIVITY_LOG.remove(ACTIVITY_LOG.size() - 1);
        notifyStatusListeners();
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
        Thread t = new Thread(() -> {
            try {
                start(app);
            } catch (Throwable ignore) {
            }
        }, "AuraRemoteResume");
        t.setDaemon(true);
        t.start();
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

    private static String buildDeviceSlug(Context ctx) {
        String slug = getDeviceName(ctx).toLowerCase(Locale.US).replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        if (TextUtils.isEmpty(slug)) slug = "phone";
        if (slug.length() > 20) slug = slug.substring(0, 20).replaceAll("-+$", "");
        return "auragram-" + slug;
    }

    public static String getMcpEndpointUrl(Context ctx, boolean useCloudflare) {
        return useCloudflare
                ? (getCloudflareUrl(ctx) + "/mcp")
                : ("http://" + getLocalIpAddress() + ":" + LOCAL_PORT + "/mcp");
    }

    public static String buildMcpClientConfigJson(Context ctx, boolean useCloudflare) {
        String url = getMcpEndpointUrl(ctx, useCloudflare);
        String tok = getOrCreateToken(ctx);
        String serverKey = buildDeviceSlug(ctx);
        try {
            JSONObject headers = new JSONObject().put("Authorization", "Bearer " + tok);
            JSONObject server = new JSONObject().put("url", url).put("headers", headers);
            JSONObject servers = new JSONObject().put(serverKey, server);
            return new JSONObject().put("mcpServers", servers).toString(2).replace("\\/", "/");
        } catch (Throwable e) {
            return "{\"mcpServers\":{\"" + serverKey + "\":{\"url\":\"" + url + "\"}}}";
        }
    }

    public static String buildClaudeCliCommand(Context ctx, boolean useCloudflare) {
        String url = getMcpEndpointUrl(ctx, useCloudflare);
        String tok = getOrCreateToken(ctx);
        String serverKey = buildDeviceSlug(ctx);
        return "claude mcp add --transport http " + serverKey + " " + url + " --header \"Authorization: Bearer " + tok + "\"";
    }

    public static String buildVsCodeMcpConfigJson(Context ctx, boolean useCloudflare) {
        String url = getMcpEndpointUrl(ctx, useCloudflare);
        String tok = getOrCreateToken(ctx);
        String serverKey = buildDeviceSlug(ctx);
        try {
            JSONObject headers = new JSONObject().put("Authorization", "Bearer " + tok);
            JSONObject server = new JSONObject().put("type", "http").put("url", url).put("headers", headers);
            JSONObject servers = new JSONObject().put(serverKey, server);
            return new JSONObject().put("servers", servers).toString(2).replace("\\/", "/");
        } catch (Throwable e) {
            return "{\"servers\":{\"" + serverKey + "\":{\"type\":\"http\",\"url\":\"" + url + "\"}}}";
        }
    }

    public static String buildOpenCodeMcpConfigJson(Context ctx, boolean useCloudflare) {
        String url = getMcpEndpointUrl(ctx, useCloudflare);
        String tok = getOrCreateToken(ctx);
        String serverKey = buildDeviceSlug(ctx);
        try {
            JSONObject headers = new JSONObject().put("Authorization", "Bearer " + tok);
            JSONObject server = new JSONObject().put("type", "remote").put("url", url).put("headers", headers);
            JSONObject mcp = new JSONObject().put(serverKey, server);
            return new JSONObject().put("mcp", mcp).toString(2).replace("\\/", "/");
        } catch (Throwable e) {
            return "{\"mcp\":{\"" + serverKey + "\":{\"type\":\"remote\",\"url\":\"" + url + "\"}}}";
        }
    }

    public static synchronized void start(Context ctx) {
        if (running) return;
        final Context app = ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
        if (app == null) return;
        final boolean localOn = isLocalEnabled(app);
        final boolean cfOn = isCloudflareEnabled(app);
        if (!localOn && !cfOn) {
            addLog("System", "Remote AI Control not started: enable Local or Cloudflare relay first.");
            return;
        }
        String tok = getOrCreateToken(app);
        running = true;
        wsCooldownUntilMs = 0L;
        startedAtMs = System.currentTimeMillis();
        setRelayStatus("Running · Keep-Alive ON");
        activeCfBaseUrl = cfOn ? getCloudflareUrl(app) : "";
        activeCfToken = cfOn ? tok : "";
        final String mySessionId = cfOn ? java.util.UUID.randomUUID().toString().replace("-", "") : "";
        activeSessionId = mySessionId;
        final long localGen = LOCAL_GEN.incrementAndGet();
        final long pollGen = POLLER_GEN.incrementAndGet();
        AuraBackgroundService.setRemoteControlActive(app, true);
        addLog("System", "Remote AI Control started (" + (isFullControl(app) ? "Full Control" : "Read-Only") + ")");

        if (localOn) {
            localServerThread = new Thread(() -> runLocalServer(app, localGen), "AuraLocalMcp");
            localServerThread.setDaemon(true);
            localServerThread.start();
        }
        if (cfOn) {
            cfPollerThread = new Thread(() -> runCloudflarePoller(app, pollGen, mySessionId), "AuraCloudflareMcp");
            cfPollerThread.setDaemon(true);
            cfPollerThread.start();
        }
        syncQuickSettingsTile(app);
    }

    public static synchronized void stop() {
        if (!running) return;
        running = false;
        final long stopAtMs = System.currentTimeMillis();
        LOCAL_GEN.incrementAndGet();
        final long stopPollGen = POLLER_GEN.incrementAndGet();
        setRelayStatus("Stopped");
        final Context app = ApplicationLoader.applicationContext;
        AuraBackgroundService.setRemoteControlActive(app, false);
        final HttpURLConnection pollConn = activePollConn;
        activePollConn = null;
        final Socket wsSock = activeWsSocket;
        activeWsSocket = null;
        final ServerSocket ss = serverSocket;
        serverSocket = null;
        final String offlineBase = !TextUtils.isEmpty(activeCfBaseUrl)
                ? activeCfBaseUrl
                : (app != null && isCloudflareEnabled(app) ? getCloudflareUrl(app) : "");
        final String offlineTok = !TextUtils.isEmpty(activeCfToken)
                ? activeCfToken
                : (app != null && isCloudflareEnabled(app) ? getOrCreateToken(app) : "");
        final String offlineSessionId = activeSessionId;
        activeCfBaseUrl = "";
        activeCfToken = "";
        activeSessionId = "";
        final boolean sendCfOffline = !TextUtils.isEmpty(offlineBase) && !TextUtils.isEmpty(offlineTok);
        if (pollConn != null || wsSock != null || ss != null || sendCfOffline) {
            Thread stopThread = new Thread(() -> {
                if (wsSock != null) {
                    try { wsSock.close(); } catch (Throwable ignore) {}
                }
                if (pollConn != null) {
                    try { pollConn.disconnect(); } catch (Throwable ignore) {}
                }
                if (ss != null) {
                    try { ss.close(); } catch (Throwable ignore) {}
                }
                if (sendCfOffline) {
                    boolean credsOrToggleChanged = app == null
                            || !isCloudflareEnabled(app)
                            || !offlineTok.equals(getOrCreateToken(app))
                            || !offlineBase.equals(getCloudflareUrl(app));
                    if (!TextUtils.isEmpty(offlineSessionId) || (!running && POLLER_GEN.get() == stopPollGen) || credsOrToggleChanged) {
                        postCloudflareOffline(offlineBase, offlineTok, stopAtMs, offlineSessionId);
                    }
                }
            }, "AuraRemoteStop");
            stopThread.setDaemon(true);
            stopThread.start();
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
        syncQuickSettingsTile(app);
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
    private static final class PayloadTooLargeException extends Exception {
    }

    private static void runLocalServer(Context ctx, final long myGen) {
        ServerSocket ss = null;
        try {
            for (int bindAttempt = 0; bindAttempt < 4; bindAttempt++) {
                if (!running || myGen != LOCAL_GEN.get()) return;
                ServerSocket candidate = new ServerSocket();
                try {
                    candidate.setReuseAddress(true);
                    candidate.bind(new InetSocketAddress(LOCAL_PORT));
                    candidate.setSoTimeout(5000);
                    ss = candidate;
                    break;
                } catch (java.net.BindException be) {
                    try { candidate.close(); } catch (Throwable ignore) {}
                    if (bindAttempt == 3 || !running || myGen != LOCAL_GEN.get()) throw be;
                    try { Thread.sleep(80); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); return; }
                }
            }
            if (ss == null || !running || myGen != LOCAL_GEN.get()) {
                return;
            }
            serverSocket = ss;
            if (!running || myGen != LOCAL_GEN.get()) {
                return;
            }
            addLog("Local", "MCP Server listening on :" + LOCAL_PORT);
            while (running && myGen == LOCAL_GEN.get() && !ss.isClosed()) {
                try {
                    Socket client = ss.accept();
                    if (!running || myGen != LOCAL_GEN.get() || checkAutoOff(ctx)) {
                        try { client.close(); } catch (Throwable ignore) {}
                        break;
                    }
                    LOCAL_CLIENT_POOL.execute(() -> handleLocalHttp(ctx, client));
                } catch (SocketTimeoutException ste) {
                    if (!running || myGen != LOCAL_GEN.get() || checkAutoOff(ctx)) break;
                }
            }
        } catch (Throwable e) {
            if (running && myGen == LOCAL_GEN.get()) {
                addLog("Local", "Server stopped: " + AuraUiHelper.friendlyNetworkError(e, "Local MCP stopped"));
            }
        } finally {
            if (ss != null) {
                try { ss.close(); } catch (Throwable ignore) {}
                if (serverSocket == ss) serverSocket = null;
            }
        }
    }

    private static String readChunkedBody(BufferedInputStream bis, int maxBytes) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        int blankLines = 0;
        while (true) {
            ByteArrayOutputStream lineBuf = new ByteArrayOutputStream(32);
            int c = -1;
            while (lineBuf.size() < 256 && (c = bis.read()) != -1) {
                if (c == '\n') break;
                if (c != '\r') lineBuf.write(c);
            }
            if (lineBuf.size() >= 256 && c != '\n') {
                throw new IllegalArgumentException("Chunk header too long");
            }
            if (lineBuf.size() == 0 && c == -1) {
                throw new EOFException("Unexpected EOF in chunked body");
            }
            String sizeHex = new String(lineBuf.toByteArray(), StandardCharsets.US_ASCII).trim();
            int semi = sizeHex.indexOf(';');
            if (semi >= 0) sizeHex = sizeHex.substring(0, semi).trim();
            if (sizeHex.isEmpty()) {
                if (++blankLines > 1) throw new IllegalArgumentException("Too many blank lines in chunked body");
                continue;
            }
            blankLines = 0;
            if (sizeHex.startsWith("-") || sizeHex.startsWith("+")) {
                throw new IllegalArgumentException("Invalid HTTP chunk size");
            }
            long chunkLen = Long.parseLong(sizeHex, 16);
            if (chunkLen < 0L) {
                throw new IllegalArgumentException("Negative HTTP chunk size");
            }
            if (chunkLen == 0L) {
                for (int t = 0; t < 32; t++) {
                    ByteArrayOutputStream tr = new ByteArrayOutputStream(64);
                    int tc = -1;
                    while (tr.size() < 512 && (tc = bis.read()) != -1) {
                        if (tc == '\n') break;
                        if (tc != '\r') tr.write(tc);
                    }
                    if (tr.size() == 0 || tc == -1) break;
                }
                break;
            }
            if ((long) bos.size() + chunkLen > maxBytes) {
                throw new PayloadTooLargeException();
            }
            int chunkSize = (int) chunkLen;
            byte[] tmp = new byte[Math.min(chunkSize, 8192)];
            int read = 0;
            while (read < chunkSize) {
                int n = bis.read(tmp, 0, Math.min(tmp.length, chunkSize - read));
                if (n < 0) throw new EOFException("Truncated chunked HTTP body");
                bos.write(tmp, 0, n);
                read += n;
            }
            int next = bis.read();
            if (next < 0) throw new EOFException("Missing CRLF after chunk");
            if (next == '\r') {
                int lf = bis.read();
                if (lf < 0) throw new EOFException("Missing LF after chunk CR");
                if (lf != '\n') throw new IllegalArgumentException("Invalid CRLF after chunk");
            } else if (next != '\n') {
                throw new IllegalArgumentException("Invalid delimiter after chunk");
            }
        }
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static boolean isToolErrorText(String out) {
        if (TextUtils.isEmpty(out)) return false;
        return out.startsWith("ERROR")
                || out.startsWith("Error:")
                || out.startsWith("Blocked:")
                || out.startsWith("TELEGRAM_ERROR")
                || out.startsWith("Unknown tool:")
                || out.startsWith("MCP_ERROR:")
                || out.startsWith("Tool '")
                || out.startsWith("Timed out")
                || out.startsWith("JS_ERROR:")
                || out.startsWith("TIMEOUT:")
                || out.startsWith("NOT_FOUND:")
                || out.startsWith("Unsupported ")
                || out.startsWith("Failed to ")
                || out.startsWith("Workspace backup failed:")
                || out.startsWith("Write failed:")
                || out.startsWith("Edit failed:")
                || out.startsWith("Delete failed:")
                || out.startsWith("Undo failed:")
                || out.startsWith("YouTube lookup failed:")
                || out.startsWith("Could not open app/URL:")
                || out.startsWith("Export failed:")
                || out.startsWith("File not found:")
                || out.startsWith("Preview file not found:")
                || out.startsWith("Not signed in to AuraGram Cloud.")
                || out.startsWith("Invalid or empty URL.")
                || out.startsWith("Loop not found:")
                || out.startsWith("Directory not found:")
                || out.startsWith("Directory or file not found:")
                || out.startsWith("Not found:")
                || out.startsWith("Refused:")
                || out.startsWith("Account not found in Vault:")
                || out.startsWith("Blocked by ")
                || out.startsWith("Unknown mode '")
                || out.startsWith("Target snippet not found in ")
                || out.startsWith("File too large for in-place edit")
                || out.startsWith("Empty URL.")
                || out.startsWith("Empty command.")
                || out.startsWith("Empty query.")
                || out.startsWith("Empty memory note.")
                || out.startsWith("Empty note.")
                || out.startsWith("Web search unavailable")
                || out.startsWith("City not found:")
                || out.startsWith("Invalid GitHub repository format")
                || out.startsWith("JS_BRIDGE_ERR:")
                || out.startsWith("INVALID_SELECTOR:")
                || out.startsWith("Plugin error:")
                || out.startsWith("Custom plugin not found:")
                || out.startsWith("Shell error:")
                || out.startsWith("Fetch failed:")
                || out.startsWith("Transcription failed:")
                || out.startsWith("Push failed")
                || out.endsWith("[Command stopped]")
                || out.endsWith("[Timed out]")
                || out.startsWith("Sandbox failed")
                || out.startsWith("Saved backup failed:")
                || out.startsWith("Remote bridge ")
                || out.startsWith("APPROVAL_REQUIRED_OR_DENIED:")
                || out.startsWith("PAUSED_USER_IN_CONTROL:")
                || out.startsWith("USER_IN_CONTROL:")
                || out.startsWith("CANCELLED:")
                || out.startsWith("Cancelled")
                || out.startsWith("Interrupted ")
                || out.startsWith("[Command stopped]")
                || out.startsWith("[Timed out]")
                || out.endsWith(" cancelled]");
    }

    private static String truncateToolResult(String out) {
        if (out == null) return "";
        if (out.length() <= MAX_TOOL_RESULT_CHARS) return out;
        return out.substring(0, MAX_TOOL_RESULT_CHARS) + "\n... [truncated at 60,000 chars]";
    }

    private static void handleLocalHttp(Context ctx, Socket sock) {
        boolean gotUnauthPermit = UNAUTH_HTTP_SLOTS.tryAcquire();
        if (!gotUnauthPermit) {
            try {
                sock.setSoTimeout(1000);
                writeHttp(sock.getOutputStream(), 429, "{\"error\":\"Too many concurrent requests\"}");
            } catch (Throwable ignore) {
            } finally {
                try { sock.close(); } catch (Throwable ignore) {}
            }
            return;
        }
        try {
            sock.setSoTimeout(3000);
            BufferedInputStream bis = new BufferedInputStream(sock.getInputStream());
            OutputStream out = sock.getOutputStream();

            ByteArrayOutputStream hdrBuf = new ByteArrayOutputStream(512);
            int ch;
            boolean headerTooBig = false;
            boolean headerEnd = false;
            while ((ch = bis.read()) != -1) {
                hdrBuf.write(ch);
                if (ch == '\n') {
                    byte[] arr = hdrBuf.toByteArray();
                    int len = arr.length;
                    if ((len >= 4 && arr[len - 4] == '\r' && arr[len - 3] == '\n' && arr[len - 2] == '\r' && arr[len - 1] == '\n')
                            || (len >= 2 && arr[len - 2] == '\n' && arr[len - 1] == '\n')) {
                        headerEnd = true;
                        break;
                    }
                }
                if (hdrBuf.size() >= 16_384) {
                    headerTooBig = true;
                    break;
                }
            }
            if (headerTooBig || (!headerEnd && hdrBuf.size() >= 16_384)) {
                writeHttp(out, 431, "{\"error\":\"Request Header Fields Too Large\"}");
                return;
            }
            if (!headerEnd) {
                return;
            }
            String hdrText = new String(hdrBuf.toByteArray(), StandardCharsets.ISO_8859_1);
            String[] hdrLines = hdrText.split("\\r?\\n");
            String reqLine = hdrLines.length > 0 ? hdrLines[0] : "";
            if (TextUtils.isEmpty(reqLine)) return;
            String[] parts = reqLine.split(" ");
            if (parts.length < 2) {
                writeHttp(out, 400, "{\"error\":\"Malformed HTTP request line\"}");
                return;
            }
            String method = parts[0];
            String rawTarget = parts[1];
            int qPos = rawTarget.indexOf('?');
            String path = qPos >= 0 ? rawTarget.substring(0, qPos) : rawTarget;

            int contentLength = 0;
            boolean isChunked = false;
            boolean expectContinue = false;
            String authHeader = "";
            for (int i = 1; i < hdrLines.length; i++) {
                String line = hdrLines[i];
                if (TextUtils.isEmpty(line)) continue;
                String lower = line.toLowerCase(Locale.US);
                if (lower.startsWith("content-length:")) {
                    try {
                        contentLength = Integer.parseInt(line.substring(15).trim());
                        if (contentLength < 0) throw new NumberFormatException();
                    } catch (Throwable badLen) {
                        writeHttp(out, 400, "{\"error\":\"Invalid Content-Length\"}");
                        return;
                    }
                } else if (lower.startsWith("transfer-encoding:") && lower.contains("chunked")) {
                    isChunked = true;
                } else if (lower.startsWith("expect:") && lower.contains("100-continue")) {
                    expectContinue = true;
                } else if (lower.startsWith("authorization:")) {
                    authHeader = line.substring(14).trim();
                }
            }

            if ("OPTIONS".equalsIgnoreCase(method)) {
                writeHttp(out, 204, "");
                return;
            }
            if (path.startsWith("/health")) {
                writeHttp(out, 200, "{\"ok\":true,\"service\":\"auragram-local-mcp\",\"version\":\"" + SERVER_VERSION + "\",\"toolsCount\":" + getLocalToolsCount() + ",\"port\":" + LOCAL_PORT + "}");
                return;
            }

            String expectedTok = getOrCreateToken(ctx);
            String providedTok = authHeader.length() > 7 && authHeader.substring(0, 7).equalsIgnoreCase("Bearer ")
                    ? authHeader.substring(7).trim()
                    : "";
            boolean authOk = !expectedTok.isEmpty() && !providedTok.isEmpty() && MessageDigest.isEqual(
                    expectedTok.getBytes(StandardCharsets.UTF_8),
                    providedTok.getBytes(StandardCharsets.UTF_8)
            );
            if (!authOk) {
                writeHttp(out, 401, "{\"error\":\"Unauthorized\"}");
                return;
            }
            sock.setSoTimeout(20000);
            if (gotUnauthPermit) {
                gotUnauthPermit = false;
                UNAUTH_HTTP_SLOTS.release();
            }

            if (contentLength > 524_288) {
                writeHttp(out, 413, "{\"error\":\"Payload Too Large\"}");
                return;
            }

            if (expectContinue && (isChunked || contentLength > 0)) {
                out.write("HTTP/1.1 100 Continue\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                out.flush();
            }

            String bodyStr = "";
            if (isChunked) {
                try {
                    bodyStr = readChunkedBody(bis, 524_288);
                } catch (PayloadTooLargeException tooBig) {
                    writeHttp(out, 413, "{\"error\":\"Payload Too Large\"}");
                    return;
                } catch (EOFException eofChunk) {
                    writeHttp(out, 400, "{\"error\":\"Incomplete chunked body\"}");
                    return;
                } catch (IllegalArgumentException badChunk) {
                    writeHttp(out, 400, "{\"error\":\"Invalid chunk encoding\"}");
                    return;
                }
            } else if (contentLength > 0) {
                byte[] bodyBytes = new byte[contentLength];
                int read = 0;
                while (read < contentLength) {
                    int n = bis.read(bodyBytes, read, contentLength - read);
                    if (n < 0) {
                        writeHttp(out, 400, "{\"error\":\"Incomplete request body\"}");
                        return;
                    }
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
                    } catch (org.json.JSONException parseErr) {
                        String errJson = new JSONObject()
                                .put("jsonrpc", "2.0")
                                .put("id", JSONObject.NULL)
                                .put("error", new JSONObject().put("code", -32700).put("message", "Parse error"))
                                .toString();
                        writeHttp(out, 400, errJson);
                    } catch (IllegalArgumentException invalidReq) {
                        String errJson = new JSONObject()
                                .put("jsonrpc", "2.0")
                                .put("id", JSONObject.NULL)
                                .put("error", new JSONObject().put("code", -32600).put("message", invalidReq.getMessage()))
                                .toString();
                        writeHttp(out, 400, errJson);
                    } catch (Throwable internalErr) {
                        String errJson = new JSONObject()
                                .put("jsonrpc", "2.0")
                                .put("id", JSONObject.NULL)
                                .put("error", new JSONObject().put("code", -32603).put("message", "Internal error"))
                                .toString();
                        writeHttp(out, 500, errJson);
                    }
                    return;
                }
            }
            writeHttp(out, 404, "{\"error\":\"Not found\"}");
        } catch (Throwable ignore) {
        } finally {
            if (gotUnauthPermit) UNAUTH_HTTP_SLOTS.release();
            try { sock.shutdownOutput(); } catch (Throwable ignore) {}
            try { sock.close(); } catch (Throwable ignore) {}
        }
    }

    private static String handleLocalMcpRpc(Context ctx, String rawBody) throws Exception {
        if (TextUtils.isEmpty(rawBody) || TextUtils.isEmpty(rawBody.trim())) {
            throw new IllegalArgumentException("Empty JSON-RPC request");
        }
        String trimmed = rawBody.trim();
        org.json.JSONTokener tok = new org.json.JSONTokener(trimmed);
        Object parsed = tok.nextValue();
        if (!(parsed instanceof JSONObject) && !(parsed instanceof JSONArray)) {
            throw new IllegalArgumentException("Invalid JSON-RPC request");
        }
        if (tok.more() && tok.nextClean() != 0) {
            throw new org.json.JSONException("Trailing characters after JSON document");
        }
        if (parsed instanceof JSONArray) {
            JSONArray batch = (JSONArray) parsed;
            if (batch.length() == 0 || batch.length() > 20) {
                throw new IllegalArgumentException("Invalid JSON-RPC batch (must contain 1..20 items)");
            }
            int toolCallCount = 0;
            for (int i = 0; i < batch.length(); i++) {
                JSONObject it = batch.optJSONObject(i);
                if (it != null && "tools/call".equals(it.optString("method", ""))) {
                    toolCallCount++;
                }
            }
            if (toolCallCount > 2) {
                throw new IllegalArgumentException("Batch contains too many tools/call requests (max 2 per batch)");
            }
            JSONArray outArr = new JSONArray();
            for (int i = 0; i < batch.length(); i++) {
                Object item = batch.opt(i);
                if (!(item instanceof JSONObject)) {
                    outArr.put(new JSONObject()
                            .put("jsonrpc", "2.0")
                            .put("id", JSONObject.NULL)
                            .put("error", new JSONObject().put("code", -32600).put("message", "Invalid Request")));
                    continue;
                }
                JSONObject itemResp = processSingleRpcObject(ctx, (JSONObject) item);
                if (itemResp != null) {
                    outArr.put(itemResp);
                }
            }
            return outArr.length() == 0 ? null : outArr.toString();
        }
        JSONObject single = processSingleRpcObject(ctx, (JSONObject) parsed);
        return single != null ? single.toString() : null;
    }

    private static JSONObject processSingleRpcObject(Context ctx, JSONObject rpc) throws Exception {
        // Client JSON-RPC response (result/error without method) -> HTTP 202
        if (!rpc.has("method") && rpc.has("id") && (rpc.has("result") || rpc.has("error"))) {
            return null;
        }
        Object id = rpc.has("id") ? rpc.get("id") : null;
        if (!"2.0".equals(rpc.optString("jsonrpc", "")) || !rpc.has("method") || !(rpc.opt("method") instanceof String)) {
            return new JSONObject().put("jsonrpc", "2.0")
                    .put("id", id != null ? id : JSONObject.NULL)
                    .put("error", new JSONObject().put("code", -32600).put("message", "Invalid JSON-RPC request"));
        }
        String method = rpc.optString("method", "");
        if (method.isEmpty()) {
            return new JSONObject().put("jsonrpc", "2.0")
                    .put("id", id != null ? id : JSONObject.NULL)
                    .put("error", new JSONObject().put("code", -32600).put("message", "Missing method"));
        }
        // Any notification (no id) or notifications/* returns null -> HTTP 202 Accepted
        if (method.startsWith("notifications/") || !rpc.has("id")) {
            return null;
        }
        if ("initialize".equals(method)) {
            JSONObject res = new JSONObject()
                    .put("protocolVersion", "2025-03-26")
                    .put("capabilities", new JSONObject().put("tools", new JSONObject()))
                    .put("serverInfo", new JSONObject().put("name", "auragram-local-mcp").put("version", SERVER_VERSION));
            return new JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", res);
        }
        if ("ping".equals(method)) {
            return new JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", new JSONObject());
        }
        if ("tools/list".equals(method)) {
            return new JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", new JSONObject().put("tools", buildLocalToolsSchema()));
        }
        if ("tools/call".equals(method)) {
            JSONObject params = rpc.optJSONObject("params");
            if (params == null) {
                return new JSONObject().put("jsonrpc", "2.0").put("id", id)
                        .put("error", new JSONObject().put("code", -32602).put("message", "Invalid params: missing params object"));
            }
            String tool = params.isNull("name") ? "" : params.optString("name", "").trim();
            if (TextUtils.isEmpty(tool)) {
                return new JSONObject().put("jsonrpc", "2.0").put("id", id)
                        .put("error", new JSONObject().put("code", -32602).put("message", "Invalid params: missing tool name"));
            }
            if (params.has("arguments") && !params.isNull("arguments") && !(params.opt("arguments") instanceof JSONObject)) {
                return new JSONObject().put("jsonrpc", "2.0").put("id", id)
                        .put("error", new JSONObject().put("code", -32602).put("message", "Invalid params: arguments must be a JSON object"));
            }
            JSONObject args = params.optJSONObject("arguments");
            if (args == null) args = new JSONObject();
            addLog("Local", "tools/call -> " + tool);
            String out = truncateToolResult(AuraAiAgent.executeRemoteTool(ctx, tool, args, isFullControl(ctx)));
            JSONArray content = new JSONArray().put(new JSONObject().put("type", "text").put("text", out));
            JSONObject resObj = new JSONObject().put("content", content);
            if (isToolErrorText(out)) {
                resObj.put("isError", true);
            }
            return new JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", resObj);
        }
        return new JSONObject().put("jsonrpc", "2.0").put("id", id)
                .put("error", new JSONObject().put("code", -32601).put("message", "Method not found: " + method));
    }

    // Format: {name, description, paramsSpec ("arg:type,..."), requiredSpec ("arg1,arg2")}
    private static final String[][] LOCAL_TOOL_DEFS = new String[][]{
            {"tg_list_chats", "List recent or unread Telegram chats (main + archived)", "limit:integer,unreadOnly:boolean", ""},
            {"tg_resolve_username", "Resolve @username to Telegram dialogId, peer type, and title", "username:string", "username"},
            {"tg_read_messages", "Read recent messages and bot buttons by dialogId or username (SQLite + MTProto)", "dialogId:integer,username:string,limit:integer", ""},
            {"tg_search_messages", "Search local chats/messages and Telegram remote history by keyword", "query:string,dialogId:integer,username:string,limit:integer,remote:boolean", "query"},
            {"tg_send_message", "Send a Telegram text message (or reply) to dialogId or username", "dialogId:integer,username:string,text:string,replyToMsgId:integer", "text"},
            {"tg_send_file", "Send a file or photo from aura_workspace to a Telegram chat", "dialogId:integer,username:string,path:string,caption:string,asPhoto:boolean", "path"},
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
            {"tg_webapp_inspect", "Inspect structured DOM state of the active Mini App or Browser WebView", "", ""},
            {"tg_webapp_interact", "Click, type/fill, select, scroll, wait_for_text/wait, or reload inside the active Mini App or Browser WebView", "action:string,selector:string,text:string,value:string,waitMs:integer", "action"},
            {"tg_webapp_eval_js", "Execute JavaScript/Promises inside the active Mini App or Browser WebView", "script:string", "script"},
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
            {"image_generate", "Generate an AI image using configured flagship API keys (Gemini Nano Banana, OpenAI, OpenRouter, HuggingFace, Fireworks, Together) or Cloudflare Flux 2 Klein 4B default + PNG/JPG format", "prompt:string,provider:string,aspectRatio:string,format:string", "prompt"},
            {"workspace_switch", "Switch active Aura AI project workspace", "name:string", "name"},
            {"shell_exec", "Run shell command in AuraGram workspace or Colab bridge", "cmd:string,remote:boolean", "cmd"},
            {"file_list", "List files in AuraGram workspace", "path:string", ""},
            {"file_read", "Read a file in AuraGram workspace (supports optional line range)", "path:string,startLine:integer,endLine:integer", "path"},
            {"file_grep", "Search text across workspace files", "query:string,path:string,maxResults:integer", "query"},
            {"file_write", "Write a file in AuraGram workspace", "path:string,content:string", "path,content"},
            {"file_edit", "Edit text in a workspace file (records 1-tap Undo)", "path:string,target:string,replacement:string", "path,target,replacement"},
            {"file_delete", "Delete a file in AuraGram workspace", "path:string", "path"},
            {"file_undo", "Undo last workspace file edit", "", ""},
            {"preview_open", "Prepare an HTML/SVG Mini App for Live Preview Studio", "path:string", "path"},
            {"web_search", "Free live web search", "query:string", "query"},
            {"web_fetch", "Fetch clean text or Markdown (Jina Reader) from URL", "url:string,reader:boolean", "url"},
            {"youtube_research", "Search YouTube natively or inspect video stats, description & full transcript (zero API key)", "urlOrQuery:string", "urlOrQuery"},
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
            {"loop_create", "Create a repeating /loop automation", "prompt:string,name:string,intervalMinutes:integer,workspace:string,notifyOnComplete:boolean", "prompt"},
            {"loop_run", "Execute a saved /loop automation immediately", "id:string", ""},
            {"loop_delete", "Delete a /loop automation", "id:string", "id"},
            {"mcp_call", "Call an external MCP server tool", "server:string,tool:string,args:object", "server,tool"},
            {"plugin_call", "Call a custom HTTP plugin", "name:string,args:object,input:string", "name"},
            {"aura_routine_list", "List Daily Bot Routine Mini Apps and today's completion", "accountId:string", ""},
            {"aura_routine_manage", "Add, remove, mark_done, or reset_today (reset) Daily Bot Routine", "action:string,title:string,url:string,accountId:string", "action"},
            {"aura_routine_run", "Launch next undone (or specific) Daily Routine Mini App and mark it done", "accountId:string,url:string,resetToday:boolean", ""},
            {"aura_vault_export_csv", "Export multi-account Fleet Summary CSV (zero secrets)", "", ""},
            {"aura_workspace_backup", "Export AI Workspace ZIP or sync Workspace Cloud backup", "action:string", "action"},
            {"aura_transcribe_audio", "Transcribe a workspace audio/voice file via Offline TinyASR (when pack installed), Groq, or free Cloudflare Whisper", "path:string,language:string", "path"},
            {"aura_notify_push", "Send a free instant push notification to all devices via ntfy.sh", "message:string,title:string,topic:string,priority:string", "message"},
            {"cloud_sandbox_run", "Execute Python/shell code in a free cloud sandbox (node/colab/cloud_shell, Modal, E2B, OnlineCompiler, or Bridge)", "code:string,language:string,provider:string", "code"},
            {"aura_saved_backup", "Encrypt and back up or restore AI keys, MCPs & skills to Telegram Saved Messages", "action:string,passphrase:string", "action"},
            {"doc_to_markdown", "Extract clean Markdown text from PDF, Word, Excel, PPTX, CSV, HTML or image files via Cloudflare AI", "path:string", "path"},
            {"aura_text_to_speech", "Convert text to natural MP3 AI voice via Cloudflare Deepgram Aura-2", "text:string,voice:string,lang:string", "text"},
            {"site_publish", "Publish an HTML Mini App or website to a live HTTPS Cloudflare URL (auragram-hub)", "path:string,html:string,title:string,slug:string", ""},
            {"site_list", "List live published websites hosted from this AuraGram device", "", ""},
            {"site_delete", "Delete a live published site by slug", "slug:string", "slug"},
            {"cloud_cron_create", "Create a 24/7 cloud cron automation (url_watch, crypto_alert, ai_digest)", "name:string,type:string,target:string,condition:string,ntfyTopic:string,intervalMinutes:integer", "name,type,target"},
            {"cloud_cron_list", "List 24/7 Cloudflare cloud cron automations on this device", "", ""},
            {"cloud_cron_delete", "Delete a 24/7 cloud cron automation by id", "id:string", "id"},
            {"cloud_cron_run", "Trigger a 24/7 cloud cron automation immediately", "id:string", "id"},
            {"currency_convert", "Convert live currency rates across 160+ currencies (USD, BDT, EUR, etc.)", "amount:number,from:string,to:string", "from,to"},
            {"wikipedia_search", "Search Wikipedia articles and summaries in any language zero-key", "query:string,lang:string", "query"},
            {"chart_generate", "Generate a clean PNG data chart (bar/line/pie/doughnut) into workspace + Live Preview", "chartJson:object,type:string,title:string,labels:array,values:array<number>,datasetLabel:string", ""},
            {"qr_generate", "Generate a crisp offline PNG QR code into workspace + Live Preview", "content:string,filename:string,size:integer", "content"},
            {"mcp_list", "List installed MCP connectors, or inspect all tools/schemas on a specific server", "server:string,query:string", ""},
            {"mcp_search", "Search 48 curated official MCP connectors and the live Official MCP Registry (HTTP & SSE)", "query:string,source:string", ""},
            {"mcp_connect", "Connect an MCP server by URL, catalog name, or pasted mcpServers/VS Code/OpenCode JSON or CLI command", "name:string,url:string,configJson:string,authToken:string,headerName:string,headers:object,transport:string", ""},
            {"mcp_manage", "Enable, disable, refresh, or remove an installed MCP connector", "action:string,server:string", "action,server"},
            {"mcp_list_resources", "List resources exposed by an external MCP connector", "server:string", "server"},
            {"mcp_read_resource", "Read a resource URI from an external MCP connector", "server:string,uri:string", "server,uri"},
            {"mcp_list_prompts", "List prompt templates exposed by an external MCP connector", "server:string", "server"},
            {"mcp_get_prompt", "Expand a prompt template on an external MCP connector", "server:string,name:string,args:object", "server,name"},
            {"cloud_browser_open", "Open a URL in Aura Cloud Browser (Built-in Phone Browser, Free Cloud Node Chrome on Colab/Cloud Shell/VPS, or Kernel/Steel/Hyperbrowser) with Take over / Hand back", "url:string,engine:string,status:string,openUi:boolean", "url"},
            {"cloud_browser_action", "Control active Aura Cloud Browser (inspect, click, type, scroll, back, reload, eval_js, wait_for_human, close)", "action:string,selector:string,text:string,direction:string,script:string,prompt:string,submit:boolean,timeoutSeconds:integer", "action"},
            {"cloud_browser_screenshot", "Capture desktop or mobile PNG screenshot via Compute Node Chromium, On-Device Chromium (unlimited), or Cloudflare backup", "url:string,fullPage:boolean,width:integer,height:integer,engine:string", ""},
            {"cloud_browser_pdf", "Render a webpage URL or HTML into a downloadable PDF via Compute Node Chromium, On-Device Chromium (unlimited), or Cloudflare backup", "url:string,html:string,landscape:boolean,engine:string", ""},
            {"cloud_browser_extract", "Extract structured data from JS-heavy pages via Compute Node Chromium, On-Device Chromium (unlimited), or Cloudflare backup (scrape, links, json, content, markdown)", "url:string,mode:string,selectors:array,prompt:string,engine:string", "url"},
            {"cloud_browser_session", "Manage real Cloud Chrome sessions (start, status, stop, providers) on Free Cloud Nodes (Colab/Cloud Shell/VPS), Kernel, Steel.dev, or Hyperbrowser", "action:string,provider:string", "action"},
            {"cloud_browser_profile", "Manage isolated Cloud Browser login profiles (list, create, switch, delete) for separate Google/Drive/site sessions", "action:string,name:string", "action"},
            {"workflow_manage", "Manage 1-tap AI Workflow recipes (list, create, run, delete)", "action:string,name:string,description:string,prompt:string,input:string", "action"},
            {"trigger_manage", "Manage smart incoming Telegram message trigger rules (list, create, toggle, delete, logs, clear_logs)", "action:string,name:string,chatFilter:string,keywordFilter:string,actionType:string,instruction:string,cooldownSec:integer,enabled:boolean", "action"},
            {"vps_list", "List saved VPS / Instabox SSH servers and default AI VM status", "", ""},
            {"vps_exec", "Execute a Linux command on a saved VPS / Instabox over SSH2 and stream output to Aura Terminal", "command:string,server:string,timeoutSeconds:integer", "command"},
            {"vps_upload", "Upload a file from aura_workspace/ to a saved VPS / Instabox via SFTP", "localPath:string,remotePath:string,server:string", "localPath,remotePath"},
            {"vps_download", "Download a file from a saved VPS / Instabox into aura_workspace/ via SFTP", "remotePath:string,localPath:string,server:string", "remotePath,localPath"},
            {"node_list", "List online Cloud Compute Nodes (Google Colab GPU, Cloud Shell, Kaggle, Codespaces, VPS) or get 1-line connect command", "", ""},
            {"node_exec", "Run a Linux shell command on an online Cloud Compute Node (Colab, Cloud Shell, Kaggle, VPS) and stream output to Aura Terminal", "command:string,node:string,timeoutSeconds:integer", "command"},
            {"node_python", "Run a Python script (including GPU/ML/FFmpeg) on an online Cloud Compute Node (Colab, Cloud Shell, Kaggle, VPS)", "code:string,node:string,timeoutSeconds:integer", "code"},
            {"node_upload", "Upload a workspace file (<= 6 MB) to an online Cloud Compute Node", "localPath:string,remotePath:string,node:string", "localPath,remotePath"},
            {"node_download", "Download a file (<= 6 MB) from an online Cloud Compute Node into aura_workspace/", "remotePath:string,localPath:string,node:string", "remotePath,localPath"},
            {"phone_ui_tree", "Read visible UI elements and active app on Android via opt-in Accessibility Phone Agent (password fields redacted)", "maxNodes:integer", ""},
            {"phone_tap", "Tap a button by visible text or screen (x, y) coordinates via opt-in Android Phone Agent", "text:string,x:integer,y:integer", ""},
            {"phone_type", "Type text into a focused or labeled field on Android via opt-in Phone Agent", "text:string,target:string", "text"},
            {"phone_swipe", "Swipe or scroll on Android screen (direction: up, down, left, right, or explicit x1/y1/x2/y2)", "direction:string,x1:integer,y1:integer,x2:integer,y2:integer,durationMs:integer", ""},
            {"phone_key", "Press Android global key/action (back, home, recents, notifications, quick_settings)", "key:string", "key"},
            {"phone_open_app", "Launch an installed Android app by app name or package ID", "app:string", "app"}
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
                    if ("array".equals(pType) || "array<string>".equals(pType)) {
                        pDef.put("type", "array").put("items", new JSONObject().put("type", "string"));
                    } else if ("array<number>".equals(pType) || "array<integer>".equals(pType)) {
                        String sub = "array<number>".equals(pType) ? "number" : "integer";
                        pDef.put("type", "array").put("items", new JSONObject().put("type", sub));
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
            case 413: statusText = "Payload Too Large"; break;
            case 429: statusText = "Too Many Requests"; break;
            case 431: statusText = "Request Header Fields Too Large"; break;
            case 500: statusText = "Internal Server Error"; break;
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
                .append("Access-Control-Allow-Headers: Content-Type, Authorization, Accept, Mcp-Session-Id, MCP-Protocol-Version\r\n")
                .append("Access-Control-Expose-Headers: Mcp-Session-Id, MCP-Protocol-Version\r\n");
        if (code != 204) {
            hdr.append("Content-Length: ").append(bytes.length).append("\r\n");
        }
        hdr.append("Connection: close\r\n\r\n");
        out.write(hdr.toString().getBytes(StandardCharsets.UTF_8));
        if (bytes.length > 0) out.write(bytes);
        out.flush();
    }

    // ---- Mode 2: Cloudflare Instant WebSocket DO Relay (+ HTTP Long-Poll Fallback) ----
    private static void runCloudflarePoller(Context ctx, final long myGen, final String mySessionId) {
        final String deviceId = getOrCreateDeviceId(ctx);
        addLog("Cloudflare", "Connecting to " + getCloudflareUrl(ctx));
        long lastActivityMs = System.currentTimeMillis();
        long lastHeartbeatWriteMs = 0L;
        int shortDropStreak = 0;
        while (running && myGen == POLLER_GEN.get()) {
            try {
                if (checkAutoOff(ctx)) break;
                AuraAiAgent.runDueLoopsIfNeeded(ctx);

                // Prefer Instant Hibernatable WebSocket (<50ms) when available
                if (System.currentTimeMillis() >= wsCooldownUntilMs) {
                    long connectedAt = runCloudflareWebSocketSession(ctx, deviceId, myGen, mySessionId);
                    if (!running || myGen != POLLER_GEN.get()) break;
                    if (connectedAt > 0L) {
                        long livedMs = System.currentTimeMillis() - connectedAt;
                        if (livedMs > 15_000L) {
                            shortDropStreak = 0;
                            try { Thread.sleep(1500L); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); break; }
                        } else {
                            shortDropStreak++;
                            if (shortDropStreak >= 3) {
                                shortDropStreak = 0;
                                wsCooldownUntilMs = System.currentTimeMillis() + 45_000L;
                                if (running && myGen == POLLER_GEN.get()) {
                                    setRelayStatus("WebSocket fallback -> HTTP Poll");
                                }
                            } else {
                                long delay = Math.min(30_000L, 2000L << Math.min(4, shortDropStreak)) + (long) (Math.random() * 1000.0);
                                try { Thread.sleep(delay); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); break; }
                            }
                        }
                        continue;
                    }
                    wsCooldownUntilMs = System.currentTimeMillis() + 45_000L;
                }

                // HTTP Long-Poll fallback when WebSocket is throttled or blocked
                final String baseUrl = getCloudflareUrl(ctx);
                final String tok = getOrCreateToken(ctx);
                final String device = getDeviceName(ctx);
                long now = System.currentTimeMillis();
                boolean needHb = (now - lastHeartbeatWriteMs) > 60000L;
                String pollUrl = baseUrl + "/phone/poll?device=" + URLEncoder.encode(device, "UTF-8")
                        + "&deviceId=" + URLEncoder.encode(deviceId, "UTF-8")
                        + (!TextUtils.isEmpty(mySessionId) ? ("&sessionId=" + URLEncoder.encode(mySessionId, "UTF-8")) : "")
                        + "&wait=18"
                        + (needHb ? "&hb=1" : "&hb=0");

                HttpURLConnection conn = null;
                try {
                    conn = (HttpURLConnection) new URL(pollUrl).openConnection();
                    activePollConn = conn;
                    if (!running || myGen != POLLER_GEN.get()) {
                        break;
                    }
                    conn.setInstanceFollowRedirects(false);
                    conn.setRequestMethod("GET");
                    conn.setConnectTimeout(8000);
                    conn.setReadTimeout(26000);
                    conn.setRequestProperty("Authorization", "Bearer " + tok);
                    conn.setRequestProperty("User-Agent", "AuraGram/" + SERVER_VERSION);

                    int code = conn.getResponseCode();
                    if (!running || myGen != POLLER_GEN.get()) break;
                    if (code == 200) {
                        if (needHb) lastHeartbeatWriteMs = now;
                        setRelayStatus("Online · HTTP Long-Poll");
                        String raw = readStream(conn.getInputStream());
                        JSONObject obj = new JSONObject(raw);
                        JSONArray cmds = obj.optJSONArray("commands");
                        if (cmds != null && cmds.length() > 0) {
                            lastActivityMs = System.currentTimeMillis();
                            for (int i = 0; i < cmds.length(); i++) {
                                JSONObject c = cmds.optJSONObject(i);
                                if (c == null) continue;
                                final String cmdId = c.isNull("id") ? "" : c.optString("id", "");
                                final String tool = c.isNull("tool") ? "" : c.optString("tool", "");
                                final String argsJsonStr = c.isNull("args_json") ? "{}" : c.optString("args_json", "{}");
                                if (TextUtils.isEmpty(cmdId) || TextUtils.isEmpty(tool)) continue;
                                CF_CMD_POOL.execute(() -> {
                                    if (!running || myGen != POLLER_GEN.get()) {
                                        postCloudflareResult(baseUrl, tok, cmdId, "ERROR: Remote relay restarted before tool ran.");
                                        return;
                                    }
                                    String result;
                                    try {
                                        JSONObject args = new JSONObject(argsJsonStr);
                                        addLog("Cloudflare", "tools/call -> " + tool);
                                        result = truncateToolResult(AuraAiAgent.executeRemoteTool(ctx, tool, args, isFullControl(ctx)));
                                    } catch (Throwable cmdErr) {
                                        result = "ERROR: Command error (" + tool + "): " + AuraUiHelper.friendlyNetworkError(cmdErr, "Command execution failed");
                                    }
                                    postCloudflareResult(baseUrl, tok, cmdId, result);
                                });
                            }
                            continue;
                        }
                    } else {
                        readStream(conn.getErrorStream());
                        setRelayStatus("Cloudflare HTTP " + code);
                    }
                } finally {
                    if (activePollConn == conn) activePollConn = null;
                    if (conn != null) conn.disconnect();
                }
            } catch (Throwable e) {
                if (running && myGen == POLLER_GEN.get()) {
                    setRelayStatus("Retrying Cloudflare...");
                }
            }
            if (!running || myGen != POLLER_GEN.get()) break;
            long idleMs = System.currentTimeMillis() - lastActivityMs;
            long delayMs = idleMs < 45_000L ? 400L : (2500L + (long) (Math.random() * 1500.0));
            try {
                Thread.sleep(delayMs);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    private static long runCloudflareWebSocketSession(Context ctx, String deviceId, long myGen, String mySessionId) {
        long connectedAt = 0L;
        Socket sock = null;
        Thread pingThread = null;
        final String baseUrl = getCloudflareUrl(ctx);
        final String tok = getOrCreateToken(ctx).replaceAll("[\\r\\n]+", "").trim();
        final String device = getDeviceName(ctx);
        final Object writeLock = new Object();
        try {
            if (!running || myGen != POLLER_GEN.get()) return 0L;
            URL u = new URL(baseUrl);
            boolean useTls = "https".equalsIgnoreCase(u.getProtocol());
            final String host = u.getHost();
            final int defPort = useTls ? 443 : 80;
            final int port = u.getPort() > 0 ? u.getPort() : defPort;
            final String basePath = u.getPath() != null ? u.getPath().replaceAll("/+$", "") : "";
            final String wsPath = basePath + "/phone/ws?device=" + URLEncoder.encode(device, "UTF-8")
                    + "&deviceId=" + URLEncoder.encode(deviceId, "UTF-8")
                    + (!TextUtils.isEmpty(mySessionId) ? ("&sessionId=" + URLEncoder.encode(mySessionId, "UTF-8")) : "");

            Socket plain = new Socket();
            sock = plain;
            activeWsSocket = plain;
            plain.setSoTimeout(12_000);
            if (!running || myGen != POLLER_GEN.get()) return 0L;
            plain.connect(new InetSocketAddress(host, port), 10_000);
            if (!running || myGen != POLLER_GEN.get()) return 0L;

            if (useTls) {
                SSLSocket ssl = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault())
                        .createSocket(plain, host, port, true);
                sock = ssl;
                activeWsSocket = ssl;
                ssl.setSoTimeout(12_000);
                if (!running || myGen != POLLER_GEN.get()) return 0L;
                ssl.startHandshake();
                if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, ssl.getSession())) {
                    throw new Exception("TLS hostname mismatch for " + host);
                }
            }
            if (!running || myGen != POLLER_GEN.get()) return 0L;

            byte[] keyBytes = new byte[16];
            RNG.nextBytes(keyBytes);
            String secKey = Base64.encodeToString(keyBytes, Base64.NO_WRAP);
            String expectedAccept = Base64.encodeToString(
                    MessageDigest.getInstance("SHA-1").digest(
                            (secKey + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII)
                    ),
                    Base64.NO_WRAP
            );

            final OutputStream out = sock.getOutputStream();
            final InputStream in = new BufferedInputStream(sock.getInputStream(), 16384);
            String hostHdr = port == defPort ? host : (host + ":" + port);
            String req = "GET " + wsPath + " HTTP/1.1\r\n"
                    + "Host: " + hostHdr + "\r\n"
                    + "Upgrade: websocket\r\n"
                    + "Connection: Upgrade\r\n"
                    + "Sec-WebSocket-Key: " + secKey + "\r\n"
                    + "Sec-WebSocket-Version: 13\r\n"
                    + "Authorization: Bearer " + tok + "\r\n"
                    + "User-Agent: AuraGram/" + SERVER_VERSION + "\r\n\r\n";
            out.write(req.getBytes(StandardCharsets.US_ASCII));
            out.flush();

            String hdrBlock = readHttpHeaders(in, 8192);
            String[] lines = hdrBlock.split("\\r?\\n");
            String[] statusParts = lines.length > 0 ? lines[0].split(" ", 3) : new String[0];
            if (statusParts.length < 2 || !statusParts[0].startsWith("HTTP/1.") || !"101".equals(statusParts[1])) {
                return 0L;
            }
            String acceptHdr = "";
            String upgradeHdr = "";
            boolean connHasUpgrade = false;
            for (int i = 1; i < lines.length; i++) {
                int c = lines[i].indexOf(':');
                if (c <= 0) continue;
                String hName = lines[i].substring(0, c).trim().toLowerCase(Locale.US);
                String hVal = lines[i].substring(c + 1).trim();
                if ("sec-websocket-accept".equals(hName)) {
                    acceptHdr = hVal;
                } else if ("upgrade".equals(hName)) {
                    upgradeHdr = hVal;
                } else if ("connection".equals(hName)) {
                    for (String tPart : hVal.split(",")) {
                        if ("upgrade".equalsIgnoreCase(tPart.trim())) {
                            connHasUpgrade = true;
                            break;
                        }
                    }
                }
            }
            if (!"websocket".equalsIgnoreCase(upgradeHdr) || !connHasUpgrade || !expectedAccept.equals(acceptHdr)) {
                return 0L;
            }

            if (!running || myGen != POLLER_GEN.get()) return 0L;
            sock.setSoTimeout(20_000);
            connectedAt = System.currentTimeMillis();
            final AtomicLong lastRxMs = new AtomicLong(connectedAt);
            setRelayStatus("Online · Instant WebSocket");
            addLog("Cloudflare", "Connected via Instant WebSocket");

            final Socket liveSock = sock;
            pingThread = new Thread(() -> {
                while (running && myGen == POLLER_GEN.get() && activeWsSocket == liveSock && !liveSock.isClosed()) {
                    try {
                        Thread.sleep(20000L);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                    if (!running || myGen != POLLER_GEN.get() || activeWsSocket != liveSock || liveSock.isClosed()) break;
                    if (checkAutoOff(ctx)) break;
                    AuraAiAgent.runDueLoopsIfNeeded(ctx);
                    try {
                        writeWsFrame(out, writeLock, 0x1, "{\"type\":\"ping\"}".getBytes(StandardCharsets.UTF_8));
                    } catch (Throwable e) {
                        try { liveSock.close(); } catch (Throwable ignore) {}
                        break;
                    }
                }
            }, "AuraWsPing");
            pingThread.setDaemon(true);
            pingThread.start();

            ByteArrayOutputStream fragBuf = new ByteArrayOutputStream();
            int fragOpcode = -1;
            while (running && myGen == POLLER_GEN.get()) {
                int b1;
                try {
                    b1 = in.read();
                } catch (SocketTimeoutException ste) {
                    if (System.currentTimeMillis() - lastRxMs.get() > 45_000L) {
                        addLog("Cloudflare", "WebSocket pong timeout -> reconnecting");
                        break;
                    }
                    continue;
                }
                if (b1 < 0) break;
                lastRxMs.set(System.currentTimeMillis());
                if ((b1 & 0x70) != 0) {
                    try { writeWsFrame(out, writeLock, 0x8, new byte[]{0x03, (byte) 0xEA}); } catch (Throwable ignore) {}
                    break;
                }
                int b2 = readWsByte(in);
                boolean fin = (b1 & 0x80) != 0;
                int opcode = b1 & 0x0F;
                boolean masked = (b2 & 0x80) != 0;
                if (masked) {
                    try { writeWsFrame(out, writeLock, 0x8, new byte[]{0x03, (byte) 0xEA}); } catch (Throwable ignore) {}
                    break;
                }
                long len = b2 & 0x7F;
                if (len == 126) {
                    len = ((long) readWsByte(in) << 8) | readWsByte(in);
                } else if (len == 127) {
                    len = 0L;
                    for (int k = 0; k < 8; k++) len = (len << 8) | readWsByte(in);
                }
                if (len < 0 || len > 1_048_576L) {
                    try { writeWsFrame(out, writeLock, 0x8, new byte[]{0x03, (byte) 0xF1}); } catch (Throwable ignore) {}
                    break;
                }
                if (opcode >= 0x8 && (!fin || len > 125)) {
                    try { writeWsFrame(out, writeLock, 0x8, new byte[]{0x03, (byte) 0xEA}); } catch (Throwable ignore) {}
                    break;
                }
                byte[] payload = new byte[(int) len];
                if (len > 0) {
                    readWsFully(in, payload);
                }
                lastRxMs.set(System.currentTimeMillis());

                // Control frames can be interleaved even inside fragmented data frames
                if (opcode == 0x8) {
                    try { writeWsFrame(out, writeLock, 0x8, new byte[0]); } catch (Throwable ignore) {}
                    break;
                }
                if (opcode == 0x9) {
                    try { writeWsFrame(out, writeLock, 0xA, payload); } catch (Throwable ignore) {}
                    continue;
                }
                if (opcode == 0xA) {
                    continue;
                }
                if (opcode >= 0x8) {
                    try { writeWsFrame(out, writeLock, 0x8, new byte[]{0x03, (byte) 0xEA}); } catch (Throwable ignore) {}
                    break;
                }

                byte[] completePayload = payload;
                int completeOpcode = opcode;
                if (opcode == 0x0) {
                    if (fragOpcode == -1 || fragBuf.size() + payload.length > 1_048_576) {
                        int closeCode = fragOpcode == -1 ? 1002 : 1009;
                        try { writeWsFrame(out, writeLock, 0x8, new byte[]{(byte) (closeCode >>> 8), (byte) (closeCode & 0xFF)}); } catch (Throwable ignore) {}
                        break;
                    }
                    fragBuf.write(payload);
                    if (!fin) continue;
                    completePayload = fragBuf.toByteArray();
                    completeOpcode = fragOpcode;
                    fragBuf.reset();
                    fragOpcode = -1;
                } else if (opcode == 0x1 || opcode == 0x2) {
                    if (fragOpcode != -1) {
                        try { writeWsFrame(out, writeLock, 0x8, new byte[]{0x03, (byte) 0xEA}); } catch (Throwable ignore) {}
                        break;
                    }
                    if (!fin) {
                        fragBuf.reset();
                        fragBuf.write(payload);
                        fragOpcode = opcode;
                        continue;
                    }
                } else {
                    try { writeWsFrame(out, writeLock, 0x8, new byte[]{0x03, (byte) 0xEA}); } catch (Throwable ignore) {}
                    break;
                }

                if (completeOpcode == 0x1) {
                    final String text = new String(completePayload, StandardCharsets.UTF_8);
                    handleWsTextMessage(ctx, baseUrl, tok, liveSock, out, writeLock, myGen, text);
                }
            }
        } catch (Throwable ignore) {
            if (connectedAt == 0L && running && myGen == POLLER_GEN.get()) {
                setRelayStatus("WebSocket fallback -> HTTP Poll");
            }
        } finally {
            if (activeWsSocket == sock) activeWsSocket = null;
            if (pingThread != null) pingThread.interrupt();
            if (sock != null) {
                try { sock.close(); } catch (Throwable ignore) {}
            }
            if (connectedAt > 0L && running && myGen == POLLER_GEN.get()) {
                setRelayStatus("Reconnecting WebSocket...");
            }
        }
        return connectedAt;
    }

    private static void handleWsTextMessage(Context ctx, String baseUrl, String tok, Socket sock, OutputStream out, Object writeLock, long myGen, String text) {
        try {
            JSONObject msg = new JSONObject(text);
            String type = msg.optString("type", "");
            if (!"cmd".equals(type)) return;
            final String cmdId = msg.isNull("id") ? "" : msg.optString("id", "");
            final String tool = msg.isNull("tool") ? "" : msg.optString("tool", "");
            final String argsJsonStr = msg.isNull("args_json") ? "{}" : msg.optString("args_json", "{}");
            if (TextUtils.isEmpty(cmdId) || TextUtils.isEmpty(tool)) return;
            CF_CMD_POOL.execute(() -> {
                String result;
                if (!running || myGen != POLLER_GEN.get()) {
                    result = "ERROR: Remote relay restarted before tool ran.";
                } else {
                    try {
                        JSONObject args = new JSONObject(argsJsonStr);
                        addLog("Cloudflare", "WS tools/call -> " + tool);
                        result = truncateToolResult(AuraAiAgent.executeRemoteTool(ctx, tool, args, isFullControl(ctx)));
                    } catch (Throwable cmdErr) {
                        result = "ERROR: Command error (" + tool + "): " + AuraUiHelper.friendlyNetworkError(cmdErr, "Command execution failed");
                    }
                }
                boolean sentViaWs = false;
                if (running && myGen == POLLER_GEN.get() && activeWsSocket == sock && !sock.isClosed()) {
                    try {
                        JSONObject reply = new JSONObject()
                                .put("type", "result")
                                .put("id", cmdId)
                                .put("result", result != null ? result : "");
                        writeWsFrame(out, writeLock, 0x1, reply.toString().getBytes(StandardCharsets.UTF_8));
                        sentViaWs = true;
                    } catch (Throwable ignore) {
                    }
                }
                if (!sentViaWs) {
                    postCloudflareResult(baseUrl, tok, cmdId, result);
                }
            });
        } catch (Throwable ignore) {
        }
    }

    private static String readHttpHeaders(InputStream in, int maxBytes) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(512);
        int b;
        while ((b = in.read()) != -1) {
            bos.write(b);
            if (b == '\n') {
                byte[] arr = bos.toByteArray();
                int len = arr.length;
                if (len >= 4 && arr[len - 4] == '\r' && arr[len - 3] == '\n' && arr[len - 2] == '\r' && arr[len - 1] == '\n') {
                    return new String(arr, StandardCharsets.US_ASCII);
                }
            }
            if (bos.size() >= maxBytes) {
                throw new EOFException("HTTP response headers exceed limit");
            }
        }
        throw new EOFException("Incomplete WebSocket HTTP headers");
    }

    private static int readWsByte(InputStream in) throws Exception {
        int b = in.read();
        if (b < 0) throw new EOFException("Unexpected WebSocket EOF");
        return b;
    }

    private static void readWsFully(InputStream in, byte[] dst) throws Exception {
        int off = 0;
        while (off < dst.length) {
            int n = in.read(dst, off, dst.length - off);
            if (n < 0) throw new EOFException("Unexpected WebSocket EOF");
            off += n;
        }
    }

    private static void writeWsFrame(OutputStream out, Object writeLock, int opcode, byte[] payload) throws Exception {
        byte[] data = payload != null ? payload : new byte[0];
        byte[] mask = new byte[4];
        RNG.nextBytes(mask);
        ByteArrayOutputStream hdr = new ByteArrayOutputStream(14);
        hdr.write(0x80 | (opcode & 0x0F));
        int n = data.length;
        if (n < 126) {
            hdr.write(0x80 | n);
        } else if (n < 65536) {
            hdr.write(0x80 | 126);
            hdr.write((n >>> 8) & 0xFF);
            hdr.write(n & 0xFF);
        } else {
            hdr.write(0x80 | 127);
            long ln = n;
            for (int shift = 56; shift >= 0; shift -= 8) {
                hdr.write((int) ((ln >>> shift) & 0xFF));
            }
        }
        hdr.write(mask);
        byte[] masked = new byte[n];
        for (int i = 0; i < n; i++) {
            masked[i] = (byte) (data[i] ^ mask[i & 3]);
        }
        synchronized (writeLock) {
            out.write(hdr.toByteArray());
            if (n > 0) out.write(masked);
            out.flush();
        }
    }

    private static void postCloudflareOffline(String baseUrl, String tok, long connectedBeforeMs, String sessionId) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(baseUrl + "/phone/offline").openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(5000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Authorization", "Bearer " + tok);
            conn.setRequestProperty("User-Agent", "AuraGram/" + SERVER_VERSION);
            JSONObject body = new JSONObject();
            body.put("connectedBeforeMs", connectedBeforeMs);
            if (!TextUtils.isEmpty(sessionId)) body.put("sessionId", sessionId);
            String payload = body.toString();
            try (OutputStream os = conn.getOutputStream()) {
                os.write(payload.getBytes(StandardCharsets.UTF_8));
            }
            int code = conn.getResponseCode();
            readStream(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
        } catch (Throwable ignore) {
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static void postCloudflareResult(String baseUrl, String tok, String id, String result) {
        for (int attempt = 0; attempt < 2; attempt++) {
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(baseUrl + "/phone/result").openConnection();
                conn.setInstanceFollowRedirects(false);
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(12000);
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                conn.setRequestProperty("Authorization", "Bearer " + tok);
                conn.setRequestProperty("User-Agent", "AuraGram/" + SERVER_VERSION);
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
                try { Thread.sleep(1500L); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); return; }
            }
        }
    }

    private static String readStream(InputStream is) {
        if (is == null) return "";
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[2048];
            int n;
            while ((n = br.read(buf)) > 0 && sb.length() < 262_144) {
                sb.append(buf, 0, Math.min(n, 262_144 - sb.length()));
            }
            return sb.toString();
        } catch (Throwable e) {
            return "";
        }
    }
}
