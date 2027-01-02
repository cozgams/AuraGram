package org.auragram;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.ChatObject;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.SendMessagesHelper;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.BottomSheet;
import org.telegram.ui.Components.LayoutHelper;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * Smart Message Trigger Rules for AuraGram v45.7.
 * Zero-overhead when no rules are enabled (<1 us fast path).
 * Protects 777000, secret chats, own outgoing messages, and enforces per-rule + global rate limits.
 */
public final class AuraTriggerEngine {

    private static final String PREFS = "auragram_triggers";
    private static final String KEY_RULES = "rules_json";
    private static final String KEY_LOGS = "logs_json";
    private static final int MAX_RULES = 25;
    private static final int MAX_LOGS = 40;
    private static final int MAX_SEEN_IDS = 256;
    private static final int MAX_RUNS_PER_5MIN = 10;
    private static final int MAX_PENDING = 8;

    private static final ExecutorService TRIGGER_EXEC =
            Executors.newSingleThreadExecutor(AuraUiHelper.daemonFactory("AuraTriggerExec"));
    private static final AtomicInteger PENDING = new AtomicInteger(0);
    private static final Set<String> SEEN_IDS = Collections.synchronizedSet(new LinkedHashSet<>());
    private static final Deque<Long> RUN_TIMESTAMPS = new ArrayDeque<>();
    private static final ConcurrentHashMap<String, Long> LAST_FIRE_MS = new ConcurrentHashMap<>();
    private static volatile Boolean HAS_ENABLED_CACHE = null;

    public static final String ACTION_AI_NOTIFY = "ai_notify";
    public static final String ACTION_SAVE_NOTE = "save_note";
    public static final String ACTION_AI_REPLY = "ai_reply";
    public static final String ACTION_AI_RUN = "ai_run";

    public static final String[] ACTION_TYPES = new String[]{
            ACTION_AI_NOTIFY, ACTION_SAVE_NOTE, ACTION_AI_REPLY, ACTION_AI_RUN
    };
    public static final String[] ACTION_LABELS = new String[]{
            "AI + Push Alert (Safe)",
            "Save to Workspace Note",
            "AI Auto-Reply in Chat",
            "Run Full AI Agent"
    };

    public static final class TriggerRule {
        public String id = "";
        public String name = "";
        public boolean enabled = true;
        public String chatFilter = "*";
        public String keywordFilter = "";
        public String actionType = ACTION_AI_NOTIFY;
        public String instruction = "";
        public int cooldownSec = 60;
        public int triggerCount = 0;
        public long lastTriggeredMs = 0L;

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("id", id != null ? id : "");
                o.put("name", name != null ? name : "");
                o.put("enabled", enabled);
                o.put("chatFilter", chatFilter != null ? chatFilter : "*");
                o.put("keywordFilter", keywordFilter != null ? keywordFilter : "");
                o.put("actionType", actionType != null ? actionType : ACTION_AI_NOTIFY);
                o.put("instruction", instruction != null ? instruction : "");
                o.put("cooldownSec", Math.max(15, cooldownSec));
                o.put("triggerCount", triggerCount);
                o.put("lastTriggeredMs", lastTriggeredMs);
            } catch (Throwable ignore) {
            }
            return o;
        }

        public static TriggerRule fromJson(JSONObject o) {
            TriggerRule r = new TriggerRule();
            if (o == null) return r;
            r.id = o.isNull("id") ? "" : o.optString("id", "");
            r.name = o.isNull("name") ? "" : o.optString("name", "");
            r.enabled = o.optBoolean("enabled", true);
            r.chatFilter = o.isNull("chatFilter") ? "*" : o.optString("chatFilter", "*");
            r.keywordFilter = o.isNull("keywordFilter") ? "" : o.optString("keywordFilter", "");
            r.actionType = o.isNull("actionType") ? ACTION_AI_NOTIFY : o.optString("actionType", ACTION_AI_NOTIFY);
            r.instruction = o.isNull("instruction") ? "" : o.optString("instruction", "");
            r.cooldownSec = Math.max(15, o.optInt("cooldownSec", 60));
            r.triggerCount = Math.max(0, o.optInt("triggerCount", 0));
            r.lastTriggeredMs = Math.max(0L, o.optLong("lastTriggeredMs", 0L));
            if (TextUtils.isEmpty(r.id)) r.id = shortId();
            return r;
        }
    }

    private AuraTriggerEngine() {
    }

    private static String shortId() {
        return "tr_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }

    public static boolean hasEnabledRules(Context ctx) {
        Boolean cached = HAS_ENABLED_CACHE;
        if (cached != null) return cached;
        if (ctx == null) return false;
        boolean any = false;
        for (TriggerRule r : loadRules(ctx)) {
            if (r.enabled) { any = true; break; }
        }
        HAS_ENABLED_CACHE = any;
        return any;
    }

    public static int countEnabled(Context ctx) {
        int n = 0;
        for (TriggerRule r : loadRules(ctx)) {
            if (r.enabled) n++;
        }
        return n;
    }

    public static synchronized List<TriggerRule> loadRules(Context ctx) {
        List<TriggerRule> out = new ArrayList<>();
        if (ctx == null) return out;
        SharedPreferences p = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        try {
            JSONArray arr = new JSONArray(p.getString(KEY_RULES, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                TriggerRule r = TriggerRule.fromJson(o);
                if (!TextUtils.isEmpty(r.name)) out.add(r);
            }
        } catch (Throwable ignore) {
        }
        return out;
    }

    public static synchronized void saveRules(Context ctx, List<TriggerRule> list) {
        if (ctx == null) return;
        JSONArray arr = new JSONArray();
        boolean any = false;
        if (list != null) {
            int count = 0;
            for (TriggerRule r : list) {
                if (r == null || TextUtils.isEmpty(r.name)) continue;
                if (r.enabled) any = true;
                arr.put(r.toJson());
                if (++count >= MAX_RULES) break;
            }
        }
        HAS_ENABLED_CACHE = any;
        ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_RULES, arr.toString()).apply();
    }

    public static JSONArray exportJson(Context ctx) {
        JSONArray arr = new JSONArray();
        for (TriggerRule r : loadRules(ctx)) arr.put(r.toJson());
        return arr;
    }

    public static void importJson(Context ctx, JSONArray arr) {
        if (ctx == null || arr == null) return;
        List<TriggerRule> list = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null) list.add(TriggerRule.fromJson(o));
        }
        saveRules(ctx, list);
    }

    public static TriggerRule findRule(Context ctx, String nameOrId) {
        if (TextUtils.isEmpty(nameOrId)) return null;
        String q = nameOrId.trim().toLowerCase(Locale.US);
        List<TriggerRule> list = loadRules(ctx);
        for (TriggerRule r : list) {
            if (r.id.equalsIgnoreCase(q) || r.name.equalsIgnoreCase(q)) return r;
        }
        TriggerRule match = null;
        for (TriggerRule r : list) {
            if (r.name.toLowerCase(Locale.US).contains(q)) {
                if (match != null) return null;
                match = r;
            }
        }
        return match;
    }

    private static synchronized void appendLog(Context app, String line) {
        try {
            SharedPreferences p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            JSONArray arr = new JSONArray(p.getString(KEY_LOGS, "[]"));
            String stamp = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date());
            arr.put("[" + stamp + "] " + line);
            while (arr.length() > MAX_LOGS) {
                arr.remove(0);
            }
            p.edit().putString(KEY_LOGS, arr.toString()).apply();
        } catch (Throwable ignore) {
        }
    }

    public static synchronized List<String> loadLogs(Context ctx) {
        List<String> out = new ArrayList<>();
        if (ctx == null) return out;
        try {
            JSONArray arr = new JSONArray(ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LOGS, "[]"));
            for (int i = arr.length() - 1; i >= 0; i--) {
                if (!arr.isNull(i)) out.add(arr.optString(i, ""));
            }
        } catch (Throwable ignore) {
        }
        return out;
    }

    public static synchronized void clearLogs(Context ctx) {
        if (ctx == null) return;
        ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_LOGS, "[]").apply();
    }

    public static void onIncomingMessages(int account, long dialogId, ArrayList<MessageObject> messages) {
        Context app = ApplicationLoader.applicationContext;
        if (app == null || !hasEnabledRules(app)) return;
        if (messages == null || messages.isEmpty()) return;
        if (dialogId == 777000L || dialogId == 42777L || DialogObject.isEncryptedDialog(dialogId)) return;

        List<TriggerRule> rules = loadRules(app);
        if (rules.isEmpty()) return;

        int serverNow = org.telegram.tgnet.ConnectionsManager.getInstance(account).getCurrentTime();
        long nowSec = serverNow > 0 ? serverNow : (System.currentTimeMillis() / 1000L);
        for (MessageObject m : messages) {
            if (m == null || m.isOut() || m.messageOwner == null) continue;
            long msgDateSec = m.messageOwner.date;
            if (msgDateSec > 0L && (nowSec - msgDateSec) > 180L) continue;
            CharSequence cs = !TextUtils.isEmpty(m.messageText) ? m.messageText : m.messageOwner.message;
            String text = cs != null ? cs.toString().trim() : "";
            if (text.isEmpty()) continue;

            String dedupKey = account + ":" + dialogId + ":" + m.getId();
            synchronized (SEEN_IDS) {
                if (SEEN_IDS.contains(dedupKey)) continue;
                if (SEEN_IDS.size() >= MAX_SEEN_IDS) {
                    java.util.Iterator<String> it = SEEN_IDS.iterator();
                    if (it.hasNext()) { it.next(); it.remove(); }
                }
                SEEN_IDS.add(dedupKey);
            }

            String[] meta = resolveChatMeta(account, dialogId);
            String chatTitle = meta[0];
            String chatUsername = meta[1];
            long now = System.currentTimeMillis();

            for (TriggerRule rule : rules) {
                if (!rule.enabled) continue;
                if (!matchesChat(rule.chatFilter, dialogId, chatTitle, chatUsername)) continue;
                if (!matchesKeyword(rule.keywordFilter, text)) continue;
                Long prevTs = LAST_FIRE_MS.get(rule.id);
                long lastTs = prevTs != null ? Math.max(rule.lastTriggeredMs, prevTs) : rule.lastTriggeredMs;
                if (now - lastTs < Math.max(15, rule.cooldownSec) * 1000L) continue;
                if (PENDING.get() >= MAX_PENDING) break;
                if (!reserveGlobalSlot(now)) break;

                LAST_FIRE_MS.put(rule.id, now);
                rule.lastTriggeredMs = now;
                rule.triggerCount++;
                final TriggerRule snap = TriggerRule.fromJson(rule.toJson());
                final String msgText = text.length() > 2500 ? text.substring(0, 2500) : text;
                PENDING.incrementAndGet();
                TRIGGER_EXEC.execute(() -> {
                    try {
                        updateRuleStats(app, snap.id, snap.lastTriggeredMs);
                        executeRule(app, account, dialogId, chatTitle, msgText, snap);
                    } finally {
                        PENDING.decrementAndGet();
                    }
                });
            }
        }
    }

    private static boolean reserveGlobalSlot(long now) {
        synchronized (RUN_TIMESTAMPS) {
            long cutoff = now - 5L * 60L * 1000L;
            while (!RUN_TIMESTAMPS.isEmpty() && RUN_TIMESTAMPS.peekFirst() < cutoff) {
                RUN_TIMESTAMPS.removeFirst();
            }
            if (RUN_TIMESTAMPS.size() >= MAX_RUNS_PER_5MIN) return false;
            RUN_TIMESTAMPS.addLast(now);
            return true;
        }
    }

    private static synchronized void updateRuleStats(Context app, String id, long ts) {
        List<TriggerRule> list = loadRules(app);
        for (TriggerRule r : list) {
            if (r.id.equals(id)) {
                r.triggerCount++;
                r.lastTriggeredMs = Math.max(r.lastTriggeredMs, ts);
                break;
            }
        }
        saveRules(app, list);
    }

    private static String[] resolveChatMeta(int account, long dialogId) {
        String title = String.valueOf(dialogId);
        String username = "";
        try {
            MessagesController mc = MessagesController.getInstance(account);
            if (dialogId > 0) {
                TLRPC.User u = mc.getUser(dialogId);
                if (u != null) {
                    String fn = (u.first_name != null ? u.first_name : "") + (u.last_name != null ? (" " + u.last_name) : "");
                    if (!TextUtils.isEmpty(fn.trim())) title = fn.trim();
                    if (!TextUtils.isEmpty(u.username)) username = u.username;
                }
            } else if (dialogId < 0) {
                TLRPC.Chat c = mc.getChat(-dialogId);
                if (c != null) {
                    if (!TextUtils.isEmpty(c.title)) title = c.title;
                    if (!TextUtils.isEmpty(c.username)) username = c.username;
                }
            }
        } catch (Throwable ignore) {
        }
        return new String[]{title, username};
    }

    private static boolean matchesChat(String filter, long dialogId, String title, String username) {
        if (TextUtils.isEmpty(filter) || "*".equals(filter.trim())) return true;
        String f = filter.trim();
        String fl = f.toLowerCase(Locale.US);
        if (f.matches("^-?\\d+$")) {
            String raw = String.valueOf(dialogId);
            if (f.equals(raw)) return true;
            if (f.startsWith("-100") && ("-" + f.substring(4)).equals(raw)) return true;
            if (raw.startsWith("-") && ("-100" + raw.substring(1)).equals(f)) return true;
            return false;
        }
        if (fl.startsWith("@")) fl = fl.substring(1);
        if (!TextUtils.isEmpty(username) && username.toLowerCase(Locale.US).equals(fl)) return true;
        return !TextUtils.isEmpty(title) && title.toLowerCase(Locale.US).contains(fl);
    }

    private static boolean matchesKeyword(String filter, String text) {
        if (TextUtils.isEmpty(filter)) return true;
        String f = filter.trim();
        if (f.isEmpty()) return true;
        if (f.startsWith("/") && f.endsWith("/") && f.length() > 2) {
            try {
                return Pattern.compile(f.substring(1, f.length() - 1), Pattern.CASE_INSENSITIVE).matcher(text).find();
            } catch (Throwable ignore) {
                return false;
            }
        }
        String low = text.toLowerCase(Locale.US);
        for (String tok : f.split(",")) {
            String k = tok.trim().toLowerCase(Locale.US);
            if (!k.isEmpty() && low.contains(k)) return true;
        }
        return false;
    }

    private static void executeRule(Context app, int account, long dialogId, String chatTitle, String msgText, TriggerRule rule) {
        try {
            String stamp = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date());
            if (ACTION_SAVE_NOTE.equals(rule.actionType)) {
                appendWorkspaceFile(app, "triggers/notes.md",
                        "### " + stamp + " · " + rule.name + " (" + chatTitle + ")\n" + msgText + "\n\n");
                appendLog(app, rule.name + " [save_note] matched in " + chatTitle);
                return;
            }
            if (ACTION_AI_RUN.equals(rule.actionType)) {
                String prompt = (TextUtils.isEmpty(rule.instruction) ? "Summarize and act on this incoming Telegram message." : rule.instruction)
                        + "\n\n[Chat: " + chatTitle + "]\n" + msgText;
                String res = AuraAiAgent.runHeadlessAutomationSync(app, prompt, null, null, true);
                appendWorkspaceFile(app, "triggers/log.md",
                        "### " + stamp + " · " + rule.name + " (" + chatTitle + ")\n" + res + "\n\n");
                appendLog(app, rule.name + " [ai_run] ran for " + chatTitle);
                return;
            }

            List<AuraAiKeyRouter.ChatMsg> msgs = new ArrayList<>();
            if (ACTION_AI_REPLY.equals(rule.actionType)) {
                if (AuraAiAgent.isProtectSecrets(app) && (dialogId == 777000L || dialogId == 42777L || DialogObject.isEncryptedDialog(dialogId))) {
                    return;
                }
                if (dialogId > 0 && (TextUtils.isEmpty(rule.chatFilter) || "*".equals(rule.chatFilter.trim()))) {
                    TLRPC.User u = MessagesController.getInstance(account).getUser(dialogId);
                    if (u != null && (u.bot || u.support)) {
                        appendLog(app, rule.name + " [ai_reply] skipped bot/support chat " + chatTitle);
                        return;
                    }
                }
                if (dialogId < 0) {
                    TLRPC.Chat ch = MessagesController.getInstance(account).getChat(-dialogId);
                    if (ch != null && ChatObject.isChannel(ch) && !ch.megagroup
                            && !ch.creator && (ch.admin_rights == null || !ch.admin_rights.post_messages)) {
                        appendLog(app, rule.name + " [ai_reply] skipped read-only channel " + chatTitle);
                        return;
                    }
                }
                msgs.add(new AuraAiKeyRouter.ChatMsg("system",
                        "You are replying automatically to a Telegram message. Be concise, natural, and helpful. Output only the reply text."));
                msgs.add(new AuraAiKeyRouter.ChatMsg("user",
                        "Instruction: " + (TextUtils.isEmpty(rule.instruction) ? "Write a helpful brief reply." : rule.instruction)
                                + "\nChat: " + chatTitle + "\nIncoming message: " + msgText));
                AuraAiKeyRouter.CompletionResult cr = AuraAiKeyRouter.complete(app, msgs, AuraAiKeyRouter.TIER_FAST, false, null, null);
                if (cr != null && cr.ok && !TextUtils.isEmpty(cr.text)) {
                    String reply = stripThinkForTrigger(cr.text);
                    if (TextUtils.isEmpty(reply)) {
                        appendLog(app, rule.name + " [ai_reply] skipped empty cleaned reply");
                        return;
                    }
                    if (reply.length() > 1500) reply = reply.substring(0, 1500);
                    final String sendTxt = reply;
                    AndroidUtilities.runOnUIThread(() -> {
                        try {
                            SendMessagesHelper.getInstance(account).sendMessage(SendMessagesHelper.SendMessageParams.of(sendTxt, dialogId));
                        } catch (Throwable ignore) {
                        }
                    });
                    appendLog(app, rule.name + " [ai_reply] replied in " + chatTitle);
                } else {
                    appendLog(app, rule.name + " [ai_reply] failed: " + (cr != null ? cr.error : "no response"));
                }
                return;
            }

            // Default: ai_notify
            msgs.add(new AuraAiKeyRouter.ChatMsg("system",
                    "Summarize or analyze this incoming Telegram message in 2-3 short lines."));
            msgs.add(new AuraAiKeyRouter.ChatMsg("user",
                    "Instruction: " + (TextUtils.isEmpty(rule.instruction) ? "Highlight the key point or action." : rule.instruction)
                            + "\nChat: " + chatTitle + "\nMessage: " + msgText));
            AuraAiKeyRouter.CompletionResult cr = AuraAiKeyRouter.complete(app, msgs, AuraAiKeyRouter.TIER_FAST, false, null, null);
            String cleaned = (cr != null && cr.ok && !TextUtils.isEmpty(cr.text)) ? stripThinkForTrigger(cr.text) : "";
            String out = !TextUtils.isEmpty(cleaned) ? cleaned : msgText;
            appendWorkspaceFile(app, "triggers/log.md",
                    "### " + stamp + " · " + rule.name + " (" + chatTitle + ")\n" + out + "\n\n");
            if (!TextUtils.isEmpty(AuraBuiltInPlugins.getNtfyTopic(app))) {
                AuraBuiltInPlugins.sendNtfyPush(app, "", "Trigger: " + rule.name, out, "default");
            }
            appendLog(app, rule.name + " [ai_notify] ran for " + chatTitle);
        } catch (Throwable e) {
            appendLog(app, rule.name + " error: " + AuraUiHelper.friendlyNetworkError(e, "Trigger execution failed"));
        }
    }

    private static String stripThinkForTrigger(String raw) {
        if (raw == null) return "";
        String s = raw.replaceAll("(?is)<think(?:ing)?>.*?</think(?:ing)?>", "");
        int unclosed = s.toLowerCase(Locale.US).indexOf("<think");
        if (unclosed >= 0) s = s.substring(0, unclosed);
        return s.trim();
    }

    private static void appendWorkspaceFile(Context app, String relPath, String addition) {
        try {
            String cur = AuraAiWorkspace.readFile(app, relPath);
            if (cur == null || cur.startsWith("File not found:") || cur.startsWith("Error:") || cur.startsWith("ERROR:")) {
                cur = "";
            }
            if (cur.length() > 40_000) {
                cur = cur.substring(cur.length() - 30_000);
            }
            AuraAiWorkspace.writeFileInternal(app, relPath, cur + addition, false);
        } catch (Throwable ignore) {
        }
    }

    private static String labelForAction(String actionType) {
        for (int i = 0; i < ACTION_TYPES.length; i++) {
            if (ACTION_TYPES[i].equals(actionType)) return ACTION_LABELS[i];
        }
        return ACTION_LABELS[0];
    }

    public static void showTriggersSheet(BaseFragment host, Context ctx, Runnable onChanged) {
        if (host == null || ctx == null) return;
        AuraUiHelper.SheetRootLayout root = AuraUiHelper.createBottomSheetRoot(
                ctx, "Message Triggers", "Auto-react to matching incoming messages. Off until you add a rule.");

        ScrollView sv = new ScrollView(ctx);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout listCol = new LinearLayout(ctx);
        listCol.setOrientation(LinearLayout.VERTICAL);
        listCol.setPadding(0, AndroidUtilities.dp(6), 0, AndroidUtilities.dp(4));
        sv.addView(listCol, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        int maxH = Math.min(AndroidUtilities.dp(340), (int) (ctx.getResources().getDisplayMetrics().heightPixels * 0.46f));
        root.addView(sv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, maxH));
        root.setFlexChild(sv, maxH);

        LinearLayout footer = new LinearLayout(ctx);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        TextView logsBtn = new TextView(ctx);
        logsBtn.setText("View Logs");
        logsBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        logsBtn.setTypeface(AndroidUtilities.bold());
        logsBtn.setTextColor(AuraUiHelper.softGrayText());
        logsBtn.setGravity(Gravity.CENTER);
        logsBtn.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(11), AndroidUtilities.dp(12), AndroidUtilities.dp(11));
        logsBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.softGrayBg(), 0, 14));
        footer.addView(logsBtn, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 0.9f, 0, 0, 8, 0));

        TextView addBtn = new TextView(ctx);
        addBtn.setText("+ Add Rule");
        addBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        addBtn.setTypeface(AndroidUtilities.bold());
        addBtn.setTextColor(Color.WHITE);
        addBtn.setGravity(Gravity.CENTER);
        addBtn.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(11), AndroidUtilities.dp(12), AndroidUtilities.dp(11));
        addBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.accentBlue(), 0, 14));
        footer.addView(addBtn, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1.1f));
        root.addView(footer, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 10, 0, 2));

        final BottomSheet sheet = new BottomSheet.Builder(ctx, true)
                .setApplyTopPadding(false)
                .setApplyBottomPadding(false)
                .setCustomView(root)
                .create();
        AuraUiHelper.configureScrollableSheet(sheet, sv, true);
        final List<android.app.Dialog> childDialogs = new ArrayList<>();
        sheet.setOnDismissListener(d -> {
            for (android.app.Dialog cd : new ArrayList<>(childDialogs)) {
                try { if (cd != null && cd.isShowing()) cd.dismiss(); } catch (Throwable ignore) {}
            }
            childDialogs.clear();
        });

        Runnable[] render = new Runnable[1];
        render[0] = () -> {
            listCol.removeAllViews();
            List<TriggerRule> rules = loadRules(ctx);
            if (rules.isEmpty()) {
                TextView empty = new TextView(ctx);
                empty.setText("No trigger rules yet. Add a rule to auto-save notes, send AI push alerts, or auto-reply in chosen chats.");
                empty.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f);
                empty.setTextColor(AuraUiHelper.textSecondary());
                empty.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(18), AndroidUtilities.dp(8), AndroidUtilities.dp(18));
                empty.setGravity(Gravity.CENTER);
                listCol.addView(empty);
                return;
            }
            for (final TriggerRule r : rules) {
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.surfaceAltBg(), AuraUiHelper.cardBorder(), 14));
                row.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(10), AndroidUtilities.dp(12), AndroidUtilities.dp(10));

                LinearLayout top = new LinearLayout(ctx);
                top.setOrientation(LinearLayout.HORIZONTAL);
                top.setGravity(Gravity.CENTER_VERTICAL);
                TextView nameTv = new TextView(ctx);
                nameTv.setText(r.name);
                nameTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f);
                nameTv.setTypeface(AndroidUtilities.bold());
                nameTv.setTextColor(AuraUiHelper.textPrimary());
                nameTv.setSingleLine(true);
                nameTv.setEllipsize(TextUtils.TruncateAt.END);
                top.addView(nameTv, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 0, 0, 8, 0));

                TextView pill = new TextView(ctx);
                pill.setText(r.enabled ? "ON" : "OFF");
                pill.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
                pill.setTypeface(AndroidUtilities.bold());
                pill.setTextColor(r.enabled ? Color.WHITE : AuraUiHelper.textSecondary());
                pill.setBackground(AuraUiHelper.makeRoundedDrawable(r.enabled ? AuraUiHelper.accentBlue() : AuraUiHelper.cardBorder(), 0, 9));
                pill.setPadding(AndroidUtilities.dp(9), AndroidUtilities.dp(3), AndroidUtilities.dp(9), AndroidUtilities.dp(3));
                top.addView(pill);
                row.addView(top);

                String meta = "Chat: " + (TextUtils.isEmpty(r.chatFilter) ? "*" : r.chatFilter)
                        + " · Keywords: " + (TextUtils.isEmpty(r.keywordFilter) ? "any" : r.keywordFilter)
                        + "\nAction: " + labelForAction(r.actionType) + " · Runs: " + r.triggerCount;
                TextView subTv = new TextView(ctx);
                subTv.setText(meta);
                subTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f);
                subTv.setTextColor(AuraUiHelper.textSecondary());
                subTv.setPadding(0, AndroidUtilities.dp(3), 0, 0);
                row.addView(subTv);

                row.setOnClickListener(v -> {
                    AlertDialog.Builder db = new AlertDialog.Builder(ctx);
                    db.setTitle(r.name);
                    String[] opts = new String[]{r.enabled ? "Pause Rule (OFF)" : "Enable Rule (ON)", "Edit Rule", "Delete Rule"};
                    db.setItems(opts, (d, which) -> {
                        if (which == 0) {
                            List<TriggerRule> cur = loadRules(ctx);
                            for (TriggerRule item : cur) {
                                if (item.id.equals(r.id)) { item.enabled = !item.enabled; break; }
                            }
                            saveRules(ctx, cur);
                            render[0].run();
                            if (onChanged != null) onChanged.run();
                        } else if (which == 1) {
                            showEditRuleDialog(host, ctx, childDialogs, r, () -> { render[0].run(); if (onChanged != null) onChanged.run(); });
                        } else if (which == 2) {
                            List<TriggerRule> cur = loadRules(ctx);
                            cur.removeIf(x -> x.id.equals(r.id));
                            saveRules(ctx, cur);
                            render[0].run();
                            if (onChanged != null) onChanged.run();
                        }
                    });
                    showChildDialog(host, childDialogs, db.create());
                });
                listCol.addView(row, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));
            }
        };

        logsBtn.setOnClickListener(v -> {
            List<String> logs = loadLogs(ctx);
            AlertDialog.Builder db = new AlertDialog.Builder(ctx);
            db.setTitle("Trigger Activity Logs");
            db.setMessage(logs.isEmpty() ? "No trigger executions recorded yet." : TextUtils.join("\n", logs));
            if (!logs.isEmpty()) {
                db.setNeutralButton("Clear Logs", (d, w) -> {
                    clearLogs(ctx);
                    AuraUiHelper.showSuccessBulletin(host, "Trigger logs cleared");
                });
            }
            db.setPositiveButton("Close", null);
            showChildDialog(host, childDialogs, db.create());
        });
        addBtn.setOnClickListener(v -> showEditRuleDialog(host, ctx, childDialogs, null, () -> { render[0].run(); if (onChanged != null) onChanged.run(); }));
        render[0].run();
        host.showDialog(sheet);
    }

    private static void showChildDialog(BaseFragment host, List<android.app.Dialog> tracked, android.app.Dialog child) {
        if (host == null || child == null) return;
        android.app.Activity act = host.getParentActivity();
        if (act == null || act.isFinishing() || (android.os.Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) {
            return;
        }
        if (tracked != null) {
            tracked.add(child);
            child.setOnDismissListener(d -> tracked.remove(child));
        }
        child.show();
    }

    private static void showEditRuleDialog(BaseFragment host, Context ctx, List<android.app.Dialog> parentTracked, TriggerRule existing, Runnable onSaved) {
        LinearLayout form = new LinearLayout(ctx);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(AndroidUtilities.dp(18), AndroidUtilities.dp(8), AndroidUtilities.dp(18), AndroidUtilities.dp(4));

        final List<android.app.Dialog> nestedTracked = new ArrayList<>();
        final int[] actionIdx = new int[]{0};
        if (existing != null) {
            for (int i = 0; i < ACTION_TYPES.length; i++) {
                if (ACTION_TYPES[i].equals(existing.actionType)) { actionIdx[0] = i; break; }
            }
        }
        EditText nameEt = AuraUiHelper.createStyledInput(ctx, "Rule name (e.g. Save OTP Links)", existing != null ? existing.name : "", false);
        EditText chatEt = AuraUiHelper.createStyledInput(ctx, "Chat filter (*, name, @user, ID)", existing != null ? existing.chatFilter : "*", false);
        EditText kwEt = AuraUiHelper.createStyledInput(ctx, "Keywords (comma or /regex/)", existing != null ? existing.keywordFilter : "", false);
        EditText instEt = AuraUiHelper.createStyledInput(ctx, "AI instruction (optional)", existing != null ? existing.instruction : "", false);
        TextView actionBtn = new TextView(ctx);
        actionBtn.setText("Action: " + ACTION_LABELS[actionIdx[0]]);
        actionBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f);
        actionBtn.setTypeface(AndroidUtilities.bold());
        actionBtn.setTextColor(AuraUiHelper.softBlueText());
        actionBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 12));
        actionBtn.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(10), AndroidUtilities.dp(12), AndroidUtilities.dp(10));
        actionBtn.setOnClickListener(v -> {
            AlertDialog.Builder ab = new AlertDialog.Builder(ctx);
            ab.setTitle("Choose Trigger Action");
            ab.setItems(ACTION_LABELS, (d, which) -> {
                actionIdx[0] = which;
                actionBtn.setText("Action: " + ACTION_LABELS[which]);
            });
            showChildDialog(host, nestedTracked, ab.create());
        });

        form.addView(nameEt, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));
        form.addView(chatEt, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));
        form.addView(kwEt, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));
        form.addView(actionBtn, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));
        form.addView(instEt, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        ScrollView sv = new ScrollView(ctx);
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(form);

        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle(existing != null ? "Edit Trigger Rule" : "Add Trigger Rule");
        b.setView(sv);
        b.setPositiveButton("Save", null);
        b.setNegativeButton("Cancel", null);
        AlertDialog parentDlg = b.create();
        parentDlg.setOnDismissListener(d -> {
            if (parentTracked != null) parentTracked.remove(parentDlg);
            for (android.app.Dialog cd : new ArrayList<>(nestedTracked)) {
                try { if (cd != null && cd.isShowing()) cd.dismiss(); } catch (Throwable ignore) {}
            }
            nestedTracked.clear();
        });
        android.app.Activity act = host.getParentActivity();
        if (act == null || act.isFinishing() || (android.os.Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) {
            return;
        }
        if (parentTracked != null) parentTracked.add(parentDlg);
        parentDlg.show();
        android.view.View pos = parentDlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
        if (pos != null) {
            pos.setOnClickListener(v -> {
                String name = nameEt.getText().toString().trim();
                if (TextUtils.isEmpty(name)) {
                    nameEt.setError("Rule name is required");
                    nameEt.requestFocus();
                    android.widget.Toast.makeText(ctx, "Rule name is required", android.widget.Toast.LENGTH_SHORT).show();
                    return;
                }
                String kwVal = kwEt.getText().toString().trim();
                if (kwVal.startsWith("/") && kwVal.endsWith("/") && kwVal.length() > 2) {
                    try {
                        java.util.regex.Pattern.compile(kwVal.substring(1, kwVal.length() - 1));
                    } catch (java.util.regex.PatternSyntaxException pse) {
                        kwEt.setError("Invalid regex pattern");
                        kwEt.requestFocus();
                        android.widget.Toast.makeText(ctx, "Invalid regex pattern", android.widget.Toast.LENGTH_SHORT).show();
                        return;
                    }
                }
                List<TriggerRule> list = loadRules(ctx);
                String cf = chatEt.getText().toString().trim();
                String normChat = TextUtils.isEmpty(cf) ? "*" : cf;
                if (existing != null) {
                    for (TriggerRule r : list) {
                        if (r.id.equals(existing.id)) {
                            r.name = name;
                            r.chatFilter = normChat;
                            r.keywordFilter = kwEt.getText().toString().trim();
                            r.actionType = ACTION_TYPES[actionIdx[0]];
                            r.instruction = instEt.getText().toString().trim();
                            break;
                        }
                    }
                } else {
                    TriggerRule r = new TriggerRule();
                    r.id = shortId();
                    r.name = name;
                    r.enabled = true;
                    r.chatFilter = normChat;
                    r.keywordFilter = kwEt.getText().toString().trim();
                    r.actionType = ACTION_TYPES[actionIdx[0]];
                    r.instruction = instEt.getText().toString().trim();
                    list.add(0, r);
                }
                saveRules(ctx, list);
                if (onSaved != null) onSaved.run();
                parentDlg.dismiss();
                AuraUiHelper.showSuccessBulletin(host, "Saved trigger rule: " + name);
            });
        }
    }

    public static String handleTool(Context ctx, String action, String nameOrId, String chatFilter,
                                    String keywordFilter, String actionType, String instruction,
                                    int cooldownSec, boolean enabled) {
        String act = action != null ? action.trim().toLowerCase(Locale.US) : "list";
        switch (act) {
            case "list": {
                List<TriggerRule> list = loadRules(ctx);
                if (list.isEmpty()) return "No message trigger rules configured (Off).";
                StringBuilder sb = new StringBuilder();
                sb.append("Message Triggers (").append(list.size()).append("):\n");
                for (TriggerRule r : list) {
                    sb.append("- ").append(r.name).append(" [id=").append(r.id).append(", ")
                            .append(r.enabled ? "ON" : "OFF").append(", action=").append(r.actionType)
                            .append(", chat=").append(TextUtils.isEmpty(r.chatFilter) ? "*" : r.chatFilter)
                            .append(", keywords=").append(TextUtils.isEmpty(r.keywordFilter) ? "any" : r.keywordFilter)
                            .append(", runs=").append(r.triggerCount).append("]\n");
                }
                return sb.toString().trim();
            }
            case "create": {
                if (TextUtils.isEmpty(nameOrId)) return "ERROR: name is required to create a trigger rule.";
                List<TriggerRule> list = loadRules(ctx);
                if (list.size() >= MAX_RULES) return "ERROR: Maximum of " + MAX_RULES + " trigger rules reached.";
                String at = !TextUtils.isEmpty(actionType) ? actionType.trim().toLowerCase(Locale.US) : ACTION_AI_NOTIFY;
                boolean validAt = ACTION_AI_NOTIFY.equals(at) || ACTION_SAVE_NOTE.equals(at)
                        || ACTION_AI_REPLY.equals(at) || ACTION_AI_RUN.equals(at);
                if (!validAt) return "ERROR: Unknown actionType '" + at + "'. Use: ai_notify, save_note, ai_reply, ai_run.";
                TriggerRule r = new TriggerRule();
                r.id = shortId();
                r.name = nameOrId.trim();
                r.enabled = true;
                r.chatFilter = TextUtils.isEmpty(chatFilter) ? "*" : chatFilter.trim();
                r.keywordFilter = keywordFilter != null ? keywordFilter.trim() : "";
                r.actionType = at;
                r.instruction = instruction != null ? instruction.trim() : "";
                r.cooldownSec = Math.max(15, cooldownSec > 0 ? cooldownSec : 60);
                list.add(0, r);
                saveRules(ctx, list);
                return "Created trigger rule '" + r.name + "' (id=" + r.id + ", action=" + r.actionType + ").";
            }
            case "toggle": {
                TriggerRule target = findRule(ctx, nameOrId);
                if (target == null) return "ERROR: Trigger rule not found: " + nameOrId;
                List<TriggerRule> list = loadRules(ctx);
                for (TriggerRule r : list) {
                    if (r.id.equals(target.id)) { r.enabled = enabled; break; }
                }
                saveRules(ctx, list);
                return "Trigger rule '" + target.name + "' is now " + (enabled ? "ON." : "OFF.");
            }
            case "delete": {
                TriggerRule target = findRule(ctx, nameOrId);
                if (target == null) return "ERROR: Trigger rule not found: " + nameOrId;
                List<TriggerRule> list = loadRules(ctx);
                list.removeIf(x -> x.id.equals(target.id));
                saveRules(ctx, list);
                return "Deleted trigger rule '" + target.name + "'.";
            }
            case "logs": {
                List<String> logs = loadLogs(ctx);
                if (logs.isEmpty()) return "No trigger logs recorded yet.";
                return TextUtils.join("\n", logs);
            }
            case "clear_logs": {
                clearLogs(ctx);
                return "Cleared trigger activity logs.";
            }
            default:
                return "ERROR: Unknown trigger action '" + act + "'. Use: list, create, toggle, delete, logs, clear_logs.";
        }
    }
}
