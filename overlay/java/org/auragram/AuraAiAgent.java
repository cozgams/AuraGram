package org.auragram;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.SQLite.SQLiteCursor;
import org.telegram.SQLite.SQLiteDatabase;
import org.telegram.messenger.AccountInstance;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.ChatObject;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.MessagesStorage;
import org.telegram.messenger.R;
import org.telegram.messenger.SendMessagesHelper;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.browser.Browser;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.NativeByteBuffer;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_account;
import org.telegram.tgnet.tl.TL_keyboard;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.INavigationLayout;
import org.telegram.ui.ChatActivity;
import org.telegram.ui.Components.ViewPagerFixed;
import org.telegram.ui.LaunchActivity;
import org.telegram.ui.MainTabsActivity;
import org.telegram.ui.ViewPagerActivity;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Hermes + Antigravity + OpenCode Autonomous Multi-Step Agent Engine for AuraGram.
 * - Unified 6-in-1 Mode Selector (Auto, Plan, Build, Chat, Telegram, Research)
 * - 134 native Telegram, Mini App, Vault, UI Navigation, Shell, File, Web, Preview, Memory, Skill, Loop, Workflow, Trigger, Browser Profile, Audio, TTS, Doc Reader, Live Sites, Cloud Crons, Push, Sandbox, Saved Backup, Currency, Wikipedia, Charts, Offline QR, Universal HTTP+SSE MCP & Plugin tools (v45.7)
 * - Real-time streaming, multi-tool execution, file diffs & 1-tap undo, smart context compaction, multi-session storage
 * - 0 MB background RAM when idle (single lazy thread, headless /loop runner via JobScheduler)
 */
public final class AuraAiAgent {

    private static final String PREFS = "auragram_ai_agent";
    private static final String KEY_MODE = "ai_mode";
    private static final String KEY_FULL_ACCESS = "ai_full_access";
    private static final String KEY_PROTECT_SECRETS = "ai_protect_secrets";
    private static final String KEY_MAX_STEPS = "ai_max_steps";
    private static final String KEY_AUTO_COMPACT = "ai_auto_compact";
    private static final String KEY_CUSTOM_PERSONA = "ai_custom_persona";
    private static final String KEY_ACTIVE_SESSION = "ai_active_session";

    public static final int MODE_AUTO = 0;
    public static final int MODE_PLAN = 1;
    public static final int MODE_BUILD = 2;
    public static final int MODE_CHAT = 3;
    public static final int MODE_TELEGRAM = 4;
    public static final int MODE_RESEARCH = 5;

    public static final String[] MODE_NAMES = new String[]{
            "Auto", "Plan", "Build", "Chat", "Telegram", "Research"
    };

    public static final String[] MODE_DESCRIPTIONS = new String[]{
            "Smart balance of planning & doing",
            "Plan safely first (no edits or sends)",
            "Build apps & run tools automatically",
            "Fast everyday chat without tools",
            "Manage chats, groups & Account Vault",
            "Search the web & connected tools"
    };

    public static final class UiMessage {
        public String id = UUID.randomUUID().toString();
        public String role; // "user" or "assistant"
        public String text = "";
        public String trace = ""; // collapsible tool steps / diffs
        public String meta = ""; // e.g. "Gemini 2.5 Flash · 1.2s · 3 tools"
        public String previewRelPath = ""; // non-empty => show "Open Live Preview" card
        public String pendingActionJson = ""; // non-empty => show Confirm / Cancel card
        public String pendingActionSummary = "";
        public long pendingAccountUserId = 0; // locks Telegram send actions to originating account!
        public boolean hasImage = false;
        public long timestampMs = System.currentTimeMillis();

        public JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("role", role);
            o.put("text", text != null ? text : "");
            o.put("trace", trace != null ? trace : "");
            o.put("meta", meta != null ? meta : "");
            o.put("previewRelPath", previewRelPath != null ? previewRelPath : "");
            o.put("pendingActionJson", pendingActionJson != null ? pendingActionJson : "");
            o.put("pendingActionSummary", pendingActionSummary != null ? pendingActionSummary : "");
            o.put("pendingAccountUserId", pendingAccountUserId);
            o.put("hasImage", hasImage);
            o.put("timestampMs", timestampMs);
            return o;
        }

        public static UiMessage fromJson(JSONObject o) {
            UiMessage m = new UiMessage();
            m.id = optStr(o, "id", UUID.randomUUID().toString());
            m.role = optStr(o, "role", "assistant");
            m.text = optStr(o, "text", "");
            m.trace = optStr(o, "trace", "");
            m.meta = optStr(o, "meta", "");
            m.previewRelPath = optStr(o, "previewRelPath", "");
            m.pendingActionJson = optStr(o, "pendingActionJson", "");
            m.pendingActionSummary = optStr(o, "pendingActionSummary", "");
            m.pendingAccountUserId = o.optLong("pendingAccountUserId", 0);
            m.hasImage = o.optBoolean("hasImage", false);
            m.timestampMs = o.optLong("timestampMs", System.currentTimeMillis());
            return m;
        }
    }

    public static final class SessionInfo {
        public final String id;
        public final String title;
        public final int messageCount;
        public final long updatedMs;

        public SessionInfo(String id, String title, int messageCount, long updatedMs) {
            this.id = id;
            this.title = title;
            this.messageCount = messageCount;
            this.updatedMs = updatedMs;
        }
    }

    public interface RunCallback {
        void onStatus(String status);
        void onStreamText(String partialText);
        void onFinished(UiMessage reply);
    }

    private static final ExecutorService EXEC = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "AuraAgentExec");
        t.setDaemon(true);
        return t;
    });
    private static final ExecutorService LOOP_EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "AuraLoopExec");
        t.setDaemon(true);
        return t;
    });
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Pattern TOOL_PATTERN = Pattern.compile("<tool_call>\\s*(?:```(?:json)?\\s*)?(\\{.*?\\})(?:\\s*```)?\\s*</tool_call>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern THINK_PATTERN = Pattern.compile("<think(?:ing)?>(.*?)</think(?:ing)?>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern FILE_MENTION_PATTERN = Pattern.compile("@([a-zA-Z0-9_./-]+\\.[a-zA-Z0-9]{1,8})");
    public static final int AUTO_COMPRESS_TOKEN_THRESHOLD = 9000;
    private static final java.util.concurrent.locks.ReentrantLock LOOP_LOCK = new java.util.concurrent.locks.ReentrantLock();
    private static final ThreadLocal<Boolean> IN_LOOP_EXEC = new ThreadLocal<>();
    private static final String LOOP_CHANNEL_ID = "auragram_ai_loops";
    private static final int LOOP_NOTIFY_ID = 9431;

    private AuraAiAgent() {
    }

    private static SharedPreferences prefs(Context ctx) {
        Context c = ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
        return c != null ? c.getSharedPreferences(PREFS, Context.MODE_PRIVATE) : null;
    }

    public static int getMode(Context ctx) {
        SharedPreferences p = prefs(ctx);
        int m = p != null ? p.getInt(KEY_MODE, MODE_AUTO) : MODE_AUTO;
        return (m >= 0 && m < MODE_NAMES.length) ? m : MODE_AUTO;
    }

    public static void setMode(Context ctx, int mode) {
        SharedPreferences p = prefs(ctx);
        if (p != null) p.edit().putInt(KEY_MODE, Math.max(0, Math.min(MODE_NAMES.length - 1, mode))).apply();
    }

    public static boolean isFullAccess(Context ctx) {
        SharedPreferences p = prefs(ctx);
        return p == null || p.getBoolean(KEY_FULL_ACCESS, true);
    }

    public static void setFullAccess(Context ctx, boolean on) {
        SharedPreferences p = prefs(ctx);
        if (p != null) p.edit().putBoolean(KEY_FULL_ACCESS, on).apply();
    }

    public static boolean isProtectSecrets(Context ctx) {
        SharedPreferences p = prefs(ctx);
        return p == null || p.getBoolean(KEY_PROTECT_SECRETS, true);
    }

    public static void setProtectSecrets(Context ctx, boolean on) {
        SharedPreferences p = prefs(ctx);
        if (p != null) p.edit().putBoolean(KEY_PROTECT_SECRETS, on).apply();
    }

    public static int getMaxSteps(Context ctx) {
        SharedPreferences p = prefs(ctx);
        return p != null ? p.getInt(KEY_MAX_STEPS, 8) : 8;
    }

    public static void setMaxSteps(Context ctx, int steps) {
        SharedPreferences p = prefs(ctx);
        if (p != null) p.edit().putInt(KEY_MAX_STEPS, Math.max(2, Math.min(15, steps))).apply();
    }

    public static boolean isAutoCompact(Context ctx) {
        SharedPreferences p = prefs(ctx);
        return p == null || p.getBoolean(KEY_AUTO_COMPACT, true);
    }

    public static void setAutoCompact(Context ctx, boolean on) {
        SharedPreferences p = prefs(ctx);
        if (p != null) p.edit().putBoolean(KEY_AUTO_COMPACT, on).apply();
    }

    public static String getCustomPersona(Context ctx) {
        SharedPreferences p = prefs(ctx);
        return p != null ? p.getString(KEY_CUSTOM_PERSONA, "") : "";
    }

    public static void setCustomPersona(Context ctx, String text) {
        SharedPreferences p = prefs(ctx);
        if (p != null) p.edit().putString(KEY_CUSTOM_PERSONA, text != null ? text.trim() : "").apply();
    }

    // ---- Multi-Session Management (Per Project Workspace, Antigravity / OpenCode style!) ----
    public static String getActiveSessionId(Context ctx) {
        String ws = AuraAiWorkspace.getActiveWorkspace(ctx);
        SharedPreferences p = prefs(ctx);
        String key = KEY_ACTIVE_SESSION + "_" + ws;
        String id = p != null ? p.getString(key, "") : "";
        if (TextUtils.isEmpty(id)) {
            id = "session_default";
            if (p != null) p.edit().putString(key, id).apply();
        }
        return id;
    }

    public static String createNewSession(Context ctx) {
        String ws = AuraAiWorkspace.getActiveWorkspace(ctx);
        String id = "session_" + System.currentTimeMillis();
        SharedPreferences p = prefs(ctx);
        if (p != null) p.edit().putString(KEY_ACTIVE_SESSION + "_" + ws, id).apply();
        saveMessages(ctx, id, new ArrayList<>());
        return id;
    }

    public static void switchSession(Context ctx, String sessionId) {
        String ws = AuraAiWorkspace.getActiveWorkspace(ctx);
        SharedPreferences p = prefs(ctx);
        if (p != null && !TextUtils.isEmpty(sessionId)) {
            p.edit().putString(KEY_ACTIVE_SESSION + "_" + ws, sessionId).apply();
        }
    }

    public static void deleteSession(Context ctx, String sessionId) {
        String ws = AuraAiWorkspace.getActiveWorkspace(ctx);
        File f = new File(AuraAiWorkspace.getWorkspaceSessionsDir(ctx, ws), sessionId + ".json");
        if (f.exists()) f.delete();
        if (sessionId.equals(getActiveSessionId(ctx))) {
            createNewSession(ctx);
        }
    }

    public static List<SessionInfo> listSessions(Context ctx) {
        String ws = AuraAiWorkspace.getActiveWorkspace(ctx);
        File dir = AuraAiWorkspace.getWorkspaceSessionsDir(ctx, ws);
        File[] files = dir.listFiles((d, n) -> n.endsWith(".json"));
        List<SessionInfo> out = new ArrayList<>();
        if (files != null) {
            Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
            for (File f : files) {
                String id = f.getName().replace(".json", "");
                List<UiMessage> msgs = loadMessages(ctx, id);
                String title = "New Chat";
                for (UiMessage m : msgs) {
                    if ("user".equals(m.role) && !TextUtils.isEmpty(m.text)) {
                        title = m.text.replace('\n', ' ').trim();
                        if (title.length() > 38) title = title.substring(0, 38) + "...";
                        break;
                    }
                }
                out.add(new SessionInfo(id, title, msgs.size(), f.lastModified()));
            }
        }
        return out;
    }

    public static List<UiMessage> loadMessages(Context ctx, String sessionId) {
        return loadMessages(ctx, AuraAiWorkspace.getActiveWorkspace(ctx), sessionId);
    }

    public static List<UiMessage> loadMessages(Context ctx, String workspace, String sessionId) {
        List<UiMessage> list = new ArrayList<>();
        String ws = AuraAiWorkspace.sanitizeWorkspaceName(workspace);
        File f = new File(AuraAiWorkspace.getWorkspaceSessionsDir(ctx, ws), sessionId + ".json");
        if (!f.exists()) return list;
        try {
            JSONArray arr = new JSONArray(AuraAiWorkspace.readTextRaw(f, 2_097_152));
            for (int i = 0; i < arr.length(); i++) {
                list.add(UiMessage.fromJson(arr.getJSONObject(i)));
            }
        } catch (Throwable ignore) {
        }
        return list;
    }

    public static void saveMessages(Context ctx, String sessionId, List<UiMessage> list) {
        saveMessages(ctx, AuraAiWorkspace.getActiveWorkspace(ctx), sessionId, list);
    }

    public static void saveMessages(Context ctx, String workspace, String sessionId, List<UiMessage> list) {
        try {
            String ws = AuraAiWorkspace.sanitizeWorkspaceName(workspace);
            File f = new File(AuraAiWorkspace.getWorkspaceSessionsDir(ctx, ws), sessionId + ".json");
            JSONArray arr = new JSONArray();
            int start = Math.max(0, list.size() - 60);
            for (int i = start; i < list.size(); i++) {
                arr.put(list.get(i).toJson());
            }
            AuraAiWorkspace.writeTextRaw(f, arr.toString());
        } catch (Throwable ignore) {
        }
    }

    public static void clearSession(Context ctx, String sessionId) {
        saveMessages(ctx, sessionId, new ArrayList<>());
    }

    /**
     * OpenCode-style Session Fork: duplicates current session into a new branch so you can
     * explore an alternative approach without overwriting your existing chat.
     */
    public static String forkSession(Context ctx, String sourceSessionId) {
        List<UiMessage> orig = loadMessages(ctx, sourceSessionId);
        String newId = createNewSession(ctx);
        saveMessages(ctx, newId, orig);
        return newId;
    }

    public static int estimateHistoryTokens(List<UiMessage> history) {
        if (history == null) return 0;
        int chars = 0;
        for (UiMessage m : history) {
            if (m.text != null) chars += m.text.length();
        }
        return Math.max(0, chars / 4);
    }

    public static int estimateSessionTokens(Context ctx, String sessionId) {
        return estimateHistoryTokens(loadMessages(ctx, sessionId)) + 750;
    }

    public static String buildContextReport(Context ctx, String sessionId) {
        List<UiMessage> history = loadMessages(ctx, sessionId);
        int histTok = estimateHistoryTokens(history);
        int sysTok = Math.max(400, buildSystemPrompt(ctx, getMode(ctx)).length() / 4);
        int totalTok = histTok + sysTok;
        int pct = Math.min(100, (int) ((histTok * 100L) / Math.max(1, AUTO_COMPRESS_TOKEN_THRESHOLD)));
        String lastUndo = AuraAiWorkspace.getLastUndoRelPath(ctx);
        return "Aura AI Context & Token Budget:\n"
                + "- Workspace: " + AuraAiWorkspace.getActiveWorkspace(ctx) + "\n"
                + "- Session Messages: " + history.size() + "\n"
                + "- History Tokens: ~" + histTok + " / " + AUTO_COMPRESS_TOKEN_THRESHOLD + " (" + pct + "% before auto-compress)\n"
                + "- System + Memory + Skills: ~" + sysTok + " tok\n"
                + "- Total Next Request: ~" + totalTok + " tok\n"
                + "- Auto-Compress: " + (isAutoCompact(ctx) ? "ON (LLM structured checkpoint)" : "OFF") + "\n"
                + "- AI Team: " + AuraAiTeam.getModeLabel(ctx) + " (" + AuraAiTeam.describeRoster(ctx) + ")\n"
                + "- Last Editable Undo: " + (TextUtils.isEmpty(lastUndo) ? "(none)" : lastUndo);
    }

    /**
     * Real OpenCode-style LLM Context Compaction:
     * Compresses older turns into a dense structured checkpoint (Goal, Files, Decisions, Next Steps)
     * while preserving the latest turns verbatim — slashing token usage by ~75% without losing memory!
     */
    public static String compactSessionNow(Context ctx, String sessionId, int keepRecentTurns, RunCallback cb) {
        return compactSessionNow(ctx, sessionId, keepRecentTurns, cb, null);
    }

    public static String compactSessionNow(Context ctx, String sessionId, int keepRecentTurns, RunCallback cb, AtomicBoolean cancelled) {
        return compactSessionNow(ctx, AuraAiWorkspace.getActiveWorkspace(ctx), sessionId, keepRecentTurns, cb, cancelled);
    }

    public static String compactSessionNow(Context ctx, String workspace, String sessionId, int keepRecentTurns, RunCallback cb, AtomicBoolean cancelled) {
        List<UiMessage> history = loadMessages(ctx, workspace, sessionId);
        if (!history.isEmpty()) {
            UiMessage tail = history.get(history.size() - 1);
            if ("user".equals(tail.role) && tail.text != null && tail.text.trim().equalsIgnoreCase("/compact")) {
                history.remove(history.size() - 1);
            }
        }
        int keep = Math.max(2, keepRecentTurns);
        if (history.size() <= keep) {
            return "Context is already compact (" + history.size() + " messages, ~" + estimateHistoryTokens(history) + " tokens).";
        }
        int beforeTokens = estimateHistoryTokens(history);
        int cut = history.size() - keep;
        StringBuilder transcript = new StringBuilder();
        for (int i = 0; i < cut; i++) {
            UiMessage m = history.get(i);
            String txt = m.text != null ? m.text.trim() : "";
            if (txt.length() > 900) txt = txt.substring(0, 900) + "...";
            transcript.append("user".equals(m.role) ? "User: " : "Assistant: ").append(txt).append("\n\n");
            if (transcript.length() > 16000) break;
        }

        if (cb != null) postStatus(cb, "Auto-compressing " + cut + " earlier messages...");

        String compressedSummary = "";
        try {
            List<AuraAiKeyRouter.ChatMsg> req = new ArrayList<>();
            req.add(new AuraAiKeyRouter.ChatMsg("system",
                    "You are an AI context compressor (OpenCode style). Compress the conversation history into a concise, high-density structured checkpoint under 240 words with 4 bullet sections:\n"
                            + "1. Goal & User Preferences\n"
                            + "2. Files / Mini Apps / Actions Completed\n"
                            + "3. Key Decisions & Bugs Fixed\n"
                            + "4. Current State & Next Steps\n"
                            + "Preserve exact file paths, IDs, usernames, and technical details. Output plain text only."));
            req.add(new AuraAiKeyRouter.ChatMsg("user", transcript.toString()));
            if (cancelled == null || !cancelled.get()) {
                AuraAiKeyRouter.CompletionResult res = AuraAiKeyRouter.complete(ctx, req, AuraAiKeyRouter.TIER_FAST, false, null, cancelled);
                if (res.ok && !TextUtils.isEmpty(res.text)) {
                    String cleaned = stripThinkTags(res.text);
                    if (!TextUtils.isEmpty(cleaned)) {
                        compressedSummary = cleaned;
                    }
                }
            }
        } catch (Throwable ignore) {
        }

        if (cancelled != null && cancelled.get()) {
            return "Cancelled.";
        }

        // Offline extractive fallback if network unavailable
        if (TextUtils.isEmpty(compressedSummary)) {
            StringBuilder fb = new StringBuilder("Key earlier turns:\n");
            for (int i = 0; i < cut; i++) {
                UiMessage m = history.get(i);
                String sn = (m.text != null ? m.text : "").replace('\n', ' ').trim();
                if (sn.length() > 160) sn = sn.substring(0, 160) + "...";
                fb.append("- ").append(m.role).append(": ").append(sn).append("\n");
            }
            compressedSummary = fb.toString().trim();
        }

        List<UiMessage> compacted = new ArrayList<>();
        UiMessage checkpoint = new UiMessage();
        checkpoint.role = "assistant";
        checkpoint.text = "[Compressed Context Checkpoint — " + cut + " earlier messages]\n" + compressedSummary;
        checkpoint.meta = "Context Auto-Compressed";
        compacted.add(checkpoint);
        for (int i = cut; i < history.size(); i++) {
            compacted.add(history.get(i));
        }
        saveMessages(ctx, workspace, sessionId, compacted);

        int afterTokens = estimateHistoryTokens(compacted);
        int saved = Math.max(0, beforeTokens - afterTokens);
        int pct = beforeTokens > 0 ? (int) ((saved * 100L) / beforeTokens) : 0;
        return "Compressed " + cut + " older messages into 1 structured checkpoint (saved ~" + saved + " tokens, " + pct + "% smaller). Kept latest " + keep + " messages intact.";
    }

    /**
     * Expands OpenCode-style @file mentions (e.g. @projects/general/index.html) directly into prompt context.
     */
    private static String expandFileMentions(Context ctx, String userText) {
        if (TextUtils.isEmpty(userText) || !userText.contains("@")) return userText;
        Matcher m = FILE_MENTION_PATTERN.matcher(userText);
        StringBuilder attached = new StringBuilder();
        int count = 0;
        java.util.HashSet<String> seen = new java.util.HashSet<>();
        while (m.find() && count < 3) {
            String rel = m.group(1);
            String low = rel != null ? rel.toLowerCase(Locale.US) : "";
            if (low.endsWith(".png") || low.endsWith(".jpg") || low.endsWith(".jpeg") || low.endsWith(".webp")
                    || low.endsWith(".gif") || low.endsWith(".mp3") || low.endsWith(".wav") || low.endsWith(".ogg")
                    || low.endsWith(".mp4") || low.endsWith(".zip") || low.endsWith(".apk") || low.endsWith(".pdf")
                    || low.endsWith(".docx") || low.endsWith(".xlsx") || low.endsWith(".pptx")) {
                continue;
            }
            try {
                File f = AuraAiWorkspace.resolveSafe(ctx, rel);
                String canon = f.getCanonicalPath();
                if (!seen.add(canon)) continue;
                if (f.exists() && f.isFile()) {
                    String content = AuraAiWorkspace.readTextRaw(f, 6144);
                    if (content != null && content.indexOf('\0') >= 0) continue;
                    attached.append("\n\n[Referenced Workspace File: ").append(rel).append("]\n").append(content);
                    count++;
                }
            } catch (Throwable ignore) {
            }
        }
        return count > 0 ? (userText + attached) : userText;
    }

    // ---- Main Agent Turn Execution ----
    public static AtomicBoolean runTurnAsync(
            Context ctx,
            int currentAccount,
            String sessionId,
            String userText,
            String attachedImageBase64,
            String attachedImageMime,
            RunCallback cb
    ) {
        return runTurnOnExecutor(EXEC, ctx, currentAccount, sessionId, userText, attachedImageBase64, attachedImageMime, cb);
    }

    private static AtomicBoolean runTurnOnExecutor(
            ExecutorService executor,
            Context ctx,
            int currentAccount,
            String sessionId,
            String userText,
            String attachedImageBase64,
            String attachedImageMime,
            RunCallback cb
    ) {
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        executor.execute(() -> {
            UiMessage reply = new UiMessage();
            reply.role = "assistant";
            try {
                if (cancelled.get()) {
                    reply.text = "Stopped.";
                    reply.meta = "Stopped";
                    finish(cb, reply);
                    return;
                }
                final int turnAccount = currentAccount >= 0 ? currentAccount : UserConfig.selectedAccount;
                final String turnWorkspace = AuraAiWorkspace.getActiveWorkspace(ctx);
                // 1. Instant local & OpenCode slash commands
                String trimmed = userText != null ? userText.trim() : "";
                if (trimmed.equalsIgnoreCase("/compact")) {
                    String summary = compactSessionNow(ctx, turnWorkspace, sessionId, 4, cb, cancelled);
                    reply.text = summary;
                    reply.meta = "Context Compressor";
                    finish(cb, reply);
                    return;
                }
                if (trimmed.toLowerCase(Locale.US).startsWith("/imagine ")) {
                    String imgPrompt = trimmed.substring(9).trim();
                    postStatus(cb, "Generating image (AI Key / Flux 2 Klein)...");
                    String[] imgOut = AuraAiKeyRouter.generateImageWithRouting(ctx, imgPrompt, "auto", "", "auto", cancelled);
                    if (cancelled != null && cancelled.get()) {
                        reply.text = "Stopped.";
                        finish(cb, reply);
                        return;
                    }
                    String imgRes = imgOut[0];
                    String imgEngine = !TextUtils.isEmpty(imgOut[1]) ? imgOut[1] : "Image Generator";
                    if (imgRes.startsWith("ERROR:")) {
                        reply.text = imgRes;
                        reply.meta = "Image Error";
                    } else {
                        reply.text = "Generated image via " + imgEngine + " saved to `" + imgRes + "`.\nTap Open Live Preview below to view it.";
                        reply.previewRelPath = imgRes;
                        reply.meta = imgEngine;
                    }
                    finish(cb, reply);
                    return;
                }
                if (trimmed.startsWith("/")) {
                    String localRes = handleSlashCommand(ctx, turnAccount, sessionId, trimmed, cancelled);
                    if (localRes != null) {
                        reply.text = localRes;
                        reply.meta = "Local Engine · Offline";
                        finish(cb, reply);
                        return;
                    }
                }

                int mode = getMode(ctx);
                // 1b. Automatic OpenCode-style Context Compression before prompt exceeds free-tier budget
                if (isAutoCompact(ctx)) {
                    List<UiMessage> curHist = loadMessages(ctx, turnWorkspace, sessionId);
                    if (curHist.size() > 14 || estimateHistoryTokens(curHist) > AUTO_COMPRESS_TOKEN_THRESHOLD) {
                        compactSessionNow(ctx, turnWorkspace, sessionId, 6, cb, cancelled);
                    }
                }
                String effectivePrompt = expandFileMentions(ctx, userText);

                // 2. Automatic Multi-Model AI Team (Lovable / Replit style — zero /swarm commands needed!)
                if (AuraAiTeam.shouldActivateTeam(ctx, mode, userText, !TextUtils.isEmpty(attachedImageBase64))) {
                    AuraAiTeam.TeamResult teamRes = AuraAiTeam.runTeamTask(ctx, effectivePrompt, st -> postStatus(cb, st), cancelled);
                    reply.text = teamRes.finalAnswer;
                    reply.trace = teamRes.teamTrace;
                    reply.previewRelPath = teamRes.previewRelPath;
                    reply.meta = teamRes.meta;
                    finish(cb, reply);
                    return;
                }

                int maxSteps = (mode == MODE_CHAT) ? 1 : getMaxSteps(ctx);
                int preferredTier = (mode == MODE_CHAT) ? AuraAiKeyRouter.TIER_FAST
                        : (mode == MODE_PLAN || mode == MODE_BUILD || mode == MODE_RESEARCH) ? AuraAiKeyRouter.TIER_SMART
                        : AuraAiKeyRouter.TIER_ANY;

                List<AuraAiKeyRouter.ChatMsg> convo = buildPromptConversation(ctx, turnWorkspace, sessionId, mode, userText, effectivePrompt, attachedImageBase64, attachedImageMime);
                StringBuilder traceBuf = new StringBuilder();
                int toolCount = 0;
                long totalLatency = 0;
                String lastKeyUsed = "";
                String lastModelUsed = "";
                Map<String, Integer> sigCounts = new HashMap<>();
                String lastToolSummary = "";
                int malformedRetries = 0;

                for (int step = 1; step <= maxSteps; step++) {
                    if (cancelled.get()) {
                        reply.text = "Stopped.";
                        break;
                    }
                    final int sNum = step;
                    postStatus(cb, step == 1 ? ("Thinking (" + MODE_NAMES[mode] + ")...") : ("Step " + sNum + " · Reasoning..."));

                    boolean shouldStream = true;
                    AuraAiKeyRouter.CompletionResult res = AuraAiKeyRouter.complete(
                            ctx,
                            convo,
                            preferredTier,
                            shouldStream,
                            (delta, acc) -> {
                                String visible = visibleStreamingPrefix(acc);
                                if (!visible.isEmpty()) {
                                    postStream(cb, visible);
                                }
                            },
                            cancelled
                    );

                    if (!res.ok) {
                        reply.text = res.error;
                        reply.trace = traceBuf.toString().trim();
                        reply.meta = "Router Error";
                        finish(cb, reply);
                        return;
                    }

                    totalLatency += res.latencyMs;
                    lastKeyUsed = res.usedKeyLabel;
                    lastModelUsed = res.usedModel;
                    String raw = res.text != null ? res.text : "";
                    String[] thinkSplit = splitThinkBlocks(raw);
                    if (!TextUtils.isEmpty(thinkSplit[0])) {
                        String th = thinkSplit[0];
                        if (th.length() > 600) th = th.substring(0, 600) + "...";
                        traceBuf.append("Reasoning: ").append(th.replace('\n', ' ')).append("\n");
                    }
                    String rawForTools = thinkSplit[1];

                    // Check if model requested 1..4 tool calls (skip in pure Chat mode)
                    Matcher m = (mode == MODE_CHAT) ? null : TOOL_PATTERN.matcher(rawForTools);
                    List<JSONObject> calls = new ArrayList<>();
                    Throwable firstParseErr = null;
                    if (m != null) {
                        while (m.find() && calls.size() < 4) {
                            String jsonStr = m.group(1);
                            try {
                                calls.add(new JSONObject(jsonStr));
                            } catch (Throwable parseErr) {
                                if (firstParseErr == null) firstParseErr = parseErr;
                            }
                        }
                    }

                    if (mode != MODE_CHAT && calls.isEmpty()
                            && (firstParseErr != null || rawForTools.toLowerCase(Locale.US).contains("<tool_call"))
                            && malformedRetries < 2) {
                        malformedRetries++;
                        convo.add(new AuraAiKeyRouter.ChatMsg("assistant", TextUtils.isEmpty(rawForTools) ? raw : rawForTools));
                        String pErr = firstParseErr != null
                                ? ("Tool JSON parse error: " + firstParseErr.getMessage())
                                : "Unclosed or malformed <tool_call> tag detected";
                        convo.add(new AuraAiKeyRouter.ChatMsg("user", pErr + ". Please output complete valid JSON inside <tool_call>...</tool_call> or give your final answer."));
                        continue;
                    }

                    if (!calls.isEmpty()) {
                        StringBuilder batchResults = new StringBuilder();
                        for (int ci = 0; ci < calls.size(); ci++) {
                            if (cancelled.get()) {
                                reply.text = "Stopped.";
                                break;
                            }
                            JSONObject callObj = calls.get(ci);
                            String toolName = optStr(callObj, "name", "").trim();
                            JSONObject toolArgs = callObj.optJSONObject("args");
                            if (toolArgs == null) toolArgs = callObj.optJSONObject("arguments");
                            if (toolArgs == null) toolArgs = new JSONObject();

                            // Plan Mode strict read-only guardrail (allow read-only inspect/status/providers/dry-run cache scan)
                            boolean isReadOnlyCall = !isMutatingToolCall(toolName, toolArgs);
                            if (mode == MODE_PLAN && !isReadOnlyCall) {
                                batchResults.append("[PLAN MODE] Tool '").append(toolName).append("' is write/send blocked in Plan Mode. Summarize your plan for the user to approve instead.\n\n");
                                traceBuf.append("Step ").append(step).append(" [blocked in Plan Mode]: ").append(toolName).append("\n");
                                continue;
                            }

                            // Duplicate & A->B->A->B oscillation loop guard
                            // Allow repeated read-only inspect/scroll/back steps across multi-step browser & phone automation
                            if (!isReadOnlyCall) {
                                java.util.Iterator<java.util.Map.Entry<String, Integer>> it = sigCounts.entrySet().iterator();
                                while (it.hasNext()) {
                                    String k = it.next().getKey();
                                    if (k.startsWith(":ro::phone_ui_tree::")
                                            || k.startsWith(":ro::cloud_browser_action::")
                                            || k.startsWith(":ro::tg_webapp_inspect::")
                                            || k.startsWith(":ro::aura_ui_state::")) {
                                        it.remove();
                                    }
                                }
                            }
                            String sig = (isReadOnlyCall ? ":ro::" : ":rw::") + toolName + "::" + toolArgs.toString();
                            int seenCount = (sigCounts.containsKey(sig) ? sigCounts.get(sig) : 0) + 1;
                            sigCounts.put(sig, seenCount);
                            boolean repeatableNav = "phone_swipe".equals(toolName) || "phone_key".equals(toolName)
                                    || ("cloud_browser_action".equals(toolName) && ("scroll".equalsIgnoreCase(optStr(toolArgs, "action", "")) || "back".equalsIgnoreCase(optStr(toolArgs, "action", ""))));
                            int maxRepeat = repeatableNav ? 4 : 2;
                            if (seenCount >= maxRepeat) {
                                batchResults.append("[LOOP GUARD] You already called '").append(toolName).append("' with identical arguments earlier. Stop repeating tools and give your final answer based on what was already observed.\n\n");
                                traceBuf.append("Step ").append(step).append(" [loop guard]: skipped repeated ").append(toolName).append("\n");
                                continue;
                            }

                            // Ask-before-sending / deleting guardrail when Full Access is OFF
                            if (!isFullAccess(ctx) && isApprovalRequiredTool(toolName) && !isReadOnlyCall) {
                                String summary = describePendingAction(toolName, toolArgs);
                                reply.text = stripToolTags(raw);
                                if (reply.text.isEmpty()) {
                                    reply.text = "Ready to execute action. Tap Confirm below to proceed:";
                                }
                                reply.pendingActionJson = callObj.toString();
                                reply.pendingActionSummary = summary;
                                reply.pendingAccountUserId = UserConfig.getInstance(turnAccount).getClientUserId();
                                reply.trace = traceBuf.toString().trim();
                                reply.meta = AuraAiKeyRouter.prettyModelName(lastModelUsed) + " · Awaiting Confirmation";
                                finish(cb, reply);
                                return;
                            }

                            toolCount++;
                            postStatus(cb, "Step " + step + " · Running " + toolName + (calls.size() > 1 ? (" (" + (ci + 1) + "/" + calls.size() + ")") : "") + "...");
                            ToolOutcome out = executeTool(ctx, turnAccount, toolName, toolArgs, cancelled);
                            if (!TextUtils.isEmpty(out.previewRelPath)) {
                                reply.previewRelPath = out.previewRelPath;
                            }
                            int perToolCap = calls.size() > 1 ? 4096 : 8192;
                            String boundedOut = out.output.length() > perToolCap ? (out.output.substring(0, perToolCap) + "\n... [output capped]") : out.output;
                            lastToolSummary = boundedOut;
                            traceBuf.append("Step ").append(step).append(" · ").append(toolName).append("\n");
                            if (!TextUtils.isEmpty(out.diff)) {
                                traceBuf.append(out.diff).append("\n");
                            } else {
                                String previewOut = boundedOut.length() > 240 ? boundedOut.substring(0, 240) + "..." : boundedOut;
                                traceBuf.append("  -> ").append(previewOut.replace('\n', ' ')).append("\n");
                            }
                            batchResults.append("[Tool Result: ").append(toolName).append("]\n").append(boundedOut).append("\n\n");
                        }
                        if (cancelled.get()) break;
                        convo.add(new AuraAiKeyRouter.ChatMsg("assistant", TextUtils.isEmpty(rawForTools) ? raw : rawForTools));
                        convo.add(new AuraAiKeyRouter.ChatMsg("user", batchResults.toString().trim()));
                    } else {
                        // Final natural answer!
                        reply.text = stripToolTags(raw);
                        if (TextUtils.isEmpty(reply.text) && !TextUtils.isEmpty(thinkSplit[0])) {
                            reply.text = thinkSplit[0];
                        }
                        reply.trace = traceBuf.toString().trim();
                        String sec = String.format(Locale.US, "%.1fs", totalLatency / 1000.0);
                        reply.meta = AuraAiKeyRouter.prettyModelName(lastModelUsed) + " · " + sec + (toolCount > 0 ? (" · " + toolCount + " tool" + (toolCount == 1 ? "" : "s")) : "");
                        finish(cb, reply);
                        return;
                    }
                }

                // Preserve progress when step == maxSteps finishes right after tool calls
                if (TextUtils.isEmpty(reply.text) && !cancelled.get() && toolCount > 0) {
                    postStatus(cb, "Summarizing tool results...");
                    List<AuraAiKeyRouter.ChatMsg> finalConvo = new ArrayList<>(convo);
                    String summaryInstr = "Max steps reached. Summarize the final results and state clearly what succeeded or failed based ONLY on the tool results above. Do NOT output <tool_call>.";
                    if (!finalConvo.isEmpty() && "user".equals(finalConvo.get(finalConvo.size() - 1).role)) {
                        int lastIdx = finalConvo.size() - 1;
                        AuraAiKeyRouter.ChatMsg prevUser = finalConvo.get(lastIdx);
                        finalConvo.set(lastIdx, new AuraAiKeyRouter.ChatMsg("user",
                                (prevUser.text != null ? prevUser.text : "") + "\n\n" + summaryInstr));
                    } else {
                        finalConvo.add(new AuraAiKeyRouter.ChatMsg("user", summaryInstr));
                    }
                    AuraAiKeyRouter.CompletionResult finRes = AuraAiKeyRouter.complete(ctx, finalConvo, preferredTier, false, null, cancelled);
                    if (finRes.ok && !TextUtils.isEmpty(finRes.text)) {
                        String[] finSplit = splitThinkBlocks(finRes.text);
                        String finClean = stripToolTags(finRes.text);
                        if (TextUtils.isEmpty(finClean)) finClean = finSplit[0];
                        reply.text = !TextUtils.isEmpty(finClean) ? finClean
                                : (!TextUtils.isEmpty(lastToolSummary) ? ("Completed " + toolCount + " tool call(s) (step limit " + maxSteps + "):\n\n" + lastToolSummary) : "");
                        totalLatency += finRes.latencyMs;
                    } else if (!TextUtils.isEmpty(lastToolSummary)) {
                        reply.text = "Completed " + toolCount + " tool call(s) (step limit " + maxSteps + "):\n\n" + lastToolSummary;
                    }
                }

                if (TextUtils.isEmpty(reply.text)) {
                    reply.text = "Reached max agent steps (" + maxSteps + "). Tap Continue or increase Max Steps in AI Settings.";
                }
                reply.trace = traceBuf.toString().trim();
                reply.meta = AuraAiKeyRouter.prettyModelName(lastModelUsed) + " · " + toolCount + " tools";
                finish(cb, reply);
            } catch (Throwable e) {
                reply.text = AuraUiHelper.friendlyNetworkError(e, "Aura AI hit an unexpected error");
                reply.meta = "Error";
                finish(cb, reply);
            }
        });
        return cancelled;
    }

    private static String[] splitThinkBlocks(String raw) {
        if (raw == null || raw.isEmpty()) return new String[]{"", ""};
        Matcher tm = THINK_PATTERN.matcher(raw);
        StringBuilder thought = new StringBuilder();
        while (tm.find()) {
            String g = tm.group(1);
            if (!TextUtils.isEmpty(g)) {
                if (thought.length() > 0) thought.append("\n");
                thought.append(g.trim());
            }
        }
        String stripped = tm.replaceAll("");
        String low = stripped.toLowerCase(Locale.US);
        int unclosed = low.indexOf("<think");
        if (unclosed >= 0) {
            int gt = stripped.indexOf('>', unclosed);
            if (gt >= 0 && gt + 1 < stripped.length()) {
                String tail = stripped.substring(gt + 1).trim();
                if (!tail.isEmpty()) {
                    if (thought.length() > 0) thought.append("\n");
                    thought.append(tail);
                }
            }
            stripped = stripped.substring(0, unclosed);
        }
        return new String[]{thought.toString().trim(), stripped.trim()};
    }

    public static String stripThinkTags(String raw) {
        if (TextUtils.isEmpty(raw)) return "";
        return splitThinkBlocks(raw)[1];
    }

    private static String visibleStreamingPrefix(String acc) {
        if (acc == null) return "";
        String cleaned = THINK_PATTERN.matcher(acc).replaceAll("");
        String lower = cleaned.toLowerCase(Locale.US);
        int openThink = lower.indexOf("<think");
        if (openThink == 0) return "";
        if (openThink > 0) {
            cleaned = cleaned.substring(0, openThink).trim();
            lower = cleaned.toLowerCase(Locale.US);
        }
        int tagIdx = lower.indexOf("<tool_call");
        if (tagIdx == 0) return "";
        if (tagIdx > 0) return cleaned.substring(0, tagIdx).trim();
        int lastLt = cleaned.lastIndexOf('<');
        if (lastLt >= 0) {
            String tail = lower.substring(lastLt);
            if ("<tool_call>".startsWith(tail) || "<think>".startsWith(tail) || "<thinking>".startsWith(tail)) {
                return lastLt == 0 ? "" : cleaned.substring(0, lastLt).trim();
            }
        }
        return cleaned;
    }

    /**
     * Executes a previously paused confirmation action when user taps "Confirm".
     */
    public static void executeConfirmedActionAsync(Context ctx, int currentAccount, String actionJson, RunCallback cb) {
        EXEC.execute(() -> {
            UiMessage reply = new UiMessage();
            reply.role = "assistant";
            try {
                JSONObject call = new JSONObject(actionJson);
                String name = optStr(call, "name", "");
                JSONObject args = call.optJSONObject("args");
                if (args == null) args = call.optJSONObject("arguments");
                if (args == null) args = new JSONObject();
                ToolOutcome out = executeTool(ctx, currentAccount >= 0 ? currentAccount : UserConfig.selectedAccount, name, args);
                reply.text = out.output;
                reply.previewRelPath = out.previewRelPath;
                reply.trace = "Confirmed action: " + name + (TextUtils.isEmpty(out.diff) ? "" : ("\n" + out.diff));
                reply.meta = "Confirmed · Executed";
            } catch (Throwable e) {
                reply.text = AuraUiHelper.friendlyNetworkError(e, "Could not complete that action");
                reply.meta = "Error";
            }
            finish(cb, reply);
        });
    }

    private static List<AuraAiKeyRouter.ChatMsg> buildPromptConversation(
            Context ctx, String workspace, String sessionId, int mode, String rawUserText, String userText, String imgB64, String imgMime
    ) {
        List<AuraAiKeyRouter.ChatMsg> out = new ArrayList<>();
        out.add(new AuraAiKeyRouter.ChatMsg("system", buildSystemPrompt(ctx, mode)));

        List<UiMessage> history = new ArrayList<>(loadMessages(ctx, workspace, sessionId));
        while (!history.isEmpty()) {
            UiMessage last = history.get(history.size() - 1);
            if ("assistant".equals(last.role) && "...".equals(last.text != null ? last.text.trim() : "")) {
                history.remove(history.size() - 1);
            } else {
                break;
            }
        }
        if (!history.isEmpty()) {
            UiMessage last = history.get(history.size() - 1);
            if ("user".equals(last.role) && TextUtils.equals(last.text, rawUserText)) {
                history.remove(history.size() - 1);
            }
        }
        // Smart Hermes Context Compaction for low-RAM & free-tier token limits
        int maxTurns = isAutoCompact(ctx) ? 14 : 28;
        if (history.size() > maxTurns) {
            StringBuilder compact = new StringBuilder("[Compacted earlier conversation summary]\n");
            int cut = history.size() - maxTurns;
            for (int i = 0; i < cut; i++) {
                UiMessage m = history.get(i);
                if (TextUtils.isEmpty(m.text) || ("assistant".equals(m.role) && "...".equals(m.text.trim()))) continue;
                String snippet = m.text.replace('\n', ' ');
                if (snippet.length() > 140) snippet = snippet.substring(0, 140) + "...";
                compact.append(m.role).append(": ").append(snippet).append("\n");
            }
            out.add(new AuraAiKeyRouter.ChatMsg("user", compact.toString()));
            history = history.subList(cut, history.size());
        }

        for (UiMessage m : history) {
            if (!TextUtils.isEmpty(m.text) && !("assistant".equals(m.role) && "...".equals(m.text.trim()))) {
                out.add(new AuraAiKeyRouter.ChatMsg("user".equals(m.role) ? "user" : "assistant", m.text));
            }
        }
        out.add(new AuraAiKeyRouter.ChatMsg("user", userText, imgB64, imgMime));
        return out;
    }

    private static String buildSystemPrompt(Context ctx, int mode) {
        StringBuilder sb = new StringBuilder();
        sb.append("You are Aura AI, an autonomous Hermes + OpenCode agent built natively inside AuraGram (Android Telegram client).\n");
        sb.append("Current Mode: ").append(MODE_NAMES[mode]).append(" (").append(MODE_DESCRIPTIONS[mode]).append(").\n");
        sb.append("Be concise, clear, accurate, and plain-language. Never fake tool results.\n\n");
        sb.append(AuraAppKnowledge.buildCompactSystemSnapshot(ctx)).append("\n");

        String customPersona = getCustomPersona(ctx);
        if (!TextUtils.isEmpty(customPersona)) {
            sb.append("\n[User Custom Persona]\n").append(customPersona).append("\n");
        }

        if (mode != MODE_CHAT) {
            sb.append("\nTo call a tool, output ONLY a single XML block:\n");
            sb.append("<tool_call>{\"name\":\"tool_name\",\"args\":{...}}</tool_call>\n");
            sb.append("Wait for the tool result before giving your final answer. You may chain multiple tool calls across steps.\n");
            if (mode == MODE_PLAN) {
                sb.append("PLAN MODE: Strictly read-only! Inspect chats/files first, then present a numbered implementation plan for approval.\n");
            } else if (mode == MODE_AUTO) {
                sb.append("AUTO MODE: For simple requests answer or run tools directly. For complex multi-file builds or major actions, plan briefly and execute cleanly step-by-step.\n");
            }

            sb.append("\nAvailable Native Tools (134):\n");
            sb.append("- tg_list_chats {limit?:number, unreadOnly?:boolean}\n");
            sb.append("- tg_resolve_username {username:string}\n");
            sb.append("- tg_read_messages {dialogId?:number, username?:string, limit?:number}\n");
            sb.append("- tg_search_messages {query:string, dialogId?:number, username?:string, limit?:number, remote?:boolean}\n");
            sb.append("- tg_send_message {dialogId?:number, username?:string, text:string, replyToMsgId?:number}\n");
            sb.append("- tg_send_file {dialogId?:number, username?:string, path:string, caption?:string, asPhoto?:boolean} (send a workspace file or image via Telegram)\n");
            sb.append("- tg_click_button {dialogId?:number, username?:string, msgId?:number, buttonText?:string, row?:number, col?:number, open?:boolean}\n");
            sb.append("- tg_edit_message {dialogId?:number, username?:string, messageId:number, text:string}\n");
            sb.append("- tg_delete_message {dialogId?:number, username?:string, messageId:number, forEveryone?:boolean}\n");
            sb.append("- tg_forward_message {fromDialogId:number, toDialogId:number, messageId:number, noQuote?:boolean}\n");
            sb.append("- tg_pin_message {dialogId?:number, username?:string, messageId:number, unpin?:boolean, silent?:boolean}\n");
            sb.append("- tg_react_message {dialogId?:number, username?:string, messageId:number, emoticon:string}\n");
            sb.append("- tg_join_chat {target:string}, tg_leave_chat {dialogId?:number, username?:string}\n");
            sb.append("- tg_mute_chat {dialogId?:number, username?:string, mute?:boolean, muteSeconds?:number}, tg_archive_chat {dialogId?:number, username?:string, archive?:boolean}\n");
            sb.append("- tg_mark_chat_read {dialogId?:number, username?:string, maxId?:number, force?:boolean}, tg_mark_all_read {force?:boolean}\n");
            sb.append("- tg_get_profile {}\n");
            sb.append("- tg_login_status {}, tg_login_send_code {phoneNumber:string, slot?:number}, tg_login_verify_code {phoneNumber:string, phoneCodeHash:string, code:string, slot?:number}, tg_login_2fa_password {password:string, slot?:number}\n");
            sb.append("- tg_last_webapp_url {} (returns recent opened Mini App URLs & tgWebAppData)\n");
            sb.append("- tg_open_webapp {botUsernameOrUrl:string}\n");
            sb.append("- tg_webapp_inspect {} (returns active Browser/Mini App URL, title, forms, buttons, inputs, snippet)\n");
            sb.append("- tg_webapp_interact {action:\"click\"|\"fill\"|\"scroll\"|\"select\"|\"wait\", selector?:string, text?:string, value?:string, waitMs?:number} (works in Mini Apps and the Browser)\n");
            sb.append("- tg_webapp_eval_js {script:string} (runs JS/Promises inside the active Browser/Mini App WebView)\n");
            sb.append("- aura_app_context {}, aura_ui_state {} (inspect active account, fragment stack, visible tab, open Mini Apps)\n");
            sb.append("- aura_navigate {screen:\"chats\"|\"ai\"|\"ai_chat\"|\"settings\"|\"profile\"|\"chat\"|\"vault\"|\"aura_settings\"|\"ai_settings\"|\"ai_keys\"|\"ai_store\"|\"mini_apps\"|\"cloud\"|\"cache\"|\"privacy\"|\"general\"|\"remote_control\"|\"diagnostics\"|\"workspace\"|\"preview\"|\"browser\"|\"voice_talk\"|\"workflows\"|\"triggers\"|\"loops\"|\"cloud_crons\"|\"published_sites\"|\"cloud_browser\"|\"terminal\"|\"vps\"|\"nodes\"|\"compute_nodes\"|\"phone_control\"|\"wallet\"|\"passkeys\"|\"stars\"|\"back\", dialogId?:number, username?:string, path?:string}\n");
            sb.append("- aura_team_run {task:string} (run Architect + Builder + Reviewer multi-model AI Team)\n");
            sb.append("- aura_get_settings {}, aura_set_setting {key:string, value:boolean|number|string}\n");
            sb.append("- aura_vault_list {group?:string}, aura_vault_switch {accountId:string, targetSlot?:number}, aura_vault_next {group?:string}, aura_vault_prepare_new_slot {label?:string, group?:string, targetSlot?:number}\n");
            sb.append("- aura_vault_note {accountId:string, note:string, group?:string}, aura_vault_health {}, aura_vault_mark_done {accountId:string, done?:boolean}, aura_vault_next_undone {group?:string}, aura_vault_clean_sleeping {}, aura_vault_batch_group {accountIds:string[], group:string}, aura_vault_export_csv {}\n");
            sb.append("- aura_clean_cache {cleanNow?:boolean}, aura_cloud_sync {}, aura_cloud_restore {}\n");
            sb.append("- aura_routine_list {accountId?:string}, aura_routine_manage {action:\"add\"|\"remove\"|\"mark_done\"|\"reset_today\", title?:string, url?:string, accountId?:string}, aura_routine_run {accountId?:string, url?:string, resetToday?:boolean}\n");
            sb.append("- aura_workspace_backup {action:\"export_zip\"|\"cloud_backup\"|\"cloud_restore\"}\n");
            sb.append("- knowledge_search {query:string}, image_generate {prompt:string, provider?:\"auto\"|\"gemini\"|\"openai\"|\"openrouter\"|\"huggingface\"|\"fireworks\"|\"together\"|\"flux2\"|\"flux1\"|\"cloudflare\"|\"pollinations\", aspectRatio?:\"1:1\"|\"16:9\"|\"9:16\"|\"4:3\"|\"3:4\", format?:\"auto\"|\"png\"|\"jpg\"}, workspace_switch {name:string}, shell_exec {cmd:string, remote?:boolean}\n");
            sb.append("- file_list {path?:string}, file_read {path:string, startLine?:number, endLine?:number}, file_grep {query:string, path?:string, maxResults?:number}, file_write {path:string, content:string}, file_edit {path:string, target:string, replacement:string}, file_delete {path:string}, file_undo {}, preview_open {path:string}\n");
            sb.append("- web_search {query:string}").append(AuraAiWorkspace.isWebSearchEnabled(ctx) ? "" : " (disabled in Store)").append("\n");
            sb.append("- web_fetch {url:string, reader?:boolean}").append(AuraAiWorkspace.isWebFetchEnabled(ctx) ? "" : " (disabled in Store)").append("\n");
            sb.append("- youtube_research {urlOrQuery:string}").append(AuraBuiltInPlugins.isEnabled(ctx, AuraBuiltInPlugins.ID_YOUTUBE) ? "" : " (disabled in Store)").append("\n");
            sb.append("- research_papers {query:string, source?:\"arxiv\"|\"pubmed\"|\"both\"}").append(AuraBuiltInPlugins.isEnabled(ctx, AuraBuiltInPlugins.ID_PAPERS) ? "" : " (disabled in Store)").append("\n");
            sb.append("- crypto_prices {coins:string}").append(AuraBuiltInPlugins.isEnabled(ctx, AuraBuiltInPlugins.ID_CRYPTO) ? "" : " (disabled in Store)").append("\n");
            sb.append("- weather_forecast {city:string}").append(AuraBuiltInPlugins.isEnabled(ctx, AuraBuiltInPlugins.ID_WEATHER) ? "" : " (disabled in Store)").append("\n");
            sb.append("- github_public {query?:string, repo?:string}").append(AuraBuiltInPlugins.isEnabled(ctx, AuraBuiltInPlugins.ID_GITHUB) ? "" : " (disabled in Store)").append("\n");
            sb.append("- app_open {target:\"youtube\"|\"chrome\"|\"colab\"|\"cloudshell\"|\"drive\"|\"url\", queryOrUrl:string}\n");
            sb.append("- memory_read {}, memory_save {note:string, file?:\"MEMORY.md\"|\"USER.md\"}, memory_forget {keyword:string}\n");
            sb.append("- skill_list {}, skill_read {name:string}, skill_save {name:string, content:string}, skill_delete {name:string}\n");
            sb.append("- loop_list {}, loop_create {prompt:string, name?:string, intervalMinutes:number, workspace?:string, notifyOnComplete?:boolean}, loop_run {id?:string}, loop_delete {id:string}\n");
            sb.append("- mcp_list {server?:string, query?:string}, mcp_search {query?:string, source?:\"all\"|\"catalog\"|\"registry\"}, mcp_connect {name?:string, url?:string, configJson?:string, authToken?:string, headerName?:string, headers?:object, transport?:\"auto\"|\"http\"|\"sse\"}, mcp_manage {action:\"enable\"|\"disable\"|\"refresh\"|\"remove\", server:string}\n");
            sb.append("- mcp_call {server:string, tool:string, args?:object}, mcp_list_resources {server:string}, mcp_read_resource {server:string, uri:string}, mcp_list_prompts {server:string}, mcp_get_prompt {server:string, name:string, args?:object}, plugin_call {name:string, args?:object, input?:string}\n");
            sb.append("- aura_transcribe_audio {path:string, language?:string}, aura_text_to_speech {text:string, voice?:string, lang?:string}, doc_to_markdown {path:string}\n");
            sb.append("- site_publish {path?:string, html?:string, title?:string, slug?:string}, site_list {}, site_delete {slug:string}\n");
            sb.append("- cloud_cron_create {name:string, type:\"url_watch\"|\"crypto_alert\"|\"ai_digest\", target:string, condition?:string, ntfyTopic?:string, intervalMinutes?:number}, cloud_cron_list {}, cloud_cron_delete {id:string}, cloud_cron_run {id:string}\n");
            sb.append("- currency_convert {amount?:number, from:string, to:string}").append(AuraBuiltInPlugins.isEnabled(ctx, AuraBuiltInPlugins.ID_CURRENCY) ? "" : " (disabled in Store)").append("\n");
            sb.append("- wikipedia_search {query:string, lang?:string}").append(AuraBuiltInPlugins.isEnabled(ctx, AuraBuiltInPlugins.ID_WIKIPEDIA) ? "" : " (disabled in Store)").append("\n");
            sb.append("- chart_generate {chartJson?:object, type?:string, title?:string, labels?:string[], values?:number[], datasetLabel?:string}").append(AuraBuiltInPlugins.isEnabled(ctx, AuraBuiltInPlugins.ID_CHARTS) ? "" : " (disabled in Store)").append("\n");
            sb.append("- qr_generate {content:string, filename?:string, size?:number}").append(AuraBuiltInPlugins.isEnabled(ctx, AuraBuiltInPlugins.ID_QR) ? "" : " (disabled in Store)").append("\n");
            sb.append("- aura_notify_push {message:string, title?:string, topic?:string, priority?:string}, cloud_sandbox_run {code:string, language?:string, provider?:string}, aura_saved_backup {action:\"backup\"|\"restore\", passphrase?:string}\n");
            sb.append("- cloud_browser_open {url:string, engine?:string, status?:string, openUi?:boolean} (engine: builtin|node|colab|cloud_shell|vps|steel|kernel|hyperbrowser), cloud_browser_action {action:\"inspect\"|\"click\"|\"type\"|\"scroll\"|\"back\"|\"reload\"|\"eval_js\"|\"wait_for_human\"|\"close\", selector?:string, text?:string, direction?:string, script?:string, prompt?:string, submit?:boolean, timeoutSeconds?:number}, cloud_browser_profile {action:\"list\"|\"create\"|\"switch\"|\"delete\", name?:string}\n");
            sb.append("- workflow_manage {action:\"list\"|\"create\"|\"run\"|\"delete\", name?:string, description?:string, prompt?:string, input?:string}, trigger_manage {action:\"list\"|\"create\"|\"toggle\"|\"delete\"|\"logs\"|\"clear_logs\", name?:string, chatFilter?:string, keywordFilter?:string, actionType?:\"ai_notify\"|\"save_note\"|\"ai_reply\"|\"ai_run\", instruction?:string, cooldownSec?:number, enabled?:boolean}\n");
            sb.append("- cloud_browser_screenshot {url?:string, fullPage?:boolean, width?:number, height?:number, engine?:\"auto\"|\"node\"|\"local\"|\"cloudflare\"}, cloud_browser_pdf {url?:string, html?:string, landscape?:boolean, engine?:\"auto\"|\"node\"|\"local\"|\"cloudflare\"}, cloud_browser_extract {url:string, mode?:\"markdown\"|\"scrape\"|\"links\"|\"json\"|\"content\", selectors?:string[], prompt?:string, engine?:\"auto\"|\"node\"|\"local\"|\"cloudflare\"}, cloud_browser_session {action:\"start\"|\"status\"|\"stop\"|\"providers\", provider?:string} (provider: node|colab|cloud_shell|vps|steel|kernel|hyperbrowser)\n");
            sb.append("- vps_list {}, vps_exec {command:string, server?:string, timeoutSeconds?:number}, vps_upload {localPath:string, remotePath:string, server?:string}, vps_download {remotePath:string, localPath:string, server?:string}\n");
            sb.append("- node_list {}, node_exec {command:string, node?:string, timeoutSeconds?:number}, node_python {code:string, node?:string, timeoutSeconds?:number}, node_upload {localPath:string, remotePath:string, node?:string}, node_download {remotePath:string, localPath:string, node?:string}\n");
            sb.append("- phone_ui_tree {maxNodes?:number}, phone_tap {text?:string, x?:number, y?:number}, phone_type {text:string, target?:string}, phone_swipe {direction?:\"up\"|\"down\"|\"left\"|\"right\", x1?:number, y1?:number, x2?:number, y2?:number, durationMs?:number}, phone_key {key:\"back\"|\"home\"|\"recents\"|\"notifications\"|\"quick_settings\"}, phone_open_app {app:string}\n");

            // Dynamic MCP tools, resources & prompts (respect Aura Store Permissions)
            boolean inLoop = Boolean.TRUE.equals(IN_LOOP_EXEC.get());
            List<AuraMcpClient.McpServer> mcps = AuraMcpClient.loadServers(ctx);
            for (AuraMcpClient.McpServer s : mcps) {
                if (!s.enabled) continue;
                if (inLoop && !s.allowBackground) continue;
                List<AuraMcpClient.McpTool> allowedTools = new ArrayList<>();
                for (AuraMcpClient.McpTool t : s.tools) {
                    if (s.isToolAllowed(t.name)) allowedTools.add(t);
                }
                if (allowedTools.isEmpty() && s.resources.isEmpty() && s.prompts.isEmpty()) continue;
                sb.append("MCP Server '").append(s.name).append("' (call via mcp_call {server:\"").append(s.name).append("\", tool:\"...\", args:{...}}): ");
                for (int i = 0; i < Math.min(15, allowedTools.size()); i++) {
                    if (i > 0) sb.append(", ");
                    AuraMcpClient.McpTool t = allowedTools.get(i);
                    sb.append(t.name);
                    if (!TextUtils.isEmpty(t.inputSchemaSummary)) {
                        sb.append("(").append(t.inputSchemaSummary).append(")");
                    }
                }
                if (allowedTools.size() > 15) {
                    sb.append(" (+").append(allowedTools.size() - 15).append(" more; call mcp_list {server:\"").append(s.name).append("\"})");
                }
                if (!s.resources.isEmpty()) sb.append(" [").append(s.resources.size()).append(" resources]");
                if (!s.prompts.isEmpty()) sb.append(" [").append(s.prompts.size()).append(" prompts]");
                sb.append("\n");
            }

            // Dynamic Custom Plugins
            for (AuraAiWorkspace.CustomPlugin cp : AuraAiWorkspace.loadCustomPlugins(ctx)) {
                if (!cp.enabled) continue;
                sb.append("Custom Plugin (call via plugin_call {name:\"").append(cp.name).append("\", args:{query:\"...\"}}): ").append(cp.description).append("\n");
            }
        }

        // Inject Active Workspace Hermes Memory & Skills (compactly capped to save tokens)
        String activeWs = AuraAiWorkspace.getActiveWorkspace(ctx);
        String mem = AuraAiWorkspace.readWorkspaceMemory(ctx, activeWs);
        if (mem.length() > 1600) mem = mem.substring(0, 1600) + "...";
        sb.append("\nActive Project Workspace: ").append(activeWs).append("\n").append(mem).append("\n");

        if (mode != MODE_CHAT) {
            String skills = AuraAiWorkspace.buildActiveSkillsPrompt(ctx);
            if (!skills.isEmpty()) {
                if (skills.length() > 2200) skills = skills.substring(0, 2200) + "...";
                sb.append("\n[Active Hermes Skills]").append(skills).append("\n");
            }
        }
        return sb.toString();
    }

    /**
     * Public entry point for AuraRemoteControl (Local MCP Server & Cloudflare Worker MCP Relay).
     */
    public static String executeRemoteTool(Context ctx, String name, JSONObject args, boolean fullControl) {
        if (TextUtils.isEmpty(name)) return "ERROR: Missing tool name.";
        if (!fullControl && isMutatingToolCall(name, args)) {
            return "Blocked: Remote AI Control is set to Read-Only mode. Switch to Full Control in Aura AI Settings -> Remote AI Control.";
        }
        AuraVaultManager.ensureUserConfigsLoaded();
        AuraConfig.ensureLoaded();
        int activeAcc = UserConfig.selectedAccount;
        final AtomicBoolean deadlineCancel = new AtomicBoolean(false);
        final long deadlineAt = System.currentTimeMillis() + 58_000L;
        final Thread watch = new Thread(() -> {
            while (!deadlineCancel.get()) {
                long rem = deadlineAt - System.currentTimeMillis();
                if (rem <= 0) {
                    deadlineCancel.set(true);
                    return;
                }
                try {
                    Thread.sleep(Math.min(500L, rem));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }, "AuraRemoteDeadline");
        watch.setDaemon(true);
        watch.start();
        ToolOutcome out;
        try {
            out = executeTool(ctx, activeAcc, name, args != null ? args : new JSONObject(), deadlineCancel);
        } finally {
            deadlineCancel.set(true);
            watch.interrupt();
        }
        String txt = out.output;
        if (!TextUtils.isEmpty(out.diff)) {
            txt = txt + "\n" + out.diff;
        }
        if (txt.length() > 32000) {
            txt = txt.substring(0, 32000) + "\n... [truncated]";
        }
        return txt;
    }

    private static boolean isMutatingToolCall(String name, JSONObject args) {
        if ("cloud_browser_action".equals(name)
                && "inspect".equalsIgnoreCase(optStr(args, "action", ""))) {
            return false;
        }
        if ("cloud_browser_session".equals(name)) {
            String act = optStr(args, "action", "status").trim().toLowerCase(Locale.US);
            if ("status".equals(act) || "providers".equals(act)) return false;
        }
        if ("aura_clean_cache".equals(name) && (args == null || !args.optBoolean("cleanNow", false))) {
            return false;
        }
        if ("mcp_manage".equals(name)) {
            String act = optStr(args, "action", "").trim().toLowerCase(Locale.US);
            if ("refresh".equals(act) || "test".equals(act)) return false;
        }
        if ("cloud_browser_profile".equals(name) || "workflow_manage".equals(name) || "trigger_manage".equals(name)) {
            String act = optStr(args, "action", "list").trim().toLowerCase(Locale.US);
            if ("list".equals(act) || "logs".equals(act)) return false;
        }
        return isMutatingTool(name);
    }

    private static boolean isMutatingTool(String name) {
        return "tg_send_message".equals(name) || "tg_send_file".equals(name) || "tg_edit_message".equals(name)
                || "tg_delete_message".equals(name) || "tg_forward_message".equals(name)
                || "tg_pin_message".equals(name) || "tg_react_message".equals(name)
                || "tg_mark_all_read".equals(name) || "tg_mark_chat_read".equals(name)
                || "tg_click_button".equals(name) || "tg_join_chat".equals(name)
                || "tg_leave_chat".equals(name) || "tg_mute_chat".equals(name)
                || "tg_archive_chat".equals(name) || "tg_open_webapp".equals(name)
                || "tg_webapp_interact".equals(name) || "tg_webapp_eval_js".equals(name)
                || "tg_login_send_code".equals(name) || "tg_login_verify_code".equals(name)
                || "tg_login_2fa_password".equals(name)
                || "aura_navigate".equals(name) || "aura_team_run".equals(name)
                || "aura_set_setting".equals(name) || "aura_clean_cache".equals(name)
                || "aura_vault_switch".equals(name) || "aura_vault_next".equals(name)
                || "aura_vault_prepare_new_slot".equals(name) || "aura_vault_note".equals(name)
                || "aura_vault_mark_done".equals(name) || "aura_vault_next_undone".equals(name)
                || "aura_vault_clean_sleeping".equals(name) || "aura_vault_batch_group".equals(name)
                || "aura_cloud_sync".equals(name) || "aura_cloud_restore".equals(name)
                || "aura_routine_manage".equals(name) || "aura_routine_run".equals(name)
                || "aura_workspace_backup".equals(name)
                || "aura_notify_push".equals(name)
                || "cloud_sandbox_run".equals(name)
                || "aura_saved_backup".equals(name)
                || "aura_text_to_speech".equals(name)
                || "site_publish".equals(name) || "site_delete".equals(name)
                || "cloud_cron_create".equals(name) || "cloud_cron_delete".equals(name) || "cloud_cron_run".equals(name)
                || "chart_generate".equals(name) || "qr_generate".equals(name)
                || "image_generate".equals(name) || "workspace_switch".equals(name)
                || "file_write".equals(name) || "file_edit".equals(name)
                || "file_delete".equals(name) || "file_undo".equals(name)
                || "shell_exec".equals(name) || "app_open".equals(name)
                || "memory_save".equals(name) || "memory_forget".equals(name)
                || "skill_save".equals(name) || "skill_delete".equals(name)
                || "loop_create".equals(name) || "loop_run".equals(name) || "loop_delete".equals(name)
                || "cloud_browser_open".equals(name) || "cloud_browser_action".equals(name)
                || "cloud_browser_screenshot".equals(name) || "cloud_browser_pdf".equals(name)
                || "cloud_browser_session".equals(name) || "cloud_browser_profile".equals(name)
                || "workflow_manage".equals(name) || "trigger_manage".equals(name)
                || "vps_exec".equals(name) || "vps_upload".equals(name) || "vps_download".equals(name)
                || "node_exec".equals(name) || "node_python".equals(name) || "node_upload".equals(name) || "node_download".equals(name)
                || "phone_tap".equals(name) || "phone_type".equals(name)
                || "phone_swipe".equals(name) || "phone_key".equals(name) || "phone_open_app".equals(name)
                || "mcp_call".equals(name) || "mcp_connect".equals(name) || "mcp_manage".equals(name)
                || "plugin_call".equals(name);
    }

    private static boolean isApprovalRequiredTool(String name) {
        return "tg_send_message".equals(name)
                || "tg_send_file".equals(name)
                || "tg_edit_message".equals(name)
                || "tg_delete_message".equals(name)
                || "tg_forward_message".equals(name)
                || "tg_join_chat".equals(name)
                || "tg_leave_chat".equals(name)
                || "tg_click_button".equals(name)
                || "file_delete".equals(name)
                || "tg_mark_all_read".equals(name)
                || "aura_cloud_restore".equals(name)
                || "shell_exec".equals(name)
                || "tg_webapp_eval_js".equals(name)
                || "tg_webapp_interact".equals(name)
                || "aura_vault_switch".equals(name)
                || "aura_vault_next".equals(name)
                || "aura_vault_next_undone".equals(name)
                || "aura_vault_prepare_new_slot".equals(name)
                || "tg_login_send_code".equals(name)
                || "tg_login_verify_code".equals(name)
                || "tg_login_2fa_password".equals(name)
                || "cloud_sandbox_run".equals(name)
                || "aura_saved_backup".equals(name)
                || "aura_notify_push".equals(name)
                || "aura_workspace_backup".equals(name)
                || "site_publish".equals(name)
                || "site_delete".equals(name)
                || "cloud_cron_create".equals(name)
                || "cloud_cron_delete".equals(name)
                || "cloud_cron_run".equals(name)
                || "vps_exec".equals(name)
                || "vps_upload".equals(name)
                || "vps_download".equals(name)
                || "node_exec".equals(name)
                || "node_python".equals(name)
                || "node_upload".equals(name)
                || "node_download".equals(name)
                || "phone_tap".equals(name)
                || "phone_type".equals(name)
                || "phone_swipe".equals(name)
                || "phone_key".equals(name)
                || "phone_open_app".equals(name)
                || "cloud_browser_action".equals(name)
                || "cloud_browser_open".equals(name)
                || "cloud_browser_session".equals(name)
                || "tg_open_webapp".equals(name)
                || "app_open".equals(name)
                || "aura_set_setting".equals(name)
                || "loop_create".equals(name)
                || "loop_run".equals(name)
                || "loop_delete".equals(name)
                || "trigger_manage".equals(name)
                || "workflow_manage".equals(name)
                || "mcp_call".equals(name)
                || "mcp_connect".equals(name)
                || "mcp_manage".equals(name)
                || "plugin_call".equals(name);
    }

    private static String describePendingAction(String name, JSONObject args) {
        if ("vps_exec".equals(name)) {
            return "Run SSH command on VPS" + (!TextUtils.isEmpty(optStr(args, "server", "")) ? (" (" + optStr(args, "server", "") + ")") : "") + ":\n" + optStr(args, "command", "");
        }
        if ("vps_upload".equals(name)) {
            return "Upload workspace file " + optStr(args, "localPath", "") + " -> VPS:" + optStr(args, "remotePath", "");
        }
        if ("vps_download".equals(name)) {
            return "Download VPS:" + optStr(args, "remotePath", "") + " -> " + optStr(args, "localPath", "");
        }
        if ("node_exec".equals(name)) {
            return "Run shell command on Cloud Compute Node (" + optStr(args, "node", "auto") + "):\n" + optStr(args, "command", "");
        }
        if ("trigger_manage".equals(name)) {
            return "Modify Message Trigger rule (" + optStr(args, "action", "") + "): " + optStr(args, "name", optStr(args, "id", ""));
        }
        if ("workflow_manage".equals(name)) {
            return "Modify/run AI Workflow (" + optStr(args, "action", "") + "): " + optStr(args, "name", optStr(args, "id", ""));
        }
        if ("node_python".equals(name)) {
            return "Run Python script on Cloud Compute Node (" + optStr(args, "node", "auto") + ")";
        }
        if ("node_upload".equals(name)) {
            return "Upload " + optStr(args, "localPath", "") + " -> Compute Node:" + optStr(args, "remotePath", "");
        }
        if ("node_download".equals(name)) {
            return "Download Compute Node:" + optStr(args, "remotePath", "") + " -> " + optStr(args, "localPath", "");
        }
        if ("phone_tap".equals(name)) {
            return "Tap Android UI: " + (!TextUtils.isEmpty(optStr(args, "text", "")) ? ("\"" + optStr(args, "text", "") + "\"") : ("(" + args.optInt("x") + "," + args.optInt("y") + ")"));
        }
        if ("phone_type".equals(name)) {
            return "Type text into Android app" + (!TextUtils.isEmpty(optStr(args, "target", "")) ? (" (" + optStr(args, "target", "") + ")") : "");
        }
        if ("phone_swipe".equals(name) || "phone_key".equals(name) || "phone_open_app".equals(name)) {
            return "Android Phone Action: " + name + " " + (args != null ? args.toString() : "");
        }
        if ("cloud_browser_action".equals(name)) {
            return "Cloud Browser action: " + optStr(args, "action", "") + " " + optStr(args, "selector", optStr(args, "text", ""));
        }
        if ("cloud_browser_open".equals(name)) {
            return "Open Cloud Browser at: " + optStr(args, "url", "(home)");
        }
        if ("cloud_browser_session".equals(name)) {
            return "Manage Cloud Browser session: " + optStr(args, "action", "status");
        }
        if ("tg_open_webapp".equals(name)) {
            return "Open Telegram Mini App: " + optStr(args, "botUsernameOrUrl", optStr(args, "url", ""));
        }
        if ("app_open".equals(name)) {
            return "Open external app / link: " + optStr(args, "target", "url") + " " + optStr(args, "queryOrUrl", "");
        }
        String target = !TextUtils.isEmpty(optStr(args, "username", "")) ? ("@" + optStr(args, "username", "")) : ("ID " + args.optLong("dialogId"));
        if ("tg_send_message".equals(name)) {
            return "Send Telegram message to " + target + ":\n\"" + optStr(args, "text", "") + "\"";
        }
        if ("tg_send_file".equals(name)) {
            return "Send workspace file '" + optStr(args, "path", "") + "' to " + target;
        }
        if ("aura_set_setting".equals(name)) {
            return "Change AuraGram setting '" + optStr(args, "key", "") + "' to " + String.valueOf(args != null ? args.opt("value") : "");
        }
        if ("tg_edit_message".equals(name)) {
            return "Edit Telegram message #" + args.optInt("messageId", args.optInt("msgId")) + " in " + target;
        }
        if ("tg_delete_message".equals(name)) {
            return "Delete Telegram message #" + args.optInt("messageId", args.optInt("msgId")) + " in " + target;
        }
        if ("tg_forward_message".equals(name)) {
            return "Forward message #" + args.optInt("messageId", args.optInt("msgId")) + " from " + args.optLong("fromDialogId") + " to " + args.optLong("toDialogId");
        }
        if ("tg_join_chat".equals(name)) {
            return "Join chat / channel: " + optStr(args, "target", "");
        }
        if ("tg_leave_chat".equals(name)) {
            return "Leave chat / channel: " + target;
        }
        if ("tg_click_button".equals(name)) {
            return "Click bot button '" + optStr(args, "buttonText", optStr(args, "row", "0") + "," + optStr(args, "col", "0")) + "' on msg #" + args.optInt("msgId", args.optInt("messageId")) + " in " + target;
        }
        if ("file_delete".equals(name)) {
            return "Delete workspace file: " + optStr(args, "path", "");
        }
        if ("tg_mark_all_read".equals(name)) {
            return "Mark all unread Telegram chats as read";
        }
        if ("aura_cloud_restore".equals(name)) {
            return "Restore settings & vault metadata from AuraGram Cloud";
        }
        if ("shell_exec".equals(name)) {
            return "Execute shell command:\n" + optStr(args, "cmd", "");
        }
        if ("tg_webapp_eval_js".equals(name)) {
            return "Execute JS inside active Mini App WebView";
        }
        if ("tg_webapp_interact".equals(name)) {
            return "Interact with active Mini App (" + optStr(args, "action", "click") + ")";
        }
        if ("aura_vault_switch".equals(name)) {
            return "Switch active account to Vault ID " + optStr(args, "accountId", "");
        }
        if ("aura_vault_next".equals(name) || "aura_vault_next_undone".equals(name)) {
            return "Switch to next Vault account";
        }
        if ("aura_vault_prepare_new_slot".equals(name)) {
            return "Park active slot to Vault and prepare new login slot";
        }
        if ("tg_login_send_code".equals(name)) {
            return "Send Telegram login code to " + optStr(args, "phoneNumber", "");
        }
        if ("tg_login_verify_code".equals(name)) {
            return "Verify Telegram login code on slot " + args.optInt("slot", -1);
        }
        if ("tg_login_2fa_password".equals(name)) {
            return "Submit 2FA cloud password for Telegram login on slot " + args.optInt("slot", -1);
        }
        if ("cloud_sandbox_run".equals(name)) {
            return "Run " + optStr(args, "language", "python") + " code in cloud sandbox (" + optStr(args, "provider", "auto") + ")";
        }
        if ("aura_saved_backup".equals(name)) {
            return ("restore".equalsIgnoreCase(optStr(args, "action", "backup")) ? "Restore" : "Backup")
                    + " encrypted AI bundle via Telegram Saved Messages";
        }
        if ("aura_notify_push".equals(name)) {
            return "Send push notification via ntfy.sh";
        }
        if ("aura_workspace_backup".equals(name)) {
            return "Run workspace backup action: " + optStr(args, "action", "export_zip");
        }
        if ("loop_create".equals(name)) {
            return "Create scheduled /loop task (every " + args.optInt("intervalMinutes", 60) + "m): " + optStr(args, "prompt", "");
        }
        if ("loop_run".equals(name)) {
            return "Run scheduled /loop task now: " + optStr(args, "id", "(first)");
        }
        if ("loop_delete".equals(name)) {
            return "Delete scheduled /loop task: " + optStr(args, "id", "");
        }
        if ("mcp_call".equals(name)) {
            return "Call MCP tool '" + optStr(args, "tool", "") + "' on server '" + optStr(args, "server", "") + "'";
        }
        if ("mcp_connect".equals(name)) {
            String mcpTarget = !TextUtils.isEmpty(optStr(args, "url", "")) ? optStr(args, "url", "")
                    : (!TextUtils.isEmpty(optStr(args, "name", "")) ? optStr(args, "name", "") : "JSON config");
            return "Connect MCP connector: " + mcpTarget;
        }
        if ("mcp_manage".equals(name)) {
            return "Manage MCP connector (" + optStr(args, "action", "") + "): " + optStr(args, "server", "");
        }
        if ("plugin_call".equals(name)) {
            return "Call custom plugin webhook: " + optStr(args, "name", "");
        }
        if ("site_publish".equals(name)) {
            return "Publish live website/Mini App (slug: " + optStr(args, "slug", "auto") + ")";
        }
        if ("site_delete".equals(name)) {
            return "Delete published website: " + optStr(args, "slug", "");
        }
        if ("cloud_cron_create".equals(name)) {
            return "Create 24/7 Cloud Cron '" + optStr(args, "name", "") + "' (" + optStr(args, "type", "") + ")";
        }
        if ("cloud_cron_delete".equals(name)) {
            return "Delete 24/7 Cloud Cron: " + optStr(args, "id", "");
        }
        if ("cloud_cron_run".equals(name)) {
            return "Run 24/7 Cloud Cron now: " + optStr(args, "id", "");
        }
        return "Run " + name + " " + args.toString();
    }

    private static final class ToolOutcome {
        final String output;
        final String diff;
        final String previewRelPath;

        ToolOutcome(String output, String diff, String previewRelPath) {
            this.output = output != null ? output : "";
            this.diff = diff != null ? diff : "";
            this.previewRelPath = previewRelPath != null ? previewRelPath : "";
        }
    }

    private static String optStr(JSONObject o, String key, String def) {
        return (o != null && !o.isNull(key)) ? o.optString(key, def) : def;
    }

    private static ToolOutcome executeTool(Context ctx, int account, String name, JSONObject args) {
        return executeTool(ctx, account, name, args, null);
    }

    private static ToolOutcome executeTool(Context ctx, int account, String name, JSONObject args, AtomicBoolean cancelled) {
        try {
            switch (name) {
                case "tg_list_chats":
                    return new ToolOutcome(toolListChats(ctx, account, args.optInt("limit", 15), args.optBoolean("unreadOnly", false)), "", "");
                case "tg_resolve_username":
                    return new ToolOutcome(toolResolveUsername(account, optStr(args, "username", "")), "", "");
                case "tg_read_messages":
                    return new ToolOutcome(toolReadMessages(ctx, account, args.optLong("dialogId", 0), optStr(args, "username", ""), args.optInt("limit", 12)), "", "");
                case "tg_search_messages":
                    return new ToolOutcome(toolSearchMessages(ctx, account, optStr(args, "query", ""), args.optLong("dialogId", 0), optStr(args, "username", ""), args.optInt("limit", 15), args.optBoolean("remote", false)), "", "");
                case "tg_send_message":
                    return new ToolOutcome(toolSendMessage(ctx, account, args.optLong("dialogId", 0), optStr(args, "username", ""), optStr(args, "text", ""), args.optInt("replyToMsgId", args.optInt("reply_to_msg_id", 0))), "", "");
                case "tg_send_file":
                    return new ToolOutcome(toolSendFile(ctx, account, args.optLong("dialogId", 0), optStr(args, "username", ""), optStr(args, "path", ""), optStr(args, "caption", ""), args.optBoolean("asPhoto", false)), "", "");
                case "tg_click_button":
                    return new ToolOutcome(toolClickButton(ctx, account, args.optLong("dialogId", 0), optStr(args, "username", ""), args.optInt("msgId", args.optInt("messageId", 0)), optStr(args, "buttonText", ""), args.optInt("row", -1), args.optInt("col", -1), args.optBoolean("open", false)), "", "");
                case "tg_edit_message":
                    return new ToolOutcome(toolEditMessage(ctx, account, args.optLong("dialogId", 0), optStr(args, "username", ""), args.optInt("messageId", args.optInt("msgId", 0)), optStr(args, "text", "")), "", "");
                case "tg_delete_message":
                    return new ToolOutcome(toolDeleteMessage(ctx, account, args.optLong("dialogId", 0), optStr(args, "username", ""), args.optInt("messageId", args.optInt("msgId", 0)), args.optBoolean("forEveryone", true)), "", "");
                case "tg_forward_message":
                    return new ToolOutcome(toolForwardMessage(ctx, account, args.optLong("fromDialogId", 0), args.optLong("toDialogId", 0), args.optInt("messageId", args.optInt("msgId", 0)), args.optBoolean("noQuote", false)), "", "");
                case "tg_pin_message":
                    return new ToolOutcome(toolPinMessage(ctx, account, args.optLong("dialogId", 0), optStr(args, "username", ""), args.optInt("messageId", args.optInt("msgId", 0)), args.optBoolean("unpin", false), args.optBoolean("silent", true)), "", "");
                case "tg_react_message":
                    return new ToolOutcome(toolReactMessage(ctx, account, args.optLong("dialogId", 0), optStr(args, "username", ""), args.optInt("messageId", args.optInt("msgId", 0)), optStr(args, "emoticon", "")), "", "");
                case "tg_join_chat":
                    return new ToolOutcome(toolJoinChat(account, optStr(args, "target", "")), "", "");
                case "tg_leave_chat":
                    return new ToolOutcome(toolLeaveChat(ctx, account, args.optLong("dialogId", 0), optStr(args, "username", "")), "", "");
                case "tg_mute_chat":
                    return new ToolOutcome(toolMuteChat(ctx, account, args.optLong("dialogId", 0), optStr(args, "username", ""), args.optBoolean("mute", true), args.optInt("muteSeconds", 0)), "", "");
                case "tg_archive_chat":
                    return new ToolOutcome(toolArchiveChat(ctx, account, args.optLong("dialogId", 0), optStr(args, "username", ""), args.optBoolean("archive", true)), "", "");
                case "tg_mark_chat_read":
                    return new ToolOutcome(toolMarkChatRead(ctx, account, args.optLong("dialogId", 0), optStr(args, "username", ""), args.optInt("maxId", 0), args.optBoolean("force", false)), "", "");
                case "tg_mark_all_read":
                    return new ToolOutcome(markAllDialogsRead(account, args.optBoolean("force", false)), "", "");
                case "tg_get_profile":
                    return new ToolOutcome(toolGetProfile(account), "", "");
                case "tg_login_status":
                    return new ToolOutcome(AuraRemoteLogin.getLoginStatus(ctx), "", "");
                case "tg_login_send_code":
                    return new ToolOutcome(AuraRemoteLogin.sendLoginCode(ctx, optStr(args, "phoneNumber", ""), args.optInt("slot", -1)), "", "");
                case "tg_login_verify_code":
                    return new ToolOutcome(AuraRemoteLogin.verifyLoginCode(ctx, optStr(args, "phoneNumber", ""), optStr(args, "phoneCodeHash", ""), optStr(args, "code", ""), args.optInt("slot", -1)), "", "");
                case "tg_login_2fa_password":
                    return new ToolOutcome(AuraRemoteLogin.submit2faPassword(ctx, optStr(args, "password", ""), args.optInt("slot", -1)), "", "");
                case "tg_last_webapp_url":
                    return new ToolOutcome(toolLastWebAppUrls(), "", "");
                case "tg_open_webapp":
                    return new ToolOutcome(toolOpenWebApp(ctx, optStr(args, "botUsernameOrUrl", "")), "", "");
                case "tg_webapp_inspect":
                    return new ToolOutcome(AuraWebAppHelper.inspectActiveWebView(), "", "");
                case "tg_webapp_interact":
                    return new ToolOutcome(AuraWebAppHelper.interactActiveWebView(
                            optStr(args, "action", "click"),
                            optStr(args, "selector", ""),
                            optStr(args, "text", ""),
                            optStr(args, "value", ""),
                            args.optInt("waitMs", 0)), "", "");
                case "tg_webapp_eval_js":
                    return new ToolOutcome(AuraWebAppHelper.evalActiveWebViewJs(optStr(args, "script", "")), "", "");
                case "aura_app_context":
                    return new ToolOutcome(AuraAppKnowledge.buildFullReport(ctx), "", "");
                case "aura_navigate":
                    return new ToolOutcome(toolAuraNavigate(ctx, account, optStr(args, "screen", ""), args.optLong("dialogId", 0), optStr(args, "username", ""), optStr(args, "path", "")), "", "");
                case "aura_ui_state":
                    return new ToolOutcome(toolAuraUiState(ctx, account), "", "");
                case "aura_team_run": {
                    AuraAiTeam.TeamResult tr = AuraAiTeam.runTeamTask(ctx, optStr(args, "task", ""), null, cancelled);
                    return new ToolOutcome(tr.finalAnswer + (TextUtils.isEmpty(tr.teamTrace) ? "" : ("\n\n[Team Trace]\n" + tr.teamTrace)), "", tr.previewRelPath);
                }
                case "aura_vault_next":
                    return new ToolOutcome(toolVaultNext(ctx, optStr(args, "group", "")), "", "");
                case "knowledge_search":
                    return new ToolOutcome(AuraAppKnowledge.searchKnowledge(ctx, optStr(args, "query", ""), cancelled), "", "");
                case "image_generate": {
                    String aspect = optStr(args, "aspectRatio", optStr(args, "aspect_ratio", ""));
                    String fmt = optStr(args, "format", "auto");
                    String[] imgRes = AuraAiKeyRouter.generateImageWithRouting(ctx, optStr(args, "prompt", ""), optStr(args, "provider", "auto"), aspect, fmt, cancelled);
                    if (imgRes[0].startsWith("ERROR:")) {
                        return new ToolOutcome(imgRes[0], "", "");
                    }
                    return new ToolOutcome("Generated image via " + imgRes[1] + " -> " + imgRes[0], "", imgRes[0]);
                }
                case "workspace_switch": {
                    String n = optStr(args, "name", AuraAiWorkspace.DEFAULT_WORKSPACE);
                    AuraAiWorkspace.setActiveWorkspace(ctx, n);
                    return new ToolOutcome("Switched active project workspace to: " + AuraAiWorkspace.getActiveWorkspace(ctx), "", "");
                }
                case "aura_get_settings":
                    return new ToolOutcome(toolGetSettings(ctx), "", "");
                case "aura_set_setting":
                    return new ToolOutcome(toolSetSetting(ctx, optStr(args, "key", ""), args.opt("value")), "", "");
                case "aura_vault_list":
                    return new ToolOutcome(toolVaultList(ctx, optStr(args, "group", optStr(args, "tag", ""))), "", "");
                case "aura_vault_switch":
                    return new ToolOutcome(toolVaultSwitch(ctx, optStr(args, "accountId", ""), args.optInt("targetSlot", -1)), "", "");
                case "aura_vault_prepare_new_slot":
                    return new ToolOutcome(AuraRemoteLogin.prepareNewSlot(ctx, optStr(args, "label", ""), optStr(args, "group", AuraVaultManager.DEFAULT_GROUP), args.optInt("targetSlot", -1)), "", "");
                case "aura_vault_note":
                    return new ToolOutcome(toolVaultNote(ctx, optStr(args, "accountId", ""), (args.has("note") && !args.isNull("note")) ? optStr(args, "note", "") : null, optStr(args, "group", optStr(args, "tag", ""))), "", "");
                case "aura_vault_health":
                    return new ToolOutcome(AuraVaultMonitor.buildHealthReport(ctx), "", "");
                case "aura_vault_mark_done":
                    return new ToolOutcome(toolVaultMarkDone(ctx, optStr(args, "accountId", ""), args.optBoolean("done", true)), "", "");
                case "aura_vault_next_undone":
                    return new ToolOutcome(toolVaultNextUndone(ctx, optStr(args, "group", "")), "", "");
                case "aura_vault_clean_sleeping": {
                    long freed = AuraCacheManager.cleanAllSleepingCaches(ctx);
                    if (AuraConfig.trimSleepingDb) freed += AuraCacheManager.trimSleepingChatDatabases(ctx);
                    return new ToolOutcome("Cleaned sleeping caches. Freed " + AuraCacheManager.formatBytes(freed), "", "");
                }
                case "aura_vault_batch_group":
                    return new ToolOutcome(toolVaultBatchGroup(ctx, args.optJSONArray("accountIds"), optStr(args, "group", AuraVaultManager.DEFAULT_GROUP)), "", "");
                case "aura_clean_cache":
                    return new ToolOutcome(toolCleanCache(ctx, args.optBoolean("cleanNow", false)), "", "");
                case "aura_cloud_sync":
                    return new ToolOutcome(toolCloudSync(ctx, false), "", "");
                case "aura_cloud_restore":
                    return new ToolOutcome(toolCloudSync(ctx, true), "", "");
                case "shell_exec": {
                    String cmd = optStr(args, "cmd", optStr(args, "command", "")).trim();
                    if (cmd.isEmpty()) return new ToolOutcome("ERROR: cmd is required.", "", "");
                    boolean remote = args.optBoolean("remote", false);
                    if (!remote) {
                        return new ToolOutcome(AuraVpsManager.execLocalShell(ctx, cmd, 45, cancelled), "", "__AURA_TERMINAL__");
                    }
                    return new ToolOutcome(AuraAiWorkspace.execShell(ctx, cmd, true, cancelled), "", "__AURA_TERMINAL__");
                }
                case "file_list":
                    return new ToolOutcome(AuraAiWorkspace.listFiles(ctx, optStr(args, "path", "")), "", "");
                case "file_read": {
                    int sLine = args.optInt("startLine", 0);
                    int eLine = args.optInt("endLine", 0);
                    String fr = (sLine > 0 || eLine > 0)
                            ? AuraAiWorkspace.readFileRange(ctx, optStr(args, "path", ""), sLine, eLine)
                            : AuraAiWorkspace.readFile(ctx, optStr(args, "path", ""));
                    return new ToolOutcome(fr, "", "");
                }
                case "file_grep": {
                    String q = optStr(args, "query", optStr(args, "pattern", ""));
                    return new ToolOutcome(AuraAiWorkspace.fileGrep(ctx, q, optStr(args, "path", ""), args.optInt("maxResults", 40)), "", "");
                }
                case "file_write": {
                    String p = optStr(args, "path", "");
                    AuraAiWorkspace.EditResult r = AuraAiWorkspace.writeFile(ctx, p, optStr(args, "content", ""));
                    String prev = (r.ok && isPreviewablePath(p)) ? p : "";
                    return new ToolOutcome(r.message, r.diff, prev);
                }
                case "file_edit": {
                    String p = optStr(args, "path", "");
                    String target = optStr(args, "target", optStr(args, "oldText", ""));
                    String rep = optStr(args, "replacement", optStr(args, "newText", ""));
                    AuraAiWorkspace.EditResult r = AuraAiWorkspace.editFile(ctx, p, target, rep);
                    String prev = (r.ok && isPreviewablePath(p)) ? p : "";
                    return new ToolOutcome(r.message, r.diff, prev);
                }
                case "file_delete":
                    return new ToolOutcome(AuraAiWorkspace.deleteFile(ctx, optStr(args, "path", "")), "", "");
                case "file_undo":
                    return new ToolOutcome(AuraAiWorkspace.undoLastEdit(ctx), "", "");
                case "preview_open": {
                    String p = optStr(args, "path", "");
                    File f = AuraAiWorkspace.resolveSafe(ctx, p);
                    boolean wasDir = f.isDirectory();
                    if (wasDir) f = new File(f, "index.html");
                    if (!f.exists() || !f.isFile()) return new ToolOutcome("Preview file not found: " + p, "", "");
                    if (!wasDir && !isPreviewablePath(p)) {
                        return new ToolOutcome("ERROR: File is not previewable (use .html, .htm, .svg, or image): " + p, "", "");
                    }
                    String cleanP = p.replace('\\', '/').replaceAll("^/+|/+$", "");
                    String rel = !wasDir ? cleanP : (cleanP.isEmpty() ? "index.html" : (cleanP + "/index.html"));
                    return new ToolOutcome("Live Preview ready for " + rel + ". User can tap Open Live Preview.", "", rel);
                }
                case "web_search":
                    return new ToolOutcome(AuraAiWorkspace.isWebSearchEnabled(ctx) ? AuraAiWorkspace.webSearch(ctx, optStr(args, "query", "")) : "ERROR: Web Search plugin is disabled in Aura Store.", "", "");
                case "web_fetch":
                    return new ToolOutcome(AuraAiWorkspace.isWebFetchEnabled(ctx) ? AuraAiWorkspace.webFetch(ctx, optStr(args, "url", ""), args.optBoolean("reader", false)) : "ERROR: Web Fetch plugin is disabled in Aura Store.", "", "");
                case "youtube_research":
                    return new ToolOutcome(AuraBuiltInPlugins.isEnabled(ctx, AuraBuiltInPlugins.ID_YOUTUBE) ? AuraBuiltInPlugins.youtubeResearch(optStr(args, "urlOrQuery", "")) : "ERROR: YouTube Research plugin is disabled in Aura Store.", "", "");
                case "research_papers":
                    return new ToolOutcome(AuraBuiltInPlugins.isEnabled(ctx, AuraBuiltInPlugins.ID_PAPERS) ? AuraBuiltInPlugins.researchPapers(optStr(args, "query", ""), optStr(args, "source", "both")) : "ERROR: Research Papers plugin is disabled in Aura Store.", "", "");
                case "crypto_prices":
                    return new ToolOutcome(AuraBuiltInPlugins.isEnabled(ctx, AuraBuiltInPlugins.ID_CRYPTO) ? AuraBuiltInPlugins.cryptoPrices(optStr(args, "coins", "")) : "ERROR: Crypto Prices plugin is disabled in Aura Store.", "", "");
                case "weather_forecast":
                    return new ToolOutcome(AuraBuiltInPlugins.isEnabled(ctx, AuraBuiltInPlugins.ID_WEATHER) ? AuraBuiltInPlugins.weatherForecast(optStr(args, "city", "")) : "ERROR: Weather Forecast plugin is disabled in Aura Store.", "", "");
                case "github_public":
                    return new ToolOutcome(AuraBuiltInPlugins.isEnabled(ctx, AuraBuiltInPlugins.ID_GITHUB) ? AuraBuiltInPlugins.githubPublic(ctx, optStr(args, "query", ""), optStr(args, "repo", "")) : "ERROR: GitHub Public plugin is disabled in Aura Store.", "", "");
                case "app_open":
                    return new ToolOutcome(toolOpenApp(ctx, optStr(args, "target", "url"), optStr(args, "queryOrUrl", "")), "", "");
                case "memory_read":
                    return new ToolOutcome(AuraAiWorkspace.readWorkspaceMemory(ctx, AuraAiWorkspace.getActiveWorkspace(ctx)), "", "");
                case "memory_save":
                    return new ToolOutcome(AuraAiWorkspace.appendWorkspaceMemory(ctx, AuraAiWorkspace.getActiveWorkspace(ctx), optStr(args, "file", "MEMORY.md"), optStr(args, "note", "")), "", "");
                case "memory_forget": {
                    String kw = optStr(args, "keyword", optStr(args, "query", ""));
                    return new ToolOutcome(AuraAiWorkspace.forgetWorkspaceMemory(ctx, AuraAiWorkspace.getActiveWorkspace(ctx), kw), "", "");
                }
                case "skill_list": {
                    StringBuilder sb = new StringBuilder();
                    for (File f : AuraAiWorkspace.listSkillFiles(ctx)) {
                        sb.append("- ").append(f.getName()).append(AuraAiWorkspace.isSkillEnabled(ctx, f.getName()) ? " (ON)" : " (OFF)").append("\n");
                    }
                    return new ToolOutcome(sb.length() > 0 ? sb.toString().trim() : "No skills.", "", "");
                }
                case "skill_read": {
                    String n = resolveSkillFilename(ctx, optStr(args, "name", optStr(args, "filename", optStr(args, "path", ""))));
                    if (n.isEmpty()) return new ToolOutcome("ERROR: Provide valid skill filename.", "", "");
                    return new ToolOutcome(AuraAiWorkspace.readFile(ctx, "skills/" + n), "", "");
                }
                case "skill_save": {
                    String n = optStr(args, "name", optStr(args, "filename", "custom.md")).replaceAll("[^a-zA-Z0-9._-]", "_").replaceAll("^\\.+", "");
                    if (n.isEmpty()) n = "custom.md";
                    if (!n.endsWith(".md")) n += ".md";
                    AuraAiWorkspace.EditResult r = AuraAiWorkspace.writeFile(ctx, "skills/" + n, optStr(args, "content", ""));
                    return new ToolOutcome(r.message, r.diff, "");
                }
                case "skill_delete": {
                    String n = resolveSkillFilename(ctx, optStr(args, "name", optStr(args, "filename", optStr(args, "path", ""))));
                    if (n.isEmpty()) return new ToolOutcome("ERROR: Provide valid skill filename.", "", "");
                    return new ToolOutcome(AuraAiWorkspace.deleteFile(ctx, "skills/" + n), "", "");
                }
                case "loop_list": {
                    List<AuraAiWorkspace.LoopTask> loops = AuraAiWorkspace.loadLoops(ctx);
                    if (loops.isEmpty()) return new ToolOutcome("No scheduled automations.", "", "");
                    StringBuilder sb = new StringBuilder("Scheduled Automations (" + loops.size() + "):\n");
                    for (AuraAiWorkspace.LoopTask t : loops) {
                        sb.append("- [").append(t.id).append("]")
                                .append(!TextUtils.isEmpty(t.name) ? (" (" + t.name + ")") : "")
                                .append(" every ").append(t.intervalMinutes).append("m")
                                .append(t.enabled ? " · ON" : " · OFF")
                                .append(" · runs=").append(t.runCount)
                                .append(!TextUtils.isEmpty(t.lastRunStatus) ? (" (" + t.lastRunStatus + ")") : "")
                                .append(": ").append(t.prompt).append("\n");
                    }
                    return new ToolOutcome(sb.toString().trim(), "", "");
                }
                case "loop_create": {
                    String prompt = optStr(args, "prompt", "").trim();
                    if (TextUtils.isEmpty(prompt)) return new ToolOutcome("ERROR: Provide non-empty prompt for loop_create.", "", "");
                    String loopName = optStr(args, "name", "").trim();
                    int interval = Math.max(5, args.optInt("intervalMinutes", 60));
                    String ws = optStr(args, "workspace", AuraAiWorkspace.getActiveWorkspace(ctx));
                    boolean notify = args.optBoolean("notifyOnComplete", true);
                    AuraAiWorkspace.LoopTask t = AuraAiWorkspace.addLoop(ctx, loopName, prompt, interval, ws, notify);
                    return new ToolOutcome("Created automation " + t.id + (!TextUtils.isEmpty(t.name) ? (" (" + t.name + ")") : "") + " (every " + t.intervalMinutes + " min, workspace=" + t.workspace + ").", "", "");
                }
                case "loop_run":
                    return new ToolOutcome(toolRunLoopNow(ctx, optStr(args, "id", optStr(args, "name", "")), cancelled), "", "");
                case "loop_delete": {
                    String id = optStr(args, "id", optStr(args, "name", "")).trim();
                    boolean removed = AuraAiWorkspace.deleteLoop(ctx, id);
                    return new ToolOutcome(removed ? ("Removed automation " + id) : ("ERROR: Automation not found: " + id), "", "");
                }
                case "mcp_call": {
                    String mcpServer = optStr(args, "server", "");
                    String bgErr = checkMcpBackgroundBlocked(ctx, mcpServer);
                    if (bgErr != null) {
                        return new ToolOutcome(bgErr, "", "");
                    }
                    JSONObject ma = args.optJSONObject("args");
                    if (ma == null) ma = args.optJSONObject("arguments");
                    return new ToolOutcome(AuraMcpClient.callToolSync(ctx, mcpServer, optStr(args, "tool", ""), ma), "", "");
                }
                case "plugin_call": {
                    JSONObject pa = args.optJSONObject("args");
                    if (pa == null) pa = args.optJSONObject("arguments");
                    if (pa == null && (args.has("input") || args.has("query"))) {
                        pa = new JSONObject().put("query", optStr(args, "input", optStr(args, "query", "")));
                    }
                    return new ToolOutcome(AuraAiWorkspace.runCustomPlugin(ctx, optStr(args, "name", ""), pa), "", "");
                }
                case "aura_routine_list":
                    return new ToolOutcome(toolRoutineList(ctx, optStr(args, "accountId", "")), "", "");
                case "aura_routine_manage":
                    return new ToolOutcome(toolRoutineManage(ctx,
                            optStr(args, "action", "add"),
                            optStr(args, "title", "Mini App Bot"),
                            optStr(args, "url", ""),
                            optStr(args, "accountId", "")), "", "");
                case "aura_routine_run":
                    return new ToolOutcome(toolRoutineRun(ctx,
                            optStr(args, "accountId", ""),
                            optStr(args, "url", ""),
                            args.optBoolean("resetToday", false)), "", "");
                case "aura_vault_export_csv":
                    return new ToolOutcome(toolExportVaultCsv(ctx), "", "");
                case "aura_workspace_backup":
                    return new ToolOutcome(toolWorkspaceBackup(ctx, optStr(args, "action", "export_zip")), "", "");
                case "aura_transcribe_audio": {
                    File audioFile = resolveSafeAudioFile(ctx, optStr(args, "path", ""));
                    if (audioFile == null) {
                        return new ToolOutcome("ERROR: Invalid or unsupported audio path (allowed: workspace/cache audio files only).", "", "");
                    }
                    return new ToolOutcome(AuraAiKeyRouter.transcribeAudioFile(ctx, audioFile, optStr(args, "language", ""), cancelled), "", "");
                }
                case "aura_notify_push":
                    return new ToolOutcome(AuraBuiltInPlugins.sendNtfyPush(ctx,
                            optStr(args, "topic", ""),
                            optStr(args, "title", "AuraGram AI"),
                            optStr(args, "message", ""),
                            optStr(args, "priority", "default")), "", "");
                case "cloud_sandbox_run":
                    return new ToolOutcome(AuraAiWorkspace.runCloudSandbox(ctx,
                            optStr(args, "code", ""),
                            optStr(args, "language", "python"),
                            optStr(args, "provider", "auto"),
                            cancelled), "", "");
                case "aura_saved_backup": {
                    String act = optStr(args, "action", "backup").trim().toLowerCase(Locale.US);
                    String pw = optStr(args, "passphrase", "");
                    if ("restore".equals(act)) {
                        return new ToolOutcome(AuraFirebaseCloud.restoreFromSavedMessagesSync(ctx, account, pw), "", "");
                    }
                    if ("backup".equals(act)) {
                        return new ToolOutcome(AuraFirebaseCloud.backupToSavedMessagesSync(ctx, account, pw), "", "");
                    }
                    return new ToolOutcome("ERROR: Invalid action '" + act + "'. Use 'backup' or 'restore'.", "", "");
                }
                case "doc_to_markdown": {
                    File docFile = resolveSafeDocFile(ctx, optStr(args, "path", ""));
                    if (docFile == null) {
                        return new ToolOutcome("ERROR: Invalid or unsupported document path (allowed: workspace/cache .pdf/.docx/.xlsx/.pptx/.csv/.html/.xml/image under 4.8 MB).", "", "");
                    }
                    byte[] bytes;
                    try (FileInputStream fis = new FileInputStream(docFile)) {
                        ByteArrayOutputStream bos = new ByteArrayOutputStream();
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = fis.read(buf)) > 0 && bos.size() < 4_800_001) {
                            bos.write(buf, 0, n);
                        }
                        if (bos.size() > 4_800_000) {
                            return new ToolOutcome("ERROR: Document exceeds 4.8 MB limit.", "", "");
                        }
                        bytes = bos.toByteArray();
                    }
                    return new ToolOutcome(AuraAiKeyRouter.extractDocumentMarkdownSync(ctx, docFile.getName(), bytes, ""), "", "");
                }
                case "aura_text_to_speech":
                    return new ToolOutcome(AuraAiKeyRouter.generateSpeechToWorkspace(
                            ctx, optStr(args, "text", ""), optStr(args, "voice", ""), optStr(args, "lang", "en")), "", "");
                case "site_publish": {
                    String html = optStr(args, "html", "");
                    if (!TextUtils.isEmpty(html) && html.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 524_288) {
                        return new ToolOutcome("ERROR: HTML exceeds 512 KB publish limit.", "", "");
                    }
                    if (TextUtils.isEmpty(html)) {
                        String p = optStr(args, "path", "");
                        if (TextUtils.isEmpty(p)) {
                            return new ToolOutcome("ERROR: Provide html content or workspace path to publish.", "", "");
                        }
                        File f = AuraAiWorkspace.resolveSafe(ctx, p);
                        if (f.isDirectory()) f = new File(f, "index.html");
                        if (!f.isFile()) return new ToolOutcome("ERROR: File not found: " + p, "", "");
                        try (FileInputStream fis = new FileInputStream(f)) {
                            ByteArrayOutputStream bos = new ByteArrayOutputStream();
                            byte[] buf = new byte[8192];
                            int n;
                            while ((n = fis.read(buf)) > 0 && bos.size() <= 524_288) bos.write(buf, 0, n);
                            if (bos.size() > 524_288) {
                                return new ToolOutcome("ERROR: HTML file exceeds 512 KB publish limit.", "", "");
                            }
                            html = new String(bos.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
                        }
                    }
                    return new ToolOutcome(AuraAiKeyRouter.publishSiteSync(
                            ctx, html, optStr(args, "title", ""), optStr(args, "slug", "")), "", "");
                }
                case "site_list":
                    return new ToolOutcome(AuraAiKeyRouter.listSitesFormattedSync(ctx), "", "");
                case "site_delete":
                    return new ToolOutcome(AuraAiKeyRouter.deleteSiteSync(ctx, optStr(args, "slug", "")), "", "");
                case "cloud_cron_create": {
                    String topic = optStr(args, "ntfyTopic", "");
                    if (TextUtils.isEmpty(topic)) topic = AuraBuiltInPlugins.getNtfyTopic(ctx);
                    return new ToolOutcome(AuraAiKeyRouter.createCloudCronSync(
                            ctx,
                            optStr(args, "name", ""),
                            optStr(args, "type", ""),
                            optStr(args, "target", ""),
                            optStr(args, "condition", ""),
                            topic,
                            args.optInt("intervalMinutes", 60)), "", "");
                }
                case "cloud_cron_list":
                    return new ToolOutcome(AuraAiKeyRouter.listCloudCronsFormattedSync(ctx), "", "");
                case "cloud_cron_delete":
                    return new ToolOutcome(AuraAiKeyRouter.deleteCloudCronSync(ctx, optStr(args, "id", "")), "", "");
                case "cloud_cron_run":
                    return new ToolOutcome(AuraAiKeyRouter.runCloudCronSync(ctx, optStr(args, "id", "")), "", "");
                case "currency_convert": {
                    if (!AuraBuiltInPlugins.isEnabled(ctx, AuraBuiltInPlugins.ID_CURRENCY)) {
                        return new ToolOutcome("ERROR: Currency Converter plugin is disabled in Aura Store.", "", "");
                    }
                    double amt = args.has("amount") ? args.optDouble("amount", 1.0) : 1.0;
                    return new ToolOutcome(AuraBuiltInPlugins.currencyConvert(
                            amt, optStr(args, "from", "USD"), optStr(args, "to", "BDT")), "", "");
                }
                case "wikipedia_search":
                    return new ToolOutcome(AuraBuiltInPlugins.isEnabled(ctx, AuraBuiltInPlugins.ID_WIKIPEDIA)
                            ? AuraBuiltInPlugins.wikipediaSearch(optStr(args, "query", ""), optStr(args, "lang", "en"))
                            : "ERROR: Wikipedia plugin is disabled in Aura Store.", "", "");
                case "chart_generate": {
                    if (!AuraBuiltInPlugins.isEnabled(ctx, AuraBuiltInPlugins.ID_CHARTS)) {
                        return new ToolOutcome("ERROR: Charts plugin is disabled in Aura Store.", "", "");
                    }
                    String[] cRes = AuraBuiltInPlugins.generateChart(
                            ctx,
                            args.optJSONObject("chartJson"),
                            optStr(args, "type", "bar"),
                            optStr(args, "title", "Chart"),
                            args.optJSONArray("labels"),
                            args.optJSONArray("values"),
                            optStr(args, "datasetLabel", ""));
                    if (cRes[0].startsWith("ERROR:")) return new ToolOutcome(cRes[0], "", "");
                    return new ToolOutcome("Generated PNG chart -> " + cRes[0], "", cRes[0]);
                }
                case "qr_generate": {
                    if (!AuraBuiltInPlugins.isEnabled(ctx, AuraBuiltInPlugins.ID_QR)) {
                        return new ToolOutcome("ERROR: Offline QR plugin is disabled in Aura Store.", "", "");
                    }
                    String qrContent = optStr(args, "content", "");
                    if (TextUtils.isEmpty(qrContent)) qrContent = optStr(args, "text", "");
                    String[] qRes = AuraBuiltInPlugins.generateQrCode(
                            ctx,
                            qrContent,
                            optStr(args, "filename", ""),
                            args.optInt("size", 512));
                    if (qRes[0].startsWith("ERROR:")) return new ToolOutcome(qRes[0], "", "");
                    return new ToolOutcome("Generated offline QR PNG -> " + qRes[0], "", qRes[0]);
                }
                case "mcp_list_resources": {
                    String mcpServer = optStr(args, "server", "");
                    String bgErr = checkMcpBackgroundBlocked(ctx, mcpServer);
                    if (bgErr != null) return new ToolOutcome(bgErr, "", "");
                    return new ToolOutcome(AuraMcpClient.listResourcesSync(ctx, mcpServer), "", "");
                }
                case "mcp_read_resource": {
                    String mcpServer = optStr(args, "server", "");
                    String bgErr = checkMcpBackgroundBlocked(ctx, mcpServer);
                    if (bgErr != null) return new ToolOutcome(bgErr, "", "");
                    return new ToolOutcome(AuraMcpClient.readResourceSync(ctx, mcpServer, optStr(args, "uri", "")), "", "");
                }
                case "mcp_list_prompts": {
                    String mcpServer = optStr(args, "server", "");
                    String bgErr = checkMcpBackgroundBlocked(ctx, mcpServer);
                    if (bgErr != null) return new ToolOutcome(bgErr, "", "");
                    return new ToolOutcome(AuraMcpClient.listPromptsSync(ctx, mcpServer), "", "");
                }
                case "mcp_get_prompt": {
                    String mcpServer = optStr(args, "server", "");
                    String bgErr = checkMcpBackgroundBlocked(ctx, mcpServer);
                    if (bgErr != null) return new ToolOutcome(bgErr, "", "");
                    JSONObject pa = args.optJSONObject("args");
                    if (pa == null) pa = args.optJSONObject("arguments");
                    return new ToolOutcome(AuraMcpClient.getPromptSync(ctx, mcpServer, optStr(args, "name", ""), pa), "", "");
                }
                case "mcp_list":
                    return new ToolOutcome(AuraMcpClient.formatServersSummary(ctx, optStr(args, "server", ""), optStr(args, "query", "")), "", "");
                case "mcp_search":
                    return new ToolOutcome(toolMcpSearch(optStr(args, "query", ""), optStr(args, "source", "all")), "", "");
                case "mcp_connect":
                    return new ToolOutcome(toolMcpConnect(ctx, args), "", "");
                case "mcp_manage":
                    return new ToolOutcome(toolMcpManage(ctx, optStr(args, "action", ""), optStr(args, "server", "")), "", "");
                case "cloud_browser_open": {
                    String rawUrl = optStr(args, "url", "https://www.google.com");
                    String normUrl = AuraCloudBrowserEngine.normalizeUrl(rawUrl);
                    android.net.Uri parsedNav = null;
                    try { parsedNav = android.net.Uri.parse(normUrl); } catch (Throwable ignore) {}
                    if (!AuraCloudBrowserEngine.isSafePublicUrlResolved(normUrl) || (parsedNav != null && parsedNav.getPort() == 8765)) {
                        return new ToolOutcome("Blocked: Only public internet http(s) URLs are allowed in Cloud Browser.", "", "");
                    }
                    String engReq = optStr(args, "engine", "");
                    String statusMsg = optStr(args, "status", "Opening " + normUrl);
                    boolean openUi = args.optBoolean("openUi", true);
                    int eng = AuraCloudBrowserEngine.resolveEffectiveEngine(ctx, engReq);
                    AuraCloudBrowserEngine.SessionState curCb = AuraCloudBrowserEngine.getState();
                    String curProvLow = (curCb.remoteProvider != null ? curCb.remoteProvider : "").toLowerCase(Locale.US);
                    boolean providerMatches = (eng == AuraCloudBrowserEngine.ENGINE_CLOUD_NODE && !TextUtils.isEmpty(curCb.remoteBaseUrl))
                            || (eng == AuraCloudBrowserEngine.ENGINE_KERNEL && curProvLow.contains("kernel"))
                            || (eng == AuraCloudBrowserEngine.ENGINE_STEEL && curProvLow.contains("steel"))
                            || (eng == AuraCloudBrowserEngine.ENGINE_HYPERBROWSER && curProvLow.contains("hyper"));
                    String extra = "";
                    if (eng == AuraCloudBrowserEngine.ENGINE_BUILTIN && !TextUtils.isEmpty(curCb.remoteLiveUrl)) {
                        AuraCloudBrowserEngine.stopRemoteSession(ctx);
                    } else if (eng != AuraCloudBrowserEngine.ENGINE_BUILTIN && (TextUtils.isEmpty(curCb.remoteLiveUrl) || !providerMatches)) {
                        String startRes = AuraCloudBrowserEngine.startRemoteSession(ctx, engReq);
                        if (startRes.startsWith("ERROR:")) {
                            return new ToolOutcome(startRes, "", "");
                        }
                        extra = "\n" + startRes;
                    }
                    if (!TextUtils.isEmpty(AuraCloudBrowserEngine.getState().remoteBaseUrl)) {
                        String navRes = AuraCloudBrowserEngine.navigateRemoteLiveChromeSync(ctx, normUrl);
                        if (!TextUtils.isEmpty(navRes)) extra = extra + "\n" + navRes;
                    }
                    AuraCloudBrowserEngine.setAiWorking(statusMsg, normUrl);
                    runOnMainSync(() -> {
                        AuraCloudBrowserEngine.openOrReuseBrowserOnMain(ctx, LaunchActivity.instance, normUrl, openUi);
                    }, 4L);
                    return new ToolOutcome("Cloud Browser ready -> " + normUrl + extra + "\nUser can tap 'Open browser' -> 'Take over' / 'Hand back' anytime.", "", "__AURA_BROWSER__");
                }
                case "cloud_browser_action": {
                    String actName = optStr(args, "action", "inspect");
                    if ("wait_for_human".equalsIgnoreCase(actName)) {
                        String pr = optStr(args, "prompt", "Please complete sign-in or verification in Cloud Browser, then tap Hand back.");
                        return new ToolOutcome(AuraCloudBrowserEngine.waitForHumanHandBack(ctx, pr, args.optInt("timeoutSeconds", 60), cancelled), "", "__AURA_BROWSER__");
                    }
                    String r = AuraCloudBrowserEngine.runBuiltInAction(
                            ctx,
                            actName,
                            optStr(args, "selector", ""),
                            optStr(args, "text", ""),
                            optStr(args, "direction", "down"),
                            optStr(args, "script", ""),
                            args.optBoolean("submit", false)
                    );
                    boolean closed = "close".equalsIgnoreCase(actName != null ? actName.trim() : "");
                    return new ToolOutcome(r, "", closed ? "" : "__AURA_BROWSER__");
                }
                case "cloud_browser_screenshot": {
                    String url = optStr(args, "url", "");
                    String r = AuraCloudBrowserEngine.cloudScreenshot(
                            ctx, url, args.optBoolean("fullPage", false),
                            args.optInt("width", 0), args.optInt("height", 0),
                            optStr(args, "engine", "auto")
                    );
                    if (r.startsWith("ERROR:")) {
                        return new ToolOutcome(r, "", "");
                    }
                    String thumb = AuraCloudBrowserEngine.getState().latestThumbRelPath;
                    return new ToolOutcome(r, "", !TextUtils.isEmpty(thumb) ? thumb : "__AURA_BROWSER__");
                }
                case "cloud_browser_profile":
                    return new ToolOutcome(AuraCloudBrowserEngine.handleProfileTool(ctx, optStr(args, "action", "list"), optStr(args, "name", "")), "", "");
                case "workflow_manage":
                    return new ToolOutcome(AuraWorkflowManager.handleTool(
                            ctx, optStr(args, "action", "list"), optStr(args, "name", optStr(args, "id", optStr(args, "workflowId", ""))),
                            optStr(args, "description", ""), optStr(args, "prompt", ""), optStr(args, "input", ""), cancelled), "", "");
                case "trigger_manage":
                    return new ToolOutcome(AuraTriggerEngine.handleTool(
                            ctx, optStr(args, "action", "list"), optStr(args, "name", optStr(args, "id", optStr(args, "ruleId", ""))),
                            optStr(args, "chatFilter", "*"), optStr(args, "keywordFilter", optStr(args, "keywords", "")),
                            optStr(args, "actionType", optStr(args, "triggerAction", optStr(args, "action_type", "ai_notify"))),
                            optStr(args, "instruction", ""),
                            args.optInt("cooldownSec", 60), args.optBoolean("enabled", true)), "", "");
                case "cloud_browser_pdf": {
                    String url = optStr(args, "url", "");
                    String html = optStr(args, "html", "");
                    return new ToolOutcome(AuraCloudBrowserEngine.cloudPdf(ctx, url, html, args.optBoolean("landscape", false), optStr(args, "engine", "auto")), "", "");
                }
                case "cloud_browser_extract": {
                    String url = optStr(args, "url", "");
                    String mode = optStr(args, "mode", "markdown");
                    return new ToolOutcome(AuraCloudBrowserEngine.cloudExtract(ctx, url, mode, args.optJSONArray("selectors"), optStr(args, "prompt", ""), optStr(args, "engine", "auto")), "", "");
                }
                case "cloud_browser_session": {
                    String actName = optStr(args, "action", "status").trim().toLowerCase(Locale.US);
                    if ("start".equals(actName)) {
                        return new ToolOutcome(AuraCloudBrowserEngine.startRemoteSession(ctx, optStr(args, "provider", "")), "", "__AURA_BROWSER__");
                    }
                    if ("stop".equals(actName)) {
                        return new ToolOutcome(AuraCloudBrowserEngine.stopRemoteSession(ctx), "", "");
                    }
                    if ("providers".equals(actName)) {
                        return new ToolOutcome(AuraCloudBrowserEngine.describeProviders(ctx), "", "");
                    }
                    AuraCloudBrowserEngine.SessionState st = AuraCloudBrowserEngine.getState();
                    return new ToolOutcome(
                            "Cloud Browser Status: active=" + st.active
                                    + " | aiDriving=" + st.aiDriving
                                    + " | userTookOver=" + st.userTookOver
                                    + " | url=" + st.currentUrl
                                    + " | remoteProvider=" + st.remoteProvider
                                    + " | remoteSessionId=" + st.remoteSessionId
                                    + "\n" + AuraCloudBrowserEngine.describeProviders(ctx),
                            "",
                            st.active ? "__AURA_BROWSER__" : ""
                    );
                }
                case "vps_list":
                    return new ToolOutcome(AuraVpsManager.describeServers(ctx), "", "");
                case "vps_exec": {
                    String cmd = optStr(args, "command", "");
                    String srv = optStr(args, "server", "");
                    int to = args.optInt("timeoutSeconds", 45);
                    if (TextUtils.isEmpty(cmd)) return new ToolOutcome("ERROR: command is required.", "", "");
                    return new ToolOutcome(AuraVpsManager.execSshCommand(ctx, srv, cmd, to, cancelled), "", "__AURA_TERMINAL__");
                }
                case "vps_upload":
                    return new ToolOutcome(AuraVpsManager.uploadFile(ctx, optStr(args, "server", ""), optStr(args, "localPath", ""), optStr(args, "remotePath", "")), "", "");
                case "vps_download":
                    return new ToolOutcome(AuraVpsManager.downloadFile(ctx, optStr(args, "server", ""), optStr(args, "remotePath", ""), optStr(args, "localPath", "")), "", "");
                case "node_list":
                    return new ToolOutcome(AuraComputeNodeManager.describeNodesSync(ctx), "", "");
                case "node_exec": {
                    String cmd = optStr(args, "command", "");
                    String nd = optStr(args, "node", "auto");
                    int to = args.optInt("timeoutSeconds", 40);
                    if (TextUtils.isEmpty(cmd)) return new ToolOutcome("ERROR: command is required.", "", "");
                    return new ToolOutcome(AuraComputeNodeManager.execCommandSync(ctx, nd, cmd, to, cancelled), "", "__AURA_TERMINAL__");
                }
                case "node_python": {
                    String code = optStr(args, "code", "");
                    String nd = optStr(args, "node", "auto");
                    int to = args.optInt("timeoutSeconds", 45);
                    if (TextUtils.isEmpty(code)) return new ToolOutcome("ERROR: code is required.", "", "");
                    return new ToolOutcome(AuraComputeNodeManager.execPythonSync(ctx, nd, code, to, cancelled), "", "__AURA_TERMINAL__");
                }
                case "node_upload":
                    return new ToolOutcome(AuraComputeNodeManager.uploadFileSync(ctx, optStr(args, "node", "auto"), optStr(args, "localPath", ""), optStr(args, "remotePath", "")), "", "");
                case "node_download":
                    return new ToolOutcome(AuraComputeNodeManager.downloadFileSync(ctx, optStr(args, "node", "auto"), optStr(args, "remotePath", ""), optStr(args, "localPath", "")), "", "");
                case "phone_ui_tree":
                    return new ToolOutcome(AuraAccessibilityService.dumpUiTree(ctx, args.optInt("maxNodes", 45)), "", "");
                case "phone_tap":
                    return new ToolOutcome(AuraAccessibilityService.tap(ctx, optStr(args, "text", ""), args.optInt("x", 0), args.optInt("y", 0)), "", "");
                case "phone_type":
                    return new ToolOutcome(AuraAccessibilityService.typeText(ctx, optStr(args, "text", ""), optStr(args, "target", "")), "", "");
                case "phone_swipe":
                    return new ToolOutcome(AuraAccessibilityService.swipe(ctx, optStr(args, "direction", "up"), args.optInt("x1", 0), args.optInt("y1", 0), args.optInt("x2", 0), args.optInt("y2", 0), args.optInt("durationMs", 280)), "", "");
                case "phone_key":
                    return new ToolOutcome(AuraAccessibilityService.globalKey(ctx, optStr(args, "key", "")), "", "");
                case "phone_open_app":
                    return new ToolOutcome(AuraAccessibilityService.openApp(ctx, optStr(args, "app", "")), "", "");
                default:
                    return new ToolOutcome("Unknown tool: " + name, "", "");
            }
        } catch (Throwable e) {
            return new ToolOutcome("Tool '" + name + "' failed: " + AuraUiHelper.friendlyNetworkError(e, "Unexpected error."), "", "");
        }
    }

    private static String resolveSkillFilename(Context ctx, String rawName) {
        String n = (rawName != null ? rawName : "").replaceAll("[^a-zA-Z0-9._-]", "_").replaceAll("^\\.+", "");
        if (n.isEmpty()) return "";
        if (!n.endsWith(".md")) {
            try {
                File exact = AuraAiWorkspace.resolveSafe(ctx, "skills/" + n);
                if (!exact.isFile()) {
                    File withMd = AuraAiWorkspace.resolveSafe(ctx, "skills/" + n + ".md");
                    if (withMd.isFile()) return n + ".md";
                }
            } catch (Throwable ignore) {
            }
        }
        return n;
    }

    private static boolean hasAllowedDocExtension(String name) {
        if (name == null) return false;
        String lower = name.toLowerCase(Locale.US);
        return lower.endsWith(".pdf") || lower.endsWith(".docx") || lower.endsWith(".xlsx")
                || lower.endsWith(".pptx") || lower.endsWith(".csv") || lower.endsWith(".html")
                || lower.endsWith(".htm") || lower.endsWith(".xml") || lower.endsWith(".png")
                || lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".webp")
                || lower.endsWith(".ods") || lower.endsWith(".odt") || lower.endsWith(".odp");
    }

    private static File resolveSafeDocFile(Context ctx, String path) {
        if (ctx == null || TextUtils.isEmpty(path)) return null;
        try {
            String raw = path.trim();
            File cand = !raw.startsWith("/") ? AuraAiWorkspace.resolveSafe(ctx, raw) : new File(raw);
            String canon = cand.getCanonicalPath();
            File canonicalFile = new File(canon);
            if (!canonicalFile.isFile() || !hasAllowedDocExtension(canonicalFile.getName())) {
                return null;
            }
            boolean insideAllowed = isInsideDirCanon(canon, AuraAiWorkspace.getRoot(ctx))
                    || isInsideDirCanon(canon, ctx.getCacheDir())
                    || isInsideDirCanon(canon, ctx.getExternalFilesDir(null))
                    || isInsideDirCanon(canon, ctx.getExternalCacheDir());
            return insideAllowed ? canonicalFile : null;
        } catch (Throwable ignore) {
            return null;
        }
    }

    private static boolean hasAllowedAudioExtension(String name) {
        if (name == null) return false;
        String lower = name.toLowerCase(Locale.US);
        return lower.endsWith(".ogg") || lower.endsWith(".oga") || lower.endsWith(".opus")
                || lower.endsWith(".mp3") || lower.endsWith(".m4a") || lower.endsWith(".wav")
                || lower.endsWith(".flac") || lower.endsWith(".webm") || lower.endsWith(".mp4")
                || lower.endsWith(".aac") || lower.endsWith(".amr") || lower.endsWith(".3gp");
    }

    private static boolean isInsideDirCanon(String canonPath, File dir) throws Exception {
        if (canonPath == null || dir == null) return false;
        String dirCanon = dir.getCanonicalPath();
        return canonPath.startsWith(dirCanon + File.separator);
    }

    // ---- Native Telegram & AuraGram Tool Implementations ----
    private static File resolveSafeAudioFile(Context ctx, String path) {
        if (ctx == null || TextUtils.isEmpty(path)) return null;
        try {
            String raw = path.trim();
            File cand = !raw.startsWith("/") ? AuraAiWorkspace.resolveSafe(ctx, raw) : new File(raw);
            String canon = cand.getCanonicalPath();
            File canonicalFile = new File(canon);
            if (!canonicalFile.isFile() || !hasAllowedAudioExtension(canonicalFile.getName())) {
                return null;
            }
            boolean insideAllowed = isInsideDirCanon(canon, AuraAiWorkspace.getRoot(ctx))
                    || isInsideDirCanon(canon, ctx.getCacheDir())
                    || isInsideDirCanon(canon, ctx.getExternalFilesDir(null))
                    || isInsideDirCanon(canon, ctx.getExternalCacheDir());
            return insideAllowed ? canonicalFile : null;
        } catch (Throwable ignore) {
            return null;
        }
    }

    private static boolean isPreviewablePath(String p) {
        if (p == null) return false;
        String l = p.toLowerCase(Locale.US);
        return l.endsWith(".html") || l.endsWith(".htm") || l.endsWith(".svg")
                || l.endsWith(".png") || l.endsWith(".jpg") || l.endsWith(".jpeg")
                || l.endsWith(".webp") || l.endsWith(".gif");
    }

    private static boolean isProtectedDialog(Context ctx, long did) {
        if (!isProtectSecrets(ctx)) return false;
        long norm = normalizeDialogId(did);
        return DialogObject.isEncryptedDialog(did) || DialogObject.isEncryptedDialog(norm)
                || norm == 777000L || norm == 42777L;
    }

    private static long normalizeDialogId(long rawId) {
        if (rawId <= -1000000000000L) {
            return -(Math.abs(rawId) - 1000000000000L);
        }
        return rawId;
    }

    private static String cleanUsernameInput(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.startsWith("https://")) s = s.substring(8);
        else if (s.startsWith("http://")) s = s.substring(7);
        if (s.startsWith("t.me/")) s = s.substring(5);
        else if (s.startsWith("telegram.me/")) s = s.substring(12);
        if (s.startsWith("@")) s = s.substring(1);
        int qIdx = s.indexOf('?');
        if (qIdx >= 0) s = s.substring(0, qIdx);
        int slashIdx = s.indexOf('/');
        if (slashIdx >= 0) s = s.substring(0, slashIdx);
        return s.trim();
    }

    private static TLRPC.InputPeer resolveInputPeerSync(int account, long rawDialogId) {
        long did = normalizeDialogId(rawDialogId);
        if (did == 0) return null;
        MessagesController mc = MessagesController.getInstance(account);
        TLRPC.InputPeer peer = mc.getInputPeer(did);
        if (peer == null || peer instanceof TLRPC.TL_inputPeerEmpty) {
            CountDownLatch latch = new CountDownLatch(1);
            try {
                MessagesStorage ms = MessagesStorage.getInstance(account);
                ms.getStorageQueue().postRunnable(() -> {
                    try {
                        if (did > 0) {
                            TLRPC.User u = ms.getUser(did);
                            if (u != null) mc.putUsers(new ArrayList<>(Collections.singletonList(u)), true);
                        } else {
                            TLRPC.Chat c = ms.getChat(-did);
                            if (c != null) mc.putChats(new ArrayList<>(Collections.singletonList(c)), true);
                        }
                    } catch (Throwable ignore) {
                    } finally {
                        latch.countDown();
                    }
                });
                latch.await(3, TimeUnit.SECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            } catch (Throwable ignore) {
            }
            peer = mc.getInputPeer(did);
        }
        return (peer == null || peer instanceof TLRPC.TL_inputPeerEmpty) ? null : peer;
    }

    private static TLObject sendRpcRawSync(int account, TLObject req, int timeoutSec, String[] errOut) {
        AtomicReference<TLObject> respRef = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        ConnectionsManager cm = ConnectionsManager.getInstance(account);
        int reqId = cm.sendRequest(req, (response, error) -> {
            if (error != null) {
                if (errOut != null && errOut.length > 0) {
                    errOut[0] = "TELEGRAM_ERROR (" + error.code + "): " + error.text;
                }
            } else {
                respRef.set(response);
            }
            latch.countDown();
        });
        try {
            if (!latch.await(Math.max(3, timeoutSec), TimeUnit.SECONDS)) {
                if (reqId > 0) {
                    try { cm.cancelRequest(reqId, true); } catch (Throwable ignore) {}
                }
                if (errOut != null && errOut.length > 0 && TextUtils.isEmpty(errOut[0])) {
                    errOut[0] = "Timed out waiting for Telegram server response (" + timeoutSec + "s).";
                }
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            if (reqId > 0) {
                try { cm.cancelRequest(reqId, true); } catch (Throwable ignore) {}
            }
            if (errOut != null && errOut.length > 0 && TextUtils.isEmpty(errOut[0])) {
                errOut[0] = "Interrupted waiting for Telegram response.";
            }
        }
        return respRef.get();
    }

    private static boolean runOnMainSync(Runnable r, long timeoutSec) {
        if (r == null) return true;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            r.run();
            return true;
        }
        CountDownLatch latch = new CountDownLatch(1);
        MAIN.post(() -> {
            try {
                r.run();
            } finally {
                latch.countDown();
            }
        });
        try {
            return latch.await(Math.max(1L, timeoutSec), TimeUnit.SECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static ArrayList<TLRPC.Dialog> snapshotDialogsSafe(MessagesController mc, int folder) {
        if (mc == null) return new ArrayList<>();
        final ArrayList<TLRPC.Dialog>[] ref = new ArrayList[]{new ArrayList<>()};
        runOnMainSync(() -> {
            try {
                ArrayList<TLRPC.Dialog> raw = mc.getDialogs(folder);
                if (raw != null) ref[0] = new ArrayList<>(raw);
            } catch (Throwable ignore) {
            }
        }, 2L);
        return ref[0];
    }

    private static ArrayList<MessageObject> snapshotDialogMessagesSafe(MessagesController mc, long did) {
        if (mc == null) return new ArrayList<>();
        final ArrayList<MessageObject>[] ref = new ArrayList[]{new ArrayList<>()};
        runOnMainSync(() -> {
            try {
                ArrayList<MessageObject> raw = mc.dialogMessage.get(did);
                if (raw != null) ref[0] = new ArrayList<>(raw);
            } catch (Throwable ignore) {
            }
        }, 2L);
        return ref[0];
    }

    private static String sendRpcSync(int account, TLObject req, String okMessage) {
        String[] err = new String[1];
        TLObject res = sendRpcRawSync(account, req, 12, err);
        if (!TextUtils.isEmpty(err[0])) return err[0];
        if (res instanceof TLRPC.Updates) {
            try {
                MessagesController.getInstance(account).processUpdates((TLRPC.Updates) res, false);
            } catch (Throwable ignore) {
            }
        }
        return res != null ? okMessage : "TELEGRAM_ERROR: Empty response.";
    }

    private static TLRPC.TL_contacts_resolvedPeer resolveUsernameRpc(int account, String rawUsername, String[] errOut) {
        String u = cleanUsernameInput(rawUsername);
        if (TextUtils.isEmpty(u)) {
            if (errOut != null && errOut.length > 0) errOut[0] = "ERROR: Provide a valid @username.";
            return null;
        }
        TLRPC.TL_contacts_resolveUsername req = new TLRPC.TL_contacts_resolveUsername();
        req.username = u;
        TLObject res = sendRpcRawSync(account, req, 12, errOut);
        if (res instanceof TLRPC.TL_contacts_resolvedPeer) {
            TLRPC.TL_contacts_resolvedPeer rp = (TLRPC.TL_contacts_resolvedPeer) res;
            MessagesController mc = MessagesController.getInstance(account);
            if (rp.users != null && !rp.users.isEmpty()) mc.putUsers(rp.users, false);
            if (rp.chats != null && !rp.chats.isEmpty()) mc.putChats(rp.chats, false);
            return rp;
        }
        if (errOut != null && errOut.length > 0 && TextUtils.isEmpty(errOut[0])) {
            errOut[0] = "ERROR: Username not found: @" + u;
        }
        return null;
    }

    private static long resolveDialogOrUsername(int account, long rawDialogId, String username, String[] errOut) {
        if (rawDialogId != 0) return normalizeDialogId(rawDialogId);
        if (TextUtils.isEmpty(username)) {
            if (errOut != null && errOut.length > 0) errOut[0] = "ERROR: Provide dialogId or username.";
            return 0L;
        }
        String rawLower = username.trim().toLowerCase(Locale.US);
        if ("me".equals(rawLower) || "self".equals(rawLower) || "@me".equals(rawLower)) {
            return UserConfig.getInstance(account).getClientUserId();
        }
        String clean = cleanUsernameInput(username).toLowerCase(Locale.US);
        if (clean.isEmpty()) {
            if (errOut != null && errOut.length > 0) errOut[0] = "ERROR: Invalid username: " + username;
            return 0L;
        }
        MessagesController mc = MessagesController.getInstance(account);
        for (int folder = 0; folder <= 1; folder++) {
            for (TLRPC.Dialog d : snapshotDialogsSafe(mc, folder)) {
                if (d.id > 0) {
                    TLRPC.User u = mc.getUser(d.id);
                    if (u != null && u.username != null && u.username.equalsIgnoreCase(clean)) return d.id;
                } else {
                    TLRPC.Chat c = mc.getChat(-d.id);
                    if (c != null && c.username != null && c.username.equalsIgnoreCase(clean)) return d.id;
                }
            }
        }
        TLRPC.TL_contacts_resolvedPeer rp = resolveUsernameRpc(account, clean, errOut);
        if (rp != null && rp.peer != null) {
            return normalizeDialogId(DialogObject.getPeerDialogId(rp.peer));
        }
        return 0L;
    }

    private static String toolResolveUsername(int account, String username) {
        String[] err = new String[1];
        TLRPC.TL_contacts_resolvedPeer rp = resolveUsernameRpc(account, username, err);
        if (rp == null) return !TextUtils.isEmpty(err[0]) ? err[0] : "ERROR: Failed to resolve username.";
        long did = rp.peer != null ? normalizeDialogId(DialogObject.getPeerDialogId(rp.peer)) : 0L;
        String type = "unknown";
        String title = "";
        String uname = cleanUsernameInput(username);
        if (rp.peer instanceof TLRPC.TL_peerUser && rp.users != null) {
            for (TLRPC.User u : rp.users) {
                if (u.id == rp.peer.user_id) {
                    type = u.bot ? "bot" : "user";
                    title = ((u.first_name != null ? u.first_name : "") + " " + (u.last_name != null ? u.last_name : "")).trim();
                    if (!TextUtils.isEmpty(u.username)) uname = u.username;
                    break;
                }
            }
        } else if (rp.chats != null && !rp.chats.isEmpty()) {
            long cid = rp.peer instanceof TLRPC.TL_peerChannel ? rp.peer.channel_id : (rp.peer instanceof TLRPC.TL_peerChat ? rp.peer.chat_id : 0);
            for (TLRPC.Chat c : rp.chats) {
                if (cid == 0 || c.id == cid) {
                    type = ChatObject.isChannel(c) && !c.megagroup ? "channel" : "group";
                    title = c.title != null ? c.title : "";
                    if (!TextUtils.isEmpty(c.username)) uname = c.username;
                    break;
                }
            }
        }
        return "Resolved @" + uname + "\n- dialogId: " + did + "\n- type: " + type + "\n- title: " + title;
    }

    private static String resolveDialogName(MessagesController mc, long did) {
        if (did > 0) {
            TLRPC.User u = mc.getUser(did);
            if (u != null) {
                String n = ((u.first_name != null ? u.first_name : "") + " " + (u.last_name != null ? u.last_name : "")).trim();
                if (!n.isEmpty()) return n;
                if (!TextUtils.isEmpty(u.username)) return "@" + u.username;
            }
        } else if (did < 0) {
            TLRPC.Chat c = mc.getChat(-did);
            if (c != null && !TextUtils.isEmpty(c.title)) return c.title;
        }
        return "Chat " + did;
    }

    private static MessageObject firstMessage(MessagesController mc, long did) {
        ArrayList<MessageObject> arr = snapshotDialogMessagesSafe(mc, did);
        return (arr != null && !arr.isEmpty()) ? arr.get(0) : null;
    }

    private static String toolListChats(Context ctx, int account, int limit, boolean unreadOnly) {
        MessagesController mc = MessagesController.getInstance(account);
        int cap = Math.max(1, Math.min(40, limit));
        StringBuilder sb = new StringBuilder();
        int count = 0;
        for (int folder = 0; folder <= 1; folder++) {
            ArrayList<TLRPC.Dialog> dialogs = snapshotDialogsSafe(mc, folder);
            for (TLRPC.Dialog d : dialogs) {
                if (isProtectedDialog(ctx, d.id)) continue;
                int unread = mc.getDialogUnreadCount(d);
                if (unreadOnly && unread <= 0 && !d.unread_mark) continue;
                count++;
                String name = resolveDialogName(mc, d.id);
                MessageObject last = firstMessage(mc, d.id);
                String snippet = (last != null && last.messageText != null) ? last.messageText.toString().replace('\n', ' ') : "";
                if (snippet.length() > 90) snippet = snippet.substring(0, 90) + "...";
                sb.append(count).append(". ")
                        .append(folder == 1 ? "[ARCHIVED] " : "")
                        .append(name)
                        .append(" [id=").append(d.id).append("]")
                        .append(unread > 0 ? (" · " + unread + " unread") : "")
                        .append(snippet.isEmpty() ? "" : (" — " + snippet))
                        .append("\n");
                if (count >= cap) break;
            }
            if (count >= cap) break;
        }
        if (count == 0) {
            // Cold-start SQLite fallback (thread-safe AtomicReference avoids StringBuilder race on timeout)
            CountDownLatch latch = new CountDownLatch(1);
            AtomicReference<String> dbTextRef = new AtomicReference<>("");
            try {
                MessagesStorage ms = MessagesStorage.getInstance(account);
                AtomicReference<Integer> dbCountRef = new AtomicReference<>(0);
                ms.getStorageQueue().postRunnable(() -> {
                    SQLiteCursor cursor = null;
                    StringBuilder dbSb = new StringBuilder();
                    int found = 0;
                    try {
                        SQLiteDatabase db = ms.getDatabase();
                        if (db != null) {
                            String sql = unreadOnly
                                    ? "SELECT did, unread_count, folder_id FROM dialogs WHERE unread_count > 0 ORDER BY date DESC LIMIT ?"
                                    : "SELECT did, unread_count, folder_id FROM dialogs ORDER BY date DESC LIMIT ?";
                            cursor = db.queryFinalized(sql, cap);
                            while (cursor.next()) {
                                long did = cursor.longValue(0);
                                int unread = cursor.intValue(1);
                                int fld = cursor.intValue(2);
                                if (isProtectedDialog(ctx, did)) continue;
                                found++;
                                dbSb.append(found).append(". ")
                                        .append(fld == 1 ? "[ARCHIVED] " : "")
                                        .append("Dialog [id=").append(did).append("]")
                                        .append(unread > 0 ? (" · " + unread + " unread") : "")
                                        .append("\n");
                            }
                        }
                        dbTextRef.set(dbSb.toString());
                        dbCountRef.set(found);
                    } catch (Throwable ignore) {
                    } finally {
                        if (cursor != null) cursor.dispose();
                        latch.countDown();
                    }
                });
                if (latch.await(3, TimeUnit.SECONDS)) {
                    sb.append(dbTextRef.get());
                    count = dbCountRef.get();
                }
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            } catch (Throwable ignore) {
            }
        }
        return count > 0 ? sb.toString().trim() : (unreadOnly ? "No unread chats found." : "No loaded chats yet (sign in to Telegram first).");
    }

    private static String formatButtonsForMessage(TLRPC.Message msg) {
        if (msg == null || msg.reply_markup == null) return "";
        StringBuilder out = new StringBuilder();
        if (msg.reply_markup instanceof TLRPC.TL_replyInlineMarkup) {
            TLRPC.TL_replyInlineMarkup rm = (TLRPC.TL_replyInlineMarkup) msg.reply_markup;
            for (int r = 0; r < rm.rows.size(); r++) {
                TL_keyboard.KeyboardInlineButtonRow row = rm.rows.get(r);
                for (int c = 0; c < row.buttons.size(); c++) {
                    TL_keyboard.KeyboardInlineButton b = row.buttons.get(c);
                    String kind = "inline";
                    if (b.type instanceof TL_keyboard.TL_inlineButtonTypeCallback) kind = "callback";
                    else if (b.type instanceof TL_keyboard.TL_inlineButtonTypeWebView) kind = "webapp:" + ((TL_keyboard.TL_inlineButtonTypeWebView) b.type).url;
                    else if (b.type instanceof TL_keyboard.TL_inlineButtonTypeUrl) kind = "url:" + ((TL_keyboard.TL_inlineButtonTypeUrl) b.type).url;
                    else if (b.type instanceof TL_keyboard.TL_inlineButtonTypeUrlAuth) kind = "urlauth:" + ((TL_keyboard.TL_inlineButtonTypeUrlAuth) b.type).url;
                    else if (b.type instanceof TL_keyboard.TL_inlineButtonTypeCopy) kind = "copy:" + ((TL_keyboard.TL_inlineButtonTypeCopy) b.type).copy_text;
                    else if (b.type instanceof TL_keyboard.TL_inlineButtonTypeSwitchInline) kind = "switch";
                    out.append("[").append(r).append(",").append(c).append(" \"")
                            .append(b.text != null ? b.text : "").append("\" (").append(kind).append(")] ");
                }
            }
        } else if (msg.reply_markup instanceof TLRPC.TL_replyKeyboardMarkup) {
            TLRPC.TL_replyKeyboardMarkup km = (TLRPC.TL_replyKeyboardMarkup) msg.reply_markup;
            for (int r = 0; r < km.rows.size(); r++) {
                TL_keyboard.KeyboardButtonRow row = km.rows.get(r);
                for (int c = 0; c < row.buttons.size(); c++) {
                    TL_keyboard.KeyboardButton b = row.buttons.get(c);
                    String kind = (b.type instanceof TL_keyboard.TL_buttonTypeSimpleWebView)
                            ? ("webapp:" + ((TL_keyboard.TL_buttonTypeSimpleWebView) b.type).url)
                            : "reply";
                    out.append("[").append(r).append(",").append(c).append(" \"")
                            .append(b.text != null ? b.text : "").append("\" (").append(kind).append(")] ");
                }
            }
        }
        return out.toString().trim();
    }

    private static String toolReadMessages(Context ctx, int account, long rawDialogId, String username, int limit) {
        String[] err = new String[1];
        long dialogId = resolveDialogOrUsername(account, rawDialogId, username, err);
        if (dialogId == 0) return !TextUtils.isEmpty(err[0]) ? err[0] : "ERROR: Provide a valid dialogId or username.";
        if (isProtectedDialog(ctx, dialogId)) return "Blocked by Secret/Login-Code protection in AI Settings.";
        MessagesController mc = MessagesController.getInstance(account);
        String name = resolveDialogName(mc, dialogId);
        int max = Math.max(1, Math.min(30, limit));

        // 1. Query local Telegram SQLite history (messages_v2) on MessagesStorage queue
        List<String> lines = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch dbLatch = new CountDownLatch(1);
        try {
            MessagesStorage ms = MessagesStorage.getInstance(account);
            ms.getStorageQueue().postRunnable(() -> {
                SQLiteCursor cursor = null;
                try {
                    SQLiteDatabase db = ms.getDatabase();
                    if (db != null) {
                        cursor = db.queryFinalized(
                                "SELECT mid, data, out FROM messages_v2 WHERE uid = ? ORDER BY date DESC, mid DESC LIMIT ?",
                                dialogId, max
                        );
                        while (cursor.next()) {
                            int mid = cursor.intValue(0);
                            boolean isOut = cursor.intValue(2) != 0;
                            NativeByteBuffer data = cursor.byteBufferValue(1);
                            String body = "(media/non-text)";
                            String btns = "";
                            if (data != null) {
                                try {
                                    TLRPC.Message msg = TLRPC.Message.TLdeserialize(data, data.readInt32(false), false);
                                    if (msg != null) {
                                        if (!TextUtils.isEmpty(msg.message)) {
                                            body = msg.message.replace('\n', ' ');
                                        }
                                        btns = formatButtonsForMessage(msg);
                                    }
                                } catch (Throwable ignore) {
                                } finally {
                                    data.reuse();
                                }
                            }
                            if (body.length() > 260) body = body.substring(0, 260) + "...";
                            lines.add("[id=" + mid + "] " + (isOut ? "Me: " : "") + body + (btns.isEmpty() ? "" : ("\n     Buttons: " + btns)));
                        }
                    }
                } catch (Throwable ignore) {
                } finally {
                    if (cursor != null) cursor.dispose();
                    dbLatch.countDown();
                }
            });
            dbLatch.await(4, TimeUnit.SECONDS);
        } catch (Throwable ignore) {
        }

        List<String> snap;
        synchronized (lines) {
            snap = new ArrayList<>(lines);
        }
        if (!snap.isEmpty()) {
            StringBuilder sb = new StringBuilder("Recent " + snap.size() + " message(s) in " + name + " [dialogId=" + dialogId + "]:\n");
            for (int i = snap.size() - 1; i >= 0; i--) {
                sb.append("- ").append(snap.get(i)).append("\n");
            }
            return sb.toString().trim();
        }

        // 2. Fallback to RAM dialog cache
        ArrayList<MessageObject> arr = snapshotDialogMessagesSafe(mc, dialogId);
        if (arr != null && !arr.isEmpty()) {
            StringBuilder sb = new StringBuilder("Recent messages in " + name + " [dialogId=" + dialogId + "]:\n");
            int cap = Math.min(arr.size(), max);
            for (int i = 0; i < cap; i++) {
                MessageObject mo = arr.get(i);
                String txt = (mo != null && mo.messageText != null) ? mo.messageText.toString() : "(media/non-text)";
                int mid = mo != null ? mo.getId() : 0;
                String btns = (mo != null && mo.messageOwner != null) ? formatButtonsForMessage(mo.messageOwner) : "";
                sb.append("- [id=").append(mid).append("] ").append(txt)
                        .append(btns.isEmpty() ? "" : ("\n     Buttons: " + btns)).append("\n");
            }
            return sb.toString().trim();
        }

        // 3. Live MTProto fallback
        TLRPC.InputPeer peer = resolveInputPeerSync(account, dialogId);
        if (peer != null) {
            TLRPC.TL_messages_getHistory req = new TLRPC.TL_messages_getHistory();
            req.peer = peer;
            req.limit = max;
            String[] rpcErr = new String[1];
            TLObject resp = sendRpcRawSync(account, req, 12, rpcErr);
            if (resp instanceof TLRPC.messages_Messages) {
                TLRPC.messages_Messages mm = (TLRPC.messages_Messages) resp;
                if (mm.users != null && !mm.users.isEmpty()) mc.putUsers(mm.users, false);
                if (mm.chats != null && !mm.chats.isEmpty()) mc.putChats(mm.chats, false);
                if (!mm.messages.isEmpty()) {
                    StringBuilder sb = new StringBuilder("Remote history (" + mm.messages.size() + ") in " + resolveDialogName(mc, dialogId) + " [dialogId=" + dialogId + "]:\n");
                    for (int i = mm.messages.size() - 1; i >= 0; i--) {
                        TLRPC.Message msg = mm.messages.get(i);
                        String body = !TextUtils.isEmpty(msg.message) ? msg.message.replace('\n', ' ') : "(media/non-text)";
                        if (body.length() > 260) body = body.substring(0, 260) + "...";
                        String btns = formatButtonsForMessage(msg);
                        sb.append("- [id=").append(msg.id).append("] ").append(msg.out ? "Me: " : "").append(body)
                                .append(btns.isEmpty() ? "" : ("\n     Buttons: " + btns)).append("\n");
                    }
                    return sb.toString().trim();
                }
            }
        }
        return "No messages found for " + name + " [dialogId=" + dialogId + "].";
    }

    private static String toolSearchMessages(Context ctx, int account, String query, long rawDialogId, String username, int limit, boolean remoteOnly) {
        if (TextUtils.isEmpty(query)) return "ERROR: Provide a search query.";
        String[] err = new String[1];
        long targetDid = (rawDialogId != 0 || !TextUtils.isEmpty(username))
                ? resolveDialogOrUsername(account, rawDialogId, username, err)
                : 0L;
        if ((rawDialogId != 0 || !TextUtils.isEmpty(username)) && targetDid == 0) {
            return !TextUtils.isEmpty(err[0]) ? err[0] : "ERROR: Could not resolve peer.";
        }
        if (targetDid != 0 && isProtectedDialog(ctx, targetDid)) {
            return "Blocked by Secret/Login-Code protection in AI Settings.";
        }
        int cap = Math.max(1, Math.min(30, limit));
        String q = query.trim().toLowerCase(Locale.US);
        MessagesController mc = MessagesController.getInstance(account);
        StringBuilder sb = new StringBuilder();
        int hits = 0;

        if (!remoteOnly) {
            if (targetDid == 0) {
                for (int folder = 0; folder <= 1; folder++) {
                    for (TLRPC.Dialog d : snapshotDialogsSafe(mc, folder)) {
                        if (isProtectedDialog(ctx, d.id)) continue;
                        String name = resolveDialogName(mc, d.id);
                        MessageObject last = firstMessage(mc, d.id);
                        String txt = (last != null && last.messageText != null) ? last.messageText.toString() : "";
                        if (name.toLowerCase(Locale.US).contains(q) || txt.toLowerCase(Locale.US).contains(q)) {
                            hits++;
                            sb.append("- [dialog=").append(d.id).append("] ").append(name).append(": ")
                                    .append(txt.length() > 100 ? txt.substring(0, 100) + "..." : txt).append("\n");
                            if (hits >= cap) break;
                        }
                    }
                    if (hits >= cap) break;
                }
            }
            if (hits < cap) {
                List<String> dbHits = Collections.synchronizedList(new ArrayList<>());
                CountDownLatch latch = new CountDownLatch(1);
                int need = cap - hits;
                try {
                    MessagesStorage ms = MessagesStorage.getInstance(account);
                    ms.getStorageQueue().postRunnable(() -> {
                        SQLiteCursor cursor = null;
                        try {
                            SQLiteDatabase db = ms.getDatabase();
                            if (db != null) {
                                cursor = targetDid != 0
                                        ? db.queryFinalized("SELECT mid, uid, data FROM messages_v2 WHERE uid = ? ORDER BY date DESC, mid DESC LIMIT 120", targetDid)
                                        : db.queryFinalized("SELECT mid, uid, data FROM messages_v2 ORDER BY date DESC LIMIT 200");
                                while (cursor.next() && dbHits.size() < need) {
                                    int mid = cursor.intValue(0);
                                    long uid = cursor.longValue(1);
                                    if (isProtectedDialog(ctx, uid)) continue;
                                    NativeByteBuffer data = cursor.byteBufferValue(2);
                                    if (data != null) {
                                        try {
                                            TLRPC.Message msg = TLRPC.Message.TLdeserialize(data, data.readInt32(false), false);
                                            if (msg != null && !TextUtils.isEmpty(msg.message) && msg.message.toLowerCase(Locale.US).contains(q)) {
                                                String b = msg.message.replace('\n', ' ');
                                                if (b.length() > 160) b = b.substring(0, 160) + "...";
                                                dbHits.add("- [dialog=" + uid + " msg=" + mid + "] " + b);
                                            }
                                        } catch (Throwable ignore) {
                                        } finally {
                                            data.reuse();
                                        }
                                    }
                                }
                            }
                        } catch (Throwable ignore) {
                        } finally {
                            if (cursor != null) cursor.dispose();
                            latch.countDown();
                        }
                    });
                    boolean done = latch.await(4, TimeUnit.SECONDS);
                    if (!done) {
                        sb.append("(Local search timed out)\n");
                    }
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                } catch (Throwable ignore) {
                }
                List<String> dbSnap;
                synchronized (dbHits) {
                    dbSnap = new ArrayList<>(dbHits);
                }
                for (String h : dbSnap) {
                    sb.append(h).append("\n");
                    hits++;
                }
            }
        }

        if (hits == 0 || remoteOnly) {
            TLObject req;
            if (targetDid != 0) {
                TLRPC.InputPeer peer = resolveInputPeerSync(account, targetDid);
                if (peer == null) return "ERROR: Could not resolve peer for dialog " + targetDid;
                TLRPC.TL_messages_search s = new TLRPC.TL_messages_search();
                s.peer = peer;
                s.q = query.trim();
                s.filter = new TLRPC.TL_inputMessagesFilterEmpty();
                s.saved_reaction = null;
                s.limit = cap;
                req = s;
            } else {
                TLRPC.TL_messages_searchGlobal sg = new TLRPC.TL_messages_searchGlobal();
                sg.q = query.trim();
                sg.filter = new TLRPC.TL_inputMessagesFilterEmpty();
                sg.offset_peer = new TLRPC.TL_inputPeerEmpty();
                sg.limit = cap;
                req = sg;
            }
            String[] rpcErr = new String[1];
            TLObject resp = sendRpcRawSync(account, req, 12, rpcErr);
            if (resp instanceof TLRPC.messages_Messages) {
                TLRPC.messages_Messages mm = (TLRPC.messages_Messages) resp;
                if (mm.users != null && !mm.users.isEmpty()) mc.putUsers(mm.users, false);
                if (mm.chats != null && !mm.chats.isEmpty()) mc.putChats(mm.chats, false);
                for (TLRPC.Message msg : mm.messages) {
                    long did = msg.peer_id != null ? normalizeDialogId(DialogObject.getPeerDialogId(msg.peer_id)) : targetDid;
                    if (isProtectedDialog(ctx, did)) continue;
                    String b = !TextUtils.isEmpty(msg.message) ? msg.message.replace('\n', ' ') : "(media/non-text)";
                    if (b.length() > 160) b = b.substring(0, 160) + "...";
                    sb.append("- [dialog=").append(did).append(" msg=").append(msg.id).append("] ").append(b).append("\n");
                    hits++;
                    if (hits >= cap) break;
                }
            } else if (!TextUtils.isEmpty(rpcErr[0]) && hits == 0) {
                return rpcErr[0];
            }
        }
        return hits > 0 ? sb.toString().trim() : "No matching chats or messages found for '" + query + "'.";
    }

    private static String toolSendMessage(Context ctx, int account, long rawDialogId, String username, String text, int replyToMsgId) {
        if (TextUtils.isEmpty(text)) return "ERROR: Missing message text.";
        String[] err = new String[1];
        long dialogId = resolveDialogOrUsername(account, rawDialogId, username, err);
        if (dialogId == 0) return !TextUtils.isEmpty(err[0]) ? err[0] : "ERROR: Provide dialogId or username.";
        if (isProtectedDialog(ctx, dialogId)) return "Blocked by Secret/Login-Code protection in AI Settings.";
        UserConfig uc = UserConfig.getInstance(account);
        if (uc == null || !uc.isClientActivated()) {
            return "ERROR: Active account slot " + account + " is not logged in.";
        }
        TLRPC.InputPeer peer = resolveInputPeerSync(account, dialogId);
        if (peer == null) return "ERROR: Could not resolve peer for dialog " + dialogId;

        TLRPC.TL_messages_sendMessage req = new TLRPC.TL_messages_sendMessage();
        req.peer = peer;
        req.message = text;
        req.random_id = Math.abs(UUID.randomUUID().getMostSignificantBits());
        if (replyToMsgId > 0) {
            TLRPC.TL_inputReplyToMessage rep = new TLRPC.TL_inputReplyToMessage();
            rep.reply_to_msg_id = replyToMsgId;
            req.reply_to = rep;
            req.flags |= 1;
        }
        String[] rpcErr = new String[1];
        TLObject sentRes = sendRpcRawSync(account, req, 15, rpcErr);
        if (sentRes == null) {
            return !TextUtils.isEmpty(rpcErr[0]) ? rpcErr[0] : "ERROR: Failed to send message.";
        }
        if (sentRes instanceof TLRPC.Updates) {
            final TLRPC.Updates ups = (TLRPC.Updates) sentRes;
            MAIN.post(() -> {
                try {
                    MessagesController.getInstance(account).processUpdates(ups, false);
                } catch (Throwable ignore) {}
            });
        }
        return replyToMsgId > 0
                ? ("Sent reply (to #" + replyToMsgId + ") in dialog " + dialogId + ".")
                : ("Sent message to dialog " + dialogId + ".");
    }

    private static String guessMimeTypeForFile(String name) {
        String l = name != null ? name.toLowerCase(Locale.US) : "";
        if (l.endsWith(".png")) return "image/png";
        if (l.endsWith(".jpg") || l.endsWith(".jpeg")) return "image/jpeg";
        if (l.endsWith(".webp")) return "image/webp";
        if (l.endsWith(".gif")) return "image/gif";
        if (l.endsWith(".pdf")) return "application/pdf";
        if (l.endsWith(".zip")) return "application/zip";
        if (l.endsWith(".json")) return "application/json";
        if (l.endsWith(".csv")) return "text/csv";
        if (l.endsWith(".txt") || l.endsWith(".md") || l.endsWith(".log")) return "text/plain";
        if (l.endsWith(".html") || l.endsWith(".htm")) return "text/html";
        if (l.endsWith(".mp3")) return "audio/mpeg";
        if (l.endsWith(".ogg") || l.endsWith(".opus")) return "audio/ogg";
        if (l.endsWith(".mp4")) return "video/mp4";
        return "application/octet-stream";
    }

    private static String toolSendFile(Context ctx, int account, long rawDialogId, String username, String path, String caption, boolean asPhoto) {
        if (TextUtils.isEmpty(path)) return "ERROR: Provide workspace file path.";
        File file;
        try {
            String cleanPath = path.trim();
            if (cleanPath.startsWith("/") || cleanPath.contains("..")) {
                return "ERROR: File path must be relative inside aura_workspace (no leading '/' or '..').";
            }
            file = AuraAiWorkspace.resolveSafe(ctx, cleanPath);
            String canon = file.getCanonicalPath();
            if (!isInsideDirCanon(canon, AuraAiWorkspace.getRoot(ctx))) {
                return "ERROR: Path escapes aura_workspace jail.";
            }
            file = new File(canon);
        } catch (Throwable e) {
            return "ERROR: Invalid workspace path.";
        }
        if (!file.isFile()) return "ERROR: Workspace file not found: " + path;
        if (file.length() <= 0L) return "ERROR: File is empty: " + path;
        if (file.length() > 52_428_800L) return "ERROR: File exceeds 50 MB Telegram tool limit.";

        String[] err = new String[1];
        long dialogId = resolveDialogOrUsername(account, rawDialogId, username, err);
        if (dialogId == 0) return !TextUtils.isEmpty(err[0]) ? err[0] : "ERROR: Provide dialogId or username.";
        if (isProtectedDialog(ctx, dialogId)) return "Blocked by Secret/Login-Code protection in AI Settings.";
        UserConfig uc = UserConfig.getInstance(account);
        if (uc == null || !uc.isClientActivated()) {
            return "ERROR: Active account slot " + account + " is not logged in.";
        }
        TLRPC.InputPeer peer = resolveInputPeerSync(account, dialogId);
        if (peer == null) return "ERROR: Could not resolve peer for dialog " + dialogId;

        final String absPath = file.getAbsolutePath();
        final String mime = guessMimeTypeForFile(file.getName());
        final boolean sendAsPhoto = asPhoto && (mime.startsWith("image/jpeg") || mime.startsWith("image/png") || mime.startsWith("image/webp"));
        final String capText = !TextUtils.isEmpty(caption) ? caption : null;
        final File fRef = file;

        AtomicReference<String> errRef = new AtomicReference<>("");
        boolean completed = runOnMainSync(() -> {
            try {
                AccountInstance ai = AccountInstance.getInstance(account);
                if (sendAsPhoto) {
                    SendMessagesHelper.prepareSendingPhoto(ai, absPath, null, dialogId, null, null, null, capText, null, null, null, 0, null, true, 0, 0, null);
                } else {
                    SendMessagesHelper.prepareSendingDocument(ai, absPath, absPath, null, capText, mime, dialogId, null, null, null, null, null, true, 0, null, null, false);
                }
            } catch (Throwable e) {
                errRef.set(AuraUiHelper.friendlyNetworkError(e, "Upload failed"));
            }
        }, 6L);
        if (!completed) return "Timed out queueing file upload.";
        if (!TextUtils.isEmpty(errRef.get())) return "ERROR sending file: " + errRef.get();
        return "Queued " + (sendAsPhoto ? "photo" : "document") + " '" + fRef.getName() + "' (" + fRef.length() + " bytes) to dialog " + dialogId + ".";
    }

    private static String toolClickButton(Context ctx, int account, long rawDialogId, String username, int msgId, String buttonText, int row, int col, boolean openUrl) {
        String[] err = new String[1];
        long dialogId = resolveDialogOrUsername(account, rawDialogId, username, err);
        if (dialogId == 0) return !TextUtils.isEmpty(err[0]) ? err[0] : "ERROR: Provide dialogId or username.";
        if (isProtectedDialog(ctx, dialogId)) return "Blocked by Secret/Login-Code protection in AI Settings.";
        TLRPC.InputPeer peer = resolveInputPeerSync(account, dialogId);
        if (peer == null) return "ERROR: Could not resolve peer for dialog " + dialogId;

        AtomicReference<TLRPC.Message> foundMsg = new AtomicReference<>();
        CountDownLatch dbLatch = new CountDownLatch(1);
        try {
            MessagesStorage ms = MessagesStorage.getInstance(account);
            ms.getStorageQueue().postRunnable(() -> {
                SQLiteCursor cursor = null;
                try {
                    SQLiteDatabase db = ms.getDatabase();
                    if (db != null) {
                        cursor = msgId > 0
                                ? db.queryFinalized("SELECT data FROM messages_v2 WHERE uid = ? AND mid = ? LIMIT 1", dialogId, msgId)
                                : db.queryFinalized("SELECT data FROM messages_v2 WHERE uid = ? ORDER BY date DESC, mid DESC LIMIT 5", dialogId);
                        while (cursor.next()) {
                            NativeByteBuffer data = cursor.byteBufferValue(0);
                            if (data != null) {
                                try {
                                    TLRPC.Message m = TLRPC.Message.TLdeserialize(data, data.readInt32(false), false);
                                    if (m != null && (msgId > 0 || m.reply_markup != null)) {
                                        foundMsg.set(m);
                                        break;
                                    }
                                } catch (Throwable ignore) {
                                } finally {
                                    data.reuse();
                                }
                            }
                        }
                    }
                } catch (Throwable ignore) {
                } finally {
                    if (cursor != null) cursor.dispose();
                    dbLatch.countDown();
                }
            });
            dbLatch.await(3, TimeUnit.SECONDS);
        } catch (Throwable ignore) {
        }

        if (foundMsg.get() == null) {
            TLRPC.TL_messages_getHistory hist = new TLRPC.TL_messages_getHistory();
            hist.peer = peer;
            hist.offset_id = msgId > 0 ? (msgId + 1) : 0;
            hist.limit = msgId > 0 ? 5 : 10;
            TLObject resp = sendRpcRawSync(account, hist, 12, err);
            if (resp instanceof TLRPC.messages_Messages) {
                TLRPC.messages_Messages mm = (TLRPC.messages_Messages) resp;
                for (TLRPC.Message m : mm.messages) {
                    if (msgId > 0 && m.id == msgId) { foundMsg.set(m); break; }
                    if (msgId <= 0 && m.reply_markup != null) { foundMsg.set(m); break; }
                }
            }
        }
        TLRPC.Message target = foundMsg.get();
        if (target == null) return !TextUtils.isEmpty(err[0]) ? err[0] : "ERROR: Target message not found.";
        if (target.reply_markup == null) return "ERROR: Message #" + target.id + " has no buttons.";

        String matchQ = buttonText != null ? buttonText.trim().toLowerCase(Locale.US) : "";
        if (target.reply_markup instanceof TLRPC.TL_replyInlineMarkup) {
            TLRPC.TL_replyInlineMarkup rm = (TLRPC.TL_replyInlineMarkup) target.reply_markup;
            TL_keyboard.KeyboardInlineButton chosen = null;
            if (!matchQ.isEmpty()) {
                for (TL_keyboard.KeyboardInlineButtonRow rObj : rm.rows) {
                    for (TL_keyboard.KeyboardInlineButton b : rObj.buttons) {
                        if (b.text != null && b.text.trim().toLowerCase(Locale.US).equals(matchQ)) { chosen = b; break; }
                    }
                    if (chosen != null) break;
                }
                if (chosen == null) {
                    for (TL_keyboard.KeyboardInlineButtonRow rObj : rm.rows) {
                        for (TL_keyboard.KeyboardInlineButton b : rObj.buttons) {
                            if (b.text != null && b.text.toLowerCase(Locale.US).contains(matchQ)) { chosen = b; break; }
                        }
                        if (chosen != null) break;
                    }
                }
            } else if (row >= 0 && row < rm.rows.size()) {
                TL_keyboard.KeyboardInlineButtonRow rObj = rm.rows.get(row);
                int c = col >= 0 ? col : 0;
                if (c < rObj.buttons.size()) chosen = rObj.buttons.get(c);
            }
            if (chosen == null) return "ERROR: Matching inline button not found on message #" + target.id + ". Available: " + formatButtonsForMessage(target);
            if (chosen.type instanceof TL_keyboard.TL_inlineButtonTypeCallback) {
                TL_keyboard.TL_inlineButtonTypeCallback cbType = (TL_keyboard.TL_inlineButtonTypeCallback) chosen.type;
                TLRPC.TL_messages_getBotCallbackAnswer req = new TLRPC.TL_messages_getBotCallbackAnswer();
                req.peer = peer;
                req.msg_id = target.id;
                if (cbType.data != null) {
                    req.data = cbType.data;
                    req.flags |= 1;
                }
                String[] rpcErr = new String[1];
                TLObject resp = sendRpcRawSync(account, req, 12, rpcErr);
                if (!TextUtils.isEmpty(rpcErr[0])) return rpcErr[0];
                if (resp instanceof TLRPC.TL_messages_botCallbackAnswer) {
                    TLRPC.TL_messages_botCallbackAnswer ans = (TLRPC.TL_messages_botCallbackAnswer) resp;
                    StringBuilder out = new StringBuilder("Clicked \"" + chosen.text + "\" (#" + target.id + ")");
                    if (!TextUtils.isEmpty(ans.message)) out.append("\n- message: ").append(ans.message);
                    if (ans.alert) out.append(" [ALERT]");
                    if (!TextUtils.isEmpty(ans.url)) {
                        out.append("\n- url: ").append(ans.url);
                        if (openUrl) toolOpenWebApp(ctx, ans.url);
                    }
                    return out.toString();
                }
                return "Clicked callback button \"" + chosen.text + "\".";
            } else if (chosen.type instanceof TL_keyboard.TL_inlineButtonTypeWebView) {
                String u = ((TL_keyboard.TL_inlineButtonTypeWebView) chosen.type).url;
                toolOpenWebApp(ctx, u);
                return "Opened WebView button \"" + chosen.text + "\" -> " + u;
            } else if (chosen.type instanceof TL_keyboard.TL_inlineButtonTypeUrl) {
                String u = ((TL_keyboard.TL_inlineButtonTypeUrl) chosen.type).url;
                if (openUrl) toolOpenWebApp(ctx, u);
                return "URL button \"" + chosen.text + "\" -> " + u;
            } else if (chosen.type instanceof TL_keyboard.TL_inlineButtonTypeUrlAuth) {
                String u = ((TL_keyboard.TL_inlineButtonTypeUrlAuth) chosen.type).url;
                if (openUrl) toolOpenWebApp(ctx, u);
                return "URL Auth button \"" + chosen.text + "\" -> " + u;
            } else if (chosen.type instanceof TL_keyboard.TL_inlineButtonTypeCopy) {
                return "Copy button \"" + chosen.text + "\": " + ((TL_keyboard.TL_inlineButtonTypeCopy) chosen.type).copy_text;
            }
            return "Unsupported inline button type for \"" + chosen.text + "\".";
        } else if (target.reply_markup instanceof TLRPC.TL_replyKeyboardMarkup) {
            TLRPC.TL_replyKeyboardMarkup km = (TLRPC.TL_replyKeyboardMarkup) target.reply_markup;
            TL_keyboard.KeyboardButton chosen = null;
            if (!matchQ.isEmpty()) {
                for (TL_keyboard.KeyboardButtonRow rObj : km.rows) {
                    for (TL_keyboard.KeyboardButton b : rObj.buttons) {
                        if (b.text != null && b.text.trim().toLowerCase(Locale.US).equals(matchQ)) { chosen = b; break; }
                    }
                    if (chosen != null) break;
                }
                if (chosen == null) {
                    for (TL_keyboard.KeyboardButtonRow rObj : km.rows) {
                        for (TL_keyboard.KeyboardButton b : rObj.buttons) {
                            if (b.text != null && b.text.toLowerCase(Locale.US).contains(matchQ)) { chosen = b; break; }
                        }
                        if (chosen != null) break;
                    }
                }
            } else if (row >= 0 && row < km.rows.size()) {
                int targetCol = Math.max(0, col);
                if (targetCol < km.rows.get(row).buttons.size()) {
                    chosen = km.rows.get(row).buttons.get(targetCol);
                }
            }
            if (chosen == null) return "ERROR: Matching reply button not found.";
            if (chosen.type instanceof TL_keyboard.TL_buttonTypeSimpleWebView) {
                String u = ((TL_keyboard.TL_buttonTypeSimpleWebView) chosen.type).url;
                toolOpenWebApp(ctx, u);
                return "Opened keyboard WebView \"" + chosen.text + "\" -> " + u;
            }
            return toolSendMessage(ctx, account, dialogId, "", chosen.text, 0);
        }
        return "ERROR: Unsupported reply markup type.";
    }

    private static String toolEditMessage(Context ctx, int account, long rawDialogId, String username, int msgId, String text) {
        String[] err = new String[1];
        long dialogId = resolveDialogOrUsername(account, rawDialogId, username, err);
        if (dialogId == 0 || msgId <= 0 || TextUtils.isEmpty(text)) return "ERROR: Missing dialogId/username, messageId, or text.";
        if (isProtectedDialog(ctx, dialogId)) return "Blocked by Secret/Login-Code protection in AI Settings.";
        TLRPC.InputPeer peer = resolveInputPeerSync(account, dialogId);
        if (peer == null) return "ERROR: Could not resolve peer for dialog " + dialogId;
        TLRPC.TL_messages_editMessage req = new TLRPC.TL_messages_editMessage();
        req.peer = peer;
        req.id = msgId;
        req.message = text;
        req.flags |= 2048;
        return sendRpcSync(account, req, "Edited message #" + msgId + " in dialog " + dialogId + ".");
    }

    private static String toolDeleteMessage(Context ctx, int account, long rawDialogId, String username, int msgId, boolean forEveryone) {
        String[] err = new String[1];
        long dialogId = resolveDialogOrUsername(account, rawDialogId, username, err);
        if (dialogId == 0 || msgId <= 0) return "ERROR: Missing dialogId/username or messageId.";
        if (isProtectedDialog(ctx, dialogId)) return "Blocked by Secret/Login-Code protection in AI Settings.";
        TLRPC.InputPeer peer = resolveInputPeerSync(account, dialogId);
        if (peer == null) return "ERROR: Could not resolve peer for dialog " + dialogId;
        MessagesController mc = MessagesController.getInstance(account);
        if (dialogId < 0) {
            TLRPC.Chat chat = mc.getChat(-dialogId);
            if (chat == null) return "ERROR: Could not resolve chat/channel for dialog " + dialogId;
            if (ChatObject.isChannel(chat)) {
                TLRPC.TL_channels_deleteMessages req = new TLRPC.TL_channels_deleteMessages();
                req.channel = mc.getInputChannel(-dialogId);
                req.id.add(msgId);
                return sendRpcSync(account, req, "Deleted channel/group message #" + msgId + " in dialog " + dialogId + ".");
            }
        }
        TLRPC.TL_messages_deleteMessages req = new TLRPC.TL_messages_deleteMessages();
        req.revoke = forEveryone;
        req.id.add(msgId);
        return sendRpcSync(account, req, "Deleted message #" + msgId + " in dialog " + dialogId + ".");
    }

    private static String toolForwardMessage(Context ctx, int account, long rawFrom, long rawTo, int msgId, boolean noQuote) {
        long fromDialogId = normalizeDialogId(rawFrom);
        long toDialogId = normalizeDialogId(rawTo);
        if (fromDialogId == 0 || toDialogId == 0 || msgId <= 0) return "ERROR: Missing fromDialogId, toDialogId, or messageId.";
        if (isProtectedDialog(ctx, fromDialogId) || isProtectedDialog(ctx, toDialogId)) {
            return "Blocked by Secret/Login-Code protection in AI Settings.";
        }
        TLRPC.InputPeer fromPeer = resolveInputPeerSync(account, fromDialogId);
        TLRPC.InputPeer toPeer = resolveInputPeerSync(account, toDialogId);
        if (fromPeer == null || toPeer == null) return "ERROR: Could not resolve source or target peer.";
        TLRPC.TL_messages_forwardMessages req = new TLRPC.TL_messages_forwardMessages();
        req.from_peer = fromPeer;
        req.to_peer = toPeer;
        req.id.add(msgId);
        req.random_id.add(Math.abs(UUID.randomUUID().getMostSignificantBits()));
        req.drop_author = noQuote || AuraConfig.forwardNoQuote;
        return sendRpcSync(account, req, "Forwarded message #" + msgId + " from " + fromDialogId + " to " + toDialogId + (req.drop_author ? " (no-quote)." : "."));
    }

    private static String toolPinMessage(Context ctx, int account, long rawDialogId, String username, int msgId, boolean unpin, boolean silent) {
        String[] err = new String[1];
        long dialogId = resolveDialogOrUsername(account, rawDialogId, username, err);
        if (dialogId == 0 || msgId <= 0) return "ERROR: Missing dialogId/username or messageId.";
        if (isProtectedDialog(ctx, dialogId)) return "Blocked by Secret/Login-Code protection in AI Settings.";
        TLRPC.InputPeer peer = resolveInputPeerSync(account, dialogId);
        if (peer == null) return "ERROR: Could not resolve peer for dialog " + dialogId;
        TLRPC.TL_messages_updatePinnedMessage req = new TLRPC.TL_messages_updatePinnedMessage();
        req.peer = peer;
        req.id = msgId;
        req.unpin = unpin;
        req.silent = silent;
        return sendRpcSync(account, req, (unpin ? "Unpinned" : "Pinned") + " message #" + msgId + " in dialog " + dialogId + ".");
    }

    private static String toolReactMessage(Context ctx, int account, long rawDialogId, String username, int msgId, String emoticon) {
        String[] err = new String[1];
        long dialogId = resolveDialogOrUsername(account, rawDialogId, username, err);
        if (dialogId == 0 || msgId <= 0 || TextUtils.isEmpty(emoticon)) return "ERROR: Missing dialogId/username, messageId, or emoticon.";
        if (isProtectedDialog(ctx, dialogId)) return "Blocked by Secret/Login-Code protection in AI Settings.";
        TLRPC.InputPeer peer = resolveInputPeerSync(account, dialogId);
        if (peer == null) return "ERROR: Could not resolve peer for dialog " + dialogId;
        TLRPC.TL_messages_sendReaction req = new TLRPC.TL_messages_sendReaction();
        req.peer = peer;
        req.msg_id = msgId;
        req.flags |= 1;
        TLRPC.TL_reactionEmoji emoji = new TLRPC.TL_reactionEmoji();
        emoji.emoticon = emoticon.trim();
        req.reaction.add(emoji);
        return sendRpcSync(account, req, "Sent reaction " + emoji.emoticon + " on message #" + msgId + ".");
    }

    private static String toolJoinChat(int account, String target) {
        if (TextUtils.isEmpty(target)) return "ERROR: Provide @username or t.me/+inviteLink.";
        String s = target.trim();
        String inviteHash = "";
        int plusIdx = s.indexOf("t.me/+");
        int jcIdx = s.indexOf("joinchat/");
        if (plusIdx >= 0) {
            inviteHash = s.substring(plusIdx + 6);
        } else if (jcIdx >= 0) {
            inviteHash = s.substring(jcIdx + 9);
        } else if (s.startsWith("+") && !s.contains(" ")) {
            inviteHash = s.substring(1);
        }
        if (!inviteHash.isEmpty()) {
            int hash = inviteHash.indexOf('#');
            if (hash >= 0) inviteHash = inviteHash.substring(0, hash);
            int q = inviteHash.indexOf('?');
            if (q >= 0) inviteHash = inviteHash.substring(0, q);
            inviteHash = inviteHash.replaceAll("/+$", "").trim();
            if (inviteHash.isEmpty()) return "ERROR: Invalid invite link.";
            TLRPC.TL_messages_importChatInvite req = new TLRPC.TL_messages_importChatInvite();
            req.hash = inviteHash;
            return sendRpcSync(account, req, "Joined invite chat/group (" + req.hash + ").");
        }
        String[] err = new String[1];
        TLRPC.TL_contacts_resolvedPeer rp = resolveUsernameRpc(account, s, err);
        if (rp == null) return !TextUtils.isEmpty(err[0]) ? err[0] : "ERROR: Target not found.";
        if (rp.chats == null || rp.chats.isEmpty()) {
            return "ERROR: @" + cleanUsernameInput(s) + " is a user/bot, not a joinable channel or group.";
        }
        TLRPC.Chat chat = rp.chats.get(0);
        TLRPC.TL_channels_joinChannel req = new TLRPC.TL_channels_joinChannel();
        req.channel = MessagesController.getInstance(account).getInputChannel(chat.id);
        return sendRpcSync(account, req, "Joined " + (chat.title != null ? chat.title : ("@" + cleanUsernameInput(s))) + " [id=" + (-chat.id) + "].");
    }

    private static String toolLeaveChat(Context ctx, int account, long rawDialogId, String username) {
        String[] err = new String[1];
        long dialogId = resolveDialogOrUsername(account, rawDialogId, username, err);
        if (dialogId == 0) return !TextUtils.isEmpty(err[0]) ? err[0] : "ERROR: Provide dialogId or username.";
        if (dialogId > 0) return "ERROR: Dialog " + dialogId + " is a private user chat, not a group or channel.";
        TLRPC.InputPeer peer = resolveInputPeerSync(account, dialogId);
        if (peer == null) return "ERROR: Could not resolve peer for dialog " + dialogId;
        MessagesController mc = MessagesController.getInstance(account);
        TLRPC.Chat chat = mc.getChat(-dialogId);
        if (chat == null) return "ERROR: Could not resolve group or channel for dialog " + dialogId;
        if (ChatObject.isChannel(chat)) {
            TLRPC.TL_channels_leaveChannel req = new TLRPC.TL_channels_leaveChannel();
            req.channel = mc.getInputChannel(-dialogId);
            return sendRpcSync(account, req, "Left channel/supergroup " + dialogId + ".");
        }
        TLRPC.TL_messages_deleteChatUser req = new TLRPC.TL_messages_deleteChatUser();
        req.chat_id = -dialogId;
        req.user_id = new TLRPC.TL_inputUserSelf();
        return sendRpcSync(account, req, "Left group " + dialogId + ".");
    }

    private static String toolMuteChat(Context ctx, int account, long rawDialogId, String username, boolean mute, int muteSeconds) {
        String[] err = new String[1];
        long dialogId = resolveDialogOrUsername(account, rawDialogId, username, err);
        if (dialogId == 0) return !TextUtils.isEmpty(err[0]) ? err[0] : "ERROR: Provide dialogId or username.";
        TLRPC.InputPeer peer = resolveInputPeerSync(account, dialogId);
        if (peer == null) return "ERROR: Could not resolve peer for dialog " + dialogId;
        TL_account.updateNotifySettings req = new TL_account.updateNotifySettings();
        TLRPC.TL_inputNotifyPeer notifyPeer = new TLRPC.TL_inputNotifyPeer();
        notifyPeer.peer = peer;
        req.peer = notifyPeer;
        req.settings = new TLRPC.TL_inputPeerNotifySettings();
        req.settings.flags |= 4;
        if (!mute) {
            req.settings.mute_until = 0;
        } else if (muteSeconds > 0) {
            req.settings.mute_until = (int) (System.currentTimeMillis() / 1000L) + muteSeconds;
        } else {
            req.settings.mute_until = Integer.MAX_VALUE;
        }
        return sendRpcSync(account, req, (mute ? "Muted" : "Unmuted") + " notifications for dialog " + dialogId + ".");
    }

    private static String toolArchiveChat(Context ctx, int account, long rawDialogId, String username, boolean archive) {
        String[] err = new String[1];
        long dialogId = resolveDialogOrUsername(account, rawDialogId, username, err);
        if (dialogId == 0) return !TextUtils.isEmpty(err[0]) ? err[0] : "ERROR: Provide dialogId or username.";
        TLRPC.InputPeer peer = resolveInputPeerSync(account, dialogId);
        if (peer == null) return "ERROR: Could not resolve peer for dialog " + dialogId;
        TLRPC.TL_folders_editPeerFolders req = new TLRPC.TL_folders_editPeerFolders();
        TLRPC.TL_inputFolderPeer fp = new TLRPC.TL_inputFolderPeer();
        fp.peer = peer;
        fp.folder_id = archive ? 1 : 0;
        req.folder_peers.add(fp);
        return sendRpcSync(account, req, (archive ? "Archived" : "Unarchived") + " dialog " + dialogId + ".");
    }

    private static String toolMarkChatRead(Context ctx, int account, long rawDialogId, String username, int maxId, boolean force) {
        AuraConfig.ensureLoaded();
        if (AuraConfig.ghostReadMode && !force) {
            return "Blocked: Ghost Read Mode is enabled in Privacy & Performance. Pass force=true to override.";
        }
        String[] err = new String[1];
        long dialogId = resolveDialogOrUsername(account, rawDialogId, username, err);
        if (dialogId == 0) return !TextUtils.isEmpty(err[0]) ? err[0] : "ERROR: Provide dialogId or username.";
        if (isProtectedDialog(ctx, dialogId)) return "Blocked by Secret/Login-Code protection in AI Settings.";
        TLRPC.InputPeer peer = resolveInputPeerSync(account, dialogId);
        if (peer == null) return "ERROR: Could not resolve peer for dialog " + dialogId;

        MessagesController mc = MessagesController.getInstance(account);
        int readUpTo = maxId;
        if (readUpTo <= 0) {
            MessageObject last = firstMessage(mc, dialogId);
            if (last != null) readUpTo = last.getId();
        }
        String rpcOut;
        if (dialogId < 0 && mc.getChat(-dialogId) != null && ChatObject.isChannel(mc.getChat(-dialogId))) {
            TLRPC.TL_channels_readHistory req = new TLRPC.TL_channels_readHistory();
            req.channel = mc.getInputChannel(-dialogId);
            req.max_id = Math.max(0, readUpTo);
            rpcOut = sendRpcSync(account, req, "Marked dialog " + dialogId + " read.");
        } else {
            TLRPC.TL_messages_readHistory req = new TLRPC.TL_messages_readHistory();
            req.peer = peer;
            req.max_id = Math.max(0, readUpTo);
            rpcOut = sendRpcSync(account, req, "Marked dialog " + dialogId + " read.");
        }
        final int topId = Math.max(0, readUpTo);
        runOnMainSync(() -> {
            AuraConfig.bypassGhostReadOnce = true;
            try {
                mc.markDialogAsRead(dialogId, topId, topId, 0, false, 0, 0, true, 0);
            } catch (Throwable ignore) {
            } finally {
                AuraConfig.bypassGhostReadOnce = false;
            }
        }, 2L);
        return rpcOut;
    }

    private static String toolAuraNavigate(Context ctx, int account, String screen, long rawDialogId, String username, String path) {
        if (TextUtils.isEmpty(screen)) return "ERROR: Provide screen name.";
        String target = screen.trim().toLowerCase(Locale.US);
        long resolvedChatId = 0;
        if ("chat".equals(target)) {
            String[] err = new String[1];
            resolvedChatId = resolveDialogOrUsername(account, rawDialogId, username, err);
            if (resolvedChatId == 0) return !TextUtils.isEmpty(err[0]) ? err[0] : "ERROR: Provide dialogId or username for screen=chat.";
        }
        final long chatDid = resolvedChatId;
        String preCheckedBrowserUrl = "";
        if ("browser".equals(target) || "cloud_browser".equals(target)) {
            String rawU = path != null ? path.trim() : "";
            String u = TextUtils.isEmpty(rawU) ? "" : AuraCloudBrowserEngine.normalizeUrl(rawU);
            if (!TextUtils.isEmpty(u)) {
                android.net.Uri parsedNav = null;
                try { parsedNav = android.net.Uri.parse(u); } catch (Throwable ignore) {}
                if (!AuraCloudBrowserEngine.isSafePublicUrlResolved(u) || (parsedNav != null && parsedNav.getPort() == 8765)) {
                    return "ERROR: Blocked unsafe or private browser URL: " + rawU;
                }
            }
            preCheckedBrowserUrl = u;
        }
        final String checkedBrowserUrl = preCheckedBrowserUrl;
        AtomicReference<String> resRef = new AtomicReference<>("Timed out navigating UI.");
        runOnMainSync(() -> {
            try {
                LaunchActivity act = LaunchActivity.instance;
                if (act == null || act.isFinishing()) {
                    resRef.set("ERROR: App UI is not attached. Open AuraGram in foreground first.");
                    return;
                }
                INavigationLayout nav = act.getActionBarLayout();
                switch (target) {
                    case "back":
                        if (nav != null && nav.getFragmentStack().size() > 1) {
                            nav.closeLastFragment(true, false);
                            resRef.set("Navigated back to previous screen.");
                        } else {
                            resRef.set("Already at root screen.");
                        }
                        break;
                    case "chats":
                    case "ai":
                    case "ai_chat":
                    case "contacts":
                    case "settings":
                    case "profile": {
                        boolean isAiTarget = "ai".equals(target) || "ai_chat".equals(target);
                        if (isAiTarget && !AuraConfig.showAiBottomTab) {
                            act.presentFragment(new AuraAiChatFragment());
                            resRef.set("Opened Aura AI screen.");
                            break;
                        }
                        if (nav != null) {
                            List<BaseFragment> st = new ArrayList<>(nav.getFragmentStack());
                            int rootMta = -1;
                            for (int i = st.size() - 1; i >= 0; i--) {
                                if (st.get(i) instanceof MainTabsActivity) { rootMta = i; break; }
                            }
                            if (rootMta >= 0) {
                                for (int j = st.size() - 2; j > rootMta; j--) {
                                    nav.removeFragmentFromStack(st.get(j), true);
                                }
                                if (st.size() - 1 > rootMta) {
                                    nav.closeLastFragment(false, true);
                                }
                            }
                        }
                        BaseFragment last = nav != null ? nav.getLastFragment() : null;
                        if (!(last instanceof MainTabsActivity)) {
                            if (nav != null && UserConfig.getInstance(account).isClientActivated()) {
                                nav.removeAllFragments();
                                MainTabsActivity newMta = new MainTabsActivity();
                                newMta.prepareDialogsActivity(new Bundle());
                                nav.addFragmentToStack(newMta, INavigationLayout.FORCE_ATTACH_VIEW_AS_FIRST);
                                nav.rebuildFragments(INavigationLayout.REBUILD_FLAG_REBUILD_LAST);
                                last = nav.getLastFragment();
                            }
                            if (!(last instanceof MainTabsActivity)) {
                                if (isAiTarget) {
                                    act.presentFragment(new AuraAiChatFragment());
                                    resRef.set("Opened Aura AI Chat.");
                                    break;
                                }
                                resRef.set("ERROR: Root MainTabsActivity is not active (login screen?).");
                                break;
                            }
                        }
                        MainTabsActivity mta = (MainTabsActivity) last;
                        int pos = 0;
                        if ("chats".equals(target)) {
                            try {
                                Method pm = MainTabsActivity.class.getDeclaredMethod("positionChats");
                                pm.setAccessible(true);
                                pos = (Integer) pm.invoke(mta);
                            } catch (Throwable ignore) { pos = 0; }
                        } else if (isAiTarget || "contacts".equals(target)) {
                            try {
                                Method pm = MainTabsActivity.class.getDeclaredMethod("positionNewsOrContacts");
                                pm.setAccessible(true);
                                pos = (Integer) pm.invoke(mta);
                            } catch (Throwable ignore) { pos = 1; }
                        } else if ("settings".equals(target)) {
                            pos = 2;
                        } else {
                            pos = 3;
                        }
                        mta.selectTab(pos, false);
                        Field vpField = ViewPagerActivity.class.getDeclaredField("viewPager");
                        vpField.setAccessible(true);
                        ViewPagerFixed vp = (ViewPagerFixed) vpField.get(mta);
                        if (vp != null) vp.setPosition(pos);
                        resRef.set("Switched main tab to '" + target + "' (pos=" + pos + ").");
                        break;
                    }
                    case "chat": {
                        Bundle b = new Bundle();
                        if (chatDid > 0) b.putLong("user_id", chatDid);
                        else b.putLong("chat_id", -chatDid);
                        act.presentFragment(new ChatActivity(b));
                        resRef.set("Opened chat dialog " + chatDid + ".");
                        break;
                    }
                    case "vault":
                        act.presentFragment(new AuraAccountVaultActivity());
                        resRef.set("Opened Account Vault.");
                        break;
                    case "aura_settings":
                        act.presentFragment(new AuraSettingsActivity());
                        resRef.set("Opened AuraGram Settings.");
                        break;
                    case "ai_settings":
                        act.presentFragment(new AuraAiSettingsActivity());
                        resRef.set("Opened Aura AI Settings.");
                        break;
                    case "ai_keys":
                        act.presentFragment(new AuraAiKeysActivity());
                        resRef.set("Opened Providers & API Keys.");
                        break;
                    case "ai_store":
                        act.presentFragment(new AuraAiStoreActivity());
                        resRef.set("Opened Unified Aura Store.");
                        break;
                    case "mini_apps":
                        act.presentFragment(new AuraMiniAppsActivity());
                        resRef.set("Opened Mini App Hub.");
                        break;
                    case "cloud":
                        act.presentFragment(new AuraCloudActivity());
                        resRef.set("Opened AuraGram Cloud.");
                        break;
                    case "cache":
                        act.presentFragment(new AuraCacheManagerActivity());
                        resRef.set("Opened Cache & Auto-Clean.");
                        break;
                    case "privacy":
                        act.presentFragment(new AuraPrivacyPerfActivity());
                        resRef.set("Opened Privacy & Performance.");
                        break;
                    case "general":
                        act.presentFragment(new AuraGeneralSettingsActivity());
                        resRef.set("Opened General & Nagram Tweaks.");
                        break;
                    case "remote_control":
                        act.presentFragment(new AuraRemoteControlActivity());
                        resRef.set("Opened Remote AI Control.");
                        break;
                    case "diagnostics":
                        act.presentFragment(new AuraSystemDiagnosticsActivity());
                        resRef.set("Opened System Diagnostics.");
                        break;
                    case "workspace":
                        act.presentFragment(new AuraWorkspaceBrowserActivity(path != null ? path : ""));
                        resRef.set("Opened Workspace File Browser.");
                        break;
                    case "preview": {
                        String p = !TextUtils.isEmpty(path) ? path : "projects/general/index.html";
                        File pf = AuraAiWorkspace.resolveSafe(ctx, p);
                        if (pf.isDirectory()) pf = new File(pf, "index.html");
                        if (!pf.exists() || !pf.isFile()) {
                            resRef.set("ERROR: Preview file not found: " + p);
                            break;
                        }
                        act.presentFragment(new AuraPreviewActivity(p));
                        resRef.set("Opened Live Preview for " + p + ".");
                        break;
                    }
                    case "browser": {
                        act.presentFragment(new AuraBrowserActivity(checkedBrowserUrl, true));
                        resRef.set("Opened Browser" + (TextUtils.isEmpty(checkedBrowserUrl) ? "." : " at " + checkedBrowserUrl + "."));
                        break;
                    }
                    case "voice_talk": {
                        Bundle vb = new Bundle();
                        vb.putBoolean("hasMainTabs", false);
                        vb.putBoolean("startVoiceTalk", true);
                        act.presentFragment(new AuraAiChatFragment(vb));
                        resRef.set("Opened Aura AI Voice Talk Mode.");
                        break;
                    }
                    case "workflows":
                        act.presentFragment(new AuraAiSettingsActivity("workflows"));
                        resRef.set("Opened AI Workflows.");
                        break;
                    case "triggers":
                        act.presentFragment(new AuraAiSettingsActivity("triggers"));
                        resRef.set("Opened Message Triggers.");
                        break;
                    case "loops":
                        act.presentFragment(new AuraAiSettingsActivity("loops"));
                        resRef.set("Opened Scheduled Automations (/loop).");
                        break;
                    case "cloud_crons":
                        act.presentFragment(new AuraAiSettingsActivity("cloud_crons"));
                        resRef.set("Opened 24/7 Cloud Automations.");
                        break;
                    case "published_sites":
                        act.presentFragment(new AuraAiSettingsActivity("published_sites"));
                        resRef.set("Opened Published Sites.");
                        break;
                    case "cloud_browser": {
                        AuraCloudBrowserEngine.openOrReuseBrowserOnMain(ctx, act, checkedBrowserUrl, true);
                        resRef.set("Opened Cloud Browser" + (TextUtils.isEmpty(checkedBrowserUrl) ? "." : " at " + checkedBrowserUrl + "."));
                        break;
                    }
                    case "terminal": {
                        String tid = path != null ? path : "";
                        act.presentFragment(new AuraTerminalActivity(tid));
                        resRef.set("Opened Live Terminal.");
                        break;
                    }
                    case "vps":
                    case "nodes":
                    case "compute_nodes":
                        act.presentFragment(new AuraVpsManagerActivity());
                        resRef.set("Opened VPS & Cloud Nodes.");
                        break;
                    case "phone_control":
                        act.presentFragment(new AuraPhoneControlActivity());
                        resRef.set("Opened Android Phone Control.");
                        break;
                    case "wallet":
                        Browser.openUrl(act, "https://t.me/wallet?startapp");
                        resRef.set("Opened Telegram Wallet (@wallet).");
                        break;
                    case "stars":
                        if (!UserConfig.getInstance(account).isClientActivated()) {
                            resRef.set("ERROR: Sign in to Telegram first.");
                            break;
                        }
                        act.presentFragment(new org.telegram.ui.Stars.StarsIntroActivity());
                        resRef.set("Opened Telegram Stars.");
                        break;
                    case "passkeys":
                        if (!UserConfig.getInstance(account).isClientActivated()) {
                            resRef.set("ERROR: Sign in to Telegram first.");
                            break;
                        }
                        if (Build.VERSION.SDK_INT < 28) {
                            resRef.set("ERROR: Passkeys require Android 9+ (API 28).");
                            break;
                        }
                        ConnectionsManager.getInstance(account).sendRequestTyped(
                                new TL_account.getPasskeys(),
                                org.telegram.messenger.AndroidUtilities::runOnUIThread,
                                (res, err) -> {
                                    if (LaunchActivity.instance == null || LaunchActivity.instance.isFinishing()) return;
                                    if (res != null && res.passkeys != null && !res.passkeys.isEmpty()) {
                                        LaunchActivity.instance.presentFragment(new org.telegram.ui.PasskeysActivity(res.passkeys));
                                    } else {
                                        org.telegram.ui.PasskeysActivity.showLearnSheet(LaunchActivity.instance, account, null, true);
                                    }
                                });
                        resRef.set("Opened Passkeys.");
                        break;
                    default:
                        resRef.set("ERROR: Unknown screen '" + target + "'. Use chats, ai, ai_chat, settings, profile, chat, vault, aura_settings, ai_settings, ai_keys, ai_store, mini_apps, cloud, cache, privacy, general, remote_control, diagnostics, workspace, preview, browser, cloud_browser, voice_talk, workflows, triggers, loops, cloud_crons, published_sites, terminal, vps, nodes, compute_nodes, phone_control, wallet, passkeys, stars, or back.");
                        break;
                }
            } catch (Throwable e) {
                resRef.set("ERROR navigating to '" + target + "': " + AuraUiHelper.friendlyNetworkError(e, "Navigation failed"));
            }
        }, 4L);
        return resRef.get();
    }

    private static String toolAuraUiState(Context ctx, int account) {
        AtomicReference<String> resRef = new AtomicReference<>("Timed out reading UI state.");
        runOnMainSync(() -> {
            try {
                LaunchActivity act = LaunchActivity.instance;
                StringBuilder sb = new StringBuilder();
                UserConfig uc = UserConfig.getInstance(account);
                TLRPC.User me = uc != null ? uc.getCurrentUser() : null;
                sb.append("Active Slot: ").append(account)
                        .append(me != null ? (" · User " + me.id + (!TextUtils.isEmpty(me.username) ? (" (@" + me.username + ")") : "")) : " · Signed Out")
                        .append("\n");
                if (act == null || act.isFinishing()) {
                    sb.append("Foreground Activity: (detached / background)\n");
                } else {
                    sb.append("Foreground Activity: LaunchActivity\n");
                    INavigationLayout nav = act.getActionBarLayout();
                    if (nav != null) {
                        List<BaseFragment> stack = nav.getFragmentStack();
                        sb.append("Fragment Stack (").append(stack.size()).append("): ");
                        for (int i = 0; i < stack.size(); i++) {
                            if (i > 0) sb.append(" -> ");
                            sb.append(stack.get(i).getClass().getSimpleName());
                        }
                        sb.append("\n");
                        BaseFragment last = nav.getLastFragment();
                        sb.append("Top Fragment: ").append(last != null ? last.getClass().getSimpleName() : "(none)").append("\n");
                        if (last instanceof MainTabsActivity) {
                            BaseFragment vis = ((MainTabsActivity) last).getCurrentVisibleFragment();
                            sb.append("Visible Tab Fragment: ").append(vis != null ? vis.getClass().getSimpleName() : "(none)").append("\n");
                        }
                    }
                }
                int wvCount = AuraWebAppHelper.snapshotOpenWebViews().size();
                String lastUrl = AuraWebAppHelper.getLastCapturedUrl();
                sb.append("Open Mini App WebViews: ").append(wvCount);
                if (!TextUtils.isEmpty(lastUrl)) sb.append("\nLast WebApp URL: ").append(lastUrl);
                sb.append("\nBackground Keep-Alive Service: ").append(AuraBackgroundService.isServiceRunning() ? "RUNNING" : "IDLE");
                sb.append("\nRemote Control: ").append(AuraRemoteControl.isRunning() ? "RUNNING" : "STOPPED");
                AuraCloudBrowserEngine.SessionState bst = AuraCloudBrowserEngine.getState();
                sb.append("\nCloud Browser: ").append(bst.active ? ("ACTIVE (" + bst.statusText + " · " + bst.currentUrl + ")") : "IDLE");
                AuraVpsManager.TerminalSnapshot ts = AuraVpsManager.getTerminalSnapshot();
                sb.append("\nLive Terminal: ").append(ts.targetLabel).append(ts.running ? " (RUNNING)" : " (idle)");
                sb.append("\nCloud Compute Nodes: ").append(AuraComputeNodeManager.getCachedSummary());
                sb.append("\nAndroid Phone Agent: ").append(AuraAccessibilityService.getStatusSummary(ctx))
                        .append(" · activeApp=").append(AuraAccessibilityService.getActivePackageName());
                resRef.set(sb.toString().trim());
            } catch (Throwable e) {
                resRef.set("ERROR inspecting UI state: " + AuraUiHelper.friendlyNetworkError(e, "Unable to inspect UI state"));
            }
        }, 3L);
        return resRef.get();
    }

    private static String toolRoutineRun(Context ctx, String accountId, String targetUrl, boolean resetToday) {
        Context app = ctx.getApplicationContext();
        String accId = !TextUtils.isEmpty(accountId) ? accountId.trim() : resolveActiveAccountId(app);
        if (TextUtils.isEmpty(accId)) return "ERROR: No active Vault account found for routine.";
        if (resetToday) AuraWebAppHelper.resetRoutineTodayForAccount(app, accId);
        List<AuraWebAppHelper.RoutineBot> bots = AuraWebAppHelper.loadRoutineBots(app);
        if (bots.isEmpty()) return "Daily Bot Routine is empty. Add bots with aura_routine_manage first.";
        AuraWebAppHelper.RoutineBot chosen = null;
        for (AuraWebAppHelper.RoutineBot rb : bots) {
            if (!TextUtils.isEmpty(targetUrl)) {
                if (rb.url.equalsIgnoreCase(targetUrl.trim()) || rb.title.equalsIgnoreCase(targetUrl.trim())) {
                    chosen = rb;
                    break;
                }
            } else if (!AuraWebAppHelper.isRoutineBotDoneToday(app, accId, rb.url)) {
                chosen = rb;
                break;
            }
        }
        if (chosen == null) {
            return !TextUtils.isEmpty(targetUrl)
                    ? ("ERROR: Routine bot not found: " + targetUrl)
                    : "All " + bots.size() + " Daily Routine bots are already done today for account " + accId + ".";
        }
        String openRes = toolOpenWebApp(app, chosen.url);
        if (openRes.startsWith("ERROR:")) return openRes;
        AuraWebAppHelper.setRoutineBotDoneToday(app, accId, chosen.url, true);
        int doneCount = AuraWebAppHelper.countRoutineDoneToday(app, accId);
        return "Opened Routine Bot '" + chosen.title + "' (" + chosen.url + ") and marked DONE today (" + doneCount + "/" + bots.size() + ").";
    }

    private static String toolCloudSync(Context ctx, boolean isRestore) {
        if (!AuraFirebaseCloud.isSignedIn(ctx)) {
            return "Not signed in to AuraGram Cloud. Sign in with Email or Google in AuraGram Cloud first.";
        }
        AtomicReference<String> resRef = new AtomicReference<>("Timed out waiting for Firebase Cloud (20s).");
        CountDownLatch latch = new CountDownLatch(1);
        AuraFirebaseCloud.CloudCallback cb = (ok, msg) -> {
            resRef.set((ok ? "OK: " : "ERROR: ") + msg);
            latch.countDown();
        };
        if (isRestore) {
            AuraFirebaseCloud.restoreAllFromCloud(ctx, cb);
        } else {
            AuraFirebaseCloud.syncAllToCloud(ctx, cb);
        }
        try {
            latch.await(20, TimeUnit.SECONDS);
        } catch (InterruptedException ignore) {
            Thread.currentThread().interrupt();
        }
        return resRef.get();
    }

    private static volatile long lastLoopSweepMs = 0L;

    public static void runDueLoopsIfNeeded(Context ctx) {
        if (ctx == null) return;
        long now = System.currentTimeMillis();
        if (now - lastLoopSweepMs < 60_000L) return;
        lastLoopSweepMs = now;
        Context app = ctx.getApplicationContext();
        LOOP_EXEC.execute(() -> {
            try {
                runDueLoopsSync(app, null);
            } catch (Throwable ignore) {
            }
        });
    }

    /**
     * Headless multi-step tool-enabled automation runner used by scheduled /loop tasks.
     * Forces tool-enabled Auto execution, bypasses Team multi-agent chatter, and isolates workspace if specified.
     */
    private static final ThreadLocal<Integer> HEADLESS_DEPTH = new ThreadLocal<Integer>() {
        @Override
        protected Integer initialValue() {
            return 0;
        }
    };

    public static String runHeadlessAutomationSync(Context ctx, String prompt, String workspace, AtomicBoolean cancelled) {
        return runHeadlessAutomationSync(ctx, prompt, workspace, cancelled, true);
    }

    public static String runHeadlessAutomationSync(Context ctx, String prompt, String workspace, AtomicBoolean cancelled, boolean background) {
        Context app = ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
        if (app == null || TextUtils.isEmpty(prompt)) return "ERROR: Missing context or loop prompt.";
        int hDepth = HEADLESS_DEPTH.get() != null ? HEADLESS_DEPTH.get() : 0;
        if (hDepth >= 1) return "ERROR: Nested headless automation is not allowed.";
        AuraVaultManager.ensureUserConfigsLoaded();
        AuraConfig.ensureLoaded();

        String loopWs = !TextUtils.isEmpty(workspace) ? workspace.trim() : "";
        Boolean prevLoop = IN_LOOP_EXEC.get();
        HEADLESS_DEPTH.set(hDepth + 1);
        if (background) IN_LOOP_EXEC.set(Boolean.TRUE);
        try {
            if (!TextUtils.isEmpty(loopWs)) {
                AuraAiWorkspace.setThreadWorkspaceOverride(loopWs);
            }
            int turnAccount = UserConfig.selectedAccount;
            int maxSteps = Math.max(2, Math.min(getMaxSteps(app), 10));
            List<AuraAiKeyRouter.ChatMsg> convo = new ArrayList<>();
            String sys = buildSystemPrompt(app, MODE_AUTO)
                    + "\n\n[HEADLESS AUTOMATION MODE]\n"
                    + "You are running autonomously in the background inside a scheduled /loop task.\n"
                    + "Execute needed tools directly without asking questions or requesting manual confirmation, then return a crisp plain-text summary (under 150 words).";
            convo.add(new AuraAiKeyRouter.ChatMsg("system", sys));
            convo.add(new AuraAiKeyRouter.ChatMsg("user", prompt.trim()));

            Map<String, Integer> sigCounts = new HashMap<>();
            StringBuilder toolSummary = new StringBuilder();
            boolean retriedMalformed = false;
            for (int step = 1; step <= maxSteps; step++) {
                if (cancelled != null && cancelled.get()) return "Cancelled.";
                AuraAiKeyRouter.CompletionResult res = AuraAiKeyRouter.complete(app, convo, AuraAiKeyRouter.TIER_ANY, false, null, cancelled);
                if (!res.ok) return "ERROR: " + res.error;
                String raw = res.text != null ? res.text : "";
                String[] thinkSplit = splitThinkBlocks(raw);
                String rawForTools = thinkSplit[1];

                Matcher m = TOOL_PATTERN.matcher(rawForTools);
                List<JSONObject> calls = new ArrayList<>();
                while (m.find() && calls.size() < 4) {
                    try { calls.add(new JSONObject(m.group(1))); } catch (Throwable ignore) {}
                }
                if (calls.isEmpty()) {
                    if (rawForTools.toLowerCase(Locale.US).contains("<tool_call") && !retriedMalformed && step < maxSteps) {
                        retriedMalformed = true;
                        convo.add(new AuraAiKeyRouter.ChatMsg("assistant", TextUtils.isEmpty(rawForTools) ? raw : rawForTools));
                        convo.add(new AuraAiKeyRouter.ChatMsg("user",
                                "Your <tool_call> block contained malformed JSON and could not be parsed. Output valid JSON inside <tool_call>{\"name\":\"...\",\"args\":{...}}</tool_call> or respond in plain text."));
                        continue;
                    }
                    String clean = stripToolTags(raw);
                    if (TextUtils.isEmpty(clean) && !TextUtils.isEmpty(thinkSplit[0])) {
                        clean = thinkSplit[0];
                    }
                    return clean.isEmpty() ? "(no output)" : clean;
                }

                StringBuilder batchResults = new StringBuilder();
                for (JSONObject callObj : calls) {
                    if (cancelled != null && cancelled.get()) return "Cancelled.";
                    String toolName = optStr(callObj, "name", "").trim();
                    JSONObject toolArgs = callObj.optJSONObject("args");
                    if (toolArgs == null) toolArgs = callObj.optJSONObject("arguments");
                    if (toolArgs == null) toolArgs = new JSONObject();
                    boolean isReadOnlyCall = !isMutatingToolCall(toolName, toolArgs);
                    if (!isReadOnlyCall) {
                        java.util.Iterator<java.util.Map.Entry<String, Integer>> it = sigCounts.entrySet().iterator();
                        while (it.hasNext()) {
                            String k = it.next().getKey();
                            if (k.startsWith(":ro::phone_ui_tree::")
                                    || k.startsWith(":ro::cloud_browser_action::")
                                    || k.startsWith(":ro::tg_webapp_inspect::")
                                    || k.startsWith(":ro::aura_ui_state::")) {
                                it.remove();
                            }
                        }
                    }
                    String sig = (isReadOnlyCall ? ":ro::" : ":rw::") + toolName + "::" + toolArgs.toString();
                    int seen = (sigCounts.containsKey(sig) ? sigCounts.get(sig) : 0) + 1;
                    sigCounts.put(sig, seen);
                    boolean repeatableNav = "phone_swipe".equals(toolName) || "phone_key".equals(toolName)
                            || ("cloud_browser_action".equals(toolName) && ("scroll".equalsIgnoreCase(optStr(toolArgs, "action", "")) || "back".equalsIgnoreCase(optStr(toolArgs, "action", ""))));
                    int maxRepeat = repeatableNav ? 4 : 2;
                    if (seen >= maxRepeat) {
                        batchResults.append("[LOOP GUARD] Repeated tool skipped: ").append(toolName).append("\n\n");
                        continue;
                    }
                    if (!isFullAccess(app) && isApprovalRequiredTool(toolName) && !isReadOnlyCall) {
                        batchResults.append("[HEADLESS BLOCKED] Tool '").append(toolName)
                                .append("' requires Full Access or user confirmation. Enable Full Access in AI Settings to run mutating actions in scheduled /loop tasks.\n\n");
                        continue;
                    }
                    ToolOutcome out = executeTool(app, turnAccount, toolName, toolArgs, cancelled);
                    String bounded = out.output.length() > 3072 ? (out.output.substring(0, 3072) + "... [capped]") : out.output;
                    batchResults.append("[Tool Result: ").append(toolName).append("]\n").append(bounded).append("\n\n");
                    if (toolSummary.length() < 600) {
                        toolSummary.append(toolName).append(" -> ").append(bounded.replace('\n', ' ')).append("; ");
                    }
                }
                convo.add(new AuraAiKeyRouter.ChatMsg("assistant", TextUtils.isEmpty(rawForTools) ? raw : rawForTools));
                convo.add(new AuraAiKeyRouter.ChatMsg("user", batchResults.toString().trim()));
            }
            return toolSummary.length() > 0 ? ("Completed tools: " + toolSummary.toString().trim()) : "Reached max headless steps (" + maxSteps + ").";
        } catch (Throwable e) {
            return "ERROR: " + AuraUiHelper.friendlyNetworkError(e, "Automation failed.");
        } finally {
            HEADLESS_DEPTH.set(hDepth);
            if (prevLoop != null) IN_LOOP_EXEC.set(prevLoop);
            else IN_LOOP_EXEC.remove();
            AuraAiWorkspace.clearThreadWorkspaceOverride();
        }
    }

    private static void postLoopNotification(Context app, AuraAiWorkspace.LoopTask task, String resultText) {
        if (app == null || task == null) return;
        String title = "Loop [" + (!TextUtils.isEmpty(task.name) ? task.name : (task.id != null ? task.id : "task")) + "] " + (task.lastRunStatus != null ? task.lastRunStatus : "");
        String body = resultText != null ? resultText.replace('\n', ' ').trim() : "(no output)";
        if (body.length() > 160) body = body.substring(0, 160) + "...";
        try {
            NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    NotificationChannel ch = new NotificationChannel(LOOP_CHANNEL_ID, "Aura AI Loops", NotificationManager.IMPORTANCE_LOW);
                    ch.setDescription("Background results from scheduled /loop automations");
                    nm.createNotificationChannel(ch);
                }
                int notifId = LOOP_NOTIFY_ID + (task.id != null ? Math.abs(task.id.hashCode() % 1000) : 0);
                int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) piFlags |= PendingIntent.FLAG_IMMUTABLE;
                Intent openIntent = new Intent(app, LaunchActivity.class);
                openIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                PendingIntent pi = PendingIntent.getActivity(app, notifId, openIntent, piFlags);

                Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                        ? new Notification.Builder(app, LOOP_CHANNEL_ID)
                        : new Notification.Builder(app);
                b.setSmallIcon(R.drawable.aura_ic_ai)
                        .setContentTitle(title)
                        .setContentText(body)
                        .setAutoCancel(true)
                        .setContentIntent(pi);
                nm.notify(notifId, b.build());
            }
        } catch (Throwable ignore) {
        }
        try {
            if (!TextUtils.isEmpty(AuraBuiltInPlugins.getNtfyTopic(app))) {
                AuraBuiltInPlugins.sendNtfyPush(app.getApplicationContext(), "", title, body, "default");
            }
        } catch (Throwable ignore) {
        }
    }

    /**
     * Synchronous entry point called by AuraLoopJobService (Job ID 9430).
     */
    public static int runDueLoopsSync(Context ctx) {
        return runDueLoopsSync(ctx, null);
    }

    public static int runDueLoopsSync(Context ctx, AtomicBoolean cancelled) {
        if (ctx == null) return 0;
        Context app = ctx.getApplicationContext();
        if (!LOOP_LOCK.tryLock()) return 0;
        try {
            AuraVaultManager.ensureUserConfigsLoaded();
            AuraConfig.ensureLoaded();
            List<AuraAiWorkspace.LoopTask> loops = AuraAiWorkspace.loadLoops(app);
            if (loops.isEmpty()) return 0;
            int ran = 0;
            IN_LOOP_EXEC.set(Boolean.TRUE);
            try {
                for (AuraAiWorkspace.LoopTask t : loops) {
                    if (cancelled != null && cancelled.get()) break;
                    if (!t.enabled || TextUtils.isEmpty(t.prompt)) continue;
                    long dueMs = Math.max(5, t.intervalMinutes) * 60_000L;
                    long now = System.currentTimeMillis();
                    if (now - t.lastRunMs >= dueMs) {
                        String res = runHeadlessAutomationSync(app, t.prompt, t.workspace, cancelled);
                        if (cancelled != null && cancelled.get()) break;
                        boolean isErr = res.startsWith("ERROR") || res.startsWith("Cancelled");
                        t.lastRunMs = System.currentTimeMillis();
                        t.runCount++;
                        t.lastRunStatus = isErr ? "ERROR" : "OK";
                        t.lastRunOutput = res.length() > 600 ? (res.substring(0, 600) + "...") : res;
                        AuraAiWorkspace.updateLoopRunResult(app, t.id, t.lastRunMs, t.lastRunStatus, t.lastRunOutput);
                        AuraAiWorkspace.appendLoopLog(app, "[" + t.id + "] (" + t.lastRunStatus + " #" + t.runCount + ") " + t.prompt + " => " + t.lastRunOutput.replace('\n', ' '));
                        if (t.notifyOnComplete && !isErr) {
                            postLoopNotification(app, t, t.lastRunOutput);
                        }
                        ran++;
                        if (ran >= 3) break; // keep background sweep responsive on mobile
                    }
                }
            } finally {
                IN_LOOP_EXEC.remove();
            }
            return ran;
        } finally {
            LOOP_LOCK.unlock();
        }
    }

    public static String runSpecificLoopSync(Context ctx, String loopId) {
        return runSpecificLoopSync(ctx, loopId, null);
    }

    public static String runSpecificLoopSync(Context ctx, String loopId, AtomicBoolean cancelled) {
        if (ctx == null) return "ERROR: Missing context.";
        if (cancelled != null && cancelled.get()) return "Cancelled.";
        if (Boolean.TRUE.equals(IN_LOOP_EXEC.get())) {
            return "ERROR: Nested loop_run blocked to prevent infinite recursion.";
        }
        Context app = ctx.getApplicationContext();
        boolean acquired = false;
        try {
            acquired = LOOP_LOCK.tryLock(2, TimeUnit.SECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return "ERROR: Interrupted waiting for loop executor.";
        }
        if (!acquired) {
            return "ERROR: Another /loop automation is currently running. Try again shortly.";
        }
        try {
            List<AuraAiWorkspace.LoopTask> loops = AuraAiWorkspace.loadLoops(app);
            if (loops.isEmpty()) return "No /loop automations configured.";
            AuraAiWorkspace.LoopTask target = null;
            String q = loopId != null ? loopId.trim() : "";
            for (AuraAiWorkspace.LoopTask t : loops) {
                boolean matchName = !q.isEmpty() && !TextUtils.isEmpty(t.name) && q.equalsIgnoreCase(t.name);
                if (q.isEmpty() || q.equalsIgnoreCase(t.id) || matchName || (t.prompt != null && t.prompt.toLowerCase(Locale.US).startsWith(q.toLowerCase(Locale.US)))) {
                    target = t;
                    break;
                }
            }
            if (target == null) return "ERROR: Loop not found: " + loopId;
            IN_LOOP_EXEC.set(Boolean.TRUE);
            try {
                String res = runHeadlessAutomationSync(app, target.prompt, target.workspace, cancelled);
                if (cancelled != null && cancelled.get()) {
                    return "Cancelled.";
                }
                boolean isErr = res.startsWith("ERROR") || res.startsWith("Cancelled");
                target.lastRunMs = System.currentTimeMillis();
                target.runCount++;
                target.lastRunStatus = isErr ? "ERROR" : "OK";
                target.lastRunOutput = res.length() > 600 ? (res.substring(0, 600) + "...") : res;
                AuraAiWorkspace.updateLoopRunResult(app, target.id, target.lastRunMs, target.lastRunStatus, target.lastRunOutput);
                AuraAiWorkspace.appendLoopLog(app, "[" + target.id + "] (MANUAL " + target.lastRunStatus + " #" + target.runCount + ") " + target.prompt + " => " + target.lastRunOutput.replace('\n', ' '));
                if (target.notifyOnComplete && !isErr) {
                    postLoopNotification(app, target, target.lastRunOutput);
                }
                return "Executed [" + target.id + "] (" + target.lastRunStatus + ", run #" + target.runCount + "):\n" + res;
            } finally {
                IN_LOOP_EXEC.remove();
            }
        } finally {
            LOOP_LOCK.unlock();
        }
    }

    public static File exportSessionMarkdown(Context ctx, String sessionId) throws Exception {
        Context app = ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
        String sid = TextUtils.isEmpty(sessionId) ? getActiveSessionId(app) : sessionId;
        List<UiMessage> msgs = loadMessages(app, sid);
        StringBuilder md = new StringBuilder("# Aura AI Chat (" + AuraAiWorkspace.getActiveWorkspace(app) + ")\n\n");
        for (UiMessage m : msgs) {
            md.append("## ").append("user".equals(m.role) ? "You" : "Aura AI").append("\n")
                    .append(m.text != null ? m.text : "").append("\n\n");
        }
        File cacheDir = new File(app.getFilesDir(), "cache");
        if (!cacheDir.exists()) cacheDir.mkdirs();
        File out = new File(cacheDir, "auragram_ai_" + System.currentTimeMillis() + ".md");
        AuraAiWorkspace.writeTextRaw(out, md.toString());
        return out;
    }

    private static String resolveActiveAccountId(Context app) {
        for (AuraVaultManager.AccountRecord r : AuraVaultManager.loadAccounts(app)) {
            if (r.activeSlot == UserConfig.selectedAccount) return r.id;
        }
        return "";
    }

    private static String toolRoutineList(Context ctx, String accountId) {
        Context app = ctx.getApplicationContext();
        String accId = !TextUtils.isEmpty(accountId) ? accountId : resolveActiveAccountId(app);
        List<AuraWebAppHelper.RoutineBot> bots = AuraWebAppHelper.loadRoutineBots(app);
        if (bots.isEmpty()) {
            return "Daily Bot Routine is empty. Add Mini App bots in Mini App Hub or via aura_routine_manage.";
        }
        int done = !TextUtils.isEmpty(accId) ? AuraWebAppHelper.countRoutineDoneToday(app, accId) : 0;
        StringBuilder sb = new StringBuilder();
        sb.append("Daily Bot Routine (").append(done).append("/").append(bots.size()).append(" done today");
        if (!TextUtils.isEmpty(accId)) sb.append(" for account ").append(accId);
        sb.append("):\n");
        for (int i = 0; i < bots.size(); i++) {
            AuraWebAppHelper.RoutineBot b = bots.get(i);
            boolean ok = !TextUtils.isEmpty(accId) && AuraWebAppHelper.isRoutineBotDoneToday(app, accId, b.url);
            sb.append(i + 1).append(". ").append(ok ? "[DONE] " : "[TODO] ").append(b.title).append(" -> ").append(b.url).append("\n");
        }
        return sb.toString().trim();
    }

    private static String toolRoutineManage(Context ctx, String action, String title, String url, String accountId) {
        Context app = ctx.getApplicationContext();
        String act = action != null ? action.trim().toLowerCase(Locale.US) : "add";
        String accId = !TextUtils.isEmpty(accountId) ? accountId : resolveActiveAccountId(app);
        if ("add".equals(act)) {
            if (TextUtils.isEmpty(url)) return "ERROR: Provide Mini App url to add to Daily Routine.";
            boolean added = AuraWebAppHelper.addRoutineBot(app, title, url);
            return added ? ("Added '" + title + "' (" + url + ") to Daily Bot Routine.") : "Invalid or empty URL.";
        } else if ("remove".equals(act) || "delete".equals(act)) {
            if (TextUtils.isEmpty(url)) return "ERROR: Provide Mini App url to remove from Daily Routine.";
            boolean rm = AuraWebAppHelper.removeRoutineBot(app, url);
            return rm ? ("Removed " + url + " from Daily Bot Routine.") : ("ERROR: Routine bot not found: " + url);
        } else if ("reset_today".equals(act) || "reset".equals(act)) {
            if (TextUtils.isEmpty(accId)) return "ERROR: No active or matching Vault account found for reset_today.";
            AuraWebAppHelper.resetRoutineTodayForAccount(app, accId);
            return "Reset today's Daily Routine checkmarks for account " + accId + ".";
        } else if ("mark_done".equals(act)) {
            if (TextUtils.isEmpty(accId) || TextUtils.isEmpty(url)) return "ERROR: Provide both accountId and url for mark_done.";
            AuraWebAppHelper.setRoutineBotDoneToday(app, accId, url, true);
            return "Marked " + url + " done today for " + accId + ".";
        }
        return "Unsupported action '" + act + "'. Use add, remove, mark_done, or reset_today.";
    }

    private static String toolExportVaultCsv(Context ctx) {
        File csv = AuraVaultManager.exportFleetCsv(ctx);
        if (csv == null || !csv.exists()) return "Failed to export Fleet Summary CSV.";
        int count = AuraVaultManager.loadAccounts(ctx).size();
        return "Exported Fleet Summary CSV (" + count + " account(s), " + AuraCacheManager.formatBytes(csv.length()) + "): " + csv.getAbsolutePath();
    }

    private static String toolWorkspaceBackup(Context ctx, String action) {
        String act = action != null ? action.trim().toLowerCase(Locale.US) : "export_zip";
        try {
            if ("cloud_backup".equals(act)) {
                return AuraFirebaseCloud.syncWorkspaceFilesToCloudSync(ctx);
            } else if ("cloud_restore".equals(act)) {
                return AuraFirebaseCloud.restoreWorkspaceFilesFromCloudSync(ctx);
            } else {
                File zip = AuraAiWorkspace.exportWorkspaceZip(ctx);
                return "Exported AI Workspace ZIP (" + AuraCacheManager.formatBytes(zip.length()) + "): " + zip.getAbsolutePath();
            }
        } catch (Throwable e) {
            return "ERROR: " + AuraUiHelper.friendlyNetworkError(e, "Workspace backup failed.");
        }
    }

    private static String toolRunLoopNow(Context ctx, String id, AtomicBoolean cancelled) {
        return runSpecificLoopSync(ctx, id, cancelled);
    }

    private static String toolOpenWebApp(Context ctx, String target) {
        if (TextUtils.isEmpty(target)) return "ERROR: Provide botUsernameOrUrl (e.g. t.me/mybot/app).";
        String u = target.trim();
        if (!u.startsWith("http://") && !u.startsWith("https://") && !u.startsWith("tg://")) {
            if (u.startsWith("@")) u = u.substring(1);
            u = u.startsWith("t.me/") ? ("https://" + u) : ("https://t.me/" + u);
        }
        final String finalUrl = u;
        AtomicReference<String> errRef = new AtomicReference<>("");
        runOnMainSync(() -> {
            try {
                if (LaunchActivity.instance != null && !LaunchActivity.instance.isFinishing()) {
                    Browser.openUrl(LaunchActivity.instance, finalUrl);
                } else {
                    Context app = ctx.getApplicationContext();
                    Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(finalUrl));
                    i.setPackage(app.getPackageName());
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    app.startActivity(i);
                }
            } catch (Throwable e) {
                errRef.set(AuraUiHelper.friendlyNetworkError(e, "Could not open link"));
            }
        }, 3L);
        if (!TextUtils.isEmpty(errRef.get())) {
            return "ERROR opening Mini App / URL: " + errRef.get();
        }
        return "Opening Telegram link / Mini App: " + finalUrl;
    }

    private static String toolVaultSwitch(Context ctx, String accountId, int targetSlot) {
        if (TextUtils.isEmpty(accountId)) return "ERROR: Provide Vault accountId (call aura_vault_list first).";
        String cleanId = accountId.trim();
        AuraVaultManager.AccountRecord found = null;
        for (AuraVaultManager.AccountRecord r : AuraVaultManager.loadAccounts(ctx)) {
            if (cleanId.equals(r.id)) {
                found = r;
                break;
            }
        }
        if (found == null) {
            return "ERROR: Account not found in Vault: " + cleanId;
        }
        if (found.activeSlot >= 0) {
            final int liveSlot = found.activeSlot;
            MAIN.post(() -> {
                if (LaunchActivity.instance != null && !LaunchActivity.instance.isFinishing()
                        && (Build.VERSION.SDK_INT < 17 || !LaunchActivity.instance.isDestroyed())) {
                    LaunchActivity.instance.switchToAccount(liveSlot, true);
                } else {
                    UserConfig.selectedAccount = liveSlot;
                    UserConfig.getInstance(0).saveConfig(false);
                }
            });
            return "Switched live focus to " + found.getEffectiveTitle() + " (Slot " + (liveSlot + 1) + ").";
        }
        if (LaunchActivity.instance == null || LaunchActivity.instance.isFinishing()
                || (Build.VERSION.SDK_INT >= 17 && LaunchActivity.instance.isDestroyed())) {
            return "ERROR: Open AuraGram in foreground once before triggering a Vault process swap.";
        }
        int slot = targetSlot < 0 ? AuraVaultManager.pickTargetSlot(ctx) : Math.max(0, Math.min(1, targetSlot));
        AuraRemoteControl.markResumeAfterSwapIfRunning(ctx);
        MAIN.postDelayed(() -> {
            if (LaunchActivity.instance != null && !LaunchActivity.instance.isFinishing()
                    && (Build.VERSION.SDK_INT < 17 || !LaunchActivity.instance.isDestroyed())) {
                AuraVaultManager.requestActivateAccount(LaunchActivity.instance, cleanId, slot);
            }
        }, 1200L);
        return "Triggered atomic Vault switch to account " + found.getEffectiveTitle() + " (" + cleanId + ") on slot " + slot + ".";
    }

    private static String toolVaultNext(Context ctx, String filterGroup) {
        List<AuraVaultManager.AccountRecord> all = AuraVaultManager.loadAccounts(ctx);
        List<AuraVaultManager.AccountRecord> pool = new ArrayList<>();
        for (AuraVaultManager.AccountRecord a : all) {
            if (TextUtils.isEmpty(filterGroup) || filterGroup.equalsIgnoreCase(a.group)) {
                pool.add(a);
            }
        }
        if (pool.size() <= 1) {
            return "Vault has " + pool.size() + " matching account(s). Add more accounts to cycle.";
        }
        int curIdx = -1;
        for (int i = 0; i < pool.size(); i++) {
            if (pool.get(i).activeSlot == UserConfig.selectedAccount) {
                curIdx = i;
                break;
            }
        }
        AuraVaultManager.AccountRecord next = pool.get((curIdx + 1) % pool.size());
        if (next.activeSlot >= 0) {
            final int target = next.activeSlot;
            MAIN.post(() -> {
                if (LaunchActivity.instance != null && !LaunchActivity.instance.isFinishing()
                        && (Build.VERSION.SDK_INT < 17 || !LaunchActivity.instance.isDestroyed())) {
                    LaunchActivity.instance.switchToAccount(target, true);
                } else {
                    UserConfig.selectedAccount = target;
                    UserConfig.getInstance(0).saveConfig(false);
                }
            });
            return "Switched active slot to " + next.getEffectiveTitle() + " (Slot " + (target + 1) + ").";
        }
        return toolVaultSwitch(ctx, next.id, AuraVaultManager.pickTargetSlot(ctx));
    }

    public static String markAllDialogsRead(int account) {
        return markAllDialogsRead(account, false);
    }

    public static String markAllDialogsRead(int account, boolean force) {
        AuraConfig.ensureLoaded();
        if (AuraConfig.ghostReadMode && !force) {
            return "Blocked: Ghost Read Mode is enabled in Privacy & Performance. Pass force=true to override.";
        }
        Context app = ApplicationLoader.applicationContext;
        MessagesController mc = MessagesController.getInstance(account);
        ArrayList<TLRPC.Dialog> toMark = new ArrayList<>();
        for (TLRPC.Dialog d : snapshotDialogsSafe(mc, 0)) {
            if (app != null && isProtectedDialog(app, d.id)) continue;
            if (d.unread_count > 0 || d.unread_mark) {
                toMark.add(d);
            }
        }
        if (toMark.isEmpty()) return "Marked 0 chat(s) as read.";
        runOnMainSync(() -> {
            AuraConfig.bypassGhostReadOnce = true;
            try {
                for (TLRPC.Dialog d : toMark) {
                    mc.markDialogAsRead(d.id, d.top_message, d.top_message, 0, false, 0, 0, true, 0);
                }
            } catch (Throwable ignore) {
            } finally {
                AuraConfig.bypassGhostReadOnce = false;
            }
        }, 4L);
        return "Marked " + toMark.size() + " chat(s) as read.";
    }

    private static String toolGetProfile(int account) {
        UserConfig uc = UserConfig.getInstance(account);
        TLRPC.User me = uc.getCurrentUser();
        if (me == null) return "ERROR: Not signed in to Telegram on active slot " + account + ".";
        return "Active Slot: " + account
                + "\nName: " + ((me.first_name != null ? me.first_name : "") + " " + (me.last_name != null ? me.last_name : "")).trim()
                + "\nUsername: " + (TextUtils.isEmpty(me.username) ? "(none)" : "@" + me.username)
                + "\nUser ID: " + me.id;
    }

    private static String toolGetSettings(Context ctx) {
        AuraConfig.ensureLoaded();
        return "lowRamMode=" + AuraConfig.lowRamMode
                + ", maxActiveSlots=" + AuraConfig.maxActiveSlots
                + ", autoCleanOnSwitch=" + AuraConfig.autoCleanOnSwitch
                + ", perAccountCacheLimitMb=" + AuraConfig.perAccountCacheLimitMb
                + ", globalCacheLimitMb=" + AuraConfig.globalCacheLimitMb
                + ", autoCleanMaxAgeDays=" + AuraConfig.autoCleanMaxAgeDays
                + ", ghostReadMode=" + AuraConfig.ghostReadMode
                + ", hideTypingStatus=" + AuraConfig.hideTypingStatus
                + ", anonymousStories=" + AuraConfig.anonymousStories
                + ", keepDeletedMessages=" + AuraConfig.keepDeletedMessages
                + ", keepEditHistory=" + AuraConfig.keepEditHistory
                + ", forwardNoQuote=" + AuraConfig.forwardNoQuote
                + ", blockSponsoredAds=" + AuraConfig.blockSponsoredAds
                + ", hidePremiumUpsells=" + AuraConfig.hidePremiumUpsells
                + ", downloadSpeedBoost=" + AuraConfig.downloadSpeedBoost
                + ", freeTranslation=" + AuraConfig.freeTranslation
                + ", forceLightTheme=" + AuraConfig.forceLightTheme
                + ", confirmBeforeCalls=" + AuraConfig.confirmBeforeCalls
                + ", hidePhoneNumber=" + AuraConfig.hidePhoneNumber
                + ", showIdAndDc=" + AuraConfig.showIdAndDc
                + ", chatIdDisplayMode=" + AuraConfig.chatIdDisplayMode
                + ", chatSpamKeywords=" + AuraConfig.chatSpamKeywords
                + ", hideStoriesBar=" + AuraConfig.hideStoriesBar
                + ", disableAttachCamera=" + AuraConfig.disableAttachCamera
                + ", disableNextChannelSwipe=" + AuraConfig.disableNextChannelSwipe
                + ", exactTimestampsSeconds=" + AuraConfig.exactTimestampsSeconds
                + ", disableTrendingStickers=" + AuraConfig.disableTrendingStickers
                + ", skipUndoDelay=" + AuraConfig.skipUndoDelay
                + ", disableAutoPlayMedia=" + AuraConfig.disableAutoPlayMedia
                + ", disableHeavyAnimations=" + AuraConfig.disableHeavyAnimations
                + ", silenceNonContacts=" + AuraConfig.silenceNonContacts
                + ", hideJoinLeaveMessages=" + AuraConfig.hideJoinLeaveMessages
                + ", hideBlockedMessages=" + AuraConfig.hideBlockedMessages
                + ", openArchiveOnPulldown=" + AuraConfig.openArchiveOnPulldown
                + ", allowSaveRestrictedMedia=" + AuraConfig.allowSaveRestrictedMedia
                + ", unlockLocalStt=" + AuraConfig.unlockLocalStt
                + ", showAiBottomTab=" + AuraConfig.showAiBottomTab
                + ", miniAppBackgroundKeepAlive=" + AuraConfig.miniAppBackgroundKeepAlive
                + ", miniAppMuteAudio=" + AuraConfig.miniAppMuteAudio
                + ", miniAppPlatformMode=" + AuraConfig.miniAppPlatformMode
                + ", skipMiniAppCloseConfirm=" + AuraConfig.skipMiniAppCloseConfirm
                + ", autoCleanWebView=" + AuraConfig.autoCleanWebView
                + ", disableAutoContactSync=" + AuraConfig.disableAutoContactSync
                + ", trimSleepingDb=" + AuraConfig.trimSleepingDb
                + ", translatorProvider=" + AuraConfig.translatorProvider
                + ", translatorType=" + AuraConfig.translatorType
                + ", translatorWithOriginal=" + AuraConfig.translatorWithOriginal
                + ", translatorTargetLang=" + AuraConfig.translatorTargetLang
                + ", translatorDoNotTranslate=" + AuraConfig.translatorDoNotTranslate
                + ", translatorAutoTranslate=" + AuraConfig.translatorAutoTranslate
                + ", outgoingTranslateLang=" + AuraConfig.outgoingTranslateLang
                + ", hideKeyboardOnScroll=" + AuraConfig.hideKeyboardOnScroll
                + ", confirmSendSticker=" + AuraConfig.confirmSendSticker
                + ", nameOrder=" + AuraConfig.nameOrder
                + ", doubleTapAction=" + AuraConfig.doubleTapAction
                + ", preferIpv6=" + AuraConfig.preferIpv6
                + ", aiMode=" + MODE_NAMES[getMode(ctx)]
                + ", aiFullAccess=" + isFullAccess(ctx)
                + ", aiProtectSecrets=" + isProtectSecrets(ctx)
                + ", aiAutoCompact=" + isAutoCompact(ctx)
                + ", aiMaxSteps=" + getMaxSteps(ctx)
                + ", cloudBrowserEngine=" + AuraCloudBrowserEngine.getEngineMode(ctx)
                + ", cloudBrowserDesktopMode=" + AuraCloudBrowserEngine.isDesktopMode(ctx)
                + ", phoneAgentEnabled=" + AuraAccessibilityService.isUserEnabled(ctx)
                + ", phoneAgentSafetyMode=" + AuraAccessibilityService.getSafetyMode(ctx);
    }

    private static int parseIntSafe(Object val, int fallback) {
        if (val instanceof Number) return ((Number) val).intValue();
        try { return Integer.parseInt(String.valueOf(val).trim()); } catch (Throwable e) { return fallback; }
    }

    private static String toolSetSetting(Context ctx, String key, Object val) {
        AuraConfig.ensureLoaded();
        if (TextUtils.isEmpty(key) || val == null || JSONObject.NULL.equals(val)) return "ERROR: Provide key and non-null value.";
        String s = String.valueOf(val).trim();
        boolean b = Boolean.parseBoolean(s) || "1".equals(s) || "on".equalsIgnoreCase(s);
        switch (key) {
            case "ghostReadMode": AuraConfig.setBoolean(AuraConfig.KEY_GHOST_READ_MODE, b); return "ghostReadMode set to " + b;
            case "hideTypingStatus": AuraConfig.setBoolean(AuraConfig.KEY_HIDE_TYPING_STATUS, b); return "hideTypingStatus set to " + b;
            case "anonymousStories": AuraConfig.setBoolean(AuraConfig.KEY_ANONYMOUS_STORIES, b); return "anonymousStories set to " + b;
            case "keepDeletedMessages": AuraConfig.setBoolean(AuraConfig.KEY_KEEP_DELETED_MESSAGES, b); return "keepDeletedMessages set to " + b;
            case "keepEditHistory": AuraConfig.setBoolean(AuraConfig.KEY_KEEP_EDIT_HISTORY, b); return "keepEditHistory set to " + b;
            case "forwardNoQuote": AuraConfig.setBoolean(AuraConfig.KEY_FORWARD_NO_QUOTE, b); return "forwardNoQuote set to " + b;
            case "blockSponsoredAds": AuraConfig.setBoolean(AuraConfig.KEY_BLOCK_SPONSORED_ADS, b); return "blockSponsoredAds set to " + b;
            case "hidePremiumUpsells": AuraConfig.setBoolean(AuraConfig.KEY_HIDE_PREMIUM_UPSELLS, b); return "hidePremiumUpsells set to " + b;
            case "downloadSpeedBoost": AuraConfig.setBoolean(AuraConfig.KEY_DOWNLOAD_SPEED_BOOST, b); return "downloadSpeedBoost set to " + b;
            case "freeTranslation": AuraConfig.setBoolean(AuraConfig.KEY_FREE_TRANSLATION, b); return "freeTranslation set to " + b;
            case "forceLightTheme": AuraConfig.setBoolean(AuraConfig.KEY_FORCE_LIGHT_THEME, b); return "forceLightTheme set to " + b;
            case "confirmBeforeCalls": AuraConfig.setBoolean(AuraConfig.KEY_CONFIRM_BEFORE_CALLS, b); return "confirmBeforeCalls set to " + b;
            case "hidePhoneNumber": AuraConfig.setBoolean(AuraConfig.KEY_HIDE_PHONE_NUMBER, b); return "hidePhoneNumber set to " + b;
            case "showIdAndDc": AuraConfig.setBoolean(AuraConfig.KEY_SHOW_ID_AND_DC, b); return "showIdAndDc set to " + b;
            case "hideStoriesBar": AuraConfig.setBoolean(AuraConfig.KEY_HIDE_STORIES_BAR, b); return "hideStoriesBar set to " + b;
            case "disableAttachCamera": AuraConfig.setBoolean(AuraConfig.KEY_DISABLE_ATTACH_CAMERA, b); return "disableAttachCamera set to " + b;
            case "disableNextChannelSwipe": AuraConfig.setBoolean(AuraConfig.KEY_DISABLE_NEXT_CHANNEL, b); return "disableNextChannelSwipe set to " + b;
            case "exactTimestampsSeconds": AuraConfig.setBoolean(AuraConfig.KEY_EXACT_TIMESTAMPS, b); return "exactTimestampsSeconds set to " + b;
            case "disableTrendingStickers": AuraConfig.setBoolean(AuraConfig.KEY_DISABLE_TRENDING_STICKERS, b); return "disableTrendingStickers set to " + b;
            case "skipUndoDelay": AuraConfig.setBoolean(AuraConfig.KEY_SKIP_UNDO_DELAY, b); return "skipUndoDelay set to " + b;
            case "allowSaveRestrictedMedia": AuraConfig.setBoolean(AuraConfig.KEY_ALLOW_SAVE_RESTRICTED, b); return "allowSaveRestrictedMedia set to " + b;
            case "unlockLocalStt": AuraConfig.setBoolean(AuraConfig.KEY_UNLOCK_LOCAL_STT, b); return "unlockLocalStt set to " + b;
            case "disableAutoPlayMedia": AuraConfig.setBoolean(AuraConfig.KEY_DISABLE_AUTOPLAY_MEDIA, b); return "disableAutoPlayMedia set to " + b;
            case "disableHeavyAnimations": AuraConfig.setBoolean(AuraConfig.KEY_DISABLE_HEAVY_ANIMATIONS, b); return "disableHeavyAnimations set to " + b;
            case "silenceNonContacts": AuraConfig.setBoolean(AuraConfig.KEY_SILENCE_NON_CONTACTS, b); return "silenceNonContacts set to " + b;
            case "hideJoinLeaveMessages": AuraConfig.setBoolean(AuraConfig.KEY_HIDE_JOIN_LEAVE, b); return "hideJoinLeaveMessages set to " + b;
            case "hideBlockedMessages": AuraConfig.setBoolean(AuraConfig.KEY_HIDE_BLOCKED_MSGS, b); return "hideBlockedMessages set to " + b;
            case "openArchiveOnPulldown": AuraConfig.setBoolean(AuraConfig.KEY_OPEN_ARCHIVE_PULLDOWN, b); return "openArchiveOnPulldown set to " + b;
            case "showAiBottomTab": AuraConfig.setBoolean(AuraConfig.KEY_SHOW_AI_BOTTOM_TAB, b); return "showAiBottomTab set to " + b;
            case "lowRamMode": AuraConfig.setBoolean(AuraConfig.KEY_LOW_RAM_MODE, b); return "lowRamMode set to " + b;
            case "autoCleanOnSwitch": AuraConfig.setBoolean(AuraConfig.KEY_AUTO_CLEAN_ON_SWITCH, b); return "autoCleanOnSwitch set to " + b;
            case "autoCleanWebView": AuraConfig.setBoolean(AuraConfig.KEY_AUTO_CLEAN_WEBVIEW, b); return "autoCleanWebView set to " + b;
            case "skipMiniAppCloseConfirm": AuraConfig.setBoolean(AuraConfig.KEY_SKIP_MINIAPP_CLOSE_CONFIRM, b); return "skipMiniAppCloseConfirm set to " + b;
            case "hideKeyboardOnScroll": AuraConfig.setBoolean(AuraConfig.KEY_HIDE_KEYBOARD_ON_SCROLL, b); return "hideKeyboardOnScroll set to " + b;
            case "confirmSendSticker": AuraConfig.setBoolean(AuraConfig.KEY_CONFIRM_SEND_STICKER, b); return "confirmSendSticker set to " + b;
            case "outgoingTranslateLang": {
                String ol = val != null ? String.valueOf(val).trim() : "en";
                AuraConfig.setString(AuraConfig.KEY_OUTGOING_TRANSLATE_LANG, ol);
                return "outgoingTranslateLang set to " + ol;
            }
            case "miniAppBackgroundKeepAlive":
                AuraConfig.setBoolean(AuraConfig.KEY_MINIAPP_BG_KEEP_ALIVE, b);
                if (b) {
                    AuraBackgroundService.syncOpenWebViewsKeepAlive(ctx);
                } else {
                    AuraBackgroundService.syncServiceState(ctx);
                }
                AuraWebAppHelper.applyAntiPauseToActiveWebViews();
                return "miniAppBackgroundKeepAlive set to " + b;
            case "miniAppMuteAudio":
                AuraConfig.setBoolean(AuraConfig.KEY_MINIAPP_MUTE_AUDIO, b);
                AuraWebAppHelper.applyMuteToActiveWebView(b);
                return "miniAppMuteAudio set to " + b;
            case "disableAutoContactSync":
                AuraConfig.setBoolean(AuraConfig.KEY_DISABLE_AUTO_CONTACT_SYNC, b);
                if (b) {
                    for (int slot = 0; slot < UserConfig.MAX_ACCOUNT_COUNT; slot++) {
                        try {
                            UserConfig uc = UserConfig.getInstance(slot);
                            if (uc != null && uc.syncContacts) {
                                uc.syncContacts = false;
                                uc.saveConfig(false);
                            }
                        } catch (Throwable ignore) {
                        }
                    }
                }
                return "disableAutoContactSync set to " + b;
            case "trimSleepingDb":
                AuraConfig.setBoolean(AuraConfig.KEY_TRIM_SLEEPING_DB, b);
                return "trimSleepingDb set to " + b;
            case "translatorAutoTranslate":
                AuraConfig.setBoolean(AuraConfig.KEY_TRANSLATOR_AUTO, b);
                return "translatorAutoTranslate set to " + b;
            case "translatorWithOriginal":
                AuraConfig.setBoolean(AuraConfig.KEY_TRANSLATOR_WITH_ORIGINAL, b);
                return "translatorWithOriginal set to " + b;
            case "preferIpv6":
                AuraConfig.setBoolean(AuraConfig.KEY_PREFER_IPV6, b);
                return "preferIpv6 set to " + b;
            case "maxActiveSlots": {
                int v = parseIntSafe(val, AuraConfig.maxActiveSlots);
                AuraConfig.setInt(AuraConfig.KEY_MAX_ACTIVE_SLOTS, v);
                return "maxActiveSlots set to " + AuraConfig.maxActiveSlots;
            }
            case "perAccountCacheLimitMb":
            case "perAccountCacheMb": {
                int v = Math.max(20, parseIntSafe(val, AuraConfig.perAccountCacheLimitMb));
                AuraConfig.setInt(AuraConfig.KEY_PER_ACCOUNT_CACHE_MB, v);
                return "perAccountCacheLimitMb set to " + AuraConfig.perAccountCacheLimitMb;
            }
            case "globalCacheLimitMb":
            case "globalCacheMb": {
                int v = Math.max(50, parseIntSafe(val, AuraConfig.globalCacheLimitMb));
                AuraConfig.setInt(AuraConfig.KEY_GLOBAL_CACHE_MB, v);
                return "globalCacheLimitMb set to " + AuraConfig.globalCacheLimitMb;
            }
            case "autoCleanMaxAgeDays": {
                int v = Math.max(1, parseIntSafe(val, AuraConfig.autoCleanMaxAgeDays));
                AuraConfig.setInt(AuraConfig.KEY_AUTO_CLEAN_MAX_AGE_DAYS, v);
                return "autoCleanMaxAgeDays set to " + AuraConfig.autoCleanMaxAgeDays;
            }
            case "miniAppPlatformMode": {
                int v = parseIntSafe(val, AuraConfig.miniAppPlatformMode);
                AuraConfig.setInt(AuraConfig.KEY_MINIAPP_PLATFORM_MODE, v);
                return "miniAppPlatformMode set to " + AuraConfig.miniAppPlatformMode;
            }
            case "translatorProvider": {
                int v = Math.max(0, Math.min(AuraTranslator.PROVIDER_NAMES.length - 1, parseIntSafe(val, AuraConfig.translatorProvider)));
                AuraConfig.setInt(AuraConfig.KEY_TRANSLATOR_PROVIDER, v);
                return "translatorProvider set to " + AuraConfig.translatorProvider;
            }
            case "translatorType": {
                int v = Math.max(0, Math.min(1, parseIntSafe(val, AuraConfig.translatorType)));
                AuraConfig.setInt(AuraConfig.KEY_TRANSLATOR_TYPE, v);
                return "translatorType set to " + AuraConfig.translatorType;
            }
            case "nameOrder": {
                int v = Math.max(1, Math.min(2, parseIntSafe(val, AuraConfig.nameOrder)));
                AuraConfig.setInt(AuraConfig.KEY_NAME_ORDER, v);
                return "nameOrder set to " + AuraConfig.nameOrder;
            }
            case "doubleTapAction": {
                int v = Math.max(0, Math.min(7, parseIntSafe(val, AuraConfig.doubleTapAction)));
                AuraConfig.setInt(AuraConfig.KEY_DOUBLE_TAP_ACTION, v);
                return "doubleTapAction set to " + AuraConfig.doubleTapAction;
            }
            case "chatIdDisplayMode": {
                int v = Math.max(0, Math.min(2, parseIntSafe(val, AuraConfig.chatIdDisplayMode)));
                AuraConfig.setInt(AuraConfig.KEY_CHAT_ID_MODE, v);
                return "chatIdDisplayMode set to " + AuraConfig.chatIdDisplayMode;
            }
            case "translatorTargetLang":
                AuraConfig.setString(AuraConfig.KEY_TRANSLATOR_TARGET_LANG, s);
                return "translatorTargetLang set to " + s;
            case "cloudBrowserEngine": {
                int v = parseIntSafe(val, AuraCloudBrowserEngine.getEngineMode(ctx));
                AuraCloudBrowserEngine.setEngineMode(ctx, v);
                return "cloudBrowserEngine set to " + AuraCloudBrowserEngine.getEngineMode(ctx);
            }
            case "cloudBrowserDesktopMode":
                AuraCloudBrowserEngine.setDesktopMode(ctx, b);
                return "cloudBrowserDesktopMode set to " + b;
            case "phoneAgentEnabled":
                if (b && !AuraAccessibilityService.isUserEnabled(ctx)) {
                    return "Blocked: Enabling Phone Agent requires manual opt-in inside Aura AI Settings -> Phone Control.";
                }
                AuraAccessibilityService.setUserEnabled(ctx, b);
                return "phoneAgentEnabled set to " + b;
            case "phoneAgentSafetyMode": {
                int cur = AuraAccessibilityService.getSafetyMode(ctx);
                int v = parseIntSafe(val, cur);
                // Strictness rank: SAFETY_ASK_EVERY_TAP (1) = 2 (strictest) > SAFETY_CONFIRM_SENSITIVE (0) = 1 > SAFETY_TRUSTED_AUTO (2) = 0
                int curRank = cur == AuraAccessibilityService.SAFETY_ASK_EVERY_TAP ? 2
                        : (cur == AuraAccessibilityService.SAFETY_CONFIRM_SENSITIVE ? 1 : 0);
                int nextRank = v == AuraAccessibilityService.SAFETY_ASK_EVERY_TAP ? 2
                        : (v == AuraAccessibilityService.SAFETY_CONFIRM_SENSITIVE ? 1 : 0);
                if (nextRank < curRank) {
                    return "Blocked: Lowering Phone Control safety mode requires manual change inside Aura AI Settings -> Phone Control.";
                }
                AuraAccessibilityService.setSafetyMode(ctx, v);
                return "phoneAgentSafetyMode set to " + AuraAccessibilityService.getSafetyMode(ctx);
            }
            case "translatorDoNotTranslate":
                AuraConfig.setString(AuraConfig.KEY_TRANSLATOR_DO_NOT_TRANSLATE, s);
                return "translatorDoNotTranslate set to " + s;
            case "chatSpamKeywords":
                AuraConfig.setString(AuraConfig.KEY_CHAT_SPAM_KEYWORDS, s);
                return "chatSpamKeywords updated.";
            case "aiMode": {
                int m = parseIntSafe(val, -1);
                if (m < 0) {
                    for (int i = 0; i < MODE_NAMES.length; i++) {
                        if (MODE_NAMES[i].equalsIgnoreCase(s)) { m = i; break; }
                    }
                }
                if (m < 0 || m >= MODE_NAMES.length) return "ERROR: Invalid aiMode (use Auto, Plan, Build, Chat, Telegram, Research or 0..5).";
                setMode(ctx, m);
                return "aiMode set to " + MODE_NAMES[getMode(ctx)];
            }
            case "aiFullAccess":
                if (b && !isFullAccess(ctx)) {
                    return "Blocked: Enabling Full App Access requires manual toggle inside Aura AI Settings.";
                }
                setFullAccess(ctx, b);
                return "aiFullAccess set to " + b;
            case "aiProtectSecrets":
                if (!b && isProtectSecrets(ctx)) {
                    return "Blocked: Disabling Protect Secret Chats requires manual toggle inside Aura AI Settings.";
                }
                setProtectSecrets(ctx, b);
                return "aiProtectSecrets set to " + b;
            case "aiAutoCompact": setAutoCompact(ctx, b); return "aiAutoCompact set to " + b;
            case "aiMaxSteps": {
                int v = parseIntSafe(val, getMaxSteps(ctx));
                setMaxSteps(ctx, v);
                return "aiMaxSteps set to " + getMaxSteps(ctx);
            }
            default: return "ERROR: Unknown setting key: " + key;
        }
    }

    private static String toolLastWebAppUrls() {
        List<AuraWebAppHelper.WebAppEntry> list = AuraWebAppHelper.getRecentUrls();
        if (list.isEmpty()) return "No Mini App URLs opened in this session yet.";
        StringBuilder sb = new StringBuilder("Recent Mini App URLs:\n");
        for (int i = 0; i < Math.min(5, list.size()); i++) {
            AuraWebAppHelper.WebAppEntry e = list.get(i);
            String initData = AuraWebAppHelper.extractTgWebAppData(e.fullUrl);
            sb.append(i + 1).append(". ").append(e.botTitle).append("\n   URL: ").append(e.fullUrl);
            if (!TextUtils.isEmpty(initData)) {
                sb.append("\n   tgWebAppData: ").append(initData);
            }
            sb.append("\n");
        }
        return sb.toString().trim();
    }

    private static String toolVaultList(Context ctx, String filterGroup) {
        List<AuraVaultManager.AccountRecord> all = AuraVaultManager.loadAccounts(ctx);
        if (all.isEmpty()) return "Account Vault is empty (0 accounts).";
        StringBuilder sb = new StringBuilder("Account Vault (" + all.size() + " total):\n");
        int shown = 0;
        for (AuraVaultManager.AccountRecord a : all) {
            if (!TextUtils.isEmpty(filterGroup) && !filterGroup.equalsIgnoreCase(a.group)) continue;
            shown++;
            sb.append("- ").append(a.getEffectiveTitle())
                    .append(" [id=").append(a.id).append("]")
                    .append(a.activeSlot >= 0 ? (" · ACTIVE Slot " + (a.activeSlot + 1)) : " · Sleeping")
                    .append(!TextUtils.isEmpty(a.group) ? (" · Group: " + a.group) : "")
                    .append(!TextUtils.isEmpty(a.note) ? (" · Note: " + a.note) : "")
                    .append("\n");
            if (shown >= 50) {
                sb.append("... (").append(all.size() - shown).append(" more accounts)");
                break;
            }
        }
        return sb.toString().trim();
    }

    private static String toolVaultNote(Context ctx, String accountId, String note, String group) {
        for (AuraVaultManager.AccountRecord a : AuraVaultManager.loadAccounts(ctx)) {
            if (accountId.equals(a.id)) {
                AuraVaultManager.updateAccountMetadata(
                        ctx,
                        a.id,
                        a.label,
                        !TextUtils.isEmpty(group) ? group : a.group,
                        note != null ? note : a.note,
                        a.pinned
                );
                return "Updated Account Vault metadata for " + a.getEffectiveTitle() + ".";
            }
        }
        return "Account not found in Vault: " + accountId;
    }

    private static String toolVaultMarkDone(Context ctx, String accountId, boolean done) {
        if (TextUtils.isEmpty(accountId)) return "ERROR: Provide accountId.";
        String target = accountId.trim();
        boolean exists = false;
        for (AuraVaultManager.AccountRecord a : AuraVaultManager.loadAccounts(ctx)) {
            if (target.equalsIgnoreCase(a.id)) { exists = true; target = a.id; break; }
        }
        if (!exists) return "ERROR: Account not found in Vault: " + target;
        AuraVaultManager.setDoneToday(ctx, target, done);
        return "Marked " + target + (done ? " done today." : " undone today.");
    }

    private static String toolVaultNextUndone(Context ctx, String group) {
        AuraVaultManager.AccountRecord next = AuraVaultManager.pickNextUndoneAccount(ctx, group);
        if (next == null) return "All matching accounts are marked Done today.";
        if (next.activeSlot >= 0) {
            final int target = next.activeSlot;
            MAIN.post(() -> {
                if (LaunchActivity.instance != null && !LaunchActivity.instance.isFinishing()
                        && (Build.VERSION.SDK_INT < 17 || !LaunchActivity.instance.isDestroyed())) {
                    LaunchActivity.instance.switchToAccount(target, true);
                } else {
                    UserConfig.selectedAccount = target;
                    UserConfig.getInstance(0).saveConfig(false);
                }
            });
            return "Switched to next undone account: " + next.getEffectiveTitle() + " (Slot " + (next.activeSlot + 1) + ").";
        }
        return toolVaultSwitch(ctx, next.id, AuraVaultManager.pickTargetSlot(ctx));
    }

    private static String toolVaultBatchGroup(Context ctx, JSONArray idsArr, String group) {
        if (idsArr == null || idsArr.length() == 0) return "ERROR: Provide non-empty accountIds array.";
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (int i = 0; i < idsArr.length(); i++) {
            if (idsArr.isNull(i)) continue;
            String s = idsArr.optString(i, "").trim();
            if (!s.isEmpty()) ids.add(s);
        }
        int n = AuraVaultManager.batchMoveGroup(ctx, ids, group);
        return "Moved " + n + " account(s) to group '" + group + "'.";
    }

    private static String toolCleanCache(Context ctx, boolean cleanNow) {
        if (!cleanNow) {
            long total = AuraCacheManager.getTotalManagedCacheBytes(ctx);
            long web = AuraCacheManager.getWebViewCacheBytes(ctx);
            long db = AuraCacheManager.getSleepingDbBytes(ctx);
            return "Managed cache: " + AuraCacheManager.formatBytes(total)
                    + " (WebView: " + AuraCacheManager.formatBytes(web)
                    + ", Sleeping DBs: " + AuraCacheManager.formatBytes(db)
                    + "). AI workspace is strictly protected. Pass cleanNow=true to clean.";
        }
        long freed = AuraCacheManager.runAutoCleanupSync(ctx, true);
        return "Cleanup complete (AI workspace untouched). Freed " + AuraCacheManager.formatBytes(freed) + ".";
    }

    private static String toolOpenApp(Context ctx, String target, String queryOrUrl) {
        try {
            String url;
            switch (target.toLowerCase(Locale.US)) {
                case "youtube":
                    url = queryOrUrl.startsWith("http") ? queryOrUrl : ("https://www.youtube.com/results?search_query=" + Uri.encode(queryOrUrl));
                    break;
                case "colab":
                    url = "https://colab.research.google.com/";
                    break;
                case "cloudshell":
                    url = "https://shell.cloud.google.com/";
                    break;
                case "drive":
                    url = "https://drive.google.com/";
                    break;
                default:
                    url = queryOrUrl.startsWith("http") ? queryOrUrl : ("https://www.google.com/search?q=" + Uri.encode(queryOrUrl));
                    break;
            }
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.getApplicationContext().startActivity(intent);
            return "Opened " + url;
        } catch (Throwable e) {
            return "Could not open app/URL: " + AuraUiHelper.friendlyNetworkError(e, "No compatible app available.");
        }
    }

    // ---- Instant Offline Slash Commands ----
    private static String toolMcpSearch(String query, String source) {
        String src = TextUtils.isEmpty(source) ? "all" : source.trim().toLowerCase(Locale.US);
        StringBuilder sb = new StringBuilder();
        if ("all".equals(src) || "catalog".equals(src)) {
            List<AuraStoreCatalog.CatalogItem> cats = AuraStoreCatalog.searchMcpCatalog(query);
            sb.append("Curated Official MCP Catalog (").append(cats.size()).append("):\n");
            int lim = Math.min(20, cats.size());
            for (int i = 0; i < lim; i++) {
                AuraStoreCatalog.CatalogItem ci = cats.get(i);
                sb.append("- ").append(ci.title).append(" [").append(ci.badgeText).append("] — ").append(ci.endpointOrFile)
                        .append("\n  ").append(ci.description).append("\n");
            }
            if (cats.size() > lim) sb.append("... (").append(cats.size() - lim).append(" more; pass narrower query)\n");
            if (cats.isEmpty()) sb.append("(none matched catalog)\n");
        }
        if ("all".equals(src) || "registry".equals(src)) {
            try {
                List<AuraMcpClient.RegistryItem> regs = AuraMcpClient.searchOfficialRegistrySync(query, 15);
                if (sb.length() > 0) sb.append("\n");
                sb.append("Official MCP Registry · Remote HTTP/SSE (").append(regs.size()).append("):\n");
                for (AuraMcpClient.RegistryItem ri : regs) {
                    sb.append("- ").append(ri.title).append(" [").append(ri.transportType.toUpperCase(Locale.US))
                            .append(" v").append(ri.version).append("] — ").append(ri.remoteUrl)
                            .append("\n  ").append(ri.description).append("\n");
                }
                if (regs.isEmpty()) sb.append("(no remote HTTP/SSE matches)\n");
            } catch (Throwable e) {
                if (sb.length() > 0) sb.append("\n");
                sb.append("Official MCP Registry unavailable: ").append(AuraUiHelper.friendlyNetworkError(e, "Please check your connection.")).append("\n");
            }
        }
        return sb.toString().trim();
    }

    private static String toolMcpConnect(Context ctx, JSONObject args) {
        String configJson = optStr(args, "configJson", "").trim();
        if (!TextUtils.isEmpty(configJson)) {
            AuraMcpClient.ParsedMcpImport parsed = AuraMcpClient.parseMcpImportInput(configJson);
            if (!TextUtils.isEmpty(parsed.error)) {
                return "MCP_ERROR: " + parsed.error;
            }
            if (parsed.servers.isEmpty()) {
                return "ERROR: No remote http/https MCP servers found."
                        + (!parsed.skippedStdio.isEmpty() ? (" Skipped desktop stdio: " + TextUtils.join(", ", parsed.skippedStdio)) : "");
            }
            StringBuilder sb = new StringBuilder();
            int okCnt = 0;
            int blockedCnt = 0;
            for (AuraMcpClient.McpServer s : parsed.servers) {
                if (AuraMcpClient.isBlockedSelfMcpUrl(s.url) || !AuraCloudBrowserEngine.isSafePublicUrlResolved(s.url)) {
                    blockedCnt++;
                    sb.append("[BLOCKED] ").append(s.name).append(": Only public internet http(s) MCP URLs are allowed.\n");
                    continue;
                }
                AuraMcpClient.upsertServer(ctx, s);
                String status = AuraMcpClient.discoverToolsSync(ctx, s);
                if (status.startsWith("Connected")) okCnt++;
                sb.append(status.startsWith("Connected") ? "[OK] " : "[WARN] ")
                        .append(s.name).append(": ").append(status);
                if (status.contains("401") || status.contains("403")) {
                    sb.append(" (open Aura Store -> Connectors to sign in with Browser OAuth or paste API key)");
                }
                sb.append("\n");
            }
            if (!parsed.skippedStdio.isEmpty()) {
                sb.append("Skipped desktop stdio: ").append(TextUtils.join(", ", parsed.skippedStdio)).append("\n");
            }
            if (okCnt == 0 && blockedCnt == parsed.servers.size()) {
                return "Blocked: Only public internet http(s) MCP URLs are allowed.\n" + sb.toString().trim();
            }
            return "Connected " + okCnt + "/" + parsed.servers.size() + " imported MCP connector(s):\n" + sb.toString().trim();
        }

        String rawUrl = optStr(args, "url", "").trim();
        String name = optStr(args, "name", "").trim();
        if (TextUtils.isEmpty(rawUrl) && TextUtils.isEmpty(name)) {
            String nameOrUrl = optStr(args, "nameOrUrl", "").trim();
            if (nameOrUrl.startsWith("http://") || nameOrUrl.startsWith("https://")) {
                rawUrl = nameOrUrl;
            } else if (!nameOrUrl.isEmpty()) {
                name = nameOrUrl;
            }
        }
        AuraStoreCatalog.CatalogItem catMatch = null;
        if (TextUtils.isEmpty(rawUrl) && !TextUtils.isEmpty(name)) {
            List<AuraStoreCatalog.CatalogItem> matches = AuraStoreCatalog.searchMcpCatalog(name);
            if (!matches.isEmpty()) {
                catMatch = matches.get(0);
                for (AuraStoreCatalog.CatalogItem ci : matches) {
                    if (ci.title.equalsIgnoreCase(name) || ci.id.equalsIgnoreCase(name)) {
                        catMatch = ci;
                        break;
                    }
                }
                rawUrl = catMatch.endpointOrFile;
                name = catMatch.title;
            }
        }
        if (TextUtils.isEmpty(rawUrl)) {
            return "ERROR: Provide url, configJson, or a catalog MCP name (call mcp_search first).";
        }
        if (catMatch == null) {
            String normTarget = AuraMcpClient.normalizeServerUrl(rawUrl);
            for (AuraStoreCatalog.CatalogItem ci : AuraStoreCatalog.searchMcpCatalog("")) {
                if (normTarget.equals(AuraMcpClient.normalizeServerUrl(ci.endpointOrFile))) {
                    catMatch = ci;
                    break;
                }
            }
        }
        if (AuraMcpClient.isBlockedSelfMcpUrl(rawUrl) || !AuraCloudBrowserEngine.isSafePublicUrlResolved(rawUrl)) {
            return "Blocked: Only public internet http(s) MCP URLs are allowed.";
        }
        AuraMcpClient.McpServer s = new AuraMcpClient.McpServer();
        s.id = java.util.UUID.randomUUID().toString();
        s.url = (catMatch != null && !rawUrl.contains("?")) ? catMatch.endpointOrFile : rawUrl;
        s.name = !TextUtils.isEmpty(name) ? name : (catMatch != null ? catMatch.title : AuraMcpClient.humanizeUrlName(s.url));
        s.description = catMatch != null ? catMatch.description : "";
        s.category = catMatch != null ? catMatch.category : "";
        s.accentColor = catMatch != null ? catMatch.accentColor : 0xFF2563EB;
        String tr = optStr(args, "transport", "auto").trim().toLowerCase(Locale.US);
        s.transport = ("http".equals(tr) || "sse".equals(tr)) ? tr : "auto";
        String tok = optStr(args, "authToken", "").trim();
        String hdr = optStr(args, "headerName", "").trim();
        if (!TextUtils.isEmpty(tok)) {
            s.authToken = tok;
            s.customHeaderName = hdr;
            s.authType = TextUtils.isEmpty(hdr) || "Authorization".equalsIgnoreCase(hdr) ? "bearer" : "header";
        } else if (catMatch != null && !TextUtils.isEmpty(catMatch.headerName)) {
            s.customHeaderName = catMatch.headerName;
        }
        JSONObject extraObj = args.optJSONObject("headers");
        if (extraObj != null) {
            java.util.Iterator<String> keys = extraObj.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                String v = extraObj.isNull(k) ? "" : extraObj.optString(k, "").trim();
                if (!TextUtils.isEmpty(k) && !TextUtils.isEmpty(v)) {
                    if ("Authorization".equalsIgnoreCase(k) && TextUtils.isEmpty(s.authToken)) {
                        boolean looksBearer = !v.contains(" ") || v.regionMatches(true, 0, "Bearer ", 0, 7);
                        if (looksBearer) {
                            s.authType = "bearer";
                            s.authToken = v.regionMatches(true, 0, "Bearer ", 0, 7) ? v.substring(7).trim() : v;
                        } else {
                            s.authType = "header";
                            s.customHeaderName = "Authorization";
                            s.authToken = v;
                        }
                    } else {
                        s.extraHeaders.put(k.trim(), v);
                    }
                }
            }
        }
        if (TextUtils.isEmpty(s.authToken) && !s.extraHeaders.isEmpty()) {
            java.util.Iterator<java.util.Map.Entry<String, String>> it = s.extraHeaders.entrySet().iterator();
            java.util.Map.Entry<String, String> first = it.next();
            s.authType = "header";
            s.customHeaderName = first.getKey();
            s.authToken = first.getValue();
            it.remove();
        }
        s.enabled = true;
        AuraMcpClient.upsertServer(ctx, s);
        String status = AuraMcpClient.discoverToolsSync(ctx, s);
        StringBuilder out = new StringBuilder();
        out.append(s.name).append(" -> ").append(status);
        if (!s.tools.isEmpty()) {
            out.append("\nTools: ");
            for (int i = 0; i < Math.min(12, s.tools.size()); i++) {
                if (i > 0) out.append(", ");
                out.append(s.tools.get(i).name);
            }
            if (s.tools.size() > 12) out.append(" (+").append(s.tools.size() - 12).append(" more)");
        } else if (status.contains("401") || status.contains("403")) {
            out.append("\nSign-in required: open Aura Store -> Connectors -> tap ").append(s.name)
                    .append(" to authenticate with Browser OAuth 2.1 or paste an API key.");
        }
        return out.toString();
    }

    private static String checkMcpBackgroundBlocked(Context ctx, String serverName) {
        if (!Boolean.TRUE.equals(IN_LOOP_EXEC.get())) return null;
        AuraMcpClient.McpServer srv = AuraMcpClient.findEnabledServer(ctx, serverName);
        if (srv != null && !srv.allowBackground) {
            return "ERROR: Background automations are blocked for " + srv.name + " in Aura Store Permissions.";
        }
        return null;
    }

    private static String toolMcpManage(Context ctx, String action, String serverRef) {
        String act = action != null ? action.trim().toLowerCase(Locale.US) : "";
        String ref = serverRef != null ? serverRef.trim().toLowerCase(Locale.US) : "";
        if (TextUtils.isEmpty(ref)) return "ERROR: Provide server name or id.";
        List<AuraMcpClient.McpServer> all = AuraMcpClient.loadServers(ctx);
        AuraMcpClient.McpServer target = null;
        for (AuraMcpClient.McpServer s : all) {
            if (s.id.equalsIgnoreCase(ref) || s.name.equalsIgnoreCase(ref) || AuraMcpClient.sanitize(s.name).equalsIgnoreCase(ref)) {
                target = s;
                break;
            }
        }
        if (target == null) {
            for (AuraMcpClient.McpServer s : all) {
                if (s.name.toLowerCase(Locale.US).contains(ref) || (s.url != null && s.url.toLowerCase(Locale.US).contains(ref))) {
                    target = s;
                    break;
                }
            }
        }
        if (target == null) return "MCP_ERROR: Server not found matching '" + serverRef + "'.";
        if ("enable".equals(act)) {
            target.enabled = true;
            AuraMcpClient.upsertServer(ctx, target);
            return "Enabled MCP connector: " + target.name;
        }
        if ("disable".equals(act) || "pause".equals(act)) {
            target.enabled = false;
            AuraMcpClient.upsertServer(ctx, target);
            return "Paused MCP connector: " + target.name;
        }
        if ("refresh".equals(act) || "test".equals(act)) {
            return target.name + ": " + AuraMcpClient.discoverToolsSync(ctx, target);
        }
        if ("remove".equals(act) || "delete".equals(act)) {
            AuraMcpClient.deleteServer(ctx, target.id);
            return "Removed MCP connector: " + target.name;
        }
        return "ERROR: Unknown action '" + act + "'. Use enable, disable, refresh, or remove.";
    }

    private static String handleSlashCommand(Context ctx, int account, String sessionId, String cmd, AtomicBoolean cancelled) {
        String lower = cmd.toLowerCase(Locale.US);
        if (lower.equals("/help")) {
            return "Aura AI Commands (work offline too):\n"
                    + "/mcp — manage MCP connectors (search, add, import, test, rm)\n"
                    + "/chats — list recent chats\n"
                    + "/unread — list unread chats\n"
                    + "/vault — show Account Vault status\n"
                    + "/clean — run smart cache cleanup\n"
                    + "/memory — view Hermes MEMORY.md & USER.md\n"
                    + "/remember <fact> — save to memory\n"
                    + "/forget <word> — forget memory item\n"
                    + "/skills — list installed skills\n"
                    + "/projects — list Mini App / Web projects\n"
                    + "/loops — list scheduled /loop automations & recent logs\n"
                    + "/loop add <mins> <name> | <prompt> — schedule headless AI task (min 5m)\n"
                    + "/loop run <id_or_name> — execute a loop immediately\n"
                    + "/loop del <id_or_name> — delete a loop\n"
                    + "/loop logs — view loop execution logs\n"
                    + "/imagine <prompt> — generate free AI image (Flux)\n"
                    + "/compact — smart-compress AI context (saves ~75% tokens)\n"
                    + "/search <query> — search messages across AI chat sessions\n"
                    + "/context — show live token usage & budget\n"
                    + "/fork — branch current chat into a new session\n"
                    + "/export — export current chat to Markdown\n"
                    + "/diff — show latest workspace file undo status\n"
                    + "/shell <cmd> — run local shell command\n"
                    + "/undo — undo last AI file edit\n"
                    + "/mode <auto|plan|build|chat|telegram|research> — switch AI mode\n"
                    + "/team <on|off> — toggle Multi-Agent Team mode\n"
                    + "/ws <name> — switch active project workspace\n"
                    + "/model — show active AI router & keys info\n"
                    + "/new — start a fresh chat session\n"
                    + "/clear — clear current chat\n"
                    + "Tip: Type @projects/general/index.html to inject any workspace file!";
        }
        if (lower.equals("/mcp")) {
            return AuraMcpClient.formatServersSummary(ctx, "", "")
                    + "\n\nCommands:\n/mcp search <query>\n/mcp add <url>  or  /mcp add <name> <url>\n/mcp import <mcpServers JSON>\n/mcp test\n/mcp rm <name>";
        }
        if (lower.startsWith("/mcp ")) {
            String rest = cmd.substring(5).trim();
            String rl = rest.toLowerCase(Locale.US);
            if (rl.equals("help") || rl.equals("list")) {
                return AuraMcpClient.formatServersSummary(ctx, "", "")
                        + "\n\nCommands:\n/mcp search <query>\n/mcp add <url>  or  /mcp add <name> <url>\n/mcp import <mcpServers JSON>\n/mcp test\n/mcp rm <name>";
            }
            if (rl.equals("test") || rl.equals("refresh")) {
                return AuraMcpClient.testAllServersSync(ctx);
            }
            if (rl.startsWith("search ")) {
                return toolMcpSearch(rest.substring(7).trim(), "all");
            }
            if (rl.startsWith("import ")) {
                try {
                    return toolMcpConnect(ctx, new JSONObject().put("configJson", rest.substring(7).trim()));
                } catch (Throwable e) {
                    return "MCP_ERROR: " + AuraUiHelper.friendlyNetworkError(e, "Invalid MCP input");
                }
            }
            if (rl.startsWith("add ")) {
                String spec = rest.substring(4).trim();
                String sl = spec.toLowerCase(Locale.US);
                try {
                    JSONObject j = new JSONObject();
                    if (spec.contains("--") || sl.contains("claude mcp") || sl.startsWith("npx ")) {
                        j.put("configJson", spec);
                    } else {
                        String[] parts = spec.split("\\s+", 2);
                        if (parts.length == 2 && (parts[1].startsWith("http://") || parts[1].startsWith("https://"))) {
                            j.put("name", parts[0]).put("url", parts[1]);
                        } else if (spec.startsWith("http://") || spec.startsWith("https://")) {
                            j.put("url", spec);
                        } else {
                            j.put("name", spec);
                        }
                    }
                    return toolMcpConnect(ctx, j);
                } catch (Throwable e) {
                    return "MCP_ERROR: " + AuraUiHelper.friendlyNetworkError(e, "Invalid MCP input");
                }
            }
            if (rl.startsWith("rm ") || rl.startsWith("del ") || rl.startsWith("remove ")) {
                String target = rest.substring(rest.indexOf(' ') + 1).trim();
                return toolMcpManage(ctx, "remove", target);
            }
            return AuraMcpClient.formatServersSummary(ctx, rest, "");
        }
        if (lower.equals("/loops") || lower.equals("/loop")) {
            List<AuraAiWorkspace.LoopTask> loops = AuraAiWorkspace.loadLoops(ctx);
            StringBuilder sb = new StringBuilder();
            if (loops.isEmpty()) {
                sb.append("No scheduled /loop automations yet.\n");
            } else {
                sb.append("Scheduled Automations (").append(loops.size()).append("):\n");
                for (AuraAiWorkspace.LoopTask t : loops) {
                    sb.append("- [").append(t.id).append("]")
                            .append(!TextUtils.isEmpty(t.name) ? (" (" + t.name + ")") : "")
                            .append(" every ").append(t.intervalMinutes).append("m")
                            .append(t.enabled ? " · ON" : " · OFF")
                            .append(" · runs=").append(t.runCount)
                            .append(!TextUtils.isEmpty(t.lastRunStatus) ? (" (" + t.lastRunStatus + ")") : "")
                            .append(": ").append(t.prompt).append("\n");
                }
            }
            sb.append("\nUsage:\n/loop add <mins> <prompt>\n/loop run <id_or_prefix>\n/loop del <id>\n/loop logs\n");
            String logs = AuraAiWorkspace.readLoopLogs(ctx, 10);
            if (!TextUtils.isEmpty(logs) && !logs.startsWith("No ")) {
                sb.append("\nRecent Logs:\n").append(logs);
            }
            return sb.toString().trim();
        }
        if (lower.startsWith("/loop ")) {
            String rest = cmd.substring(6).trim();
            String restLower = rest.toLowerCase(Locale.US);
            if (restLower.equals("logs")) {
                return AuraAiWorkspace.readLoopLogs(ctx, 25);
            }
            if (restLower.startsWith("add ")) {
                String spec = rest.substring(4).trim();
                String[] parts = spec.split("\\s+", 2);
                int mins = 60;
                String promptPart = spec;
                if (parts.length == 2 && parts[0].matches("\\d+")) {
                    try {
                        mins = Math.max(5, Math.min(10080, Integer.parseInt(parts[0])));
                    } catch (NumberFormatException ignore) {
                        mins = 10080;
                    }
                    promptPart = parts[1].trim();
                }
                int bar = promptPart.indexOf('|');
                String loopName = "";
                if (bar > 0 && bar + 1 < promptPart.length()) {
                    String prefix = promptPart.substring(0, bar).trim();
                    if (!prefix.isEmpty() && !prefix.matches(".*\\s.*")) {
                        loopName = prefix;
                        promptPart = promptPart.substring(bar + 1).trim();
                    }
                }
                if (TextUtils.isEmpty(promptPart)) return "Usage: /loop add <mins> <name> | <prompt>";
                AuraAiWorkspace.LoopTask t = AuraAiWorkspace.addLoop(ctx, loopName, promptPart, mins, AuraAiWorkspace.getActiveWorkspace(ctx), true);
                return "Scheduled " + t.id + (!TextUtils.isEmpty(t.name) ? (" (" + t.name + ")") : "") + " every " + t.intervalMinutes + " min (" + t.workspace + "): " + t.prompt;
            }
            if (restLower.startsWith("run ")) {
                return runSpecificLoopSync(ctx, rest.substring(4).trim(), cancelled);
            }
            if (restLower.startsWith("del ") || restLower.startsWith("rm ") || restLower.startsWith("delete ")) {
                String target = rest.substring(rest.indexOf(' ') + 1).trim();
                int removed = AuraAiWorkspace.deleteLoopsMatching(ctx, target);
                return removed > 0 ? ("Deleted " + removed + " automation(s) matching '" + target + "'.") : ("Loop not found: " + target);
            }
            return "Usage: /loop [add <mins> <prompt> | run <id> | del <id> | logs]";
        }
        if (lower.equals("/context") || lower.equals("/cost")) return buildContextReport(ctx, sessionId);
        if (lower.equals("/fork")) {
            String forked = forkSession(ctx, sessionId);
            return "Forked current session into new branch: " + forked + ". Reopen Sessions to switch back anytime.";
        }
        if (lower.equals("/export")) {
            try {
                File f = exportSessionMarkdown(ctx, sessionId);
                return "Exported Markdown (" + AuraCacheManager.formatBytes(f.length()) + "): " + f.getName() + " in cache/. Tap '+' -> Export Chat (.md) to share.";
            } catch (Throwable e) {
                return "ERROR: " + AuraUiHelper.friendlyNetworkError(e, "Could not export chat.");
            }
        }
        if (lower.equals("/diff")) {
            String last = AuraAiWorkspace.getLastUndoRelPath(ctx);
            return TextUtils.isEmpty(last)
                    ? "No recent workspace edits to diff yet."
                    : ("Latest edited file with Undo snapshot ready: " + last + "\nUse /undo to revert it.");
        }
        if (lower.equals("/chats")) return toolListChats(ctx, account, 15, false);
        if (lower.equals("/unread")) return toolListChats(ctx, account, 15, true);
        if (lower.equals("/vault")) return toolVaultList(ctx, "");
        if (lower.equals("/clean")) return toolCleanCache(ctx, true);
        if (lower.equals("/memory")) return AuraAiWorkspace.readWorkspaceMemory(ctx, AuraAiWorkspace.getActiveWorkspace(ctx));
        if (lower.startsWith("/remember ")) return AuraAiWorkspace.appendWorkspaceMemory(ctx, AuraAiWorkspace.getActiveWorkspace(ctx), "MEMORY.md", cmd.substring(10).trim());
        if (lower.startsWith("/forget ")) return AuraAiWorkspace.forgetWorkspaceMemory(ctx, AuraAiWorkspace.getActiveWorkspace(ctx), cmd.substring(8).trim());
        if (lower.equals("/undo")) return AuraAiWorkspace.undoLastEdit(ctx);
        if (lower.equals("/new")) {
            String newId = createNewSession(ctx);
            return "Started a new chat session (" + newId + ").";
        }
        if (lower.equals("/clear") || lower.equals("/reset")) {
            clearSession(ctx, sessionId);
            return "Conversation cleared. Saved Hermes memories and skills are kept.";
        }
        if (lower.startsWith("/mode")) {
            String arg = cmd.length() > 5 ? cmd.substring(5).trim().toLowerCase(Locale.US) : "";
            if (arg.isEmpty()) return "Current mode: " + MODE_NAMES[getMode(ctx)] + "\nUsage: /mode <auto|plan|build|chat|telegram|research>";
            int nm = -1;
            if ("auto".equals(arg)) nm = MODE_AUTO;
            else if ("plan".equals(arg)) nm = MODE_PLAN;
            else if ("build".equals(arg)) nm = MODE_BUILD;
            else if ("chat".equals(arg)) nm = MODE_CHAT;
            else if ("telegram".equals(arg)) nm = MODE_TELEGRAM;
            else if ("research".equals(arg)) nm = MODE_RESEARCH;
            if (nm < 0) return "Unknown mode '" + arg + "'. Use: auto, plan, build, chat, telegram, research.";
            setMode(ctx, nm);
            return "AI Mode switched to " + MODE_NAMES[nm] + ".";
        }
        if (lower.startsWith("/team")) {
            String arg = cmd.length() > 5 ? cmd.substring(5).trim().toLowerCase(Locale.US) : "";
            if ("on".equals(arg) || "always".equals(arg) || "true".equals(arg) || "1".equals(arg)) {
                AuraAiTeam.setTeamMode(ctx, "always".equals(arg) ? AuraAiTeam.TEAM_ALWAYS : AuraAiTeam.TEAM_AUTO);
                return "Multi-Agent Team Mode set to " + AuraAiTeam.getModeLabel(ctx) + ".";
            } else if ("off".equals(arg) || "single".equals(arg) || "false".equals(arg) || "0".equals(arg)) {
                AuraAiTeam.setTeamMode(ctx, AuraAiTeam.TEAM_SINGLE);
                return "Multi-Agent Team Mode set to Single Model Only.";
            } else if ("auto".equals(arg)) {
                AuraAiTeam.setTeamMode(ctx, AuraAiTeam.TEAM_AUTO);
                return "Multi-Agent Team Mode set to Auto Team.";
            }
            return "Team Mode is currently " + AuraAiTeam.getModeLabel(ctx) + ". Usage: /team <auto|always|single>";
        }
        if (lower.startsWith("/ws")) {
            String arg = cmd.length() > 3 ? cmd.substring(3).trim() : "";
            if (arg.isEmpty()) return "Active workspace: " + AuraAiWorkspace.getActiveWorkspace(ctx) + "\nUsage: /ws <name>";
            String clean = AuraAiWorkspace.sanitizeWorkspaceName(arg);
            AuraAiWorkspace.setActiveWorkspace(ctx, clean);
            return "Switched active workspace to '" + clean + "'.";
        }
        if (lower.equals("/model") || lower.equals("/models")) {
            List<AuraAiKeyRouter.KeyEntry> ks = AuraAiKeyRouter.loadKeys(ctx);
            int enabled = 0;
            String firstLabel = "Built-in Free AI (Cloudflare · Llama 3.3)";
            for (AuraAiKeyRouter.KeyEntry ke : ks) {
                if (ke.enabled) {
                    if (enabled == 0) firstLabel = ke.displayName() + " · " + AuraAiKeyRouter.prettyModelName(ke.model);
                    enabled++;
                }
            }
            if (enabled == 0) {
                return "Active: Built-in Free AI (Cloudflare · Llama 3.3)\nCustom keys: 0/" + ks.size() + "\nMode: " + MODE_NAMES[getMode(ctx)];
            }
            return "Enabled AI keys: " + enabled + "/" + ks.size() + "\nPrimary: " + firstLabel + "\nMode: " + MODE_NAMES[getMode(ctx)];
        }
        if (lower.equals("/skills")) {
            StringBuilder sb = new StringBuilder("Hermes Skills:\n");
            for (File f : AuraAiWorkspace.listSkillFiles(ctx)) {
                sb.append("- ").append(f.getName()).append(AuraAiWorkspace.isSkillEnabled(ctx, f.getName()) ? " (ON)" : " (OFF)").append("\n");
            }
            return sb.toString().trim();
        }
        if (lower.equals("/projects")) {
            List<File> projs = AuraAiWorkspace.listProjects(ctx);
            if (projs.isEmpty()) return "No Mini App / website projects yet. Ask Aura AI to build one!";
            StringBuilder sb = new StringBuilder("Workspace Projects:\n");
            for (File p : projs) sb.append("- projects/").append(p.getName()).append("\n");
            return sb.toString().trim();
        }
        if (lower.startsWith("/shell ")) {
            return AuraVpsManager.execLocalShell(ctx, cmd.substring(7).trim(), 45, cancelled);
        }
        return null; // Not a local slash command -> pass to AI model
    }

    private static String stripToolTags(String text) {
        if (text == null) return "";
        String noThink = splitThinkBlocks(text)[1];
        String stripped = TOOL_PATTERN.matcher(noThink).replaceAll("");
        int unclosed = stripped.toLowerCase(Locale.US).indexOf("<tool_call");
        if (unclosed >= 0) stripped = stripped.substring(0, unclosed);
        return stripped.trim();
    }

    private static void postStatus(RunCallback cb, String s) {
        if (cb == null) return;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            cb.onStatus(s);
        } else {
            MAIN.post(() -> cb.onStatus(s));
        }
    }

    private static void postStream(RunCallback cb, String s) {
        if (cb == null) return;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            cb.onStreamText(s);
        } else {
            MAIN.post(() -> cb.onStreamText(s));
        }
    }

    private static void finish(RunCallback cb, UiMessage m) {
        if (cb != null) MAIN.post(() -> cb.onFinished(m));
    }
}
