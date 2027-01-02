package org.auragram;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.atomic.AtomicBoolean;


/**
 * AuraGram v41 Cloud Compute Nodes Bridge (Colab · Cloud Shell · Kaggle · Codespaces · VPS).
 *
 * Connects any heavy Linux/GPU machine behind any firewall/NAT using a 1-line zero-dependency
 * Python 3 reverse-connect agent routed through auragram-hub ComputeNodeDO (0 D1 reads/writes).
 * Strictly decoupled from Remote MCP and Telegram sessions via its own rotatable token.
 */
public final class AuraComputeNodeManager {

    private static final String PREFS = "auragram_compute_nodes";
    private static final String KEY_NODE_TOKEN = "node_token_v1";
    private static final String KEYSTORE_ALIAS = "auragram_node_aes_v2";
    private static final int MAX_FILE_BYTES = 6 * 1024 * 1024;
    private static final long NODE_LIST_CACHE_TTL_MS = 15_000L;
    private static final String USER_AGENT = "AuraGram/45.7";

    private static String optJsonStr(JSONObject o, String key, String fallback) {
        if (o == null || o.isNull(key)) return fallback;
        String v = o.optString(key, fallback);
        return v != null ? v : fallback;
    }

    public static final String TARGET_PREFIX = "node:";

    public static final class NodeInfo {
        public String nodeId = "";
        public String name = "";
        public String kind = "vps";
        public String hostname = "";
        public String os = "";
        public String arch = "";
        public int cpu = 1;
        public double ramGb = 0.0;
        public String gpu = "";
        public String python = "";
        public String cwd = "";
        public List<String> capabilities = new ArrayList<>();
        public String liveBrowserUrl = "";
        public String liveBrowserToken = "";
        public boolean busy = false;
        public String activeTask = "";
        public int ageSec = 0;

        public String shortKindLabel() {
            if ("colab".equalsIgnoreCase(kind)) return "Colab";
            if ("cloud_shell".equalsIgnoreCase(kind)) return "Cloud Shell";
            if ("kaggle".equalsIgnoreCase(kind)) return "Kaggle";
            if ("codespaces".equalsIgnoreCase(kind)) return "Codespaces";
            if ("termux".equalsIgnoreCase(kind)) return "Termux";
            return "Linux Node";
        }

        public String shortSpecBadge() {
            StringBuilder sb = new StringBuilder();
            if (!TextUtils.isEmpty(gpu)) {
                String g = gpu;
                int comma = g.indexOf(',');
                if (comma > 0) g = g.substring(0, comma).trim();
                g = g.replace("Tesla ", "").replace("NVIDIA ", "");
                if (g.length() > 12) g = g.substring(0, 12);
                sb.append(g);
            } else {
                sb.append(cpu).append("c");
            }
            if (ramGb > 0.5) {
                sb.append(" · ").append(String.format(Locale.US, "%.0fG", ramGb));
            }
            return sb.toString();
        }

        public static NodeInfo fromJson(JSONObject o) {
            NodeInfo n = new NodeInfo();
            n.nodeId = optJsonStr(o, "nodeId", "");
            n.name = optJsonStr(o, "name", n.nodeId);
            n.kind = optJsonStr(o, "kind", "vps");
            n.hostname = optJsonStr(o, "hostname", "");
            n.os = optJsonStr(o, "os", "");
            n.arch = optJsonStr(o, "arch", "");
            n.cpu = Math.max(1, o.optInt("cpu", 1));
            n.ramGb = Math.max(0.0, o.optDouble("ramGb", 0.0));
            n.gpu = optJsonStr(o, "gpu", "");
            n.python = optJsonStr(o, "python", "");
            n.cwd = optJsonStr(o, "cwd", "");
            n.busy = o.optBoolean("busy", false);
            n.activeTask = optJsonStr(o, "activeTask", "");
            n.ageSec = Math.max(0, o.optInt("ageSec", 0));
            JSONArray caps = o.optJSONArray("capabilities");
            if (caps != null) {
                for (int i = 0; i < caps.length(); i++) {
                    if (caps.isNull(i)) continue;
                    String c = caps.optString(i, "");
                    if (!TextUtils.isEmpty(c)) n.capabilities.add(c);
                }
            }
            String lbUrl = optJsonStr(o, "liveBrowserUrl", "").trim();
            if (lbUrl.startsWith("https://") && AuraCloudBrowserEngine.isSafePublicUrl(lbUrl) && !AuraMcpClient.isBlockedSelfMcpUrl(lbUrl)) {
                n.liveBrowserUrl = lbUrl;
                n.liveBrowserToken = optJsonStr(o, "liveBrowserToken", "").trim();
            }
            return n;
        }
    }

    private static final class ActiveCall {
        final AtomicBoolean localCancel = new AtomicBoolean(false);
        final AtomicBoolean externalCancel;
        volatile HttpURLConnection conn;
        ActiveCall(AtomicBoolean externalCancel) {
            this.externalCancel = externalCancel;
        }
        boolean isCancelled() {
            return localCancel.get() || (externalCancel != null && externalCancel.get());
        }
    }

    private static volatile List<NodeInfo> CACHED_NODES = Collections.emptyList();
    private static volatile long LAST_FETCH_MS = 0L;
    private static volatile boolean LAST_FETCH_OK = false;
    private static final CopyOnWriteArraySet<ActiveCall> ACTIVE_CALLS = new CopyOnWriteArraySet<>();

    public static void cancelActiveCommand() {
        for (ActiveCall call : ACTIVE_CALLS) {
            call.localCancel.set(true);
            final HttpURLConnection conn = call.conn;
            if (conn != null) {
                Thread cancelT = new Thread(() -> {
                    try { conn.disconnect(); } catch (Throwable ignore) {}
                }, "AuraNodeCancel");
                cancelT.setDaemon(true);
                cancelT.start();
            }
        }
        if (!ACTIVE_CALLS.isEmpty()) {
            AuraVpsManager.appendTerminalLine("^C [Node command stopped]", 2);
        }
    }

    public static String disconnectNodeSync(Context ctx, String nodeId) {
        if (TextUtils.isEmpty(nodeId)) return "ERROR: nodeId is required.";
        try {
            JSONObject req = new JSONObject();
            req.put("nodeId", nodeId.trim());
            JSONObject res = httpJson(ctx, "POST", "/nodes/disconnect", req, 12000, false, null);
            if (res.optBoolean("ok", false)) {
                fetchNodesSync(ctx);
                return "Disconnected node " + nodeId;
            }
            return "ERROR: " + optJsonStr(res, "error", "Disconnect failed");
        } catch (Throwable t) {
            return "ERROR: " + AuraUiHelper.friendlyNetworkError(t, "Disconnect failed");
        }
    }

    private static String encryptNodeToken(String plain) {
        if (TextUtils.isEmpty(plain)) return "";
        String enc = AuraSecretStore.encryptV2(KEYSTORE_ALIAS, plain);
        return enc != null ? enc : "";
    }

    private static String decryptNodeToken(String stored) {
        return AuraSecretStore.decryptV2(KEYSTORE_ALIAS, stored);
    }

    public static boolean wasLastFetchOk() {
        return LAST_FETCH_OK;
    }

    private AuraComputeNodeManager() {
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static synchronized String getOrCreateNodeToken(Context ctx) {
        SharedPreferences p = prefs(ctx);
        String stored = p.getString(KEY_NODE_TOKEN, "");
        String tok = decryptNodeToken(stored);
        if (tok == null) {
            // Transient KeyStore unavailability: keep existing v2: ciphertext untouched!
            return "";
        }
        if (!TextUtils.isEmpty(tok) && tok.length() >= 16) {
            if (!stored.startsWith("v2:")) {
                String enc = encryptNodeToken(tok);
                if (enc.startsWith("v2:")) p.edit().putString(KEY_NODE_TOKEN, enc).apply();
            }
            return tok;
        }
        return rotateNodeToken(ctx);
    }

    public static synchronized boolean setNodeToken(Context ctx, String token) {
        if (ctx == null || token == null) return false;
        String clean = token.trim();
        if (clean.length() < 16) return false;
        if (!AuraSecretStore.writePrefSecret(prefs(ctx), KEY_NODE_TOKEN, KEYSTORE_ALIAS, clean)) {
            return false;
        }
        CACHED_NODES = Collections.emptyList();
        LAST_FETCH_MS = 0L;
        return true;
    }

    public static synchronized String rotateNodeToken(Context ctx) {
        byte[] rnd = new byte[16];
        new SecureRandom().nextBytes(rnd);
        StringBuilder sb = new StringBuilder("aura_node_");
        for (byte b : rnd) sb.append(String.format(Locale.US, "%02x", b & 0xFF));
        String tok = sb.toString();
        if (!AuraSecretStore.writePrefSecret(prefs(ctx), KEY_NODE_TOKEN, KEYSTORE_ALIAS, tok)) {
            return "";
        }
        CACHED_NODES = Collections.emptyList();
        LAST_FETCH_MS = 0L;
        return tok;
    }

    public static String getScriptUrl(Context ctx) {
        return AuraAiKeyRouter.getHubGatewayUrl(ctx) + "/nodes/script";
    }

    public static String getColabNotebookUrl(Context ctx) {
        return AuraAiKeyRouter.getHubGatewayUrl(ctx) + "/nodes/colab.ipynb";
    }

    private static String shQuote(String s) {
        return "'" + (s != null ? s : "").replace("'", "'\"'\"'") + "'";
    }

    public static String buildConnectCommand(Context ctx, String kind) {
        return buildConnectCommand(ctx, kind, false);
    }

    public static String buildConnectCommand(Context ctx, String kind, boolean withLiveBrowser) {
        String tok = getOrCreateNodeToken(ctx);
        if (TextUtils.isEmpty(tok)) return "";
        String hubUrl = AuraAiKeyRouter.getHubGatewayUrl(ctx);
        String scriptUrl = getScriptUrl(ctx);
        String hubFlag = AuraAiKeyRouter.DEFAULT_HUB_GATEWAY_URL.equalsIgnoreCase(hubUrl) ? "" : (" --hub " + shQuote(hubUrl));
        String lbFlag = withLiveBrowser ? " --live-browser" : "";
        String k = TextUtils.isEmpty(kind) ? "vps" : kind.trim().toLowerCase(Locale.US);
        if ("colab".equals(k)) {
            return "!curl -sSL " + shQuote(scriptUrl) + " | python3 -" + hubFlag + " --token " + shQuote(tok) + " --name colab-gpu" + lbFlag;
        }
        if ("kaggle".equals(k)) {
            return "!curl -sSL " + shQuote(scriptUrl) + " | python3 -" + hubFlag + " --token " + shQuote(tok) + " --name kaggle-gpu" + lbFlag;
        }
        if ("cloud_shell".equals(k) || "shell".equals(k)) {
            return "curl -sSL " + shQuote(scriptUrl) + " | python3 -" + hubFlag + " --token " + shQuote(tok) + " --name cloud-shell" + lbFlag;
        }
        return "curl -sSL " + shQuote(scriptUrl) + " | python3 -" + hubFlag + " --token " + shQuote(tok) + " --name my-vps" + lbFlag;
    }

    public static List<NodeInfo> getCachedNodes() {
        return new ArrayList<>(CACHED_NODES);
    }

    public static String getCachedSummary() {
        List<NodeInfo> list = CACHED_NODES;
        if (list == null || list.isEmpty()) return "0 online";
        int gpus = 0;
        for (NodeInfo n : list) {
            if (!TextUtils.isEmpty(n.gpu)) gpus++;
        }
        if (gpus > 0) return list.size() + " online (" + gpus + " GPU)";
        return list.size() + " online";
    }

    public static boolean isNodeTarget(String targetId) {
        return targetId != null && targetId.startsWith(TARGET_PREFIX);
    }

    public static String extractNodeHint(String targetId) {
        return isNodeTarget(targetId) ? targetId.substring(TARGET_PREFIX.length()) : "";
    }

    public static String makeNodeTarget(String nodeIdOrName) {
        return TARGET_PREFIX + (nodeIdOrName != null ? nodeIdOrName : "auto");
    }

    public static NodeInfo findCachedNode(String hint) {
        List<NodeInfo> list = CACHED_NODES;
        if (list == null || list.isEmpty()) return null;
        if (TextUtils.isEmpty(hint) || "auto".equalsIgnoreCase(hint)) return list.get(0);
        String q = hint.trim().toLowerCase(Locale.US);
        for (NodeInfo n : list) {
            if (n.nodeId.equalsIgnoreCase(q) || n.name.equalsIgnoreCase(q) || n.kind.equalsIgnoreCase(q)) return n;
        }
        for (NodeInfo n : list) {
            if (n.name.toLowerCase(Locale.US).contains(q) || n.kind.toLowerCase(Locale.US).contains(q)) return n;
        }
        return null;
    }

    private static JSONObject httpJson(Context ctx, String method, String path, JSONObject payload, int readTimeoutMs) throws Exception {
        return httpJson(ctx, method, path, payload, readTimeoutMs, false, null);
    }

    private static JSONObject httpJson(Context ctx, String method, String path, JSONObject payload, int readTimeoutMs,
                                       boolean trackActive, AtomicBoolean externalCancel) throws Exception {
        final ActiveCall activeCall = trackActive ? new ActiveCall(externalCancel) : null;
        if ((activeCall != null && activeCall.isCancelled()) || (externalCancel != null && externalCancel.get())) {
            throw new Exception("CANCELLED: Compute node request cancelled");
        }
        String token = getOrCreateNodeToken(ctx);
        if (TextUtils.isEmpty(token)) {
            throw new Exception("Compute node KeyStore temporarily locked; retry in a moment.");
        }
        String urlStr = AuraAiKeyRouter.getHubGatewayUrl(ctx) + path;
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        if (activeCall != null) {
            activeCall.conn = conn;
            ACTIVE_CALLS.add(activeCall);
        }
        final AtomicBoolean callDone = new AtomicBoolean(false);
        Thread cancelWatcher = null;
        if (trackActive || externalCancel != null) {
            final HttpURLConnection watched = conn;
            cancelWatcher = new Thread(() -> {
                while (!callDone.get()) {
                    if ((activeCall != null && activeCall.isCancelled()) || (externalCancel != null && externalCancel.get())) {
                        try { watched.disconnect(); } catch (Throwable ignore) {}
                        break;
                    }
                    try { Thread.sleep(150); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); break; }
                }
            }, "AuraNodeCancelWatch");
            cancelWatcher.setDaemon(true);
            cancelWatcher.start();
        }
        try {
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod(method);
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(readTimeoutMs);
            conn.setRequestProperty("Authorization", "Bearer " + token);
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("User-Agent", USER_AGENT);
            if (payload != null) {
                byte[] body = payload.toString().getBytes(StandardCharsets.UTF_8);
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                conn.setFixedLengthStreamingMode(body.length);
                if ((activeCall != null && activeCall.isCancelled()) || (externalCancel != null && externalCancel.get())) {
                    throw new Exception("CANCELLED: Compute node request cancelled");
                }
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(body);
                }
            }
            if ((activeCall != null && activeCall.isCancelled()) || (externalCancel != null && externalCancel.get())) {
                throw new Exception("CANCELLED: Compute node request cancelled");
            }
            int code = conn.getResponseCode();
            InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            if (is != null) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) != -1) {
                    bos.write(buf, 0, n);
                    if (bos.size() > 9_000_000) break;
                }
                try { is.close(); } catch (Throwable ignore) {}
            }
            if ((activeCall != null && activeCall.isCancelled()) || (externalCancel != null && externalCancel.get())) {
                throw new Exception("CANCELLED: Compute node command stopped.");
            }
            String raw = bos.toString("UTF-8").trim();
            JSONObject out;
            try {
                out = TextUtils.isEmpty(raw) ? new JSONObject() : new JSONObject(raw);
            } catch (Throwable ignore) {
                out = new JSONObject();
                out.put("ok", false);
                out.put("error", "HTTP " + code + ": " + raw.substring(0, Math.min(240, raw.length())));
            }
            out.put("_httpCode", code);
            return out;
        } catch (Throwable t) {
            if ((activeCall != null && activeCall.isCancelled()) || (externalCancel != null && externalCancel.get())) {
                throw new Exception("CANCELLED: Compute node command stopped.");
            }
            if (t instanceof Exception) throw (Exception) t;
            throw new Exception(t);
        } finally {
            callDone.set(true);
            if (cancelWatcher != null) cancelWatcher.interrupt();
            if (activeCall != null) {
                ACTIVE_CALLS.remove(activeCall);
            }
            try { conn.disconnect(); } catch (Throwable ignore) {}
        }
    }

    public static List<NodeInfo> fetchNodesSync(Context ctx) {
        return fetchNodesSync(ctx, 12000);
    }

    public static List<NodeInfo> fetchNodesSync(Context ctx, int timeoutMs) {
        List<NodeInfo> list = new ArrayList<>();
        try {
            JSONObject res = httpJson(ctx, "GET", "/nodes/list", null, Math.max(1500, timeoutMs));
            if (res.optBoolean("ok", false)) {
                JSONArray arr = res.optJSONArray("nodes");
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.optJSONObject(i);
                        if (o != null) list.add(NodeInfo.fromJson(o));
                    }
                }
                CACHED_NODES = list;
                LAST_FETCH_MS = System.currentTimeMillis();
                LAST_FETCH_OK = true;
                return list;
            }
            LAST_FETCH_OK = false;
        } catch (Throwable ignore) {
            LAST_FETCH_OK = false;
        }
        return list;
    }

    /**
     * Returns the first online, non-busy Compute Node advertising Chromium/Playwright browser capability.
     * Never performs network calls on the Android UI thread.
     */
    public static NodeInfo findOnlineBrowserNodeSync(Context ctx) {
        return findOnlineBrowserNodeSync(ctx, false);
    }

    public static NodeInfo findOnlineBrowserNodeSync(Context ctx, boolean allowLightpandaOnly) {
        if (ctx == null || android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            return null;
        }
        List<NodeInfo> list = (LAST_FETCH_MS > 0L && (System.currentTimeMillis() - LAST_FETCH_MS) < NODE_LIST_CACHE_TTL_MS)
                ? CACHED_NODES
                : fetchNodesSync(ctx, 3500);
        if (list == null || list.isEmpty()) return null;
        for (NodeInfo n : list) {
            if (n == null || n.busy || n.capabilities == null) continue;
            for (String cap : n.capabilities) {
                if ("browser".equalsIgnoreCase(cap) || (allowLightpandaOnly && "lightpanda".equalsIgnoreCase(cap))) {
                    return n;
                }
            }
        }
        return null;
    }

    public static NodeInfo findOnlineLiveBrowserNodeSync(Context ctx, String hint) {
        if (ctx == null || android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            return null;
        }
        List<NodeInfo> list = fetchNodesSync(ctx, 4000);
        if (list == null || list.isEmpty()) return null;
        String q = hint != null ? hint.trim().toLowerCase(Locale.US) : "";
        boolean generic = q.isEmpty() || "auto".equals(q) || "node".equals(q) || "cloud_node".equals(q) || "live_node".equals(q);
        for (NodeInfo n : list) {
            if (n == null || TextUtils.isEmpty(n.liveBrowserUrl)) continue;
            if (generic || n.nodeId.equalsIgnoreCase(q) || n.name.toLowerCase(Locale.US).contains(q) || n.kind.equalsIgnoreCase(q)) {
                return n;
            }
        }
        return null;
    }

    public static NodeInfo findAnyOnlineNodeSync(Context ctx, String hint) {
        if (ctx == null || android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            return null;
        }
        List<NodeInfo> list = fetchNodesSync(ctx, 4000);
        if (list == null || list.isEmpty()) return null;
        String q = hint != null ? hint.trim().toLowerCase(Locale.US) : "";
        boolean generic = q.isEmpty() || "auto".equals(q) || "node".equals(q) || "cloud_node".equals(q) || "live_node".equals(q);
        for (NodeInfo n : list) {
            if (n == null || n.busy) continue;
            if (generic || n.nodeId.equalsIgnoreCase(q) || n.name.toLowerCase(Locale.US).contains(q) || n.kind.equalsIgnoreCase(q)) {
                return n;
            }
        }
        return null;
    }

    public static String startLiveBrowserOnNodeSync(Context ctx, String nodeHint) {
        try {
            JSONObject req = new JSONObject();
            req.put("type", "start_live_browser");
            req.put("node", TextUtils.isEmpty(nodeHint) ? "auto" : nodeHint.trim());
            req.put("timeoutSeconds", 115);
            JSONObject res = httpJson(ctx, "POST", "/nodes/exec", req, 125_000, true, null);
            if (!res.optBoolean("ok", false)) {
                return "ERROR: " + optJsonStr(res, "error", "Could not start Live Cloud Chrome on node");
            }
            fetchNodesSync(ctx, 5000);
            String out = optJsonStr(res, "stdout", "").trim();
            return TextUtils.isEmpty(out) ? "Live Cloud Chrome started." : out;
        } catch (Throwable t) {
            return "ERROR: " + AuraUiHelper.friendlyNetworkError(t, "Live Cloud Chrome start failed");
        }
    }

    public static String stopLiveBrowserOnNodeSync(Context ctx, String nodeHint) {
        try {
            JSONObject req = new JSONObject();
            req.put("type", "stop_live_browser");
            req.put("node", TextUtils.isEmpty(nodeHint) ? "auto" : nodeHint.trim());
            req.put("timeoutSeconds", 25);
            JSONObject res = httpJson(ctx, "POST", "/nodes/exec", req, 35_000, false, null);
            fetchNodesSync(ctx, 4000);
            if (!res.optBoolean("ok", false)) {
                return "ERROR: " + optJsonStr(res, "error", "Could not stop Live Cloud Chrome");
            }
            return "Live Cloud Chrome stopped.";
        } catch (Throwable t) {
            return "ERROR: " + AuraUiHelper.friendlyNetworkError(t, "Stop failed");
        }
    }

    public static String installLightpandaOnNodeSync(Context ctx, String nodeHint) {
        try {
            JSONObject req = new JSONObject();
            req.put("type", "install_lightpanda");
            req.put("node", TextUtils.isEmpty(nodeHint) ? "auto" : nodeHint.trim());
            req.put("timeoutSeconds", 115);
            JSONObject res = httpJson(ctx, "POST", "/nodes/exec", req, 125_000, true, null);
            if (!res.optBoolean("ok", false)) {
                return "ERROR: " + optJsonStr(res, "error", "Lightpanda install failed");
            }
            fetchNodesSync(ctx, 5000);
            String out = optJsonStr(res, "stdout", "").trim();
            return TextUtils.isEmpty(out) ? "Installed Lightpanda fast scraper." : out;
        } catch (Throwable t) {
            return "ERROR: " + AuraUiHelper.friendlyNetworkError(t, "Lightpanda install failed");
        }
    }

    /**
     * Executes a headless Chromium/Playwright browser task ("screenshot", "pdf", "extract") on a connected Compute Node.
     * All parameters are Base64-encoded JSON to prevent shell/Python injection.
     * Returns JSONObject with ok=true on success, or null to fall back cleanly to Tier 2 (On-Device Chromium).
     */
    public static JSONObject runBrowserTaskOnNodeSync(Context ctx, NodeInfo node, String taskType, JSONObject params, String localDestRelPath) {
        if (ctx == null || node == null || TextUtils.isEmpty(node.nodeId) || TextUtils.isEmpty(taskType)) {
            return null;
        }
        try {
            JSONObject cfg = new JSONObject();
            cfg.put("task", taskType.trim().toLowerCase(Locale.US));
            if (params != null) {
                java.util.Iterator<String> it = params.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    cfg.put(k, params.get(k));
                }
            }
            String cfgB64 = Base64.encodeToString(cfg.toString().getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
            String pyScript = "import base64, glob, json, os, re, shutil, subprocess, tempfile, time\n"
                    + "cfg = json.loads(base64.b64decode('" + cfgB64 + "').decode('utf-8'))\n"
                    + "task = str(cfg.get('task','')).lower()\n"
                    + "url = str(cfg.get('url','')).strip()\n"
                    + "html_in = str(cfg.get('html',''))\n"
                    + "mode = str(cfg.get('mode','markdown')).lower()\n"
                    + "w = max(320, min(1920, int(cfg.get('width') or 1280)))\n"
                    + "h = max(320, min(2000, int(cfg.get('height') or 800)))\n"
                    + "full = bool(cfg.get('fullPage', False))\n"
                    + "land = bool(cfg.get('landscape', False))\n"
                    + "sels = cfg.get('selectors') or []\n"
                    + "def find_chrome():\n"
                    + "    for b in ('chromium','chromium-browser','google-chrome','chrome'):\n"
                    + "        p = shutil.which(b)\n"
                    + "        if p: return p\n"
                    + "    pw_root = os.environ.get('PLAYWRIGHT_BROWSERS_PATH','').strip() or os.path.expanduser('~/.cache/ms-playwright')\n"
                    + "    for pat in (os.path.join(pw_root,'chromium-*/chrome-linux/chrome'), os.path.join(pw_root,'chromium-*/chrome-linux64/chrome'), os.path.join(pw_root,'chromium_headless_shell-*/chrome-linux/headless_shell'), os.path.join(pw_root,'chromium_headless_shell-*/chrome-headless-shell-linux64/chrome-headless-shell')):\n"
                    + "        hits = sorted(glob.glob(pat))\n"
                    + "        if hits: return hits[-1]\n"
                    + "    return None\n"
                    + "def valid_pdf(p):\n"
                    + "    if not os.path.isfile(p) or os.path.getsize(p) < 500: return False\n"
                    + "    with open(p,'rb') as f: return f.read(5) == b'%PDF-'\n"
                    + "def valid_png(p):\n"
                    + "    if not os.path.isfile(p) or os.path.getsize(p) < 500: return False\n"
                    + "    with open(p,'rb') as f: return f.read(8) == b'\\x89PNG\\r\\n\\x1a\\n'\n"
                    + "def html_to_md(src):\n"
                    + "    src = re.sub(r'<(script|style|noscript|svg)[^>]*>.*?</\\1>', ' ', src, flags=re.S|re.I)\n"
                    + "    src = re.sub(r'<h([1-6])[^>]*>(.*?)</h\\1>', lambda m: '\\n' + '#'*int(m.group(1)) + ' ' + re.sub(r'<[^>]+>','',m.group(2)).strip() + '\\n', src, flags=re.S|re.I)\n"
                    + "    src = re.sub(r'<li[^>]*>(.*?)</li>', lambda m: '\\n- ' + re.sub(r'<[^>]+>','',m.group(1)).strip(), src, flags=re.S|re.I)\n"
                    + "    src = re.sub(r'<(br|p|div|tr)[^>]*>', '\\n', src, flags=re.I)\n"
                    + "    src = re.sub(r'<[^>]+>', ' ', src)\n"
                    + "    import html as _h\n"
                    + "    lines = [re.sub(r'\\s+',' ',ln).strip() for ln in _h.unescape(src).splitlines()]\n"
                    + "    return '\\n'.join([ln for ln in lines if ln])[:12000]\n"
                    + "def run_pw():\n"
                    + "    if not (html_in and task == 'pdf') and not url.startswith(('http://', 'https://')):\n"
                    + "        return False\n"
                    + "    from playwright.sync_api import sync_playwright\n"
                    + "    with sync_playwright() as p:\n"
                    + "        br = p.chromium.launch(headless=True, args=['--no-sandbox','--disable-dev-shm-usage'])\n"
                    + "        try:\n"
                    + "            pg = br.new_page(viewport={'width': w, 'height': h})\n"
                    + "            if html_in and task == 'pdf':\n"
                    + "                pg.set_content(html_in, wait_until='load', timeout=15000)\n"
                    + "            else:\n"
                    + "                pg.goto(url, wait_until='load', timeout=20000)\n"
                    + "                try: pg.wait_for_load_state('networkidle', timeout=4000)\n"
                    + "                except Exception: pass\n"
                    + "                pg.wait_for_timeout(500)\n"
                    + "            if task == 'screenshot':\n"
                    + "                out = os.path.join(tempfile.gettempdir(), f'aura_shot_{int(time.time()*1000)}.png')\n"
                    + "                pg.screenshot(path=out, full_page=full)\n"
                    + "                if valid_png(out):\n"
                    + "                    print('__AURA_NODE_FILE__:' + out + ':' + str(w) + ':' + str(h))\n"
                    + "                    return True\n"
                    + "                try: os.unlink(out)\n"
                    + "                except Exception: pass\n"
                    + "            elif task == 'pdf':\n"
                    + "                out = os.path.join(tempfile.gettempdir(), f'aura_pdf_{int(time.time()*1000)}.pdf')\n"
                    + "                pg.pdf(path=out, format='A4', landscape=land, print_background=True)\n"
                    + "                if valid_pdf(out):\n"
                    + "                    print('__AURA_NODE_FILE__:' + out + ':0:0')\n"
                    + "                    return True\n"
                    + "                try: os.unlink(out)\n"
                    + "                except Exception: pass\n"
                    + "            elif task == 'extract':\n"
                    + "                if mode in ('content','html'):\n"
                    + "                    res = {'html': pg.content()[:12000]}\n"
                    + "                elif mode == 'links':\n"
                    + "                    links = pg.evaluate(r'''() => Array.from(new Set(Array.from(document.querySelectorAll('a[href]')).map(a=>a.href).filter(u=>/^https?:\\/\\//i.test(u)))).slice(0,80)''')\n"
                    + "                    res = {'links': links}\n"
                    + "                elif mode == 'scrape':\n"
                    + "                    data = {}\n"
                    + "                    for s in sels[:20]:\n"
                    + "                        ss = str(s).strip()\n"
                    + "                        if not ss: continue\n"
                    + "                        try:\n"
                    + "                            vals = pg.evaluate('(sel) => Array.from(document.querySelectorAll(sel)).slice(0,30).map(e=>(e.innerText||e.textContent||\"\").trim()).filter(Boolean)', ss)\n"
                    + "                            data[ss] = [str(v)[:500] for v in (vals or [])][:30]\n"
                    + "                        except Exception:\n"
                    + "                            data[ss] = []\n"
                    + "                    res = {'result': data}\n"
                    + "                else:\n"
                    + "                    md = html_to_md(pg.content())\n"
                    + "                    res = {'markdown': md[:12000]}\n"
                    + "                print('__AURA_NODE_JSON__:' + json.dumps(res, ensure_ascii=False))\n"
                    + "                return True\n"
                    + "        finally:\n"
                    + "            br.close()\n"
                    + "    return False\n"
                    + "def run_cli():\n"
                    + "    if not (html_in and task == 'pdf') and not url.startswith(('http://', 'https://')):\n"
                    + "        return False\n"
                    + "    ch = find_chrome()\n"
                    + "    if not ch: return False\n"
                    + "    ch_name = os.path.basename(ch).lower()\n"
                    + "    is_hs = ('headless_shell' in ch_name or 'headless-shell' in ch_name)\n"
                    + "    base = [ch] + ([] if is_hs else ['--headless=new']) + ['--no-sandbox', '--disable-gpu', '--disable-dev-shm-usage']\n"
                    + "    tmp_html = None\n"
                    + "    target = url\n"
                    + "    try:\n"
                    + "        if html_in and task == 'pdf':\n"
                    + "            tf = tempfile.NamedTemporaryFile('w', suffix='.html', delete=False, encoding='utf-8')\n"
                    + "            tf.write(html_in); tf.close(); tmp_html = tf.name; target = 'file://' + tmp_html\n"
                    + "        if task == 'screenshot':\n"
                    + "            out = os.path.join(tempfile.gettempdir(), f'aura_shot_{int(time.time()*1000)}.png')\n"
                    + "            subprocess.run(base + [f'--window-size={w},{h}', f'--screenshot={out}', target], timeout=25, check=False, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)\n"
                    + "            if valid_png(out):\n"
                    + "                print('__AURA_NODE_FILE__:' + out + ':' + str(w) + ':' + str(h))\n"
                    + "                return True\n"
                    + "            try: os.unlink(out)\n"
                    + "            except Exception: pass\n"
                    + "        elif task == 'pdf':\n"
                    + "            out = os.path.join(tempfile.gettempdir(), f'aura_pdf_{int(time.time()*1000)}.pdf')\n"
                    + "            subprocess.run(base + ['--no-pdf-header-footer', f'--print-to-pdf={out}', target], timeout=25, check=False, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)\n"
                    + "            if valid_pdf(out):\n"
                    + "                print('__AURA_NODE_FILE__:' + out + ':0:0')\n"
                    + "                return True\n"
                    + "            try: os.unlink(out)\n"
                    + "            except Exception: pass\n"
                    + "        elif task == 'extract' and mode in ('markdown','content','html','links'):\n"
                    + "            r = subprocess.run(base + ['--dump-dom', target], timeout=25, capture_output=True, text=True)\n"
                    + "            dom = r.stdout or ''\n"
                    + "            if len(dom) < 20: return False\n"
                    + "            if mode in ('content','html'):\n"
                    + "                print('__AURA_NODE_JSON__:' + json.dumps({'html': dom[:12000]}, ensure_ascii=False))\n"
                    + "            elif mode == 'links':\n"
                    + "                links = []\n"
                    + "                for m in re.findall(r'''href=[\"\'](https?://[^\"\'\\s>]+)[\"\']''', dom, flags=re.I):\n"
                    + "                    if m not in links: links.append(m[:500])\n"
                    + "                    if len(links) >= 80: break\n"
                    + "                print('__AURA_NODE_JSON__:' + json.dumps({'links': links}, ensure_ascii=False))\n"
                    + "            else:\n"
                    + "                print('__AURA_NODE_JSON__:' + json.dumps({'markdown': html_to_md(dom)[:12000]}, ensure_ascii=False))\n"
                    + "            return True\n"
                    + "    finally:\n"
                    + "        if tmp_html and os.path.exists(tmp_html):\n"
                    + "            try: os.unlink(tmp_html)\n"
                    + "            except Exception: pass\n"
                    + "    return False\n"
                    + "def run_lightpanda():\n"
                    + "    if task != 'extract' or mode not in ('markdown','content','html','links') or not url.startswith(('http://','https://')):\n"
                    + "        return False\n"
                    + "    lp = shutil.which('lightpanda') or os.path.expanduser('~/.auragram_bin/lightpanda')\n"
                    + "    if not lp or not os.path.isfile(lp) or not os.access(lp, os.X_OK): return False\n"
                    + "    dump_fmt = 'markdown' if mode == 'markdown' else 'html'\n"
                    + "    r = subprocess.run([lp, 'fetch', '--dump', dump_fmt, url], timeout=20, capture_output=True, text=True)\n"
                    + "    dom = r.stdout or ''\n"
                    + "    if (r.returncode != 0 or len(dom) < 20) and dump_fmt == 'markdown':\n"
                    + "        r = subprocess.run([lp, 'fetch', '--dump', 'html', url], timeout=20, capture_output=True, text=True)\n"
                    + "        dom = r.stdout or ''\n"
                    + "        dump_fmt = 'html'\n"
                    + "    if r.returncode != 0 or len(dom) < 20: return False\n"
                    + "    if mode in ('content','html'):\n"
                    + "        print('__AURA_NODE_JSON__:' + json.dumps({'html': dom[:12000]}, ensure_ascii=False))\n"
                    + "    elif mode == 'links':\n"
                    + "        links = []\n"
                    + "        for m in re.findall(r'''href=[\"\'](https?://[^\"\'\\s>]+)[\"\']''', dom, flags=re.I):\n"
                    + "            if m not in links: links.append(m[:500])\n"
                    + "            if len(links) >= 80: break\n"
                    + "        print('__AURA_NODE_JSON__:' + json.dumps({'links': links}, ensure_ascii=False))\n"
                    + "    elif dump_fmt == 'markdown':\n"
                    + "        print('__AURA_NODE_JSON__:' + json.dumps({'markdown': dom[:12000]}, ensure_ascii=False))\n"
                    + "    else:\n"
                    + "        print('__AURA_NODE_JSON__:' + json.dumps({'markdown': html_to_md(dom)[:12000]}, ensure_ascii=False))\n"
                    + "    return True\n"
                    + "ok = False\n"
                    + "try:\n"
                    + "    ok = run_lightpanda()\n"
                    + "except Exception:\n"
                    + "    ok = False\n"
                    + "if not ok:\n"
                    + "    try:\n"
                    + "        ok = run_pw()\n"
                    + "    except Exception:\n"
                    + "        ok = False\n"
                    + "if not ok:\n"
                    + "    try:\n"
                    + "        ok = run_cli()\n"
                    + "    except Exception:\n"
                    + "        ok = False\n"
                    + "if not ok:\n"
                    + "    print('__AURA_NODE_MISS__')\n";

            String out = execPythonSync(ctx, node.nodeId, pyScript, 40, null, true);
            if (TextUtils.isEmpty(out) || out.startsWith("ERROR:") || out.startsWith("CANCELLED:")) {
                return null;
            }
            for (String rawLine : out.split("\n")) {
                String line = rawLine.trim();
                if (line.startsWith("__AURA_NODE_FILE__:")) {
                    String payload = line.substring("__AURA_NODE_FILE__:".length());
                    int lastColon = payload.lastIndexOf(':');
                    if (lastColon <= 0) return null;
                    int prevColon = payload.lastIndexOf(':', lastColon - 1);
                    if (prevColon <= 0) return null;
                    String remotePath = payload.substring(0, prevColon).trim();
                    int pw = 1280;
                    int ph = 800;
                    try {
                        pw = Integer.parseInt(payload.substring(prevColon + 1, lastColon).trim());
                        ph = Integer.parseInt(payload.substring(lastColon + 1).trim());
                    } catch (Throwable ignore) {
                    }
                    if (TextUtils.isEmpty(remotePath) || TextUtils.isEmpty(localDestRelPath)) return null;
                    String dl = downloadFileSync(ctx, node.nodeId, remotePath, localDestRelPath);
                    try {
                        execCommandSync(ctx, node.nodeId, "rm -f " + shQuote(remotePath), 8, null, true);
                    } catch (Throwable ignore) {
                    }
                    if (TextUtils.isEmpty(dl) || dl.startsWith("ERROR:")) return null;
                    JSONObject res = new JSONObject();
                    res.put("ok", true);
                    res.put("nodeName", node.name);
                    res.put("width", pw);
                    res.put("height", ph);
                    res.put("localPath", localDestRelPath);
                    return res;
                }
                if (line.startsWith("__AURA_NODE_JSON__:")) {
                    String jsonStr = line.substring("__AURA_NODE_JSON__:".length()).trim();
                    JSONObject res = new JSONObject(jsonStr);
                    res.put("ok", true);
                    res.put("nodeName", node.name);
                    return res;
                }
            }
            return null;
        } catch (Throwable ignore) {
            return null;
        }
    }

    public static String describeNodesSync(Context ctx) {
        List<NodeInfo> list = fetchNodesSync(ctx);
        if (list.isEmpty()) {
            if (!LAST_FETCH_OK) {
                return "ERROR: Could not reach AuraGram Cloud Hub to check online Compute Nodes. Check internet connection and retry.";
            }
            String scriptUrl = getScriptUrl(ctx);
            return "No Cloud Compute Nodes are online right now.\n"
                    + "Connect any free heavy machine (Google Colab GPU, Google Cloud Shell, Kaggle, Codespaces, or Linux VPS) in 5 seconds:\n"
                    + "Open AuraGram -> AI Settings -> VPS & Cloud Nodes -> 1-Line Connect to copy your private token command.\n"
                    + "Format:\n"
                    + "- Google Colab: !curl -sSL " + scriptUrl + " | python3 - --token <YOUR_NODE_TOKEN> --name colab-gpu\n"
                    + "- Cloud Shell / VPS: curl -sSL " + scriptUrl + " | python3 - --token <YOUR_NODE_TOKEN> --name cloud-shell";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("Online Cloud Compute Nodes (").append(list.size()).append("):\n");
        for (NodeInfo n : list) {
            sb.append("- ").append(n.name)
                    .append(" [").append(n.shortKindLabel()).append("]")
                    .append(" (id=").append(n.nodeId).append(")")
                    .append(" · ").append(n.cpu).append(" CPU");
            if (n.ramGb > 0.1) sb.append(", ").append(String.format(Locale.US, "%.1f GB RAM", n.ramGb));
            if (!TextUtils.isEmpty(n.gpu)) sb.append(", GPU: ").append(n.gpu);
            if (!TextUtils.isEmpty(n.python)) sb.append(", Python ").append(n.python);
            if (!n.capabilities.isEmpty()) sb.append(" · caps=").append(TextUtils.join(",", n.capabilities));
            sb.append(" · ").append(n.busy ? ("Busy (" + n.activeTask + ")") : ("Idle (" + n.ageSec + "s ago)"));
            sb.append('\n');
        }
        return sb.toString().trim();
    }

    public static String execCommandSync(Context ctx, String nodeHint, String command, int timeoutSec) {
        return execCommandSync(ctx, nodeHint, command, timeoutSec, null);
    }

    public static String execCommandSync(Context ctx, String nodeHint, String command, int timeoutSec, AtomicBoolean externalCancel) {
        return execCommandSync(ctx, nodeHint, command, timeoutSec, externalCancel, false);
    }

    public static String execCommandSync(Context ctx, String nodeHint, String command, int timeoutSec, AtomicBoolean externalCancel, boolean quiet) {
        if (TextUtils.isEmpty(command)) return "ERROR: Command is required.";
        int sec = Math.max(6, Math.min(50, timeoutSec > 0 ? timeoutSec : 40));
        String label = TextUtils.isEmpty(nodeHint) || "auto".equalsIgnoreCase(nodeHint) ? "CloudNode" : nodeHint;
        if (!quiet) AuraVpsManager.appendTerminalLine("[" + label + "] $ " + command, 1);
        final AtomicBoolean callCancel = externalCancel != null ? externalCancel : new AtomicBoolean(false);
        try {
            JSONObject req = new JSONObject();
            req.put("node", TextUtils.isEmpty(nodeHint) ? "auto" : nodeHint.trim());
            req.put("command", command);
            req.put("timeoutSeconds", sec);
            JSONObject res = httpJson(ctx, "POST", "/nodes/exec", req, (sec + 10) * 1000, true, callCancel);
            if (callCancel.get() || (externalCancel != null && externalCancel.get())) {
                return "CANCELLED: Compute node command stopped.";
            }
            if (!res.optBoolean("ok", false)) {
                String err = optJsonStr(res, "error", "Compute node command failed");
                if (!quiet) AuraVpsManager.appendTerminalLine("NODE ERROR: " + err, 2);
                return "ERROR: " + err;
            }
            String nodeName = optJsonStr(res, "nodeName", label);
            String kind = optJsonStr(res, "nodeKind", "node");
            int exitCode = res.optInt("exitCode", 0);
            String stdout = optJsonStr(res, "stdout", "");
            String stderr = optJsonStr(res, "stderr", "");
            long ms = res.optLong("durationMs", 0L);

            if (!quiet) {
                if (!TextUtils.isEmpty(stdout)) AuraVpsManager.appendTerminalLine(stdout.trim(), 0);
                if (!TextUtils.isEmpty(stderr)) AuraVpsManager.appendTerminalLine(stderr.trim(), 2);
                if (exitCode != 0) AuraVpsManager.appendTerminalLine("[exit " + exitCode + "]", 2);
            }

            StringBuilder out = new StringBuilder();
            out.append("[").append(nodeName).append(" (").append(kind).append(") exit=").append(exitCode).append(" · ").append(ms).append("ms]\n");
            if (!TextUtils.isEmpty(stdout)) out.append(stdout.trim());
            if (!TextUtils.isEmpty(stderr)) {
                if (!TextUtils.isEmpty(stdout)) out.append("\n--- stderr ---\n");
                out.append(stderr.trim());
            }
            if (TextUtils.isEmpty(stdout) && TextUtils.isEmpty(stderr)) out.append("(no output)");
            return out.toString().trim();
        } catch (Throwable t) {
            if (callCancel.get() || (externalCancel != null && externalCancel.get())
                    || (t.getMessage() != null && t.getMessage().startsWith("CANCELLED:"))) {
                return "CANCELLED: Compute node command stopped.";
            }
            AuraVpsManager.appendTerminalLine("NODE ERROR: " + AuraUiHelper.friendlyNetworkError(t, "Compute node exec failed"), 2);
            return "ERROR: " + AuraUiHelper.friendlyNetworkError(t, "Compute node exec failed");
        }
    }

    public static String execPythonSync(Context ctx, String nodeHint, String code, int timeoutSec) {
        return execPythonSync(ctx, nodeHint, code, timeoutSec, null);
    }

    public static String execPythonSync(Context ctx, String nodeHint, String code, int timeoutSec, AtomicBoolean externalCancel) {
        return execPythonSync(ctx, nodeHint, code, timeoutSec, externalCancel, false);
    }

    public static String execPythonSync(Context ctx, String nodeHint, String code, int timeoutSec, AtomicBoolean externalCancel, boolean quiet) {
        if (TextUtils.isEmpty(code)) return "ERROR: Python code is required.";
        int sec = Math.max(6, Math.min(50, timeoutSec > 0 ? timeoutSec : 45));
        String label = TextUtils.isEmpty(nodeHint) || "auto".equalsIgnoreCase(nodeHint) ? "CloudNode" : nodeHint;
        String firstLine = code.trim().split("\n")[0];
        if (firstLine.length() > 64) firstLine = firstLine.substring(0, 64) + "...";
        if (!quiet) AuraVpsManager.appendTerminalLine("[" + label + " py] " + firstLine, 1);
        final AtomicBoolean callCancel = externalCancel != null ? externalCancel : new AtomicBoolean(false);
        try {
            JSONObject req = new JSONObject();
            req.put("node", TextUtils.isEmpty(nodeHint) ? "auto" : nodeHint.trim());
            req.put("language", "python");
            req.put("code", code);
            req.put("preferGpu", true);
            req.put("timeoutSeconds", sec);
            JSONObject res = httpJson(ctx, "POST", "/nodes/exec", req, (sec + 10) * 1000, true, callCancel);
            if (callCancel.get() || (externalCancel != null && externalCancel.get())) {
                return "CANCELLED: Compute node Python stopped.";
            }
            if (!res.optBoolean("ok", false)) {
                String err = optJsonStr(res, "error", "Compute node Python execution failed");
                if (!quiet) AuraVpsManager.appendTerminalLine("NODE ERROR: " + err, 2);
                return "ERROR: " + err;
            }
            String nodeName = optJsonStr(res, "nodeName", label);
            String gpu = optJsonStr(res, "nodeGpu", "");
            int exitCode = res.optInt("exitCode", 0);
            String stdout = optJsonStr(res, "stdout", "");
            String stderr = optJsonStr(res, "stderr", "");
            long ms = res.optLong("durationMs", 0L);

            if (!quiet) {
                if (!TextUtils.isEmpty(stdout)) AuraVpsManager.appendTerminalLine(stdout.trim(), 0);
                if (!TextUtils.isEmpty(stderr)) AuraVpsManager.appendTerminalLine(stderr.trim(), 2);
            }

            StringBuilder out = new StringBuilder();
            out.append("[").append(nodeName);
            if (!TextUtils.isEmpty(gpu)) out.append(" · ").append(gpu);
            out.append(" py exit=").append(exitCode).append(" · ").append(ms).append("ms]\n");
            if (!TextUtils.isEmpty(stdout)) out.append(stdout.trim());
            if (!TextUtils.isEmpty(stderr)) {
                if (!TextUtils.isEmpty(stdout)) out.append("\n--- stderr ---\n");
                out.append(stderr.trim());
            }
            if (TextUtils.isEmpty(stdout) && TextUtils.isEmpty(stderr)) out.append("(no output)");
            return out.toString().trim();
        } catch (Throwable t) {
            if (callCancel.get() || (externalCancel != null && externalCancel.get())
                    || (t.getMessage() != null && t.getMessage().startsWith("CANCELLED:"))) {
                return "CANCELLED: Compute node Python stopped.";
            }
            AuraVpsManager.appendTerminalLine("NODE ERROR: " + AuraUiHelper.friendlyNetworkError(t, "Compute node Python failed"), 2);
            return "ERROR: " + AuraUiHelper.friendlyNetworkError(t, "Compute node Python failed");
        }
    }

    public static String uploadFileSync(Context ctx, String nodeHint, String localRelPath, String remotePath) {
        if (TextUtils.isEmpty(localRelPath) || TextUtils.isEmpty(remotePath)) {
            return "ERROR: localPath and remotePath are required.";
        }
        File local;
        try {
            local = AuraAiWorkspace.resolveSafe(ctx, localRelPath);
        } catch (Throwable e) {
            return "ERROR: Invalid workspace localPath: " + e.getMessage();
        }
        if (local == null || !local.exists() || !local.isFile()) {
            return "ERROR: Local workspace file not found: " + localRelPath;
        }
        if (local.length() > MAX_FILE_BYTES) {
            return "ERROR: File exceeds 6 MB Compute Node upload limit.";
        }
        try {
            byte[] raw;
            try (FileInputStream fis = new FileInputStream(local);
                 ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = fis.read(buf)) != -1) bos.write(buf, 0, n);
                raw = bos.toByteArray();
            }
            JSONObject req = new JSONObject();
            req.put("node", TextUtils.isEmpty(nodeHint) ? "auto" : nodeHint.trim());
            req.put("remotePath", remotePath.trim());
            req.put("base64", Base64.encodeToString(raw, Base64.NO_WRAP));
            JSONObject res = httpJson(ctx, "POST", "/nodes/upload", req, 48000, false, null);
            if (!res.optBoolean("ok", false)) {
                return "ERROR: " + optJsonStr(res, "error", "Compute node upload failed");
            }
            String nodeName = optJsonStr(res, "nodeName", "CloudNode");
            String resolved = optJsonStr(res, "path", remotePath);
            AuraVpsManager.appendTerminalLine("[Node ↑ " + nodeName + "] " + localRelPath + " -> " + resolved, 3);
            return "Uploaded " + localRelPath + " (" + AuraCacheManager.formatBytes(raw.length) + ") -> " + nodeName + ":" + resolved;
        } catch (Throwable t) {
            return "ERROR: " + AuraUiHelper.friendlyNetworkError(t, "Compute node upload failed");
        }
    }

    public static String downloadFileSync(Context ctx, String nodeHint, String remotePath, String localRelPath) {
        if (TextUtils.isEmpty(remotePath) || TextUtils.isEmpty(localRelPath)) {
            return "ERROR: remotePath and localPath are required.";
        }
        File local;
        try {
            local = AuraAiWorkspace.resolveSafe(ctx, localRelPath);
        } catch (Throwable e) {
            return "ERROR: Invalid workspace localPath: " + e.getMessage();
        }
        if (local == null) return "ERROR: Invalid workspace localPath.";
        if (local.isDirectory()) return "ERROR: localPath is a directory: " + localRelPath;
        File tmp = null;
        try {
            JSONObject req = new JSONObject();
            req.put("node", TextUtils.isEmpty(nodeHint) ? "auto" : nodeHint.trim());
            req.put("remotePath", remotePath.trim());
            JSONObject res = httpJson(ctx, "POST", "/nodes/download", req, 48000, false, null);
            if (!res.optBoolean("ok", false)) {
                return "ERROR: " + optJsonStr(res, "error", "Compute node download failed");
            }
            String b64 = optJsonStr(res, "base64", "");
            if (TextUtils.isEmpty(b64)) {
                return "ERROR: Compute node returned empty file payload.";
            }
            byte[] data = Base64.decode(b64, Base64.DEFAULT);
            if (data.length > MAX_FILE_BYTES) {
                return "ERROR: Remote file exceeds 6 MB limit.";
            }
            File parent = local.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            tmp = File.createTempFile("node_", ".tmp", parent);
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(data);
                fos.flush();
            }
            if (!tmp.renameTo(local)) {
                try (FileInputStream fis = new FileInputStream(tmp);
                     FileOutputStream fos = new FileOutputStream(local)) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = fis.read(buf)) != -1) fos.write(buf, 0, n);
                    fos.flush();
                }
            }
            String nodeName = optJsonStr(res, "nodeName", "CloudNode");
            String resolved = optJsonStr(res, "path", remotePath);
            AuraVpsManager.appendTerminalLine("[Node ↓ " + nodeName + "] " + resolved + " -> " + localRelPath, 3);
            return "Downloaded " + nodeName + ":" + resolved + " (" + AuraCacheManager.formatBytes(data.length) + ") -> " + localRelPath;
        } catch (Throwable t) {
            return "ERROR: " + AuraUiHelper.friendlyNetworkError(t, "Compute node download failed");
        } finally {
            if (tmp != null && tmp.exists()) {
                try { tmp.delete(); } catch (Throwable ignore) {}
            }
        }
    }

    /**
     * Used by AuraAiWorkspace.runCloudSandbox() in auto/node/colab/cloud_shell mode:
     * honors nodeHint + cancellation and returns null for unsupported languages (e.g. cpp/java)
     * so auto mode cleanly falls through to OnlineCompiler.
     */
    public static String tryAutoSandboxSync(Context ctx, String nodeHint, String code, String language, AtomicBoolean cancelled) {
        if (cancelled != null && cancelled.get()) return "CANCELLED: Cloud sandbox cancelled.";
        String lang = !TextUtils.isEmpty(language) ? language.trim().toLowerCase(Locale.US) : "python";
        boolean isPy = "python".equals(lang) || "py".equals(lang) || "python3".equals(lang);
        boolean isSh = "bash".equals(lang) || "sh".equals(lang) || "shell".equals(lang);
        boolean isJs = "js".equals(lang) || "javascript".equals(lang) || "node".equals(lang);
        if (!isPy && !isSh && !isJs) {
            return null;
        }
        List<NodeInfo> nodes = (System.currentTimeMillis() - LAST_FETCH_MS < 8000 && !CACHED_NODES.isEmpty())
                ? CACHED_NODES
                : fetchNodesSync(ctx);
        if (nodes == null || nodes.isEmpty()) return null;
        String target = TextUtils.isEmpty(nodeHint) ? "auto" : nodeHint.trim();
        if (isPy) {
            return execPythonSync(ctx, target, code, 45, cancelled);
        }
        if (isSh) {
            return execCommandSync(ctx, target, code, 45, cancelled);
        }
        String b64 = Base64.encodeToString(code.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
        return execCommandSync(ctx, target, "node -e \"eval(Buffer.from('" + b64 + "','base64').toString('utf8'))\"", 45, cancelled);
    }
}
