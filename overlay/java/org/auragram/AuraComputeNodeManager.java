package org.auragram;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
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
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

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
    private static final String USER_AGENT = "AuraGram/42.2";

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
            n.nodeId = o.optString("nodeId", "");
            n.name = o.optString("name", n.nodeId);
            n.kind = o.optString("kind", "vps");
            n.hostname = o.optString("hostname", "");
            n.os = o.optString("os", "");
            n.arch = o.optString("arch", "");
            n.cpu = Math.max(1, o.optInt("cpu", 1));
            n.ramGb = Math.max(0.0, o.optDouble("ramGb", 0.0));
            n.gpu = o.optString("gpu", "");
            n.python = o.optString("python", "");
            n.cwd = o.optString("cwd", "");
            n.busy = o.optBoolean("busy", false);
            n.activeTask = o.optString("activeTask", "");
            n.ageSec = Math.max(0, o.optInt("ageSec", 0));
            JSONArray caps = o.optJSONArray("capabilities");
            if (caps != null) {
                for (int i = 0; i < caps.length(); i++) {
                    String c = caps.optString(i, "");
                    if (!TextUtils.isEmpty(c)) n.capabilities.add(c);
                }
            }
            return n;
        }
    }

    private static final class ActiveCall {
        final AtomicBoolean cancel;
        volatile HttpURLConnection conn;
        ActiveCall(AtomicBoolean cancel) {
            this.cancel = cancel;
        }
    }

    private static volatile List<NodeInfo> CACHED_NODES = Collections.emptyList();
    private static volatile long LAST_FETCH_MS = 0L;
    private static volatile boolean LAST_FETCH_OK = false;
    private static final CopyOnWriteArraySet<ActiveCall> ACTIVE_CALLS = new CopyOnWriteArraySet<>();

    public static void cancelActiveCommand() {
        for (ActiveCall call : ACTIVE_CALLS) {
            call.cancel.set(true);
            final HttpURLConnection conn = call.conn;
            if (conn != null) {
                new Thread(() -> {
                    try { conn.disconnect(); } catch (Throwable ignore) {}
                }, "AuraNodeCancel").start();
            }
        }
    }

    private static synchronized SecretKey getOrCreateKeystoreKey() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return null;
        try {
            KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            if (ks.containsAlias(KEYSTORE_ALIAS)) {
                KeyStore.Entry e = ks.getEntry(KEYSTORE_ALIAS, null);
                if (e instanceof KeyStore.SecretKeyEntry) {
                    return ((KeyStore.SecretKeyEntry) e).getSecretKey();
                }
            }
            KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            kg.init(new KeyGenParameterSpec.Builder(KEYSTORE_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build());
            return kg.generateKey();
        } catch (Throwable ignore) {
            return null;
        }
    }

    private static String encryptNodeToken(String plain) {
        if (TextUtils.isEmpty(plain)) return "";
        try {
            SecretKey ksKey = getOrCreateKeystoreKey();
            if (ksKey != null) {
                Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
                c.init(Cipher.ENCRYPT_MODE, ksKey);
                byte[] iv = c.getIV();
                byte[] ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
                byte[] out = new byte[1 + iv.length + ct.length];
                out[0] = (byte) iv.length;
                System.arraycopy(iv, 0, out, 1, iv.length);
                System.arraycopy(ct, 0, out, 1 + iv.length, ct.length);
                return "v2:" + Base64.encodeToString(out, Base64.NO_WRAP);
            }
        } catch (Throwable ignore) {
        }
        return plain;
    }

    /**
     * Returns decrypted token, "" if missing/corrupted permanently, or null on transient KeyStore error
     * so callers do NOT silently overwrite/rotate a valid encrypted token.
     */
    private static String decryptNodeToken(String stored) {
        if (TextUtils.isEmpty(stored)) return "";
        if (!stored.startsWith("v2:")) return stored;
        try {
            SecretKey ksKey = getOrCreateKeystoreKey();
            if (ksKey == null) {
                return Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? null : "";
            }
            byte[] raw = Base64.decode(stored.substring(3), Base64.NO_WRAP);
            if (raw.length < 14) return "";
            int ivLen = raw[0] & 0xFF;
            if (ivLen < 8 || ivLen > 32 || raw.length <= 1 + ivLen) return "";
            byte[] iv = new byte[ivLen];
            byte[] ct = new byte[raw.length - 1 - ivLen];
            System.arraycopy(raw, 1, iv, 0, ivLen);
            System.arraycopy(raw, 1 + ivLen, ct, 0, ct.length);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, ksKey, new GCMParameterSpec(128, iv));
            return new String(c.doFinal(ct), StandardCharsets.UTF_8);
        } catch (AEADBadTagException | IllegalArgumentException permanent) {
            return "";
        } catch (Throwable transientErr) {
            return null;
        }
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

    public static synchronized String rotateNodeToken(Context ctx) {
        byte[] rnd = new byte[16];
        new SecureRandom().nextBytes(rnd);
        StringBuilder sb = new StringBuilder("aura_node_");
        for (byte b : rnd) sb.append(String.format(Locale.US, "%02x", b & 0xFF));
        String tok = sb.toString();
        prefs(ctx).edit().putString(KEY_NODE_TOKEN, encryptNodeToken(tok)).apply();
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
        String tok = getOrCreateNodeToken(ctx);
        String hubUrl = AuraAiKeyRouter.getHubGatewayUrl(ctx);
        String scriptUrl = getScriptUrl(ctx);
        String hubFlag = AuraAiKeyRouter.DEFAULT_HUB_GATEWAY_URL.equalsIgnoreCase(hubUrl) ? "" : (" --hub " + shQuote(hubUrl));
        String k = TextUtils.isEmpty(kind) ? "vps" : kind.trim().toLowerCase(Locale.US);
        if ("colab".equals(k)) {
            return "!curl -sSL " + shQuote(scriptUrl) + " | python3 -" + hubFlag + " --token " + shQuote(tok) + " --name colab-gpu";
        }
        if ("kaggle".equals(k)) {
            return "!curl -sSL " + shQuote(scriptUrl) + " | python3 -" + hubFlag + " --token " + shQuote(tok) + " --name kaggle-gpu";
        }
        if ("cloud_shell".equals(k) || "shell".equals(k)) {
            return "curl -sSL " + shQuote(scriptUrl) + " | python3 -" + hubFlag + " --token " + shQuote(tok) + " --name cloud-shell";
        }
        return "curl -sSL " + shQuote(scriptUrl) + " | python3 -" + hubFlag + " --token " + shQuote(tok) + " --name my-vps";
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
        final AtomicBoolean callCancel = externalCancel != null ? externalCancel : new AtomicBoolean(false);
        if (callCancel.get()) {
            throw new Exception("CANCELLED: Compute node request cancelled");
        }
        String token = getOrCreateNodeToken(ctx);
        if (TextUtils.isEmpty(token)) {
            throw new Exception("Compute node KeyStore temporarily locked; retry in a moment.");
        }
        String urlStr = AuraAiKeyRouter.getHubGatewayUrl(ctx) + path;
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        final ActiveCall activeCall = trackActive ? new ActiveCall(callCancel) : null;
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
                    if (callCancel.get()) {
                        try { watched.disconnect(); } catch (Throwable ignore) {}
                    }
                    try { Thread.sleep(150); } catch (InterruptedException ie) { break; }
                }
            }, "AuraNodeCancelWatch");
            cancelWatcher.setDaemon(true);
            cancelWatcher.start();
        }
        try {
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
                if (callCancel.get()) {
                    throw new Exception("CANCELLED: Compute node request cancelled");
                }
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(body);
                }
            }
            if (callCancel.get()) {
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
        List<NodeInfo> list = new ArrayList<>();
        try {
            JSONObject res = httpJson(ctx, "GET", "/nodes/list", null, 12000);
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
        if (TextUtils.isEmpty(command)) return "ERROR: Command is required.";
        int sec = Math.max(6, Math.min(50, timeoutSec > 0 ? timeoutSec : 40));
        String label = TextUtils.isEmpty(nodeHint) || "auto".equalsIgnoreCase(nodeHint) ? "CloudNode" : nodeHint;
        AuraVpsManager.appendTerminalLine("[" + label + "] $ " + command, 1);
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
                String err = res.optString("error", "Compute node command failed");
                AuraVpsManager.appendTerminalLine("NODE ERROR: " + err, 2);
                return "ERROR: " + err;
            }
            String nodeName = res.optString("nodeName", label);
            String kind = res.optString("nodeKind", "node");
            int exitCode = res.optInt("exitCode", 0);
            String stdout = res.optString("stdout", "");
            String stderr = res.optString("stderr", "");
            long ms = res.optLong("durationMs", 0L);

            if (!TextUtils.isEmpty(stdout)) AuraVpsManager.appendTerminalLine(stdout.trim(), 0);
            if (!TextUtils.isEmpty(stderr)) AuraVpsManager.appendTerminalLine(stderr.trim(), 2);
            if (exitCode != 0) AuraVpsManager.appendTerminalLine("[exit " + exitCode + "]", 2);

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
            if (callCancel.get() || (externalCancel != null && externalCancel.get())) {
                return "CANCELLED: Compute node command stopped.";
            }
            AuraVpsManager.appendTerminalLine("NODE ERROR: " + t.getMessage(), 2);
            return "ERROR: Compute node exec failed — " + t.getMessage();
        }
    }

    public static String execPythonSync(Context ctx, String nodeHint, String code, int timeoutSec) {
        return execPythonSync(ctx, nodeHint, code, timeoutSec, null);
    }

    public static String execPythonSync(Context ctx, String nodeHint, String code, int timeoutSec, AtomicBoolean externalCancel) {
        if (TextUtils.isEmpty(code)) return "ERROR: Python code is required.";
        int sec = Math.max(6, Math.min(50, timeoutSec > 0 ? timeoutSec : 45));
        String label = TextUtils.isEmpty(nodeHint) || "auto".equalsIgnoreCase(nodeHint) ? "CloudNode" : nodeHint;
        String firstLine = code.trim().split("\n")[0];
        if (firstLine.length() > 64) firstLine = firstLine.substring(0, 64) + "...";
        AuraVpsManager.appendTerminalLine("[" + label + " py] " + firstLine, 1);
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
                String err = res.optString("error", "Compute node Python execution failed");
                AuraVpsManager.appendTerminalLine("NODE ERROR: " + err, 2);
                return "ERROR: " + err;
            }
            String nodeName = res.optString("nodeName", label);
            String gpu = res.optString("nodeGpu", "");
            int exitCode = res.optInt("exitCode", 0);
            String stdout = res.optString("stdout", "");
            String stderr = res.optString("stderr", "");
            long ms = res.optLong("durationMs", 0L);

            if (!TextUtils.isEmpty(stdout)) AuraVpsManager.appendTerminalLine(stdout.trim(), 0);
            if (!TextUtils.isEmpty(stderr)) AuraVpsManager.appendTerminalLine(stderr.trim(), 2);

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
            if (callCancel.get() || (externalCancel != null && externalCancel.get())) {
                return "CANCELLED: Compute node Python stopped.";
            }
            AuraVpsManager.appendTerminalLine("NODE ERROR: " + t.getMessage(), 2);
            return "ERROR: Compute node Python failed — " + t.getMessage();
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
            JSONObject res = httpJson(ctx, "POST", "/nodes/upload", req, 48000, true, new AtomicBoolean(false));
            if (!res.optBoolean("ok", false)) {
                return "ERROR: " + res.optString("error", "Compute node upload failed");
            }
            String nodeName = res.optString("nodeName", "CloudNode");
            String resolved = res.optString("path", remotePath);
            AuraVpsManager.appendTerminalLine("[Node ↑ " + nodeName + "] " + localRelPath + " -> " + resolved, 3);
            return "Uploaded " + localRelPath + " (" + AuraCacheManager.formatBytes(raw.length) + ") -> " + nodeName + ":" + resolved;
        } catch (Throwable t) {
            return "ERROR: Compute node upload failed — " + t.getMessage();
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
        File tmp = null;
        try {
            JSONObject req = new JSONObject();
            req.put("node", TextUtils.isEmpty(nodeHint) ? "auto" : nodeHint.trim());
            req.put("remotePath", remotePath.trim());
            JSONObject res = httpJson(ctx, "POST", "/nodes/download", req, 48000, true, new AtomicBoolean(false));
            if (!res.optBoolean("ok", false)) {
                return "ERROR: " + res.optString("error", "Compute node download failed");
            }
            String b64 = res.optString("base64", "");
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
            String nodeName = res.optString("nodeName", "CloudNode");
            String resolved = res.optString("path", remotePath);
            AuraVpsManager.appendTerminalLine("[Node ↓ " + nodeName + "] " + resolved + " -> " + localRelPath, 3);
            return "Downloaded " + nodeName + ":" + resolved + " (" + AuraCacheManager.formatBytes(data.length) + ") -> " + localRelPath;
        } catch (Throwable t) {
            return "ERROR: Compute node download failed — " + t.getMessage();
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
