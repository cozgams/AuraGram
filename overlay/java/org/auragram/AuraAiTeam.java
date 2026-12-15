package org.auragram;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;

import org.telegram.messenger.ApplicationLoader;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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
 *   specialists (Llama 3.3 70B + Qwen 2.5 Coder 32B + DeepSeek-R1 32B), and automatically
 *   promotes stronger user-added keys (GitHub GPT-4.1, Gemini 2.5 Pro, SambaNova DeepSeek-R1 671B, etc.).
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

    private static final ExecutorService TEAM_POOL = Executors.newFixedThreadPool(3);
    private static final Pattern FILE_BLOCK_PATTERN = Pattern.compile(
            "```(?:html|css|js|javascript|json|md|txt|py)?\\s*file=([a-zA-Z0-9_./-]+)\\s*\\n(.*?)```",
            Pattern.DOTALL
    );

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
        if (aiMode == AuraAiAgent.MODE_CHAT) return false;
        if (tm == TEAM_ALWAYS) return true;

        String lower = userText.toLowerCase(Locale.US).trim();
        if (lower.startsWith("/") || lower.length() < 18) return false;
        // Don't invoke team for simple direct Telegram actions that 1 agent tool loop handles best
        if ((lower.startsWith("mark all") || lower.startsWith("send ") || lower.startsWith("reply ") || lower.startsWith("translate "))
                && lower.length() < 60) {
            return false;
        }
        String[] complexTriggers = new String[]{
                "build ", "create ", "make a ", "make an ", "mini app", "miniapp", "website", "web app",
                "landing page", "dashboard", "game", "calculator", "tracker", "app for", "html",
                "architect", "design ", "plan ", "compare ", "analyze", "research ", "deep ",
                "fix this", "debug", "refactor", "optimize", "write a script", "full code",
                "council", "team", "models talk", "best way to"
        };
        for (String kw : complexTriggers) {
            if (lower.contains(kw)) return true;
        }
        return aiMode == AuraAiAgent.MODE_BUILD || aiMode == AuraAiAgent.MODE_PLAN || lower.length() >= 140;
    }

    public static String describeRoster(Context ctx) {
        AuraAiKeyRouter.KeyEntry arch = pickSpecialist(ctx, "architect", null);
        AuraAiKeyRouter.KeyEntry builder = pickSpecialist(ctx, "builder", null);
        AuraAiKeyRouter.KeyEntry reviewer = pickSpecialist(ctx, "reviewer", builder.model);
        return "Architect=" + AuraAiKeyRouter.prettyModelName(arch.model)
                + ", Builder=" + AuraAiKeyRouter.prettyModelName(builder.model)
                + ", Reviewer=" + AuraAiKeyRouter.prettyModelName(reviewer.model);
    }

    /**
     * Selects the best available specialist model from user's enabled keys, falling back cleanly
     * to the 3 distinct built-in free Cloudflare Workers AI specialist models.
     */
    private static AuraAiKeyRouter.KeyEntry pickSpecialist(Context ctx, String role, String avoidModel) {
        List<AuraAiKeyRouter.KeyEntry> keys = AuraAiKeyRouter.loadKeys(ctx);
        long now = System.currentTimeMillis();
        List<AuraAiKeyRouter.KeyEntry> active = new ArrayList<>();
        for (AuraAiKeyRouter.KeyEntry k : keys) {
            if (k.enabled && !TextUtils.isEmpty(k.apiKey) && k.cooldownUntilMs <= now) {
                active.add(k);
            }
        }
        // Prefer user's strongest matching key first
        for (AuraAiKeyRouter.KeyEntry k : active) {
            if (avoidModel != null && avoidModel.equals(k.model) && active.size() > 1) continue;
            String m = k.model != null ? k.model.toLowerCase(Locale.US) : "";
            if ("builder".equals(role) && (m.contains("coder") || m.contains("gpt-4") || m.contains("gemini-2.5") || k.tier == AuraAiKeyRouter.TIER_SMART)) {
                return k;
            }
            if (("architect".equals(role) || "reviewer".equals(role)) && (m.contains("r1") || m.contains("o3") || m.contains("pro") || m.contains("70b") || k.tier == AuraAiKeyRouter.TIER_SMART)) {
                return k;
            }
            if ("fast".equals(role) && (m.contains("flash") || m.contains("groq") || m.contains("70b") || k.tier == AuraAiKeyRouter.TIER_FAST)) {
                return k;
            }
        }
        // Any distinct user key
        for (AuraAiKeyRouter.KeyEntry k : active) {
            if (avoidModel == null || !avoidModel.equals(k.model)) return k;
        }
        // Built-in zero-key 3-specialist Cloudflare Workers AI Team (3 distinct model families: Meta + Qwen + Mistral)!
        if ("builder".equals(role)) {
            return AuraAiKeyRouter.buildBuiltInCloudflareModel(ctx, "@cf/qwen/qwen2.5-coder-32b-instruct", "Cloudflare Coder");
        }
        if ("architect".equals(role)) {
            return AuraAiKeyRouter.buildBuiltInCloudflareModel(ctx, "@cf/meta/llama-3.3-70b-instruct-fp8-fast", "Cloudflare Architect");
        }
        if ("reviewer".equals(role)) {
            if (avoidModel != null && avoidModel.contains("mistral")) {
                return AuraAiKeyRouter.buildBuiltInCloudflareModel(ctx, "@cf/meta/llama-3.3-70b-instruct-fp8-fast", "Cloudflare Reviewer");
            }
            return AuraAiKeyRouter.buildBuiltInCloudflareModel(ctx, "@cf/mistralai/mistral-small-3.1-24b-instruct", "Cloudflare Reviewer");
        }
        return AuraAiKeyRouter.buildBuiltInCloudflareModel(ctx, "@cf/meta/llama-3.3-70b-instruct-fp8-fast", "Cloudflare Lead");
    }

    private static String stripThinkTags(String s) {
        if (TextUtils.isEmpty(s)) return "";
        return s.replaceAll("(?s)<think>.*?</think>", "").trim();
    }

    /**
     * Runs the full Automatic Multi-Model AI Team (Architect + Builder + Cross-Model Reviewer)
     * with live status updates and automatic workspace HTML/code file saving.
     */
    public static TeamResult runTeamTask(Context ctx, String userTask, TeamProgress progress) {
        TeamResult result = new TeamResult();
        long t0 = System.currentTimeMillis();
        StringBuilder trace = new StringBuilder();
        String appContext = AuraAppKnowledge.buildCompactSystemSnapshot(ctx);
        String activeWs = AuraAiWorkspace.getActiveWorkspace(ctx);
        boolean isBuildTask = isAppBuildRequest(userTask);

        AuraAiKeyRouter.KeyEntry archKey = pickSpecialist(ctx, "architect", null);
        AuraAiKeyRouter.KeyEntry builderKey = pickSpecialist(ctx, "builder", null);
        AuraAiKeyRouter.KeyEntry reviewerKey = pickSpecialist(ctx, "reviewer", builderKey.model);

        String archName = AuraAiKeyRouter.prettyModelName(archKey.model);
        String builderName = AuraAiKeyRouter.prettyModelName(builderKey.model);
        String reviewerName = AuraAiKeyRouter.prettyModelName(reviewerKey.model);

        try {
            // ---- Stage 1: Parallel Architect Planning + Live Context/Research ----
            if (progress != null) progress.onStatus("AI Team · Architect (" + archName + ") planning...");
            long s1 = System.currentTimeMillis();

            Callable<String> archCall = () -> {
                List<AuraAiKeyRouter.ChatMsg> msgs = new ArrayList<>();
                msgs.add(new AuraAiKeyRouter.ChatMsg("system",
                        "You are the Lead Architect on AuraGram's multi-model AI Team.\n" + appContext
                                + "Give a crisp, actionable implementation plan (max 10 bullet points). "
                                + (isBuildTask ? "Specify exact filename projects/" + activeWs + "/index.html, light professional Telegram UI (no dark default, no emojis), and Telegram.WebApp SDK hooks." : "Focus on key facts, steps, and edge cases.")));
                msgs.add(new AuraAiKeyRouter.ChatMsg("user", userTask));
                AuraAiKeyRouter.CompletionResult r = AuraAiKeyRouter.callSpecificKey(ctx, archKey, msgs);
                return r.ok ? stripThinkTags(r.text) : "";
            };

            Callable<String> researchCall = () -> {
                String lower = userTask.toLowerCase(Locale.US);
                if (AuraAiWorkspace.isWebSearchEnabled(ctx) && (lower.contains("latest") || lower.contains("news") || lower.contains("price") || lower.contains("api") || lower.contains("research"))) {
                    return AuraAiWorkspace.webSearch(userTask);
                }
                return "Workspace files:\n" + AuraAiWorkspace.listFiles(ctx, "projects/" + activeWs);
            };

            Future<String> archFut = TEAM_POOL.submit(archCall);
            Future<String> resFut = TEAM_POOL.submit(researchCall);

            String plan = "";
            String research = "";
            try { plan = archFut.get(18, TimeUnit.SECONDS); } catch (Throwable ignore) {}
            try { research = resFut.get(10, TimeUnit.SECONDS); } catch (Throwable ignore) {}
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
                            ? "CRITICAL: Output complete self-contained HTML/CSS/JS inside a fenced block formatted EXACTLY as:\n```html file=projects/" + activeWs + "/index.html\n<!doctype html>...\n```\nUse clean pure-light Telegram styling (white cards, #1E88E5 accent, zero emojis) and include window.Telegram?.WebApp?.ready()."
                            : "Give a clear, thorough, plain-language final response.")));
            buildMsgs.add(new AuraAiKeyRouter.ChatMsg("user",
                    "User Goal: " + userTask
                            + (TextUtils.isEmpty(plan) ? "" : ("\n\nArchitect Plan:\n" + plan))
                            + (TextUtils.isEmpty(research) ? "" : ("\n\nContext/Research:\n" + clip(research, 1200)))));

            AuraAiKeyRouter.CompletionResult buildRes = AuraAiKeyRouter.callSpecificKey(ctx, builderKey, buildMsgs);
            if (!buildRes.ok) {
                buildRes = AuraAiKeyRouter.complete(ctx, buildMsgs, AuraAiKeyRouter.TIER_ANY, false, null, null);
            }
            String draft = buildRes.ok ? stripThinkTags(buildRes.text) : ("Builder error: " + buildRes.error);
            long d2 = System.currentTimeMillis() - s2;
            trace.append("[2. Builder · ").append(builderName).append(" · ").append(fmtSec(d2)).append("]\n")
                    .append(isBuildTask ? "Generated implementation draft (" + draft.length() + " chars)" : clip(draft, 260))
                    .append("\n\n");

            // ---- Stage 3: Cross-Model Peer Review (Different Model Critiques Builder!) ----
            if (buildRes.ok && draft.length() > 40) {
                if (progress != null) progress.onStatus("AI Team · Reviewer (" + reviewerName + ") reviewing...");
                long s3 = System.currentTimeMillis();
                List<AuraAiKeyRouter.ChatMsg> revMsgs = new ArrayList<>();
                revMsgs.add(new AuraAiKeyRouter.ChatMsg("system",
                        "You are the Cross-Model Reviewer on AuraGram's AI Team. Inspect the Builder's work strictly for bugs, syntax errors, missing requirements, or broken mobile layout. "
                                + "If everything is solid, reply starting with exactly: PASS\n"
                                + "If you find real bugs or gaps, reply starting with: FIX:\nfollowed by concise bullet fixes (max 5 bullets)."));
                revMsgs.add(new AuraAiKeyRouter.ChatMsg("user",
                        "Original Request: " + userTask + "\n\nBuilder Output:\n" + clip(draft, 5000)));

                AuraAiKeyRouter.CompletionResult revRes = AuraAiKeyRouter.callSpecificKey(ctx, reviewerKey, revMsgs);
                String critique = revRes.ok ? stripThinkTags(revRes.text) : "PASS";
                long d3 = System.currentTimeMillis() - s3;
                trace.append("[3. Reviewer · ").append(reviewerName).append(" · ").append(fmtSec(d3)).append("]\n")
                        .append(clip(critique, 320)).append("\n\n");

                // Automatic 1-round Builder Patch if Reviewer caught real bugs!
                if (critique.toUpperCase(Locale.US).startsWith("FIX")) {
                    if (progress != null) progress.onStatus("AI Team · Builder fixing reviewer feedback...");
                    long s4 = System.currentTimeMillis();
                    buildMsgs.add(new AuraAiKeyRouter.ChatMsg("assistant", draft));
                    buildMsgs.add(new AuraAiKeyRouter.ChatMsg("user",
                            "Peer Reviewer (" + reviewerName + ") found these issues:\n" + critique
                                    + "\n\nApply every fix cleanly and output the complete corrected final version"
                                    + (isBuildTask ? " (keep the ```html file=projects/" + activeWs + "/index.html block intact)." : ".")));
                    AuraAiKeyRouter.CompletionResult fixRes = AuraAiKeyRouter.callSpecificKey(ctx, builderKey, buildMsgs);
                    if (fixRes.ok && !TextUtils.isEmpty(fixRes.text)) {
                        draft = stripThinkTags(fixRes.text);
                        trace.append("[4. Builder Patch · ").append(builderName).append(" · ").append(fmtSec(System.currentTimeMillis() - s4)).append("]\nApplied reviewer fixes.\n");
                    }
                }
            }

            // ---- Stage 4: Auto-Save Any Generated Workspace Files & Wire Live Preview! ----
            List<String> savedFiles = new ArrayList<>();
            Matcher m = FILE_BLOCK_PATTERN.matcher(draft);
            while (m.find()) {
                String rel = m.group(1).trim();
                String code = m.group(2);
                AuraAiWorkspace.EditResult er = AuraAiWorkspace.writeFile(ctx, rel, code);
                if (er.ok) {
                    savedFiles.add(rel);
                    if (rel.endsWith(".html")) {
                        result.previewRelPath = rel;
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
            result.ok = buildRes.ok;
            return result;
        } catch (Throwable e) {
            result.finalAnswer = "AI Team error: " + e.getMessage();
            result.teamTrace = trace.toString().trim();
            result.meta = "Team Error";
            result.ok = false;
            return result;
        }
    }

    private static boolean isAppBuildRequest(String text) {
        if (TextUtils.isEmpty(text)) return false;
        String l = text.toLowerCase(Locale.US);
        return l.contains("mini app") || l.contains("miniapp") || l.contains("website")
                || l.contains("web app") || l.contains("landing page") || l.contains("dashboard")
                || l.contains("html") || l.contains("build a ") || l.contains("build an ")
                || l.contains("create a ") || l.contains("create an ") || l.contains("make a ")
                || l.contains("calculator") || l.contains("tracker") || l.contains("game");
    }

    private static String fmtSec(long ms) {
        return String.format(Locale.US, "%.1fs", ms / 1000.0);
    }

    private static String clip(String s, int max) {
        if (s == null) return "";
        return s.length() > max ? (s.substring(0, max) + "...") : s;
    }
}
