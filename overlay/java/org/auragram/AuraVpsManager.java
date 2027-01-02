package org.auragram;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Base64;

import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.ChannelSftp;
import com.jcraft.jsch.HostKey;
import com.jcraft.jsch.HostKeyRepository;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.Session;
import com.jcraft.jsch.UserInfo;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * AuraGram v40 Encrypted VPS / Instabox SSH + SFTP Manager & Live Terminal Engine.
 *
 * Uses com.github.mwiede:jsch (modern Ed25519/ECDSA/RSA-SHA2) for remote Linux VMs,
 * Instabox cloud sandboxes, and free cloud VPSes, plus local sh inside aura_workspace/.
 */
public final class AuraVpsManager {

    private static final String PREFS = "auragram_vps_manager";
    private static final String KEY_PROFILES_ENC = "profiles_enc_v1";
    private static final String KEY_DEFAULT_ID = "default_vps_id";
    private static final int MAX_OUTPUT_CHARS = 16000;
    private static final long MAX_SFTP_BYTES = 15L * 1024L * 1024L;
    private static final int MAX_TERM_LINES = 350;

    public static final String TARGET_LOCAL = "local";

    public static final class VpsProfile {
        public String id;
        public String name;
        public String host;
        public int port = 22;
        public String username = "root";
        public String authType = "password"; // "password" or "key"
        public String secret = "";           // password or PEM private key
        public String passphrase = "";       // optional key passphrase
        public String defaultDir = "";
        public String notes = "";
        public String hostKeyFingerprint = "";
        public long lastConnectedMs = 0L;
        public String lastStatus = "";

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("id", id);
                o.put("name", name);
                o.put("host", host);
                o.put("port", port);
                o.put("username", username);
                o.put("authType", authType);
                o.put("secret", secret);
                o.put("passphrase", passphrase);
                o.put("defaultDir", defaultDir);
                o.put("notes", notes);
                o.put("hostKeyFingerprint", hostKeyFingerprint);
                o.put("lastConnectedMs", lastConnectedMs);
                o.put("lastStatus", lastStatus);
            } catch (Throwable ignore) {
            }
            return o;
        }

        private static String optJsonStr(JSONObject o, String key, String def) {
            if (o == null || !o.has(key) || o.isNull(key)) return def;
            String v = o.optString(key, def);
            return v != null ? v : def;
        }

        public static VpsProfile fromJson(JSONObject o) {
            VpsProfile p = new VpsProfile();
            p.id = optJsonStr(o, "id", UUID.randomUUID().toString().substring(0, 8));
            p.name = optJsonStr(o, "name", "Linux VM");
            p.host = optJsonStr(o, "host", "");
            p.port = Math.max(1, Math.min(65535, o.optInt("port", 22)));
            p.username = optJsonStr(o, "username", "root");
            p.authType = "key".equalsIgnoreCase(optJsonStr(o, "authType", "password")) ? "key" : "password";
            p.secret = optJsonStr(o, "secret", "");
            p.passphrase = optJsonStr(o, "passphrase", "");
            p.defaultDir = optJsonStr(o, "defaultDir", "");
            p.notes = optJsonStr(o, "notes", "");
            p.hostKeyFingerprint = optJsonStr(o, "hostKeyFingerprint", "");
            p.lastConnectedMs = o.optLong("lastConnectedMs", 0L);
            p.lastStatus = optJsonStr(o, "lastStatus", "");
            return p;
        }
    }

    public static final class TermLine {
        public final String text;
        public final int kind; // 0=normal, 1=command, 2=error, 3=info

        public TermLine(String text, int kind) {
            this.text = text;
            this.kind = kind;
        }
    }

    public static final class TerminalSnapshot {
        public String targetId = TARGET_LOCAL;
        public String targetLabel = "Phone · sh";
        public boolean running;
        public String activeCommand = "";
        public List<TermLine> lines = new ArrayList<>();
    }

    public interface TerminalListener {
        void onTerminalUpdated(TerminalSnapshot snap);
    }

    private static final Object TERM_LOCK = new Object();
    private static final Object EXEC_LOCK = new Object();
    private static final List<TermLine> TERM_LINES = new ArrayList<>();
    private static final List<String> CMD_HISTORY = new ArrayList<>();
    private static final CopyOnWriteArrayList<TerminalListener> LISTENERS = new CopyOnWriteArrayList<>();
    private static volatile String ACTIVE_TARGET_ID = TARGET_LOCAL;
    private static volatile String ACTIVE_TARGET_LABEL = "Phone · sh";
    private static volatile boolean TERM_RUNNING = false;
    private static volatile String ACTIVE_COMMAND = "";
    private static volatile boolean NOTIFY_SCHEDULED = false;
    private static final AtomicReference<Process> ACTIVE_LOCAL_PROC = new AtomicReference<>(null);
    private static final AtomicReference<ChannelExec> ACTIVE_SSH_CHAN = new AtomicReference<>(null);
    private static final AtomicReference<Session> ACTIVE_SSH_SESS = new AtomicReference<>(null);
    private static volatile AtomicBoolean ACTIVE_USER_KILLED = null;
    private static final String KEYSTORE_ALIAS = "auragram_vps_aes_v2";

    private AuraVpsManager() {
    }

    // ---- AES-256-GCM Storage ----

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static byte[] deriveKey(Context ctx) {
        try {
            String aid = "";
            try {
                aid = Settings.Secure.getString(ctx.getContentResolver(), Settings.Secure.ANDROID_ID);
            } catch (Throwable ignore) {
            }
            String seed = "auragram_vps_v40:" + ctx.getPackageName() + ":" + (aid != null ? aid : "local");
            return MessageDigest.getInstance("SHA-256").digest(seed.getBytes(StandardCharsets.UTF_8));
        } catch (Throwable t) {
            byte[] b = new byte[32];
            for (int i = 0; i < 32; i++) b[i] = (byte) (i * 23 + 11);
            return b;
        }
    }

    private static String encrypt(Context ctx, String plain) {
        if (TextUtils.isEmpty(plain)) return "";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            return AuraSecretStore.encryptV2(KEYSTORE_ALIAS, plain);
        }
        try {
            byte[] iv = new byte[12];
            new SecureRandom().nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(deriveKey(ctx), "AES"), new GCMParameterSpec(128, iv));
            byte[] ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] out = new byte[iv.length + ct.length];
            System.arraycopy(iv, 0, out, 0, iv.length);
            System.arraycopy(ct, 0, out, iv.length, ct.length);
            return "v1:" + Base64.encodeToString(out, Base64.NO_WRAP);
        } catch (Throwable t) {
            return "";
        }
    }

    private static String decrypt(Context ctx, String enc) {
        if (TextUtils.isEmpty(enc)) return "";
        if (AuraSecretStore.isEncryptedV2(enc)) {
            return AuraSecretStore.decryptV2(KEYSTORE_ALIAS, enc);
        }
        if (!enc.startsWith("v1:")) return "";
        try {
            byte[] raw = Base64.decode(enc.substring(3), Base64.NO_WRAP);
            if (raw.length < 13) return "";
            byte[] iv = new byte[12];
            byte[] ct = new byte[raw.length - 12];
            System.arraycopy(raw, 0, iv, 0, 12);
            System.arraycopy(raw, 12, ct, 0, ct.length);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(deriveKey(ctx), "AES"), new GCMParameterSpec(128, iv));
            return new String(c.doFinal(ct), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return "";
        }
    }

    private static synchronized List<VpsProfile> loadProfilesOrNull(Context ctx) {
        try {
            String stored = prefs(ctx).getString(KEY_PROFILES_ENC, "");
            if (TextUtils.isEmpty(stored)) return new ArrayList<>();
            String raw = decrypt(ctx, stored);
            if (raw == null) return null;
            List<VpsProfile> list = new ArrayList<>();
            if (raw.isEmpty()) return list;
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null) list.add(VpsProfile.fromJson(o));
            }
            if (stored.startsWith("v1:") && !list.isEmpty()) {
                saveProfiles(ctx, list);
            }
            return list;
        } catch (Throwable ignore) {
            return new ArrayList<>();
        }
    }

    public static synchronized List<VpsProfile> loadProfiles(Context ctx) {
        List<VpsProfile> list = loadProfilesOrNull(ctx);
        return list != null ? list : new ArrayList<>();
    }

    public static synchronized boolean saveProfiles(Context ctx, List<VpsProfile> list) {
        try {
            if (list == null || list.isEmpty()) {
                prefs(ctx).edit().putString(KEY_PROFILES_ENC, "").apply();
                return true;
            }
            JSONArray arr = new JSONArray();
            for (VpsProfile p : list) arr.put(p.toJson());
            String enc = encrypt(ctx, arr.toString());
            if (TextUtils.isEmpty(enc)) return false;
            return prefs(ctx).edit().putString(KEY_PROFILES_ENC, enc).commit();
        } catch (Throwable ignore) {
            return false;
        }
    }

    public static synchronized void resetHostKey(Context ctx, String id) {
        if (TextUtils.isEmpty(id)) return;
        List<VpsProfile> list = loadProfilesOrNull(ctx);
        if (list == null) return;
        for (VpsProfile p : list) {
            if (id.equals(p.id)) {
                p.hostKeyFingerprint = "";
                saveProfiles(ctx, list);
                return;
            }
        }
    }

    private static synchronized void persistHostKey(Context ctx, String id, String fp) {
        if (TextUtils.isEmpty(id) || TextUtils.isEmpty(fp)) return;
        List<VpsProfile> list = loadProfilesOrNull(ctx);
        if (list == null) return;
        for (VpsProfile p : list) {
            if (id.equals(p.id)) {
                p.hostKeyFingerprint = fp;
                saveProfiles(ctx, list);
                return;
            }
        }
    }

    public static synchronized boolean upsertProfile(Context ctx, VpsProfile profile) {
        if (profile == null) return false;
        if (TextUtils.isEmpty(profile.id)) {
            profile.id = "vm_" + UUID.randomUUID().toString().substring(0, 8);
        }
        List<VpsProfile> list = loadProfilesOrNull(ctx);
        if (list == null) return false;
        boolean replaced = false;
        for (int i = 0; i < list.size(); i++) {
            if (profile.id.equals(list.get(i).id)) {
                list.set(i, profile);
                replaced = true;
                break;
            }
        }
        if (!replaced) list.add(profile);
        boolean ok = saveProfiles(ctx, list);
        if (ok && TextUtils.isEmpty(getDefaultProfileId(ctx))) {
            setDefaultProfileId(ctx, profile.id);
        }
        return ok;
    }

    private static synchronized void updateProfileStatusById(Context ctx, String id, long connectedMs, String status) {
        if (TextUtils.isEmpty(id)) return;
        List<VpsProfile> list = loadProfilesOrNull(ctx);
        if (list == null) return;
        boolean changed = false;
        for (VpsProfile p : list) {
            if (id.equals(p.id)) {
                if (connectedMs > 0) p.lastConnectedMs = connectedMs;
                if (status != null) p.lastStatus = status;
                changed = true;
                break;
            }
        }
        if (changed) saveProfiles(ctx, list);
    }

    public static synchronized void deleteProfile(Context ctx, String id) {
        List<VpsProfile> list = loadProfilesOrNull(ctx);
        if (list == null) return;
        for (int i = list.size() - 1; i >= 0; i--) {
            if (id != null && id.equals(list.get(i).id)) list.remove(i);
        }
        saveProfiles(ctx, list);
        if (id != null && id.equals(getDefaultProfileId(ctx))) {
            setDefaultProfileId(ctx, list.isEmpty() ? "" : list.get(0).id);
        }
        if (id != null && id.equals(ACTIVE_TARGET_ID)) {
            setActiveTarget(ctx, TARGET_LOCAL);
        }
    }

    public static String getDefaultProfileId(Context ctx) {
        return prefs(ctx).getString(KEY_DEFAULT_ID, "");
    }

    public static void setDefaultProfileId(Context ctx, String id) {
        prefs(ctx).edit().putString(KEY_DEFAULT_ID, id != null ? id : "").apply();
    }

    public static VpsProfile resolveProfile(Context ctx, String nameOrId) {
        List<VpsProfile> list = loadProfiles(ctx);
        if (list.isEmpty()) return null;
        if (!TextUtils.isEmpty(nameOrId)) {
            String q = nameOrId.trim().toLowerCase(Locale.US);
            for (VpsProfile p : list) {
                if (p.id.equalsIgnoreCase(q) || p.name.equalsIgnoreCase(q) || p.host.equalsIgnoreCase(q)) {
                    return p;
                }
            }
            for (VpsProfile p : list) {
                if (p.name.toLowerCase(Locale.US).contains(q) || p.host.toLowerCase(Locale.US).contains(q)) {
                    return p;
                }
            }
        }
        String defId = getDefaultProfileId(ctx);
        for (VpsProfile p : list) {
            if (p.id.equals(defId)) return p;
        }
        return list.get(0);
    }

    // ---- Terminal State & Listeners ----

    public static void addListener(TerminalListener l) {
        if (l != null && !LISTENERS.contains(l)) LISTENERS.add(l);
    }

    public static void removeListener(TerminalListener l) {
        if (l != null) LISTENERS.remove(l);
    }

    public static void setActiveTarget(Context ctx, String targetId) {
        if (TextUtils.isEmpty(targetId) || TARGET_LOCAL.equals(targetId)) {
            ACTIVE_TARGET_ID = TARGET_LOCAL;
            ACTIVE_TARGET_LABEL = "Phone · sh";
        } else if (AuraComputeNodeManager.isNodeTarget(targetId)) {
            String hint = AuraComputeNodeManager.extractNodeHint(targetId);
            AuraComputeNodeManager.NodeInfo node = AuraComputeNodeManager.findCachedNode(hint);
            ACTIVE_TARGET_ID = targetId;
            if (node != null) {
                ACTIVE_TARGET_LABEL = node.name + " · " + node.shortKindLabel();
            } else {
                ACTIVE_TARGET_LABEL = (TextUtils.isEmpty(hint) ? "Cloud Node" : hint) + " · Cloud";
            }
        } else {
            VpsProfile p = resolveProfile(ctx, targetId);
            if (p != null) {
                ACTIVE_TARGET_ID = p.id;
                ACTIVE_TARGET_LABEL = p.name + " · " + p.username + "@" + p.host;
            } else {
                ACTIVE_TARGET_ID = TARGET_LOCAL;
                ACTIVE_TARGET_LABEL = "Phone · sh";
            }
        }
        notifyTerminal();
    }

    public static TerminalSnapshot getTerminalSnapshot() {
        synchronized (TERM_LOCK) {
            TerminalSnapshot s = new TerminalSnapshot();
            s.targetId = ACTIVE_TARGET_ID;
            s.targetLabel = ACTIVE_TARGET_LABEL;
            s.running = TERM_RUNNING;
            s.activeCommand = ACTIVE_COMMAND;
            s.lines = new ArrayList<>(TERM_LINES);
            return s;
        }
    }

    public static List<String> getCommandHistory() {
        synchronized (TERM_LOCK) {
            return new ArrayList<>(CMD_HISTORY);
        }
    }

    public static void clearTerminal() {
        synchronized (TERM_LOCK) {
            TERM_LINES.clear();
        }
        notifyTerminal();
    }

    public static String getAllTerminalText() {
        synchronized (TERM_LOCK) {
            StringBuilder sb = new StringBuilder();
            for (TermLine l : TERM_LINES) {
                sb.append(l.text).append('\n');
            }
            return sb.toString();
        }
    }

    private static final java.util.regex.Pattern ANSI_CSI_RE = java.util.regex.Pattern.compile("\\u001B\\[[0-9;?]*[ -/]*[@-~]");
    private static final java.util.regex.Pattern ANSI_OSC_RE = java.util.regex.Pattern.compile("\\u001B\\][^\\u0007\\u001B]*(?:\\u0007|\\u001B\\\\)");

    public static void appendTerminalLine(String text, int kind) {
        if (text == null) return;
        String clean = ANSI_OSC_RE.matcher(text).replaceAll("");
        clean = ANSI_CSI_RE.matcher(clean).replaceAll("").replace("\r", "");
        String[] parts = clean.split("\n", -1);
        synchronized (TERM_LOCK) {
            for (String p : parts) {
                String bounded = p.length() > 2048 ? (p.substring(0, 2048) + "...") : p;
                TERM_LINES.add(new TermLine(bounded, kind));
            }
            while (TERM_LINES.size() > MAX_TERM_LINES) {
                TERM_LINES.remove(0);
            }
        }
        notifyTerminal();
    }

    private static void recordHistory(String cmd) {
        if (TextUtils.isEmpty(cmd)) return;
        synchronized (TERM_LOCK) {
            if (CMD_HISTORY.isEmpty() || !cmd.equals(CMD_HISTORY.get(CMD_HISTORY.size() - 1))) {
                CMD_HISTORY.add(cmd);
                if (CMD_HISTORY.size() > 60) CMD_HISTORY.remove(0);
            }
        }
    }

    private static void notifyTerminal() {
        notifyTerminalImmediate(false);
    }

    private static void notifyTerminalImmediate(boolean immediate) {
        if (immediate) {
            NOTIFY_SCHEDULED = false;
            final TerminalSnapshot snap = getTerminalSnapshot();
            AndroidUtilities.runOnUIThread(() -> {
                for (TerminalListener l : LISTENERS) {
                    try { l.onTerminalUpdated(snap); } catch (Throwable ignore) {}
                }
            });
            return;
        }
        if (NOTIFY_SCHEDULED) return;
        NOTIFY_SCHEDULED = true;
        AndroidUtilities.runOnUIThread(() -> {
            NOTIFY_SCHEDULED = false;
            final TerminalSnapshot snap = getTerminalSnapshot();
            for (TerminalListener l : LISTENERS) {
                try { l.onTerminalUpdated(snap); } catch (Throwable ignore) {}
            }
        }, 90);
    }

    private static void killProcess(Process p) {
        if (p == null) return;
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                p.destroyForcibly();
            } else {
                p.destroy();
            }
        } catch (Throwable ignore) {
        }
    }

    public static void killActiveCommand() {
        AuraComputeNodeManager.cancelActiveCommand();
        AtomicBoolean uk = ACTIVE_USER_KILLED;
        if (uk != null) uk.set(true);
        final Process p = ACTIVE_LOCAL_PROC.getAndSet(null);
        final ChannelExec ch = ACTIVE_SSH_CHAN.getAndSet(null);
        final Session s = ACTIVE_SSH_SESS.getAndSet(null);
        if (p != null || ch != null || s != null) {
            Thread t = new Thread(() -> {
                if (p != null) {
                    try { p.getInputStream().close(); } catch (Throwable ignore) {}
                    try { p.getErrorStream().close(); } catch (Throwable ignore) {}
                    killProcess(p);
                }
                if (ch != null) {
                    try { ch.disconnect(); } catch (Throwable ignore) {}
                }
                if (s != null) {
                    try { s.disconnect(); } catch (Throwable ignore) {}
                }
            }, "AuraKillCmd");
            t.setDaemon(true);
            t.start();
        }
        if (TERM_RUNNING) {
            TERM_RUNNING = false;
            ACTIVE_COMMAND = "";
            appendTerminalLine("^C [Command stopped]", 2);
            notifyTerminalImmediate(true);
        }
    }

    // ---- SSH2 Session Builder with Pre-Auth TOFU Host Key Pinning ----

    private static Session openSshSession(Context ctx, VpsProfile p, int connectTimeoutMs, boolean trackAsActive, boolean allowPersistHostKey) throws Exception {
        if (p == null || TextUtils.isEmpty(p.host)) {
            throw new Exception("VPS host is empty.");
        }
        final JSch jsch = new JSch();
        final String[] mismatchErr = new String[1];
        final String[] newlyPinnedFp = new String[1];
        final String expectedFp = p.hostKeyFingerprint != null ? p.hostKeyFingerprint.trim() : "";

        // Enforce TOFU host-key check DURING KEX before UserAuth sends any password/key.
        jsch.setHostKeyRepository(new HostKeyRepository() {
            @Override
            public int check(String host, byte[] key) {
                try {
                    HostKey hk = new HostKey(host, key);
                    String fp = hk.getFingerPrint(jsch);
                    if (TextUtils.isEmpty(fp)) return NOT_INCLUDED;
                    if (TextUtils.isEmpty(expectedFp)) {
                        newlyPinnedFp[0] = fp;
                        return OK;
                    }
                    if (expectedFp.equals(fp)) {
                        return OK;
                    }
                    mismatchErr[0] = "SSH host key mismatch for " + p.name
                            + " (expected " + expectedFp + ", got " + fp
                            + "). Connection aborted before authentication. If you rebuilt this VM, tap Reset Pinned Host Key in VPS & Cloud Nodes.";
                    return CHANGED;
                } catch (Throwable t) {
                    mismatchErr[0] = "SSH host key verification failed: " + t.getMessage();
                    return CHANGED;
                }
            }
            @Override public void add(HostKey hostkey, UserInfo ui) {}
            @Override public void remove(String host, String type) {}
            @Override public void remove(String host, String type, byte[] key) {}
            @Override public String getKnownHostsRepositoryID() { return "auragram-tofu"; }
            @Override public HostKey[] getHostKey() { return new HostKey[0]; }
            @Override public HostKey[] getHostKey(String host, String type) { return new HostKey[0]; }
        });

        if ("key".equalsIgnoreCase(p.authType)) {
            if (TextUtils.isEmpty(p.secret)) {
                throw new Exception("SSH private key is empty.");
            }
            byte[] prv = p.secret.trim().getBytes(StandardCharsets.UTF_8);
            byte[] pass = TextUtils.isEmpty(p.passphrase) ? null : p.passphrase.getBytes(StandardCharsets.UTF_8);
            jsch.addIdentity("aura_" + p.id, prv, null, pass);
        }
        Session session = jsch.getSession(
                TextUtils.isEmpty(p.username) ? "root" : p.username.trim(),
                p.host.trim(),
                p.port > 0 ? p.port : 22
        );
        if (!"key".equalsIgnoreCase(p.authType)) {
            final String pw = p.secret != null ? p.secret : "";
            session.setPassword(pw);
            session.setUserInfo(new AuraKbUserInfo(pw));
        }
        Properties cfg = new Properties();
        cfg.put("StrictHostKeyChecking", "yes");
        cfg.put("PreferredAuthentications", "key".equalsIgnoreCase(p.authType)
                ? "publickey,keyboard-interactive,password"
                : "password,keyboard-interactive,publickey");
        session.setConfig(cfg);
        session.setServerAliveInterval(15000);
        if (trackAsActive) ACTIVE_SSH_SESS.set(session);
        try {
            session.connect(connectTimeoutMs);
        } catch (Exception e) {
            if (trackAsActive) ACTIVE_SSH_SESS.compareAndSet(session, null);
            if (!TextUtils.isEmpty(mismatchErr[0])) {
                throw new Exception(mismatchErr[0]);
            }
            throw e;
        }
        if (allowPersistHostKey && !TextUtils.isEmpty(newlyPinnedFp[0]) && TextUtils.isEmpty(p.hostKeyFingerprint)) {
            p.hostKeyFingerprint = newlyPinnedFp[0];
            persistHostKey(ctx, p.id, newlyPinnedFp[0]);
        }
        return session;
    }

    // ---- Public Operations (Local Terminal + Remote SSH/SFTP) ----

    public static String runInTerminalSync(Context ctx, String targetId, String command, int timeoutSec) {
        if (TextUtils.isEmpty(command)) return "ERROR: Empty command.";
        recordHistory(command.trim());
        if (TextUtils.isEmpty(targetId) || TARGET_LOCAL.equals(targetId)) {
            return execLocalShell(ctx, command, timeoutSec);
        }
        if (AuraComputeNodeManager.isNodeTarget(targetId)) {
            synchronized (EXEC_LOCK) {
                String hint = AuraComputeNodeManager.extractNodeHint(targetId);
                ACTIVE_TARGET_ID = targetId;
                AuraComputeNodeManager.NodeInfo n = AuraComputeNodeManager.findCachedNode(hint);
                ACTIVE_TARGET_LABEL = n != null ? (n.name + " · " + n.shortKindLabel()) : (hint + " · Cloud");
                TERM_RUNNING = true;
                ACTIVE_COMMAND = command;
                notifyTerminalImmediate(true);
                try {
                    return AuraComputeNodeManager.execCommandSync(ctx, hint, command, timeoutSec);
                } finally {
                    TERM_RUNNING = false;
                    ACTIVE_COMMAND = "";
                    notifyTerminalImmediate(true);
                }
            }
        }
        return execSshCommand(ctx, targetId, command, timeoutSec);
    }

    public static String execLocalShell(Context ctx, String command, int timeoutSec) {
        return execLocalShell(ctx, command, timeoutSec, null);
    }

    public static String execLocalShell(Context ctx, String command, int timeoutSec, AtomicBoolean cancelled) {
        synchronized (EXEC_LOCK) {
            if (cancelled != null && cancelled.get()) {
                return "[Command stopped]";
            }
            ACTIVE_TARGET_ID = TARGET_LOCAL;
            ACTIVE_TARGET_LABEL = "Phone · sh";
            TERM_RUNNING = true;
            ACTIVE_COMMAND = command;
            appendTerminalLine("$ " + command, 1);
            notifyTerminalImmediate(true);

            StringBuilder out = new StringBuilder();
            Process proc = null;
            Thread killer = null;
            final AtomicBoolean done = new AtomicBoolean(false);
            final AtomicBoolean timedOut = new AtomicBoolean(false);
            final AtomicBoolean stopped = new AtomicBoolean(false);
            final AtomicBoolean userKilled = new AtomicBoolean(false);
            ACTIVE_USER_KILLED = userKilled;
            try {
                File wsDir = AuraAiWorkspace.getRoot(ctx);
                ProcessBuilder pb = new ProcessBuilder("/system/bin/sh", "-c", command);
                pb.directory(wsDir);
                pb.redirectErrorStream(true);
                proc = pb.start();
                try { proc.getOutputStream().close(); } catch (Throwable ignore) {}
                ACTIVE_LOCAL_PROC.set(proc);

                final Process runningProc = proc;
                final long deadlineMs = System.currentTimeMillis() + Math.max(5, Math.min(120, timeoutSec)) * 1000L;
                killer = new Thread(() -> {
                    try {
                        while (!done.get() && ACTIVE_LOCAL_PROC.get() == runningProc) {
                            if (cancelled != null && cancelled.get()) {
                                stopped.set(true);
                                break;
                            }
                            if (System.currentTimeMillis() >= deadlineMs) {
                                timedOut.set(true);
                                break;
                            }
                            Thread.sleep(120L);
                        }
                        if ((stopped.get() || timedOut.get()) && ACTIVE_LOCAL_PROC.get() == runningProc) {
                            try { runningProc.getInputStream().close(); } catch (Throwable ignore) {}
                            try { runningProc.getErrorStream().close(); } catch (Throwable ignore) {}
                            killProcess(runningProc);
                        }
                    } catch (InterruptedException ignore) {
                        Thread.currentThread().interrupt();
                    } catch (Throwable ignore) {
                    }
                }, "AuraTermKill");
                killer.setDaemon(true);
                killer.start();

                try (BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        appendTerminalLine(line, 0);
                        if (out.length() < MAX_OUTPUT_CHARS) {
                            out.append(line).append('\n');
                        }
                    }
                } catch (IOException readIo) {
                    // Preserve already captured stdout if killer/stop closed the stream
                }
                int code = -1;
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        if (proc.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)) {
                            code = proc.exitValue();
                        } else {
                            killProcess(proc);
                            if (proc.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)) {
                                code = proc.exitValue();
                            }
                        }
                    } else {
                        code = proc.waitFor();
                    }
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    stopped.set(true);
                }
                done.set(true);
                if (killer != null) killer.interrupt();
                if (userKilled.get() || stopped.get() || (cancelled != null && cancelled.get())) {
                    if (!userKilled.get()) appendTerminalLine("[Command stopped]", 2);
                    String txt = out.toString().trim();
                    return (TextUtils.isEmpty(txt) ? "" : (txt + "\n")) + "[Command stopped]";
                }
                if (timedOut.get()) {
                    appendTerminalLine("[Timed out]", 2);
                    String txt = out.toString().trim();
                    return (TextUtils.isEmpty(txt) ? "" : (txt + "\n")) + "[Timed out]";
                }
                if (code != 0) {
                    appendTerminalLine("[exit " + code + "]", 2);
                }
                String txt = out.toString().trim();
                return (TextUtils.isEmpty(txt) ? "(no output)" : txt) + "\n[exit=" + code + "]";
            } catch (Throwable t) {
                if (userKilled.get() || stopped.get() || (cancelled != null && cancelled.get())) {
                    String txt = out.toString().trim();
                    return (TextUtils.isEmpty(txt) ? "" : (txt + "\n")) + "[Command stopped]";
                }
                String errMsg = AuraUiHelper.friendlyNetworkError(t, "Command failed");
                appendTerminalLine("ERROR: " + errMsg, 2);
                String txt = out.toString().trim();
                return (TextUtils.isEmpty(txt) ? "" : (txt + "\n")) + "ERROR: " + errMsg;
            } finally {
                if (ACTIVE_USER_KILLED == userKilled) ACTIVE_USER_KILLED = null;
                done.set(true);
                if (killer != null) killer.interrupt();
                if (proc != null) {
                    try { killProcess(proc); } catch (Throwable ignore) {}
                }
                ACTIVE_LOCAL_PROC.compareAndSet(proc, null);
                TERM_RUNNING = false;
                ACTIVE_COMMAND = "";
                notifyTerminalImmediate(true);
            }
        }
    }

    public static String testConnection(Context ctx, String serverHint) {
        VpsProfile p = resolveProfile(ctx, serverHint);
        if (p == null) return "ERROR: No VPS / Instabox servers saved yet.";
        return testConnection(ctx, p, true);
    }

    public static String testConnection(Context ctx, VpsProfile p) {
        return testConnection(ctx, p, false);
    }

    private static String testConnection(Context ctx, VpsProfile p, boolean updateSavedStatus) {
        if (p == null) return "ERROR: Invalid VPS profile.";
        long t0 = System.currentTimeMillis();
        Session sess = null;
        ChannelExec ch = null;
        try {
            sess = openSshSession(ctx, p, 12000, false, updateSavedStatus);
            ch = (ChannelExec) sess.openChannel("exec");
            ch.setCommand("uname -srm && whoami && pwd");
            InputStream is = ch.getInputStream();
            ch.connect(8000);
            String res = readBounded(is, 2048, 8000, ch);
            long ms = System.currentTimeMillis() - t0;
            if (updateSavedStatus) {
                updateProfileStatusById(ctx, p.id, System.currentTimeMillis(), "Connected · " + ms + " ms");
            }
            return "CONNECTED (" + ms + " ms) -> " + p.name + " (" + p.username + "@" + p.host + ":" + p.port + ")\n" + res.trim();
        } catch (Throwable t) {
            String friendly = AuraUiHelper.friendlyNetworkError(t, "SSH connection failed");
            if (updateSavedStatus) {
                updateProfileStatusById(ctx, p.id, 0L, "Error: " + friendly);
            }
            return "ERROR: SSH connection failed for " + p.name + " — " + friendly;
        } finally {
            if (ch != null) try { ch.disconnect(); } catch (Throwable ignore) {}
            if (sess != null) try { sess.disconnect(); } catch (Throwable ignore) {}
        }
    }

    public static String execSshCommand(Context ctx, String serverHint, String command, int timeoutSec) {
        return execSshCommand(ctx, serverHint, command, timeoutSec, null);
    }

    public static String execSshCommand(Context ctx, String serverHint, String command, int timeoutSec, AtomicBoolean cancelled) {
        if (cancelled != null && cancelled.get()) return "[SSH command cancelled]";
        VpsProfile p = resolveProfile(ctx, serverHint);
        if (p == null) {
            return "ERROR: No VPS / Instabox servers configured. Add one in Aura AI Settings -> VPS & Instabox SSH.";
        }
        synchronized (EXEC_LOCK) {
            if (cancelled != null && cancelled.get()) return "[SSH command cancelled]";
            ACTIVE_TARGET_ID = p.id;
            ACTIVE_TARGET_LABEL = p.name + " · " + p.username + "@" + p.host;
            TERM_RUNNING = true;
            ACTIVE_COMMAND = command;
            appendTerminalLine("[" + p.name + "] $ " + command, 1);
            notifyTerminalImmediate(true);

            Session sess = null;
            ChannelExec ch = null;
            StringBuilder out = new StringBuilder();
            final AtomicBoolean timedOut = new AtomicBoolean(false);
            final AtomicBoolean wasCancelled = new AtomicBoolean(false);
            final AtomicBoolean userKilled = new AtomicBoolean(false);
            ACTIVE_USER_KILLED = userKilled;
            try {
                final Thread[] preCancelHolder = new Thread[1];
                final AtomicBoolean connectDone = new AtomicBoolean(false);
                if (cancelled != null) {
                    Thread pcw = new Thread(() -> {
                        try {
                            while (!connectDone.get()) {
                                if (userKilled.get() || cancelled.get()) {
                                    wasCancelled.set(true);
                                    Session s = ACTIVE_SSH_SESS.get();
                                    if (s != null) {
                                        try { s.disconnect(); } catch (Throwable ignore) {}
                                    }
                                    return;
                                }
                                Thread.sleep(150L);
                            }
                        } catch (InterruptedException ignore) {
                            Thread.currentThread().interrupt();
                        }
                    }, "AuraSshPreKill");
                    pcw.setDaemon(true);
                    preCancelHolder[0] = pcw;
                    pcw.start();
                }
                try {
                    sess = openSshSession(ctx, p, 14000, true, true);
                } finally {
                    connectDone.set(true);
                }
                ACTIVE_SSH_SESS.set(sess);
                if (userKilled.get() || (cancelled != null && cancelled.get())) {
                    return "[SSH command cancelled]";
                }
                ch = (ChannelExec) sess.openChannel("exec");
                ACTIVE_SSH_CHAN.set(ch);
                String fullCmd = command;
                if (!TextUtils.isEmpty(p.defaultDir)) {
                    String dir = p.defaultDir.trim();
                    String cdArg = dir.startsWith("~/") ? ("\"$HOME/\"" + shellQuote(dir.substring(2)))
                            : ("~".equals(dir) ? "\"$HOME\"" : shellQuote(dir));
                    fullCmd = "cd " + cdArg + " 2>/dev/null || true; " + command;
                }
                ch.setCommand(fullCmd);
                InputStream stdout = ch.getInputStream();
                InputStream stderr = ch.getErrStream();
                ch.connect(10000);

                final ChannelExec runningCh = ch;
                final Session runningSess = sess;
                final int limitSec = Math.max(8, Math.min(180, timeoutSec));
                Thread killer = new Thread(() -> {
                    long deadline = System.currentTimeMillis() + limitSec * 1000L;
                    try {
                        while (!runningCh.isClosed()) {
                            if (userKilled.get() || (cancelled != null && cancelled.get())) {
                                wasCancelled.set(true);
                                try { runningCh.disconnect(); } catch (Throwable ignore) {}
                                try { runningSess.disconnect(); } catch (Throwable ignore) {}
                                return;
                            }
                            long rem = deadline - System.currentTimeMillis();
                            if (rem <= 0) {
                                timedOut.set(true);
                                try { runningCh.disconnect(); } catch (Throwable ignore) {}
                                try { runningSess.disconnect(); } catch (Throwable ignore) {}
                                return;
                            }
                            Thread.sleep(Math.min(200L, rem));
                        }
                    } catch (InterruptedException ignore) {
                        Thread.currentThread().interrupt();
                    }
                }, "AuraSshKill");
                killer.setDaemon(true);
                killer.start();

                Thread errReader = new Thread(() -> {
                    try (BufferedReader br = new BufferedReader(new InputStreamReader(stderr, StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = br.readLine()) != null) {
                            appendTerminalLine(line, 2);
                            synchronized (out) {
                                if (out.length() < MAX_OUTPUT_CHARS) out.append(line).append('\n');
                            }
                        }
                    } catch (Throwable ignore) {
                    }
                }, "AuraSshErr");
                errReader.setDaemon(true);
                errReader.start();

                try (BufferedReader br = new BufferedReader(new InputStreamReader(stdout, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        appendTerminalLine(line, 0);
                        synchronized (out) {
                            if (out.length() < MAX_OUTPUT_CHARS) out.append(line).append('\n');
                        }
                    }
                } catch (IOException ioe) {
                    if (!wasCancelled.get() && !userKilled.get() && !timedOut.get()
                            && (cancelled == null || !cancelled.get())) {
                        throw ioe;
                    }
                }
                try { errReader.join(1500); } catch (InterruptedException ignore) { Thread.currentThread().interrupt(); }
                killer.interrupt();

                if (wasCancelled.get() || userKilled.get() || (cancelled != null && cancelled.get())) {
                    if (!userKilled.get()) {
                        appendTerminalLine("^C [SSH command cancelled]", 2);
                    }
                    return "[SSH command cancelled]";
                }
                if (timedOut.get()) {
                    appendTerminalLine("[Timed out after " + limitSec + "s]", 2);
                    synchronized (out) { out.append("\n[Timed out]"); }
                } else {
                    long waitEnd = System.currentTimeMillis() + 2000L;
                    while (!ch.isClosed() && System.currentTimeMillis() < waitEnd) {
                        try { Thread.sleep(25); } catch (InterruptedException ignore) { Thread.currentThread().interrupt(); break; }
                    }
                }
                int code = ch.getExitStatus();
                updateProfileStatusById(ctx, p.id, System.currentTimeMillis(), timedOut.get() ? "Timed out" : "Online");
                if (code > 0) appendTerminalLine("[exit " + code + "]", 2);
                String txt;
                synchronized (out) { txt = out.toString().trim(); }
                return "[" + p.name + " exit=" + code + "]\n" + (TextUtils.isEmpty(txt) ? "(no output)" : txt);
            } catch (Throwable t) {
                if (userKilled.get() || wasCancelled.get() || (cancelled != null && cancelled.get())) {
                    return "[SSH command cancelled]";
                }
                appendTerminalLine("SSH ERROR: " + AuraUiHelper.friendlyNetworkError(t, "Command failed"), 2);
                return "ERROR: SSH exec failed on " + p.name + " — " + AuraUiHelper.friendlyNetworkError(t, "Command failed");
            } finally {
                if (ACTIVE_USER_KILLED == userKilled) ACTIVE_USER_KILLED = null;
                ACTIVE_SSH_CHAN.compareAndSet(ch, null);
                ACTIVE_SSH_SESS.compareAndSet(sess, null);
                if (ch != null) try { ch.disconnect(); } catch (Throwable ignore) {}
                if (sess != null) try { sess.disconnect(); } catch (Throwable ignore) {}
                TERM_RUNNING = false;
                ACTIVE_COMMAND = "";
                notifyTerminalImmediate(true);
            }
        }
    }

    private static String expandRemotePath(ChannelSftp sftp, String rawPath) {
        String rp = rawPath.trim();
        if (rp.equals("~") || rp.startsWith("~/")) {
            try {
                String home = sftp.getHome();
                if (!TextUtils.isEmpty(home)) {
                    rp = rp.equals("~") ? home : (home + rp.substring(1));
                }
            } catch (Throwable ignore) {
            }
        }
        return rp;
    }

    private static void ensureRemoteParentDirs(ChannelSftp sftp, String remotePath) {
        int slash = remotePath.lastIndexOf('/');
        if (slash <= 0) return;
        String dir = remotePath.substring(0, slash);
        String[] parts = dir.split("/");
        StringBuilder cur = new StringBuilder(dir.startsWith("/") ? "/" : "");
        for (String part : parts) {
            if (TextUtils.isEmpty(part)) continue;
            if (cur.length() > 0 && cur.charAt(cur.length() - 1) != '/') cur.append('/');
            cur.append(part);
            try {
                sftp.stat(cur.toString());
            } catch (Throwable ignore) {
                try { sftp.mkdir(cur.toString()); } catch (Throwable ignore2) {}
            }
        }
    }

    public static String uploadFile(Context ctx, String serverHint, String localRelPath, String remotePath) {
        VpsProfile p = resolveProfile(ctx, serverHint);
        if (p == null) return "ERROR: No VPS / Instabox servers configured.";
        File local;
        try {
            local = AuraAiWorkspace.resolveSafe(ctx, localRelPath);
        } catch (Throwable e) {
            return "ERROR: Invalid workspace localPath: " + e.getMessage();
        }
        if (local == null || !local.exists() || !local.isFile()) {
            return "ERROR: Local workspace file not found: " + localRelPath;
        }
        if (local.length() > MAX_SFTP_BYTES) {
            return "ERROR: File exceeds 15 MB SFTP limit.";
        }
        if (TextUtils.isEmpty(remotePath)) return "ERROR: remotePath is required.";

        Session sess = null;
        ChannelSftp sftp = null;
        try {
            sess = openSshSession(ctx, p, 14000, false, true);
            sftp = (ChannelSftp) sess.openChannel("sftp");
            sftp.connect(10000);
            String resolvedRemote = expandRemotePath(sftp, remotePath);
            ensureRemoteParentDirs(sftp, resolvedRemote);
            try (FileInputStream fis = new FileInputStream(local)) {
                sftp.put(fis, resolvedRemote);
            }
            updateProfileStatusById(ctx, p.id, System.currentTimeMillis(), "Online");
            appendTerminalLine("[SFTP ↑ " + p.name + "] " + localRelPath + " -> " + resolvedRemote, 3);
            return "Uploaded " + localRelPath + " (" + AuraCacheManager.formatBytes(local.length()) + ") -> " + p.name + ":" + resolvedRemote;
        } catch (Throwable t) {
            return "ERROR: " + AuraUiHelper.friendlyNetworkError(t, "SFTP upload failed");
        } finally {
            if (sftp != null) try { sftp.disconnect(); } catch (Throwable ignore) {}
            if (sess != null) try { sess.disconnect(); } catch (Throwable ignore) {}
        }
    }

    public static String downloadFile(Context ctx, String serverHint, String remotePath, String localRelPath) {
        VpsProfile p = resolveProfile(ctx, serverHint);
        if (p == null) return "ERROR: No VPS / Instabox servers configured.";
        if (TextUtils.isEmpty(remotePath)) return "ERROR: remotePath is required.";
        File local;
        try {
            local = AuraAiWorkspace.resolveSafe(ctx, localRelPath);
        } catch (Throwable e) {
            return "ERROR: Invalid workspace localPath: " + e.getMessage();
        }
        if (local == null) return "ERROR: Invalid workspace localPath: " + localRelPath;
        if (local.isDirectory()) return "ERROR: localPath is a directory: " + localRelPath;

        Session sess = null;
        ChannelSftp sftp = null;
        File parent = local.getParentFile();
        File tmp = null;
        try {
            sess = openSshSession(ctx, p, 14000, false, true);
            sftp = (ChannelSftp) sess.openChannel("sftp");
            sftp.connect(10000);
            if (parent != null && !parent.exists()) parent.mkdirs();
            tmp = File.createTempFile("sftp_", ".tmp", parent != null ? parent : ctx.getCacheDir());
            String resolvedRemote = expandRemotePath(sftp, remotePath);
            long total = 0;
            try (InputStream is = sftp.get(resolvedRemote);
                 FileOutputStream fos = new FileOutputStream(tmp)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) != -1) {
                    total += n;
                    if (total > MAX_SFTP_BYTES) {
                        throw new Exception("Remote file exceeds 15 MB download cap.");
                    }
                    fos.write(buf, 0, n);
                }
            }
            if (!tmp.renameTo(local)) {
                try (FileInputStream fis = new FileInputStream(tmp); FileOutputStream fos = new FileOutputStream(local)) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = fis.read(buf)) != -1) fos.write(buf, 0, n);
                }
                tmp.delete();
            }
            updateProfileStatusById(ctx, p.id, System.currentTimeMillis(), "Online");
            appendTerminalLine("[SFTP ↓ " + p.name + "] " + resolvedRemote + " -> " + localRelPath, 3);
            return "Downloaded " + p.name + ":" + resolvedRemote + " (" + AuraCacheManager.formatBytes(total) + ") -> " + localRelPath;
        } catch (Throwable t) {
            return "ERROR: " + AuraUiHelper.friendlyNetworkError(t, "SFTP download failed");
        } finally {
            if (tmp != null && tmp.exists()) try { tmp.delete(); } catch (Throwable ignore) {}
            if (sftp != null) try { sftp.disconnect(); } catch (Throwable ignore) {}
            if (sess != null) try { sess.disconnect(); } catch (Throwable ignore) {}
        }
    }

    public static String describeServers(Context ctx) {
        List<VpsProfile> list = loadProfiles(ctx);
        String defId = getDefaultProfileId(ctx);
        if (list.isEmpty()) {
            return "No VPS / Instabox servers saved yet.\nAdd a free Linux VM (Instabox, cloud VPS, or home PC) in Aura AI Settings -> VPS / Instabox SSH.";
        }
        SimpleDateFormat sdf = new SimpleDateFormat("MMM dd HH:mm", Locale.US);
        StringBuilder sb = new StringBuilder();
        sb.append("Saved VPS / Cloud VMs (").append(list.size()).append("):\n");
        for (VpsProfile p : list) {
            sb.append("- ").append(p.name)
                    .append(p.id.equals(defId) ? " [DEFAULT]" : "")
                    .append(" (id=").append(p.id).append(") ")
                    .append(p.username).append("@").append(p.host).append(":").append(p.port)
                    .append(" · auth=").append(p.authType);
            if (p.lastConnectedMs > 0) {
                sb.append(" · last=").append(sdf.format(new Date(p.lastConnectedMs)));
            }
            if (!TextUtils.isEmpty(p.lastStatus)) {
                sb.append(" · ").append(p.lastStatus);
            }
            sb.append('\n');
        }
        return sb.toString().trim();
    }

    private static String readBounded(InputStream is, int maxBytes, int timeoutMs, ChannelExec ch) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[2048];
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline && baos.size() < maxBytes) {
            boolean readAny = false;
            while (is.available() > 0 && baos.size() < maxBytes) {
                int n = is.read(buf, 0, Math.min(buf.length, maxBytes - baos.size()));
                if (n <= 0) break;
                baos.write(buf, 0, n);
                readAny = true;
            }
            if (baos.size() >= maxBytes || (ch.isClosed() && !readAny && is.available() == 0)) break;
            try {
                Thread.sleep(40);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return new String(baos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static final class AuraKbUserInfo implements UserInfo, com.jcraft.jsch.UIKeyboardInteractive {
        private final String password;
        AuraKbUserInfo(String password) { this.password = password != null ? password : ""; }
        @Override public String getPassphrase() { return null; }
        @Override public String getPassword() { return password; }
        @Override public boolean promptPassword(String message) { return true; }
        @Override public boolean promptPassphrase(String message) { return false; }
        @Override public boolean promptYesNo(String message) { return false; }
        @Override public void showMessage(String message) {}
        @Override public String[] promptKeyboardInteractive(String destination, String name, String instruction, String[] prompt, boolean[] echo) {
            if (prompt != null && prompt.length == 1 && echo != null && echo.length == 1 && !echo[0]) {
                return new String[]{password};
            }
            return null;
        }
    }

    private static String shellQuote(String s) {
        return "'" + s.replace("'", "'\"'\"'") + "'";
    }
}
