package org.auragram;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Build;
import android.text.TextUtils;
import android.view.View;

import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.BuildVars;
import org.telegram.messenger.R;
import org.telegram.ui.Components.IconBackgroundColors;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Real-Time System Health & Diagnostics Center (v38):
 * - Live Device RAM, App Java Heap, Active Account Slots, Free Storage & Protected AI Workspace metrics
 * - 1-tap Trim RAM & Sleeping Caches (cleans sleeping media/DBs + WebView cache without touching AI workspace)
 * - Parallel 6-Endpoint Health Check across AI Gateway, Cloud Hub, Cloudflare MCP, MCP Registry, Translate API, and Firebase Cloud
 * - 1-tap Copy Redacted Diagnostic Report (zero API keys, tokens, or phone numbers)
 */
public class AuraSystemDiagnosticsActivity extends AuraBaseFragment {

    private static final int ID_TRIM_NOW = 1;
    private static final int ID_RUN_PROBE = 2;
    private static final int ID_COPY_REPORT = 3;
    private static final int ID_OPEN_VAULT = 4;
    private static final int ID_CLEAR_TR_CACHE = 5;

    private static final ExecutorService EXEC = createProbePool();

    private static ExecutorService createProbePool() {
        java.util.concurrent.ThreadPoolExecutor ex = new java.util.concurrent.ThreadPoolExecutor(
                6, 6, 30L, TimeUnit.SECONDS,
                new java.util.concurrent.LinkedBlockingQueue<>(),
                r -> {
                    Thread t = new Thread(r, "AuraDiagProbe");
                    t.setDaemon(true);
                    return t;
                });
        ex.allowCoreThreadTimeOut(true);
        return ex;
    }

    private volatile boolean trimming = false;
    private volatile boolean probing = false;
    private final java.util.concurrent.atomic.AtomicLong probeGen = new java.util.concurrent.atomic.AtomicLong(0);
    private volatile AuraVaultMonitor.VaultSummary cachedMonitorSummary = new AuraVaultMonitor.VaultSummary();

    private volatile long managedCacheBytes = 0L;
    private volatile long workspaceBytes = 0L;
    private volatile String aiGatewayStatus = "Not tested";
    private volatile String aiGatewayVersion = "";
    private volatile String cloudHubStatus = "Not tested";
    private volatile String cloudHubVersion = "";
    private volatile String cfStatus = "Not tested";
    private volatile String cfWorkerVersion = "";
    private volatile String registryStatus = "Not tested";
    private volatile String translateStatus = "Not tested";
    private volatile String firebaseProbeStatus = "Not tested";
    private volatile String cloudStatus = "Checking...";

    @Override
    protected CharSequence getTitle() {
        return "System Diagnostics";
    }

    @Override
    public View createView(Context context) {
        View v = super.createView(context);
        refreshLocalMetricsAsync(context);
        return v;
    }

    @Override
    public void onResume() {
        super.onResume();
        if (getParentActivity() != null) {
            refreshLocalMetricsAsync(getParentActivity());
        }
    }

    private void refreshLocalMetricsAsync(Context ctx) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext();
        if (!probing && "Not tested".equals(firebaseProbeStatus)) {
            cloudStatus = AuraFirebaseCloud.isSignedIn(app) ? "Signed in" : "Signed out";
        } else if (!probing && (cloudStatus.startsWith("Active · ") || cloudStatus.startsWith("Off · "))) {
            String suffix = cloudStatus.substring(cloudStatus.indexOf(" · "));
            cloudStatus = (AuraFirebaseCloud.isSignedIn(app) ? "Active" : "Off") + suffix;
        }
        EXEC.execute(() -> {
            AuraVaultManager.syncActiveSlotsFromLive(app);
            AuraVaultMonitor.VaultSummary monSnap = AuraVaultMonitor.scanLightSync(app);
            long managed = AuraCacheManager.getTotalManagedCacheBytes(app);
            long ws = AuraAiWorkspace.computeWorkspaceSize(app);
            AndroidUtilities.runOnUIThread(() -> {
                cachedMonitorSummary = monSnap;
                managedCacheBytes = managed;
                workspaceBytes = ws;
                if (!isFinished && listView != null && listView.adapter != null && getParentActivity() != null) {
                    safeUpdateList(false);
                }
            });
        });
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        Context ctx = getParentActivity();
        if (ctx == null) return;

        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        boolean lowMem = false;
        long freeRamMb = 0L;
        long totalRamMb = 0L;
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                am.getMemoryInfo(mi);
                freeRamMb = mi.availMem / (1024L * 1024L);
                totalRamMb = mi.totalMem / (1024L * 1024L);
                lowMem = mi.lowMemory;
            }
        } catch (Throwable ignore) {
        }

        Runtime rt = Runtime.getRuntime();
        long heapUsedMb = Math.max(0L, (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L));
        long heapMaxMb = Math.max(1L, rt.maxMemory() / (1024L * 1024L));

        AuraVaultMonitor.VaultSummary mon = cachedMonitorSummary;
        int attention = mon.attentionCount();

        String heroTitle = lowMem ? "Low Device RAM" : (attention > 0 ? "Vault Attention" : "System Healthy");
        String heroBadge = lowMem ? "Low RAM" : (attention > 0 ? (attention + " Alert") : "Healthy");
        int sBg = lowMem ? AuraUiHelper.softRedBg() : (attention > 0 ? AuraUiHelper.softAmberBg() : AuraUiHelper.softGreenBg());
        int sTxt = lowMem ? AuraUiHelper.softRedText() : (attention > 0 ? AuraUiHelper.softAmberText() : AuraUiHelper.softGreenText());
        int g1 = lowMem ? 0xFFEF4444 : (attention > 0 ? 0xFFF59E0B : 0xFF22C55E);
        int g2 = lowMem ? 0xFFB91C1C : (attention > 0 ? 0xFFD97706 : 0xFF15803D);

        items.add(UItem.asCustomShadow(AuraUiHelper.createStatusHeroCard(
                ctx, R.drawable.aura_ic_monitor, g1, g2,
                heroTitle, heroBadge, sBg, sTxt,
                AuraConfig.formatHardwareModel() + " · Android " + Build.VERSION.RELEASE + " · " + AuraConfig.getVersionSummary()
        )));

        // Memory & Performance
        items.add(UItem.asHeader("Memory & Performance"));
        items.add(AuraUiHelper.colorRow(9101, IconBackgroundColors.BLUE, R.drawable.aura_ic_monitor, "Device RAM",
                totalRamMb > 0 ? (freeRamMb + " / " + totalRamMb + " MB") : "--"));
        items.add(AuraUiHelper.colorRow(9102, IconBackgroundColors.BLUE_DEEP, R.drawable.aura_ic_general, "App Heap",
                heapUsedMb + " / " + heapMaxMb + " MB"));
        items.add(AuraUiHelper.colorRow(9103, IconBackgroundColors.CYAN, R.drawable.aura_ic_vault, "Active Slots",
                mon.activeCount + " / " + AuraConfig.maxActiveSlots + (AuraConfig.lowRamMode ? " · Turbo" : "")));
        items.add(AuraUiHelper.colorRow(ID_TRIM_NOW, IconBackgroundColors.ORANGE, R.drawable.msg_clear,
                trimming ? "Trimming RAM & Caches..." : "Trim RAM & Sleeping Caches").accent());
        items.add(UItem.asShadow("Auto-Clean Firewall guarantees your AI projects, skills, memory, and logins are never deleted."));

        // Storage & Firewall
        items.add(UItem.asHeader("Storage & Firewall"));
        items.add(AuraUiHelper.colorRow(9201, IconBackgroundColors.ORANGE, R.drawable.aura_ic_general, "Free Storage",
                AuraCacheManager.formatDeviceFreeStorage(ctx)));
        items.add(AuraUiHelper.colorRow(9202, IconBackgroundColors.RED, R.drawable.msg_clear, "Managed Temp Cache",
                AuraCacheManager.formatBytes(managedCacheBytes)));
        items.add(AuraUiHelper.colorRow(9203, IconBackgroundColors.GREEN, R.drawable.aura_ic_shield, "AI Workspace",
                AuraCacheManager.formatBytes(workspaceBytes) + " · Safe"));
        items.add(UItem.asShadow(null));

        // Account Vault & Services
        items.add(UItem.asHeader("Vault & Background Services"));
        items.add(AuraUiHelper.colorRow(ID_OPEN_VAULT, IconBackgroundColors.BLUE, R.drawable.aura_ic_vault, "Vault Health",
                mon.totalCount + " · " + (attention > 0 ? (attention + " alert") : "All OK")));
        items.add(AuraUiHelper.colorRow(9301, IconBackgroundColors.GREEN, R.drawable.aura_ic_keepalive, "Keep-Alive",
                AuraBackgroundService.isServiceRunning() ? "Running" : "Idle · 0 MB"));
        items.add(AuraUiHelper.colorRow(9302, IconBackgroundColors.PURPLE, R.drawable.aura_ic_timer, "Vault Auto Monitor",
                AuraVaultMonitor.isAutoMonitorEnabled(ctx) ? ("Every " + AuraVaultMonitor.getScanIntervalHours(ctx) + "h") : "Off"));
        items.add(AuraUiHelper.colorRow(ID_CLEAR_TR_CACHE, IconBackgroundColors.CYAN, R.drawable.msg_translate, "Translator Cache",
                AuraTranslator.getCacheCount() + " cached"));
        items.add(UItem.asShadow(null));

        // Live Endpoint Health Check
        items.add(UItem.asHeader("Live Network & Endpoint Self-Test"));
        items.add(AuraUiHelper.colorRow(ID_RUN_PROBE, IconBackgroundColors.BLUE_ALT, R.drawable.aura_ic_sync,
                probing ? "Probing Live Endpoints..." : "Run Live Health Check").accent());
        items.add(AuraUiHelper.colorRow(9400, IconBackgroundColors.PURPLE, R.drawable.aura_ic_sparkle, "AI Gateway", aiGatewayStatus));
        items.add(AuraUiHelper.colorRow(9405, IconBackgroundColors.CYAN, R.drawable.aura_ic_globe, "Cloud Hub", cloudHubStatus));
        items.add(AuraUiHelper.colorRow(9401, IconBackgroundColors.BLUE, R.drawable.aura_ic_remote, "Cloudflare MCP", cfStatus));
        items.add(AuraUiHelper.colorRow(9402, IconBackgroundColors.BLUE_DEEP, R.drawable.aura_ic_mcp, "MCP Registry", registryStatus));
        items.add(AuraUiHelper.colorRow(9403, IconBackgroundColors.ORANGE, R.drawable.aura_ic_globe, "Translate API", translateStatus));
        items.add(AuraUiHelper.colorRow(9404, IconBackgroundColors.BLUE_LIGHT, R.drawable.aura_ic_cloud, "Cloud Sync", cloudStatus));
        items.add(AuraUiHelper.colorRow(ID_COPY_REPORT, IconBackgroundColors.GRAY, R.drawable.msg_copy, "Copy Report", "Redacted"));
        items.add(UItem.asShadow("Copies only system health & latency metrics. Strictly excludes API keys, tokens, and phone numbers."));
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        switch (item.id) {
            case ID_TRIM_NOW: {
                if (trimming) return;
                trimming = true;
                safeUpdateList(true);
                final Context app = ctx.getApplicationContext();
                Thread trimThread = new Thread(() -> {
                    try {
                        long freed = AuraCacheManager.cleanAllSleepingCaches(app);
                        long extraFreed = AuraCacheManager.cleanWebViewCacheDirs(app);
                        if (AuraConfig.trimSleepingDb) {
                            extraFreed += AuraCacheManager.trimSleepingChatDatabases(app);
                        }
                        if (extraFreed > 0) AuraConfig.recordCleanup(app, extraFreed);
                        freed += extraFreed;
                        System.gc();
                        final long fFreed = freed;
                        long managed = AuraCacheManager.getTotalManagedCacheBytes(app);
                        long ws = AuraAiWorkspace.computeWorkspaceSize(app);
                        AuraVaultMonitor.VaultSummary mon = AuraVaultMonitor.scanLightSync(app);
                        trimming = false;
                        AndroidUtilities.runOnUIThread(() -> {
                            managedCacheBytes = managed;
                            workspaceBytes = ws;
                            cachedMonitorSummary = mon;
                            if (!isFinished && getParentActivity() != null) {
                                AuraUiHelper.showSuccessBulletin(this, "Freed " + AuraCacheManager.formatBytes(fFreed) + " & compacted memory");
                            }
                            safeUpdateList(true);
                        });
                    } catch (Throwable ignore) {
                        trimming = false;
                        AndroidUtilities.runOnUIThread(() -> {
                            safeUpdateList(true);
                        });
                    }
                }, "AuraDiagTrim");
                trimThread.setDaemon(true);
                trimThread.start();
                break;
            }
            case ID_RUN_PROBE:
                runLiveProbes(ctx);
                break;
            case ID_OPEN_VAULT:
                presentFragment(new AuraAccountVaultActivity());
                break;
            case ID_CLEAR_TR_CACHE:
                AuraTranslator.clearCache();
                AuraUiHelper.showSuccessBulletin(this, "Cleared translator cache");
                safeUpdateList(true);
                break;
            case ID_COPY_REPORT:
                AuraWebAppHelper.copyToClipboard(ctx, "AuraGram Diagnostics", buildRedactedReport(ctx));
                AuraUiHelper.showCopyBulletin(this, "Copied redacted diagnostic report");
                break;
            case 9400:
                presentFragment(new AuraAiKeysActivity());
                break;
            case 9405:
                presentFragment(new AuraVpsManagerActivity());
                break;
            case 9401:
                presentFragment(new AuraRemoteControlActivity());
                break;
            case 9402:
                presentFragment(new AuraAiStoreActivity());
                break;
            case 9403:
                presentFragment(new AuraGeneralSettingsActivity());
                break;
            case 9404:
                presentFragment(new AuraCloudActivity());
                break;
        }
    }

    private void runLiveProbes(Context ctx) {
        if (probing) return;
        probing = true;
        final long gen = probeGen.incrementAndGet();
        aiGatewayStatus = "Checking...";
        cloudHubStatus = "Checking...";
        cfStatus = "Checking...";
        registryStatus = "Checking...";
        translateStatus = "Checking...";
        firebaseProbeStatus = "Checking...";
        final boolean signedIn = AuraFirebaseCloud.isSignedIn(ctx);
        cloudStatus = "Checking...";
        safeUpdateList(true);

        final Context app = ctx.getApplicationContext();
        final Runnable postRefresh = () -> AndroidUtilities.runOnUIThread(() -> {
            if (probeGen.get() == gen && !isFinished && listView != null && listView.adapter != null && getParentActivity() != null) {
                safeUpdateList(false);
            }
        });
        Thread coord = new Thread(() -> {
            try {
                AuraVaultManager.syncActiveSlotsFromLive(app);
                AuraVaultMonitor.VaultSummary monSnap = AuraVaultMonitor.scanLightSync(app);
                if (probeGen.get() == gen) cachedMonitorSummary = monSnap;
                CountDownLatch latch = new CountDownLatch(6);

                EXEC.execute(() -> {
                    try {
                        String[] res = probeWorkerHealth(AuraAiKeyRouter.getAiGatewayUrl(app) + "/health");
                        if (probeGen.get() == gen) {
                            aiGatewayStatus = res[0];
                            aiGatewayVersion = res[1];
                        }
                    } finally {
                        latch.countDown();
                        postRefresh.run();
                    }
                });
                EXEC.execute(() -> {
                    try {
                        String[] res = probeWorkerHealth(AuraAiKeyRouter.getHubGatewayUrl(app) + "/health");
                        if (probeGen.get() == gen) {
                            cloudHubStatus = res[0];
                            cloudHubVersion = res[1];
                        }
                    } finally {
                        latch.countDown();
                        postRefresh.run();
                    }
                });
                EXEC.execute(() -> {
                    try {
                        String[] res = probeWorkerHealth(AuraRemoteControl.getCloudflareUrl(app) + "/health");
                        if (probeGen.get() == gen) {
                            cfStatus = res[0];
                            cfWorkerVersion = res[1];
                        }
                    } finally {
                        latch.countDown();
                        postRefresh.run();
                    }
                });
                EXEC.execute(() -> {
                    try {
                        String r = probeHttpGet("https://registry.modelcontextprotocol.io/v0.1/servers?limit=1", false);
                        if (probeGen.get() == gen) registryStatus = r;
                    } finally {
                        latch.countDown();
                        postRefresh.run();
                    }
                });
                EXEC.execute(() -> {
                    try {
                        String r = probeHttpGet("https://translate.googleapis.com/translate_a/single?client=gtx&sl=en&tl=es&dt=t&q=hi", false);
                        if (!r.startsWith("Online")) {
                            String fb = probeHttpGet("https://clients5.google.com/translate_a/t?client=dict-chrome-ex&sl=en&tl=es&q=hi", false);
                            if (fb.startsWith("Online")) r = fb;
                        }
                        if (probeGen.get() == gen) translateStatus = r;
                    } finally {
                        latch.countDown();
                        postRefresh.run();
                    }
                });
                EXEC.execute(() -> {
                    try {
                        String fbRes = probeHttpGet("https://firestore.googleapis.com/$discovery/rest?version=v1", false);
                        if (probeGen.get() == gen) {
                            firebaseProbeStatus = fbRes;
                            String fbShort = fbRes.startsWith("Online · ") ? fbRes.substring("Online · ".length()) : fbRes;
                            cloudStatus = (signedIn ? "Active · " : "Off · ") + fbShort;
                        }
                    } finally {
                        latch.countDown();
                        postRefresh.run();
                    }
                });

                boolean allFinished = false;
                try {
                    allFinished = latch.await(16, TimeUnit.SECONDS);
                } catch (InterruptedException ignore) {
                    Thread.currentThread().interrupt();
                }
                if (!allFinished && probeGen.get() == gen) {
                    if ("Checking...".equals(aiGatewayStatus)) aiGatewayStatus = "Timeout";
                    if ("Checking...".equals(cloudHubStatus)) cloudHubStatus = "Timeout";
                    if ("Checking...".equals(cfStatus)) cfStatus = "Timeout";
                    if ("Checking...".equals(registryStatus)) registryStatus = "Timeout";
                    if ("Checking...".equals(translateStatus)) translateStatus = "Timeout";
                    if ("Checking...".equals(firebaseProbeStatus)) {
                        firebaseProbeStatus = "Timeout";
                        cloudStatus = (signedIn ? "Active · Timeout" : "Off · Timeout");
                    }
                }

                long managed = AuraCacheManager.getTotalManagedCacheBytes(app);
                long ws = AuraAiWorkspace.computeWorkspaceSize(app);
                if (probeGen.get() == gen) probing = false;
                AndroidUtilities.runOnUIThread(() -> {
                    if (probeGen.get() != gen) return;
                    managedCacheBytes = managed;
                    workspaceBytes = ws;
                    android.app.Activity act = getParentActivity();
                    if (act != null && !act.isFinishing() && (Build.VERSION.SDK_INT < 17 || !act.isDestroyed())
                            && !isFinished && listView != null && listView.adapter != null) {
                        safeUpdateList(true);
                        AuraUiHelper.showSuccessBulletin(this, "Live endpoint check complete");
                    }
                });
            } catch (Throwable ignore) {
                probing = false;
                AndroidUtilities.runOnUIThread(() -> {
                    safeUpdateList(true);
                });
            }
        }, "AuraDiagCoord");
        coord.setDaemon(true);
        coord.start();
    }

    private static String[] probeWorkerHealth(String urlStr) {
        long t0 = System.currentTimeMillis();
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(7000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("User-Agent", "AuraGram/" + BuildVars.BUILD_VERSION_STRING);
            int code = conn.getResponseCode();
            long ms = Math.max(1L, System.currentTimeMillis() - t0);
            if (code == 200) {
                StringBuilder sb = new StringBuilder();
                try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null && sb.length() < 65_536) sb.append(line);
                }
                JSONObject o = new JSONObject(sb.toString());
                String ver = o.isNull("version") ? "" : o.optString("version", "");
                boolean ok = o.optBoolean("ok", true);
                if (!ok) {
                    return new String[]{"Degraded · " + ms + " ms", ver};
                }
                boolean hasD1 = o.has("d1Ready");
                boolean d1Ready = o.optBoolean("d1Ready", false);
                if (hasD1 && !d1Ready) {
                    return new String[]{"No D1 · " + ms + " ms", ver};
                }
                boolean hasAi = o.has("workersAiReady");
                boolean aiReady = o.optBoolean("workersAiReady", true);
                if (hasAi && !aiReady) {
                    return new String[]{"Degraded · " + ms + " ms", ver};
                }
                boolean hasBr = o.has("browserRenderingReady");
                boolean brReady = o.optBoolean("browserRenderingReady", false);
                boolean nodesReady = o.optBoolean("computeNodesReady", false);
                int tools = o.optInt("toolsCount", 0);
                if (tools > 0) {
                    return new String[]{tools + " tools · " + ms + " ms", ver};
                }
                org.json.JSONArray models = o.optJSONArray("freeModels");
                if (models != null) {
                    return new String[]{models.length() + " models · " + ms + " ms", ver};
                }
                if (hasD1) {
                    String tag = (hasBr && brReady) ? (nodesReady ? "Full Hub" : "D1+BR") : "D1 OK";
                    return new String[]{tag + " · " + ms + " ms", ver};
                }
                return new String[]{"Online · " + ms + " ms", ver};
            }
            return new String[]{"HTTP " + code + " (" + ms + " ms)", ""};
        } catch (Throwable e) {
            return new String[]{"Offline", ""};
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String probeHttpGet(String urlStr, boolean showBodyLen) {
        long t0 = System.currentTimeMillis();
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(7000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("User-Agent", "AuraGram/" + BuildVars.BUILD_VERSION_STRING);
            int code = conn.getResponseCode();
            long ms = Math.max(1L, System.currentTimeMillis() - t0);
            if (code == 200) {
                if (showBodyLen) {
                    int cl = conn.getContentLength();
                    return "Online · " + ms + " ms" + (cl > 0 ? (" · " + cl + " B") : "");
                }
                return "Online · " + ms + " ms";
            }
            return "HTTP " + code + " (" + ms + " ms)";
        } catch (Throwable e) {
            return "Offline";
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private String buildRedactedReport(Context ctx) {
        Runtime rt = Runtime.getRuntime();
        long heapUsedMb = Math.max(0L, (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L));
        long heapMaxMb = Math.max(1L, rt.maxMemory() / (1024L * 1024L));
        AuraVaultMonitor.VaultSummary mon = cachedMonitorSummary;

        StringBuilder sb = new StringBuilder();
        sb.append("AuraGram Diagnostics (Redacted)\n");
        sb.append("Version: ").append(AuraConfig.getVersionSummary()).append("\n");
        sb.append("Device: ").append(AuraConfig.formatHardwareModel())
                .append(" (Android ").append(Build.VERSION.RELEASE).append(", SDK ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append("Device RAM: ").append(AuraCacheManager.formatDeviceRam(ctx)).append("\n");
        sb.append("App Heap: ").append(heapUsedMb).append(" / ").append(heapMaxMb).append(" MB\n");
        sb.append("Free Storage: ").append(AuraCacheManager.formatDeviceFreeStorage(ctx)).append("\n");
        sb.append("Temp Cache: ").append(AuraCacheManager.formatBytes(managedCacheBytes)).append("\n");
        sb.append("AI Workspace: ").append(AuraCacheManager.formatBytes(workspaceBytes)).append("\n");
        sb.append("Vault Accounts: ").append(mon.totalCount).append(" (active slots ")
                .append(mon.activeCount).append("/").append(AuraConfig.maxActiveSlots)
                .append(", alerts ").append(mon.attentionCount()).append(")\n");
        sb.append("Keep-Alive Service: ").append(AuraBackgroundService.isServiceRunning() ? "Running" : "Idle").append("\n");
        sb.append("Remote MCP Relay: ").append(AuraRemoteControl.isRunning() ? AuraRemoteControl.getLastRelayStatus() : "Off").append("\n");
        sb.append("AI Providers Configured: ").append(AuraAiKeyRouter.getEnabledCount(ctx)).append(" external key(s) (+ Free Suite)\n");
        sb.append("Translator: ").append(AuraTranslator.getProviderName(AuraConfig.translatorProvider))
                .append(" (cache ").append(AuraTranslator.getCacheCount()).append(")\n");
        sb.append("AI Gateway: ").append(TextUtils.isEmpty(aiGatewayVersion) ? "" : ("v" + aiGatewayVersion + " · ")).append(aiGatewayStatus).append("\n");
        sb.append("Cloud Hub: ").append(TextUtils.isEmpty(cloudHubVersion) ? "" : ("v" + cloudHubVersion + " · ")).append(cloudHubStatus).append("\n");
        sb.append("Cloudflare MCP: ").append(TextUtils.isEmpty(cfWorkerVersion) ? "" : ("v" + cfWorkerVersion + " · ")).append(cfStatus).append("\n");
        sb.append("MCP Registry: ").append(registryStatus).append("\n");
        sb.append("Translate API: ").append(translateStatus).append("\n");
        sb.append("Firebase Cloud: ").append(cloudStatus).append(" (Probe: ").append(firebaseProbeStatus).append(")");
        return sb.toString();
    }

    @Override
    public void onFragmentDestroy() {
        probeGen.incrementAndGet();
        probing = false;
        super.onFragmentDestroy();
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        return false;
    }
}
