package org.auragram;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.text.TextUtils;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.ApplicationLoader;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Sandboxed Aura AI Workspace (filesDir/aura_workspace/):
 * - File CRUD with unified diffs & 1-tap Undo snapshots (OpenCode / Antigravity style)
 * - Hybrid Shell: instant local Android sh + optional Google Colab / Cloud Shell / Termux Remote Bridge
 * - Hermes Persistent Memory (MEMORY.md & USER.md)
 * - Hermes Procedural Skills (skills/*.md)
 * - Free Web Search & Web Page Reader + Custom HTTP Webhook Plugins
 * - Mini App & Website Projects (projects/<name>/index.html)
 * - Scheduled /loop Automations
 */
public final class AuraAiWorkspace {

    private static final String PREFS = "auragram_ai_workspace";
    private static final String KEY_REMOTE_BRIDGE_URL = "remote_bridge_url";
    private static final Object FILE_LOCK = new Object();
    private static final SecureRandom RNG = new SecureRandom();
    private static final String KEY_REMOTE_BRIDGE_TOKEN = "remote_bridge_token";
    private static final String KEY_E2B_API_KEY = "e2b_api_key";
    private static final String KEY_MODAL_URL = "modal_sandbox_url";
    private static final String KEY_MODAL_TOKEN = "modal_sandbox_token";
    private static final String KEY_PLUGIN_WEB_SEARCH = "plugin_web_search";
    private static final String KEY_PLUGIN_WEB_FETCH = "plugin_web_fetch";
    private static final String KEY_CUSTOM_PLUGINS = "custom_plugins_v1";
    private static final String WS_KEY_ALIAS = "auragram_ws_aes_v2";
    private static final String KEY_DISABLED_SKILLS = "disabled_skills_v1";
    private static final String KEY_LOOPS = "loops_v1";
    private static final String KEY_LAST_UNDO_PATH = "last_undo_path";
    private static final String KEY_ACTIVE_WORKSPACE = "active_workspace_v1";
    private static final String KEY_SEEDED = "skills_seeded_v1";
    public static final String DEFAULT_WORKSPACE = "general";
    public static final int JOB_ID_LOOPS = 9430;
    private static final long MAX_WORKSPACE_EXPORT_BYTES = 15L * 1024L * 1024L;
    private static final long MAX_WORKSPACE_ZIP_ENTRY_BYTES = 2L * 1024L * 1024L;
    private static final int MAX_CLOUD_BUNDLE_FILE_BYTES = 128 * 1024;
    private static final int MAX_CLOUD_BUNDLE_RAW_BYTES = 1_200_000;
    private static final String[] EXPORTABLE_DIRS = new String[]{"projects", "skills", "memory", "sessions", "knowledge", "research", "triggers"};

    public static final class CustomPlugin {
        public String id;
        public String name;
        public String description;
        public String url; // supports {{query}} placeholder or POST JSON body
        public String method = "GET";
        public String headersJson = ""; // optional JSON object {"Authorization":"Bearer ...", "x-api-key":"..."}
        public String bodyTemplate = ""; // optional POST template with {{query}}
        public boolean enabled = true;

        public JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("name", name != null ? name : "");
            o.put("description", description != null ? description : "");
            o.put("url", url != null ? url : "");
            o.put("method", method != null ? method : "GET");
            o.put("headersJson", headersJson != null ? headersJson : "");
            o.put("bodyTemplate", bodyTemplate != null ? bodyTemplate : "");
            o.put("enabled", enabled);
            return o;
        }

        public static CustomPlugin fromJson(JSONObject o) {
            CustomPlugin p = new CustomPlugin();
            p.id = optJsonStr(o, "id", UUID.randomUUID().toString());
            p.name = optJsonStr(o, "name", "plugin");
            p.description = optJsonStr(o, "description", "");
            p.url = optJsonStr(o, "url", "");
            p.method = optJsonStr(o, "method", "GET");
            p.headersJson = optJsonStr(o, "headersJson", "");
            p.bodyTemplate = optJsonStr(o, "bodyTemplate", "");
            p.enabled = o.optBoolean("enabled", true);
            return p;
        }
    }

    public static final class LoopTask {
        public String id;
        public String name = "";
        public String prompt;
        public int intervalMinutes;
        public long lastRunMs;
        public boolean enabled = true;
        public String lastRunStatus = "";
        public String lastRunOutput = "";
        public int runCount = 0;
        public boolean notifyOnComplete = true;
        public String workspace = "";

        public JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("name", name != null ? name : "");
            o.put("prompt", prompt != null ? prompt : "");
            o.put("intervalMinutes", intervalMinutes);
            o.put("lastRunMs", lastRunMs);
            o.put("enabled", enabled);
            o.put("lastRunStatus", lastRunStatus != null ? lastRunStatus : "");
            o.put("lastRunOutput", lastRunOutput != null ? lastRunOutput : "");
            o.put("runCount", runCount);
            o.put("notifyOnComplete", notifyOnComplete);
            o.put("workspace", workspace != null ? workspace : "");
            return o;
        }

        public static LoopTask fromJson(JSONObject o) {
            LoopTask t = new LoopTask();
            t.id = optJsonStr(o, "id", UUID.randomUUID().toString());
            t.name = optJsonStr(o, "name", "");
            t.prompt = optJsonStr(o, "prompt", "");
            t.intervalMinutes = Math.max(5, o.optInt("intervalMinutes", 60));
            t.lastRunMs = o.optLong("lastRunMs", 0L);
            t.enabled = o.optBoolean("enabled", true);
            t.lastRunStatus = optJsonStr(o, "lastRunStatus", "");
            t.lastRunOutput = optJsonStr(o, "lastRunOutput", "");
            t.runCount = o.optInt("runCount", 0);
            t.notifyOnComplete = o.optBoolean("notifyOnComplete", true);
            t.workspace = optJsonStr(o, "workspace", "");
            return t;
        }
    }

    public static final class EditResult {
        public final boolean ok;
        public final String message;
        public final String diff;
        public final String relPath;

        public EditResult(boolean ok, String message, String diff, String relPath) {
            this.ok = ok;
            this.message = message;
            this.diff = diff != null ? diff : "";
            this.relPath = relPath != null ? relPath : "";
        }
    }

    private AuraAiWorkspace() {
    }

    private static Context app(Context ctx) {
        return ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
    }

    private static SharedPreferences prefs(Context ctx) {
        Context c = app(ctx);
        return c != null ? c.getSharedPreferences(PREFS, Context.MODE_PRIVATE) : null;
    }

    public static File getRoot(Context ctx) {
        File base = new File(app(ctx).getFilesDir(), "aura_workspace");
        if (!base.exists()) base.mkdirs();
        new File(base, "projects").mkdirs();
        new File(base, "memory").mkdirs();
        new File(base, "skills").mkdirs();
        new File(base, "sessions").mkdirs();
        new File(base, ".undo").mkdirs();
        ensureSeeded(ctx, base);
        return base;
    }

    private static synchronized void ensureSeeded(Context ctx, File base) {
        SharedPreferences p = prefs(ctx);
        if (p == null || p.getBoolean(KEY_SEEDED, false)) return;
        File mem = new File(base, "memory/MEMORY.md");
        if (!mem.exists()) {
            writeTextRaw(mem, "# Aura AI Memory\n\n- Phone profile: Low-RAM Android device running AuraGram.\n");
        }
        File usr = new File(base, "memory/USER.md");
        if (!usr.exists()) {
            writeTextRaw(usr, "# User Preferences\n\n- Prefer concise, plain-language answers.\n- Prefer clean light UI without emojis.\n");
        }
        File s1 = new File(base, "skills/mini_app_builder.md");
        if (!s1.exists()) {
            writeTextRaw(s1, "# Mini App & Website Builder\nWhen asked to build a web app or Telegram Mini App:\n1. Create a self-contained mobile-first `projects/<slug>/index.html` using clean HTML/CSS/JS.\n2. Support `window.Telegram?.WebApp` theme params and buttons when building Mini Apps.\n3. Avoid external CDN dependencies that might fail offline unless requested.\n4. Call `preview_open` with the project path so the user can test it live immediately.\n");
        }
        File s2 = new File(base, "skills/telegram_manager.md");
        if (!s2.exists()) {
            writeTextRaw(s2, "# Telegram Account & Chat Manager\nWhen asked about chats, unread messages, or accounts:\n1. Call `tg_list_chats` or `tg_search_messages` to inspect real live data.\n2. Summarize clearly by sender and urgency.\n3. Use `aura_vault_list` for multi-account status and `aura_clean_cache` for storage optimization.\n");
        }
        File s3 = new File(base, "skills/research_assistant.md");
        if (!s3.exists()) {
            writeTextRaw(s3, "# Web Research Assistant\nWhen asked for current news, docs, or facts:\n1. Use `web_search` first and `web_fetch` on key URLs to verify facts.\n2. Give a concise, structured summary with source links.\n");
        }
        p.edit().putBoolean(KEY_SEEDED, true).apply();
    }

    private static String friendlyWsError(Throwable e, String fallback) {
        if (e instanceof SecurityException && !TextUtils.isEmpty(e.getMessage())) {
            return e.getMessage();
        }
        return AuraUiHelper.friendlyNetworkError(e, fallback);
    }

    // ---- Safe path resolver (strictly confined inside aura_workspace/) ----
    public static File resolveSafe(Context ctx, String relPath) throws Exception {
        File root = getRoot(ctx).getCanonicalFile();
        String clean = (relPath == null ? "" : relPath).replace('\\', '/').trim();
        while (clean.startsWith("/")) clean = clean.substring(1);
        File target = clean.isEmpty() ? root : new File(root, clean).getCanonicalFile();
        String rootPath = root.getPath();
        String targetPath = target.getPath();
        if (!targetPath.equals(rootPath) && !targetPath.startsWith(rootPath + File.separator)) {
            throw new SecurityException("Path escapes workspace: " + relPath);
        }
        return target;
    }

    public static String listFiles(Context ctx, String relDir) {
        try {
            File dir = resolveSafe(ctx, relDir);
            if (!dir.exists()) return "Directory not found: " + relDir;
            File[] kids = dir.listFiles();
            if (kids == null || kids.length == 0) return "(empty)";
            Arrays.sort(kids, (a, b) -> {
                if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
                return a.getName().compareToIgnoreCase(b.getName());
            });
            StringBuilder sb = new StringBuilder();
            for (File f : kids) {
                if (f.getName().startsWith(".")) continue;
                sb.append(f.isDirectory() ? "[DIR]  " : "[FILE] ")
                        .append(f.getName());
                if (f.isFile()) {
                    sb.append(" (").append(AuraCacheManager.formatBytes(f.length())).append(")");
                }
                sb.append("\n");
            }
            return sb.length() > 0 ? sb.toString().trim() : "(empty)";
        } catch (Throwable e) {
            return "Error: " + friendlyWsError(e, "Could not list directory.");
        }
    }

    public static String readFile(Context ctx, String relPath) {
        try {
            File f = resolveSafe(ctx, relPath);
            if (!f.exists() || !f.isFile()) return "File not found: " + relPath;
            if (f.length() > 262_144) {
                return readTextRaw(f, 262_144) + "\n... [truncated at 256 KB]";
            }
            return readTextRaw(f, 262_144);
        } catch (Throwable e) {
            return "Error: " + friendlyWsError(e, "Could not read file.");
        }
    }

    public static EditResult writeFile(Context ctx, String relPath, String content) {
        return writeFileInternal(ctx, relPath, content, true);
    }

    public static EditResult writeFileInternal(Context ctx, String relPath, String content, boolean recordUndo) {
        synchronized (FILE_LOCK) {
            try {
                File f = resolveSafe(ctx, relPath);
                if (f.exists() && f.isDirectory()) {
                    return new EditResult(false, "Write failed: Target path is a directory: " + relPath, "", relPath);
                }
                String oldText = f.exists() && f.isFile() ? readTextRaw(f, 524_288) : null;
                String normalized = content != null ? content : "";
                writeTextRawStrict(f, normalized);
                if (recordUndo) {
                    saveUndoSnapshot(ctx, relPath, oldText);
                }
                String diff = buildSimpleDiff(relPath, oldText, normalized);
                return new EditResult(true, "Saved " + relPath + " (" + normalized.length() + " chars)", diff, relPath);
            } catch (Throwable e) {
                return new EditResult(false, "Write failed: " + friendlyWsError(e, "Could not write file."), "", relPath);
            }
        }
    }

    public static EditResult editFile(Context ctx, String relPath, String target, String replacement) {
        synchronized (FILE_LOCK) {
            try {
                File f = resolveSafe(ctx, relPath);
                if (!f.exists() || !f.isFile()) {
                    return new EditResult(false, "File not found: " + relPath, "", relPath);
                }
                if (f.length() > 524_288) {
                    return new EditResult(false, "File too large for in-place edit (>512 KB): " + relPath, "", relPath);
                }
                String oldText = readTextRaw(f, 524_288);
                int idx = -1;
                int matchLen = 0;
                if (!TextUtils.isEmpty(target)) {
                    idx = oldText.indexOf(target);
                    if (idx >= 0) {
                        matchLen = target.length();
                    } else if (oldText.contains("\r\n")) {
                        String normTarget = target.replace("\r\n", "\n").replace("\n", "\r\n");
                        idx = oldText.indexOf(normTarget);
                        if (idx >= 0) matchLen = normTarget.length();
                    }
                }
                if (idx < 0) {
                    return new EditResult(false, "Target snippet not found in " + relPath, "", relPath);
                }
                String rep = replacement != null ? replacement : "";
                if (oldText.contains("\r\n") && rep.contains("\n") && !rep.contains("\r\n")) {
                    rep = rep.replace("\n", "\r\n");
                }
                String updated = oldText.substring(0, idx) + rep + oldText.substring(idx + matchLen);
                writeTextRawStrict(f, updated);
                saveUndoSnapshot(ctx, relPath, oldText);
                String diff = buildSimpleDiff(relPath, oldText, updated);
                return new EditResult(true, "Updated " + relPath, diff, relPath);
            } catch (Throwable e) {
                return new EditResult(false, "Edit failed: " + friendlyWsError(e, "Could not edit file."), "", relPath);
            }
        }
    }

    public static String deleteFile(Context ctx, String relPath) {
        synchronized (FILE_LOCK) {
            try {
                File root = getRoot(ctx).getCanonicalFile();
                File f = resolveSafe(ctx, relPath);
                if (f.equals(root)) {
                    return "Refused: cannot delete protected workspace root directory.";
                }
                if (f.getParentFile() != null && f.getParentFile().equals(root) && f.isDirectory()) {
                    String dn = f.getName();
                    if ("projects".equals(dn) || "skills".equals(dn) || "memory".equals(dn)
                            || "knowledge".equals(dn) || "sessions".equals(dn)) {
                        return "Refused: cannot delete protected system folder '" + dn + "'.";
                    }
                }
                if (!f.exists()) return "Not found: " + relPath;
                if (f.isFile() && !isLikelyBinaryFile(f.getName()) && f.length() <= 524_288L) {
                    String snap = readTextRaw(f, 262_144);
                    if (snap.indexOf('\0') < 0) {
                        saveUndoSnapshot(ctx, relPath, snap);
                    }
                }
                deleteRecursive(f);
                return "Deleted " + relPath;
            } catch (Throwable e) {
                return "Delete failed: " + friendlyWsError(e, "Could not delete file.");
            }
        }
    }

    private static void saveUndoSnapshot(Context ctx, String relPath, String oldContent) {
        synchronized (FILE_LOCK) {
            try {
                File undoDir = new File(getRoot(ctx), ".undo");
                undoDir.mkdirs();
                File snap = new File(undoDir, "last_snapshot.txt");
                File meta = new File(undoDir, "last_meta.txt");
                writeTextRaw(meta, (oldContent == null ? "NEW:" : "MOD:") + relPath);
                writeTextRaw(snap, oldContent != null ? oldContent : "");
                SharedPreferences p = prefs(ctx);
                if (p != null) p.edit().putString(KEY_LAST_UNDO_PATH, relPath).apply();
            } catch (Throwable ignore) {
            }
        }
    }

    public static String getLastUndoRelPath(Context ctx) {
        SharedPreferences p = prefs(ctx);
        return p != null ? p.getString(KEY_LAST_UNDO_PATH, "") : "";
    }

    public static String undoLastEdit(Context ctx) {
        synchronized (FILE_LOCK) {
            try {
                File undoDir = new File(getRoot(ctx), ".undo");
                File meta = new File(undoDir, "last_meta.txt");
                File snap = new File(undoDir, "last_snapshot.txt");
                if (!meta.exists()) return "Nothing to undo.";
                String m = readTextRaw(meta, 4096).trim();
                boolean wasNew = m.startsWith("NEW:");
                boolean wasMod = m.startsWith("MOD:");
                if (!wasNew && !wasMod) return "Nothing to undo.";
                String rel = m.substring(4);
                File target = resolveSafe(ctx, rel);
                SharedPreferences p = prefs(ctx);
                if (wasNew) {
                    if (target.exists()) target.delete();
                    meta.delete();
                    if (p != null) p.edit().remove(KEY_LAST_UNDO_PATH).apply();
                    return "Reverted (removed newly created file): " + rel;
                } else {
                    String prev = readTextRaw(snap, 524_288);
                    writeTextRawStrict(target, prev);
                    meta.delete();
                    if (p != null) p.edit().remove(KEY_LAST_UNDO_PATH).apply();
                    return "Restored previous version of: " + rel;
                }
            } catch (Throwable e) {
                return "Undo failed: " + friendlyWsError(e, "Could not undo last edit.");
            }
        }
    }

    public static String readFileRange(Context ctx, String relPath, int startLine, int endLine) {
        String full = readFile(ctx, relPath);
        if (full.startsWith("File not found") || full.startsWith("Error:")) return full;
        if (startLine <= 0 && endLine <= 0) return full;
        if (startLine > 0 && endLine > 0 && startLine > endLine) {
            return "ERROR: Invalid line range (startLine " + startLine + " > endLine " + endLine + ").";
        }
        String[] lines = full.split("\n", -1);
        int s = Math.max(1, startLine > 0 ? startLine : 1);
        int e = Math.min(lines.length, endLine > 0 ? endLine : lines.length);
        if (s > lines.length) return "(empty range: file has " + lines.length + " lines)";
        if (s > e) return "ERROR: Invalid line range (startLine " + s + " > endLine " + e + ").";
        StringBuilder sb = new StringBuilder();
        for (int i = s; i <= e; i++) {
            sb.append(i).append(": ").append(lines[i - 1]);
            if (i < e) sb.append('\n');
        }
        return sb.toString();
    }

    public static String fileGrep(Context ctx, String query, String relDir, int maxResults) {
        if (TextUtils.isEmpty(query)) return "ERROR: Provide a non-empty search query.";
        try {
            String dirStr = relDir != null ? relDir.trim().replace('\\', '/') : "";
            File base = resolveSafe(ctx, dirStr);
            if (!base.exists()) return "Directory or file not found: " + relDir;
            File root = getRoot(ctx).getCanonicalFile();
            boolean skipSessions = dirStr.isEmpty()
                    || (!dirStr.equals("sessions") && !dirStr.startsWith("sessions/")
                    && !dirStr.equals(".sessions") && !dirStr.startsWith(".sessions/")
                    && !dirStr.contains("/sessions"));
            int cap = Math.max(1, Math.min(100, maxResults > 0 ? maxResults : 40));
            String qLow = query.toLowerCase(Locale.US);
            StringBuilder sb = new StringBuilder();
            int[] hits = new int[]{0};
            grepWalk(root, base, qLow, skipSessions, sb, hits, cap);
            if (hits[0] == 0) return "No matches for \"" + query + "\".";
            if (hits[0] >= cap) sb.append("\n... [capped at ").append(cap).append(" matches]");
            return sb.toString().trim();
        } catch (Throwable e) {
            return "ERROR: file_grep failed: " + friendlyWsError(e, "Search failed.");
        }
    }

    private static void grepWalk(File root, File f, String qLow, boolean skipSessions, StringBuilder out, int[] hits, int cap) {
        grepWalk(root, f, qLow, skipSessions, out, hits, cap, 0);
    }

    private static void grepWalk(File root, File f, String qLow, boolean skipSessions, StringBuilder out, int[] hits, int cap, int depth) {
        if (depth > 16 || hits[0] >= cap || f == null || !f.exists()) return;
        String name = f.getName();
        if (name.startsWith(".")) return;
        String cp;
        String rp = root.getPath();
        try {
            cp = f.getCanonicalPath();
            if (!cp.equals(rp) && !cp.startsWith(rp.endsWith(File.separator) ? rp : (rp + File.separator))) {
                return;
            }
        } catch (Throwable ignore) {
            return;
        }
        if (f.isDirectory()) {
            if (skipSessions && ("sessions".equals(name) || ".sessions".equals(name))) return;
            File[] kids = f.listFiles();
            if (kids == null) return;
            for (File k : kids) {
                grepWalk(root, k, qLow, skipSessions, out, hits, cap, depth + 1);
                if (hits[0] >= cap) return;
            }
            return;
        }
        if (isLikelyBinaryFile(name) || f.length() > 262_144L) return;
        String txt = readTextRaw(f, 262_144);
        if (txt.indexOf('\0') >= 0) return;
        String rel = cp.startsWith(rp + File.separator) ? cp.substring(rp.length() + 1).replace('\\', '/') : name;
        String[] lines = txt.split("\n", -1);
        for (int i = 0; i < lines.length && hits[0] < cap; i++) {
            if (lines[i].toLowerCase(Locale.US).contains(qLow)) {
                String sn = lines[i].trim();
                if (sn.length() > 140) sn = sn.substring(0, 140) + "...";
                out.append(rel).append(':').append(i + 1).append(": ").append(sn).append('\n');
                hits[0]++;
            }
        }
    }

    public static String buildSimpleDiff(String relPath, String before, String after) {
        StringBuilder sb = new StringBuilder();
        sb.append("--- ").append(relPath).append("\n");
        if (before == null) {
            String[] lines = after.split("\n");
            int limit = Math.min(lines.length, 18);
            for (int i = 0; i < limit; i++) sb.append("+ ").append(lines[i]).append("\n");
            if (lines.length > limit) sb.append("+ ... (").append(lines.length - limit).append(" more lines)");
            return sb.toString().trim();
        }
        String[] a = before.split("\n", -1);
        String[] b = after.split("\n", -1);
        int pre = 0;
        int minLen = Math.min(a.length, b.length);
        while (pre < minLen && TextUtils.equals(a[pre], b[pre])) pre++;
        int suf = 0;
        while (suf < (minLen - pre) && TextUtils.equals(a[a.length - 1 - suf], b[b.length - 1 - suf])) suf++;
        int aEnd = a.length - suf;
        int bEnd = b.length - suf;
        int shown = 0;
        for (int i = pre; i < aEnd && shown < 16; i++) {
            sb.append("- ").append(a[i]).append("\n");
            shown++;
        }
        for (int i = pre; i < bEnd && shown < 24; i++) {
            sb.append("+ ").append(b[i]).append("\n");
            shown++;
        }
        if (aEnd - pre > 16 || bEnd - pre > 8) {
            sb.append("... (trimmed)\n");
        }
        if (shown == 0) sb.append("(no line changes)");
        return sb.toString().trim();
    }

    // ---- Hybrid Shell (Local Android sh + Optional Colab / Cloud Shell / Termux Remote Bridge) ----
    public static String getRemoteBridgeUrl(Context ctx) {
        SharedPreferences p = prefs(ctx);
        return p != null ? p.getString(KEY_REMOTE_BRIDGE_URL, "") : "";
    }

    public static String getRemoteBridgeToken(Context ctx) {
        String v = AuraSecretStore.readPrefSecret(prefs(ctx), KEY_REMOTE_BRIDGE_TOKEN, WS_KEY_ALIAS);
        return v != null ? v : "";
    }

    public static String getE2bApiKey(Context ctx) {
        String v = AuraSecretStore.readPrefSecret(prefs(ctx), KEY_E2B_API_KEY, WS_KEY_ALIAS);
        return v != null ? v : "";
    }

    public static void setE2bApiKey(Context ctx, String key) {
        AuraSecretStore.writePrefSecret(prefs(ctx), KEY_E2B_API_KEY, WS_KEY_ALIAS, key != null ? key.trim() : "");
    }

    public static String getModalSandboxUrl(Context ctx) {
        SharedPreferences p = prefs(ctx);
        return p != null ? p.getString(KEY_MODAL_URL, "") : "";
    }

    public static String getModalSandboxToken(Context ctx) {
        String v = AuraSecretStore.readPrefSecret(prefs(ctx), KEY_MODAL_TOKEN, WS_KEY_ALIAS);
        return v != null ? v : "";
    }

    public static void setModalSandbox(Context ctx, String url, String token) {
        SharedPreferences p = prefs(ctx);
        if (p != null) {
            p.edit().putString(KEY_MODAL_URL, url != null ? url.trim() : "").apply();
            AuraSecretStore.writePrefSecret(p, KEY_MODAL_TOKEN, WS_KEY_ALIAS, token != null ? token.trim() : "");
        }
    }

    public static String getModalBridgeScript() {
        return "# Save as aura_modal_bridge.py and run: modal deploy aura_modal_bridge.py ($30/mo free):\n"
                + "import modal, subprocess, os\n"
                + "from fastapi import Header\n"
                + "app = modal.App('auragram-sandbox')\n"
                + "image = modal.Image.debian_slim().pip_install('fastapi[standard]')\n"
                + "@app.function(image=image, timeout=60)\n"
                + "@modal.fastapi_endpoint(method='POST')\n"
                + "def run_cmd(item: dict, authorization: str = Header(default='')):\n"
                + "    secret = os.environ.get('AURA_TOKEN', '')\n"
                + "    if secret and authorization != f'Bearer {secret}':\n"
                + "        return {'exitCode': 401, 'output': 'Unauthorized'}\n"
                + "    cmd = str((item or {}).get('cmd', ''))\n"
                + "    try:\n"
                + "        p = subprocess.run(cmd, shell=True, capture_output=True, text=True, timeout=45)\n"
                + "        return {'exitCode': p.returncode, 'output': (p.stdout + p.stderr)[:60000]}\n"
                + "    except subprocess.TimeoutExpired:\n"
                + "        return {'exitCode': 124, 'output': 'Command timed out (45s)'}\n";
    }

    /**
     * Executes Python, JS, or Bash inside a free cloud sandbox (Modal $30/mo, E2B $100 credit, or Remote Bridge).
     */
    public static String runCloudSandbox(Context ctx, String code, String language, String provider, AtomicBoolean cancelled) {
        if (TextUtils.isEmpty(code)) return "ERROR: Code is required.";
        if (cancelled != null && cancelled.get()) return "[Cloud Sandbox cancelled]";

        String lang = !TextUtils.isEmpty(language) ? language.trim().toLowerCase(Locale.US) : "python";
        boolean isCompiledLang = "cpp".equals(lang) || "c++".equals(lang) || "java".equals(lang);
        String cmd;
        if ("bash".equals(lang) || "sh".equals(lang) || "shell".equals(lang)) {
            cmd = code;
        } else {
            String b64 = Base64.encodeToString(code.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
            if ("js".equals(lang) || "javascript".equals(lang) || "node".equals(lang)) {
                cmd = "node -e \"eval(Buffer.from('" + b64 + "','base64').toString('utf8'))\"";
            } else {
                cmd = "python3 -c \"import base64; exec(base64.b64decode('" + b64 + "').decode('utf-8'))\"";
            }
        }

        String mode = !TextUtils.isEmpty(provider) ? provider.trim().toLowerCase(Locale.US) : "auto";
        if (isCompiledLang && ("modal".equals(mode) || "e2b".equals(mode) || "bridge".equals(mode))) {
            return "ERROR: Language '" + lang + "' is not supported by " + mode + " sandbox; use provider='onlinecompiler' or 'auto'.";
        }
        if ("node".equals(mode) || "colab".equals(mode) || "cloud_shell".equals(mode) || "auto".equals(mode)) {
            String hint = "node".equals(mode) ? "auto" : mode;
            String nodeRes = AuraComputeNodeManager.tryAutoSandboxSync(ctx, hint, code, lang, cancelled);
            if (nodeRes != null && (!nodeRes.startsWith("ERROR:") || !"auto".equals(mode))) {
                return nodeRes;
            }
            if (!"auto".equals(mode)) {
                return "ERROR: No matching online Cloud Compute Node (" + mode + "). Open Aura AI Settings -> VPS & Cloud Nodes -> 1-Line Connect to link Google Colab, Cloud Shell, or a VPS.";
            }
        }
        String modalUrl = getModalSandboxUrl(ctx);
        String modalTok = getModalSandboxToken(ctx);
        String e2bKey = getE2bApiKey(ctx);
        String ocKey = AuraBuiltInPlugins.getOnlineCompilerApiKey(ctx);
        String bridgeUrl = getRemoteBridgeUrl(ctx);
        String bridgeTok = getRemoteBridgeToken(ctx);
        String autoErr = "";

        if ("modal".equals(mode) || ("auto".equals(mode) && !isCompiledLang && !TextUtils.isEmpty(modalUrl))) {
            if (TextUtils.isEmpty(modalUrl) || (!modalUrl.startsWith("http://") && !modalUrl.startsWith("https://"))) {
                String msg = "ERROR: Modal Sandbox URL must start with http:// or https://. Configure it in Aura AI Settings -> Cloud Sandboxes (Modal / E2B).";
                if ("modal".equals(mode)) return msg;
                autoErr = msg;
            } else {
                String res = execRemoteBridge(modalUrl, modalTok, cmd, cancelled);
                if (res.startsWith("[Remote Compute")) {
                    return res.replace("[Remote Compute", "[Modal Sandbox");
                }
                if (cancelled != null && cancelled.get()) return "[Modal Sandbox cancelled]";
                String failMsg = res.startsWith("Remote bridge") ? ("Sandbox failed (Modal): " + res) : res;
                if ("modal".equals(mode)) return failMsg;
                autoErr = failMsg;
            }
        }

        if ("e2b".equals(mode) || ("auto".equals(mode) && !isCompiledLang && !TextUtils.isEmpty(e2bKey))) {
            if (TextUtils.isEmpty(e2bKey)) {
                return !TextUtils.isEmpty(autoErr) ? autoErr : "ERROR: E2B API key is not set. Add a free key ($100 credit) in Aura AI Settings -> Cloud Sandboxes (Modal / E2B).";
            }
            String e2bRes = runE2bSandbox(e2bKey, cmd, cancelled);
            if (!e2bRes.startsWith("Sandbox failed") || "e2b".equals(mode) || (TextUtils.isEmpty(ocKey) && TextUtils.isEmpty(bridgeUrl))) {
                return e2bRes;
            }
            if (TextUtils.isEmpty(autoErr)) autoErr = e2bRes;
        }

        if ("onlinecompiler".equals(mode) || ("auto".equals(mode) && !TextUtils.isEmpty(ocKey))) {
            if (TextUtils.isEmpty(ocKey)) {
                return !TextUtils.isEmpty(autoErr) ? autoErr : "ERROR: OnlineCompiler.io API key is not set. Configure it in Aura AI Settings -> Cloud Sandboxes.";
            }
            String ocRes = runOnlineCompilerSandbox(ocKey, code, lang, cancelled);
            if (!ocRes.startsWith("Sandbox failed") || "onlinecompiler".equals(mode) || isCompiledLang || TextUtils.isEmpty(bridgeUrl)) {
                return ocRes;
            }
            if (TextUtils.isEmpty(autoErr)) autoErr = ocRes;
        }

        if ("bridge".equals(mode) || ("auto".equals(mode) && !isCompiledLang && !TextUtils.isEmpty(bridgeUrl))) {
            if (TextUtils.isEmpty(bridgeUrl) || (!bridgeUrl.startsWith("http://") && !bridgeUrl.startsWith("https://"))) {
                return !TextUtils.isEmpty(autoErr) ? autoErr : "ERROR: Remote Compute Bridge URL is not set in Aura AI Settings.";
            }
            return execRemoteBridge(bridgeUrl, bridgeTok, cmd, cancelled);
        }

        if (!TextUtils.isEmpty(autoErr)) return autoErr;
        return "ERROR: No cloud sandbox configured. Open Aura AI Settings -> Cloud Sandboxes (Modal / E2B / OnlineCompiler) to add a free key.";
    }

    private static String runOnlineCompilerSandbox(String apiKey, String code, String lang, AtomicBoolean cancelled) {
        HttpURLConnection conn = null;
        try {
            if (cancelled != null && cancelled.get()) return "[OnlineCompiler cancelled]";
            String compiler = "python-3.12";
            if ("js".equals(lang) || "javascript".equals(lang) || "node".equals(lang)) compiler = "nodejs-20";
            else if ("bash".equals(lang) || "sh".equals(lang) || "shell".equals(lang)) compiler = "bash-5";
            else if ("cpp".equals(lang) || "c++".equals(lang)) compiler = "gcc-13";
            else if ("java".equals(lang)) compiler = "openjdk-21";

            conn = (HttpURLConnection) new URL("https://api.onlinecompiler.io/api/run-code-sync/").openConnection();
            conn.setInstanceFollowRedirects(false);
            final AtomicBoolean stepDone = new AtomicBoolean(false);
            startCancelWatcher(conn, stepDone, cancelled);
            try {
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(12000);
                conn.setReadTimeout(30000);
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                conn.setRequestProperty("Authorization", apiKey.trim());
                conn.setRequestProperty("User-Agent", "AuraGram/45.7");

                JSONObject body = new JSONObject()
                        .put("compiler", compiler)
                        .put("code", code)
                        .put("input", "");
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(body.toString().getBytes(StandardCharsets.UTF_8));
                }
                int c = conn.getResponseCode();
                if (cancelled != null && cancelled.get()) return "[OnlineCompiler cancelled]";
                String raw = readStream(c >= 200 && c < 300 ? conn.getInputStream() : conn.getErrorStream(), 65_536);
                if (c < 200 || c >= 300) {
                    return "Sandbox failed (OnlineCompiler HTTP " + c + "): " + raw;
                }
                JSONObject obj = new JSONObject(raw);
                String out = optJsonStr(obj, "output", "");
                String err = optJsonStr(obj, "error", "");
                return "[OnlineCompiler " + compiler + "]\n"
                        + (!TextUtils.isEmpty(out) ? out : "")
                        + (!TextUtils.isEmpty(err) ? ("\n[stderr] " + err) : "");
            } finally {
                stepDone.set(true);
            }
        } catch (Throwable e) {
            return "Sandbox failed (OnlineCompiler): " + AuraUiHelper.friendlyNetworkError(e, "Request failed.");
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static Thread startCancelWatcher(final HttpURLConnection targetConn, final AtomicBoolean stepDone, final AtomicBoolean cancelled) {
        if (targetConn == null || cancelled == null) return null;
        Thread t = new Thread(() -> {
            while (!stepDone.get()) {
                if (cancelled.get()) {
                    try { targetConn.disconnect(); } catch (Throwable ignore) {}
                    break;
                }
                try {
                    Thread.sleep(150);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }, "AuraSandboxCancel");
        t.setDaemon(true);
        t.start();
        return t;
    }

    private static byte[] readRawBytesLimited(InputStream is, int maxBytes) throws IOException {
        if (is == null) return new byte[0];
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) > 0) {
            int room = maxBytes - bos.size();
            if (room <= 0) break;
            bos.write(buf, 0, Math.min(n, room));
        }
        return bos.toByteArray();
    }

    private static String optJsonStr(JSONObject o, String key, String fallback) {
        if (o == null || o.isNull(key)) return fallback;
        String v = o.optString(key, fallback);
        return v != null ? v : fallback;
    }

    private static String runE2bSandbox(String apiKey, String cmd, AtomicBoolean cancelled) {
        String sandboxId = "";
        String envdToken = "";
        HttpURLConnection createConn = null;
        try {
            if (cancelled != null && cancelled.get()) return "[E2B Sandbox cancelled]";
            createConn = (HttpURLConnection) new URL("https://api.e2b.dev/sandboxes").openConnection();
            createConn.setInstanceFollowRedirects(false);
            final AtomicBoolean createDone = new AtomicBoolean(false);
            startCancelWatcher(createConn, createDone, cancelled);
            int createCode;
            String createRaw;
            try {
                createConn.setRequestMethod("POST");
                createConn.setConnectTimeout(12000);
                createConn.setReadTimeout(25000);
                createConn.setDoOutput(true);
                createConn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                createConn.setRequestProperty("X-API-Key", apiKey.trim());
                createConn.setRequestProperty("Authorization", "Bearer " + apiKey.trim());
                createConn.setRequestProperty("User-Agent", "AuraGram/45.7");
                try (OutputStream os = createConn.getOutputStream()) {
                    os.write("{\"templateID\":\"base\"}".getBytes(StandardCharsets.UTF_8));
                }
                createCode = createConn.getResponseCode();
                createRaw = readStream(createCode >= 200 && createCode < 300 ? createConn.getInputStream() : createConn.getErrorStream(), 32_768);
            } finally {
                createDone.set(true);
            }
            if (cancelled != null && cancelled.get()) return "[E2B Sandbox cancelled]";
            if (createCode < 200 || createCode >= 300) {
                return "Sandbox failed (E2B create HTTP " + createCode + "): " + createRaw;
            }
            JSONObject createObj = new JSONObject(createRaw);
            sandboxId = optJsonStr(createObj, "sandboxID", "");
            envdToken = optJsonStr(createObj, "envdAccessToken", "");
            if (TextUtils.isEmpty(sandboxId)) {
                return "Sandbox failed (E2B): missing sandboxID in response.";
            }
            if (cancelled != null && cancelled.get()) {
                return "[E2B Sandbox cancelled]";
            }

            HttpURLConnection runConn = (HttpURLConnection) new URL("https://sandbox.e2b.app/process.Process/Start").openConnection();
            runConn.setInstanceFollowRedirects(false);
            final AtomicBoolean runDone = new AtomicBoolean(false);
            startCancelWatcher(runConn, runDone, cancelled);
            try {
                runConn.setRequestMethod("POST");
                runConn.setConnectTimeout(12000);
                runConn.setReadTimeout(45000);
                runConn.setDoOutput(true);
                runConn.setRequestProperty("Content-Type", "application/connect+json");
                runConn.setRequestProperty("Connect-Protocol-Version", "1");
                runConn.setRequestProperty("E2b-Sandbox-Port", "49983");
                runConn.setRequestProperty("E2b-Sandbox-Id", sandboxId);
                runConn.setRequestProperty("User-Agent", "AuraGram/45.7");
                if (!TextUtils.isEmpty(envdToken)) {
                    runConn.setRequestProperty("X-Access-Token", envdToken);
                }
                JSONObject procSpec = new JSONObject()
                        .put("cmd", "/bin/bash")
                        .put("args", new JSONArray().put("-lc").put(cmd));
                JSONObject runBody = new JSONObject()
                        .put("process", procSpec)
                        .put("stdin", false);
                byte[] jsonBytes = runBody.toString().getBytes(StandardCharsets.UTF_8);
                int jLen = jsonBytes.length;
                byte[] frame = new byte[5 + jLen];
                frame[0] = 0x00;
                frame[1] = (byte) ((jLen >>> 24) & 0xff);
                frame[2] = (byte) ((jLen >>> 16) & 0xff);
                frame[3] = (byte) ((jLen >>> 8) & 0xff);
                frame[4] = (byte) (jLen & 0xff);
                System.arraycopy(jsonBytes, 0, frame, 5, jLen);
                try (OutputStream os = runConn.getOutputStream()) {
                    os.write(frame);
                }
                int runCode = runConn.getResponseCode();
                byte[] rawBytes = readRawBytesLimited(runCode >= 200 && runCode < 300 ? runConn.getInputStream() : runConn.getErrorStream(), 512_000);
                if (cancelled != null && cancelled.get()) return "[E2B Sandbox cancelled]";
                String rawStr = new String(rawBytes, StandardCharsets.UTF_8);
                if (runCode < 200 || runCode >= 300) {
                    return "Sandbox failed (E2B exec HTTP " + runCode + "): " + rawStr;
                }

                if (rawBytes.length > 0 && rawBytes[0] == '{') {
                    try {
                        JSONObject r = new JSONObject(rawStr);
                        if (r.has("error") && r.optJSONObject("error") != null) {
                            return "Sandbox failed (E2B): " + optJsonStr(r.optJSONObject("error"), "message", rawStr);
                        }
                        String stdout = optJsonStr(r, "stdout", optJsonStr(r, "output", ""));
                        String stderr = optJsonStr(r, "stderr", "");
                        int exitCode = r.optInt("exitCode", 0);
                        StringBuilder sb = new StringBuilder("[E2B Sandbox exit=" + exitCode + "]\n");
                        if (!TextUtils.isEmpty(stdout)) sb.append(stdout);
                        if (!TextUtils.isEmpty(stderr)) sb.append(stdout.isEmpty() ? "" : "\n").append("[stderr] ").append(stderr);
                        if (TextUtils.isEmpty(stdout) && TextUtils.isEmpty(stderr)) sb.append(rawStr);
                        return sb.toString().trim();
                    } catch (Throwable ignore) {
                    }
                }

                StringBuilder outBuf = new StringBuilder();
                StringBuilder errBuf = new StringBuilder();
                int exitCode = 0;
                int pos = 0;
                while (pos + 5 <= rawBytes.length) {
                    int flags = rawBytes[pos] & 0xff;
                    int fLen = ((rawBytes[pos + 1] & 0xff) << 24)
                            | ((rawBytes[pos + 2] & 0xff) << 16)
                            | ((rawBytes[pos + 3] & 0xff) << 8)
                            | (rawBytes[pos + 4] & 0xff);
                    pos += 5;
                    if (fLen < 0 || pos + fLen > rawBytes.length) break;
                    String fJson = new String(rawBytes, pos, fLen, StandardCharsets.UTF_8);
                    pos += fLen;
                    try {
                        JSONObject fo = new JSONObject(fJson);
                        if ((flags & 2) != 0) {
                            JSONObject endErr = fo.optJSONObject("error");
                            if (endErr != null) {
                                return "Sandbox failed (E2B " + optJsonStr(endErr, "code", "error") + "): " + optJsonStr(endErr, "message", fJson);
                            }
                            continue;
                        }
                        JSONObject ev = fo.optJSONObject("event");
                        if (ev == null && fo.optJSONObject("result") != null) {
                            ev = fo.optJSONObject("result").optJSONObject("event");
                        }
                        if (ev == null) continue;
                        JSONObject data = ev.optJSONObject("data");
                        if (data != null) {
                            String outB64 = optJsonStr(data, "stdout", "");
                            if (!TextUtils.isEmpty(outB64) && outBuf.length() < 65_536) {
                                outBuf.append(new String(Base64.decode(outB64, Base64.DEFAULT), StandardCharsets.UTF_8));
                            }
                            String errB64 = optJsonStr(data, "stderr", "");
                            if (!TextUtils.isEmpty(errB64) && errBuf.length() < 32_768) {
                                errBuf.append(new String(Base64.decode(errB64, Base64.DEFAULT), StandardCharsets.UTF_8));
                            }
                        }
                        JSONObject end = ev.optJSONObject("end");
                        if (end != null) {
                            exitCode = end.optInt("exitCode", exitCode);
                            String eMsg = optJsonStr(end, "error", "");
                            if (!TextUtils.isEmpty(eMsg) && errBuf.length() < 32_768) {
                                errBuf.append(eMsg);
                            }
                        }
                    } catch (Throwable ignore) {
                    }
                }
                StringBuilder sb = new StringBuilder("[E2B Sandbox exit=" + exitCode + "]\n");
                if (outBuf.length() > 0) sb.append(outBuf);
                if (errBuf.length() > 0) sb.append(outBuf.length() == 0 ? "" : "\n").append("[stderr] ").append(errBuf);
                if (outBuf.length() == 0 && errBuf.length() == 0) sb.append("(no output)");
                return sb.toString().trim();
            } finally {
                runDone.set(true);
                runConn.disconnect();
            }
        } catch (Throwable e) {
            if (cancelled != null && cancelled.get()) return "[E2B Sandbox cancelled]";
            return "Sandbox failed (E2B): " + AuraUiHelper.friendlyNetworkError(e, "Request failed.");
        } finally {
            if (createConn != null) createConn.disconnect();
            if (!TextUtils.isEmpty(sandboxId)) {
                HttpURLConnection delConn = null;
                try {
                    delConn = (HttpURLConnection) new URL("https://api.e2b.dev/sandboxes/" + sandboxId).openConnection();
                    delConn.setInstanceFollowRedirects(false);
                    delConn.setRequestMethod("DELETE");
                    delConn.setConnectTimeout(6000);
                    delConn.setReadTimeout(8000);
                    delConn.setRequestProperty("X-API-Key", apiKey.trim());
                    delConn.setRequestProperty("Authorization", "Bearer " + apiKey.trim());
                    delConn.setRequestProperty("User-Agent", "AuraGram/45.7");
                    delConn.getResponseCode();
                } catch (Throwable ignore) {
                } finally {
                    if (delConn != null) delConn.disconnect();
                }
            }
        }
    }

    public static void setRemoteBridge(Context ctx, String url, String token) {
        SharedPreferences p = prefs(ctx);
        if (p != null) {
            p.edit().putString(KEY_REMOTE_BRIDGE_URL, url != null ? url.trim() : "").apply();
            AuraSecretStore.writePrefSecret(p, KEY_REMOTE_BRIDGE_TOKEN, WS_KEY_ALIAS, token != null ? token.trim() : "");
        }
    }

    public static String getColabBridgeScript() {
        return "# Paste into Google Colab or Google Cloud Shell for temporary heavy compute:\n"
                + "!pip -q install flask pycloudflared\n"
                + "import subprocess, secrets\n"
                + "from flask import Flask, request, jsonify\n"
                + "from pycloudflared import try_cloudflare\n"
                + "TOKEN = secrets.token_hex(12)\n"
                + "app = Flask(__name__)\n"
                + "@app.post('/exec')\n"
                + "def run_cmd():\n"
                + "    if request.headers.get('Authorization') != f'Bearer {TOKEN}': return jsonify({'error':'unauthorized'}), 401\n"
                + "    cmd = (request.get_json(silent=True) or {}).get('cmd','')\n"
                + "    p = subprocess.run(cmd, shell=True, capture_output=True, text=True, timeout=45)\n"
                + "    return jsonify({'exitCode': p.returncode, 'output': (p.stdout + p.stderr)[:60000]})\n"
                + "url = try_cloudflare(port=8765).tunnel\n"
                + "print('Bridge URL:', url + '/exec')\n"
                + "print('Bridge Token:', TOKEN)\n"
                + "app.run(port=8765)";
    }

    public static String execShell(Context ctx, String cmd, boolean preferRemote) {
        return execShell(ctx, cmd, preferRemote, null);
    }

    public static String execShell(Context ctx, String cmd, boolean preferRemote, AtomicBoolean cancelled) {
        if (TextUtils.isEmpty(cmd)) return "Empty command.";
        String remoteUrl = getRemoteBridgeUrl(ctx);
        if (preferRemote && !TextUtils.isEmpty(remoteUrl)) {
            return execRemoteBridge(remoteUrl, getRemoteBridgeToken(ctx), cmd, cancelled);
        }
        return execLocalShell(ctx, cmd, cancelled);
    }

    private static String execRemoteBridge(String bridgeUrl, String token, String cmd, AtomicBoolean cancelled) {
        HttpURLConnection conn = null;
        final AtomicBoolean callDone = new AtomicBoolean(false);
        try {
            if (TextUtils.isEmpty(bridgeUrl) || (!bridgeUrl.startsWith("http://") && !bridgeUrl.startsWith("https://"))) {
                return "Remote bridge error: URL must start with http:// or https://.";
            }
            if (AuraMcpClient.isBlockedSelfMcpUrl(bridgeUrl)) {
                return "Remote bridge error: Internal AuraGram port 8765 URLs are blocked.";
            }
            if (cancelled != null && cancelled.get()) {
                return "[Remote Shell cancelled]";
            }
            conn = (HttpURLConnection) new URL(bridgeUrl).openConnection();
            conn.setInstanceFollowRedirects(false);
            final HttpURLConnection activeConn = conn;
            if (cancelled != null) {
                Thread cancelThread = new Thread(() -> {
                    while (!callDone.get()) {
                        if (cancelled.get()) {
                            try {
                                activeConn.disconnect();
                            } catch (Throwable ignore) {
                            }
                            break;
                        }
                        try {
                            Thread.sleep(150);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                    }
                }, "AuraRemoteBridgeCancel");
                cancelThread.setDaemon(true);
                cancelThread.start();
            }
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(45000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("User-Agent", "AuraGram/45.7");
            if (!TextUtils.isEmpty(token)) {
                conn.setRequestProperty("Authorization", token.startsWith("Bearer ") ? token : ("Bearer " + token));
            }
            JSONObject body = new JSONObject().put("cmd", cmd);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = conn.getResponseCode();
            if (cancelled != null && cancelled.get()) {
                return "[Remote Shell cancelled]";
            }
            String resp = readStream(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream(), 65_536);
            if (code >= 200 && code < 300) {
                try {
                    JSONObject j = new JSONObject(resp);
                    return "[Remote Compute exit=" + j.optInt("exitCode", 0) + "]\n" + optJsonStr(j, "output", resp);
                } catch (Throwable ignore) {
                    return "[Remote Compute]\n" + resp;
                }
            }
            return "Remote bridge HTTP " + code + ": " + resp;
        } catch (Throwable e) {
            if (cancelled != null && cancelled.get()) {
                return "[Remote Shell cancelled]";
            }
            return "Remote bridge error: " + AuraUiHelper.friendlyNetworkError(e, "Request failed.");
        } finally {
            callDone.set(true);
            if (conn != null) conn.disconnect();
        }
    }

    private static String execLocalShell(Context ctx, String cmd, AtomicBoolean cancelled) {
        Process proc = null;
        try {
            File root = getRoot(ctx);
            ProcessBuilder pb = new ProcessBuilder("/system/bin/sh", "-c", cmd);
            pb.directory(root);
            pb.redirectErrorStream(true);
            pb.environment().put("HOME", root.getAbsolutePath());
            pb.environment().put("WORKSPACE", root.getAbsolutePath());
            proc = pb.start();
            try { proc.getOutputStream().close(); } catch (Throwable ignore) {}
            final StringBuilder out = new StringBuilder();
            final Process pRef = proc;
            Thread reader = new Thread(() -> {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(pRef.getInputStream(), StandardCharsets.UTF_8))) {
                    char[] buf = new char[2048];
                    int n;
                    while ((n = br.read(buf)) > 0) {
                        synchronized (out) {
                            if (out.length() < 48_000) {
                                out.append(buf, 0, Math.min(n, 48_000 - out.length()));
                            }
                        }
                    }
                } catch (Throwable ignore) {
                }
            }, "AuraLocalShellReader");
            reader.setDaemon(true);
            reader.start();
            long deadline = System.currentTimeMillis() + 15_000L;
            boolean finished = false;
            boolean wasCancelled = false;
            while (System.currentTimeMillis() < deadline) {
                if (cancelled != null && cancelled.get()) {
                    wasCancelled = true;
                    break;
                }
                boolean exited = false;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    exited = proc.waitFor(250, TimeUnit.MILLISECONDS);
                } else {
                    try {
                        proc.exitValue();
                        exited = true;
                    } catch (IllegalThreadStateException stillRunning) {
                        Thread.sleep(150);
                    }
                }
                if (exited) {
                    finished = true;
                    break;
                }
            }
            if (!finished) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    proc.destroyForcibly();
                } else {
                    proc.destroy();
                }
                reader.interrupt();
                try { reader.join(500); } catch (InterruptedException ignore) { Thread.currentThread().interrupt(); }
                String partial;
                synchronized (out) {
                    partial = out.toString();
                }
                return (wasCancelled ? "[Local Shell cancelled]\n" : "[Local Shell timed out after 15s]\n") + partial;
            }
            try {
                reader.join(1500);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
            int code = proc.exitValue();
            String txt;
            synchronized (out) {
                txt = out.toString().trim();
            }
            return "[exit=" + code + "]" + (txt.isEmpty() ? " (no output)" : ("\n" + txt));
        } catch (Throwable e) {
            return "Shell error: " + friendlyWsError(e, "Command execution failed.");
        } finally {
            if (proc != null) {
                try { proc.destroy(); } catch (Throwable ignore) {}
            }
        }
    }

    // ---- Hermes Persistent Memory (MEMORY.md & USER.md) ----
    public static String readMemory(Context ctx) {
        String mem = readFile(ctx, "memory/MEMORY.md");
        String usr = readFile(ctx, "memory/USER.md");
        return "=== MEMORY.md ===\n" + mem + "\n\n=== USER.md ===\n" + usr;
    }

    public static String appendMemory(Context ctx, String targetFile, String note) {
        synchronized (FILE_LOCK) {
            if (TextUtils.isEmpty(note)) return "Empty memory note.";
            String rel = "USER.md".equalsIgnoreCase(targetFile) ? "memory/USER.md" : "memory/MEMORY.md";
            String current = readFile(ctx, rel);
            if (current.startsWith("File not found")) current = "# " + rel + "\n";
            String clean = note.trim();
            if (current.toLowerCase(Locale.US).contains(clean.toLowerCase(Locale.US))) {
                return "Already remembered in " + rel + ".";
            }
            String updated = current.trim() + "\n- " + clean + "\n";
            writeFileInternal(ctx, rel, updated, false);
            return "Saved to " + rel + ": " + clean;
        }
    }

    public static synchronized void appendLoopLog(Context ctx, String entry) {
        if (ctx == null || TextUtils.isEmpty(entry)) return;
        String rel = "memory/loops_log.txt";
        String cur = readFile(ctx, rel);
        if (cur.startsWith("File not found")) cur = "";
        String[] lines = cur.isEmpty() ? new String[0] : cur.split("\n");
        StringBuilder next = new StringBuilder();
        String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date());
        next.append("[").append(ts).append("] ").append(entry.replace('\n', ' ').trim()).append("\n");
        for (int i = 0; i < Math.min(49, lines.length); i++) {
            if (!lines[i].trim().isEmpty()) {
                next.append(lines[i]).append("\n");
            }
        }
        writeFileInternal(ctx, rel, next.toString(), false);
    }

    public static synchronized String readLoopLogs(Context ctx, int maxLines) {
        String txt = readFile(ctx, "memory/loops_log.txt");
        if (txt.startsWith("File not found") || txt.trim().isEmpty()) return "(no loop runs recorded yet)";
        String[] lines = txt.split("\n");
        StringBuilder sb = new StringBuilder();
        int cap = Math.min(lines.length, Math.max(1, maxLines));
        for (int i = 0; i < cap; i++) {
            if (i > 0) sb.append("\n");
            sb.append(lines[i]);
        }
        return sb.toString();
    }

    public static String forgetMemory(Context ctx, String keyword) {
        synchronized (FILE_LOCK) {
            if (TextUtils.isEmpty(keyword)) return "ERROR: Provide a keyword to forget.";
            int removed = 0;
            for (String rel : new String[]{"memory/MEMORY.md", "memory/USER.md"}) {
                String txt = readFile(ctx, rel);
                if (txt.startsWith("File not found")) continue;
                StringBuilder out = new StringBuilder();
                for (String line : txt.split("\n")) {
                    if (line.startsWith("-") && line.toLowerCase(Locale.US).contains(keyword.toLowerCase(Locale.US))) {
                        removed++;
                    } else {
                        out.append(line).append("\n");
                    }
                }
                writeFileInternal(ctx, rel, out.toString().trim() + "\n", false);
            }
            return removed > 0 ? ("Forgot " + removed + " matching memory item(s).") : "No matching memory found.";
        }
    }

    // ---- Hermes Skills (skills/*.md) ----
    public static List<File> listSkillFiles(Context ctx) {
        File dir = new File(getRoot(ctx), "skills");
        File[] arr = dir.listFiles((d, name) -> name.endsWith(".md"));
        List<File> list = new ArrayList<>();
        if (arr != null) {
            list.addAll(Arrays.asList(arr));
            Collections.sort(list, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        }
        return list;
    }

    public static boolean isSkillEnabled(Context ctx, String fileName) {
        SharedPreferences p = prefs(ctx);
        if (p == null) return true;
        String disabled = p.getString(KEY_DISABLED_SKILLS, "");
        return !("," + disabled + ",").contains("," + fileName + ",");
    }

    public static void setSkillEnabled(Context ctx, String fileName, boolean enabled) {
        SharedPreferences p = prefs(ctx);
        if (p == null) return;
        List<String> list = new ArrayList<>();
        String cur = p.getString(KEY_DISABLED_SKILLS, "");
        if (!cur.isEmpty()) {
            for (String s : cur.split(",")) {
                if (!s.isEmpty() && !s.equals(fileName)) list.add(s);
            }
        }
        if (!enabled) list.add(fileName);
        p.edit().putString(KEY_DISABLED_SKILLS, TextUtils.join(",", list)).apply();
    }

    public static String buildActiveSkillsPrompt(Context ctx) {
        StringBuilder sb = new StringBuilder();
        for (File f : listSkillFiles(ctx)) {
            if (!isSkillEnabled(ctx, f.getName())) continue;
            String txt = readTextRaw(f, 4096).trim();
            if (!txt.isEmpty()) {
                sb.append("\n[Skill: ").append(f.getName()).append("]\n").append(txt).append("\n");
            }
        }
        return sb.toString();
    }

    // ---- Free Built-In Web Search & Page Reader + Custom Webhook Plugins ----
    public static boolean isWebSearchEnabled(Context ctx) {
        SharedPreferences p = prefs(ctx);
        return p == null || p.getBoolean(KEY_PLUGIN_WEB_SEARCH, true);
    }

    public static void setWebSearchEnabled(Context ctx, boolean on) {
        SharedPreferences p = prefs(ctx);
        if (p != null) p.edit().putBoolean(KEY_PLUGIN_WEB_SEARCH, on).apply();
    }

    public static boolean isWebFetchEnabled(Context ctx) {
        SharedPreferences p = prefs(ctx);
        return p == null || p.getBoolean(KEY_PLUGIN_WEB_FETCH, true);
    }

    public static void setWebFetchEnabled(Context ctx, boolean on) {
        SharedPreferences p = prefs(ctx);
        if (p != null) p.edit().putBoolean(KEY_PLUGIN_WEB_FETCH, on).apply();
    }

    public static String webSearch(String query) {
        return webSearch(ApplicationLoader.applicationContext, query);
    }

    public static String webSearch(Context ctx, String query) {
        if (TextUtils.isEmpty(query)) return "Empty query.";
        String tavilyKey = ctx != null ? AuraBuiltInPlugins.getTavilyApiKey(ctx) : "";
        if (!TextUtils.isEmpty(tavilyKey)) {
            String tRes = searchViaTavily(tavilyKey, query.trim());
            if (!TextUtils.isEmpty(tRes)) return tRes;
        }
        String braveKey = ctx != null ? AuraBuiltInPlugins.getBraveApiKey(ctx) : "";
        if (!TextUtils.isEmpty(braveKey)) {
            String bRes = searchViaBrave(braveKey, query.trim());
            if (!TextUtils.isEmpty(bRes)) return bRes;
        }
        StringBuilder out = new StringBuilder();
        HttpURLConnection ddgConn = null;
        int ddgCount = 0;
        try {
            String urlStr = "https://html.duckduckgo.com/html/?q=" + URLEncoder.encode(query.trim(), "UTF-8");
            HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setInstanceFollowRedirects(false);
            ddgConn = conn;
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(10000);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36");
            if (conn.getResponseCode() == 200) {
                String html = readStream(conn.getInputStream(), 131_072);
                Pattern p = Pattern.compile("class=\"result__a\"[^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>", Pattern.DOTALL);
                Matcher m = p.matcher(html);
                while (m.find() && ddgCount < 6) {
                    String href = m.group(1);
                    String title = stripHtml(m.group(2));
                    if (!title.isEmpty()) {
                        ddgCount++;
                        out.append(ddgCount).append(". ").append(title).append("\n   ").append(cleanDdgUrl(href)).append("\n");
                    }
                }
            }
        } catch (Throwable ignore) {
        } finally {
            if (ddgConn != null) ddgConn.disconnect();
        }
        // Zero-auth JSON fallbacks strip site: operators (unsupported by DDG Instant Answer & Wikipedia)
        String fallbackQuery = query.trim().replaceAll("(?i)\\bsite:\\S+", "").replaceAll("\\s+", " ").trim();
        if (fallbackQuery.isEmpty()) fallbackQuery = query.trim();
        // Zero-auth JSON fallback 1: DuckDuckGo Instant Answer API
        int fallbackIdx = ddgCount;
        if (out.length() == 0) {
            HttpURLConnection conn = null;
            try {
                String iaUrl = "https://api.duckduckgo.com/?q=" + URLEncoder.encode(fallbackQuery, "UTF-8")
                        + "&format=json&no_html=1&skip_disambig=1";
                conn = (HttpURLConnection) new URL(iaUrl).openConnection();
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(6000);
                conn.setReadTimeout(8000);
                conn.setRequestProperty("User-Agent", "AuraGram/45.7");
                if (conn.getResponseCode() == 200) {
                    JSONObject obj = new JSONObject(readStream(conn.getInputStream(), 65_536));
                    String abs = !obj.isNull("AbstractText") ? obj.optString("AbstractText", "").trim() : "";
                    String absUrl = !obj.isNull("AbstractURL") ? obj.optString("AbstractURL", "").trim() : "";
                    if (!TextUtils.isEmpty(abs)) {
                        fallbackIdx++;
                        out.append(fallbackIdx).append(". ").append(abs);
                        if (!TextUtils.isEmpty(absUrl)) out.append("\n   ").append(absUrl);
                        out.append("\n");
                    }
                    JSONArray related = obj.optJSONArray("RelatedTopics");
                    if (related != null) {
                        int added = 0;
                        for (int i = 0; i < related.length() && added < 4; i++) {
                            JSONObject rt = related.optJSONObject(i);
                            if (rt == null) continue;
                            if (!rt.isNull("Text") && !TextUtils.isEmpty(rt.optString("Text", "").trim())) {
                                added++;
                                fallbackIdx++;
                                out.append(fallbackIdx).append(". ").append(rt.optString("Text", "").trim());
                                String ru = !rt.isNull("FirstURL") ? rt.optString("FirstURL", "").trim() : "";
                                if (!TextUtils.isEmpty(ru)) out.append("\n   ").append(ru);
                                out.append("\n");
                            } else if (rt.has("Topics")) {
                                JSONArray nested = rt.optJSONArray("Topics");
                                if (nested != null) {
                                    for (int j = 0; j < nested.length() && added < 4; j++) {
                                        JSONObject nt = nested.optJSONObject(j);
                                        if (nt == null || nt.isNull("Text")) continue;
                                        String txt = nt.optString("Text", "").trim();
                                        if (txt.isEmpty()) continue;
                                        added++;
                                        fallbackIdx++;
                                        out.append(fallbackIdx).append(". ").append(txt);
                                        String nu = !nt.isNull("FirstURL") ? nt.optString("FirstURL", "").trim() : "";
                                        if (!TextUtils.isEmpty(nu)) out.append("\n   ").append(nu);
                                        out.append("\n");
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (Throwable ignore) {
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        // Zero-auth JSON fallback 2: Wikipedia Full-Text Search API
        if (out.length() == 0 || fallbackIdx < 3) {
            HttpURLConnection conn = null;
            try {
                String wUrl = "https://en.wikipedia.org/w/api.php?action=query&list=search&srsearch="
                        + URLEncoder.encode(fallbackQuery, "UTF-8") + "&utf8=&format=json&srlimit=5";
                conn = (HttpURLConnection) new URL(wUrl).openConnection();
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(6000);
                conn.setReadTimeout(8000);
                conn.setRequestProperty("User-Agent", "AuraGram/45.7");
                if (conn.getResponseCode() == 200) {
                    JSONObject root = new JSONObject(readStream(conn.getInputStream(), 65_536));
                    JSONObject qObj = root.optJSONObject("query");
                    JSONArray items = qObj != null ? qObj.optJSONArray("search") : null;
                    if (items != null) {
                        for (int i = 0; i < items.length() && i < 5; i++) {
                            JSONObject it = items.optJSONObject(i);
                            if (it == null || it.isNull("title")) continue;
                            String title = optJsonStr(it, "title", "").trim();
                            if (title.isEmpty()) continue;
                            String snippet = !it.isNull("snippet") ? stripHtml(it.optString("snippet", "")).trim() : "";
                            String link = "https://en.wikipedia.org/wiki/" + URLEncoder.encode(title.replace(' ', '_'), "UTF-8").replace("+", "%20");
                            fallbackIdx++;
                            out.append(fallbackIdx).append(". ").append(title);
                            if (!snippet.isEmpty()) out.append(" \u2014 ").append(snippet);
                            out.append("\n   ").append(link).append("\n");
                        }
                    }
                }
            } catch (Throwable ignore) {
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        // Final fallback: Wikipedia OpenSearch
        if (out.length() == 0) {
            HttpURLConnection conn = null;
            try {
                String wUrl = "https://en.wikipedia.org/w/api.php?action=opensearch&limit=5&format=json&search=" + URLEncoder.encode(fallbackQuery, "UTF-8");
                conn = (HttpURLConnection) new URL(wUrl).openConnection();
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(10000);
                conn.setRequestProperty("User-Agent", "AuraGram/45.7");
                JSONArray arr = new JSONArray(readStream(conn.getInputStream(), 32_768));
                JSONArray titles = arr.optJSONArray(1);
                JSONArray urls = arr.optJSONArray(3);
                if (titles != null && urls != null) {
                    for (int i = 0; i < titles.length(); i++) {
                        if (titles.isNull(i)) continue;
                        String t = titles.optString(i, "").trim();
                        if (t.isEmpty()) continue;
                        String u = (i < urls.length() && !urls.isNull(i)) ? urls.optString(i, "").trim() : "";
                        out.append(i + 1).append(". ").append(t).append("\n   ").append(u).append("\n");
                    }
                }
            } catch (Throwable e) {
                return "Web search unavailable right now";
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        return out.length() > 0 ? out.toString().trim() : "No search results found for: " + query;
    }

    private static String searchViaTavily(String apiKey, String query) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL("https://api.tavily.com/search").openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(14000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("User-Agent", "AuraGram/45.7");
            JSONObject body = new JSONObject();
            body.put("api_key", apiKey.trim());
            body.put("query", query);
            body.put("max_results", 6);
            body.put("include_answer", true);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) return "";
            JSONObject root = new JSONObject(readStream(conn.getInputStream(), 65_536));
            StringBuilder sb = new StringBuilder("[Tavily AI Search]\n");
            String ans = (!root.isNull("answer") ? root.optString("answer", "") : "").trim();
            if (!TextUtils.isEmpty(ans)) {
                sb.append("Summary: ").append(ans).append("\n\n");
            }
            int addedResults = 0;
            JSONArray results = root.optJSONArray("results");
            if (results != null) {
                for (int i = 0; i < Math.min(6, results.length()); i++) {
                    JSONObject r = results.optJSONObject(i);
                    if (r == null) continue;
                    String title = optJsonStr(r, "title", "Result");
                    String url = optJsonStr(r, "url", "");
                    String snippet = optJsonStr(r, "content", "").replaceAll("\\s+", " ").trim();
                    if (snippet.length() > 220) snippet = snippet.substring(0, 220) + "...";
                    sb.append(addedResults + 1).append(". ").append(title).append("\n   ").append(url);
                    if (!TextUtils.isEmpty(snippet)) sb.append("\n   ").append(snippet);
                    sb.append("\n");
                    addedResults++;
                }
            }
            if (TextUtils.isEmpty(ans) && addedResults == 0) {
                return "";
            }
            return sb.toString().trim();
        } catch (Throwable ignore) {
            return "";
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String searchViaBrave(String apiKey, String query) {
        HttpURLConnection conn = null;
        try {
            String u = "https://api.search.brave.com/res/v1/web/search?q="
                    + URLEncoder.encode(query, "UTF-8") + "&count=6";
            conn = (HttpURLConnection) new URL(u).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(12000);
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("X-Subscription-Token", apiKey.trim());
            conn.setRequestProperty("User-Agent", "AuraGram/45.7");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) return "";
            JSONObject root = new JSONObject(readStream(conn.getInputStream(), 65_536));
            JSONObject web = root.optJSONObject("web");
            JSONArray results = web != null ? web.optJSONArray("results") : null;
            if (results == null || results.length() == 0) return "";
            StringBuilder sb = new StringBuilder("[Brave Search]\n");
            for (int i = 0; i < Math.min(6, results.length()); i++) {
                JSONObject r = results.optJSONObject(i);
                if (r == null) continue;
                String title = optJsonStr(r, "title", "Result");
                String url = optJsonStr(r, "url", "");
                String desc = optJsonStr(r, "description", "").replaceAll("<[^>]+>", " ").replaceAll("\\s+", " ").trim();
                if (desc.length() > 200) desc = desc.substring(0, 200) + "...";
                sb.append(i + 1).append(". ").append(title).append("\n   ").append(url);
                if (!TextUtils.isEmpty(desc)) sb.append("\n   ").append(desc);
                sb.append("\n");
            }
            return sb.toString().trim();
        } catch (Throwable ignore) {
            return "";
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static final int URL_OK = 0;
    private static final int URL_BLOCKED = 1;
    private static final int URL_DNS_FAILED = 2;

    private static int checkPublicHttpUrl(String rawUrl) {
        if (TextUtils.isEmpty(rawUrl)) return URL_BLOCKED;
        if (!AuraCloudBrowserEngine.isSafePublicUrl(rawUrl)) return URL_BLOCKED;
        try {
            URL u = new URL(rawUrl.trim());
            String sch = u.getProtocol() != null ? u.getProtocol().toLowerCase(Locale.US) : "";
            if (!"http".equals(sch) && !"https".equals(sch)) return URL_BLOCKED;
            if (!TextUtils.isEmpty(u.getUserInfo())) return URL_BLOCKED;
            String host = u.getHost();
            if (TextUtils.isEmpty(host)) return URL_BLOCKED;
            while (host.endsWith(".")) host = host.substring(0, host.length() - 1);
            if (TextUtils.isEmpty(host)) return URL_BLOCKED;
            String lh = host.toLowerCase(Locale.US);
            if ("localhost".equals(lh) || lh.endsWith(".localhost") || lh.endsWith(".local") || lh.endsWith(".internal")) {
                return URL_BLOCKED;
            }
            InetAddress[] addrs = InetAddress.getAllByName(host);
            if (addrs == null || addrs.length == 0) return URL_DNS_FAILED;
            for (InetAddress a : addrs) {
                if (!isPublicAddress(a)) return URL_BLOCKED;
            }
            return URL_OK;
        } catch (java.net.UnknownHostException e) {
            return URL_DNS_FAILED;
        } catch (Throwable e) {
            return URL_BLOCKED;
        }
    }

    private static boolean isPublicHttpUrl(String rawUrl) {
        return checkPublicHttpUrl(rawUrl) == URL_OK;
    }

    static boolean isPublicAddress(InetAddress a) {
        if (a == null) return false;
        if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress()
                || a.isSiteLocalAddress() || a.isMulticastAddress()) {
            return false;
        }
        byte[] b = a.getAddress();
        if (b == null) return false;
        if (b.length == 4) {
            int b0 = b[0] & 0xff, b1 = b[1] & 0xff;
            if (b0 == 0 || b0 == 127 || b0 >= 240) return false;
            if (b0 == 100 && b1 >= 64 && b1 <= 127) return false; // CGNAT 100.64.0.0/10
            if (b0 == 198 && (b1 == 18 || b1 == 19)) return false; // Benchmark 198.18.0.0/15
        } else if (b.length == 16) {
            if ((b[0] & 0xfe) == 0xfc) return false; // ULA fc00::/7
            if ((b[0] & 0xff) == 0xfe && (b[1] & 0xc0) == 0xc0) return false; // Deprecated site-local fec0::/10
            // IPv4-mapped (::ffff:a.b.c.d), IPv4-compatible (::a.b.c.d), SIIT (::ffff:0:a.b.c.d), or NAT64 (64:ff9b::)
            boolean zeroPrefix8 = true;
            for (int i = 0; i < 8; i++) if (b[i] != 0) { zeroPrefix8 = false; break; }
            boolean zeroPrefix10 = zeroPrefix8 && b[8] == 0 && b[9] == 0;
            boolean isMapped = zeroPrefix10 && (b[10] & 0xff) == 0xff && (b[11] & 0xff) == 0xff;
            boolean isCompat = zeroPrefix10 && b[10] == 0 && b[11] == 0;
            boolean isSiit = zeroPrefix8 && (b[8] & 0xff) == 0xff && (b[9] & 0xff) == 0xff && b[10] == 0 && b[11] == 0;
            boolean isNat64 = (b[0] & 0xff) == 0x00 && (b[1] & 0xff) == 0x64 && (b[2] & 0xff) == 0xff && (b[3] & 0xff) == 0x9b;
            if (isMapped || isCompat || isSiit || isNat64) {
                try {
                    return isPublicAddress(InetAddress.getByAddress(new byte[]{b[12], b[13], b[14], b[15]}));
                } catch (Throwable ig) {
                    return false;
                }
            }
        }
        return true;
    }

    public static String webFetch(String urlStr) {
        return webFetch(ApplicationLoader.applicationContext, urlStr, false);
    }

    public static String webFetch(Context ctx, String urlStr, boolean preferReader) {
        if (TextUtils.isEmpty(urlStr)) return "Empty URL.";
        String curUrl = urlStr.trim();
        if (!curUrl.startsWith("http://") && !curUrl.startsWith("https://")) {
            if (curUrl.contains("://")) return "Fetch failed: Only http:// and https:// URLs are supported.";
            curUrl = "https://" + curUrl;
        }
        int urlStatus = checkPublicHttpUrl(curUrl);
        if (urlStatus == URL_DNS_FAILED) {
            return "ERROR: Fetch failed — Could not find that website. Check the URL or your internet connection.";
        }
        if (urlStatus != URL_OK) {
            return "Blocked: Only public internet http(s) URLs are allowed (local/private network addresses blocked).";
        }
        if (preferReader) {
            String md = fetchViaJinaReader(ctx, curUrl);
            if (TextUtils.isEmpty(md) && ctx != null) md = AuraAiKeyRouter.renderBrowserMarkdownSync(ctx, curUrl);
            if (!TextUtils.isEmpty(md)) return md;
        }
        long fetchStartMs = System.currentTimeMillis();
        HttpURLConnection conn = null;
        try {
            int code = 0;
            boolean reachedTarget = false;
            for (int hop = 0; hop < 4; hop++) {
                int hopStatus = checkPublicHttpUrl(curUrl);
                if (hopStatus == URL_DNS_FAILED) {
                    return "ERROR: Fetch failed — Redirect website could not be found. Check the URL or your internet connection.";
                }
                if (hopStatus != URL_OK) {
                    return "Blocked: Redirect to private/local network address rejected.";
                }
                conn = (HttpURLConnection) new URL(curUrl).openConnection();
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(12000);
                conn.setInstanceFollowRedirects(false);
                conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36");
                code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    conn.disconnect();
                    conn = null;
                    if (TextUtils.isEmpty(loc)) return "Fetch failed: Empty redirect target";
                    curUrl = new URL(new URL(curUrl), loc).toString();
                    continue;
                }
                reachedTarget = true;
                break;
            }
            if (!reachedTarget || conn == null) return "Fetch failed: Too many redirects";
            String raw = readStream(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream(), 98_304);
            String clean = stripHtml(raw);
            if (!preferReader && (code < 200 || code >= 300 || clean.length() < 250 || looksLikeJsShell(clean))) {
                String md = fetchViaJinaReader(ctx, curUrl);
                if (TextUtils.isEmpty(md) && ctx != null) md = AuraAiKeyRouter.renderBrowserMarkdownSync(ctx, curUrl);
                if (!TextUtils.isEmpty(md)) return md;
            }
            if (clean.length() > 10_000) clean = clean.substring(0, 10_000) + "\n... [truncated]";
            return "[HTTP " + code + "]\n" + clean;
        } catch (Throwable e) {
            int targetPort = -1;
            try { targetPort = new URL(curUrl).getPort(); } catch (Throwable ignore) {}
            boolean customPortUnreachable = (e instanceof java.net.SocketTimeoutException || e instanceof java.net.ConnectException)
                    && targetPort != -1 && targetPort != 80 && targetPort != 443;
            if (!preferReader && !customPortUnreachable && isPublicHttpUrl(curUrl)) {
                String md = fetchViaJinaReader(ctx, curUrl, 6000, 10000);
                if (TextUtils.isEmpty(md) && ctx != null && (System.currentTimeMillis() - fetchStartMs) < 16_000L) {
                    md = AuraAiKeyRouter.renderBrowserMarkdownSync(ctx, curUrl);
                }
                if (!TextUtils.isEmpty(md)) return md;
            }
            return "ERROR: Fetch failed — " + AuraUiHelper.friendlyNetworkError(e, "Could not fetch webpage.");
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static boolean looksLikeJsShell(String text) {
        if (text == null) return true;
        if (text.length() >= 1800) return false;
        String l = text.toLowerCase(Locale.US);
        return l.contains("enable javascript") || l.contains("turn on javascript")
                || l.contains("please turn javascript on") || l.contains("just a moment...")
                || l.contains("checking your browser");
    }

    private static String fetchViaJinaReader(Context ctx, String targetUrl) {
        return fetchViaJinaReader(ctx, targetUrl, 10000, 15000);
    }

    private static String fetchViaJinaReader(Context ctx, String targetUrl, int connectMs, int readMs) {
        if (!isPublicHttpUrl(targetUrl)) return "";
        HttpURLConnection conn = null;
        try {
            String host = new URL(targetUrl).getHost();
            if (host != null && host.equalsIgnoreCase("r.jina.ai")) return "";
            conn = (HttpURLConnection) new URL("https://r.jina.ai/" + targetUrl).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(connectMs);
            conn.setReadTimeout(readMs);
            conn.setRequestProperty("Accept", "text/plain");
            conn.setRequestProperty("X-Return-Format", "markdown");
            conn.setRequestProperty("User-Agent", "AuraGram/45.7");
            String jinaKey = ctx != null ? AuraBuiltInPlugins.getJinaApiKey(ctx) : "";
            if (!TextUtils.isEmpty(jinaKey)) {
                conn.setRequestProperty("Authorization", "Bearer " + jinaKey.trim());
            }
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) return "";
            String md = readStream(conn.getInputStream(), 98_304).trim();
            if (md.isEmpty()) return "";
            if (md.length() > 10_000) md = md.substring(0, 10_000) + "\n... [truncated]";
            return "[Jina Reader Markdown]\n" + md;
        } catch (Throwable ignore) {
            return "";
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String cleanDdgUrl(String href) {
        try {
            int idx = href.indexOf("uddg=");
            if (idx >= 0) {
                String enc = href.substring(idx + 5);
                int amp = enc.indexOf('&');
                if (amp > 0) enc = enc.substring(0, amp);
                return java.net.URLDecoder.decode(enc, "UTF-8");
            }
        } catch (Throwable ignore) {
        }
        return href;
    }

    private static String stripHtml(String html) {
        if (html == null) return "";
        String s = html.replaceAll("(?is)<script[^>]*>.*?</script>", " ")
                .replaceAll("(?is)<style[^>]*>.*?</style>", " ")
                .replaceAll("(?is)<noscript[^>]*>.*?</noscript>", " ")
                .replaceAll("(?s)<[^>]+>", " ")
                .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&nbsp;", " ");
        return s.replaceAll("[ \\t\\r]+", " ").replaceAll("\\n{3,}", "\n\n").trim();
    }

    public static synchronized List<CustomPlugin> loadCustomPluginsOrNull(Context ctx) {
        SharedPreferences p = prefs(ctx);
        if (p == null) return null;
        String raw = AuraSecretStore.readPrefSecret(p, KEY_CUSTOM_PLUGINS, WS_KEY_ALIAS);
        if (raw == null) return null;
        List<CustomPlugin> list = new ArrayList<>();
        if (raw.isEmpty()) return list;
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) list.add(CustomPlugin.fromJson(arr.getJSONObject(i)));
        } catch (Throwable ignore) {
        }
        return list;
    }

    public static synchronized List<CustomPlugin> loadCustomPlugins(Context ctx) {
        List<CustomPlugin> list = loadCustomPluginsOrNull(ctx);
        return list != null ? list : new ArrayList<>();
    }

    public static synchronized boolean saveCustomPlugins(Context ctx, List<CustomPlugin> list) {
        SharedPreferences p = prefs(ctx);
        if (p == null) return false;
        try {
            JSONArray arr = new JSONArray();
            for (CustomPlugin cp : list) arr.put(cp.toJson());
            return AuraSecretStore.writePrefSecret(p, KEY_CUSTOM_PLUGINS, WS_KEY_ALIAS, arr.toString());
        } catch (Throwable ignore) {
            return false;
        }
    }

    public static synchronized boolean upsertCustomPlugin(Context ctx, CustomPlugin cp) {
        if (cp == null) return false;
        List<CustomPlugin> list = loadCustomPluginsOrNull(ctx);
        if (list == null) return false;
        if (TextUtils.isEmpty(cp.id)) cp.id = UUID.randomUUID().toString();
        boolean replaced = false;
        for (int i = 0; i < list.size(); i++) {
            if (cp.id.equals(list.get(i).id)) {
                list.set(i, cp);
                replaced = true;
                break;
            }
        }
        if (!replaced) list.add(cp);
        return saveCustomPlugins(ctx, list);
    }

    public static synchronized boolean deleteCustomPlugin(Context ctx, String id) {
        if (TextUtils.isEmpty(id)) return false;
        List<CustomPlugin> list = loadCustomPluginsOrNull(ctx);
        if (list == null) return false;
        for (int i = list.size() - 1; i >= 0; i--) {
            if (id.equals(list.get(i).id)) list.remove(i);
        }
        return saveCustomPlugins(ctx, list);
    }

    public static synchronized boolean toggleCustomPlugin(Context ctx, String id) {
        if (TextUtils.isEmpty(id)) return false;
        List<CustomPlugin> list = loadCustomPluginsOrNull(ctx);
        if (list == null) return false;
        for (CustomPlugin cp : list) {
            if (id.equals(cp.id)) {
                cp.enabled = !cp.enabled;
                return saveCustomPlugins(ctx, list);
            }
        }
        return false;
    }

    public static CustomPlugin parseCurlToPlugin(String rawCurl) {
        if (TextUtils.isEmpty(rawCurl)) return null;
        CustomPlugin cp = new CustomPlugin();
        cp.id = UUID.randomUUID().toString();
        cp.method = "GET";

        JSONObject headers = new JSONObject();
        Pattern headerPat = Pattern.compile("(?:-H|--header)\\s+(?:'([^']*)'|\"((?:[^\"\\\\]|\\\\.)*)\")");
        Matcher hM = headerPat.matcher(rawCurl);
        StringBuffer strippedForUrl = new StringBuffer();
        while (hM.find()) {
            String line = hM.group(1) != null
                    ? hM.group(1)
                    : (hM.group(2) != null ? hM.group(2).replace("\\\"", "\"").replace("\\\\", "\\") : "");
            int colon = line.indexOf(':');
            if (colon > 0) {
                try {
                    headers.put(line.substring(0, colon).trim(), line.substring(colon + 1).trim());
                } catch (Throwable ignore) {
                }
            }
            hM.appendReplacement(strippedForUrl, " ");
        }
        hM.appendTail(strippedForUrl);

        Matcher urlM = Pattern.compile("https?://[^\\s'\"]+").matcher(strippedForUrl.toString());
        if (urlM.find()) {
            cp.url = urlM.group();
            try {
                URL u = new URL(cp.url);
                cp.name = u.getHost().replace("www.", "");
            } catch (Throwable ignore) {
                cp.name = "Webhook";
            }
        }
        Matcher mM = Pattern.compile("(?i)(?:-X|--request)\\s+(['\"]?)(GET|POST|PUT|PATCH|DELETE)\\1").matcher(rawCurl);
        if (mM.find()) {
            cp.method = mM.group(2).toUpperCase(Locale.US);
        }
        if (headers.length() > 0) {
            cp.headersJson = headers.toString();
        }
        Matcher dM = Pattern.compile("(?:--data-raw|--data-binary|--data|-d)\\s+(?:'([^']*)'|\"((?:[^\"\\\\]|\\\\.)*)\"|([^\\s]+))").matcher(rawCurl);
        if (dM.find()) {
            if (dM.group(1) != null) {
                cp.bodyTemplate = dM.group(1);
            } else if (dM.group(2) != null) {
                cp.bodyTemplate = dM.group(2).replace("\\\"", "\"").replace("\\\\", "\\");
            } else if (dM.group(3) != null) {
                cp.bodyTemplate = dM.group(3);
            }
            if ("GET".equals(cp.method)) cp.method = "POST";
        }
        cp.description = cp.method + " HTTP Webhook Plugin";
        return cp;
    }

    public static String runCustomPlugin(Context ctx, String pluginName, JSONObject args) {
        for (CustomPlugin cp : loadCustomPlugins(ctx)) {
            if (!cp.enabled) continue;
            if (cp.name.equalsIgnoreCase(pluginName) || AuraMcpClient.sanitize(cp.name).equalsIgnoreCase(pluginName)) {
                HttpURLConnection conn = null;
                try {
                    String q = args != null ? optJsonStr(args, "query", optJsonStr(args, "input", "")) : "";
                    String u = cp.url.replace("{{query}}", URLEncoder.encode(q, "UTF-8"));
                    String lowerU = u.trim().toLowerCase(Locale.US);
                    if (!lowerU.startsWith("http://") && !lowerU.startsWith("https://")) {
                        return "Blocked: Custom plugin URL must start with http:// or https://.";
                    }
                    int urlStatus = checkPublicHttpUrl(u);
                    if (urlStatus == URL_DNS_FAILED) {
                        return "ERROR: Plugin host could not be found. Check the URL or your internet connection.";
                    }
                    if (urlStatus != URL_OK) {
                        return "Blocked: Custom plugin URL targets a private or local address.";
                    }
                    conn = (HttpURLConnection) new URL(u).openConnection();
                    conn.setInstanceFollowRedirects(false);
                    conn.setConnectTimeout(10000);
                    conn.setReadTimeout(20000);
                    conn.setRequestProperty("User-Agent", "AuraGram/45.7");
                    boolean hasContentType = false;
                    if (!TextUtils.isEmpty(cp.headersJson)) {
                        try {
                            JSONObject hObj = new JSONObject(cp.headersJson);
                            java.util.Iterator<String> keys = hObj.keys();
                            while (keys.hasNext()) {
                                String k = keys.next();
                                if ("content-type".equalsIgnoreCase(k)) {
                                    hasContentType = true;
                                }
                                if (!hObj.isNull(k)) {
                                    conn.setRequestProperty(k, hObj.optString(k, ""));
                                }
                            }
                        } catch (Throwable ignore) {
                        }
                    }
                    String method = TextUtils.isEmpty(cp.method) ? "GET" : cp.method.trim().toUpperCase(java.util.Locale.US);
                    if ("POST".equals(method) || "PUT".equals(method) || "PATCH".equals(method)
                            || ("DELETE".equals(method) && !TextUtils.isEmpty(cp.bodyTemplate))) {
                        try {
                            conn.setRequestMethod(method);
                        } catch (java.net.ProtocolException pe) {
                            conn.setRequestMethod("POST");
                            conn.setRequestProperty("X-HTTP-Method-Override", method);
                        }
                        conn.setDoOutput(true);
                        if (!hasContentType) {
                            conn.setRequestProperty("Content-Type", "application/json");
                        }
                        String payload = !TextUtils.isEmpty(cp.bodyTemplate)
                                ? cp.bodyTemplate.replace("{{query}}", JSONObject.quote(q).replaceAll("^\"|\"$", ""))
                                : (args != null ? args.toString() : "{}");
                        try (OutputStream os = conn.getOutputStream()) {
                            os.write(payload.getBytes(StandardCharsets.UTF_8));
                        }
                    } else {
                        conn.setRequestMethod("DELETE".equals(method) ? "DELETE" : "GET");
                    }
                    int code = conn.getResponseCode();
                    return "[Plugin " + cp.name + " HTTP " + code + "]\n" + readStream(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream(), 32_768);
                } catch (Throwable e) {
                    return "Plugin error: " + AuraUiHelper.friendlyNetworkError(e, "Request failed");
                } finally {
                    if (conn != null) conn.disconnect();
                }
            }
        }
        return "Custom plugin not found: " + pluginName;
    }

    // ---- Antigravity / OpenCode Project Workspaces ----
    private static final ThreadLocal<String> WORKSPACE_OVERRIDE = new ThreadLocal<>();

    public static void setThreadWorkspaceOverride(String ws) {
        if (TextUtils.isEmpty(ws)) {
            WORKSPACE_OVERRIDE.remove();
        } else {
            WORKSPACE_OVERRIDE.set(sanitizeWorkspaceName(ws));
        }
    }

    public static void clearThreadWorkspaceOverride() {
        WORKSPACE_OVERRIDE.remove();
    }

    public static String getActiveWorkspace(Context ctx) {
        String ov = WORKSPACE_OVERRIDE.get();
        if (!TextUtils.isEmpty(ov)) return ov;
        SharedPreferences p = prefs(ctx);
        String ws = p != null ? p.getString(KEY_ACTIVE_WORKSPACE, DEFAULT_WORKSPACE) : DEFAULT_WORKSPACE;
        return TextUtils.isEmpty(ws) ? DEFAULT_WORKSPACE : ws;
    }

    public static void setActiveWorkspace(Context ctx, String name) {
        String clean = sanitizeWorkspaceName(name);
        SharedPreferences p = prefs(ctx);
        if (p != null) p.edit().putString(KEY_ACTIVE_WORKSPACE, clean).apply();
        getWorkspaceSessionsDir(ctx, clean);
    }

    public static String sanitizeWorkspaceName(String name) {
        if (TextUtils.isEmpty(name)) return DEFAULT_WORKSPACE;
        String clean = name.trim().toLowerCase(Locale.US).replaceAll("[^a-z0-9_-]+", "-").replaceAll("^-+|-+$", "");
        return clean.isEmpty() ? DEFAULT_WORKSPACE : clean;
    }

    public static List<String> listWorkspaces(Context ctx) {
        List<String> out = new ArrayList<>();
        out.add(DEFAULT_WORKSPACE);
        File projDir = new File(getRoot(ctx), "projects");
        File[] kids = projDir.listFiles();
        if (kids != null) {
            Arrays.sort(kids, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
            for (File f : kids) {
                if (f.isDirectory() && !f.getName().startsWith(".") && !DEFAULT_WORKSPACE.equals(f.getName())) {
                    out.add(f.getName());
                }
            }
        }
        String active = getActiveWorkspace(ctx);
        if (!out.contains(active)) out.add(active);
        return out;
    }

    public static File getWorkspaceSessionsDir(Context ctx, String workspace) {
        String clean = sanitizeWorkspaceName(workspace);
        File dir = DEFAULT_WORKSPACE.equals(clean)
                ? new File(getRoot(ctx), "sessions")
                : new File(new File(new File(getRoot(ctx), "projects"), clean), ".sessions");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    public static String readWorkspaceMemory(Context ctx, String workspace) {
        String clean = sanitizeWorkspaceName(workspace);
        String globalUser = readFile(ctx, "memory/USER.md");
        String projMemRel = DEFAULT_WORKSPACE.equals(clean) ? "memory/MEMORY.md" : ("projects/" + clean + "/MEMORY.md");
        String projMem = readFile(ctx, projMemRel);
        if (projMem.startsWith("File not found")) projMem = "(no project memory yet for " + clean + ")";
        return "=== Workspace [" + clean + "] MEMORY.md ===\n" + projMem + "\n\n=== Global USER.md ===\n" + globalUser;
    }

    public static String appendWorkspaceMemory(Context ctx, String workspace, String targetFile, String note) {
        if ("USER.md".equalsIgnoreCase(targetFile)) {
            return appendMemory(ctx, "USER.md", note);
        }
        synchronized (FILE_LOCK) {
            String clean = sanitizeWorkspaceName(workspace);
            if (DEFAULT_WORKSPACE.equals(clean)) {
                return appendMemory(ctx, "MEMORY.md", note);
            }
            String rel = "projects/" + clean + "/MEMORY.md";
            String current = readFile(ctx, rel);
            if (current.startsWith("File not found")) current = "# Project Memory (" + clean + ")\n";
            String trimmed = note != null ? note.trim() : "";
            if (trimmed.isEmpty()) return "Empty note.";
            if (current.toLowerCase(Locale.US).contains(trimmed.toLowerCase(Locale.US))) return "Already remembered in " + rel + ".";
            writeFileInternal(ctx, rel, current.trim() + "\n- " + trimmed + "\n", false);
            return "Saved to " + rel + ": " + trimmed;
        }
    }

    public static String forgetWorkspaceMemory(Context ctx, String workspace, String keyword) {
        synchronized (FILE_LOCK) {
            if (TextUtils.isEmpty(keyword)) return "ERROR: Provide a keyword to forget.";
            String clean = sanitizeWorkspaceName(workspace);
            int removed = 0;
            List<String> targets = new ArrayList<>();
            if (!DEFAULT_WORKSPACE.equals(clean)) {
                targets.add("projects/" + clean + "/MEMORY.md");
            }
            targets.add("memory/MEMORY.md");
            targets.add("memory/USER.md");
            String needle = keyword.toLowerCase(Locale.US);
            for (String rel : targets) {
                String txt = readFile(ctx, rel);
                if (txt.startsWith("File not found")) continue;
                StringBuilder out = new StringBuilder();
                boolean fileChanged = false;
                for (String line : txt.split("\n")) {
                    if (line.startsWith("-") && line.toLowerCase(Locale.US).contains(needle)) {
                        removed++;
                        fileChanged = true;
                    } else {
                        out.append(line).append("\n");
                    }
                }
                if (fileChanged) {
                    writeFileInternal(ctx, rel, out.toString().trim() + "\n", false);
                }
            }
            return removed > 0 ? ("Forgot " + removed + " matching memory item(s).") : "No matching memory found.";
        }
    }

    // ---- Projects (Mini Apps & Websites) ----
    public static List<File> listProjects(Context ctx) {
        File dir = new File(getRoot(ctx), "projects");
        File[] arr = dir.listFiles();
        List<File> list = new ArrayList<>();
        if (arr != null) {
            for (File f : arr) {
                if (f.isDirectory() && new File(f, "index.html").exists()) {
                    list.add(f);
                } else if (f.isFile() && f.getName().endsWith(".html")) {
                    list.add(f);
                }
            }
            Collections.sort(list, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        }
        return list;
    }

    // ---- Scheduled Hermes /loop Automations ----
    public static synchronized List<LoopTask> loadLoops(Context ctx) {
        List<LoopTask> list = new ArrayList<>();
        SharedPreferences p = prefs(ctx);
        if (p == null) return list;
        try {
            JSONArray arr = new JSONArray(p.getString(KEY_LOOPS, "[]"));
            for (int i = 0; i < arr.length(); i++) list.add(LoopTask.fromJson(arr.getJSONObject(i)));
        } catch (Throwable ignore) {
        }
        return list;
    }

    public static synchronized void saveLoops(Context ctx, List<LoopTask> list) {
        SharedPreferences p = prefs(ctx);
        if (p == null) return;
        try {
            JSONArray arr = new JSONArray();
            for (LoopTask t : list) arr.put(t.toJson());
            p.edit().putString(KEY_LOOPS, arr.toString()).apply();
        } catch (Throwable ignore) {
        }
        syncLoopSchedule(ctx);
    }

    public static synchronized void updateLoopRunResult(Context ctx, String loopId, long runMs, String status, String output) {
        if (TextUtils.isEmpty(loopId)) return;
        List<LoopTask> loops = loadLoops(ctx);
        boolean changed = false;
        for (LoopTask t : loops) {
            if (loopId.equals(t.id)) {
                t.lastRunMs = runMs;
                t.lastRunStatus = status != null ? status : "";
                t.lastRunOutput = output != null ? output : "";
                t.runCount += 1;
                changed = true;
                break;
            }
        }
        if (changed) {
            saveLoops(ctx, loops);
        }
    }

    public static synchronized LoopTask toggleLoopEnabled(Context ctx, String loopId) {
        if (TextUtils.isEmpty(loopId)) return null;
        List<LoopTask> loops = loadLoops(ctx);
        LoopTask found = null;
        for (LoopTask t : loops) {
            if (loopId.equals(t.id)) {
                t.enabled = !t.enabled;
                found = t;
                break;
            }
        }
        if (found != null) {
            saveLoops(ctx, loops);
        }
        return found;
    }

    public static synchronized LoopTask addLoop(Context ctx, String prompt, int intervalMinutes, String workspace, boolean notifyOnComplete) {
        return addLoop(ctx, "", prompt, intervalMinutes, workspace, notifyOnComplete);
    }

    public static synchronized LoopTask addLoop(Context ctx, String name, String prompt, int intervalMinutes, String workspace, boolean notifyOnComplete) {
        List<LoopTask> loops = loadLoops(ctx);
        LoopTask t = new LoopTask();
        t.id = "loop_" + System.currentTimeMillis() + "_" + (1000 + RNG.nextInt(9000));
        t.name = name != null ? name.trim() : "";
        t.prompt = prompt != null ? prompt.trim() : "";
        t.intervalMinutes = Math.max(5, intervalMinutes);
        t.workspace = !TextUtils.isEmpty(workspace) ? sanitizeWorkspaceName(workspace) : getActiveWorkspace(ctx);
        t.notifyOnComplete = notifyOnComplete;
        loops.add(t);
        saveLoops(ctx, loops);
        return t;
    }

    public static synchronized int deleteLoopsMatching(Context ctx, String idOrPromptPrefix) {
        if (TextUtils.isEmpty(idOrPromptPrefix)) return 0;
        String target = idOrPromptPrefix.trim();
        String lower = target.toLowerCase(Locale.US);
        List<LoopTask> loops = loadLoops(ctx);
        int removed = 0;
        for (int i = loops.size() - 1; i >= 0; i--) {
            LoopTask lt = loops.get(i);
            boolean matchId = target.equalsIgnoreCase(lt.id);
            boolean matchName = !TextUtils.isEmpty(lt.name) && lt.name.equalsIgnoreCase(target);
            boolean matchPrompt = lt.prompt != null && lt.prompt.toLowerCase(Locale.US).startsWith(lower);
            if (matchId || matchName || matchPrompt) {
                loops.remove(i);
                removed++;
            }
        }
        if (removed > 0) {
            saveLoops(ctx, loops);
        }
        return removed;
    }

    public static synchronized boolean deleteLoop(Context ctx, String loopId) {
        if (TextUtils.isEmpty(loopId)) return false;
        String q = loopId.trim();
        List<LoopTask> loops = loadLoops(ctx);
        boolean removed = false;
        for (int i = loops.size() - 1; i >= 0; i--) {
            if (loops.get(i).id != null && q.equalsIgnoreCase(loops.get(i).id)) {
                loops.remove(i);
                removed = true;
            }
        }
        if (!removed) {
            for (int i = 0; i < loops.size(); i++) {
                String n = loops.get(i).name;
                if (!TextUtils.isEmpty(n) && q.equalsIgnoreCase(n.trim())) {
                    loops.remove(i);
                    removed = true;
                    break;
                }
            }
        }
        if (removed) {
            saveLoops(ctx, loops);
        }
        return removed;
    }

    /**
     * Schedules or cancels background periodic /loop execution via Android JobScheduler (0 idle RAM).
     */
    public static void syncLoopSchedule(Context ctx) {
        if (ctx == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) return;
        Context app = app(ctx);
        if (app == null) return;
        try {
            JobScheduler js = (JobScheduler) app.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null) return;
            int enabledCount = 0;
            for (LoopTask t : loadLoops(app)) {
                if (t.enabled && !TextUtils.isEmpty(t.prompt)) enabledCount++;
            }
            if (enabledCount <= 0) {
                js.cancel(JOB_ID_LOOPS);
                return;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                if (js.getPendingJob(JOB_ID_LOOPS) != null) return;
            } else {
                for (JobInfo info : js.getAllPendingJobs()) {
                    if (info != null && info.getId() == JOB_ID_LOOPS) return;
                }
            }
            ComponentName cn = new ComponentName(app, AuraLoopJobService.class);
            long intervalMs = 15L * 60_000L;
            JobInfo.Builder b = new JobInfo.Builder(JOB_ID_LOOPS, cn)
                    .setPeriodic(intervalMs)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY);
            try {
                b.setPersisted(true);
                js.schedule(b.build());
            } catch (Throwable permFallback) {
                JobInfo.Builder fb = new JobInfo.Builder(JOB_ID_LOOPS, cn)
                        .setPeriodic(intervalMs)
                        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY);
                js.schedule(fb.build());
            }
        } catch (Throwable ignore) {
        }
    }

    // ---- Full Workspace ZIP Export / Import & Encrypted Cloud Text Bundle ----
    private static boolean isAllowedSessionDir(String relPrefix, File f) {
        return f != null && f.isDirectory() && ".sessions".equals(f.getName())
                && relPrefix != null && relPrefix.matches("^projects/[a-zA-Z0-9_-]+$");
    }

    private static boolean isAllowedWorkspaceSubpath(String relPath) {
        if (TextUtils.isEmpty(relPath)) return false;
        String clean = relPath.replace('\\', '/').trim();
        while (clean.startsWith("/")) clean = clean.substring(1);
        if (clean.isEmpty() || clean.startsWith(".") || clean.contains("..")) {
            return false;
        }
        if (clean.contains("/.")) {
            return clean.matches("^projects/[a-zA-Z0-9_-]+/\\.sessions/[^/.][^/]*\\.json$");
        }
        for (String dir : EXPORTABLE_DIRS) {
            if (clean.startsWith(dir + "/")) return true;
        }
        return false;
    }

    private static boolean isLikelyBinaryFile(String name) {
        String lower = name.toLowerCase(Locale.US);
        return lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg")
                || lower.endsWith(".webp") || lower.endsWith(".gif") || lower.endsWith(".mp4")
                || lower.endsWith(".mp3") || lower.endsWith(".ogg") || lower.endsWith(".wav")
                || lower.endsWith(".pdf") || lower.endsWith(".zip") || lower.endsWith(".apk")
                || lower.endsWith(".bin") || lower.endsWith(".so") || lower.endsWith(".ico")
                || lower.endsWith(".docx") || lower.endsWith(".xlsx") || lower.endsWith(".pptx")
                || lower.endsWith(".m4a") || lower.endsWith(".flac") || lower.endsWith(".webm")
                || lower.endsWith(".gz") || lower.endsWith(".wasm") || lower.endsWith(".ttf")
                || lower.endsWith(".otf") || lower.endsWith(".woff") || lower.endsWith(".woff2");
    }

    public static File exportWorkspaceZip(Context ctx) throws Exception {
        Context app = app(ctx);
        if (app == null) throw new Exception("Missing context");
        File root = getRoot(app).getCanonicalFile();
        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        File cacheDir = new File(app.getFilesDir(), "cache");
        if (!cacheDir.exists()) cacheDir.mkdirs();
        File out = new File(cacheDir, "AuraGram_AI_Workspace_" + stamp + ".zip");
        long[] totalBytes = new long[]{0L};
        try (ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(out)))) {
            for (String dirName : EXPORTABLE_DIRS) {
                File dir = new File(root, dirName);
                if (dir.exists() && dir.isDirectory()) {
                    zipWorkspaceDir(zos, dir, dirName, totalBytes);
                }
            }
        } catch (Throwable e) {
            if (out.exists()) out.delete();
            throw e;
        }
        return out;
    }

    private static void zipWorkspaceDir(ZipOutputStream zos, File dir, String relPrefix, long[] totalBytes) throws Exception {
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File k : kids) {
            if (k.getName().startsWith(".") && !isAllowedSessionDir(relPrefix, k)) continue;
            String childRel = relPrefix + "/" + k.getName();
            if (k.isDirectory()) {
                zipWorkspaceDir(zos, k, childRel, totalBytes);
            } else if (k.isFile()) {
                if (relPrefix.endsWith("/.sessions") && !k.getName().endsWith(".json")) continue;
                long len = k.length();
                if (len > MAX_WORKSPACE_ZIP_ENTRY_BYTES) continue;
                if (totalBytes[0] + len > MAX_WORKSPACE_EXPORT_BYTES) {
                    throw new Exception("Workspace exceeds 15 MB ZIP limit");
                }
                zos.putNextEntry(new ZipEntry(childRel));
                try (InputStream is = new BufferedInputStream(new FileInputStream(k))) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = is.read(buf)) > 0) {
                        zos.write(buf, 0, n);
                    }
                }
                zos.closeEntry();
                totalBytes[0] += len;
            }
        }
    }

    public static int importWorkspaceZip(Context ctx, InputStream in) throws Exception {
        Context app = app(ctx);
        if (app == null || in == null) return 0;
        getRoot(app); // ensure base folders exist
        int imported = 0;
        int entryCount = 0;
        final int MAX_WORKSPACE_ZIP_ENTRIES = 500;
        long totalBytes = 0L;
        byte[] buf = new byte[8192];
        try (ZipInputStream zis = new ZipInputStream(new BufferedInputStream(in))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (++entryCount > MAX_WORKSPACE_ZIP_ENTRIES) break;
                if (entry.isDirectory()) {
                    zis.closeEntry();
                    continue;
                }
                String rel = (entry.getName() != null ? entry.getName() : "").replace('\\', '/').trim();
                while (rel.startsWith("/")) rel = rel.substring(1);
                if (!isAllowedWorkspaceSubpath(rel)) {
                    zis.closeEntry();
                    continue;
                }
                File dest = resolveSafe(app, rel);
                if (dest.isDirectory()) {
                    zis.closeEntry();
                    continue;
                }
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                long entryBytes = 0L;
                int n;
                while ((n = zis.read(buf)) > 0) {
                    entryBytes += n;
                    if (entryBytes > MAX_WORKSPACE_ZIP_ENTRY_BYTES) {
                        throw new IOException("ZIP entry exceeds 2 MB safety limit: " + rel);
                    }
                    if ((totalBytes + entryBytes) > MAX_WORKSPACE_EXPORT_BYTES) {
                        throw new IOException("Workspace ZIP exceeds 15 MB total safety limit");
                    }
                    baos.write(buf, 0, n);
                }
                totalBytes += entryBytes;
                if (dest.getParentFile() != null) dest.getParentFile().mkdirs();
                try (FileOutputStream fos = new FileOutputStream(dest)) {
                    fos.write(baos.toByteArray());
                }
                zis.closeEntry();
                imported++;
            }
        }
        return imported;
    }

    public static JSONObject exportWorkspaceTextBundle(Context ctx) throws Exception {
        Context app = app(ctx);
        if (app == null) throw new Exception("Missing context");
        File root = getRoot(app).getCanonicalFile();
        JSONArray files = new JSONArray();
        int[] rawBytes = new int[]{0};
        for (String dirName : EXPORTABLE_DIRS) {
            File dir = new File(root, dirName);
            if (dir.exists() && dir.isDirectory()) {
                collectTextFilesForBundle(dir, dirName, files, rawBytes);
            }
        }
        JSONObject out = new JSONObject();
        out.put("files", files);
        out.put("count", files.length());
        out.put("rawBytes", rawBytes[0]);
        return out;
    }

    private static void collectTextFilesForBundle(File dir, String relPrefix, JSONArray files, int[] rawBytes) throws Exception {
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File k : kids) {
            if (k.getName().startsWith(".") && !isAllowedSessionDir(relPrefix, k)) continue;
            String childRel = relPrefix + "/" + k.getName();
            if (k.isDirectory()) {
                collectTextFilesForBundle(k, childRel, files, rawBytes);
            } else if (k.isFile()) {
                if (relPrefix.endsWith("/.sessions") && !k.getName().endsWith(".json")) continue;
                if (isLikelyBinaryFile(k.getName())) continue;
                long len = k.length();
                if (len > MAX_CLOUD_BUNDLE_FILE_BYTES) continue;
                if (rawBytes[0] + len > MAX_CLOUD_BUNDLE_RAW_BYTES) continue;
                String txt = readTextRaw(k, MAX_CLOUD_BUNDLE_FILE_BYTES);
                if (txt.indexOf('\0') >= 0) continue;
                JSONObject item = new JSONObject();
                item.put("path", childRel);
                item.put("content", txt);
                files.put(item);
                rawBytes[0] += txt.getBytes(StandardCharsets.UTF_8).length;
            }
        }
    }

    public static int importWorkspaceTextBundle(Context ctx, JSONObject bundle) throws Exception {
        Context app = app(ctx);
        if (app == null || bundle == null) return 0;
        JSONArray files = bundle.optJSONArray("files");
        if (files == null) return 0;
        int restored = 0;
        for (int i = 0; i < files.length(); i++) {
            JSONObject item = files.optJSONObject(i);
            if (item == null || item.isNull("path")) continue;
            String rel = item.optString("path", "").replace('\\', '/').trim();
            while (rel.startsWith("/")) rel = rel.substring(1);
            if (!isAllowedWorkspaceSubpath(rel)) continue;
            File dest = resolveSafe(app, rel);
            if (dest.isDirectory()) continue;
            writeTextRawStrict(dest, item.isNull("content") ? "" : item.optString("content", ""));
            restored++;
        }
        return restored;
    }

    public static long computeWorkspaceSize(Context ctx) {
        return dirSize(getRoot(ctx));
    }

    private static long dirSize(File f) {
        if (f == null || !f.exists()) return 0;
        if (f.isFile()) return f.length();
        long sum = 0;
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) sum += dirSize(k);
        }
        return sum;
    }

    private static void deleteRecursive(File f) {
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) {
                for (File k : kids) deleteRecursive(k);
            }
        }
        f.delete();
    }

    public static String readTextRaw(File f, int maxChars) {
        try (FileInputStream fis = new FileInputStream(f);
             BufferedReader br = new BufferedReader(new InputStreamReader(fis, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[4096];
            int n;
            while ((n = br.read(buf)) > 0 && sb.length() < maxChars) {
                sb.append(buf, 0, Math.min(n, maxChars - sb.length()));
            }
            return sb.toString();
        } catch (Throwable e) {
            return "";
        }
    }

    public static void writeTextRawStrict(File f, String content) throws IOException {
        if (f == null) throw new IOException("Null target file");
        if (f.exists() && f.isDirectory()) {
            throw new IOException("Target path is a directory: " + f.getName());
        }
        File parent = f.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        byte[] bytes = (content != null ? content : "").getBytes(StandardCharsets.UTF_8);
        File tmp = parent != null ? new File(parent, "." + f.getName() + ".tmp." + Thread.currentThread().getId()) : null;
        if (tmp != null) {
            try {
                try (FileOutputStream fos = new FileOutputStream(tmp)) {
                    fos.write(bytes);
                    try { fos.getFD().sync(); } catch (Throwable ignore) {}
                }
                if (tmp.renameTo(f)) {
                    return;
                }
            } catch (Throwable ignore) {
            } finally {
                if (tmp.exists()) tmp.delete();
            }
        }
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(bytes);
        }
    }

    public static void writeTextRaw(File f, String content) {
        try {
            writeTextRawStrict(f, content);
        } catch (Throwable ignore) {
        }
    }

    private static String readStream(InputStream is, int maxChars) {
        if (is == null) return "";
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[4096];
            int n;
            while ((n = br.read(buf)) > 0 && sb.length() < maxChars) {
                sb.append(buf, 0, Math.min(n, maxChars - sb.length()));
            }
            return sb.toString();
        } catch (Throwable e) {
            return "";
        }
    }
}
