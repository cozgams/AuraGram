package org.auragram;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.os.BatteryManager;
import android.os.Build;
import android.text.TextUtils;

import org.json.JSONArray;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.ui.LaunchActivity;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * All-Account Auto Monitor Engine for AuraGram 100+ Account Vault:
 * - Tracks per-account idle days to warn before Telegram's auto-delete inactivity window
 * - Verifies active/sleeping session integrity, duplicates, ghost entries, and FloodWait/error notes
 * - Audits per-account cache + sleeping DB bloat and encrypted Firebase Cloud sync coverage
 * - Runs scheduled zero-RAM periodic background scans via JobScheduler
 * - Drives the Safe Guided Keep-Alive Queue to refresh overdue accounts sequentially
 */
public final class AuraVaultMonitor {

    private static final String PREFS = "auragram_vault_monitor";
    private static final String KEY_AUTO_MONITOR = "auto_monitor_enabled";
    private static final String KEY_IDLE_WARN_DAYS = "idle_warn_days";
    private static final String KEY_SCAN_INTERVAL_HRS = "scan_interval_hours";
    private static final String KEY_AUTO_CLEAN_SLEEPING = "auto_clean_sleeping_cache";
    private static final String KEY_LAST_ALERT_MS = "last_alert_ms";
    private static final String KEY_LAST_SCAN_MS = "last_scan_ms";
    private static final String KEY_ACTIVITY_LOGS = "activity_logs_json";

    // Keep-Alive Queue persistence
    private static final String KEY_KA_ACTIVE = "ka_active";
    private static final String KEY_KA_QUEUE = "ka_queue_ids";
    private static final String KEY_KA_INDEX = "ka_index";
    private static final String KEY_KA_AUTO_CYCLE = "ka_auto_cycle";
    private static final String KEY_KA_DELAY_SEC = "ka_delay_sec";

    private static final String CHANNEL_ID = "auragram_vault_monitor";
    private static final int NOTIF_ID = 9418;
    private static final int JOB_ID = 94180;
    private static final long ONE_DAY_MS = 24L * 60L * 60L * 1000L;
    private static final ExecutorService MONITOR_EXEC = Executors.newSingleThreadExecutor();

    public static final class AccountHealth {
        public String accountId = "";
        public int idleDays = 0;
        public boolean idleWarning = false;
        public boolean idleCritical = false;
        public boolean sessionValid = true;
        public boolean cloudBackedUp = false;
        public boolean bloatedCache = false;
        public boolean isDuplicateOrGhost = false;
        public boolean doneToday = false;
        public long cacheBytes = 0L;
        public long dbBytes = 0L;
        public int unreadCount = 0;
        public String lastHealthNote = "OK";

        public boolean needsAttention() {
            return idleWarning || !sessionValid || isDuplicateOrGhost;
        }
    }

    public static final class VaultSummary {
        public int totalCount = 0;
        public int activeCount = 0;
        public int sleepingCount = 0;
        public int idleWarnCount = 0;
        public int sessionIssueCount = 0;
        public int duplicateGhostCount = 0;
        public int unsyncedCount = 0;
        public int bloatedCount = 0;
        public int doneTodayCount = 0;
        public long totalCacheBytes = 0L;
        public long totalDbBytes = 0L;
        public String mostOverdueId = "";
        public String mostOverdueTitle = "";
        public int maxIdleDays = 0;
        public long lastScanMs = 0L;
        public final Map<String, AccountHealth> byId = new HashMap<>();

        public int attentionCount() {
            int n = 0;
            for (AccountHealth h : byId.values()) {
                if (h.needsAttention()) n++;
            }
            return n;
        }
    }

    private AuraVaultMonitor() {
    }

    private static SharedPreferences prefs(Context ctx) {
        Context app = ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
        return app != null ? app.getSharedPreferences(PREFS, Context.MODE_PRIVATE) : null;
    }

    public static boolean isAutoMonitorEnabled(Context ctx) {
        SharedPreferences p = prefs(ctx);
        return p == null || p.getBoolean(KEY_AUTO_MONITOR, true);
    }

    public static void setAutoMonitorEnabled(Context ctx, boolean enabled) {
        SharedPreferences p = prefs(ctx);
        if (p != null) p.edit().putBoolean(KEY_AUTO_MONITOR, enabled).apply();
        if (enabled) {
            schedulePeriodicScan(ctx);
        } else {
            cancelPeriodicScan(ctx);
        }
    }

    public static int getIdleWarnDays(Context ctx) {
        SharedPreferences p = prefs(ctx);
        return p != null ? p.getInt(KEY_IDLE_WARN_DAYS, 30) : 30;
    }

    public static void setIdleWarnDays(Context ctx, int days) {
        SharedPreferences p = prefs(ctx);
        if (p != null) p.edit().putInt(KEY_IDLE_WARN_DAYS, Math.max(7, Math.min(180, days))).apply();
    }

    public static int getScanIntervalHours(Context ctx) {
        SharedPreferences p = prefs(ctx);
        return p != null ? p.getInt(KEY_SCAN_INTERVAL_HRS, 24) : 24;
    }

    public static void setScanIntervalHours(Context ctx, int hours) {
        int clamped = hours <= 12 ? 12 : 24;
        SharedPreferences p = prefs(ctx);
        if (p != null) p.edit().putInt(KEY_SCAN_INTERVAL_HRS, clamped).apply();
        schedulePeriodicScan(ctx);
    }

    public static boolean isAutoCleanSleepingCacheEnabled(Context ctx) {
        SharedPreferences p = prefs(ctx);
        return p == null || p.getBoolean(KEY_AUTO_CLEAN_SLEEPING, true);
    }

    public static void setAutoCleanSleepingCacheEnabled(Context ctx, boolean enabled) {
        SharedPreferences p = prefs(ctx);
        if (p != null) p.edit().putBoolean(KEY_AUTO_CLEAN_SLEEPING, enabled).apply();
    }

    public static long getLastScanMs(Context ctx) {
        SharedPreferences p = prefs(ctx);
        return p != null ? p.getLong(KEY_LAST_SCAN_MS, 0L) : 0L;
    }

    // ---- Activity Log ----
    public static synchronized void appendLog(Context ctx, String event) {
        if (ctx == null || TextUtils.isEmpty(event)) return;
        SharedPreferences p = prefs(ctx);
        if (p == null) return;
        try {
            JSONArray cur = new JSONArray(p.getString(KEY_ACTIVITY_LOGS, "[]"));
            String stamp = new SimpleDateFormat("MMM d HH:mm", Locale.US).format(new Date());
            JSONArray next = new JSONArray();
            next.put("[" + stamp + "] " + event.trim());
            for (int i = 0; i < Math.min(39, cur.length()); i++) {
                next.put(cur.getString(i));
            }
            p.edit().putString(KEY_ACTIVITY_LOGS, next.toString()).apply();
        } catch (Throwable ignore) {
        }
    }

    public static synchronized List<String> loadLogs(Context ctx) {
        List<String> out = new ArrayList<>();
        SharedPreferences p = prefs(ctx);
        if (p == null) return out;
        try {
            JSONArray arr = new JSONArray(p.getString(KEY_ACTIVITY_LOGS, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                out.add(arr.getString(i));
            }
        } catch (Throwable ignore) {
        }
        return out;
    }

    public static synchronized void clearLogs(Context ctx) {
        SharedPreferences p = prefs(ctx);
        if (p != null) p.edit().putString(KEY_ACTIVITY_LOGS, "[]").apply();
    }

    // ---- Full Vault Audit ----
    public static VaultSummary scanAllSync(Context ctx) {
        return scanInternal(ctx, true, null);
    }

    /**
     * Fast light scan for synchronous UI callers (e.g. Settings Accounts Card):
     * skips recursive media/database size traversal so 100+ accounts evaluate in <3 ms.
     */
    private static volatile VaultSummary CACHED_LIGHT_SUMMARY = null;
    private static final java.util.concurrent.atomic.AtomicBoolean LIGHT_REFRESHING = new java.util.concurrent.atomic.AtomicBoolean(false);

    /**
     * Zero-disk-syscall helper for synchronous UI thread callers (Settings Accounts card).
     * Returns the latest cached summary (or a fast in-memory idle estimate on cold start)
     * while scheduling an async refresh.
     */
    public static VaultSummary getCachedLightSummary(Context ctx, List<AuraVaultManager.AccountRecord> preloaded) {
        VaultSummary cached = CACHED_LIGHT_SUMMARY;
        if (cached != null) return cached;
        VaultSummary fast = new VaultSummary();
        if (ctx != null && LIGHT_REFRESHING.compareAndSet(false, true)) {
            final Context app = ctx.getApplicationContext();
            new Thread(() -> {
                try {
                    scanLightSync(app, null);
                } finally {
                    LIGHT_REFRESHING.set(false);
                }
            }, "AuraVaultLightScan").start();
        }
        if (preloaded != null) {
            fast.totalCount = preloaded.size();
            for (AuraVaultManager.AccountRecord r : preloaded) {
                if (r.cloudSyncedMs <= 0) fast.unsyncedCount++;
            }
        }
        return fast;
    }

    public static VaultSummary scanLightSync(Context ctx) {
        return scanInternal(ctx, false, null);
    }

    public static VaultSummary scanLightSync(Context ctx, List<AuraVaultManager.AccountRecord> preloaded) {
        return scanInternal(ctx, false, preloaded);
    }

    private static VaultSummary scanInternal(Context ctx, boolean includeDiskSizes, List<AuraVaultManager.AccountRecord> preloaded) {
        VaultSummary summary = new VaultSummary();
        if (ctx == null) return summary;
        Context app = ctx.getApplicationContext();
        summary.lastScanMs = getLastScanMs(app);
        List<AuraVaultManager.AccountRecord> accounts = preloaded != null ? preloaded : AuraVaultManager.loadAccounts(app);
        Set<String> dupGhosts = AuraVaultManager.findDuplicateOrGhostIds(app, accounts);
        int warnDays = getIdleWarnDays(app);
        int critDays = Math.max(warnDays * 2, 60);
        long now = System.currentTimeMillis();

        for (AuraVaultManager.AccountRecord rec : accounts) {
            summary.totalCount++;
            AccountHealth h = new AccountHealth();
            h.accountId = rec.id;
            h.cloudBackedUp = rec.cloudSyncedMs > 0;
            h.doneToday = AuraVaultManager.isDoneToday(app, rec);
            h.isDuplicateOrGhost = dupGhosts.contains(rec.id);
            h.lastHealthNote = !TextUtils.isEmpty(rec.lastHealthNote) ? rec.lastHealthNote : "OK";

            if (h.doneToday) {
                summary.doneTodayCount++;
            }
            if (!h.cloudBackedUp) {
                summary.unsyncedCount++;
            }
            if (h.isDuplicateOrGhost) {
                summary.duplicateGhostCount++;
            }

            if (rec.activeSlot >= 0) {
                summary.activeCount++;
                h.idleDays = 0;
                try {
                    h.sessionValid = UserConfig.getInstance(rec.activeSlot).isClientActivated();
                } catch (Throwable ignore) {
                    h.sessionValid = true;
                }
                int liveUnread = AuraVaultManager.getActiveSlotUnreadCount(rec.activeSlot);
                h.unreadCount = liveUnread >= 0 ? liveUnread : rec.lastUnreadCount;
            } else {
                summary.sleepingCount++;
                h.unreadCount = rec.lastUnreadCount;
                long refMs = rec.lastUsedMs > 0 ? rec.lastUsedMs : rec.createdMs;
                if (refMs > 0 && now > refMs) {
                    h.idleDays = (int) ((now - refMs) / ONE_DAY_MS);
                }
                h.idleWarning = h.idleDays >= warnDays;
                h.idleCritical = h.idleDays >= critDays;
                if (h.idleWarning) {
                    summary.idleWarnCount++;
                }
                if (h.idleDays > summary.maxIdleDays) {
                    summary.maxIdleDays = h.idleDays;
                    summary.mostOverdueId = rec.id;
                    summary.mostOverdueTitle = rec.getEffectiveTitle();
                }

                File pDir = AuraVaultManager.getProfileDirExisting(app, rec.id);
                File filesDir = new File(pDir, "files");
                File prefsDir = new File(pDir, "prefs");
                boolean hasTgnet = new File(filesDir, "tgnet.dat").length() > 0
                        || new File(filesDir, "tgnet.dat.bak").length() > 0;
                boolean hasPref = new File(prefsDir, "userconfing.xml").length() > 0
                        || new File(prefsDir, "userconfing.xml.bak").length() > 0;
                h.sessionValid = hasTgnet && hasPref;
                if (!h.sessionValid && "OK".equals(h.lastHealthNote)) {
                    h.lastHealthNote = "Missing session files";
                }
                if (includeDiskSizes && filesDir.exists() && filesDir.isDirectory()) {
                    File[] children = filesDir.listFiles();
                    if (children != null) {
                        for (File c : children) {
                            String n = c.getName();
                            if (n.startsWith("cache4.db") || n.startsWith("file_paths.db") || n.startsWith("stories")) {
                                h.dbBytes += c.length();
                            }
                        }
                    }
                }
            }

            if (!h.sessionValid) {
                summary.sessionIssueCount++;
            }

            if (includeDiskSizes) {
                h.cacheBytes = AuraCacheManager.getAccountCacheBytes(app, rec);
                h.bloatedCache = h.cacheBytes > (80L * 1024L * 1024L)
                        || (AuraConfig.trimSleepingDb && h.dbBytes > (25L * 1024L * 1024L));
                if (h.bloatedCache) {
                    summary.bloatedCount++;
                }
                summary.totalCacheBytes += h.cacheBytes;
                summary.totalDbBytes += h.dbBytes;
            }
            summary.byId.put(rec.id, h);
        }
        CACHED_LIGHT_SUMMARY = summary;
        return summary;
    }

    public static VaultSummary runScheduledAuditSync(Context ctx) {
        return runScheduledAuditSync(ctx, null);
    }

    public static VaultSummary runScheduledAuditSync(Context ctx, java.util.concurrent.atomic.AtomicBoolean cancelled) {
        if (ctx == null) return new VaultSummary();
        if (cancelled != null && cancelled.get()) return new VaultSummary();
        Context app = ctx.getApplicationContext();
        long now = System.currentTimeMillis();
        VaultSummary s = scanAllSync(app);

        long autoFreed = 0L;
        if (isAutoCleanSleepingCacheEnabled(app) && s.bloatedCount > 0) {
            List<AuraVaultManager.AccountRecord> accounts = AuraVaultManager.loadAccounts(app);
            for (AuraVaultManager.AccountRecord rec : accounts) {
                if (cancelled != null && cancelled.get()) return s;
                if (rec.activeSlot >= 0) continue;
                AccountHealth h = s.byId.get(rec.id);
                if (h != null && h.cacheBytes > (80L * 1024L * 1024L)) {
                    File accCache = AuraCacheManager.getAccountCacheDir(app, rec);
                    long before = AuraCacheManager.getDirectorySize(accCache);
                    AuraCacheManager.cleanHeavyMediaOnSwitch(accCache);
                    long after = AuraCacheManager.getDirectorySize(accCache);
                    if (before > after) autoFreed += (before - after);
                }
            }
            if (AuraConfig.trimSleepingDb) {
                autoFreed += AuraCacheManager.trimSleepingChatDatabases(app);
            }
            if (autoFreed > 0) {
                s = scanAllSync(app);
            }
        }

        SharedPreferences p = prefs(app);
        if (p != null) {
            p.edit().putLong(KEY_LAST_SCAN_MS, now).apply();
        }
        s.lastScanMs = now;

        String logMsg = String.format(Locale.US,
                "Audit: %d accts, %d idle>=%dd, %d alerts, %d unsynced%s",
                s.totalCount, s.idleWarnCount, getIdleWarnDays(app),
                s.sessionIssueCount + s.duplicateGhostCount, s.unsyncedCount,
                autoFreed > 0 ? (", auto-freed " + AuraCacheManager.formatBytes(autoFreed)) : "");
        appendLog(app, logMsg);

        if (isAutoMonitorEnabled(app)) {
            maybePostGroupedAlertSync(app, s);
        }
        if (AuraFirebaseCloud.isAutoVaultBackupEnabled(app) && AuraFirebaseCloud.isSignedIn(app)
                && (now - AuraFirebaseCloud.getLastVaultBackupMs(app)) > 20L * 3600L * 1000L) {
            boolean unmetered = false;
            try {
                ConnectivityManager cm = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
                if (cm != null) {
                    unmetered = cm.getActiveNetwork() != null && !cm.isActiveNetworkMetered();
                }
            } catch (Throwable ignore) {
            }
            boolean chargingOk = true;
            if (AuraFirebaseCloud.isAutoBackupChargingOnly(app)) {
                try {
                    Intent bat = app.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
                    int st = bat != null ? bat.getIntExtra(BatteryManager.EXTRA_STATUS, -1) : -1;
                    chargingOk = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL;
                } catch (Throwable ignore) {
                    chargingOk = false;
                }
            }
            if (unmetered && chargingOk && (cancelled == null || !cancelled.get())) {
                try {
                    String backupRes = AuraFirebaseCloud.syncAllToCloudSync(app, cancelled);
                    appendLog(app, "Auto-Backup: " + backupRes);
                } catch (Throwable e) {
                    appendLog(app, "Auto-Backup error: " + e.getMessage());
                }
            }
        }
        return s;
    }

    public static void maybePostIdleAlertWithSummaryAsync(Context ctx, VaultSummary summary) {
        if (ctx == null || summary == null || !isAutoMonitorEnabled(ctx)) return;
        final Context app = ctx.getApplicationContext();
        MONITOR_EXEC.execute(() -> {
            try {
                maybePostGroupedAlertSync(app, summary);
            } catch (Throwable ignore) {
            }
        });
    }

    public static void maybePostIdleAlertAsync(Context ctx) {
        if (ctx == null || !isAutoMonitorEnabled(ctx)) return;
        final Context app = ctx.getApplicationContext();
        MONITOR_EXEC.execute(() -> {
            try {
                SharedPreferences p = prefs(app);
                long last = p != null ? p.getLong(KEY_LAST_SCAN_MS, 0L) : 0L;
                if (System.currentTimeMillis() - last < (6L * 3600L * 1000L)) {
                    VaultSummary s = scanAllSync(app);
                    maybePostGroupedAlertSync(app, s);
                } else {
                    runScheduledAuditSync(app);
                }
            } catch (Throwable ignore) {
            }
        });
    }

    private static void maybePostGroupedAlertSync(Context app, VaultSummary s) {
        if (app == null || s == null) return;
        int alerts = s.idleWarnCount + s.sessionIssueCount + s.duplicateGhostCount;
        if (alerts <= 0) return;
        SharedPreferences p = prefs(app);
        long last = p != null ? p.getLong(KEY_LAST_ALERT_MS, 0L) : 0L;
        long now = System.currentTimeMillis();
        if (now - last < ONE_DAY_MS) return;

        try {
            NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && !nm.areNotificationsEnabled()) {
                return;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL_ID, "Account Vault Auto Monitor", NotificationManager.IMPORTANCE_LOW);
                ch.setDescription("Daily grouped summary of idle risk, session issues, and Vault sync status.");
                ch.setShowBadge(false);
                nm.createNotificationChannel(ch);
            }

            int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                piFlags |= PendingIntent.FLAG_IMMUTABLE;
            }
            Intent intent = new Intent(app, LaunchActivity.class);
            intent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(app, NOTIF_ID, intent, piFlags);

            StringBuilder sb = new StringBuilder();
            if (s.idleWarnCount > 0) {
                sb.append(s.idleWarnCount).append(" idle ").append(getIdleWarnDays(app)).append("d+");
                if (!TextUtils.isEmpty(s.mostOverdueTitle)) {
                    sb.append(" (").append(s.mostOverdueTitle).append(" ").append(s.maxIdleDays).append("d)");
                }
            }
            if (s.sessionIssueCount > 0) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(s.sessionIssueCount).append(" session alert");
            }
            if (s.duplicateGhostCount > 0) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(s.duplicateGhostCount).append(" duplicate/ghost");
            }
            if (s.unsyncedCount > 0) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(s.unsyncedCount).append(" unsynced");
            }

            Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(app, CHANNEL_ID)
                    : new Notification.Builder(app);
            b.setSmallIcon(R.drawable.aura_ic_monitor)
                    .setContentTitle("Account Vault Auto Monitor")
                    .setContentText(sb.toString())
                    .setStyle(new Notification.BigTextStyle().bigText(sb.toString()))
                    .setAutoCancel(true)
                    .setContentIntent(pi);

            nm.notify(NOTIF_ID, b.build());
            if (p != null) p.edit().putLong(KEY_LAST_ALERT_MS, now).apply();
            appendLog(app, "Notified: " + sb);
        } catch (Throwable ignore) {
        }
    }

    // ---- Background Scheduler (0 MB Idle RAM) ----
    public static void schedulePeriodicScan(Context ctx) {
        if (ctx == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) return;
        Context app = ctx.getApplicationContext();
        if (!isAutoMonitorEnabled(app)) {
            cancelPeriodicScan(app);
            return;
        }
        try {
            JobScheduler js = (JobScheduler) app.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null) return;
            long intervalMs = Math.max(12, getScanIntervalHours(app)) * 3600L * 1000L;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                JobInfo existing = js.getPendingJob(JOB_ID);
                if (existing != null && existing.getIntervalMillis() == intervalMs) {
                    return;
                }
            }
            ComponentName cn = new ComponentName(app, AuraVaultMonitorJobService.class);
            JobInfo.Builder b = new JobInfo.Builder(JOB_ID, cn)
                    .setPeriodic(intervalMs);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                b.setRequiresBatteryNotLow(true);
            }
            try {
                b.setPersisted(true);
                js.schedule(b.build());
            } catch (Throwable permFallback) {
                JobInfo.Builder fallback = new JobInfo.Builder(JOB_ID, cn)
                        .setPeriodic(intervalMs);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    fallback.setRequiresBatteryNotLow(true);
                }
                js.schedule(fallback.build());
            }
        } catch (Throwable ignore) {
        }
    }

    public static void cancelPeriodicScan(Context ctx) {
        if (ctx == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) return;
        try {
            JobScheduler js = (JobScheduler) ctx.getApplicationContext().getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js != null) js.cancel(JOB_ID);
        } catch (Throwable ignore) {
        }
    }

    // ---- Safe Guided Keep-Alive Queue ----
    public static synchronized void startKeepAliveQueue(Context ctx, List<String> vaultIds, boolean autoCycle, int delaySec) {
        SharedPreferences p = prefs(ctx);
        if (p == null || vaultIds == null || vaultIds.isEmpty()) return;
        try {
            JSONArray arr = new JSONArray();
            for (String id : vaultIds) {
                if (!TextUtils.isEmpty(id)) arr.put(id);
            }
            if (arr.length() == 0) return;
            p.edit()
                    .putBoolean(KEY_KA_ACTIVE, true)
                    .putString(KEY_KA_QUEUE, arr.toString())
                    .putInt(KEY_KA_INDEX, 0)
                    .putBoolean(KEY_KA_AUTO_CYCLE, autoCycle)
                    .putInt(KEY_KA_DELAY_SEC, Math.max(8, Math.min(30, delaySec)))
                    .commit();
            appendLog(ctx, "Started Keep-Alive Queue (" + arr.length() + " accounts, " + (autoCycle ? "Auto" : "Manual") + ")");
        } catch (Throwable ignore) {
        }
    }

    public static boolean isKeepAliveActive(Context ctx) {
        SharedPreferences p = prefs(ctx);
        return p != null && p.getBoolean(KEY_KA_ACTIVE, false);
    }

    public static boolean isKeepAliveAutoCycle(Context ctx) {
        SharedPreferences p = prefs(ctx);
        return p != null && p.getBoolean(KEY_KA_AUTO_CYCLE, true);
    }

    public static void setKeepAliveAutoCycle(Context ctx, boolean autoCycle) {
        SharedPreferences p = prefs(ctx);
        if (p != null) p.edit().putBoolean(KEY_KA_AUTO_CYCLE, autoCycle).apply();
    }

    public static int getKeepAliveDelaySec(Context ctx) {
        SharedPreferences p = prefs(ctx);
        return p != null ? p.getInt(KEY_KA_DELAY_SEC, 12) : 12;
    }

    public static synchronized int[] getKeepAliveProgress(Context ctx) {
        SharedPreferences p = prefs(ctx);
        if (p == null || !p.getBoolean(KEY_KA_ACTIVE, false)) return new int[]{0, 0};
        try {
            JSONArray arr = new JSONArray(p.getString(KEY_KA_QUEUE, "[]"));
            int idx = p.getInt(KEY_KA_INDEX, 0);
            return new int[]{Math.min(idx + 1, arr.length()), arr.length()};
        } catch (Throwable ignore) {
            return new int[]{0, 0};
        }
    }

    public static synchronized String getKeepAliveCurrentId(Context ctx) {
        SharedPreferences p = prefs(ctx);
        if (p == null || !p.getBoolean(KEY_KA_ACTIVE, false)) return "";
        try {
            JSONArray arr = new JSONArray(p.getString(KEY_KA_QUEUE, "[]"));
            int idx = p.getInt(KEY_KA_INDEX, 0);
            if (idx >= 0 && idx < arr.length()) {
                return arr.optString(idx, "");
            }
        } catch (Throwable ignore) {
        }
        return "";
    }

    public static synchronized String peekKeepAliveNextId(Context ctx) {
        SharedPreferences p = prefs(ctx);
        if (p == null || !p.getBoolean(KEY_KA_ACTIVE, false)) return "";
        try {
            JSONArray arr = new JSONArray(p.getString(KEY_KA_QUEUE, "[]"));
            int idx = p.getInt(KEY_KA_INDEX, 0) + 1;
            if (idx >= 0 && idx < arr.length()) {
                return arr.optString(idx, "");
            }
        } catch (Throwable ignore) {
        }
        return "";
    }

    public static synchronized String markKeepAliveCurrentDoneAndPeekNext(Context ctx) {
        SharedPreferences p = prefs(ctx);
        if (p == null || !p.getBoolean(KEY_KA_ACTIVE, false)) return "";
        try {
            JSONArray arr = new JSONArray(p.getString(KEY_KA_QUEUE, "[]"));
            int nextIdx = p.getInt(KEY_KA_INDEX, 0) + 1;
            if (nextIdx >= arr.length()) {
                stopKeepAliveQueue(ctx, "Completed Keep-Alive Queue (" + arr.length() + " accounts refreshed)");
                return "";
            }
            p.edit().putInt(KEY_KA_INDEX, nextIdx).commit();
            return arr.optString(nextIdx, "");
        } catch (Throwable ignore) {
            stopKeepAliveQueue(ctx, "Keep-Alive Queue stopped");
            return "";
        }
    }

    public static synchronized void stopKeepAliveQueue(Context ctx) {
        stopKeepAliveQueue(ctx, "Keep-Alive Queue paused/stopped");
    }

    private static synchronized void stopKeepAliveQueue(Context ctx, String reason) {
        SharedPreferences p = prefs(ctx);
        if (p == null) return;
        boolean was = p.getBoolean(KEY_KA_ACTIVE, false);
        p.edit().putBoolean(KEY_KA_ACTIVE, false).putInt(KEY_KA_INDEX, 0).commit();
        if (was && !TextUtils.isEmpty(reason)) {
            appendLog(ctx, reason);
        }
    }

    public static String formatRelativeTime(long tsMs) {
        if (tsMs <= 0) return "Never";
        long diff = Math.max(0L, System.currentTimeMillis() - tsMs);
        long mins = diff / 60_000L;
        if (mins < 2) return "Just now";
        if (mins < 60) return mins + "m ago";
        long hrs = mins / 60;
        if (hrs < 24) return hrs + "h ago";
        long days = hrs / 24;
        return days + "d ago";
    }

    public static String buildHealthReport(Context ctx) {
        VaultSummary s = scanAllSync(ctx);
        if (s.totalCount == 0) return "Vault empty (0 accounts).";
        String base = String.format(Locale.US,
                "%d total (%d active, %d sleeping), %d idle >=%dd, %d session/dup issue(s), %d/%d done today, %d unsynced, %s cache",
                s.totalCount, s.activeCount, s.sleepingCount, s.idleWarnCount,
                getIdleWarnDays(ctx), s.sessionIssueCount + s.duplicateGhostCount,
                s.doneTodayCount, s.totalCount, s.unsyncedCount,
                AuraCacheManager.formatBytes(s.totalCacheBytes));
        if (!TextUtils.isEmpty(s.mostOverdueTitle) && s.maxIdleDays > 0) {
            base += " (longest idle: " + s.mostOverdueTitle + " " + s.maxIdleDays + "d)";
        }
        return base;
    }
}
