package org.auragram;

import android.app.ActivityManager;
import android.content.Context;
import android.os.StatFs;
import android.text.TextUtils;

import org.telegram.messenger.BuildVars;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.TLRPC;

import java.io.File;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Full AuraGram Self-Awareness & Personal Knowledge Base Engine (v20):
 * - Gives Aura AI and Remote Antigravity a live compact snapshot of AuraGram's features,
 *   active account, 100+ Vault groups, phone RAM/storage, Mini App bookmarks, MCP servers,
 *   and configured AI Team models.
 * - Searches personal notes/docs/chat exports inside aura_workspace/knowledge/.
 */
public final class AuraAppKnowledge {

    private AuraAppKnowledge() {
    }

    /**
     * Compact (~280 token) live context injected automatically into Aura AI's system prompt.
     */
    public static String buildCompactSystemSnapshot(Context ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("[AuraGram Live Context]\n");
        sb.append("App: AuraGram ").append(BuildVars.BUILD_VERSION_STRING).append(" (official Telegram 13.4.6 base, 4/64 low-RAM tuned)\n");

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

        // Features & flags
        sb.append("Features: Mini App Keep-Alive=").append(AuraConfig.miniAppBackgroundKeepAlive ? "ON" : "OFF")
                .append(", Mute Mini App Audio=").append(AuraConfig.miniAppMuteAudio ? "ON" : "OFF")
                .append(", Remote MCP=").append(AuraRemoteControl.isRunning() ? "ON" : "OFF")
                .append(", AI Team=").append(AuraAiTeam.getModeLabel(ctx))
                .append(", Cloud=").append(AuraFirebaseCloud.isSignedIn(ctx) ? "Connected" : "Signed out")
                .append("\n");

        // Mini Apps & MCP
        String lastWa = AuraWebAppHelper.getLastCapturedUrl();
        if (!TextUtils.isEmpty(lastWa)) {
            sb.append("Last Mini App URL: ").append(lastWa.length() > 90 ? (lastWa.substring(0, 90) + "...") : lastWa).append("\n");
        }
        int bmCount = AuraWebAppHelper.loadBookmarks(ctx).size();
        int mcpTools = AuraMcpClient.countActiveTools(ctx);
        int storePlugins = AuraBuiltInPlugins.countEnabled(ctx) + AuraAiWorkspace.loadCustomPlugins(ctx).size();
        sb.append("Mini App Bookmarks: ").append(bmCount)
                .append(" | Aura Store: ").append(mcpTools).append(" MCP tools, ").append(storePlugins).append(" plugins")
                .append(" | Configured External Keys: ").append(AuraAiKeyRouter.getEnabledCount(ctx))
                .append(" (+ 3 built-in free Cloudflare specialists)\n");
        sb.append("Knowledge: You know all AuraGram features (100+ Vault, :swap, Auto Monitor & Keep-Alive Queue, Auto-Clean Firewall protecting aura_workspace/, Firebase AES-256 Cloud, Mini App Keep-Alive & Mute Audio, Live Preview Studio, Aura Store MCP/Plugins/Skills, and Multi-Model AI Team).\n");
        return sb.toString();
    }

    /**
     * Detailed live report returned by aura_app_context MCP tool.
     */
    public static String buildFullReport(Context ctx) {
        StringBuilder sb = new StringBuilder(buildCompactSystemSnapshot(ctx));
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
        sb.append("Mini App Open Live: ").append(AuraWebAppHelper.hasActiveWebView() ? "YES (tg_webapp_eval_js ready)" : "No").append("\n");
        sb.append("Knowledge Files: ").append(countKnowledgeFiles(ctx));
        return sb.toString().trim();
    }

    public static File getKnowledgeDir(Context ctx) {
        File d = new File(AuraAiWorkspace.getRoot(ctx), "knowledge");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    public static int countKnowledgeFiles(Context ctx) {
        File[] arr = getKnowledgeDir(ctx).listFiles();
        return arr != null ? arr.length : 0;
    }

    public static String searchKnowledge(Context ctx, String query) {
        if (TextUtils.isEmpty(query)) return "Provide a search keyword.";
        String q = query.toLowerCase(Locale.US).trim();
        File[] files = getKnowledgeDir(ctx).listFiles();
        if (files == null || files.length == 0) {
            return "No files in aura_workspace/knowledge/ yet. Save notes or export chats there so Aura AI can search them.";
        }
        StringBuilder sb = new StringBuilder();
        int hits = 0;
        for (File f : files) {
            if (f.isDirectory()) continue;
            String txt = AuraAiWorkspace.readTextRaw(f, 24000);
            String lower = txt.toLowerCase(Locale.US);
            int idx = lower.indexOf(q);
            if (idx >= 0 || f.getName().toLowerCase(Locale.US).contains(q)) {
                hits++;
                int start = Math.max(0, idx - 120);
                int end = Math.min(txt.length(), Math.max(idx + 240, 260));
                String snippet = idx >= 0 ? txt.substring(start, end).replace('\n', ' ') : txt.substring(0, Math.min(200, txt.length())).replace('\n', ' ');
                sb.append("- ").append(f.getName()).append(": ").append(snippet).append("\n");
                if (hits >= 8) break;
            }
        }
        return hits > 0 ? sb.toString().trim() : ("No matches in aura_workspace/knowledge/ for '" + query + "'.");
    }
}
