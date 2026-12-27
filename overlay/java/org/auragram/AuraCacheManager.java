package org.auragram;

import android.app.ActivityManager;
import android.content.Context;
import android.os.StatFs;
import android.util.SparseArray;

import org.telegram.messenger.FileLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.UserConfig;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * Per-account isolated media & cache storage + automatic cleanup engine.
 * Every active slot and every sleeping vault account maintains its own separate cache folder.
 */
public final class AuraCacheManager {

    private static final String SLOTS_ROOT = "auragram_slots";
    private static final long AUTO_CLEAN_INTERVAL_MS = 6L * 60L * 60L * 1000L; // 6 hours
    public static final long SLEEPING_DB_TRIM_THRESHOLD_BYTES = 25L * 1024L * 1024L;
    private static final long SWITCH_AVATAR_MAX_FILE_BYTES = 256L * 1024L;
    private static final long SWITCH_AVATAR_BUDGET_BYTES = 8L * 1024L * 1024L;
    private static final int MAX_WALK_DEPTH = 16;
    private static final ExecutorService CLEANUP_EXECUTOR = Executors.newSingleThreadExecutor(AuraUiHelper.daemonFactory("AuraCacheClean"));

    private static final SparseArray<SparseArray<File>> slotMediaDirsCache = new SparseArray<>();
    private static final AtomicReferenceArray<File[]> fastSlotDirs = new AtomicReferenceArray<>(4);

    private AuraCacheManager() {
    }

    public static File getSlotCacheRootExisting(Context ctx, int slot) {
        if (ctx == null) return null;
        int safeSlot = Math.max(0, Math.min(3, slot));
        File base = ctx.getExternalCacheDir();
        if (base == null || !base.canWrite()) {
            base = ctx.getCacheDir();
        }
        return base != null ? new File(new File(base, SLOTS_ROOT), "slot_" + safeSlot) : null;
    }

    public static File getSlotCacheRoot(Context ctx, int slot) {
        File root = getSlotCacheRootExisting(ctx, slot);
        if (root != null && !root.exists()) {
            root.mkdirs();
        }
        return root;
    }

    /**
     * Returns isolated media directories (cache, images, video, audio, documents, stories)
     * strictly scoped to the given account slot so accounts never share cache files.
     */
    public static synchronized SparseArray<File> getIsolatedMediaDirs(Context ctx, int slot) {
        int safeSlot = Math.max(0, Math.min(3, slot));
        SparseArray<File> cached = slotMediaDirsCache.get(safeSlot);
        if (cached != null) {
            return cached;
        }
        SparseArray<File> dirs = new SparseArray<>();
        File slotRoot = getSlotCacheRoot(ctx, safeSlot);
        dirs.put(FileLoader.MEDIA_DIR_CACHE, ensureDir(slotRoot, "cache"));
        dirs.put(FileLoader.MEDIA_DIR_IMAGE, ensureDir(slotRoot, "images"));
        dirs.put(FileLoader.MEDIA_DIR_AUDIO, ensureDir(slotRoot, "audio"));
        dirs.put(FileLoader.MEDIA_DIR_VIDEO, ensureDir(slotRoot, "video"));
        dirs.put(FileLoader.MEDIA_DIR_DOCUMENT, ensureDir(slotRoot, "documents"));
        dirs.put(FileLoader.MEDIA_DIR_FILES, ensureDir(slotRoot, "files"));
        dirs.put(FileLoader.MEDIA_DIR_STORIES, ensureDir(slotRoot, "stories"));
        slotMediaDirsCache.put(safeSlot, dirs);
        return dirs;
    }

    public static File getIsolatedDirectory(Context ctx, int account, int type) {
        if (ctx == null) return null;
        if (type == FileLoader.MEDIA_DIR_IMAGE_PUBLIC || type == FileLoader.MEDIA_DIR_VIDEO_PUBLIC) {
            return null;
        }
        int slot = account >= 0 && account < UserConfig.MAX_ACCOUNT_COUNT ? account : Math.max(0, UserConfig.selectedAccount);
        int safeSlot = Math.max(0, Math.min(3, slot));
        File[] slotArr = (type >= 0 && type < 16) ? fastSlotDirs.get(safeSlot) : null;
        if (slotArr != null) {
            File f = slotArr[type];
            if (f != null && f.exists()) return f;
        }
        SparseArray<File> dirs = getIsolatedMediaDirs(ctx, slot);
        File[] flat = new File[16];
        for (int i = 0; i < dirs.size(); i++) {
            int k = dirs.keyAt(i);
            if (k >= 0 && k < 16) flat[k] = dirs.valueAt(i);
        }
        fastSlotDirs.set(safeSlot, flat);
        File dir = dirs.get(type);
        if (dir == null) {
            dir = dirs.get(FileLoader.MEDIA_DIR_CACHE);
        }
        if (dir != null && !dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    private static File ensureDir(File parent, String child) {
        File d = new File(parent, child);
        if (!d.exists()) {
            d.mkdirs();
        }
        File nomedia = new File(d, ".nomedia");
        if (!nomedia.exists()) {
            try {
                nomedia.createNewFile();
            } catch (Throwable ignore) {
            }
        }
        return d;
    }

    public static File getVaultCacheRootExisting(Context ctx, String vaultId) {
        if (ctx == null || vaultId == null) return null;
        File base = ctx.getExternalCacheDir();
        if (base == null || !base.canWrite()) {
            base = ctx.getCacheDir();
        }
        return base != null ? new File(new File(base, SLOTS_ROOT), "vault_" + vaultId) : null;
    }

    public static File getVaultCacheRoot(Context ctx, String vaultId) {
        File dir = getVaultCacheRootExisting(ctx, vaultId);
        if (dir != null && !dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    public static File getAccountCacheDir(Context ctx, AuraVaultManager.AccountRecord record) {
        if (ctx == null || record == null) return null;
        if (record.activeSlot >= 0) {
            return getSlotCacheRootExisting(ctx, record.activeSlot);
        }
        File ext = getVaultCacheRootExisting(ctx, record.id);
        if (ext != null && ext.exists() && ext.list() != null && ext.list().length > 0) {
            return ext;
        }
        File legacy = new File(AuraVaultManager.getProfileDirExisting(ctx, record.id), "cache");
        return legacy.exists() ? legacy : ext;
    }

    public static long getDirectorySize(File dir) {
        return getDirectorySize(dir, 0);
    }

    private static long getDirectorySize(File dir, int depth) {
        if (dir == null || !dir.exists() || depth > MAX_WALK_DEPTH) return 0L;
        if (dir.isFile()) return dir.length();
        long total = 0L;
        File[] children = dir.listFiles();
        if (children != null) {
            for (File c : children) {
                if (c.isDirectory()) {
                    total += getDirectorySize(c, depth + 1);
                } else {
                    total += c.length();
                }
            }
        }
        return total;
    }

    public static long getAccountCacheBytes(Context ctx, AuraVaultManager.AccountRecord record) {
        return getDirectorySize(getAccountCacheDir(ctx, record));
    }

    /**
     * Cleans heavy media (videos, documents, audio, stories, files > 256 KB) on account switch
     * while preserving small chat/group/user avatars & thumbnails (up to 8 MB) for instant load.
     */
    public static long cleanHeavyMediaOnSwitch(File accountCacheRoot) {
        if (accountCacheRoot == null || !accountCacheRoot.exists() || isProtectedPath(accountCacheRoot)) return 0L;
        long freed = 0L;
        for (String heavy : new String[]{"video", "documents", "audio", "stories"}) {
            freed += cleanDirectoryContents(new File(accountCacheRoot, heavy));
        }
        List<File> tinyFiles = new ArrayList<>();
        long tinyTotal = 0L;
        for (String lightDirName : new String[]{"cache", "images", "files"}) {
            File dir = new File(accountCacheRoot, lightDirName);
            if (!dir.exists()) continue;
            List<File> all = new ArrayList<>();
            collectFiles(dir, all);
            for (File f : all) {
                if (".nomedia".equals(f.getName()) || isProtectedPath(f)) continue;
                long len = f.length();
                if (len > SWITCH_AVATAR_MAX_FILE_BYTES) {
                    if (f.delete()) freed += len;
                } else {
                    tinyFiles.add(f);
                    tinyTotal += len;
                }
            }
        }
        if (tinyTotal > SWITCH_AVATAR_BUDGET_BYTES) {
            Collections.sort(tinyFiles, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
            for (File f : tinyFiles) {
                if (tinyTotal <= SWITCH_AVATAR_BUDGET_BYTES) break;
                long len = f.length();
                if (f.delete()) {
                    tinyTotal -= len;
                    freed += len;
                }
            }
        }
        return freed;
    }

    public static long cleanDirectoryContents(File dir) {
        return cleanDirectoryContents(dir, 0);
    }

    private static long cleanDirectoryContents(File dir, int depth) {
        if (dir == null || !dir.exists() || depth > MAX_WALK_DEPTH || isProtectedPath(dir)) return 0L;
        long freed = 0L;
        File[] children = dir.listFiles();
        if (children != null) {
            for (File c : children) {
                if (".nomedia".equals(c.getName()) || isProtectedPath(c)) continue;
                if (c.isDirectory()) {
                    freed += cleanDirectoryContents(c, depth + 1);
                } else {
                    long len = c.length();
                    if (c.delete()) {
                        freed += len;
                    }
                }
            }
        }
        return freed;
    }

    /**
     * Hardcoded Auto-Clean Firewall: NEVER deletes AI Workspace, Projects, Memory, Skills,
     * offline voice packs (TinyASR), encrypted AuraGram configs, or Vault session credentials.
     */
    private static boolean isProtectedPath(File f) {
        if (f == null) return false;
        String p = f.getAbsolutePath().replace('\\', '/');
        String pl = p.toLowerCase(Locale.US);
        if (pl.contains("aura_workspace") || pl.contains("auragram_ai") || pl.contains("auragram_mcp")
                || pl.contains("auragram_vps") || pl.contains("auragram_cloud") || pl.contains("auragram_compute")
                || pl.contains("auragram_workflows") || pl.contains("auragram_triggers") || pl.contains("aura_browser_profiles")
                || pl.contains("/dictation") || pl.contains("/tinyasr") || pl.contains("/speech_models") || pl.contains("/whisper")) {
            return true;
        }
        if (p.contains("auragram_vault")) {
            return !(p.contains("/auragram_vault/profiles/") && (p.endsWith("/cache") || p.contains("/cache/")));
        }
        return false;
    }

    public static long getWebViewCacheBytes(Context ctx) {
        if (ctx == null) return 0L;
        long total = 0L;
        for (File d : getWebViewDisposableDirs(ctx)) {
            total += getDirectorySize(d);
        }
        return total;
    }

    public static long cleanWebViewCacheDirs(Context ctx) {
        if (ctx == null) return 0L;
        long freed = 0L;
        for (File d : getWebViewDisposableDirs(ctx)) {
            freed += cleanDirectoryContents(d);
        }
        return freed;
    }

    private static List<File> getWebViewDisposableDirs(Context ctx) {
        List<File> dirs = new ArrayList<>();
        File dataDir = ctx.getFilesDir().getParentFile();
        if (dataDir == null) return dirs;
        File webDefault = new File(new File(dataDir, "app_webview"), "Default");
        dirs.add(new File(webDefault, "Cache"));
        dirs.add(new File(webDefault, "Code Cache"));
        dirs.add(new File(webDefault, "GPUCache"));
        dirs.add(new File(new File(webDefault, "Service Worker"), "CacheStorage"));
        File appCache = ctx.getCacheDir();
        if (appCache != null) {
            dirs.add(new File(appCache, "WebView"));
        }
        return dirs;
    }

    public static long trimSleepingChatDatabases(Context ctx) {
        return trimSleepingChatDatabases(ctx, false);
    }

    public static long trimSleepingChatDatabases(Context ctx, boolean forceAll) {
        if (ctx == null) return 0L;
        long freed = 0L;
        for (AuraVaultManager.AccountRecord rec : AuraVaultManager.loadAccounts(ctx)) {
            if (rec.activeSlot >= 0) continue;
            File filesDir = new File(AuraVaultManager.getProfileDirExisting(ctx, rec.id), "files");
            File[] children = filesDir.listFiles();
            if (children == null) continue;
            long combinedBytes = 0L;
            List<File> dbFiles = new ArrayList<>();
            for (File f : children) {
                if (!f.isFile()) continue;
                String n = f.getName();
                // NEVER touch tgnet*, dc*, auth* session keys! Only inspect re-syncable chat SQLite caches.
                if (n.startsWith("cache4.db") || n.startsWith("file_paths.db") || n.startsWith("stories")) {
                    combinedBytes += f.length();
                    dbFiles.add(f);
                }
            }
            if (!forceAll && combinedBytes <= SLEEPING_DB_TRIM_THRESHOLD_BYTES) {
                continue;
            }
            for (File f : dbFiles) {
                long len = f.length();
                if (f.delete()) freed += len;
            }
        }
        return freed;
    }

    public static long getSleepingDbBytes(Context ctx) {
        if (ctx == null) return 0L;
        long total = 0L;
        for (AuraVaultManager.AccountRecord rec : AuraVaultManager.loadAccounts(ctx)) {
            if (rec.activeSlot >= 0) continue;
            File filesDir = new File(AuraVaultManager.getProfileDirExisting(ctx, rec.id), "files");
            File[] children = filesDir.listFiles();
            if (children == null) continue;
            for (File f : children) {
                if (!f.isFile()) continue;
                String n = f.getName();
                if (n.startsWith("cache4.db") || n.startsWith("file_paths.db") || n.startsWith("stories")) {
                    total += f.length();
                }
            }
        }
        return total;
    }

    public static long getTotalManagedCacheBytes(Context ctx) {
        if (ctx == null) return 0L;
        long total = getWebViewCacheBytes(ctx);
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (AuraVaultManager.AccountRecord rec : AuraVaultManager.loadAccounts(ctx)) {
            File d = getAccountCacheDir(ctx, rec);
            if (d != null && d.exists()) {
                try {
                    if (seen.add(d.getCanonicalPath())) total += getDirectorySize(d);
                } catch (Throwable ignore) {
                    if (seen.add(d.getAbsolutePath())) total += getDirectorySize(d);
                }
            }
        }
        for (int s = 0; s < UserConfig.MAX_ACCOUNT_COUNT; s++) {
            File d = getSlotCacheRootExisting(ctx, s);
            if (d != null && d.exists()) {
                try {
                    if (seen.add(d.getCanonicalPath())) total += getDirectorySize(d);
                } catch (Throwable ignore) {
                    if (seen.add(d.getAbsolutePath())) total += getDirectorySize(d);
                }
            }
        }
        return total;
    }

    public static long cleanAccountCache(Context ctx, AuraVaultManager.AccountRecord record) {
        if (ctx == null || record == null) return 0L;
        long freed = cleanDirectoryContents(getAccountCacheDir(ctx, record));
        if (freed > 0) {
            AuraConfig.recordCleanup(ctx, freed);
        }
        return freed;
    }

    public static long cleanAllSleepingCaches(Context ctx) {
        if (ctx == null) return 0L;
        List<AuraVaultManager.AccountRecord> accounts = AuraVaultManager.loadAccounts(ctx);
        long freed = 0L;
        for (AuraVaultManager.AccountRecord rec : accounts) {
            if (rec.activeSlot < 0) {
                freed += cleanDirectoryContents(getAccountCacheDir(ctx, rec));
            }
        }
        if (freed > 0) {
            AuraConfig.recordCleanup(ctx, freed);
        }
        return freed;
    }

    public static long cleanAllCaches(Context ctx) {
        if (ctx == null) return 0L;
        List<AuraVaultManager.AccountRecord> accounts = AuraVaultManager.loadAccounts(ctx);
        long freed = 0L;
        for (AuraVaultManager.AccountRecord rec : accounts) {
            freed += cleanDirectoryContents(getAccountCacheDir(ctx, rec));
        }
        // Also clean any leftover slot dirs & disposable WebView HTTP/GPU caches
        for (int s = 0; s < UserConfig.MAX_ACCOUNT_COUNT; s++) {
            freed += cleanDirectoryContents(getSlotCacheRootExisting(ctx, s));
        }
        freed += cleanWebViewCacheDirs(ctx);
        if (freed > 0) {
            AuraConfig.recordCleanup(ctx, freed);
        }
        return freed;
    }

    public static void scheduleAutoCleanupAsync(Context ctx, boolean force) {
        if (ctx == null) return;
        final Context appCtx = ctx.getApplicationContext();
        CLEANUP_EXECUTOR.execute(() -> runAutoCleanupSync(appCtx, force));
    }

    /**
     * Runs the 3-stage automatic cleanup engine:
     * 1. Delete cached media files older than autoCleanMaxAgeDays
     * 2. Enforce per-account MB cap (trim oldest files first)
     * 3. Enforce global storage guard (trim oldest sleeping accounts first)
     */
    public static long runAutoCleanupSync(Context ctx, boolean force) {
        try {
            AuraConfig.load(ctx);
            long lastRun = AuraConfig.getLastAutoCleanMs(ctx);
            long now = System.currentTimeMillis();
            if (!force && lastRun > 0 && (now - lastRun) < AUTO_CLEAN_INTERVAL_MS) {
                return 0L;
            }

            List<AuraVaultManager.AccountRecord> accounts = AuraVaultManager.loadAccounts(ctx);
            long totalFreed = 0L;

            // Stage 1: Age-based media cleanup
            int maxAgeDays = AuraConfig.autoCleanMaxAgeDays;
            if (maxAgeDays > 0) {
                long cutoffMs = now - (maxAgeDays * 24L * 60L * 60L * 1000L);
                for (AuraVaultManager.AccountRecord rec : accounts) {
                    totalFreed += deleteFilesOlderThan(getAccountCacheDir(ctx, rec), cutoffMs);
                }
            }

            // Stage 2: Per-account cache cap
            int perCapMb = AuraConfig.perAccountCacheLimitMb;
            if (perCapMb > 0) {
                long capBytes = perCapMb * 1024L * 1024L;
                long targetBytes = (long) (capBytes * 0.80);
                for (AuraVaultManager.AccountRecord rec : accounts) {
                    File cacheDir = getAccountCacheDir(ctx, rec);
                    long sz = getDirectorySize(cacheDir);
                    if (sz > capBytes) {
                        totalFreed += trimDirectoryToTarget(cacheDir, sz, targetBytes);
                    }
                }
            }

            // Stage 3: Global storage guard (oldest sleeping accounts trimmed first)
            int globalCapMb = AuraConfig.globalCacheLimitMb;
            if (globalCapMb > 0) {
                long globalCapBytes = globalCapMb * 1024L * 1024L;
                long globalTargetBytes = (long) (globalCapBytes * 0.80);
                long currentTotal = 0L;
                for (AuraVaultManager.AccountRecord rec : accounts) {
                    currentTotal += getAccountCacheBytes(ctx, rec);
                }
                if (currentTotal > globalCapBytes) {
                    List<AuraVaultManager.AccountRecord> ordered = new ArrayList<>(accounts);
                    Collections.sort(ordered, (a, b) -> {
                        // Sleeping accounts first, then least-recently-used first
                        boolean aSleep = a.activeSlot < 0;
                        boolean bSleep = b.activeSlot < 0;
                        if (aSleep != bSleep) return aSleep ? -1 : 1;
                        return Long.compare(a.lastUsedMs, b.lastUsedMs);
                    });
                    for (AuraVaultManager.AccountRecord rec : ordered) {
                        if (currentTotal <= globalTargetBytes) break;
                        File accCache = getAccountCacheDir(ctx, rec);
                        long freed;
                        if (rec.activeSlot >= 0) {
                            long sz = getDirectorySize(accCache);
                            long needFree = Math.max(0L, currentTotal - globalTargetBytes);
                            long target = Math.max(0L, sz - needFree);
                            freed = sz > target ? trimDirectoryToTarget(accCache, sz, target) : 0L;
                        } else {
                            freed = cleanDirectoryContents(accCache);
                        }
                        totalFreed += freed;
                        currentTotal -= freed;
                    }
                }
            }

            // Stage 4: Disposable Mini App WebView HTTP/GPU cache (never touches AI workspace!)
            if (AuraConfig.autoCleanWebView) {
                totalFreed += cleanWebViewCacheDirs(ctx);
            }

            // Stage 5: Optional sleeping account chat DB trim (keeps tgnet* + userconfing.xml 100% logged in!)
            if (AuraConfig.trimSleepingDb) {
                totalFreed += trimSleepingChatDatabases(ctx);
            }

            AuraConfig.recordAutoCleanup(ctx, totalFreed);
            return totalFreed;
        } catch (Throwable e) {
            FileLog.e(e);
            return 0L;
        }
    }

    private static long deleteFilesOlderThan(File dir, long cutoffMs) {
        return deleteFilesOlderThan(dir, cutoffMs, 0);
    }

    private static long deleteFilesOlderThan(File dir, long cutoffMs, int depth) {
        if (dir == null || !dir.exists() || depth > MAX_WALK_DEPTH || isProtectedPath(dir)) return 0L;
        long freed = 0L;
        File[] children = dir.listFiles();
        if (children != null) {
            for (File c : children) {
                if (".nomedia".equals(c.getName()) || isProtectedPath(c)) continue;
                if (c.isDirectory()) {
                    freed += deleteFilesOlderThan(c, cutoffMs, depth + 1);
                } else if (c.lastModified() > 0 && c.lastModified() < cutoffMs) {
                    long len = c.length();
                    if (c.delete()) {
                        freed += len;
                    }
                }
            }
        }
        return freed;
    }

    private static long trimDirectoryToTarget(File dir, long currentBytes, long targetBytes) {
        if (dir == null || !dir.exists() || isProtectedPath(dir)) return 0L;
        List<File> files = new ArrayList<>();
        collectFiles(dir, files);
        Collections.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        long freed = 0L;
        for (File f : files) {
            if (currentBytes - freed <= targetBytes) break;
            if (".nomedia".equals(f.getName()) || isProtectedPath(f)) continue;
            long len = f.length();
            if (f.delete()) {
                freed += len;
            }
        }
        return freed;
    }

    private static void collectFiles(File dir, List<File> out) {
        collectFiles(dir, out, 0);
    }

    private static void collectFiles(File dir, List<File> out, int depth) {
        if (dir == null || !dir.exists() || depth > MAX_WALK_DEPTH || isProtectedPath(dir)) return;
        File[] children = dir.listFiles();
        if (children != null) {
            for (File c : children) {
                if (isProtectedPath(c)) continue;
                if (c.isDirectory()) {
                    collectFiles(c, out, depth + 1);
                } else {
                    out.add(c);
                }
            }
        }
    }

    public static String formatBytes(long bytes) {
        if (bytes < 1024L) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb);
        return String.format(Locale.US, "%.2f GB", mb / 1024.0);
    }

    public static String formatDeviceFreeStorage(Context ctx) {
        if (ctx == null) return "--";
        try {
            StatFs sf = new StatFs(ctx.getFilesDir().getAbsolutePath());
            long avail = sf.getAvailableBlocksLong() * sf.getBlockSizeLong();
            return formatBytes(avail);
        } catch (Throwable ignore) {
            return "--";
        }
    }

    public static String formatDeviceRam(Context ctx) {
        if (ctx == null) return "--";
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return "--";
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            long freeMb = mi.availMem / (1024L * 1024L);
            long totalMb = mi.totalMem / (1024L * 1024L);
            return freeMb + " / " + totalMb + " MB";
        } catch (Throwable ignore) {
            return "--";
        }
    }
}
