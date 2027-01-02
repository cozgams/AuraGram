package org.auragram;

import android.app.ActivityManager;
import android.content.Context;
import android.os.StatFs;
import android.text.TextUtils;
import android.util.LruCache;

import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.TLRPC;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Full AuraGram Self-Awareness & Personal Knowledge Base Engine (v38):
 * - Gives Aura AI and Remote Antigravity a live snapshot of AuraGram's exact build,
 *   active account, 100+ Vault, phone RAM/storage, Daily Bot Routine, AI modes,
 *   25 providers + OpenCode Free + Pollinations Free + 16 Cloudflare models, scheduled /loop & 24/7 Cloud crons, Workflows, Triggers, and 134 tools. (v45.7)
 * - Recursively searches personal notes/docs/chat exports inside aura_workspace/knowledge/.
 */
public final class AuraAppKnowledge {

    private static final LruCache<String, float[]> DOC_EMB_CACHE = new LruCache<>(64);

    private AuraAppKnowledge() {
    }

    private static Context resolveCtx(Context ctx) {
        return ctx != null ? ctx : ApplicationLoader.applicationContext;
    }

    /**
     * Compact (~340 token) live context injected automatically into Aura AI's system prompt.
     */
    public static String buildCompactSystemSnapshot(Context ctx) {
        ctx = resolveCtx(ctx);
        StringBuilder sb = new StringBuilder();
        sb.append("[AuraGram Live Context]\n");
        sb.append("App: AuraGram ").append(AuraConfig.getVersionSummary())
                .append(" (Telegram 13.4.6 base, 4/64 low-RAM tuned)\n");
        if (ctx == null) return sb.toString();

        // Active account
        int slot = UserConfig.selectedAccount;
        UserConfig uc = UserConfig.getInstance(slot);
        TLRPC.User me = uc != null ? uc.getCurrentUser() : null;
        if (me != null) {
            sb.append("Active Account: Slot ").append(slot).append(" · ")
                    .append(me.first_name != null ? me.first_name : "User")
                    .append(TextUtils.isEmpty(me.username) ? "" : (" (@" + me.username + ")"))
                    .append(" [id=").append(me.id).append("]\n");
        } else {
            sb.append("Active Account: Not signed in (Login screen; Remote MTProto Login available)\n");
        }

        // Vault
        List<AuraVaultManager.AccountRecord> accounts = AuraVaultManager.loadAccounts(ctx);
        Set<String> groups = new LinkedHashSet<>();
        for (AuraVaultManager.AccountRecord r : accounts) {
            if (!TextUtils.isEmpty(r.group)) groups.add(r.group);
        }
        sb.append("100+ Vault: ").append(accounts.size()).append(" account(s), maxActiveSlots=").append(AuraConfig.maxActiveSlots);
        if (!groups.isEmpty()) sb.append(", groups=").append(TextUtils.join(",", groups));
        sb.append("\n");

        // Features & AI flags
        sb.append("Features: MiniAppKeepAlive=").append(AuraConfig.miniAppBackgroundKeepAlive ? "ON" : "OFF")
                .append(", MuteAudio=").append(AuraConfig.miniAppMuteAudio ? "ON" : "OFF")
                .append(", StopContactSync=").append(AuraConfig.disableAutoContactSync ? "ON" : "OFF")
                .append(", TrimSleepingDB=").append(AuraConfig.trimSleepingDb ? "ON" : "OFF")
                .append(", RemoteMCP=").append(AuraRemoteControl.isRunning() ? "ON" : "OFF")
                .append(", Cloud=").append(AuraFirebaseCloud.isSignedIn(ctx) ? "Connected" : "SignedOut")
                .append("\n");

        int enabledLoops = 0;
        List<AuraAiWorkspace.LoopTask> loops = AuraAiWorkspace.loadLoops(ctx);
        for (AuraAiWorkspace.LoopTask lt : loops) {
            if (lt.enabled) enabledLoops++;
        }
        sb.append("AI State: Mode=").append(AuraAiAgent.MODE_NAMES[AuraAiAgent.getMode(ctx)])
                .append(", Team=").append(AuraAiTeam.getModeLabel(ctx))
                .append(", ActiveModel=").append(AuraAiKeyRouter.getActiveSummary(ctx))
                .append(", FullAccess=").append(AuraAiAgent.isFullAccess(ctx) ? "ON" : "OFF")
                .append(", AutoCompact=").append(AuraAiAgent.isAutoCompact(ctx) ? "ON" : "OFF")
                .append(", Loops=").append(enabledLoops).append("/").append(loops.size())
                .append(", RoutineBots=").append(AuraWebAppHelper.loadRoutineBots(ctx).size())
                .append("\n");

        // Mini Apps & Store
        String lastWa = AuraWebAppHelper.getLastCapturedUrl();
        if (!TextUtils.isEmpty(lastWa)) {
            sb.append("Last Mini App URL: ").append(lastWa.length() > 90 ? (lastWa.substring(0, 90) + "...") : lastWa).append("\n");
        }
        int bmCount = AuraWebAppHelper.loadBookmarks(ctx).size();
        int mcpTools = AuraMcpClient.countActiveTools(ctx);
        int enabledCustom = 0;
        for (AuraAiWorkspace.CustomPlugin cp : AuraAiWorkspace.loadCustomPlugins(ctx)) {
            if (cp.enabled) enabledCustom++;
        }
        int storePlugins = AuraBuiltInPlugins.countEnabled(ctx) + enabledCustom;
        sb.append("Store & Providers: ").append(bmCount).append(" bookmark(s) | ")
                .append(mcpTools).append(" MCP tools, ").append(storePlugins).append(" enabled plugins | ")
                .append(AuraAiKeyRouter.getEnabledCount(ctx)).append(" external key(s) across ")
                .append(AuraAiKeyRouter.PRESETS.length).append(" live providers (+ OpenCode Free, Pollinations Free & 16 Cloudflare models: GPT-OSS 120B, Llama 4 Scout, GLM 4.7 Flash, Gemma 4 Vision, Qwen 3.8, Flux 1/2, Deepgram Aura-2 TTS, toMarkdown, BGE-M3, Whisper)\n");
        sb.append("Knowledge: You control 134 native/Telegram/MiniApp/Vault/Browser/VPS/ComputeNode/Phone/MCP tools (including cloud_browser_profile, workflow_manage, trigger_manage, tg_send_file, file_grep, mcp_list, mcp_search, mcp_connect, mcp_manage). Full official Telegram 13.4.6 parity unlocked: Telegram Wallet (@wallet + native GramWallet when server-enabled), Passkeys (Privacy & Security MTProto management + 3rd-party credential managers), Telegram Stars, Send a Gift / Collectible Gifts, Telegram Business, AI Compose, News Feed (for eligible/Premium accounts), Attach Camera, Trending Stickers, and Stories. AuraGram features include: v45.7 full-app hardening (zero CDP deadlocks + placeholder token rejection + content:// share guard + chunked multilingual translation & TTS + Vault session repair + topic/secret-chat summarization + SSH keyboard-interactive + MCP batch/SSE hardening), Multi-Account Browser Login Profiles (separate encrypted cookie jars for Google/Drive/site logins), Hands-Free Voice Talk Mode (TinyASR/Whisper + Deepgram Aura-2 TTS loop), 1-Tap Summarize Unread in any chat menu, Android Share to Aura AI from any app, 1-Tap AI Workflow Recipes, Smart Message Trigger Rules (auto-save notes, AI alerts, optional auto-reply), Home Screen App Shortcuts (Aura AI, Vault, Cloud Browser, Terminal), Universal HTTP + SSE MCP Client (48 curated official MCPs, 1-tap mcpServers JSON/CLI importer, OAuth 2.1 + PKCE, multi-header auth, Zapier/Pipedream multi-app routers, All-Auto Connector Permissions (zero popups), and AI-native /mcp commands), On-Device Offline TinyASR (75 languages, <40 MB packs), 100+ Account Vault, :swap, Auto Monitor, Keep-Alive Queue, Auto-Clean Firewall protecting aura_workspace/, Firebase + Saved Messages AES-256 Sync/Backup, Cloud Browser (Built-In persistent Agent Browser with Take over / Hand back + Free Cloud Node Chrome on Google Colab/Cloud Shell/Kaggle/Codespaces/VPS with zero-Docker Muse Live View & Lightpanda fast scraper + Zero-Key Cloudflare screenshot/pdf/scrape/links/json/markdown + optional Kernel/Steel.dev/Hyperbrowser Cloud Chrome), Live Terminal (Local Phone sh + Cloud Compute Nodes for Google Colab GPU/Cloud Shell/Kaggle/Codespaces + Encrypted VPS/Instabox SSH2 & SFTP), Opt-In Android Phone Control (official AccessibilityService with floating Approve/Deny banner on sensitive screens), Brave/Tavily/DuckDuckGo web_search, Jina Reader web_fetch, Flux 1/2 images, Groq/Cloudflare Whisper audio transcription, Deepgram Aura-2 TTS, Cloudflare toMarkdown document reader, Live HTTPS Site Publisher & 24/7 Cloud Crons (auragram-hub), ntfy.sh push alerts, Modal/E2B/OnlineCompiler cloud sandboxes, Currency/Wikipedia/QuickChart/Offline QR zero-key plugins, MCP Resources/Prompts, Nagram Chat Tools, Ghost Read, Anti-Delete, Mini App DOM Inspect/Interact, Live Preview Studio (Image Studio + HTML Preview/Source), Daily Bot Routine, Instant WebSocket MCP, Hybrid Lexical + BGE-M3 Semantic Knowledge Search, and Background /loop Automations.\n");
        AuraCloudBrowserEngine.SessionState bst = AuraCloudBrowserEngine.getState();
        List<AuraVpsManager.VpsProfile> vpsList = AuraVpsManager.loadProfiles(ctx);
        sb.append("Workstation State: CloudBrowser=").append(bst.active ? ("Active (" + bst.statusText + " · " + bst.currentUrl + ")") : "Idle")
                .append(" [engine=").append(AuraCloudBrowserEngine.getEngineShortLabel(ctx))
                .append(", desktop=").append(AuraCloudBrowserEngine.isDesktopMode(ctx) ? "ON" : "OFF").append("]")
                .append(" | ComputeNodes=").append(AuraComputeNodeManager.getCachedSummary())
                .append(" | VPS=").append(vpsList.size()).append(" server(s)")
                .append(" | Terminal=").append(AuraVpsManager.getTerminalSnapshot().targetLabel)
                .append(" | PhoneAgent=").append(AuraAccessibilityService.getStatusSummary(ctx))
                .append(" (safety=").append(AuraAccessibilityService.SAFETY_SHORT_LABELS[AuraAccessibilityService.getSafetyMode(ctx)]).append(")\n");
        return sb.toString();
    }

    /**
     * Detailed live report returned by aura_app_context MCP tool.
     */
    public static String buildFullReport(Context ctx) {
        ctx = resolveCtx(ctx);
        StringBuilder sb = new StringBuilder(buildCompactSystemSnapshot(ctx));
        if (ctx == null) return sb.toString().trim();
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                sb.append(String.format(Locale.US, "Device RAM: %d MB free / %d MB total (lowMem=%s)\n",
                        mi.availMem / (1024 * 1024), mi.totalMem / (1024 * 1024), mi.lowMemory));
            }
        } catch (Throwable ignore) {
        }
        try {
            StatFs sf = new StatFs(ctx.getFilesDir().getAbsolutePath());
            long availMb = (sf.getAvailableBlocksLong() * sf.getBlockSizeLong()) / (1024 * 1024);
            long totalMb = (sf.getBlockCountLong() * sf.getBlockSizeLong()) / (1024 * 1024);
            sb.append(String.format(Locale.US, "Phone Storage: %.1f GB free / %.1f GB total\n", availMb / 1024.0, totalMb / 1024.0));
        } catch (Throwable ignore) {
        }
        sb.append("Workspace: ").append(AuraAiWorkspace.getActiveWorkspace(ctx))
                .append(" (").append(AuraCacheManager.formatBytes(AuraAiWorkspace.computeWorkspaceSize(ctx))).append(")\n");
        sb.append("Vault Auto Monitor: ").append(AuraVaultMonitor.buildHealthReport(ctx)).append("\n");
        sb.append("AI Team Roster: ").append(AuraAiTeam.describeRoster(ctx)).append("\n");
        sb.append("Mini App Open Live: ").append(AuraWebAppHelper.hasActiveWebView() ? "YES (tg_webapp_inspect & tg_webapp_eval_js ready)" : "No").append("\n");
        sb.append("Knowledge Files: ").append(countKnowledgeFiles(ctx));
        return sb.toString().trim();
    }

    public static File getKnowledgeDir(Context ctx) {
        File d = new File(AuraAiWorkspace.getRoot(resolveCtx(ctx)), "knowledge");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private static void collectFilesRecursive(File dir, int depth, List<File> out) {
        if (dir == null || !dir.isDirectory() || depth > 3) return;
        File[] arr = dir.listFiles();
        if (arr == null) return;
        for (File f : arr) {
            if (f.getName().startsWith(".")) continue;
            if (f.isDirectory()) {
                collectFilesRecursive(f, depth + 1, out);
            } else if (f.isFile()) {
                out.add(f);
            }
        }
    }

    public static int countKnowledgeFiles(Context ctx) {
        List<File> all = new ArrayList<>();
        collectFilesRecursive(getKnowledgeDir(ctx), 0, all);
        return all.size();
    }

    public static String searchKnowledge(Context ctx, String query) {
        return searchKnowledge(ctx, query, null);
    }

    public static String searchKnowledge(Context ctx, String query, AtomicBoolean cancelled) {
        if (TextUtils.isEmpty(query)) return "ERROR: Provide a search keyword.";
        ctx = resolveCtx(ctx);
        List<File> files = new ArrayList<>();
        collectFilesRecursive(getKnowledgeDir(ctx), 0, files);
        if (files.isEmpty()) {
            return "No files in aura_workspace/knowledge/ yet. Export any chat via Export Chat (.txt) or save notes there so Aura AI can search them.";
        }
        Collections.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        String fullQ = query.toLowerCase(Locale.US).trim();
        String[] tokens = fullQ.split("\\s+");
        File root = getKnowledgeDir(ctx);
        String rootPrefix = root.getAbsolutePath() + "/";

        List<String> candRel = new ArrayList<>();
        List<String> candCacheKey = new ArrayList<>();
        List<String> candSnippet = new ArrayList<>();
        List<String> candEmbDocs = new ArrayList<>();
        List<Integer> candLexScore = new ArrayList<>();

        int maxScanFiles = Math.min(80, files.size());
        for (int fi = 0; fi < maxScanFiles; fi++) {
            if (cancelled != null && cancelled.get()) return "Search cancelled.";
            File f = files.get(fi);
            if (f.length() > 512_000L) continue;
            String txt = AuraAiWorkspace.readTextRaw(f, 49_152);
            if (txt.indexOf('\0') >= 0) continue;
            String lower = txt.toLowerCase(Locale.US);
            String rel = f.getAbsolutePath().startsWith(rootPrefix)
                    ? f.getAbsolutePath().substring(rootPrefix.length())
                    : f.getName();
            String relLower = rel.toLowerCase(Locale.US);
            int firstHit = lower.indexOf(fullQ);
            int matchedTokens = 0;
            int score = firstHit >= 0 ? 10 : 0;
            for (String tok : tokens) {
                if (tok.isEmpty()) continue;
                int p = lower.indexOf(tok);
                boolean relHit = relLower.contains(tok);
                if (p >= 0 || relHit) {
                    matchedTokens++;
                    score += (relHit ? 3 : 2);
                    if (firstHit < 0 && p >= 0) firstHit = p;
                }
            }
            int sStart = firstHit >= 0 ? Math.min(txt.length(), Math.max(0, firstHit - 100)) : 0;
            int sEnd = Math.max(sStart, firstHit >= 0 ? Math.min(txt.length(), firstHit + 240) : Math.min(220, txt.length()));
            String boundedSnippet = txt.substring(sStart, sEnd).replace('\n', ' ').trim();
            candRel.add(rel);
            candCacheKey.add(rel + ":" + f.lastModified() + ":" + f.length());
            candSnippet.add(boundedSnippet);
            candEmbDocs.add(rel + "\n" + (txt.length() > 1600 ? txt.substring(0, 1600) : txt));
            candLexScore.add(matchedTokens > 0 ? score : 0);
        }

        if (candRel.isEmpty()) {
            return "No searchable text files in aura_workspace/knowledge/ yet.";
        }

        // Hybrid Lexical + BGE-M3 Semantic Ranking (up to 30 most recent files; LRU-cached & graceful offline fallback)
        float[] semanticCos = new float[candRel.size()];
        if (ctx != null && (cancelled == null || !cancelled.get())) {
            int maxToEmbed = Math.min(30, candRel.size());
            List<Integer> uncachedIdx = new ArrayList<>();
            float[] queryVec = null;
            for (int i = 0; i < maxToEmbed; i++) {
                float[] hit = DOC_EMB_CACHE.get(candCacheKey.get(i));
                if (hit == null) uncachedIdx.add(i);
            }
            if (!uncachedIdx.isEmpty()) {
                for (int offset = 0; offset < uncachedIdx.size(); offset += 15) {
                    if (cancelled != null && cancelled.get()) break;
                    int end = Math.min(uncachedIdx.size(), offset + 15);
                    List<String> batch = new ArrayList<>();
                    if (queryVec == null) batch.add(query.trim());
                    for (int k = offset; k < end; k++) batch.add(candEmbDocs.get(uncachedIdx.get(k)));
                    float[][] vecs = AuraAiKeyRouter.computeEmbeddingsSync(ctx, batch);
                    if (vecs == null || vecs.length != batch.size()) break;
                    int startDoc = 0;
                    if (queryVec == null) {
                        queryVec = vecs[0];
                        startDoc = 1;
                    }
                    for (int k = offset; k < end; k++) {
                        int docIdx = uncachedIdx.get(k);
                        DOC_EMB_CACHE.put(candCacheKey.get(docIdx), vecs[startDoc + (k - offset)]);
                    }
                }
            } else if (maxToEmbed > 0 && (cancelled == null || !cancelled.get())) {
                float[][] qv = AuraAiKeyRouter.computeEmbeddingsSync(ctx, Collections.singletonList(query.trim()));
                if (qv != null && qv.length == 1) queryVec = qv[0];
            }
            if (queryVec != null) {
                for (int i = 0; i < maxToEmbed; i++) {
                    float[] dv = DOC_EMB_CACHE.get(candCacheKey.get(i));
                    if (dv != null) semanticCos[i] = cosineSimilarity(queryVec, dv);
                }
            }
        }

        List<int[]> matchIdxScore = new ArrayList<>();
        List<String> matchLines = new ArrayList<>();
        for (int i = 0; i < candRel.size(); i++) {
            int lex = candLexScore.get(i);
            float cos = semanticCos[i];
            boolean semMatch = cos >= 0.36f;
            if (lex <= 0 && !semMatch) continue;
            int semPts = semMatch ? Math.round((cos - 0.30f) * 30f) : 0;
            int totalScore = lex + semPts;
            String snippet = candSnippet.get(i);
            String tag = semMatch ? String.format(Locale.US, " [semantic %.2f]", cos) : "";
            matchIdxScore.add(new int[]{matchLines.size(), totalScore});
            matchLines.add("- " + candRel.get(i) + tag + ": " + snippet);
        }

        if (matchLines.isEmpty()) {
            return "No matches in aura_workspace/knowledge/ for '" + query + "'.";
        }
        Collections.sort(matchIdxScore, (a, b) -> Integer.compare(b[1], a[1]));
        StringBuilder sb = new StringBuilder();
        int cap = Math.min(8, matchIdxScore.size());
        for (int i = 0; i < cap; i++) {
            if (i > 0) sb.append("\n");
            sb.append(matchLines.get(matchIdxScore.get(i)[0]));
        }
        return sb.toString().trim();
    }

    private static float cosineSimilarity(float[] a, float[] b) {
        if (a == null || b == null || a.length == 0 || a.length != b.length) return 0f;
        double dot = 0.0;
        double na = 0.0;
        double nb = 0.0;
        for (int i = 0; i < a.length; i++) {
            double va = a[i];
            double vb = b[i];
            dot += va * vb;
            na += va * va;
            nb += vb * vb;
        }
        if (na <= 0.0 || nb <= 0.0) return 0f;
        return (float) (dot / (Math.sqrt(na) * Math.sqrt(nb)));
    }
}
