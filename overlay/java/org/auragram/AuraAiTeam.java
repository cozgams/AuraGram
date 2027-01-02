package org.auragram;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;

import org.telegram.messenger.ApplicationLoader;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Automatic Multi-Model AI Team Engine ("Lovable / Replit Agent" Style — v20):
 * - Zero slash commands needed! Talk normally to Aura AI:
 *     * Simple chats -> 1 fast model (0.6s, saves free quotas)
 *     * Complex builds, coding, research, planning, or analysis ->
 *       Automatically wakes up your selected AI models to collaborate & review each other:
 *         1. Architect (Reasoner) + Researcher run in parallel
 *         2. Builder (Coder) creates/writes the solution or Mini App HTML/JS files
 *         3. Cross-Model Reviewer (a DIFFERENT model!) inspects and requests fixes automatically
 *         4. Clean unified final answer + collapsible "Team Discussion" trace + Live Preview button!
 * - Works out of the box with ZERO external API keys using your 3 built-in free Cloudflare
 *   specialists (Llama 3.3 70B / Qwen 2.5 Coder 32B / Mistral Small 3.1 24B), and automatically
 *   promotes stronger user-added keys (Gemini 2.5 Pro, SambaNova DeepSeek-R1 671B, etc.).
 */
public final class AuraAiTeam {

    private static final String PREFS = "auragram_ai_team";
    private static final String KEY_TEAM_MODE = "ai_team_mode";

    public static final int TEAM_AUTO = 0;
    public static final int TEAM_ALWAYS = 1;
    public static final int TEAM_SINGLE = 2;

    public static final String[] TEAM_MODE_LABELS = new String[]{
            "Auto Team (Recommended)",
            "Always Multi-Model Team",
            "Single Model Only"
    };

    private static final ExecutorService TEAM_POOL = Executors.newFixedThreadPool(3, r -> {
        Thread t = new Thread(r, "AuraAiTeam");
        t.setDaemon(true);
        return t;
    });
    private static final Pattern FILE_BLOCK_PATTERN = Pattern.compile(
            "```(?:html|htm|css|js|javascript|ts|svg|json|md|txt|py)?\\s*file=[\"']?([a-zA-Z0-9_./-]+)[\"']?\\s*\\r?\\n(.*?)^```\\s*$",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE | Pattern.MULTILINE
    );

    private static boolean isPreviewablePath(String rel) {
        if (TextUtils.isEmpty(rel)) return false;
        String lower = rel.toLowerCase(Locale.US);
        return lower.endsWith(".html") || lower.endsWith(".htm") || lower.endsWith(".svg");
    }

    public interface TeamProgress {
        void onStatus(String status);
    }

    public static final class TeamResult {
        public String finalAnswer = "";
        public String teamTrace = "";
        public String previewRelPath = "";
        public String meta = "";
        public boolean ok = false;
    }

    private AuraAiTeam() {
    }

    private static SharedPreferences prefs(Context ctx) {
        Context app = ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
        return app != null ? app.getSharedPreferences(PREFS, Context.MODE_PRIVATE) : null;
    }

    public static int getTeamMode(Context ctx) {
        SharedPreferences p = prefs(ctx);
        return p != null ? p.getInt(KEY_TEAM_MODE, TEAM_AUTO) : TEAM_AUTO;
    }

    public static void setTeamMode(Context ctx, int mode) {
        SharedPreferences p = prefs(ctx);
        if (p != null) p.edit().putInt(KEY_TEAM_MODE, Math.max(0, Math.min(2, mode))).apply();
    }

    public static String getModeLabel(Context ctx) {
        int m = getTeamMode(ctx);
        if (m == TEAM_ALWAYS) return "Always Team";
        if (m == TEAM_SINGLE) return "Single";
        return "Auto Team";
    }

    /**
     * Automatically detects whether a normal user prompt benefits from Multi-Model Team collaboration
     * (Lovable / Replit style — zero slash commands required!).
     */
    public static boolean shouldActivateTeam(Context ctx, int aiMode, String userText, boolean hasImage) {
        if (hasImage || TextUtils.isEmpty(userText)) return false;
        int tm = getTeamMode(ctx);
        if (tm == TEAM_SINGLE) return false;
        if (aiMode == AuraAiAgent.MODE_CHAT || aiMode == AuraAiAgent.MODE_PLAN || aiMode == AuraAiAgent.MODE_TELEGRAM) {
            return false;
        }
        String lower = userText.toLowerCase(Locale.US).trim();
        if (lower.startsWith("/")) return false;
        if (userText.contains("[Attached File:")) return false;
        String[] questionPrefixes = new String[]{"why ", "how ", "what ", "explain ", "fix ", "debug ", "tell me "};
        for (String qp : questionPrefixes) {
            if (lower.startsWith(qp)) return false;
        }
        // Never hijack Telegram, App Control, MCP, Vault, Loop, or Workspace tool workflows into tool-less Team mode!
        String[] shortWordKeywords = new String[]{
                "bot", "pin", "tap", "read", "join", "leave", "open", "send", "resolve",
                "edit", "delete", "convert", "search", "chat", "cloud", "phone"
        };
        String[] phraseKeywords = new String[]{
                "telegram", "message", "unread", "vault", "account", "slot", "switch ", "setting",
                "/loop", "automation", "schedule", "routine", "backup", "cache", "login",
                "button", "click", "forward", "react", "mcp",
                "plugin", "skill", "shell", "termux", "inspect", "navigate", "mute", "archive",
                "translate", "mark all", "vps", "ssh", "node", "colab", "browser", "screenshot", "pdf",
                "qr ", "qr code", "transcribe", "voice", "tts", "speak", "publish", "cron", "terminal", "sandbox",
                "currency", "wikipedia", "bitcoin", "youtube", "paper", "wallet", "passkey", "stars",
                "connector", "connect ", "notion", "linear", "asana", "todoist", "zapier", "pipedream",
                "supabase", "slack", "jira", "figma", "canva", "github", "hubspot", "intercom", "stripe", "paypal",
                "opentable", "restaurant", "reservation", "arxiv", "pubmed", "tinyasr", "permission",
                "trigger", "workflow", "recipe"
        };
        boolean hasBuildVerb = lower.matches("(?s).*\\b(build|create|make|design|generate|code|develop|write)\\b.*");
        String[] buildNouns = new String[]{
                "mini app", "miniapp", "website", "web app", "landing page", "dashboard",
                "game", "calculator", "tracker", "app for", "html"
        };
        boolean isBuildAppPrompt = false;
        if (hasBuildVerb) {
            for (String kw : buildNouns) {
                if (lower.contains(kw)) { isBuildAppPrompt = true; break; }
            }
        }
        if (!isBuildAppPrompt) {
            for (String wk : shortWordKeywords) {
                if (java.util.regex.Pattern.compile("\\b" + wk + "\\b").matcher(lower).find()) return false;
            }
            for (String tk : phraseKeywords) {
                if (lower.contains(tk)) return false;
            }
            // Domain nouns only suppress Team mode on non-app-building prompts
            String[] domainToolWords = new String[]{"weather", "crypto", "image", "picture", "draw ", "imagine", "chart", "graph", "profile"};
            for (String dw : domainToolWords) {
                if (lower.contains(dw)) return false;
            }
        } else {
            // Hard-block even on build prompts only for explicit Telegram/Vault/MCP actions
            String[] hardBlock = new String[]{"vault", "mcp", "telegram account", "switch account", "/loop", "cron", "ssh", "vps", "passkey"};
            for (String hb : hardBlock) {
                if (lower.contains(hb)) return false;
            }
        }
        if (tm == TEAM_ALWAYS) return true;
        if (lower.length() < 18) return false;
        if (lower.contains("council") || lower.contains("models talk")
                || lower.contains("multi-model") || lower.contains("ai team")) {
            return true;
        }
        return isBuildAppPrompt;
    }

    public static String describeRoster(Context ctx) {
        AuraAiKeyRouter.KeyEntry builder = pickSpecialist(ctx, "builder", null);
        String avoidForArch = (builder.id != null ? builder.id : "") + "|" + (builder.model != null ? builder.model : "");
        AuraAiKeyRouter.KeyEntry arch = pickSpecialist(ctx, "architect", avoidForArch);
        String avoidForRev = avoidForArch + "|" + (arch.id != null ? arch.id : "") + "|" + (arch.model != null ? arch.model : "");
        AuraAiKeyRouter.KeyEntry reviewer = pickSpecialist(ctx, "reviewer", avoidForRev);
        String bName = TextUtils.isEmpty(builder.model) ? builder.displayName() : AuraAiKeyRouter.prettyModelName(builder.model);
        String aName = TextUtils.isEmpty(arch.model) ? arch.displayName() : AuraAiKeyRouter.prettyModelName(arch.model);
        String rName = TextUtils.isEmpty(reviewer.model) ? reviewer.displayName() : AuraAiKeyRouter.prettyModelName(reviewer.model);
        return "Architect=" + aName + ", Builder=" + bName + ", Reviewer=" + rName;
    }

    private static boolean isAvoided(AuraAiKeyRouter.KeyEntry candidate, String avoidPipe) {
        if (candidate == null || TextUtils.isEmpty(avoidPipe)) return false;
        String[] parts = avoidPipe.split("\\|");
        for (String p : parts) {
            String t = p.trim();
            if (t.isEmpty()) continue;
            if (t.equals(candidate.id)) return true;
            if (!TextUtils.isEmpty(candidate.model) && t.equals(candidate.model)) return true;
        }
        return false;
    }

    /**
     * Selects the best available specialist model from user's enabled keys, falling back cleanly
     * to distinct built-in free Cloudflare Workers AI specialist models so 3 distinct models collaborate.
     */
    private static AuraAiKeyRouter.KeyEntry pickSpecialist(Context ctx, String role, String avoidPipe) {
        List<AuraAiKeyRouter.KeyEntry> keys = AuraAiKeyRouter.loadKeys(ctx);
        long now = System.currentTimeMillis();
        List<AuraAiKeyRouter.KeyEntry> active = new ArrayList<>();
        for (AuraAiKeyRouter.KeyEntry k : keys) {
            if (k.enabled
                    && (!TextUtils.isEmpty(k.apiKey) || AuraAiKeyRouter.isKeylessAllowed(k.providerId, k.baseUrl))
                    && (!TextUtils.isEmpty(k.model) || "opencode".equals(k.providerId))
                    && k.cooldownUntilMs <= now) {
                active.add(k);
            }
        }
        Collections.sort(active, (a, b) -> Integer.compare(a.priority, b.priority));
        // Prefer user's strongest non-avoided matching key first
        for (AuraAiKeyRouter.KeyEntry k : active) {
            if (isAvoided(k, avoidPipe)) continue;
            String m = k.model != null ? k.model.toLowerCase(Locale.US) : "";
            if ("builder".equals(role) && (m.contains("coder") || m.contains("codestral") || m.contains("devstral")
                    || m.contains("gpt-4") || m.contains("gpt-5") || m.contains("gpt-oss")
                    || m.contains("gemini-2.5") || m.contains("gemini-3") || m.contains("claude")
                    || m.contains("sonnet") || m.contains("opus") || m.contains("qwen3")
                    || m.contains("qwen-3") || m.contains("glm-4") || m.contains("deepseek")
                    || m.contains("muse") || k.tier == AuraAiKeyRouter.TIER_SMART)) {
                return k;
            }
            if (("architect".equals(role) || "reviewer".equals(role)) && (m.contains("r1") || m.contains("o1")
                    || m.contains("o3") || m.contains("o4") || m.contains("pro") || m.contains("thinking")
                    || m.contains("reasoner") || m.contains("gpt-5") || m.contains("gpt-oss")
                    || m.contains("claude") || m.contains("opus") || m.contains("sonnet")
                    || m.contains("gemma-4") || m.contains("qwen3") || m.contains("glm-4")
                    || m.contains("deepseek") || m.contains("llama-4") || m.contains("70b")
                    || m.contains("120b") || k.tier == AuraAiKeyRouter.TIER_SMART)) {
                return k;
            }
            if ("fast".equals(role) && (m.contains("flash") || m.contains("mini") || m.contains("nano")
                    || m.contains("haiku") || m.contains("groq") || m.contains("instant")
                    || m.contains("scout") || m.contains("maverick") || m.contains("gemma-4")
                    || m.contains("24b") || m.contains("26b") || m.contains("70b")
                    || k.tier == AuraAiKeyRouter.TIER_FAST)) {
                return k;
            }
        }
        // Any distinct user key not in avoidPipe
        for (AuraAiKeyRouter.KeyEntry k : active) {
            if (!isAvoided(k, avoidPipe)) return k;
        }
        // Built-in zero-key 3-specialist Cloudflare Workers AI Team (3 distinct model families: Meta + Qwen + Mistral)!
        AuraAiKeyRouter.KeyEntry qwen = AuraAiKeyRouter.buildBuiltInCloudflareModel(ctx, "@cf/qwen/qwen2.5-coder-32b-instruct", "Cloudflare Coder");
        AuraAiKeyRouter.KeyEntry llama = AuraAiKeyRouter.buildBuiltInCloudflareModel(ctx, "@cf/meta/llama-3.3-70b-instruct-fp8-fast", "Cloudflare Architect");
        AuraAiKeyRouter.KeyEntry mistral = AuraAiKeyRouter.buildBuiltInCloudflareModel(ctx, "@cf/mistralai/mistral-small-3.1-24b-instruct", "Cloudflare Reviewer");

        if ("builder".equals(role)) {
            if (!isAvoided(qwen, avoidPipe)) return qwen;
            return !isAvoided(llama, avoidPipe) ? llama : mistral;
        }
        if ("architect".equals(role)) {
            if (!isAvoided(llama, avoidPipe)) return llama;
            return !isAvoided(qwen, avoidPipe) ? qwen : mistral;
        }
        if ("reviewer".equals(role)) {
            if (!isAvoided(mistral, avoidPipe)) return mistral;
            return !isAvoided(llama, avoidPipe) ? llama : qwen;
        }
        return !isAvoided(llama, avoidPipe) ? llama : mistral;
    }

    private static String stripThinkTags(String s) {
        if (TextUtils.isEmpty(s)) return "";
        StringBuilder thought = new StringBuilder();
        Matcher tm = Pattern.compile("(?is)<(?:think|thinking)>([\\s\\S]*?)</(?:think|thinking)>").matcher(s);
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
        stripped = stripped.trim();
        return stripped.isEmpty() ? thought.toString().trim() : stripped;
    }

    public static TeamResult runTeamTask(Context ctx, String userTask, TeamProgress progress) {
        return runTeamTask(ctx, userTask, progress, null);
    }

    /**
     * Runs the full Automatic Multi-Model AI Team (Architect + Builder + Cross-Model Reviewer)
     * with live status updates, immediate Stop-button cancellation support, and automatic workspace file saving.
     */
    public static TeamResult runTeamTask(Context ctx, String userTask, TeamProgress progress, AtomicBoolean cancelled) {
        TeamResult result = new TeamResult();
        long t0 = System.currentTimeMillis();
        StringBuilder trace = new StringBuilder();
        String appContext = AuraAppKnowledge.buildCompactSystemSnapshot(ctx);
        String activeWs = AuraAiWorkspace.getActiveWorkspace(ctx);
        boolean isBuildTask = isAppBuildRequest(userTask);

        StringBuilder priorCtx = new StringBuilder();
        try {
            List<AuraAiAgent.UiMessage> hist = AuraAiAgent.loadMessages(ctx, activeWs, AuraAiAgent.getActiveSessionId(ctx));
            int start = Math.max(0, hist.size() - 4);
            for (int i = start; i < hist.size(); i++) {
                AuraAiAgent.UiMessage hm = hist.get(i);
                if (hm == null || TextUtils.isEmpty(hm.text)) continue;
                String line = ("user".equals(hm.role) ? "User: " : "Assistant: ") + clip(hm.text.replace('\n', ' '), 300);
                if (priorCtx.length() + line.length() > 1450) break;
                priorCtx.append(line).append("\n");
            }
        } catch (Throwable ignore) {
        }
        String existingHtmlHead = "";
        if (isBuildTask) {
            try {
                java.io.File existing = AuraAiWorkspace.resolveSafe(ctx, "projects/" + activeWs + "/index.html");
                if (existing.exists() && existing.isFile()) {
                    String rawHtml = AuraAiWorkspace.readTextRaw(existing, 3000);
                    if (!TextUtils.isEmpty(rawHtml)) existingHtmlHead = rawHtml;
                }
            } catch (Throwable ignore) {
            }
        }
        final String ctxSummary = priorCtx.toString().trim();
        final String currentHtmlSnippet = existingHtmlHead;

        AuraAiKeyRouter.KeyEntry builderKey = pickSpecialist(ctx, "builder", null);
        String avoidForArch = (builderKey.id != null ? builderKey.id : "") + "|" + (builderKey.model != null ? builderKey.model : "");
        AuraAiKeyRouter.KeyEntry archKey = pickSpecialist(ctx, "architect", avoidForArch);
        String avoidForRev = avoidForArch + "|" + (archKey.id != null ? archKey.id : "") + "|" + (archKey.model != null ? archKey.model : "");
        AuraAiKeyRouter.KeyEntry reviewerKey = pickSpecialist(ctx, "reviewer", avoidForRev);

        String archName = TextUtils.isEmpty(archKey.model) ? archKey.displayName() : AuraAiKeyRouter.prettyModelName(archKey.model);
        String builderName = TextUtils.isEmpty(builderKey.model) ? builderKey.displayName() : AuraAiKeyRouter.prettyModelName(builderKey.model);
        String reviewerName = TextUtils.isEmpty(reviewerKey.model) ? reviewerKey.displayName() : AuraAiKeyRouter.prettyModelName(reviewerKey.model);

        try {
            if (cancelled != null && cancelled.get()) {
                result.finalAnswer = "Stopped.";
                result.meta = "Stopped";
                return result;
            }
            // ---- Stage 1: Parallel Architect Planning + Live Context/Research ----
            if (progress != null) progress.onStatus("AI Team · Architect (" + archName + ") planning...");
            long s1 = System.currentTimeMillis();

            final List<AuraAiKeyRouter.ChatMsg> archMsgs = new ArrayList<>();
            archMsgs.add(new AuraAiKeyRouter.ChatMsg("system",
                    "You are the Lead Architect on AuraGram's multi-model AI Team.\n" + appContext
                            + "Give a crisp, actionable implementation plan (max 10 bullet points). "
                            + (isBuildTask ? "Specify exact filename projects/" + activeWs + "/index.html, light professional Telegram UI (no dark default, no emojis), and Telegram.WebApp SDK hooks." : "Focus on key facts, steps, and edge cases.")));
            archMsgs.add(new AuraAiKeyRouter.ChatMsg("user", userTask
                    + (TextUtils.isEmpty(ctxSummary) ? "" : ("\n\nRecent conversation context:\n" + ctxSummary))
                    + (TextUtils.isEmpty(currentHtmlSnippet) ? "" : ("\n\nExisting projects/" + activeWs + "/index.html (head):\n" + currentHtmlSnippet))));

            final AtomicBoolean archCancel = new AtomicBoolean(cancelled != null && cancelled.get());
            Callable<AuraAiKeyRouter.CompletionResult> archCall = () -> {
                AuraAiKeyRouter.CompletionResult r = AuraAiKeyRouter.callSpecificKey(ctx, archKey, archMsgs, archCancel);
                if (!r.ok && !archCancel.get() && (cancelled == null || !cancelled.get())) {
                    r = AuraAiKeyRouter.complete(ctx, archMsgs, AuraAiKeyRouter.TIER_SMART, false, null, archCancel);
                }
                return r;
            };

            final AtomicBoolean resCancel = new AtomicBoolean(cancelled != null && cancelled.get());
            Callable<String> researchCall = () -> {
                if (resCancel.get() || (cancelled != null && cancelled.get())) return "";
                String lower = userTask.toLowerCase(Locale.US);
                if (AuraAiWorkspace.isWebSearchEnabled(ctx) && (lower.contains("latest") || lower.contains("news") || lower.contains("price") || lower.contains("api") || lower.contains("research"))) {
                    String q = userTask;
                    int refIdx = q.indexOf("\n\n[Referenced Workspace File:");
                    if (refIdx >= 0) q = q.substring(0, refIdx);
                    q = q.trim();
                    if (q.length() > 160) q = q.substring(0, 160);
                    return TextUtils.isEmpty(q) ? "" : AuraAiWorkspace.webSearch(ctx, q);
                }
                return "Workspace files:\n" + AuraAiWorkspace.listFiles(ctx, "projects/" + activeWs);
            };

            Future<AuraAiKeyRouter.CompletionResult> archFut = TEAM_POOL.submit(archCall);
            Future<String> resFut = TEAM_POOL.submit(researchCall);

            AuraAiKeyRouter.CompletionResult archRes = awaitFuture(archFut, 30_000L, cancelled, archCancel);
            String plan = "";
            String research = awaitFuture(resFut, 10_000L, cancelled, resCancel);
            if (research == null) research = "";
            if (archRes != null && archRes.ok) {
                plan = stripThinkTags(archRes.text);
                if (!TextUtils.isEmpty(archRes.usedModel)) {
                    archName = AuraAiKeyRouter.prettyModelName(archRes.usedModel);
                }
            }
            if (cancelled != null && cancelled.get()) {
                archFut.cancel(true);
                resFut.cancel(true);
                result.finalAnswer = "Stopped.";
                result.teamTrace = trace.toString().trim();
                result.meta = "Stopped";
                return result;
            }
            long d1 = System.currentTimeMillis() - s1;
            if (!TextUtils.isEmpty(plan)) {
                trace.append("[1. Architect · ").append(archName).append(" · ").append(fmtSec(d1)).append("]\n")
                        .append(clip(plan, 360)).append("\n\n");
            }

            // ---- Stage 2: Specialist Builder Creates the Solution / Real Mini App Code ----
            if (progress != null) progress.onStatus("AI Team · Builder (" + builderName + ") building...");
            long s2 = System.currentTimeMillis();
            List<AuraAiKeyRouter.ChatMsg> buildMsgs = new ArrayList<>();
            buildMsgs.add(new AuraAiKeyRouter.ChatMsg("system",
                    "You are the Specialist Builder on AuraGram's AI Team. Follow the Architect's plan and produce the complete, working result.\n"
                            + appContext
                            + (isBuildTask
                            ? "CRITICAL: Output complete self-contained HTML/CSS/JS inside a fenced block formatted EXACTLY as:\n```html file=projects/" + activeWs + "/index.html\n<!doctype html>...\n```\nAdapt cleanly to window.Telegram?.WebApp?.themeParams (clean light default: white cards, #1E88E5 accent, zero emojis) and include window.Telegram?.WebApp?.ready()."
                            : "Give a clear, thorough, plain-language final response.")));
            buildMsgs.add(new AuraAiKeyRouter.ChatMsg("user",
                    "User Goal: " + userTask
                            + (TextUtils.isEmpty(ctxSummary) ? "" : ("\n\nRecent context:\n" + ctxSummary))
                            + (TextUtils.isEmpty(currentHtmlSnippet) ? "" : ("\n\nExisting projects/" + activeWs + "/index.html (head):\n" + currentHtmlSnippet))
                            + (TextUtils.isEmpty(plan) ? "" : ("\n\nArchitect Plan:\n" + plan))
                            + (TextUtils.isEmpty(research) ? "" : ("\n\nContext/Research:\n" + clip(research, 1200)))));

            AuraAiKeyRouter.CompletionResult buildRes = AuraAiKeyRouter.callSpecificKey(ctx, builderKey, buildMsgs, cancelled);
            if (!buildRes.ok && (cancelled == null || !cancelled.get())) {
                buildRes = AuraAiKeyRouter.complete(ctx, buildMsgs, AuraAiKeyRouter.TIER_ANY, false, null, cancelled);
            }
            if (buildRes.ok && !TextUtils.isEmpty(buildRes.usedModel)) {
                builderName = AuraAiKeyRouter.prettyModelName(buildRes.usedModel);
            }
            if (cancelled != null && cancelled.get()) {
                result.finalAnswer = "Stopped.";
                result.teamTrace = trace.toString().trim();
                result.meta = "Stopped";
                return result;
            }
            String draft = buildRes.ok ? stripThinkTags(buildRes.text) : ("Builder error: " + buildRes.error);
            long d2 = System.currentTimeMillis() - s2;
            trace.append("[2. Builder · ").append(builderName).append(" · ").append(fmtSec(d2)).append("]\n")
                    .append(isBuildTask ? "Generated implementation draft (" + draft.length() + " chars)" : clip(draft, 260))
                    .append("\n\n");

            // ---- Stage 3: Cross-Model Peer Review (Different Model Critiques Builder!) ----
            if (buildRes.ok && draft.length() > 40 && (cancelled == null || !cancelled.get())) {
                if (progress != null) progress.onStatus("AI Team · Reviewer (" + reviewerName + ") reviewing...");
                long s3 = System.currentTimeMillis();
                List<AuraAiKeyRouter.ChatMsg> revMsgs = new ArrayList<>();
                revMsgs.add(new AuraAiKeyRouter.ChatMsg("system",
                        "You are the Cross-Model Reviewer on AuraGram's AI Team. Inspect the Builder's work strictly for bugs, syntax errors, missing requirements, or broken mobile layout. "
                                + "If everything is solid, reply starting with exactly: PASS\n"
                                + "If you find real bugs or gaps, reply starting with: FIX:\nfollowed by concise bullet fixes (max 5 bullets)."));
                revMsgs.add(new AuraAiKeyRouter.ChatMsg("user",
                        "Original Request: " + userTask + "\n\nBuilder Output:\n"
                                + (draft.length() > 16000 ? (draft.substring(0, 16000) + "\n[truncated for review]") : draft)));

                AuraAiKeyRouter.CompletionResult revRes = AuraAiKeyRouter.callSpecificKey(ctx, reviewerKey, revMsgs, cancelled);
                if (!revRes.ok && (cancelled == null || !cancelled.get())) {
                    revRes = AuraAiKeyRouter.complete(ctx, revMsgs, AuraAiKeyRouter.TIER_FAST, false, null, cancelled);
                }
                if (revRes.ok && !TextUtils.isEmpty(revRes.usedModel)) {
                    reviewerName = AuraAiKeyRouter.prettyModelName(revRes.usedModel);
                }
                if (cancelled != null && cancelled.get()) {
                    result.finalAnswer = "Stopped.";
                    result.teamTrace = trace.toString().trim();
                    result.meta = "Stopped";
                    return result;
                }
                String critique = revRes.ok ? stripThinkTags(revRes.text) : ("Reviewer unavailable (" + revRes.error + ")");
                long d3 = System.currentTimeMillis() - s3;
                trace.append("[3. Reviewer · ").append(reviewerName).append(" · ").append(fmtSec(d3)).append("]\n")
                        .append(clip(critique, 320)).append("\n\n");

                // Automatic 1-round Builder Patch if Reviewer caught real bugs!
                String normCritique = critique.replaceAll("^[#*`\\s]+", "").toUpperCase(Locale.US);
                if (revRes.ok && normCritique.startsWith("FIX") && (cancelled == null || !cancelled.get())) {
                    if (progress != null) progress.onStatus("AI Team · Builder fixing reviewer feedback...");
                    long s4 = System.currentTimeMillis();
                    buildMsgs.add(new AuraAiKeyRouter.ChatMsg("assistant", draft));
                    buildMsgs.add(new AuraAiKeyRouter.ChatMsg("user",
                            "Peer Reviewer (" + reviewerName + ") found these issues:\n" + critique
                                    + "\n\nApply every fix cleanly and output the complete corrected final version"
                                    + (isBuildTask ? " (keep the ```html file=projects/" + activeWs + "/index.html block intact)." : ".")));
                    AuraAiKeyRouter.CompletionResult fixRes = AuraAiKeyRouter.callSpecificKey(ctx, builderKey, buildMsgs, cancelled);
                    if (!fixRes.ok && (cancelled == null || !cancelled.get())) {
                        fixRes = AuraAiKeyRouter.complete(ctx, buildMsgs, AuraAiKeyRouter.TIER_ANY, false, null, cancelled);
                    }
                    if (fixRes.ok && !TextUtils.isEmpty(fixRes.text)) {
                        draft = stripThinkTags(fixRes.text);
                        String fixModel = !TextUtils.isEmpty(fixRes.usedModel) ? AuraAiKeyRouter.prettyModelName(fixRes.usedModel) : builderName;
                        trace.append("[4. Builder Patch · ").append(fixModel).append(" · ").append(fmtSec(System.currentTimeMillis() - s4)).append("]\nApplied reviewer fixes.\n");
                    }
                    if (cancelled != null && cancelled.get()) {
                        result.finalAnswer = "Stopped.";
                        result.teamTrace = trace.toString().trim();
                        result.meta = "Stopped";
                        return result;
                    }
                }
            }

            if (cancelled != null && cancelled.get()) {
                result.finalAnswer = "Stopped.";
                result.teamTrace = trace.toString().trim();
                result.meta = "Stopped";
                return result;
            }

            // ---- Stage 4: Auto-Save Any Generated Workspace Files & Wire Live Preview! ----
            List<String> savedFiles = new ArrayList<>();
            Matcher m = FILE_BLOCK_PATTERN.matcher(draft);
            while (m.find()) {
                String rel = m.group(1).trim().replace('\\', '/');
                while (rel.startsWith("/")) rel = rel.substring(1);
                if (!rel.startsWith("projects/") || rel.contains("..") || rel.contains("/.") || rel.startsWith(".")) continue;
                String code = m.group(2);
                AuraAiWorkspace.EditResult er = AuraAiWorkspace.writeFile(ctx, rel, code);
                if (er.ok) {
                    savedFiles.add(rel);
                    if (isPreviewablePath(rel)) {
                        result.previewRelPath = rel;
                    }
                }
            }

            // Guarantee real working HTML output on build tasks even if a weak free model skipped file= markers
            if (isBuildTask && savedFiles.isEmpty() && (cancelled == null || !cancelled.get())) {
                String recoveredHtml = extractRawHtmlBlock(draft);
                String targetRel = "projects/" + activeWs + "/index.html";
                if (TextUtils.isEmpty(recoveredHtml)) {
                    if (progress != null) progress.onStatus("AI Team · Coder generating HTML file...");
                    long sRec = System.currentTimeMillis();
                    AuraAiKeyRouter.KeyEntry coderKey = AuraAiKeyRouter.buildBuiltInCloudflareModel(
                            ctx, "@cf/qwen/qwen2.5-coder-32b-instruct", "Cloudflare Coder");
                    List<AuraAiKeyRouter.ChatMsg> recMsgs = new ArrayList<>();
                    recMsgs.add(new AuraAiKeyRouter.ChatMsg("system",
                            "Output ONLY a complete, mobile-friendly self-contained HTML5 Mini App formatted EXACTLY as:\n"
                                    + "```html file=" + targetRel + "\n<!doctype html>...\n```\n"
                                    + "Adapt cleanly to window.Telegram?.WebApp?.themeParams (crisp light default: #FFFFFF cards, #F5F7FA background, #1E88E5 accent, zero emojis) "
                                    + "and include window.Telegram?.WebApp?.ready(). No prose outside the code block."));
                    recMsgs.add(new AuraAiKeyRouter.ChatMsg("user",
                            "User Goal: " + userTask + (TextUtils.isEmpty(plan) ? "" : ("\n\nArchitect Plan:\n" + plan))));
                    AuraAiKeyRouter.CompletionResult recRes = AuraAiKeyRouter.callSpecificKey(ctx, coderKey, recMsgs, cancelled);
                    if ((!recRes.ok || TextUtils.isEmpty(recRes.text)) && (cancelled == null || !cancelled.get())) {
                        recRes = AuraAiKeyRouter.complete(ctx, recMsgs, AuraAiKeyRouter.TIER_ANY, false, null, cancelled);
                    }
                    if (recRes.ok && !TextUtils.isEmpty(recRes.text)) {
                        String cleanRec = stripThinkTags(recRes.text);
                        Matcher rm = FILE_BLOCK_PATTERN.matcher(cleanRec);
                        if (rm.find()) {
                            String candRel = rm.group(1).trim().replace('\\', '/');
                            while (candRel.startsWith("/")) candRel = candRel.substring(1);
                            recoveredHtml = rm.group(2);
                            if (candRel.startsWith("projects/") && !candRel.contains("..") && !candRel.contains("/.") && !candRel.startsWith(".")) {
                                targetRel = candRel;
                            }
                        } else {
                            recoveredHtml = extractRawHtmlBlock(cleanRec);
                        }
                        String recModel = !TextUtils.isEmpty(recRes.usedModel) ? AuraAiKeyRouter.prettyModelName(recRes.usedModel) : "Qwen 2.5 Coder";
                        trace.append("[Coder Recovery · ").append(recModel).append(" · ").append(fmtSec(System.currentTimeMillis() - sRec)).append("]\n");
                    }
                }
                if (!TextUtils.isEmpty(recoveredHtml)) {
                    AuraAiWorkspace.EditResult er = AuraAiWorkspace.writeFile(ctx, targetRel, recoveredHtml);
                    if (er.ok) {
                        savedFiles.add(targetRel);
                        if (isPreviewablePath(targetRel)) {
                            result.previewRelPath = targetRel;
                        }
                        if (!buildRes.ok) {
                            result.ok = true;
                        }
                    }
                }
            }

            if (!savedFiles.isEmpty()) {
                // Present a sleek Lovable/Replit-style summary instead of dumping 300 lines of raw HTML into chat!
                StringBuilder summary = new StringBuilder();
                summary.append("Built and peer-reviewed by your AI Team (")
                        .append(archName).append(" + ").append(builderName).append(" + ").append(reviewerName).append(").\n\n");
                summary.append("Saved files:\n");
                for (String f : savedFiles) summary.append("- ").append(f).append("\n");
                if (!TextUtils.isEmpty(result.previewRelPath)) {
                    summary.append("\nTap Open Live Preview below to test it live.");
                }
                result.finalAnswer = summary.toString().trim();
            } else {
                result.finalAnswer = draft;
            }

            result.teamTrace = trace.toString().trim();
            result.meta = "AI Team (3 models) · " + fmtSec(System.currentTimeMillis() - t0);
            result.ok = buildRes.ok || !savedFiles.isEmpty();
            return result;
        } catch (Throwable e) {
            result.finalAnswer = AuraUiHelper.friendlyNetworkError(e, "AI Team could not finish this request");
            result.teamTrace = trace.toString().trim();
            result.meta = "Team Error";
            result.ok = false;
            return result;
        }
    }

    private static <T> T awaitFuture(Future<T> fut, long timeoutMs, AtomicBoolean cancelled, AtomicBoolean stageCancel) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if ((cancelled != null && cancelled.get()) || (stageCancel != null && stageCancel.get())) {
                if (stageCancel != null) stageCancel.set(true);
                fut.cancel(true);
                return null;
            }
            try {
                return fut.get(200, TimeUnit.MILLISECONDS);
            } catch (java.util.concurrent.TimeoutException te) {
                // poll until deadline or cancellation
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                if (stageCancel != null) stageCancel.set(true);
                fut.cancel(true);
                return null;
            } catch (Throwable ignore) {
                if (stageCancel != null) stageCancel.set(true);
                fut.cancel(true);
                return null;
            }
        }
        if (stageCancel != null) stageCancel.set(true);
        fut.cancel(true);
        return null;
    }

    private static String extractRawHtmlBlock(String text) {
        if (TextUtils.isEmpty(text)) return "";
        Pattern fence = Pattern.compile("```(?:html|htm)?\\s*\\n([\\s\\S]*?)```", Pattern.CASE_INSENSITIVE);
        Matcher fm = fence.matcher(text);
        while (fm.find()) {
            String candidate = fm.group(1).trim();
            String low = candidate.toLowerCase(Locale.US);
            if (low.contains("<!doctype html") || (low.contains("<html") && low.contains("</html>"))) {
                return candidate;
            }
        }
        String lower = text.toLowerCase(Locale.US);
        int start = lower.indexOf("<!doctype html");
        if (start < 0) start = lower.indexOf("<html");
        int end = lower.lastIndexOf("</html>");
        if (start >= 0 && end > start) {
            return text.substring(start, end + 7).trim();
        }
        return "";
    }

    private static boolean isAppBuildRequest(String text) {
        if (TextUtils.isEmpty(text)) return false;
        String l = text.toLowerCase(Locale.US);
        if (l.contains("mini app") || l.contains("miniapp") || l.contains("website")
                || l.contains("web app") || l.contains("landing page") || l.contains("dashboard")
                || l.contains("html") || l.contains("calculator") || l.contains("tracker")
                || l.contains("game")) {
            return true;
        }
        return l.matches("(?s).*\\b(build|create|make)\\s+(a|an)\\s+(simple\\s+|new\\s+|modern\\s+|clean\\s+)?(app|site|page|ui|widget|tool|portfolio|converter|timer)\\b.*");
    }

    private static String fmtSec(long ms) {
        return String.format(Locale.US, "%.1fs", ms / 1000.0);
    }

    private static String clip(String s, int max) {
        if (s == null) return "";
        return s.length() > max ? (s.substring(0, max) + "...") : s;
    }
}
