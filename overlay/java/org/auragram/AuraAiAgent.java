package org.auragram;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.SQLite.SQLiteCursor;
import org.telegram.SQLite.SQLiteDatabase;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.ChatObject;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.MessagesStorage;
import org.telegram.messenger.SendMessagesHelper;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.browser.Browser;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.NativeByteBuffer;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.LaunchActivity;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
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
 * - 25+ native Telegram, AuraGram, Shell, File, Web, Preview, Memory, Skill, Loop, MCP & Plugin tools
 * - Real-time streaming, live step trace, file diffs & 1-tap undo, smart context compaction, multi-session storage
 * - 0 MB background RAM when idle (single lazy thread, zero background daemon)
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
            "Smart Plan + Build merged",
            "Read-only architect (no edits/sends)",
            "Full autonomous execution",
            "Fast pure streaming chat",
            "Telegram & Vault manager",
            "Deep web & MCP research"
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
            m.id = o.optString("id", UUID.randomUUID().toString());
            m.role = o.optString("role", "assistant");
            m.text = o.optString("text", "");
            m.trace = o.optString("trace", "");
            m.meta = o.optString("meta", "");
            m.previewRelPath = o.optString("previewRelPath", "");
            m.pendingActionJson = o.optString("pendingActionJson", "");
            m.pendingActionSummary = o.optString("pendingActionSummary", "");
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

    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor();
    private static final ExecutorService LOOP_EXEC = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Pattern TOOL_PATTERN = Pattern.compile("<tool_call>\\s*(?:```(?:json)?\\s*)?(\\{.*?\\})(?:\\s*```)?\\s*</tool_call>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern FILE_MENTION_PATTERN = Pattern.compile("@([a-zA-Z0-9_./-]+\\.[a-zA-Z0-9]{1,8})");
    public static final int AUTO_COMPRESS_TOKEN_THRESHOLD = 9000;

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
        List<UiMessage> list = new ArrayList<>();
        String ws = AuraAiWorkspace.getActiveWorkspace(ctx);
        File f = new File(AuraAiWorkspace.getWorkspaceSessionsDir(ctx, ws), sessionId + ".json");
        if (!f.exists()) return list;
        try {
            JSONArray arr = new JSONArray(AuraAiWorkspace.readTextRaw(f, 524_288));
            for (int i = 0; i < arr.length(); i++) {
                list.add(UiMessage.fromJson(arr.getJSONObject(i)));
            }
        } catch (Throwable ignore) {
        }
        return list;
    }

    public static void saveMessages(Context ctx, String sessionId, List<UiMessage> list) {
        try {
            String ws = AuraAiWorkspace.getActiveWorkspace(ctx);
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
        List<UiMessage> history = loadMessages(ctx, sessionId);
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
            AuraAiKeyRouter.CompletionResult res = AuraAiKeyRouter.complete(ctx, req, AuraAiKeyRouter.TIER_FAST, false, null, null);
            if (res.ok && !TextUtils.isEmpty(res.text)) {
                compressedSummary = res.text.trim();
            }
        } catch (Throwable ignore) {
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
        saveMessages(ctx, sessionId, compacted);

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
        while (m.find() && count < 3) {
            String rel = m.group(1);
            try {
                File f = AuraAiWorkspace.resolveSafe(ctx, rel);
                if (f.exists() && f.isFile()) {
                    String content = AuraAiWorkspace.readTextRaw(f, 6144);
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
                // 1. Instant local & OpenCode slash commands
                String trimmed = userText != null ? userText.trim() : "";
                if (trimmed.equalsIgnoreCase("/compact")) {
                    String summary = compactSessionNow(ctx, sessionId, 4, cb);
                    reply.text = summary;
                    reply.meta = "Context Compressor";
                    finish(cb, reply);
                    return;
                }
                if (trimmed.toLowerCase(Locale.US).startsWith("/imagine ")) {
                    String imgPrompt = trimmed.substring(9).trim();
                    postStatus(cb, "Generating free image (Cloudflare Flux 1 Schnell)...");
                    String imgRes = AuraAiKeyRouter.generateCloudflareImage(ctx, imgPrompt);
                    if (imgRes.startsWith("ERROR:")) {
                        reply.text = imgRes;
                        reply.meta = "Flux Image Error";
                    } else {
                        reply.text = "Generated image saved to `" + imgRes + "`.\nTap Open Live Preview below to view it.";
                        reply.previewRelPath = "projects/images/index.html";
                        reply.meta = "Flux 1 Schnell · Free";
                    }
                    finish(cb, reply);
                    return;
                }
                if (trimmed.startsWith("/")) {
                    String localRes = handleSlashCommand(ctx, currentAccount, sessionId, trimmed);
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
                    List<UiMessage> curHist = loadMessages(ctx, sessionId);
                    if (curHist.size() > 14 || estimateHistoryTokens(curHist) > AUTO_COMPRESS_TOKEN_THRESHOLD) {
                        compactSessionNow(ctx, sessionId, 6, cb);
                    }
                }
                String effectivePrompt = expandFileMentions(ctx, userText);

                // 2. Automatic Multi-Model AI Team (Lovable / Replit style — zero /swarm commands needed!)
                if (AuraAiTeam.shouldActivateTeam(ctx, mode, effectivePrompt, !TextUtils.isEmpty(attachedImageBase64))) {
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

                List<AuraAiKeyRouter.ChatMsg> convo = buildPromptConversation(ctx, sessionId, mode, userText, effectivePrompt, attachedImageBase64, attachedImageMime);
                StringBuilder traceBuf = new StringBuilder();
                int toolCount = 0;
                long totalLatency = 0;
                String lastKeyUsed = "";
                String lastModelUsed = "";
                String lastToolSignature = "";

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
                                if (acc == null) return;
                                String trimmedAcc = acc.trim();
                                if (trimmedAcc.isEmpty()) return;
                                int tagIdx = acc.indexOf("<tool_call");
                                if (tagIdx == 0 || (trimmedAcc.startsWith("<") && trimmedAcc.length() < 16)) {
                                    return;
                                }
                                String visible = tagIdx > 0 ? acc.substring(0, tagIdx).trim() : acc;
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
                    String raw = res.text;

                    // Check if model requested a tool call (skip in pure Chat mode)
                    Matcher m = (mode == MODE_CHAT) ? null : TOOL_PATTERN.matcher(raw);
                    if (m != null && m.find()) {
                        String jsonStr = m.group(1);
                        JSONObject callObj;
                        try {
                            callObj = new JSONObject(jsonStr);
                        } catch (Throwable parseErr) {
                            convo.add(new AuraAiKeyRouter.ChatMsg("assistant", raw));
                            convo.add(new AuraAiKeyRouter.ChatMsg("user", "Tool JSON parse error: " + parseErr.getMessage() + ". Please output valid JSON inside <tool_call>...</tool_call> or give your final answer."));
                            continue;
                        }
                        String toolName = callObj.optString("name", "").trim();
                        JSONObject toolArgs = callObj.optJSONObject("args");
                        if (toolArgs == null) toolArgs = new JSONObject();

                        // Plan Mode strict read-only guardrail
                        if (mode == MODE_PLAN && isMutatingTool(toolName)) {
                            convo.add(new AuraAiKeyRouter.ChatMsg("assistant", raw));
                            convo.add(new AuraAiKeyRouter.ChatMsg("user", "[PLAN MODE] Tool '" + toolName + "' is write/send blocked in Plan Mode. Summarize your plan for the user to approve instead."));
                            traceBuf.append("Step ").append(step).append(" [blocked in Plan Mode]: ").append(toolName).append("\n");
                            continue;
                        }

                        // Duplicate tool-call loop breaker (protects free API quotas)
                        String sig = toolName + "::" + toolArgs.toString();
                        if (sig.equals(lastToolSignature)) {
                            convo.add(new AuraAiKeyRouter.ChatMsg("assistant", raw));
                            convo.add(new AuraAiKeyRouter.ChatMsg("user", "[LOOP GUARD] You already called '" + toolName + "' with identical arguments. Give your final answer to the user now."));
                            traceBuf.append("Step ").append(step).append(" [loop guard]: skipped duplicate ").append(toolName).append("\n");
                            continue;
                        }
                        lastToolSignature = sig;

                        // Ask-before-sending / deleting guardrail when Full Access is OFF
                        if (!isFullAccess(ctx) && isApprovalRequiredTool(toolName)) {
                            String summary = describePendingAction(toolName, toolArgs);
                            reply.text = stripToolTags(raw);
                            if (reply.text.isEmpty()) {
                                reply.text = "Ready to execute action. Tap Confirm below to proceed:";
                            }
                            reply.pendingActionJson = callObj.toString();
                            reply.pendingActionSummary = summary;
                            reply.pendingAccountUserId = UserConfig.getInstance(UserConfig.selectedAccount).getClientUserId();
                            reply.trace = traceBuf.toString().trim();
                            reply.meta = AuraAiKeyRouter.prettyModelName(lastModelUsed) + " · Awaiting Confirmation";
                            finish(cb, reply);
                            return;
                        }

                        toolCount++;
                        postStatus(cb, "Step " + step + " · Running " + toolName + "...");
                        int activeAcc = UserConfig.selectedAccount;
                        ToolOutcome out = executeTool(ctx, activeAcc, toolName, toolArgs, cancelled);
                        if (!TextUtils.isEmpty(out.previewRelPath)) {
                            reply.previewRelPath = out.previewRelPath;
                        }
                        // Strict 8 KB per-step output cap (protects 4 GB RAM & free token context!)
                        String boundedOut = out.output.length() > 8192 ? (out.output.substring(0, 8192) + "\n... [output capped at 8 KB]") : out.output;
                        traceBuf.append("Step ").append(step).append(" · ").append(toolName).append("\n");
                        if (!TextUtils.isEmpty(out.diff)) {
                            traceBuf.append(out.diff).append("\n");
                        } else {
                            String previewOut = boundedOut.length() > 240 ? boundedOut.substring(0, 240) + "..." : boundedOut;
                            traceBuf.append("  -> ").append(previewOut.replace('\n', ' ')).append("\n");
                        }

                        convo.add(new AuraAiKeyRouter.ChatMsg("assistant", raw));
                        convo.add(new AuraAiKeyRouter.ChatMsg("user", "[Tool Result: " + toolName + "]\n" + boundedOut));
                    } else {
                        // Final natural answer!
                        reply.text = stripToolTags(raw);
                        reply.trace = traceBuf.toString().trim();
                        String sec = String.format(Locale.US, "%.1fs", totalLatency / 1000.0);
                        reply.meta = AuraAiKeyRouter.prettyModelName(lastModelUsed) + " · " + sec + (toolCount > 0 ? (" · " + toolCount + " tool" + (toolCount == 1 ? "" : "s")) : "");
                        finish(cb, reply);
                        return;
                    }
                }

                if (TextUtils.isEmpty(reply.text)) {
                    reply.text = "Reached max agent steps (" + maxSteps + "). Tap Continue or increase Max Steps in AI Settings.";
                }
                reply.trace = traceBuf.toString().trim();
                reply.meta = AuraAiKeyRouter.prettyModelName(lastModelUsed) + " · " + toolCount + " tools";
                finish(cb, reply);
            } catch (Throwable e) {
                reply.text = "Agent error: " + e.getMessage();
                reply.meta = "Error";
                finish(cb, reply);
            }
        });
        return cancelled;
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
                String name = call.optString("name", "");
                JSONObject args = call.optJSONObject("args");
                if (args == null) args = new JSONObject();
                ToolOutcome out = executeTool(ctx, currentAccount, name, args);
                reply.text = out.output;
                reply.previewRelPath = out.previewRelPath;
                reply.trace = "Confirmed action: " + name + (TextUtils.isEmpty(out.diff) ? "" : ("\n" + out.diff));
                reply.meta = "Confirmed · Executed";
            } catch (Throwable e) {
                reply.text = "Failed to execute action: " + e.getMessage();
                reply.meta = "Error";
            }
            finish(cb, reply);
        });
    }

    private static List<AuraAiKeyRouter.ChatMsg> buildPromptConversation(
            Context ctx, String sessionId, int mode, String rawUserText, String userText, String imgB64, String imgMime
    ) {
        List<AuraAiKeyRouter.ChatMsg> out = new ArrayList<>();
        out.add(new AuraAiKeyRouter.ChatMsg("system", buildSystemPrompt(ctx, mode)));

        List<UiMessage> history = new ArrayList<>(loadMessages(ctx, sessionId));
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

            sb.append("\nAvailable Native Tools:\n");
            sb.append("- tg_list_chats {limit?:number, unreadOnly?:boolean}\n");
            sb.append("- tg_read_messages {dialogId:number, limit?:number}\n");
            sb.append("- tg_search_messages {query:string}\n");
            sb.append("- tg_send_message {dialogId:number, text:string}\n");
            sb.append("- tg_edit_message {dialogId:number, messageId:number, text:string}\n");
            sb.append("- tg_delete_message {dialogId:number, messageId:number, forEveryone?:boolean}\n");
            sb.append("- tg_forward_message {fromDialogId:number, toDialogId:number, messageId:number, noQuote?:boolean}\n");
            sb.append("- tg_pin_message {dialogId:number, messageId:number, unpin?:boolean, silent?:boolean}\n");
            sb.append("- tg_react_message {dialogId:number, messageId:number, emoticon:string}\n");
            sb.append("- tg_mark_all_read {}\n");
            sb.append("- tg_get_profile {}\n");
            sb.append("- tg_login_status {}, tg_login_send_code {phoneNumber:string, slot?:number}, tg_login_verify_code {phoneNumber:string, phoneCodeHash:string, code:string, slot?:number}, tg_login_2fa_password {password:string, slot?:number}\n");
            sb.append("- tg_last_webapp_url {} (returns recent opened Mini App URLs & tgWebAppData)\n");
            sb.append("- tg_open_webapp {botUsernameOrUrl:string}\n");
            sb.append("- tg_webapp_eval_js {script:string} (runs JS inside currently open Mini App WebView)\n");
            sb.append("- aura_app_context {} (live report of active account, Vault, phone RAM/storage, Mini Apps, AI Team)\n");
            sb.append("- aura_team_run {task:string} (run Architect + Builder + Reviewer multi-model AI Team)\n");
            sb.append("- aura_get_settings {}\n");
            sb.append("- aura_set_setting {key:string, value:boolean|number|string}\n");
            sb.append("- aura_vault_list {group?:string}\n");
            sb.append("- aura_vault_switch {accountId:string, targetSlot?:number}\n");
            sb.append("- aura_vault_next {group?:string} (cycle to next account in 100+ Vault)\n");
            sb.append("- aura_vault_prepare_new_slot {label?:string, group?:string, targetSlot?:number}\n");
            sb.append("- aura_vault_note {accountId:string, note:string, group?:string}\n");
            sb.append("- aura_vault_health {} (Auto Monitor idle/session/sync/storage health report)\n");
            sb.append("- aura_vault_mark_done {accountId:string, done?:boolean}\n");
            sb.append("- aura_vault_next_undone {group?:string}\n");
            sb.append("- aura_vault_clean_sleeping {} (clean bloated caches on sleeping accounts)\n");
            sb.append("- aura_vault_batch_group {accountIds:string[], group:string}\n");
            sb.append("- aura_clean_cache {cleanNow?:boolean}\n");
            sb.append("- aura_cloud_sync {}, aura_cloud_restore {}\n");
            sb.append("- knowledge_search {query:string} (search personal notes in aura_workspace/knowledge/)\n");
            sb.append("- image_generate {prompt:string} (generate free image via Cloudflare Flux 1 Schnell)\n");
            sb.append("- workspace_switch {name:string} (switch Antigravity/OpenCode project workspace)\n");
            sb.append("- shell_exec {cmd:string, remote?:boolean} (local Android sh or temporary Colab/Cloud Shell bridge)\n");
            sb.append("- file_list {path?:string}, file_read {path:string}, file_write {path:string, content:string}, file_edit {path:string, target:string, replacement:string}, file_delete {path:string}, file_undo {}\n");
            sb.append("- preview_open {path:string} (launches Live Mini App / Website Preview Studio for projects/<name>/index.html)\n");
            if (AuraAiWorkspace.isWebSearchEnabled(ctx)) sb.append("- web_search {query:string}\n");
            if (AuraAiWorkspace.isWebFetchEnabled(ctx)) sb.append("- web_fetch {url:string}\n");
            if (AuraBuiltInPlugins.isEnabled(ctx, AuraBuiltInPlugins.ID_YOUTUBE)) sb.append("- youtube_research {urlOrQuery:string}\n");
            if (AuraBuiltInPlugins.isEnabled(ctx, AuraBuiltInPlugins.ID_PAPERS)) sb.append("- research_papers {query:string, source?:\"arxiv\"|\"pubmed\"|\"both\"}\n");
            if (AuraBuiltInPlugins.isEnabled(ctx, AuraBuiltInPlugins.ID_CRYPTO)) sb.append("- crypto_prices {coins:string}\n");
            if (AuraBuiltInPlugins.isEnabled(ctx, AuraBuiltInPlugins.ID_WEATHER)) sb.append("- weather_forecast {city:string}\n");
            if (AuraBuiltInPlugins.isEnabled(ctx, AuraBuiltInPlugins.ID_GITHUB)) sb.append("- github_public {query?:string, repo?:string}\n");
            sb.append("- app_open {target:\"youtube\"|\"chrome\"|\"colab\"|\"cloudshell\"|\"drive\"|\"url\", queryOrUrl:string}\n");
            sb.append("- memory_read {}, memory_save {note:string, file?:\"MEMORY.md\"|\"USER.md\"}, memory_forget {keyword:string}\n");
            sb.append("- skill_list {}, skill_read {name:string}, skill_save {name:string, content:string}, skill_delete {name:string}\n");
            sb.append("- loop_list {}, loop_create {prompt:string, intervalMinutes:number}, loop_run {id?:string}, loop_delete {id:string}\n");

            // Dynamic MCP tools (with parameter schema hints)
            List<AuraMcpClient.McpServer> mcps = AuraMcpClient.loadServers(ctx);
            for (AuraMcpClient.McpServer s : mcps) {
                if (!s.enabled || s.tools.isEmpty()) continue;
                sb.append("MCP Server '").append(s.name).append("' (call via mcp_call {server:\"").append(s.name).append("\", tool:\"...\", args:{...}}): ");
                for (int i = 0; i < Math.min(12, s.tools.size()); i++) {
                    if (i > 0) sb.append(", ");
                    AuraMcpClient.McpTool t = s.tools.get(i);
                    sb.append(t.name);
                    if (!TextUtils.isEmpty(t.inputSchemaSummary)) {
                        sb.append("(").append(t.inputSchemaSummary).append(")");
                    }
                }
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
        if (TextUtils.isEmpty(name)) return "Missing tool name.";
        if (!fullControl && isMutatingTool(name)) {
            return "Blocked: Remote AI Control is set to Read-Only mode. Switch to Full Control in Aura AI Settings -> Remote AI Control.";
        }
        int activeAcc = UserConfig.selectedAccount;
        ToolOutcome out = executeTool(ctx, activeAcc, name, args != null ? args : new JSONObject());
        String txt = out.output;
        if (!TextUtils.isEmpty(out.diff)) {
            txt = txt + "\n" + out.diff;
        }
        if (txt.length() > 32000) {
            txt = txt.substring(0, 32000) + "\n... [truncated]";
        }
        return txt;
    }

    private static boolean isMutatingTool(String name) {
        return "tg_send_message".equals(name) || "tg_edit_message".equals(name)
                || "tg_delete_message".equals(name) || "tg_forward_message".equals(name)
                || "tg_pin_message".equals(name) || "tg_react_message".equals(name)
                || "tg_mark_all_read".equals(name) || "tg_open_webapp".equals(name)
                || "tg_webapp_eval_js".equals(name) || "aura_vault_next".equals(name)
                || "tg_login_send_code".equals(name) || "tg_login_verify_code".equals(name)
                || "tg_login_2fa_password".equals(name) || "aura_vault_prepare_new_slot".equals(name)
                || "aura_set_setting".equals(name) || "aura_clean_cache".equals(name)
                || "aura_vault_switch".equals(name) || "aura_vault_note".equals(name)
                || "aura_vault_mark_done".equals(name) || "aura_vault_next_undone".equals(name)
                || "aura_vault_clean_sleeping".equals(name) || "aura_vault_batch_group".equals(name)
                || "aura_cloud_sync".equals(name) || "aura_cloud_restore".equals(name)
                || "file_write".equals(name) || "file_edit".equals(name) || "file_delete".equals(name)
                || "shell_exec".equals(name) || "skill_save".equals(name) || "skill_delete".equals(name)
                || "loop_create".equals(name) || "loop_run".equals(name) || "loop_delete".equals(name);
    }

    private static boolean isApprovalRequiredTool(String name) {
        return "tg_send_message".equals(name)
                || "tg_delete_message".equals(name)
                || "tg_forward_message".equals(name)
                || "file_delete".equals(name)
                || "tg_mark_all_read".equals(name);
    }

    private static String describePendingAction(String name, JSONObject args) {
        if ("tg_send_message".equals(name)) {
            return "Send Telegram message to ID " + args.optLong("dialogId") + ":\n\"" + optStr(args, "text", "") + "\"";
        }
        if ("tg_delete_message".equals(name)) {
            return "Delete Telegram message #" + args.optInt("messageId") + " in chat ID " + args.optLong("dialogId");
        }
        if ("tg_forward_message".equals(name)) {
            return "Forward message #" + args.optInt("messageId") + " from " + args.optLong("fromDialogId") + " to " + args.optLong("toDialogId");
        }
        if ("file_delete".equals(name)) {
            return "Delete workspace file: " + optStr(args, "path", "");
        }
        if ("tg_mark_all_read".equals(name)) {
            return "Mark all unread Telegram chats as read";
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
                case "tg_read_messages":
                    return new ToolOutcome(toolReadMessages(ctx, account, args.optLong("dialogId", 0), args.optInt("limit", 12)), "", "");
                case "tg_search_messages":
                    return new ToolOutcome(toolSearchDialogs(ctx, account, optStr(args, "query", "")), "", "");
                case "tg_send_message":
                    return new ToolOutcome(toolSendMessage(ctx, account, args.optLong("dialogId", 0), optStr(args, "text", "")), "", "");
                case "tg_edit_message":
                    return new ToolOutcome(toolEditMessage(ctx, account, args.optLong("dialogId", 0), args.optInt("messageId", 0), optStr(args, "text", "")), "", "");
                case "tg_delete_message":
                    return new ToolOutcome(toolDeleteMessage(ctx, account, args.optLong("dialogId", 0), args.optInt("messageId", 0), args.optBoolean("forEveryone", true)), "", "");
                case "tg_forward_message":
                    return new ToolOutcome(toolForwardMessage(ctx, account, args.optLong("fromDialogId", 0), args.optLong("toDialogId", 0), args.optInt("messageId", 0), args.optBoolean("noQuote", false)), "", "");
                case "tg_pin_message":
                    return new ToolOutcome(toolPinMessage(ctx, account, args.optLong("dialogId", 0), args.optInt("messageId", 0), args.optBoolean("unpin", false), args.optBoolean("silent", true)), "", "");
                case "tg_react_message":
                    return new ToolOutcome(toolReactMessage(ctx, account, args.optLong("dialogId", 0), args.optInt("messageId", 0), optStr(args, "emoticon", "")), "", "");
                case "tg_mark_all_read":
                    return new ToolOutcome(markAllDialogsRead(account), "", "");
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
                case "tg_webapp_eval_js":
                    return new ToolOutcome(AuraWebAppHelper.evalActiveWebViewJs(optStr(args, "script", "")), "", "");
                case "aura_app_context":
                    return new ToolOutcome(AuraAppKnowledge.buildFullReport(ctx), "", "");
                case "aura_team_run": {
                    AuraAiTeam.TeamResult tr = AuraAiTeam.runTeamTask(ctx, optStr(args, "task", ""), null, cancelled);
                    return new ToolOutcome(tr.finalAnswer + (TextUtils.isEmpty(tr.teamTrace) ? "" : ("\n\n[Team Trace]\n" + tr.teamTrace)), "", tr.previewRelPath);
                }
                case "aura_vault_next":
                    return new ToolOutcome(toolVaultNext(ctx, args.optString("group", "")), "", "");
                case "knowledge_search":
                    return new ToolOutcome(AuraAppKnowledge.searchKnowledge(ctx, args.optString("query", "")), "", "");
                case "image_generate": {
                    String imgRes = AuraAiKeyRouter.generateCloudflareImage(ctx, args.optString("prompt", ""));
                    if (imgRes.startsWith("ERROR:")) {
                        return new ToolOutcome(imgRes, "", "");
                    }
                    return new ToolOutcome("Generated free image via Cloudflare Flux 1 Schnell -> " + imgRes, "", "projects/images/index.html");
                }
                case "workspace_switch": {
                    String n = args.optString("name", AuraAiWorkspace.DEFAULT_WORKSPACE);
                    AuraAiWorkspace.setActiveWorkspace(ctx, n);
                    return new ToolOutcome("Switched active project workspace to: " + AuraAiWorkspace.getActiveWorkspace(ctx), "", "");
                }
                case "aura_get_settings":
                    return new ToolOutcome(toolGetSettings(), "", "");
                case "aura_set_setting":
                    return new ToolOutcome(toolSetSetting(ctx, optStr(args, "key", ""), args.opt("value")), "", "");
                case "aura_vault_list":
                    return new ToolOutcome(toolVaultList(ctx, args.optString("group", args.optString("tag", ""))), "", "");
                case "aura_vault_switch":
                    return new ToolOutcome(toolVaultSwitch(ctx, args.optString("accountId", ""), args.optInt("targetSlot", 0)), "", "");
                case "aura_vault_prepare_new_slot":
                    return new ToolOutcome(AuraRemoteLogin.prepareNewSlot(ctx, args.optString("label", ""), args.optString("group", AuraVaultManager.DEFAULT_GROUP), args.optInt("targetSlot", -1)), "", "");
                case "aura_vault_note":
                    return new ToolOutcome(toolVaultNote(ctx, args.optString("accountId", ""), args.has("note") ? args.optString("note", "") : null, args.optString("group", args.optString("tag", ""))), "", "");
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
                case "shell_exec":
                    return new ToolOutcome(AuraAiWorkspace.execShell(ctx, args.optString("cmd", ""), args.optBoolean("remote", false)), "", "");
                case "file_list":
                    return new ToolOutcome(AuraAiWorkspace.listFiles(ctx, args.optString("path", "")), "", "");
                case "file_read":
                    return new ToolOutcome(AuraAiWorkspace.readFile(ctx, args.optString("path", "")), "", "");
                case "file_write": {
                    String p = optStr(args, "path", "");
                    AuraAiWorkspace.EditResult r = AuraAiWorkspace.writeFile(ctx, p, optStr(args, "content", ""));
                    String prev = (r.ok && p.endsWith(".html")) ? p : "";
                    return new ToolOutcome(r.message, r.diff, prev);
                }
                case "file_edit": {
                    String p = optStr(args, "path", "");
                    AuraAiWorkspace.EditResult r = AuraAiWorkspace.editFile(ctx, p, optStr(args, "target", ""), optStr(args, "replacement", ""));
                    String prev = (r.ok && p.endsWith(".html")) ? p : "";
                    return new ToolOutcome(r.message, r.diff, prev);
                }
                case "file_delete":
                    return new ToolOutcome(AuraAiWorkspace.deleteFile(ctx, optStr(args, "path", "")), "", "");
                case "file_undo":
                    return new ToolOutcome(AuraAiWorkspace.undoLastEdit(ctx), "", "");
                case "preview_open": {
                    String p = optStr(args, "path", "");
                    File f = AuraAiWorkspace.resolveSafe(ctx, p);
                    if (f.isDirectory()) f = new File(f, "index.html");
                    if (!f.exists()) return new ToolOutcome("Preview file not found: " + p, "", "");
                    String rel = p.endsWith(".html") ? p : (p.replaceAll("/+$", "") + "/index.html");
                    return new ToolOutcome("Live Preview ready for " + rel + ". User can tap Open Live Preview.", "", rel);
                }
                case "web_search":
                    return new ToolOutcome(AuraAiWorkspace.isWebSearchEnabled(ctx) ? AuraAiWorkspace.webSearch(optStr(args, "query", "")) : "Web Search plugin is disabled.", "", "");
                case "web_fetch":
                    return new ToolOutcome(AuraAiWorkspace.isWebFetchEnabled(ctx) ? AuraAiWorkspace.webFetch(optStr(args, "url", "")) : "Web Fetch plugin is disabled.", "", "");
                case "youtube_research":
                    return new ToolOutcome(AuraBuiltInPlugins.youtubeResearch(optStr(args, "urlOrQuery", "")), "", "");
                case "research_papers":
                    return new ToolOutcome(AuraBuiltInPlugins.researchPapers(optStr(args, "query", ""), optStr(args, "source", "both")), "", "");
                case "crypto_prices":
                    return new ToolOutcome(AuraBuiltInPlugins.cryptoPrices(optStr(args, "coins", "")), "", "");
                case "weather_forecast":
                    return new ToolOutcome(AuraBuiltInPlugins.weatherForecast(optStr(args, "city", "")), "", "");
                case "github_public":
                    return new ToolOutcome(AuraBuiltInPlugins.githubPublic(ctx, optStr(args, "query", ""), optStr(args, "repo", "")), "", "");
                case "app_open":
                    return new ToolOutcome(toolOpenApp(ctx, optStr(args, "target", "url"), optStr(args, "queryOrUrl", "")), "", "");
                case "memory_read":
                    return new ToolOutcome(AuraAiWorkspace.readWorkspaceMemory(ctx, AuraAiWorkspace.getActiveWorkspace(ctx)), "", "");
                case "memory_save":
                    return new ToolOutcome(AuraAiWorkspace.appendWorkspaceMemory(ctx, AuraAiWorkspace.getActiveWorkspace(ctx), optStr(args, "file", "MEMORY.md"), optStr(args, "note", "")), "", "");
                case "memory_forget":
                    return new ToolOutcome(AuraAiWorkspace.forgetWorkspaceMemory(ctx, AuraAiWorkspace.getActiveWorkspace(ctx), optStr(args, "keyword", "")), "", "");
                case "skill_list": {
                    StringBuilder sb = new StringBuilder();
                    for (File f : AuraAiWorkspace.listSkillFiles(ctx)) {
                        sb.append("- ").append(f.getName()).append(AuraAiWorkspace.isSkillEnabled(ctx, f.getName()) ? " (ON)" : " (OFF)").append("\n");
                    }
                    return new ToolOutcome(sb.length() > 0 ? sb.toString().trim() : "No skills.", "", "");
                }
                case "skill_read":
                    return new ToolOutcome(AuraAiWorkspace.readFile(ctx, "skills/" + optStr(args, "name", "")), "", "");
                case "skill_save": {
                    String n = optStr(args, "name", "custom.md").replaceAll("[^a-zA-Z0-9._-]", "_").replaceAll("^\\.+", "");
                    if (n.isEmpty()) n = "custom.md";
                    if (!n.endsWith(".md")) n += ".md";
                    AuraAiWorkspace.EditResult r = AuraAiWorkspace.writeFile(ctx, "skills/" + n, optStr(args, "content", ""));
                    return new ToolOutcome(r.message, r.diff, "");
                }
                case "skill_delete": {
                    String n = optStr(args, "name", "").replaceAll("[^a-zA-Z0-9._-]", "_").replaceAll("^\\.+", "");
                    if (n.isEmpty()) return new ToolOutcome("Provide valid skill filename.", "", "");
                    return new ToolOutcome(AuraAiWorkspace.deleteFile(ctx, "skills/" + n), "", "");
                }
                case "loop_list": {
                    List<AuraAiWorkspace.LoopTask> loops = AuraAiWorkspace.loadLoops(ctx);
                    if (loops.isEmpty()) return new ToolOutcome("No scheduled automations.", "", "");
                    StringBuilder sb = new StringBuilder();
                    for (AuraAiWorkspace.LoopTask t : loops) {
                        sb.append("- [").append(t.id).append("] every ").append(t.intervalMinutes).append("m: ").append(t.prompt).append("\n");
                    }
                    return new ToolOutcome(sb.toString().trim(), "", "");
                }
                case "loop_create": {
                    List<AuraAiWorkspace.LoopTask> loops = AuraAiWorkspace.loadLoops(ctx);
                    AuraAiWorkspace.LoopTask t = new AuraAiWorkspace.LoopTask();
                    t.id = "loop_" + System.currentTimeMillis();
                    t.prompt = args.optString("prompt", "");
                    t.intervalMinutes = Math.max(5, args.optInt("intervalMinutes", 60));
                    loops.add(t);
                    AuraAiWorkspace.saveLoops(ctx, loops);
                    return new ToolOutcome("Created automation " + t.id + " (every " + t.intervalMinutes + " min).", "", "");
                }
                case "loop_run":
                    return new ToolOutcome(toolRunLoopNow(ctx, args.optString("id", "")), "", "");
                case "loop_delete": {
                    String id = args.optString("id", "");
                    List<AuraAiWorkspace.LoopTask> loops = AuraAiWorkspace.loadLoops(ctx);
                    for (int i = loops.size() - 1; i >= 0; i--) {
                        if (id.equals(loops.get(i).id)) loops.remove(i);
                    }
                    AuraAiWorkspace.saveLoops(ctx, loops);
                    return new ToolOutcome("Removed automation " + id, "", "");
                }
                case "mcp_call": {
                    JSONObject ma = args.optJSONObject("args");
                    if (ma == null) ma = args.optJSONObject("arguments");
                    return new ToolOutcome(AuraMcpClient.callToolSync(ctx, args.optString("server", ""), args.optString("tool", ""), ma), "", "");
                }
                case "plugin_call": {
                    JSONObject pa = args.optJSONObject("args");
                    if (pa == null && args.has("input")) {
                        pa = new JSONObject().put("query", args.optString("input", ""));
                    }
                    return new ToolOutcome(AuraAiWorkspace.runCustomPlugin(ctx, args.optString("name", ""), pa), "", "");
                }
                case "aura_routine_list":
                    return new ToolOutcome(toolRoutineList(ctx, optStr(args, "accountId", "")), "", "");
                case "aura_routine_manage":
                    return new ToolOutcome(toolRoutineManage(ctx,
                            optStr(args, "action", "add"),
                            optStr(args, "title", "Mini App Bot"),
                            optStr(args, "url", ""),
                            optStr(args, "accountId", "")), "", "");
                case "aura_vault_export_csv":
                    return new ToolOutcome(toolExportVaultCsv(ctx), "", "");
                case "aura_workspace_backup":
                    return new ToolOutcome(toolWorkspaceBackup(ctx, optStr(args, "action", "export_zip")), "", "");
                default:
                    return new ToolOutcome("Unknown tool: " + name, "", "");
            }
        } catch (Throwable e) {
            return new ToolOutcome("Tool '" + name + "' failed: " + e.getMessage(), "", "");
        }
    }

    // ---- Native Telegram & AuraGram Tool Implementations ----
    private static boolean isProtectedDialog(Context ctx, long did) {
        if (!isProtectSecrets(ctx)) return false;
        return DialogObject.isEncryptedDialog(did) || did == 777000L || did == 42777L;
    }

    private static String resolveDialogName(MessagesController mc, long did) {
        if (did > 0) {
            TLRPC.User u = mc.getUser(did);
            if (u != null) {
                String n = ((u.first_name != null ? u.first_name : "") + " " + (u.last_name != null ? u.last_name : "")).trim();
                if (!n.isEmpty()) return n;
                if (!TextUtils.isEmpty(u.username)) return "@" + u.username;
            }
        } else {
            TLRPC.Chat c = mc.getChat(-did);
            if (c != null && !TextUtils.isEmpty(c.title)) return c.title;
        }
        return "Chat " + did;
    }

    private static MessageObject firstMessage(MessagesController mc, long did) {
        ArrayList<MessageObject> arr = mc.dialogMessage.get(did);
        return (arr != null && !arr.isEmpty()) ? arr.get(0) : null;
    }

    private static String toolListChats(Context ctx, int account, int limit, boolean unreadOnly) {
        MessagesController mc = MessagesController.getInstance(account);
        ArrayList<TLRPC.Dialog> dialogs = new ArrayList<>(mc.getDialogs(0));
        StringBuilder sb = new StringBuilder();
        int count = 0;
        for (TLRPC.Dialog d : dialogs) {
            if (isProtectedDialog(ctx, d.id)) continue;
            int unread = mc.getDialogUnreadCount(d);
            if (unreadOnly && unread <= 0 && !d.unread_mark) continue;
            count++;
            String name = resolveDialogName(mc, d.id);
            MessageObject last = firstMessage(mc, d.id);
            String snippet = (last != null && last.messageText != null) ? last.messageText.toString().replace('\n', ' ') : "";
            if (snippet.length() > 90) snippet = snippet.substring(0, 90) + "...";
            sb.append(count).append(". ").append(name)
                    .append(" [id=").append(d.id).append("]")
                    .append(unread > 0 ? (" · " + unread + " unread") : "")
                    .append(snippet.isEmpty() ? "" : (" — " + snippet))
                    .append("\n");
            if (count >= Math.max(1, Math.min(40, limit))) break;
        }
        return count > 0 ? sb.toString().trim() : (unreadOnly ? "No unread chats found." : "No loaded chats yet (sign in to Telegram first).");
    }

    private static String toolReadMessages(Context ctx, int account, long dialogId, int limit) {
        if (dialogId == 0) return "Provide a valid dialogId.";
        if (isProtectedDialog(ctx, dialogId)) return "Blocked by Secret/Login-Code protection in AI Settings.";
        MessagesController mc = MessagesController.getInstance(account);
        String name = resolveDialogName(mc, dialogId);
        int max = Math.max(1, Math.min(30, limit));

        // 1. Query real local Telegram SQLite history (messages_v2) on MessagesStorage queue
        List<String> lines = new ArrayList<>();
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
                            if (data != null) {
                                try {
                                    TLRPC.Message msg = TLRPC.Message.TLdeserialize(data, data.readInt32(false), false);
                                    if (msg != null && !TextUtils.isEmpty(msg.message)) {
                                        body = msg.message.replace('\n', ' ');
                                    }
                                } catch (Throwable ignore) {
                                } finally {
                                    data.reuse();
                                }
                            }
                            if (body.length() > 260) body = body.substring(0, 260) + "...";
                            lines.add("[id=" + mid + "] " + (isOut ? "Me: " : "") + body);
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

        if (!lines.isEmpty()) {
            StringBuilder sb = new StringBuilder("Recent " + lines.size() + " message(s) in " + name + " [dialogId=" + dialogId + "]:\n");
            for (int i = lines.size() - 1; i >= 0; i--) {
                sb.append("- ").append(lines.get(i)).append("\n");
            }
            return sb.toString().trim();
        }

        // 2. Fallback to RAM dialog cache
        ArrayList<MessageObject> arr = mc.dialogMessage.get(dialogId);
        if (arr == null || arr.isEmpty()) return "No local messages stored for " + name + " yet.";
        StringBuilder sb = new StringBuilder("Recent messages in " + name + " [dialogId=" + dialogId + "]:\n");
        int cap = Math.min(arr.size(), max);
        for (int i = 0; i < cap; i++) {
            MessageObject mo = arr.get(i);
            String txt = (mo != null && mo.messageText != null) ? mo.messageText.toString() : "(media/non-text)";
            int mid = mo != null ? mo.getId() : 0;
            sb.append("- [id=").append(mid).append("] ").append(txt).append("\n");
        }
        return sb.toString().trim();
    }

    private static String toolSearchDialogs(Context ctx, int account, String query) {
        if (TextUtils.isEmpty(query)) return "Provide a search query.";
        String q = query.toLowerCase(Locale.US);
        MessagesController mc = MessagesController.getInstance(account);
        StringBuilder sb = new StringBuilder();
        int hits = 0;
        for (TLRPC.Dialog d : new ArrayList<>(mc.getDialogs(0))) {
            if (isProtectedDialog(ctx, d.id)) continue;
            String name = resolveDialogName(mc, d.id);
            MessageObject last = firstMessage(mc, d.id);
            String txt = (last != null && last.messageText != null) ? last.messageText.toString() : "";
            if (name.toLowerCase(Locale.US).contains(q) || txt.toLowerCase(Locale.US).contains(q)) {
                hits++;
                sb.append("- ").append(name).append(" [id=").append(d.id).append("]: ")
                        .append(txt.length() > 100 ? txt.substring(0, 100) + "..." : txt).append("\n");
                if (hits >= 15) break;
            }
        }
        return hits > 0 ? sb.toString().trim() : "No matching chats found for '" + query + "'.";
    }

    private static String sendRpcSync(int account, TLObject req, String okMessage) {
        AtomicReference<String> resRef = new AtomicReference<>("");
        CountDownLatch latch = new CountDownLatch(1);
        ConnectionsManager.getInstance(account).sendRequest(req, (response, error) -> {
            if (error != null) {
                resRef.set("TELEGRAM_ERROR (" + error.code + "): " + error.text);
            } else {
                resRef.set(okMessage);
            }
            latch.countDown();
        });
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                return "Timed out waiting for Telegram server response (10s).";
            }
        } catch (InterruptedException ie) {
            return "Interrupted waiting for Telegram response.";
        }
        return resRef.get();
    }

    private static String toolSendMessage(Context ctx, int account, long dialogId, String text) {
        if (dialogId == 0 || TextUtils.isEmpty(text)) return "Missing dialogId or message text.";
        if (isProtectedDialog(ctx, dialogId)) return "Blocked by Secret/Login-Code protection in AI Settings.";
        UserConfig uc = UserConfig.getInstance(account);
        if (uc == null || !uc.isClientActivated()) {
            return "ERROR: Active account slot " + account + " is not logged in.";
        }
        AtomicReference<String> errRef = new AtomicReference<>("");
        CountDownLatch latch = new CountDownLatch(1);
        MAIN.post(() -> {
            try {
                SendMessagesHelper.getInstance(account).sendMessage(SendMessagesHelper.SendMessageParams.of(text, dialogId));
            } catch (Throwable e) {
                errRef.set(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
            } finally {
                latch.countDown();
            }
        });
        try {
            if (!latch.await(4, TimeUnit.SECONDS)) {
                return "Timed out waiting to send message.";
            }
        } catch (InterruptedException ie) {
            return "Interrupted while sending message.";
        }
        if (!TextUtils.isEmpty(errRef.get())) {
            return "ERROR sending message: " + errRef.get();
        }
        return "Sent message to dialog " + dialogId + ".";
    }

    private static String toolEditMessage(Context ctx, int account, long dialogId, int msgId, String text) {
        if (dialogId == 0 || msgId <= 0 || TextUtils.isEmpty(text)) return "Missing dialogId, messageId, or text.";
        if (isProtectedDialog(ctx, dialogId)) return "Blocked by Secret/Login-Code protection in AI Settings.";
        MessagesController mc = MessagesController.getInstance(account);
        TLRPC.InputPeer peer = mc.getInputPeer(dialogId);
        if (peer == null) return "Could not resolve peer for dialog " + dialogId;
        TLRPC.TL_messages_editMessage req = new TLRPC.TL_messages_editMessage();
        req.peer = peer;
        req.id = msgId;
        req.message = text;
        req.flags |= 2048;
        return sendRpcSync(account, req, "Edited message #" + msgId + " in dialog " + dialogId + ".");
    }

    private static String toolDeleteMessage(Context ctx, int account, long dialogId, int msgId, boolean forEveryone) {
        if (dialogId == 0 || msgId <= 0) return "Missing dialogId or messageId.";
        if (isProtectedDialog(ctx, dialogId)) return "Blocked by Secret/Login-Code protection in AI Settings.";
        MessagesController mc = MessagesController.getInstance(account);
        if (dialogId < 0) {
            TLRPC.Chat chat = mc.getChat(-dialogId);
            if (chat != null && ChatObject.isChannel(chat)) {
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

    private static String toolForwardMessage(Context ctx, int account, long fromDialogId, long toDialogId, int msgId, boolean noQuote) {
        if (fromDialogId == 0 || toDialogId == 0 || msgId <= 0) return "Missing fromDialogId, toDialogId, or messageId.";
        if (isProtectedDialog(ctx, fromDialogId) || isProtectedDialog(ctx, toDialogId)) {
            return "Blocked by Secret/Login-Code protection in AI Settings.";
        }
        MessagesController mc = MessagesController.getInstance(account);
        TLRPC.InputPeer fromPeer = mc.getInputPeer(fromDialogId);
        TLRPC.InputPeer toPeer = mc.getInputPeer(toDialogId);
        if (fromPeer == null || toPeer == null) return "Could not resolve source or target peer.";
        TLRPC.TL_messages_forwardMessages req = new TLRPC.TL_messages_forwardMessages();
        req.from_peer = fromPeer;
        req.to_peer = toPeer;
        req.id.add(msgId);
        req.random_id.add(Math.abs(UUID.randomUUID().getMostSignificantBits()));
        req.drop_author = noQuote || AuraConfig.forwardNoQuote;
        return sendRpcSync(account, req, "Forwarded message #" + msgId + " from " + fromDialogId + " to " + toDialogId + (req.drop_author ? " (no-quote)." : "."));
    }

    private static String toolPinMessage(Context ctx, int account, long dialogId, int msgId, boolean unpin, boolean silent) {
        if (dialogId == 0 || msgId <= 0) return "Missing dialogId or messageId.";
        if (isProtectedDialog(ctx, dialogId)) return "Blocked by Secret/Login-Code protection in AI Settings.";
        TLRPC.InputPeer peer = MessagesController.getInstance(account).getInputPeer(dialogId);
        if (peer == null) return "Could not resolve peer for dialog " + dialogId;
        TLRPC.TL_messages_updatePinnedMessage req = new TLRPC.TL_messages_updatePinnedMessage();
        req.peer = peer;
        req.id = msgId;
        req.unpin = unpin;
        req.silent = silent;
        return sendRpcSync(account, req, (unpin ? "Unpinned" : "Pinned") + " message #" + msgId + " in dialog " + dialogId + ".");
    }

    private static String toolReactMessage(Context ctx, int account, long dialogId, int msgId, String emoticon) {
        if (dialogId == 0 || msgId <= 0 || TextUtils.isEmpty(emoticon)) return "Missing dialogId, messageId, or emoticon.";
        if (isProtectedDialog(ctx, dialogId)) return "Blocked by Secret/Login-Code protection in AI Settings.";
        TLRPC.InputPeer peer = MessagesController.getInstance(account).getInputPeer(dialogId);
        if (peer == null) return "Could not resolve peer for dialog " + dialogId;
        TLRPC.TL_messages_sendReaction req = new TLRPC.TL_messages_sendReaction();
        req.peer = peer;
        req.msg_id = msgId;
        req.flags |= 1;
        TLRPC.TL_reactionEmoji emoji = new TLRPC.TL_reactionEmoji();
        emoji.emoticon = emoticon.trim();
        req.reaction.add(emoji);
        return sendRpcSync(account, req, "Sent reaction " + emoji.emoticon + " on message #" + msgId + ".");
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
        }
        return resRef.get();
    }

    private static volatile long lastLoopSweepMs = 0L;

    public static void runDueLoopsIfNeeded(Context ctx) {
        long now = System.currentTimeMillis();
        if (now - lastLoopSweepMs < 60_000L) return;
        lastLoopSweepMs = now;
        List<AuraAiWorkspace.LoopTask> loops = AuraAiWorkspace.loadLoops(ctx);
        if (loops.isEmpty()) return;
        for (AuraAiWorkspace.LoopTask t : loops) {
            if (!t.enabled || TextUtils.isEmpty(t.prompt)) continue;
            long dueMs = Math.max(5, t.intervalMinutes) * 60_000L;
            if (now - t.lastRunMs >= dueMs) {
                t.lastRunMs = now;
                AuraAiWorkspace.saveLoops(ctx, loops);
                runTurnOnExecutor(LOOP_EXEC, ctx, UserConfig.selectedAccount, "loop_" + t.id, t.prompt, null, null, new RunCallback() {
                    @Override public void onStatus(String status) {}
                    @Override public void onStreamText(String partialText) {}
                    @Override public void onFinished(UiMessage assistantReply) {
                        String log = "[" + t.id + "] " + t.prompt + " => " + (assistantReply != null ? assistantReply.text : "");
                        AuraAiWorkspace.appendWorkspaceMemory(ctx, AuraAiWorkspace.getActiveWorkspace(ctx), "MEMORY.md", log);
                    }
                });
                break; // run at most 1 due loop per minute to keep 4 GB RAM light
            }
        }
    }

    /**
     * Synchronous entry point called by AuraLoopJobService (Job ID 9430).
     * Runs at most 1 due enabled /loop task and records its output in MEMORY.md.
     */
    public static int runDueLoopsSync(Context ctx) {
        if (ctx == null) return 0;
        Context app = ctx.getApplicationContext();
        long now = System.currentTimeMillis();
        List<AuraAiWorkspace.LoopTask> loops = AuraAiWorkspace.loadLoops(app);
        if (loops.isEmpty()) return 0;
        for (AuraAiWorkspace.LoopTask t : loops) {
            if (!t.enabled || TextUtils.isEmpty(t.prompt)) continue;
            long dueMs = Math.max(5, t.intervalMinutes) * 60_000L;
            if (now - t.lastRunMs >= dueMs) {
                t.lastRunMs = now;
                AuraAiWorkspace.saveLoops(app, loops);
                CountDownLatch latch = new CountDownLatch(1);
                runTurnOnExecutor(LOOP_EXEC, app, UserConfig.selectedAccount, "loop_" + t.id, t.prompt, null, null, new RunCallback() {
                    @Override public void onStatus(String status) {}
                    @Override public void onStreamText(String partialText) {}
                    @Override public void onFinished(UiMessage assistantReply) {
                        try {
                            String log = "[" + t.id + "] " + t.prompt + " => " + (assistantReply != null ? assistantReply.text : "");
                            AuraAiWorkspace.appendWorkspaceMemory(app, AuraAiWorkspace.getActiveWorkspace(app), "MEMORY.md", log);
                        } catch (Throwable ignore) {
                        } finally {
                            latch.countDown();
                        }
                    }
                });
                try {
                    latch.await(25, TimeUnit.SECONDS);
                } catch (InterruptedException ignore) {
                }
                return 1;
            }
        }
        return 0;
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
        File out = new File(app.getCacheDir(), "auragram_ai_" + System.currentTimeMillis() + ".md");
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
            if (TextUtils.isEmpty(url)) return "Provide Mini App url to add to Daily Routine.";
            boolean added = AuraWebAppHelper.addRoutineBot(app, title, url);
            return added ? ("Added '" + title + "' (" + url + ") to Daily Bot Routine.") : "Invalid or empty URL.";
        } else if ("remove".equals(act) || "delete".equals(act)) {
            if (TextUtils.isEmpty(url)) return "Provide Mini App url to remove from Daily Routine.";
            boolean rm = AuraWebAppHelper.removeRoutineBot(app, url);
            return rm ? ("Removed " + url + " from Daily Bot Routine.") : ("Routine bot not found: " + url);
        } else if ("reset_today".equals(act)) {
            if (TextUtils.isEmpty(accId)) return "No active or matching Vault account found for reset_today.";
            AuraWebAppHelper.resetRoutineTodayForAccount(app, accId);
            return "Reset today's Daily Routine checkmarks for account " + accId + ".";
        } else if ("mark_done".equals(act)) {
            if (TextUtils.isEmpty(accId) || TextUtils.isEmpty(url)) return "Provide both accountId and url for mark_done.";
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
            return "Workspace backup failed: " + e.getMessage();
        }
    }

    private static String toolRunLoopNow(Context ctx, String id) {
        List<AuraAiWorkspace.LoopTask> loops = AuraAiWorkspace.loadLoops(ctx);
        if (loops.isEmpty()) return "No /loop automations configured.";
        AuraAiWorkspace.LoopTask target = null;
        for (AuraAiWorkspace.LoopTask t : loops) {
            if (TextUtils.isEmpty(id) || id.equalsIgnoreCase(t.id)) {
                target = t;
                break;
            }
        }
        if (target == null) return "Loop not found: " + id;
        target.lastRunMs = System.currentTimeMillis();
        AuraAiWorkspace.saveLoops(ctx, loops);
        AtomicReference<String> outRef = new AtomicReference<>("Timed out running loop (20s).");
        CountDownLatch latch = new CountDownLatch(1);
        runTurnOnExecutor(LOOP_EXEC, ctx, UserConfig.selectedAccount, "loop_" + target.id, target.prompt, null, null, new RunCallback() {
            @Override public void onStatus(String status) {}
            @Override public void onStreamText(String partialText) {}
            @Override public void onFinished(UiMessage assistantReply) {
                outRef.set(assistantReply != null ? assistantReply.text : "(empty)");
                latch.countDown();
            }
        });
        try { latch.await(20, TimeUnit.SECONDS); } catch (InterruptedException ignore) {}
        return "Executed [" + target.id + "]: " + outRef.get();
    }

    private static String toolOpenWebApp(Context ctx, String target) {
        if (TextUtils.isEmpty(target)) return "Provide botUsernameOrUrl (e.g. t.me/mybot/app).";
        String u = target.trim();
        if (!u.startsWith("http://") && !u.startsWith("https://") && !u.startsWith("tg://")) {
            if (u.startsWith("@")) u = u.substring(1);
            u = u.startsWith("t.me/") ? ("https://" + u) : ("https://t.me/" + u);
        }
        final String finalUrl = u;
        MAIN.post(() -> {
            try {
                if (LaunchActivity.instance != null) {
                    Browser.openUrl(LaunchActivity.instance, finalUrl);
                } else {
                    Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(finalUrl));
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(i);
                }
            } catch (Throwable ignore) {
            }
        });
        return "Opening Telegram link / Mini App: " + finalUrl;
    }

    private static String toolVaultSwitch(Context ctx, String accountId, int targetSlot) {
        if (TextUtils.isEmpty(accountId)) return "Provide Vault accountId (call aura_vault_list first).";
        if (LaunchActivity.instance == null) return "Open AuraGram in foreground once before triggering a Vault process swap.";
        String cleanId = accountId.trim();
        AuraVaultManager.AccountRecord found = null;
        for (AuraVaultManager.AccountRecord r : AuraVaultManager.loadAccounts(ctx)) {
            if (cleanId.equals(r.id)) {
                found = r;
                break;
            }
        }
        if (found == null) {
            return "Account not found in Vault: " + cleanId;
        }
        int slot = Math.max(0, Math.min(1, targetSlot));
        MAIN.postDelayed(() -> AuraVaultManager.requestActivateAccount(LaunchActivity.instance, cleanId, slot), 450L);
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
                if (LaunchActivity.instance != null) {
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
        MessagesController mc = MessagesController.getInstance(account);
        ArrayList<TLRPC.Dialog> dialogs = new ArrayList<>(mc.getDialogs(0));
        int count = 0;
        for (TLRPC.Dialog d : dialogs) {
            if (d.unread_count > 0 || d.unread_mark) {
                mc.markDialogAsRead(d.id, d.top_message, d.top_message, 0, false, 0, 0, true, 0);
                count++;
            }
        }
        return "Marked " + count + " chat(s) as read.";
    }

    private static String toolGetProfile(int account) {
        UserConfig uc = UserConfig.getInstance(account);
        TLRPC.User me = uc.getCurrentUser();
        if (me == null) return "Not signed in to Telegram on active slot " + account + ".";
        return "Active Slot: " + account
                + "\nName: " + ((me.first_name != null ? me.first_name : "") + " " + (me.last_name != null ? me.last_name : "")).trim()
                + "\nUsername: " + (TextUtils.isEmpty(me.username) ? "(none)" : "@" + me.username)
                + "\nUser ID: " + me.id;
    }

    private static String toolGetSettings() {
        return "lowRamMode=" + AuraConfig.lowRamMode
                + ", maxActiveSlots=" + AuraConfig.maxActiveSlots
                + ", ghostReadMode=" + AuraConfig.ghostReadMode
                + ", hideTypingStatus=" + AuraConfig.hideTypingStatus
                + ", anonymousStories=" + AuraConfig.anonymousStories
                + ", keepDeletedMessages=" + AuraConfig.keepDeletedMessages
                + ", keepEditHistory=" + AuraConfig.keepEditHistory
                + ", blockSponsoredAds=" + AuraConfig.blockSponsoredAds
                + ", allowSaveRestrictedMedia=" + AuraConfig.allowSaveRestrictedMedia
                + ", unlockLocalStt=" + AuraConfig.unlockLocalStt
                + ", showAiBottomTab=" + AuraConfig.showAiBottomTab
                + ", miniAppBackgroundKeepAlive=" + AuraConfig.miniAppBackgroundKeepAlive
                + ", miniAppMuteAudio=" + AuraConfig.miniAppMuteAudio
                + ", disableAutoContactSync=" + AuraConfig.disableAutoContactSync
                + ", trimSleepingDb=" + AuraConfig.trimSleepingDb
                + ", globalCacheLimitMb=" + AuraConfig.globalCacheLimitMb;
    }

    private static String toolSetSetting(Context ctx, String key, Object val) {
        if (TextUtils.isEmpty(key) || val == null) return "Provide key and value.";
        boolean b = Boolean.parseBoolean(String.valueOf(val));
        switch (key) {
            case "ghostReadMode": AuraConfig.setBoolean(AuraConfig.KEY_GHOST_READ_MODE, b); return "ghostReadMode set to " + b;
            case "hideTypingStatus": AuraConfig.setBoolean(AuraConfig.KEY_HIDE_TYPING_STATUS, b); return "hideTypingStatus set to " + b;
            case "anonymousStories": AuraConfig.setBoolean(AuraConfig.KEY_ANONYMOUS_STORIES, b); return "anonymousStories set to " + b;
            case "keepDeletedMessages": AuraConfig.setBoolean(AuraConfig.KEY_KEEP_DELETED_MESSAGES, b); return "keepDeletedMessages set to " + b;
            case "keepEditHistory": AuraConfig.setBoolean(AuraConfig.KEY_KEEP_EDIT_HISTORY, b); return "keepEditHistory set to " + b;
            case "allowSaveRestrictedMedia": AuraConfig.setBoolean(AuraConfig.KEY_ALLOW_SAVE_RESTRICTED, b); return "allowSaveRestrictedMedia set to " + b;
            case "unlockLocalStt": AuraConfig.setBoolean(AuraConfig.KEY_UNLOCK_LOCAL_STT, b); return "unlockLocalStt set to " + b;
            case "disableAutoPlayMedia": AuraConfig.setBoolean(AuraConfig.KEY_DISABLE_AUTOPLAY_MEDIA, b); return "disableAutoPlayMedia set to " + b;
            case "silenceNonContacts": AuraConfig.setBoolean(AuraConfig.KEY_SILENCE_NON_CONTACTS, b); return "silenceNonContacts set to " + b;
            case "miniAppBackgroundKeepAlive":
                AuraConfig.setBoolean(AuraConfig.KEY_MINIAPP_BG_KEEP_ALIVE, b);
                AuraBackgroundService.syncServiceState(ctx);
                return "miniAppBackgroundKeepAlive set to " + b;
            case "miniAppMuteAudio":
                AuraConfig.setBoolean(AuraConfig.KEY_MINIAPP_MUTE_AUDIO, b);
                AuraWebAppHelper.applyMuteToActiveWebView(b);
                return "miniAppMuteAudio set to " + b;
            case "disableAutoContactSync":
                AuraConfig.setBoolean(AuraConfig.KEY_DISABLE_AUTO_CONTACT_SYNC, b);
                return "disableAutoContactSync set to " + b;
            case "trimSleepingDb":
                AuraConfig.setBoolean(AuraConfig.KEY_TRIM_SLEEPING_DB, b);
                return "trimSleepingDb set to " + b;
            default: return "Unknown or protected setting key: " + key;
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
        if (TextUtils.isEmpty(accountId)) return "Provide accountId.";
        AuraVaultManager.setDoneToday(ctx, accountId.trim(), done);
        return "Marked " + accountId + (done ? " done today." : " undone today.");
    }

    private static String toolVaultNextUndone(Context ctx, String group) {
        AuraVaultManager.AccountRecord next = AuraVaultManager.pickNextUndoneAccount(ctx, group);
        if (next == null) return "All matching accounts are marked Done today.";
        if (next.activeSlot >= 0) {
            final int target = next.activeSlot;
            MAIN.post(() -> {
                if (LaunchActivity.instance != null) {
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
        if (idsArr == null || idsArr.length() == 0) return "Provide non-empty accountIds array.";
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (int i = 0; i < idsArr.length(); i++) {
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
            return "Could not open app/URL: " + e.getMessage();
        }
    }

    // ---- Instant Offline Slash Commands ----
    private static String handleSlashCommand(Context ctx, int account, String sessionId, String cmd) {
        String lower = cmd.toLowerCase(Locale.US);
        if (lower.equals("/help")) {
            return "Aura AI Commands (work offline too):\n"
                    + "/chats — list recent chats\n"
                    + "/unread — list unread chats\n"
                    + "/vault — show Account Vault status\n"
                    + "/clean — run smart cache cleanup\n"
                    + "/memory — view Hermes MEMORY.md & USER.md\n"
                    + "/remember <fact> — save to memory\n"
                    + "/forget <word> — forget memory item\n"
                    + "/skills — list installed skills\n"
                    + "/projects — list Mini App / Web projects\n"
                    + "/imagine <prompt> — generate free AI image (Flux)\n"
                    + "/compact — smart-compress AI context (saves ~75% tokens)\n"
                    + "/context — show live token usage & budget\n"
                    + "/fork — branch current chat into a new session\n"
                    + "/export — export current chat to Markdown\n"
                    + "/diff — show latest workspace file undo status\n"
                    + "/shell <cmd> — run local shell command\n"
                    + "/undo — undo last AI file edit\n"
                    + "/clear — clear current chat\n"
                    + "Tip: Type @projects/general/index.html to inject any workspace file!";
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
                return "Export failed: " + e.getMessage();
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
        if (lower.equals("/clear") || lower.equals("/new") || lower.equals("/reset")) {
            clearSession(ctx, sessionId);
            return "Conversation cleared. Saved Hermes memories and skills are kept.";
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
            return AuraAiWorkspace.execShell(ctx, cmd.substring(7).trim(), false);
        }
        return null; // Not a local slash command -> pass to AI model
    }

    private static String stripToolTags(String text) {
        if (text == null) return "";
        return TOOL_PATTERN.matcher(text).replaceAll("").trim();
    }

    private static void postStatus(RunCallback cb, String s) {
        if (cb != null) MAIN.post(() -> cb.onStatus(s));
    }

    private static void postStream(RunCallback cb, String s) {
        if (cb != null) MAIN.post(() -> cb.onStreamText(s));
    }

    private static void finish(RunCallback cb, UiMessage m) {
        if (cb != null) MAIN.post(() -> cb.onFinished(m));
    }
}
