package org.auragram;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.text.TextUtils;
import android.util.LruCache;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.SQLite.SQLiteDatabase;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.MessagesStorage;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.TLRPC;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * AuraGram Active-Slot Sandbox Vault.
 * Supports 100+ accounts on low-RAM devices by keeping only 1-2 active slots in memory
 * while storing all remaining accounts frozen in isolated disk sandboxes (0 MB RAM).
 */
public final class AuraVaultManager {

    private static final String VAULT_DIR_NAME = "auragram_vault";
    private static final String PROFILES_DIR_NAME = "profiles";
    private static final String INDEX_FILE_NAME = "vault_index.json";
    private static final String PENDING_SWAP_FILE_NAME = "pending_swap.json";
    private static final String BOOT_STATE_FILE_NAME = "boot_state.json";

    public static final String ACTION_ACTIVATE = "activate";
    public static final String ACTION_ADD_NEW = "add_new";
    public static final String ACTION_SLEEP_SLOT = "sleep_slot";

    public static final String DEFAULT_GROUP = "General";

    private static final String PREFS_VAULT = "auragram_vault_prefs";
    private static final String KEY_LOCK_SLOT_ONE = "lock_slot_one";
    private static final String KEY_DAILY_RESET_UTC = "daily_reset_utc";
    private static volatile boolean monitorScheduledOnce = false;
    private static volatile List<AccountRecord> cachedAccounts = null;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static final LruCache<String, Bitmap> AVATAR_CACHE = new LruCache<String, Bitmap>(2 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value != null ? value.getByteCount() : 0;
        }
    };

    public static class AccountRecord {
        public String id;
        public String label;
        public String group;
        public String note;
        public String displayName;
        public String username;
        public String phone;
        public long userId;
        public int activeSlot; // 0, 1, or -1 (sleeping)
        public boolean pinned;
        public int colorIndex;
        public long lastUsedMs;
        public long createdMs;
        public long cloudSyncedMs;
        public int switchCount;
        public int sortOrder;
        public int lastUnreadCount;
        public long lastUnreadMs;
        public String dailyDoneKey;
        public String lastHealthNote;

        public AccountRecord() {
        }

        public AccountRecord(AccountRecord src) {
            if (src == null) return;
            this.id = src.id;
            this.label = src.label;
            this.group = src.group;
            this.note = src.note;
            this.displayName = src.displayName;
            this.username = src.username;
            this.phone = src.phone;
            this.userId = src.userId;
            this.activeSlot = src.activeSlot;
            this.pinned = src.pinned;
            this.colorIndex = src.colorIndex;
            this.lastUsedMs = src.lastUsedMs;
            this.createdMs = src.createdMs;
            this.cloudSyncedMs = src.cloudSyncedMs;
            this.switchCount = src.switchCount;
            this.sortOrder = src.sortOrder;
            this.lastUnreadCount = src.lastUnreadCount;
            this.lastUnreadMs = src.lastUnreadMs;
            this.dailyDoneKey = src.dailyDoneKey;
            this.lastHealthNote = src.lastHealthNote;
        }

        public String getEffectiveTitle() {
            if (!TextUtils.isEmpty(label)) {
                return label;
            }
            if (!TextUtils.isEmpty(displayName)) {
                return displayName;
            }
            if (!TextUtils.isEmpty(phone)) {
                return phone;
            }
            return "Account " + (id != null && id.length() > 4 ? id.substring(id.length() - 4) : "");
        }

        public String getEffectiveSubtitle() {
            StringBuilder sb = new StringBuilder();
            if (!TextUtils.isEmpty(label) && !TextUtils.isEmpty(displayName) && !label.equals(displayName)) {
                sb.append(displayName);
            }
            if (!TextUtils.isEmpty(username)) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append("@").append(username);
            }
            if (!TextUtils.isEmpty(phone)) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(phone.startsWith("+") ? phone : "+" + phone);
            }
            if (sb.length() == 0) {
                sb.append("ID ").append(userId > 0 ? userId : "Pending Login");
            }
            return sb.toString();
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("id", id);
                o.put("label", label != null ? label : "");
                o.put("group", !TextUtils.isEmpty(group) ? group : DEFAULT_GROUP);
                o.put("note", note != null ? note : "");
                o.put("displayName", displayName != null ? displayName : "");
                o.put("username", username != null ? username : "");
                o.put("phone", phone != null ? phone : "");
                o.put("userId", userId);
                o.put("activeSlot", activeSlot);
                o.put("pinned", pinned);
                o.put("colorIndex", colorIndex);
                o.put("lastUsedMs", lastUsedMs);
                o.put("createdMs", createdMs);
                o.put("cloudSyncedMs", cloudSyncedMs);
                o.put("switchCount", switchCount);
                o.put("sortOrder", sortOrder);
                o.put("lastUnreadCount", lastUnreadCount);
                o.put("lastUnreadMs", lastUnreadMs);
                o.put("dailyDoneKey", dailyDoneKey != null ? dailyDoneKey : "");
                o.put("lastHealthNote", lastHealthNote != null ? lastHealthNote : "");
            } catch (Exception ignore) {
            }
            return o;
        }

        private static String optJsonStr(JSONObject o, String key, String def) {
            if (o == null || !o.has(key) || o.isNull(key)) return def;
            return o.optString(key, def);
        }

        public static AccountRecord fromJson(JSONObject o) {
            AccountRecord r = new AccountRecord();
            r.id = optJsonStr(o, "id", "");
            r.label = optJsonStr(o, "label", "");
            r.group = optJsonStr(o, "group", DEFAULT_GROUP);
            r.note = optJsonStr(o, "note", "");
            r.displayName = optJsonStr(o, "displayName", "");
            r.username = optJsonStr(o, "username", "");
            r.phone = optJsonStr(o, "phone", "");
            r.userId = o.optLong("userId", 0L);
            r.activeSlot = o.optInt("activeSlot", -1);
            r.pinned = o.optBoolean("pinned", false);
            r.colorIndex = o.optInt("colorIndex", 0);
            r.lastUsedMs = o.optLong("lastUsedMs", 0L);
            r.createdMs = o.optLong("createdMs", System.currentTimeMillis());
            r.cloudSyncedMs = o.optLong("cloudSyncedMs", 0L);
            r.switchCount = o.optInt("switchCount", 0);
            r.sortOrder = o.optInt("sortOrder", 0);
            r.lastUnreadCount = o.optInt("lastUnreadCount", 0);
            r.lastUnreadMs = o.optLong("lastUnreadMs", 0L);
            r.dailyDoneKey = optJsonStr(o, "dailyDoneKey", "");
            r.lastHealthNote = optJsonStr(o, "lastHealthNote", "");
            return r;
        }
    }

    private AuraVaultManager() {
    }

    public static File getVaultRoot(Context ctx) {
        File dataDir = ctx.getFilesDir().getParentFile();
        File root = new File(dataDir, VAULT_DIR_NAME);
        if (!root.exists()) {
            root.mkdirs();
        }
        return root;
    }

    public static File getProfilesDir(Context ctx) {
        File dir = new File(getVaultRoot(ctx), PROFILES_DIR_NAME);
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    public static File getProfileDir(Context ctx, String vaultId) {
        File dir = getProfileDirExisting(ctx, vaultId);
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    public static File getProfileDirExisting(Context ctx, String vaultId) {
        File dataDir = ctx.getFilesDir().getParentFile();
        File vault = new File(dataDir, VAULT_DIR_NAME);
        File profiles = new File(vault, PROFILES_DIR_NAME);
        return new File(profiles, vaultId);
    }

    private static List<AccountRecord> cloneAccounts(List<AccountRecord> src) {
        List<AccountRecord> out = new ArrayList<>(src != null ? src.size() : 0);
        if (src != null) {
            for (AccountRecord r : src) {
                if (r != null) out.add(new AccountRecord(r));
            }
        }
        return out;
    }

    private static List<AccountRecord> parseAccountsFile(File file) {
        if (file == null || !file.exists() || file.length() <= 0) {
            return null;
        }
        try {
            String raw = readTextFile(file);
            if (TextUtils.isEmpty(raw)) {
                return null;
            }
            JSONObject root = new JSONObject(raw);
            JSONArray arr = root.optJSONArray("accounts");
            if (arr == null) {
                return null;
            }
            List<AccountRecord> result = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item != null) {
                    AccountRecord rec = AccountRecord.fromJson(item);
                    if (!TextUtils.isEmpty(rec.id)) {
                        result.add(rec);
                    }
                }
            }
            return result;
        } catch (Exception e) {
            FileLog.e(e);
            return null;
        }
    }

    public static synchronized List<AccountRecord> loadAccounts(Context ctx) {
        if (cachedAccounts != null) {
            return cloneAccounts(cachedAccounts);
        }
        File root = getVaultRoot(ctx);
        File indexFile = new File(root, INDEX_FILE_NAME);
        List<AccountRecord> parsed = parseAccountsFile(indexFile);
        if (parsed != null) {
            cachedAccounts = cloneAccounts(parsed);
            return parsed;
        }
        File bakFile = new File(root, INDEX_FILE_NAME + ".bak");
        List<AccountRecord> recovered = parseAccountsFile(bakFile);
        List<AccountRecord> result = recovered != null ? recovered : new ArrayList<>();
        cachedAccounts = cloneAccounts(result);
        return result;
    }

    public static synchronized void saveAccounts(Context ctx, List<AccountRecord> accounts) {
        try {
            cachedAccounts = cloneAccounts(accounts);
            JSONObject root = new JSONObject();
            root.put("version", 1);
            JSONArray arr = new JSONArray();
            for (AccountRecord r : accounts) {
                arr.put(r.toJson());
            }
            root.put("accounts", arr);
            File vRoot = getVaultRoot(ctx);
            File indexFile = new File(vRoot, INDEX_FILE_NAME);
            File bakFile = new File(vRoot, INDEX_FILE_NAME + ".bak");
            File tmp = new File(vRoot, INDEX_FILE_NAME + ".tmp");
            writeTextFile(tmp, root.toString(2));
            if (indexFile.exists() && indexFile.length() > 0) {
                try {
                    copyRecursive(indexFile, bakFile);
                } catch (Throwable ignore) {
                }
            }
            if (!tmp.renameTo(indexFile)) {
                if (copyRecursive(tmp, indexFile)) {
                    tmp.delete();
                }
            }
        } catch (Exception e) {
            FileLog.e(e);
        }
    }

    /**
     * Synchronizes currently live Telegram active slots (0..maxActiveSlots-1) into vault_index.json.
     * Samples live unread counts and avatar thumbs outside the class lock to prevent ABBA UI stalls.
     */
    public static void syncActiveSlotsFromLive(Context ctx) {
        if (ctx == null) return;
        AuraConfig.ensureLoaded();

        int maxSlots = Math.min(2, UserConfig.MAX_ACCOUNT_COUNT);
        int[] sampledUnread = new int[maxSlots];
        for (int i = 0; i < maxSlots; i++) sampledUnread[i] = -1;
        for (int slot = 0; slot < maxSlots; slot++) {
            try {
                UserConfig uc = UserConfig.getInstance(slot);
                if (uc != null && uc.isClientActivated()) {
                    sampledUnread[slot] = getActiveSlotUnreadCount(slot);
                }
            } catch (Throwable ignore) {
            }
        }

        List<String[]> avatarCaptures = new ArrayList<>();
        synchronized (AuraVaultManager.class) {
            List<AccountRecord> accounts = loadAccounts(ctx);
            boolean changed = false;

            Set<Integer> liveActiveSlots = new HashSet<>();
            for (int slot = 0; slot < maxSlots; slot++) {
                try {
                    UserConfig uc = UserConfig.getInstance(slot);
                    if (uc != null && uc.isClientActivated()) {
                        liveActiveSlots.add(slot);
                        TLRPC.User user = uc.getCurrentUser();
                        long uid = uc.getClientUserId();
                        String displayName = buildDisplayName(user);
                        String username = user != null && user.username != null ? user.username : "";
                        String phone = user != null && user.phone != null ? user.phone : "";

                        AccountRecord existing = findByUserIdOrSlot(accounts, uid, slot);
                        if (existing == null) {
                            existing = new AccountRecord();
                            existing.id = generateVaultId(accounts.size());
                            existing.group = DEFAULT_GROUP;
                            existing.colorIndex = Math.abs((int) (uid % 8));
                            existing.createdMs = System.currentTimeMillis();
                            applyPendingNewMetaIfAny(ctx, slot, existing);
                            accounts.add(existing);
                            changed = true;
                        }

                        // Ensure no other record claims this active slot
                        for (AccountRecord other : accounts) {
                            if (other != existing && other.activeSlot == slot) {
                                other.activeSlot = -1;
                                changed = true;
                            }
                        }

                        if (existing.activeSlot != slot) {
                            existing.activeSlot = slot;
                            changed = true;
                        }
                        if (uid > 0 && existing.userId != uid) {
                            existing.userId = uid;
                            changed = true;
                        }
                        if (!TextUtils.isEmpty(displayName) && !displayName.equals(existing.displayName)) {
                            existing.displayName = displayName;
                            changed = true;
                        }
                        if (!username.equals(existing.username)) {
                            existing.username = username;
                            changed = true;
                        }
                        if (!TextUtils.isEmpty(phone) && !phone.equals(existing.phone)) {
                            existing.phone = phone;
                            changed = true;
                        }
                        long now = System.currentTimeMillis();
                        if (slot == UserConfig.selectedAccount && (now - existing.lastUsedMs > 60_000L || existing.lastUsedMs <= 0)) {
                            existing.lastUsedMs = now;
                            changed = true;
                        }
                        int liveUnread = sampledUnread[slot];
                        if (liveUnread >= 0 && (existing.lastUnreadCount != liveUnread || existing.lastUnreadMs <= 0)) {
                            existing.lastUnreadCount = liveUnread;
                            existing.lastUnreadMs = now;
                            changed = true;
                        }
                        if (!"OK".equals(existing.lastHealthNote)) {
                            existing.lastHealthNote = "OK";
                            changed = true;
                        }
                        avatarCaptures.add(new String[]{String.valueOf(slot), existing.id});
                    }
                } catch (Throwable ignore) {
                }
            }

            // Clear activeSlot for records whose slot is no longer activated
            boolean hasPendingSwap = new File(getVaultRoot(ctx), PENDING_SWAP_FILE_NAME).exists();
            for (AccountRecord rec : accounts) {
                if (rec.activeSlot >= 0 && !liveActiveSlots.contains(rec.activeSlot)) {
                    int prevSlot = rec.activeSlot;
                    File pDir = getProfileDirExisting(ctx, rec.id);
                    File pFiles = new File(pDir, "files");
                    File pPrefs = new File(pDir, "prefs");
                    rec.activeSlot = -1;
                    // Since restoreVaultToSlot copies (not moves) auth files, an active slot becoming empty
                    // with no pending swap means the user logged out inside Telegram: clear stale copies.
                    if (!hasPendingSwap && !slotHasLiveData(ctx, prevSlot)) {
                        deleteRecursive(pFiles);
                        deleteRecursive(pPrefs);
                        rec.lastHealthNote = "Logged out";
                        changed = true;
                    } else if (pFiles.exists() && pFiles.list() != null && pFiles.list().length > 0) {
                        changed = true;
                    } else {
                        if ("OK".equals(rec.lastHealthNote)) {
                            rec.lastHealthNote = "Logged out";
                        }
                        changed = true;
                    }
                }
            }

            if (changed) {
                saveAccounts(ctx, accounts);
            }
        }

        for (String[] cap : avatarCaptures) {
            try {
                captureActiveAvatarThumb(ctx, Integer.parseInt(cap[0]), cap[1]);
            } catch (Throwable ignore) {
            }
        }
        if (!monitorScheduledOnce) {
            monitorScheduledOnce = true;
            try {
                AuraVaultMonitor.schedulePeriodicScan(ctx);
            } catch (Throwable ignore) {
            }
        }
    }

    private static AccountRecord findByUserId(List<AccountRecord> accounts, long uid) {
        if (uid > 0) {
            for (AccountRecord r : accounts) {
                if (r.userId == uid) {
                    return r;
                }
            }
        }
        return null;
    }

    public static void ensureUserConfigsLoaded() {
        try {
            Context app = ApplicationLoader.applicationContext;
            if (app != null) AuraConfig.load(app);
            int max = Math.min(2, UserConfig.MAX_ACCOUNT_COUNT);
            for (int slot = 0; slot < max; slot++) {
                try {
                    UserConfig uc = UserConfig.getInstance(slot);
                    if (uc != null) uc.loadConfig();
                } catch (Throwable ignore) {
                }
            }
        } catch (Throwable ignore) {
        }
    }

    public static AccountRecord findByUserIdOrSlot(List<AccountRecord> accounts, long uid, int slot) {
        AccountRecord byUid = findByUserId(accounts, uid);
        if (byUid != null) {
            return byUid;
        }
        if (slot >= 0) {
            for (AccountRecord r : accounts) {
                if (r.activeSlot == slot && (r.userId == 0 || uid == 0 || r.userId == uid)) {
                    return r;
                }
            }
        }
        return null;
    }

    private static String buildDisplayName(TLRPC.User user) {
        if (user == null) return "";
        String first = user.first_name != null ? user.first_name.trim() : "";
        String last = user.last_name != null ? user.last_name.trim() : "";
        if (!TextUtils.isEmpty(first) && !TextUtils.isEmpty(last)) {
            return first + " " + last;
        }
        return !TextUtils.isEmpty(first) ? first : last;
    }

    private static String generateVaultId(int hint) {
        return "acc_" + System.currentTimeMillis() + "_" + (hint + 1);
    }

    public static List<String> getAvailableGroups(Context ctx) {
        List<AccountRecord> accounts = loadAccounts(ctx);
        Set<String> set = new HashSet<>();
        set.add("General");
        set.add("Main");
        set.add("Work");
        set.add("Personal");
        for (AccountRecord r : accounts) {
            if (!TextUtils.isEmpty(r.group)) {
                set.add(r.group);
            }
        }
        List<String> list = new ArrayList<>(set);
        Collections.sort(list);
        return list;
    }

    public static synchronized void updateAccountMetadata(Context ctx, String vaultId, String label, String group, boolean pinned) {
        updateAccountMetadata(ctx, vaultId, label, group, null, pinned);
    }

    public static synchronized void updateAccountMetadata(Context ctx, String vaultId, String label, String group, String note, boolean pinned) {
        updateAccountMetadata(ctx, vaultId, label, group, note, pinned, -1);
    }

    public static synchronized void updateAccountMetadata(Context ctx, String vaultId, String label, String group, String note, boolean pinned, int colorIndex) {
        List<AccountRecord> accounts = loadAccounts(ctx);
        for (AccountRecord r : accounts) {
            if (vaultId.equals(r.id)) {
                r.label = label != null ? label.trim() : "";
                r.group = !TextUtils.isEmpty(group) ? group.trim() : DEFAULT_GROUP;
                if (note != null) {
                    r.note = note.trim();
                }
                r.pinned = pinned;
                if (colorIndex >= 0) {
                    r.colorIndex = colorIndex % 8;
                }
                break;
            }
        }
        saveAccounts(ctx, accounts);
    }

    public static synchronized int batchMoveGroup(Context ctx, Set<String> vaultIds, String newGroup) {
        if (ctx == null || vaultIds == null || vaultIds.isEmpty()) return 0;
        String grp = !TextUtils.isEmpty(newGroup) ? newGroup.trim() : DEFAULT_GROUP;
        List<AccountRecord> accounts = loadAccounts(ctx);
        int updated = 0;
        for (AccountRecord r : accounts) {
            if (vaultIds.contains(r.id)) {
                r.group = grp;
                updated++;
            }
        }
        if (updated > 0) saveAccounts(ctx, accounts);
        return updated;
    }

    public static synchronized int batchDeleteSleeping(Context ctx, Set<String> vaultIds) {
        if (ctx == null || vaultIds == null || vaultIds.isEmpty()) return 0;
        List<AccountRecord> accounts = loadAccounts(ctx);
        int deleted = 0;
        for (int i = accounts.size() - 1; i >= 0; i--) {
            AccountRecord r = accounts.get(i);
            if (vaultIds.contains(r.id) && r.activeSlot < 0) {
                accounts.remove(i);
                AVATAR_CACHE.remove(r.id);
                deleteRecursive(getProfileDirExisting(ctx, r.id));
                deleteRecursive(AuraCacheManager.getVaultCacheRootExisting(ctx, r.id));
                deleted++;
            }
        }
        if (deleted > 0) saveAccounts(ctx, accounts);
        return deleted;
    }

    public static int getActiveSlotUnreadCount(int slot) {
        try {
            if (slot < 0 || slot >= UserConfig.MAX_ACCOUNT_COUNT) return -1;
            UserConfig uc = UserConfig.getInstance(slot);
            if (uc == null || !uc.isClientActivated()) return 0;
            MessagesController mc = MessagesController.getInstance(slot);
            if (mc == null) return -1;
            final int[] out = new int[]{-1};
            Runnable readTask = () -> {
                try {
                    ArrayList<TLRPC.Dialog> dialogs = mc.getDialogs(0);
                    if (dialogs == null || (!mc.dialogsLoaded && dialogs.isEmpty())) {
                        out[0] = -1;
                        return;
                    }
                    int unreadDialogs = 0;
                    for (int i = 0; i < dialogs.size(); i++) {
                        TLRPC.Dialog d = dialogs.get(i);
                        if (d != null && (mc.getDialogUnreadCount(d) > 0 || d.unread_mark)) {
                            unreadDialogs++;
                        }
                    }
                    out[0] = unreadDialogs;
                } catch (Throwable ignore) {
                    out[0] = -1;
                }
            };
            if (Looper.myLooper() == Looper.getMainLooper()) {
                readTask.run();
            } else {
                CountDownLatch latch = new CountDownLatch(1);
                MAIN.post(() -> {
                    try {
                        readTask.run();
                    } finally {
                        latch.countDown();
                    }
                });
                try {
                    latch.await(400, TimeUnit.MILLISECONDS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
            }
            return out[0];
        } catch (Throwable ignore) {
            return -1;
        }
    }

    public static String getInitials(AccountRecord rec) {
        String title = rec != null ? rec.getEffectiveTitle() : "";
        if (TextUtils.isEmpty(title)) return "A";
        String[] parts = title.trim().split("\\s+");
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p.isEmpty()) continue;
            int cp = p.codePointAt(0);
            if (Character.isLetterOrDigit(cp)) {
                sb.appendCodePoint(Character.toUpperCase(cp));
                if (sb.length() >= 2) break;
            }
        }
        if (sb.length() == 0) {
            sb.appendCodePoint(Character.toUpperCase(title.trim().codePointAt(0)));
        }
        return sb.toString();
    }

    private static SharedPreferences vaultPrefs(Context ctx) {
        Context app = ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
        return app != null ? app.getSharedPreferences(PREFS_VAULT, Context.MODE_PRIVATE) : null;
    }

    public static boolean isSlotOneLocked(Context ctx) {
        SharedPreferences p = vaultPrefs(ctx);
        return p != null && p.getBoolean(KEY_LOCK_SLOT_ONE, false);
    }

    public static void setSlotOneLocked(Context ctx, boolean locked) {
        SharedPreferences p = vaultPrefs(ctx);
        if (p != null) p.edit().putBoolean(KEY_LOCK_SLOT_ONE, locked).apply();
    }

    public static boolean isDailyResetUtc(Context ctx) {
        SharedPreferences p = vaultPrefs(ctx);
        return p != null && p.getBoolean(KEY_DAILY_RESET_UTC, false);
    }

    public static void setDailyResetUtc(Context ctx, boolean utc) {
        SharedPreferences p = vaultPrefs(ctx);
        if (p != null) p.edit().putBoolean(KEY_DAILY_RESET_UTC, utc).apply();
    }

    public static String getCurrentDayKey(Context ctx) {
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        if (isDailyResetUtc(ctx)) {
            sdf.setTimeZone(TimeZone.getTimeZone("UTC"));
        }
        return sdf.format(new Date());
    }

    public static boolean isDoneToday(Context ctx, AccountRecord rec) {
        if (rec == null || TextUtils.isEmpty(rec.dailyDoneKey)) return false;
        return getCurrentDayKey(ctx).equals(rec.dailyDoneKey);
    }

    public static synchronized void setDoneToday(Context ctx, String vaultId, boolean done) {
        if (ctx == null || TextUtils.isEmpty(vaultId)) return;
        String key = done ? getCurrentDayKey(ctx) : "";
        List<AccountRecord> accounts = loadAccounts(ctx);
        for (AccountRecord r : accounts) {
            if (vaultId.equals(r.id)) {
                r.dailyDoneKey = key;
                break;
            }
        }
        saveAccounts(ctx, accounts);
    }

    public static synchronized int batchSetDoneToday(Context ctx, Set<String> vaultIds, boolean done) {
        if (ctx == null || vaultIds == null || vaultIds.isEmpty()) return 0;
        String key = done ? getCurrentDayKey(ctx) : "";
        List<AccountRecord> accounts = loadAccounts(ctx);
        int updated = 0;
        for (AccountRecord r : accounts) {
            if (vaultIds.contains(r.id)) {
                r.dailyDoneKey = key;
                updated++;
            }
        }
        if (updated > 0) saveAccounts(ctx, accounts);
        return updated;
    }

    public static synchronized int batchSetPinned(Context ctx, Set<String> vaultIds, boolean pinned) {
        if (ctx == null || vaultIds == null || vaultIds.isEmpty()) return 0;
        List<AccountRecord> accounts = loadAccounts(ctx);
        int updated = 0;
        for (AccountRecord r : accounts) {
            if (vaultIds.contains(r.id)) {
                r.pinned = pinned;
                updated++;
            }
        }
        if (updated > 0) saveAccounts(ctx, accounts);
        return updated;
    }

    public static synchronized int batchSetNote(Context ctx, Set<String> vaultIds, String note) {
        if (ctx == null || vaultIds == null || vaultIds.isEmpty()) return 0;
        String cleanNote = note != null ? note.trim() : "";
        List<AccountRecord> accounts = loadAccounts(ctx);
        int updated = 0;
        for (AccountRecord r : accounts) {
            if (vaultIds.contains(r.id)) {
                r.note = cleanNote;
                updated++;
            }
        }
        if (updated > 0) saveAccounts(ctx, accounts);
        return updated;
    }

    private static boolean isBuiltInFilterTab(String g) {
        return TextUtils.isEmpty(g)
                || "All".equalsIgnoreCase(g)
                || "Active".equalsIgnoreCase(g)
                || "Pinned".equalsIgnoreCase(g)
                || "Attention".equalsIgnoreCase(g)
                || "Undone".equalsIgnoreCase(g)
                || "Unsynced".equalsIgnoreCase(g);
    }

    public static AccountRecord pickNextUndoneAccount(Context ctx, String groupFilter) {
        String dayKey = getCurrentDayKey(ctx);
        List<AccountRecord> accounts = loadAccounts(ctx);
        boolean filterByGroup = !isBuiltInFilterTab(groupFilter);
        AccountRecord candidate = null;
        for (AccountRecord r : accounts) {
            if (filterByGroup && !groupFilter.equalsIgnoreCase(r.group)) {
                continue;
            }
            if (dayKey.equals(r.dailyDoneKey)) continue;
            if (r.activeSlot == UserConfig.selectedAccount) continue;
            if (candidate == null) {
                candidate = r;
            } else if (r.pinned && !candidate.pinned) {
                candidate = r;
            }
        }
        if (candidate == null) {
            for (AccountRecord r : accounts) {
                if (filterByGroup && !groupFilter.equalsIgnoreCase(r.group)) {
                    continue;
                }
                if (!dayKey.equals(r.dailyDoneKey)) return r;
            }
        }
        return candidate;
    }

    public static synchronized void moveAccountOrder(Context ctx, String vaultId, boolean moveUp) {
        if (ctx == null || TextUtils.isEmpty(vaultId)) return;
        List<AccountRecord> accounts = loadAccounts(ctx);
        int maxOrder = 0;
        for (AccountRecord r : accounts) {
            if (r.sortOrder > maxOrder) maxOrder = r.sortOrder;
        }
        for (AccountRecord r : accounts) {
            if (r.sortOrder <= 0) {
                r.sortOrder = ++maxOrder;
            }
        }
        Collections.sort(accounts, (a, b) -> Integer.compare(a.sortOrder, b.sortOrder));
        int idx = -1;
        for (int i = 0; i < accounts.size(); i++) {
            if (vaultId.equals(accounts.get(i).id)) {
                idx = i;
                break;
            }
        }
        if (idx < 0) return;
        int swapIdx = moveUp ? idx - 1 : idx + 1;
        if (swapIdx < 0 || swapIdx >= accounts.size()) return;
        AccountRecord tmp = accounts.get(idx);
        accounts.set(idx, accounts.get(swapIdx));
        accounts.set(swapIdx, tmp);
        for (int i = 0; i < accounts.size(); i++) {
            accounts.get(i).sortOrder = i + 1;
        }
        saveAccounts(ctx, accounts);
    }

    public static Set<String> findDuplicateOrGhostIds(Context ctx) {
        return findDuplicateOrGhostIds(ctx, null);
    }

    public static Set<String> findDuplicateOrGhostIds(Context ctx, List<AccountRecord> preloaded) {
        Set<String> flagged = new HashSet<>();
        if (ctx == null) return flagged;
        List<AccountRecord> accounts = preloaded != null ? preloaded : loadAccounts(ctx);
        Map<Long, List<AccountRecord>> byUid = new HashMap<>();
        Map<String, List<AccountRecord>> byPhone = new HashMap<>();
        for (AccountRecord r : accounts) {
            if (r.userId > 0) {
                List<AccountRecord> list = byUid.get(r.userId);
                if (list == null) {
                    list = new ArrayList<>();
                    byUid.put(r.userId, list);
                }
                list.add(r);
            } else if (r.activeSlot < 0) {
                File fDir = new File(getProfileDirExisting(ctx, r.id), "files");
                String[] fl = fDir.list();
                if (fl == null || fl.length == 0) {
                    flagged.add(r.id);
                }
            }
            if (!TextUtils.isEmpty(r.phone)) {
                String cleanPhone = r.phone.replaceAll("[^0-9]", "");
                if (!cleanPhone.isEmpty()) {
                    List<AccountRecord> list = byPhone.get(cleanPhone);
                    if (list == null) {
                        list = new ArrayList<>();
                        byPhone.put(cleanPhone, list);
                    }
                    list.add(r);
                }
            }
        }
        for (List<AccountRecord> dupList : byUid.values()) {
            if (dupList.size() > 1) {
                AccountRecord keeper = pickBestDuplicateToKeep(ctx, dupList);
                for (AccountRecord r : dupList) {
                    if (r != keeper && r.activeSlot < 0) flagged.add(r.id);
                }
            }
        }
        for (List<AccountRecord> dupList : byPhone.values()) {
            if (dupList.size() > 1) {
                AccountRecord keeper = pickBestDuplicateToKeep(ctx, dupList);
                for (AccountRecord r : dupList) {
                    if (r == keeper || r.activeSlot >= 0) continue;
                    // Never treat two accounts with distinct positive Telegram userIds as duplicates
                    if (r.userId > 0 && keeper.userId > 0 && r.userId != keeper.userId) continue;
                    flagged.add(r.id);
                }
            }
        }
        return flagged;
    }

    private static AccountRecord pickBestDuplicateToKeep(Context ctx, List<AccountRecord> dupList) {
        AccountRecord best = dupList.get(0);
        for (int i = 1; i < dupList.size(); i++) {
            AccountRecord cand = dupList.get(i);
            if (isBetterDuplicateCandidate(ctx, cand, best)) {
                best = cand;
            }
        }
        return best;
    }

    private static boolean isBetterDuplicateCandidate(Context ctx, AccountRecord cand, AccountRecord cur) {
        boolean candActive = cand.activeSlot >= 0;
        boolean curActive = cur.activeSlot >= 0;
        if (candActive != curActive) return candActive;

        File cf = new File(getProfileDirExisting(ctx, cand.id), "files");
        String[] cfl = cf.list();
        boolean candHasFiles = candActive || (cfl != null && cfl.length > 0);
        File kf = new File(getProfileDirExisting(ctx, cur.id), "files");
        String[] kfl = kf.list();
        boolean curHasFiles = curActive || (kfl != null && kfl.length > 0);
        if (candHasFiles != curHasFiles) return candHasFiles;

        if (cand.lastUsedMs != cur.lastUsedMs) return cand.lastUsedMs > cur.lastUsedMs;
        if (cand.switchCount != cur.switchCount) return cand.switchCount > cur.switchCount;
        return false;
    }

    public static synchronized int cleanGhostAccounts(Context ctx) {
        if (ctx == null) return 0;
        Set<String> ghosts = findDuplicateOrGhostIds(ctx);
        if (ghosts.isEmpty()) return 0;
        List<AccountRecord> accounts = loadAccounts(ctx);
        int removed = 0;
        for (int i = accounts.size() - 1; i >= 0; i--) {
            AccountRecord r = accounts.get(i);
            if (ghosts.contains(r.id) && r.activeSlot < 0) {
                accounts.remove(i);
                AVATAR_CACHE.remove(r.id);
                deleteRecursive(getProfileDirExisting(ctx, r.id));
                deleteRecursive(AuraCacheManager.getVaultCacheRootExisting(ctx, r.id));
                removed++;
            }
        }
        if (removed > 0) saveAccounts(ctx, accounts);
        return removed;
    }

    public static File getAvatarThumbFile(Context ctx, String vaultId) {
        return new File(getProfileDirExisting(ctx, vaultId), "avatar.jpg");
    }

    public static void captureActiveAvatarThumb(Context ctx, int slot, String vaultId) {
        if (ctx == null || TextUtils.isEmpty(vaultId)) return;
        try {
            UserConfig uc = UserConfig.getInstance(slot);
            if (uc == null || !uc.isClientActivated()) return;
            TLRPC.User user = uc.getCurrentUser();
            if (user == null || user.photo == null || user.photo.photo_small == null) return;
            File src = FileLoader.getInstance(slot).getPathToAttach(user.photo.photo_small, true);
            if (src == null || !src.exists() || src.length() < 64) return;
            File dst = getAvatarThumbFile(ctx, vaultId);
            if (dst.exists() && dst.lastModified() >= src.lastModified()) return;

            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(src.getAbsolutePath(), bounds);
            int maxDim = Math.max(bounds.outWidth, bounds.outHeight);
            int sample = 1;
            while (maxDim / sample > 192) sample *= 2;

            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap bmp = BitmapFactory.decodeFile(src.getAbsolutePath(), opts);
            if (bmp == null) return;

            int side = Math.min(bmp.getWidth(), bmp.getHeight());
            int x = (bmp.getWidth() - side) / 2;
            int y = (bmp.getHeight() - side) / 2;
            Bitmap sq = Bitmap.createBitmap(bmp, x, y, side, side);
            Bitmap scaled = side > 96 ? Bitmap.createScaledBitmap(sq, 96, 96, true) : sq;
            if (dst.getParentFile() != null) dst.getParentFile().mkdirs();
            try (FileOutputStream fos = new FileOutputStream(dst)) {
                scaled.compress(Bitmap.CompressFormat.JPEG, 78, fos);
            }
            AVATAR_CACHE.remove(vaultId);
            if (scaled != sq) scaled.recycle();
            if (sq != bmp) sq.recycle();
            bmp.recycle();
        } catch (Throwable ignore) {
        }
    }

    public static Bitmap loadAvatarThumbBitmap(Context ctx, String vaultId) {
        if (ctx == null || TextUtils.isEmpty(vaultId)) return null;
        Bitmap cached = AVATAR_CACHE.get(vaultId);
        if (cached != null && !cached.isRecycled()) return cached;
        File f = getAvatarThumbFile(ctx, vaultId);
        if (!f.exists() || f.length() < 64) return null;
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap bmp = BitmapFactory.decodeFile(f.getAbsolutePath(), opts);
            if (bmp != null) {
                AVATAR_CACHE.put(vaultId, bmp);
            }
            return bmp;
        } catch (Throwable ignore) {
            return null;
        }
    }

    public static synchronized boolean deleteSleepingAccount(Context ctx, String vaultId) {
        List<AccountRecord> accounts = loadAccounts(ctx);
        AccountRecord target = null;
        for (AccountRecord r : accounts) {
            if (vaultId.equals(r.id)) {
                target = r;
                break;
            }
        }
        if (target == null || target.activeSlot >= 0) {
            return false;
        }
        accounts.remove(target);
        saveAccounts(ctx, accounts);
        AVATAR_CACHE.remove(vaultId);
        deleteRecursive(getProfileDirExisting(ctx, vaultId));
        deleteRecursive(AuraCacheManager.getVaultCacheRootExisting(ctx, vaultId));
        return true;
    }

    /**
     * Picks the best target slot (0 or 1) to load a sleeping account or new login into,
     * respecting AuraConfig.maxActiveSlots (1 or 2).
     */
    public static int pickTargetSlot(Context ctx) {
        AuraConfig.ensureLoaded();
        int maxSlots = AuraConfig.maxActiveSlots;
        if (maxSlots <= 1) {
            return 0;
        }
        // Prefer an empty slot first
        for (int slot = 0; slot < maxSlots; slot++) {
            if (!UserConfig.getInstance(slot).isClientActivated()) {
                return slot;
            }
        }
        // When Slot 1 (index 0) is locked for Main Account, always rotate via Slot 2 (index 1)
        if (isSlotOneLocked(ctx)) {
            return 1;
        }
        // Otherwise replace the slot NOT currently focused so the current account stays warm
        return UserConfig.selectedAccount == 0 ? 1 : 0;
    }

    public static void requestActivateAccount(Activity activity, String vaultId, int targetSlot) {
        requestActivateAccountInternal(activity, vaultId, targetSlot, false, "Switching workspace...");
    }

    public static void requestActivateForKeepAlive(Activity activity, String vaultId, int targetSlot) {
        requestActivateAccountInternal(activity, vaultId, targetSlot, true, "Keep-Alive Queue · Switching...");
    }

    private static final java.util.concurrent.atomic.AtomicBoolean SWAP_IN_FLIGHT = new java.util.concurrent.atomic.AtomicBoolean(false);

    private static void requestActivateAccountInternal(Activity activity, String vaultId, int targetSlot, boolean keepAlive, String statusMsg) {
        if (activity == null || TextUtils.isEmpty(vaultId)) return;
        if (!SWAP_IN_FLIGHT.compareAndSet(false, true)) return;
        Context ctx = activity.getApplicationContext();
        syncActiveSlotsFromLive(ctx);
        try {
            List<AccountRecord> check = loadAccounts(ctx);
            AccountRecord targetRec = findById(check, vaultId);
            if (targetRec == null || (targetRec.activeSlot < 0 && !hasValidSleepingSession(ctx, vaultId))) {
                SWAP_IN_FLIGHT.set(false);
                MAIN.post(() -> {
                    if (!activity.isFinishing()) {
                        android.widget.Toast.makeText(activity, "Sleeping session files missing — restore or re-login", android.widget.Toast.LENGTH_SHORT).show();
                    }
                });
                return;
            }
            JSONObject req = new JSONObject();
            req.put("action", ACTION_ACTIVATE);
            req.put("vaultId", vaultId);
            req.put("targetSlot", Math.max(0, Math.min(1, targetSlot)));
            req.put("openVaultKeepAlive", keepAlive);
            req.put("timestamp", System.currentTimeMillis());
            writePendingSwap(ctx, req);
            launchSwapTrampoline(activity, statusMsg);
        } catch (Exception e) {
            SWAP_IN_FLIGHT.set(false);
            FileLog.e(e);
        }
    }

    public static void requestAddNewAccount(Activity activity, int targetSlot, String initialLabel, String initialGroup) {
        if (!SWAP_IN_FLIGHT.compareAndSet(false, true)) return;
        Context ctx = activity.getApplicationContext();
        syncActiveSlotsFromLive(ctx);
        try {
            JSONObject req = new JSONObject();
            req.put("action", ACTION_ADD_NEW);
            req.put("targetSlot", Math.max(0, Math.min(1, targetSlot)));
            req.put("label", initialLabel != null ? initialLabel.trim() : "");
            req.put("group", !TextUtils.isEmpty(initialGroup) ? initialGroup.trim() : DEFAULT_GROUP);
            req.put("timestamp", System.currentTimeMillis());
            writePendingSwap(ctx, req);
            launchSwapTrampoline(activity, "Preparing new account slot...");
        } catch (Exception e) {
            SWAP_IN_FLIGHT.set(false);
            FileLog.e(e);
        }
    }

    public static void requestSleepSlot(Activity activity, int slot) {
        if (!SWAP_IN_FLIGHT.compareAndSet(false, true)) return;
        Context ctx = activity.getApplicationContext();
        syncActiveSlotsFromLive(ctx);
        try {
            JSONObject req = new JSONObject();
            req.put("action", ACTION_SLEEP_SLOT);
            req.put("targetSlot", Math.max(0, Math.min(1, slot)));
            req.put("timestamp", System.currentTimeMillis());
            writePendingSwap(ctx, req);
            launchSwapTrampoline(activity, "Moving account to Vault...");
        } catch (Exception e) {
            SWAP_IN_FLIGHT.set(false);
            FileLog.e(e);
        }
    }

    private static boolean hasNonEmptyFileOrBak(File dir, String name) {
        if (dir == null || !dir.isDirectory()) return false;
        File f = new File(dir, name);
        if (f.isFile() && f.length() > 0L) return true;
        File bak = new File(dir, name + ".bak");
        return bak.isFile() && bak.length() > 0L;
    }

    public static boolean hasValidSleepingSession(Context ctx, String vaultId) {
        if (ctx == null || TextUtils.isEmpty(vaultId)) return false;
        File dir = getProfileDirExisting(ctx, vaultId);
        if (dir == null || !dir.isDirectory()) return false;
        File filesDir = new File(dir, "files");
        File prefsDir = new File(dir, "prefs");
        return hasNonEmptyFileOrBak(filesDir, "tgnet.dat")
                && hasNonEmptyFileOrBak(prefsDir, "userconfing.xml");
    }

    private static void launchSwapTrampoline(Activity activity, String statusMessage) {
        try {
            // Synchronously commit active UserConfig prefs before launching :swap kill,
            // and run SQLite WAL checkpoints across active slots in parallel (capped at 400ms).
            List<MessagesStorage> toCheckpoint = new ArrayList<>();
            for (int slot = 0; slot < Math.min(2, UserConfig.MAX_ACCOUNT_COUNT); slot++) {
                try {
                    UserConfig uc = UserConfig.getInstance(slot);
                    if (uc != null && uc.isClientActivated()) {
                        uc.saveConfig(false);
                        try {
                            uc.getPreferences().edit().commit();
                        } catch (Throwable ignore) {
                        }
                        MessagesStorage ms = MessagesStorage.getInstance(slot);
                        if (ms != null && ms.getStorageQueue() != null) {
                            toCheckpoint.add(ms);
                        }
                    }
                } catch (Throwable ignore) {
                }
            }
            if (!toCheckpoint.isEmpty()) {
                final CountDownLatch latch = new CountDownLatch(toCheckpoint.size());
                for (final MessagesStorage ms : toCheckpoint) {
                    ms.getStorageQueue().postRunnable(() -> {
                        try {
                            SQLiteDatabase db = ms.getDatabase();
                            if (db != null) {
                                db.executeFast("PRAGMA wal_checkpoint(TRUNCATE)").stepThis().dispose();
                            }
                        } catch (Throwable ignore) {
                        } finally {
                            latch.countDown();
                        }
                    });
                }
                try {
                    latch.await(400, TimeUnit.MILLISECONDS);
                } catch (InterruptedException ignore) {
                    Thread.currentThread().interrupt();
                }
            }
            AuraRemoteControl.markResumeAfterSwapIfRunning(activity);
            AuraCloudBrowserEngine.saveActiveProfileCookiesForSwapSync(activity);
            Intent intent = new Intent(activity, AuraSwapActivity.class);
            intent.putExtra(AuraSwapActivity.EXTRA_MAIN_PID, Process.myPid());
            intent.putExtra(AuraSwapActivity.EXTRA_STATUS_TEXT, statusMessage);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            activity.startActivity(intent);
            activity.overridePendingTransition(0, 0);
            final Context appCtx = activity.getApplicationContext();
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
                if (SWAP_IN_FLIGHT.get()) {
                    try {
                        File pf = new File(getVaultRoot(appCtx), PENDING_SWAP_FILE_NAME);
                        if (pf.exists()) pf.delete();
                    } catch (Throwable ignore) {}
                    SWAP_IN_FLIGHT.set(false);
                }
            }, 5000L);
        } catch (Throwable e) {
            SWAP_IN_FLIGHT.set(false);
            FileLog.e(e);
        }
    }

    private static void writePendingSwap(Context ctx, JSONObject req) throws Exception {
        File f = new File(getVaultRoot(ctx), PENDING_SWAP_FILE_NAME);
        File tmp = new File(getVaultRoot(ctx), PENDING_SWAP_FILE_NAME + ".tmp");
        writeTextFile(tmp, req.toString());
        if (!tmp.renameTo(f)) {
            if (copyRecursive(tmp, f)) {
                tmp.delete();
            }
        }
    }

    /**
     * Executes any pending sandbox swap cleanly BEFORE Telegram opens SQLite/tgnet/SharedPreferences.
     * Safe to invoke from AuraSwapActivity (:swap process) and as a fallback in ApplicationLoader.onCreate().
     */
    public static synchronized boolean processPendingSwapSync(Context ctx) {
        if (ctx == null) return false;
        File pendingFile = new File(getVaultRoot(ctx), PENDING_SWAP_FILE_NAME);
        if (!pendingFile.exists()) {
            return false;
        }
        File lockFile = new File(getVaultRoot(ctx), "swap.lock");
        try (RandomAccessFile raf = new RandomAccessFile(lockFile, "rw");
             FileLock lock = raf.getChannel().lock()) {
            if (!pendingFile.exists()) {
                return false;
            }
            String raw = readTextFile(pendingFile);
            if (TextUtils.isEmpty(raw)) {
                pendingFile.delete();
                return false;
            }
            JSONObject req = new JSONObject(raw);
            String action = AccountRecord.optJsonStr(req, "action", "");
            int targetSlot = Math.max(0, Math.min(1, req.optInt("targetSlot", 0)));

            AuraConfig.load(ctx);
            List<AccountRecord> accounts = loadAccounts(ctx);

            if (ACTION_ACTIVATE.equals(action)) {
                String targetVaultId = AccountRecord.optJsonStr(req, "vaultId", "");
                AccountRecord incoming = findById(accounts, targetVaultId);
                if (incoming == null) {
                    pendingFile.delete();
                    return false;
                }
                if (incoming.activeSlot >= 0) {
                    JSONObject fastBoot = new JSONObject();
                    fastBoot.put("selectSlot", incoming.activeSlot);
                    fastBoot.put("openLoginSlot", -1);
                    fastBoot.put("openVaultKeepAlive", req.optBoolean("openVaultKeepAlive", false));
                    writeBootState(ctx, fastBoot);
                    try {
                        ctx.getSharedPreferences("userconfing", Context.MODE_PRIVATE)
                                .edit().putInt("selectedAccount", incoming.activeSlot).commit();
                    } catch (Throwable ignore) {
                    }
                    pendingFile.delete();
                    return true;
                }
                // Validate incoming sleeping profile BEFORE evicting/parking the live occupant!
                if (!hasValidSleepingSession(ctx, incoming.id)) {
                    pendingFile.delete();
                    return false;
                }
            }

            // 1. Park whoever is currently occupying targetSlot into the Vault
            AccountRecord occupant = findByActiveSlot(accounts, targetSlot);
            if (occupant != null) {
                parkSlotToVault(ctx, targetSlot, occupant.id, AuraConfig.autoCleanOnSwitch);
                occupant.activeSlot = -1;
                // Phase-1 checkpoint so a crash/retry during restore NEVER overwrites occupant's profile!
                saveAccounts(ctx, accounts);
            } else if (slotHasLiveData(ctx, targetSlot)) {
                // Safety net: slot has data not yet in index -> preserve it!
                AccountRecord rescued = new AccountRecord();
                rescued.id = generateVaultId(accounts.size());
                rescued.group = DEFAULT_GROUP;
                rescued.displayName = "Saved Account " + (accounts.size() + 1);
                rescued.activeSlot = -1;
                rescued.createdMs = System.currentTimeMillis();
                rescued.lastUsedMs = System.currentTimeMillis();
                parkSlotToVault(ctx, targetSlot, rescued.id, AuraConfig.autoCleanOnSwitch);
                accounts.add(rescued);
                saveAccounts(ctx, accounts);
            } else {
                // Ensure target slot is clean
                clearLiveSlot(ctx, targetSlot);
            }

            JSONObject bootState = new JSONObject();

            if (ACTION_ACTIVATE.equals(action)) {
                String targetVaultId = AccountRecord.optJsonStr(req, "vaultId", "");
                AccountRecord incoming = findById(accounts, targetVaultId);
                if (incoming != null) {
                    if (!hasValidSleepingSession(ctx, incoming.id)) {
                        pendingFile.delete();
                        return false;
                    }
                    restoreVaultToSlot(ctx, incoming.id, targetSlot);
                    incoming.activeSlot = targetSlot;
                    incoming.lastUsedMs = System.currentTimeMillis();
                    incoming.switchCount++;
                    bootState.put("selectSlot", targetSlot);
                    bootState.put("openLoginSlot", -1);
                    bootState.put("openVaultKeepAlive", req.optBoolean("openVaultKeepAlive", false));
                }
            } else if (ACTION_ADD_NEW.equals(action)) {
                clearLiveSlot(ctx, targetSlot);
                savePendingNewAccountMeta(ctx, targetSlot, AccountRecord.optJsonStr(req, "label", ""), AccountRecord.optJsonStr(req, "group", DEFAULT_GROUP));
                int otherSlot = targetSlot == 0 ? 1 : 0;
                boolean otherHasAccount = findByActiveSlot(accounts, otherSlot) != null || slotHasLiveData(ctx, otherSlot);
                bootState.put("selectSlot", otherHasAccount ? otherSlot : targetSlot);
                bootState.put("openLoginSlot", targetSlot);
            } else if (ACTION_SLEEP_SLOT.equals(action)) {
                clearLiveSlot(ctx, targetSlot);
                int otherSlot = targetSlot == 0 ? 1 : 0;
                bootState.put("selectSlot", findByActiveSlot(accounts, otherSlot) != null ? otherSlot : 0);
                bootState.put("openLoginSlot", -1);
            }

            saveAccounts(ctx, accounts);
            writeBootState(ctx, bootState);
            int targetSel = bootState.optInt("selectSlot", -1);
            if (targetSel >= 0 && targetSel < UserConfig.MAX_ACCOUNT_COUNT) {
                try {
                    ctx.getSharedPreferences("userconfing", Context.MODE_PRIVATE)
                            .edit().putInt("selectedAccount", targetSel).commit();
                } catch (Throwable ignore) {
                }
            }
            // Isolate Mini App WebView session cookies/storage across accounts before Chromium starts
            AuraWebAppHelper.resetWebViewStorageOnSwap(ctx);
            pendingFile.delete();
            return true;
        } catch (Throwable e) {
            FileLog.e(e);
            return false;
        }
    }

    private static void writeBootState(Context ctx, JSONObject state) {
        try {
            File f = new File(getVaultRoot(ctx), BOOT_STATE_FILE_NAME);
            writeTextFile(f, state.toString());
        } catch (Exception ignore) {
        }
    }

    public static synchronized JSONObject consumeBootState(Context ctx) {
        File f = new File(getVaultRoot(ctx), BOOT_STATE_FILE_NAME);
        if (!f.exists()) {
            return null;
        }
        try {
            String raw = readTextFile(f);
            f.delete();
            if (!TextUtils.isEmpty(raw)) {
                return new JSONObject(raw);
            }
        } catch (Exception ignore) {
        }
        return null;
    }

    private static AccountRecord findByActiveSlot(List<AccountRecord> list, int slot) {
        for (AccountRecord r : list) {
            if (r.activeSlot == slot) return r;
        }
        return null;
    }

    private static AccountRecord findById(List<AccountRecord> list, String id) {
        for (AccountRecord r : list) {
            if (id != null && id.equals(r.id)) return r;
        }
        return null;
    }

    private static boolean slotHasLiveData(Context ctx, int slot) {
        File prefsDir = new File(ctx.getFilesDir().getParentFile(), "shared_prefs");
        File userPref = new File(prefsDir, slot == 0 ? "userconfing.xml" : "userconfig" + slot + ".xml");
        if (userPref.exists() && userPref.length() > 64) {
            try {
                String xml = readTextFile(userPref);
                if (xml != null && xml.contains("name=\"user\"")) {
                    return true;
                }
            } catch (Exception ignore) {
            }
        }
        return false;
    }

    private static void parkSlotToVault(Context ctx, int slot, String vaultId, boolean autoCleanCache) {
        File profileDir = getProfileDir(ctx, vaultId);
        File dstFiles = new File(profileDir, "files");
        File dstPrefs = new File(profileDir, "prefs");
        // Atomic crash-safe staging dirs: never delete old backup until new staging succeeds!
        File tmpFiles = new File(profileDir, "files_tmp");
        File tmpPrefs = new File(profileDir, "prefs_tmp");
        // Keep sleeping account cache on the SAME filesystem as live slots for instant O(1) renameTo
        File dstCache = AuraCacheManager.getVaultCacheRoot(ctx, vaultId);

        deleteRecursive(tmpFiles);
        deleteRecursive(tmpPrefs);
        tmpFiles.mkdirs();
        tmpPrefs.mkdirs();

        // 1. Move account data files into crash-safe staging dir (keep cache4.db intact unless >25 MB & trim enabled)
        if (slot == 0) {
            File filesDir = ctx.getFilesDir();
            File[] children = filesDir.listFiles();
            if (children != null) {
                long combinedDbBytes = 0L;
                for (File f : children) {
                    if (f.isFile() && (f.getName().startsWith("cache4.db") || f.getName().startsWith("file_paths.db"))) {
                        combinedDbBytes += f.length();
                    }
                }
                boolean shouldTrimDb = AuraConfig.trimSleepingDb && combinedDbBytes > AuraCacheManager.SLEEPING_DB_TRIM_THRESHOLD_BYTES;
                for (File f : children) {
                    if (f.isFile() && isSlot0AccountFile(f.getName())) {
                        if (shouldTrimDb && (f.getName().startsWith("cache4.db") || f.getName().startsWith("file_paths.db"))) {
                            f.delete();
                            continue;
                        }
                        moveFileOrDir(f, new File(tmpFiles, f.getName()));
                    }
                }
            }
        } else {
            File srcDir = new File(ctx.getFilesDir(), "account" + slot);
            if (srcDir.exists()) {
                File[] children = srcDir.listFiles();
                if (children != null) {
                    long combinedDbBytes = 0L;
                    for (File f : children) {
                        if (f.isFile() && (f.getName().startsWith("cache4.db") || f.getName().startsWith("file_paths.db"))) {
                            combinedDbBytes += f.length();
                        }
                    }
                    boolean shouldTrimDb = AuraConfig.trimSleepingDb && combinedDbBytes > AuraCacheManager.SLEEPING_DB_TRIM_THRESHOLD_BYTES;
                    for (File f : children) {
                        if (shouldTrimDb && f.isFile() && (f.getName().startsWith("cache4.db") || f.getName().startsWith("file_paths.db"))) {
                            f.delete();
                            continue;
                        }
                        moveFileOrDir(f, new File(tmpFiles, f.getName()));
                    }
                }
            }
        }

        // 2. Move account SharedPreferences into crash-safe staging dir (preserve global mainconfig.xml on slot 0!)
        File prefsDir = new File(ctx.getFilesDir().getParentFile(), "shared_prefs");
        movePrefIfPresent(prefsDir, slot == 0 ? "userconfing.xml" : "userconfig" + slot + ".xml", tmpPrefs, "userconfing.xml");
        if (slot > 0) {
            movePrefIfPresent(prefsDir, "mainconfig" + slot + ".xml", tmpPrefs, "mainconfig.xml");
        }
        movePrefIfPresent(prefsDir, slot == 0 ? "Notifications.xml" : "Notifications" + slot + ".xml", tmpPrefs, "Notifications.xml");

        // Atomic swap staging -> final (ONLY replace existing dst when staging actually holds files)
        if (hasAnyFiles(tmpFiles)) {
            File oldFiles = new File(profileDir, "files_old");
            deleteRecursive(oldFiles);
            boolean hadOldFiles = dstFiles.exists() && moveFileOrDir(dstFiles, oldFiles);
            if (!moveFileOrDir(tmpFiles, dstFiles) && hadOldFiles) {
                moveFileOrDir(oldFiles, dstFiles);
            } else if (dstFiles.exists()) {
                deleteRecursive(oldFiles);
            }
        } else {
            deleteRecursive(tmpFiles);
        }
        if (hasAnyFiles(tmpPrefs)) {
            File oldPrefs = new File(profileDir, "prefs_old");
            deleteRecursive(oldPrefs);
            boolean hadOldPrefs = dstPrefs.exists() && moveFileOrDir(dstPrefs, oldPrefs);
            if (!moveFileOrDir(tmpPrefs, dstPrefs) && hadOldPrefs) {
                moveFileOrDir(oldPrefs, dstPrefs);
            } else if (dstPrefs.exists()) {
                deleteRecursive(oldPrefs);
            }
        } else {
            deleteRecursive(tmpPrefs);
        }

        // 3. Move isolated per-account media cache atomically (same mount = instant <1 ms)
        File liveCache = AuraCacheManager.getSlotCacheRoot(ctx, slot);
        if (liveCache.exists()) {
            deleteRecursive(dstCache);
            moveFileOrDir(liveCache, dstCache);
            liveCache.mkdirs();
        }

        if (autoCleanCache && dstCache.exists()) {
            AuraCacheManager.cleanHeavyMediaOnSwitch(dstCache);
        }
    }

    /**
     * Clears stale dialog pagination/filter offsets whenever MessagesStorage creates a fresh cache4.db
     * so Telegram reloads chats, groups, and channels cleanly from page 1.
     */
    public static void resetStaleDialogOffsets(int slot) {
        try {
            Context ctx = ApplicationLoader.applicationContext;
            if (ctx == null || slot < 0 || slot >= UserConfig.MAX_ACCOUNT_COUNT) return;
            String prefName = slot == 0 ? "userconfing" : ("userconfig" + slot);
            SharedPreferences sp = ctx.getSharedPreferences(prefName, Context.MODE_PRIVATE);
            SharedPreferences.Editor ed = sp.edit();
            for (String suffix : new String[]{"", "1"}) {
                ed.remove("2totalDialogsLoadCount" + suffix);
                ed.remove("2dialogsLoadOffsetId" + suffix);
                ed.remove("2dialogsLoadOffsetDate" + suffix);
                ed.remove("2dialogsLoadOffsetUserId" + suffix);
                ed.remove("2dialogsLoadOffsetChatId" + suffix);
                ed.remove("2dialogsLoadOffsetChannelId" + suffix);
                ed.remove("2dialogsLoadOffsetAccess" + suffix);
                ed.remove("2pinnedDialogsLoaded" + suffix);
            }
            ed.remove("2pinnedDialogsLoaded0");
            ed.remove("filtersLoaded");
            ed.remove("unreadDialogsLoaded");
            ed.remove("draftsLoaded");
            ed.putInt("6migrateOffsetId", -1);
            ed.putBoolean("hasValidDialogLoadIds", true);
            ed.commit();

            UserConfig uc = UserConfig.getInstance(slot);
            if (uc != null) {
                uc.clearPinnedDialogsLoaded();
                uc.filtersLoaded = false;
                uc.unreadDialogsLoaded = false;
                uc.draftsLoaded = false;
                uc.migrateOffsetId = -1;
                uc.hasValidDialogLoadIds = true;
            }
        } catch (Throwable ignore) {
        }
    }

    private static void restoreVaultToSlot(Context ctx, String vaultId, int slot) {
        clearLiveSlot(ctx, slot);

        File profileDir = getProfileDir(ctx, vaultId);
        File srcFiles = new File(profileDir, "files");
        File srcPrefs = new File(profileDir, "prefs");
        File srcCache = AuraCacheManager.getVaultCacheRoot(ctx, vaultId);
        if (!srcCache.exists() || srcCache.list() == null || srcCache.list().length == 0) {
            File legacyCache = new File(profileDir, "cache");
            if (legacyCache.exists()) srcCache = legacyCache;
        }

        // 1. Restore files
        File dstFilesDir = slot == 0 ? ctx.getFilesDir() : new File(ctx.getFilesDir(), "account" + slot);
        if (!dstFilesDir.exists()) dstFilesDir.mkdirs();
        if (srcFiles.exists()) {
            File[] children = srcFiles.listFiles();
            if (children != null) {
                for (File f : children) {
                    if (slot == 0 && !(f.isFile() && isSlot0AccountFile(f.getName()))) {
                        continue;
                    }
                    String fn = f.getName();
                    boolean keepAuthCopy = f.isFile() && (fn.startsWith("tgnet.dat") || "stats2.dat".equals(fn));
                    if (keepAuthCopy) {
                        copyFileSimple(f, new File(dstFilesDir, fn));
                    } else {
                        moveFileOrDir(f, new File(dstFilesDir, fn));
                    }
                }
            }
        }

        // 2. Restore canonicalized SharedPreferences (copy non-destructively so profile always stays recoverable)
        File prefsDir = new File(ctx.getFilesDir().getParentFile(), "shared_prefs");
        if (!prefsDir.exists()) prefsDir.mkdirs();
        copyPrefIfPresent(srcPrefs, "userconfing.xml", prefsDir, slot == 0 ? "userconfing.xml" : "userconfig" + slot + ".xml");
        if (slot > 0) {
            copyPrefIfPresent(srcPrefs, "mainconfig.xml", prefsDir, "mainconfig" + slot + ".xml");
        }
        copyPrefIfPresent(srcPrefs, "Notifications.xml", prefsDir, slot == 0 ? "Notifications.xml" : "Notifications" + slot + ".xml");

        // 3. Restore isolated per-account media cache
        File liveCache = AuraCacheManager.getSlotCacheRoot(ctx, slot);
        deleteRecursive(liveCache);
        if (srcCache.exists()) {
            moveFileOrDir(srcCache, liveCache);
        }
        if (!liveCache.exists()) {
            liveCache.mkdirs();
        }
    }

    private static void clearLiveSlot(Context ctx, int slot) {
        if (slot == 0) {
            File filesDir = ctx.getFilesDir();
            File[] children = filesDir.listFiles();
            if (children != null) {
                for (File f : children) {
                    if (f.isFile() && isSlot0AccountFile(f.getName())) {
                        f.delete();
                    }
                }
            }
        } else {
            deleteRecursive(new File(ctx.getFilesDir(), "account" + slot));
        }

        File prefsDir = new File(ctx.getFilesDir().getParentFile(), "shared_prefs");
        String userXml = slot == 0 ? "userconfing.xml" : "userconfig" + slot + ".xml";
        new File(prefsDir, userXml).delete();
        new File(prefsDir, userXml + ".bak").delete();
        if (slot > 0) {
            String mainXml = "mainconfig" + slot + ".xml";
            new File(prefsDir, mainXml).delete();
            new File(prefsDir, mainXml + ".bak").delete();
        }
        String notifXml = slot == 0 ? "Notifications.xml" : "Notifications" + slot + ".xml";
        new File(prefsDir, notifXml).delete();
        new File(prefsDir, notifXml + ".bak").delete();

        File liveCache = AuraCacheManager.getSlotCacheRootExisting(ctx, slot);
        if (liveCache != null) {
            deleteRecursive(liveCache);
        }
    }

    private static boolean isSlot0AccountFile(String name) {
        if (name == null) return false;
        return name.startsWith("tgnet")
            || name.startsWith("cache4.db")
            || name.startsWith("stats2.dat")
            || name.startsWith("dc")
            || name.startsWith("auth")
            || name.startsWith("file_paths.db")
            || name.startsWith("localstorage.db")
            || name.startsWith("bot_storage")
            || name.startsWith("stories")
            || name.startsWith("account_");
    }

    private static boolean hasAnyFiles(File dir) {
        if (dir == null || !dir.exists() || !dir.isDirectory()) return false;
        File[] children = dir.listFiles();
        return children != null && children.length > 0;
    }

    private static void copyPrefIfPresent(File srcDir, String srcName, File dstDir, String dstName) {
        File srcMain = new File(srcDir, srcName);
        File srcBak = new File(srcDir, srcName + ".bak");
        File src = (srcMain.exists() && srcMain.length() > 0) ? srcMain
                : ((srcBak.exists() && srcBak.length() > 0) ? srcBak : null);
        if (src != null) {
            File dst = new File(dstDir, dstName);
            File dstBak = new File(dstDir, dstName + ".bak");
            if (dstBak.exists()) dstBak.delete();
            copyFileSimple(src, dst);
        }
    }

    private static boolean copyFileSimple(File src, File dst) {
        if (src == null || !src.exists() || !src.isFile()) return false;
        try {
            if (dst.getParentFile() != null && !dst.getParentFile().exists()) dst.getParentFile().mkdirs();
            File tmp = new File(dst.getParentFile(), dst.getName() + ".auracopy");
            try (InputStream in = new BufferedInputStream(new FileInputStream(src));
                 OutputStream out = new BufferedOutputStream(new FileOutputStream(tmp))) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                out.flush();
            }
            if (!tmp.renameTo(dst)) {
                if (dst.exists()) dst.delete();
                if (!tmp.renameTo(dst)) {
                    tmp.delete();
                    return false;
                }
            }
            return true;
        } catch (Throwable ignore) {
            return false;
        }
    }

    private static void movePrefIfPresent(File srcDir, String srcName, File dstDir, String dstName) {
        File srcMain = new File(srcDir, srcName);
        File srcBak = new File(srcDir, srcName + ".bak");
        File src = (srcMain.exists() && srcMain.length() > 0) ? srcMain
                : ((srcBak.exists() && srcBak.length() > 0) ? srcBak : null);
        if (src != null) {
            File dst = new File(dstDir, dstName);
            File dstBak = new File(dstDir, dstName + ".bak");
            if (dst.exists()) dst.delete();
            if (dstBak.exists()) dstBak.delete();
            moveFileOrDir(src, dst);
        }
        if (srcMain.exists()) srcMain.delete();
        if (srcBak.exists()) srcBak.delete();
    }

    private static boolean moveFileOrDir(File src, File dst) {
        if (!src.exists()) return false;
        if (dst.getParentFile() != null && !dst.getParentFile().exists()) {
            dst.getParentFile().mkdirs();
        }
        if (src.renameTo(dst)) {
            return true;
        }
        if (copyRecursive(src, dst)) {
            deleteRecursive(src);
            return true;
        }
        return false;
    }

    private static boolean copyRecursive(File src, File dst) {
        try {
            if (src.isDirectory()) {
                dst.mkdirs();
                File[] children = src.listFiles();
                if (children != null) {
                    for (File c : children) {
                        if (!copyRecursive(c, new File(dst, c.getName()))) {
                            return false;
                        }
                    }
                }
            } else {
                try (InputStream in = new BufferedInputStream(new FileInputStream(src));
                     BufferedOutputStream out = new BufferedOutputStream(new FileOutputStream(dst))) {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                    }
                }
            }
            return true;
        } catch (Exception e) {
            FileLog.e(e);
            return false;
        }
    }

    public static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File c : children) {
                    deleteRecursive(c);
                }
            }
        }
        f.delete();
    }

    private static String readTextFile(File file) throws Exception {
        long len = file.length();
        if (len > 5L * 1024L * 1024L) {
            throw new java.io.IOException("File exceeds 5 MB safety limit: " + file.getName());
        }
        byte[] data = new byte[(int) Math.max(0L, len)];
        try (FileInputStream fis = new FileInputStream(file)) {
            int offset = 0;
            while (offset < data.length) {
                int r = fis.read(data, offset, data.length - offset);
                if (r < 0) break;
                offset += r;
            }
        }
        return new String(data, StandardCharsets.UTF_8);
    }

    private static void writeTextFile(File file, String content) throws Exception {
        try (FileOutputStream fos = new FileOutputStream(file)) {
            fos.write(content.getBytes(StandardCharsets.UTF_8));
            fos.getFD().sync();
        }
    }

    private static File getSessionExportDir(Context ctx) {
        File dir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (dir == null) {
            dir = new File(ctx.getFilesDir(), "cache/backups");
        }
        File sub = new File(dir, "AuraGram_Sessions");
        if (!sub.exists()) sub.mkdirs();
        return sub;
    }

    private static void addAccountToZip(Context ctx, ZipOutputStream zos, AccountRecord rec) throws Exception {
        if (rec == null || TextUtils.isEmpty(rec.id)) return;
        String basePrefix = "profiles/" + rec.id;
        if (rec.activeSlot >= 0) {
            // Export live active slot files & canonicalized SharedPreferences
            try {
                UserConfig uc = UserConfig.getInstance(rec.activeSlot);
                if (uc != null && uc.isClientActivated()) {
                    uc.saveConfig(false);
                    try {
                        uc.getPreferences().edit().commit();
                    } catch (Throwable ignore) {
                    }
                }
            } catch (Throwable ignore) {
            }
            if (rec.activeSlot == 0) {
                File[] children = ctx.getFilesDir().listFiles();
                if (children != null) {
                    for (File f : children) {
                        if (f.isFile() && isSlot0AccountFile(f.getName()) && !isSkippableBackupDbFile(f.getName())) {
                            addFileToZip(zos, f, basePrefix + "/files/" + f.getName());
                        }
                    }
                }
            } else {
                File slotDir = new File(ctx.getFilesDir(), "account" + rec.activeSlot);
                if (slotDir.exists()) {
                    addDirToZip(zos, slotDir, basePrefix + "/files", true);
                }
            }
            File prefsDir = new File(ctx.getFilesDir().getParentFile(), "shared_prefs");
            String uName = rec.activeSlot == 0 ? "userconfing.xml" : "userconfig" + rec.activeSlot + ".xml";
            String mName = rec.activeSlot == 0 ? "mainconfig.xml" : "mainconfig" + rec.activeSlot + ".xml";
            String nName = rec.activeSlot == 0 ? "Notifications.xml" : "Notifications" + rec.activeSlot + ".xml";
            File uPref = new File(prefsDir, uName);
            if (!uPref.exists()) uPref = new File(prefsDir, uName + ".bak");
            File mPref = new File(prefsDir, mName);
            if (!mPref.exists()) mPref = new File(prefsDir, mName + ".bak");
            File nPref = new File(prefsDir, nName);
            if (!nPref.exists()) nPref = new File(prefsDir, nName + ".bak");
            if (uPref.exists()) addFileToZip(zos, uPref, basePrefix + "/prefs/userconfing.xml");
            if (rec.activeSlot > 0 && mPref.exists()) addFileToZip(zos, mPref, basePrefix + "/prefs/mainconfig.xml");
            if (nPref.exists()) addFileToZip(zos, nPref, basePrefix + "/prefs/Notifications.xml");
        } else {
            File p = getProfileDir(ctx, rec.id);
            File pFiles = new File(p, "files");
            File pPrefs = new File(p, "prefs");
            if (pFiles.exists()) addDirToZip(zos, pFiles, basePrefix + "/files", true);
            if (pPrefs.exists()) addDirToZip(zos, pPrefs, basePrefix + "/prefs", false);
        }
    }

    /**
     * Exports ALL account sessions (both active slots and all sleeping Vault accounts,
     * excluding bulky media cache) into a portable ZIP archive.
     */
    public static File exportVaultBackup(Context ctx) {
        syncActiveSlotsFromLive(ctx);
        try {
            File baseDir = getSessionExportDir(ctx);
            String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
            File zipFile = new File(baseDir, "AuraGram_Vault_All_" + stamp + ".zip");

            List<AccountRecord> accounts = loadAccounts(ctx);
            try (ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(zipFile)))) {
                JSONObject root = new JSONObject();
                root.put("version", 1);
                JSONArray arr = new JSONArray();
                for (AccountRecord r : accounts) {
                    arr.put(r.toJson());
                }
                root.put("accounts", arr);
                addBytesToZip(zos, root.toString(2).getBytes(StandardCharsets.UTF_8), INDEX_FILE_NAME);
                for (AccountRecord rec : accounts) {
                    addAccountToZip(ctx, zos, rec);
                }
            }
            return zipFile;
        } catch (Exception e) {
            FileLog.e(e);
            return null;
        }
    }

    public static File exportSelectedAccounts(Context ctx, Set<String> vaultIds) {
        if (ctx == null || vaultIds == null || vaultIds.isEmpty()) return null;
        syncActiveSlotsFromLive(ctx);
        try {
            File baseDir = getSessionExportDir(ctx);
            String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
            File zipFile = new File(baseDir, "AuraGram_Selected_" + vaultIds.size() + "_" + stamp + ".zip");

            List<AccountRecord> selected = new ArrayList<>();
            for (AccountRecord r : loadAccounts(ctx)) {
                if (vaultIds.contains(r.id)) selected.add(r);
            }
            if (selected.isEmpty()) return null;
            try (ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(zipFile)))) {
                JSONObject root = new JSONObject();
                root.put("version", 1);
                JSONArray arr = new JSONArray();
                for (AccountRecord r : selected) {
                    arr.put(r.toJson());
                }
                root.put("accounts", arr);
                addBytesToZip(zos, root.toString(2).getBytes(StandardCharsets.UTF_8), INDEX_FILE_NAME);
                for (AccountRecord rec : selected) {
                    addAccountToZip(ctx, zos, rec);
                }
            }
            return zipFile;
        } catch (Exception e) {
            FileLog.e(e);
            return null;
        }
    }

    /**
     * Exports a SINGLE account session (active or sleeping) into a portable ZIP file.
     */
    public static File exportSingleAccountSession(Context ctx, AccountRecord rec) {
        if (ctx == null || rec == null) return null;
        syncActiveSlotsFromLive(ctx);
        try {
            File baseDir = getSessionExportDir(ctx);
            String safeName = rec.getEffectiveTitle().replaceAll("[^a-zA-Z0-9._-]+", "_");
            if (safeName.length() > 24) safeName = safeName.substring(0, 24);
            String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
            File zipFile = new File(baseDir, "AuraGram_Session_" + safeName + "_" + stamp + ".zip");

            try (ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(zipFile)))) {
                JSONObject root = new JSONObject();
                root.put("version", 1);
                JSONArray arr = new JSONArray();
                arr.put(rec.toJson());
                root.put("accounts", arr);
                addBytesToZip(zos, root.toString(2).getBytes(StandardCharsets.UTF_8), INDEX_FILE_NAME);
                addAccountToZip(ctx, zos, rec);
            }
            return zipFile;
        } catch (Exception e) {
            FileLog.e(e);
            return null;
        }
    }

    public static List<File> listSessionBackups(Context ctx) {
        List<File> found = new ArrayList<>();
        File[] dirs = new File[]{
                getSessionExportDir(ctx),
                ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),
                new File(ctx.getFilesDir(), "backups"),
                new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "AuraGram")
        };
        Set<String> seen = new HashSet<>();
        for (File d : dirs) {
            if (d == null || !d.exists() || !d.isDirectory()) continue;
            File[] files = d.listFiles();
            if (files == null) continue;
            for (File f : files) {
                if (f.isFile() && f.getName().endsWith(".zip") && f.getName().startsWith("AuraGram_")) {
                    if (seen.add(f.getAbsolutePath())) {
                        found.add(f);
                    }
                }
            }
        }
        Collections.sort(found, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        return found;
    }

    public static File findLatestBackupFile(Context ctx) {
        List<File> all = listSessionBackups(ctx);
        return all.isEmpty() ? null : all.get(0);
    }

    private static String csvEscape(String s) {
        if (s == null) return "";
        String v = s.replace("\r", " ").replace("\n", " ");
        if (v.contains(",") || v.contains("\"")) {
            return "\"" + v.replace("\"", "\"\"") + "\"";
        }
        return v;
    }

    /**
     * Exports a clean metadata CSV summary of all Vault accounts (zero session keys or secrets).
     */
    public static File exportFleetCsv(Context ctx) {
        if (ctx == null) return null;
        syncActiveSlotsFromLive(ctx);
        try {
            File baseDir = getSessionExportDir(ctx);
            String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
            File csvFile = new File(baseDir, "AuraGram_Fleet_" + stamp + ".csv");
            List<AccountRecord> accounts = loadAccounts(ctx);
            SimpleDateFormat dateFmt = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);

            StringBuilder sb = new StringBuilder();
            sb.append("ID,Title,Username,Phone,Group,Status,DoneToday,Pinned,SwitchCount,LastActive,CloudSynced,Note\n");
            for (AccountRecord r : accounts) {
                String state = r.activeSlot >= 0 ? ("Active Slot " + (r.activeSlot + 1)) : "Sleeping";
                String done = isDoneToday(ctx, r) ? "Yes" : "No";
                String lastActive = r.lastUsedMs > 0 ? dateFmt.format(new Date(r.lastUsedMs)) : "Never";
                String synced = r.cloudSyncedMs > 0 ? dateFmt.format(new Date(r.cloudSyncedMs)) : "No";
                sb.append(csvEscape(r.id)).append(',')
                        .append(csvEscape(r.getEffectiveTitle())).append(',')
                        .append(csvEscape(r.username)).append(',')
                        .append(csvEscape(r.phone)).append(',')
                        .append(csvEscape(TextUtils.isEmpty(r.group) ? DEFAULT_GROUP : r.group)).append(',')
                        .append(csvEscape(state)).append(',')
                        .append(csvEscape(done)).append(',')
                        .append(csvEscape(r.pinned ? "Yes" : "No")).append(',')
                        .append(r.switchCount).append(',')
                        .append(csvEscape(lastActive)).append(',')
                        .append(csvEscape(synced)).append(',')
                        .append(csvEscape(r.note))
                        .append('\n');
            }
            writeTextFile(csvFile, sb.toString());
            return csvFile;
        } catch (Exception e) {
            FileLog.e(e);
            return null;
        }
    }

    private static void addBytesToZip(ZipOutputStream zos, byte[] data, String entryName) throws Exception {
        zos.putNextEntry(new ZipEntry(entryName));
        zos.write(data);
        zos.closeEntry();
    }

    public static synchronized void savePendingNewAccountMeta(Context ctx, int slot, String label, String group) {
        try {
            JSONObject o = new JSONObject();
            o.put("slot", slot);
            o.put("label", label != null ? label.trim() : "");
            o.put("group", !TextUtils.isEmpty(group) ? group.trim() : DEFAULT_GROUP);
            writeTextFile(new File(getVaultRoot(ctx), "pending_meta_" + slot + ".json"), o.toString());
        } catch (Exception ignore) {
        }
    }

    private static void applyPendingNewMetaIfAny(Context ctx, int slot, AccountRecord rec) {
        File f = new File(getVaultRoot(ctx), "pending_meta_" + slot + ".json");
        if (!f.exists()) return;
        try {
            String raw = readTextFile(f);
            f.delete();
            if (!TextUtils.isEmpty(raw)) {
                JSONObject o = new JSONObject(raw);
                String lbl = AccountRecord.optJsonStr(o, "label", "");
                String grp = AccountRecord.optJsonStr(o, "group", DEFAULT_GROUP);
                if (!TextUtils.isEmpty(lbl)) rec.label = lbl;
                if (!TextUtils.isEmpty(grp)) rec.group = grp;
            }
        } catch (Exception ignore) {
        }
    }

    /**
     * Imports a session ZIP directly from an Android SAF/Document Picker InputStream (Android 11-14 safe).
     */
    public static synchronized int importVaultBackupStream(Context ctx, InputStream in) {
        if (ctx == null || in == null) return 0;
        File tmpZip = new File(ctx.getCacheDir(), "aura_import_" + System.currentTimeMillis() + ".zip");
        try {
            try (BufferedOutputStream out = new BufferedOutputStream(new FileOutputStream(tmpZip))) {
                byte[] buf = new byte[16384];
                long totalCopied = 0L;
                final long maxZipBytes = 100L * 1024L * 1024L;
                int n;
                while ((n = in.read(buf)) > 0) {
                    totalCopied += n;
                    if (totalCopied > maxZipBytes) {
                        throw new java.io.IOException("Vault ZIP exceeds 100 MB import limit");
                    }
                    out.write(buf, 0, n);
                }
            }
            return importVaultBackup(ctx, tmpZip);
        } catch (Exception e) {
            FileLog.e(e);
            return 0;
        } finally {
            tmpZip.delete();
        }
    }

    /**
     * Restores account sessions safely from an exported AuraGram Vault or Single-Session ZIP.
     * Existing active slots remain untouched; imported accounts are added as sleeping profiles.
     */
    public static synchronized int importVaultBackup(Context ctx, File zipFile) {
        if (ctx == null || zipFile == null || !zipFile.exists()) return 0;
        File tmpDir = new File(getVaultRoot(ctx), "restore_tmp_" + System.currentTimeMillis());
        try {
            tmpDir.mkdirs();
            String canonicalTmp = tmpDir.getCanonicalPath();
            try (ZipInputStream zis = new ZipInputStream(new BufferedInputStream(new FileInputStream(zipFile)))) {
                ZipEntry entry;
                byte[] buf = new byte[16384];
                long totalExtractedBytes = 0L;
                final long maxExtractedBytes = 150L * 1024L * 1024L;
                while ((entry = zis.getNextEntry()) != null) {
                    if (entry.isDirectory()) continue;
                    File dest = new File(tmpDir, entry.getName());
                    if (!dest.getCanonicalPath().startsWith(canonicalTmp + File.separator)) {
                        continue; // Guard against Zip Slip
                    }
                    if (dest.getParentFile() != null) dest.getParentFile().mkdirs();
                    try (BufferedOutputStream out = new BufferedOutputStream(new FileOutputStream(dest))) {
                        int n;
                        while ((n = zis.read(buf)) > 0) {
                            totalExtractedBytes += n;
                            if (totalExtractedBytes > maxExtractedBytes) {
                                throw new java.io.IOException("Vault backup exceeds 150 MB uncompressed limit");
                            }
                            out.write(buf, 0, n);
                        }
                    }
                    zis.closeEntry();
                }
            }

            File restoredIndex = new File(tmpDir, INDEX_FILE_NAME);
            int restoredCount = 0;
            if (restoredIndex.exists()) {
                List<AccountRecord> current = loadAccounts(ctx);
                JSONObject root = new JSONObject(readTextFile(restoredIndex));
                JSONArray arr = root.optJSONArray("accounts");
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject item = arr.optJSONObject(i);
                        if (item == null) continue;
                        AccountRecord rec = AccountRecord.fromJson(item);
                        if (TextUtils.isEmpty(rec.id) || !rec.id.matches("^[a-zA-Z0-9_-]{1,64}$")) continue;
                        File srcProfile = new File(new File(tmpDir, PROFILES_DIR_NAME), rec.id);
                        if (!srcProfile.exists()) continue;
                        if (!hasNonEmptyFileOrBak(new File(srcProfile, "files"), "tgnet.dat")
                                || !hasNonEmptyFileOrBak(new File(srcProfile, "prefs"), "userconfing.xml")) {
                            continue;
                        }
                        AccountRecord existingById = findById(current, rec.id);
                        if (existingById != null) {
                            if (existingById.activeSlot < 0 && !hasValidSleepingSession(ctx, existingById.id)) {
                                File dstProfile = getProfileDir(ctx, existingById.id);
                                deleteRecursive(dstProfile);
                                moveFileOrDir(srcProfile, dstProfile);
                                restoredCount++;
                            }
                            continue;
                        }
                        AccountRecord existingByUid = rec.userId > 0 ? findByUserId(current, rec.userId) : null;
                        if (existingByUid != null) {
                            if (existingByUid.activeSlot < 0 && !hasValidSleepingSession(ctx, existingByUid.id)) {
                                File dstProfile = getProfileDir(ctx, existingByUid.id);
                                deleteRecursive(dstProfile);
                                moveFileOrDir(srcProfile, dstProfile);
                                restoredCount++;
                            }
                            continue;
                        }
                        rec.activeSlot = -1; // Always import safely as sleeping (0 MB RAM)
                        File dstProfile = getProfileDir(ctx, rec.id);
                        deleteRecursive(dstProfile);
                        moveFileOrDir(srcProfile, dstProfile);
                        current.add(rec);
                        restoredCount++;
                    }
                    if (restoredCount > 0) {
                        saveAccounts(ctx, current);
                    }
                }
            }
            return restoredCount;
        } catch (Exception e) {
            FileLog.e(e);
            return 0;
        } finally {
            deleteRecursive(tmpDir);
        }
    }

    private static boolean isSkippableBackupDbFile(String name) {
        if (name == null) return false;
        String l = name.toLowerCase(Locale.US);
        return l.startsWith("cache4.db") || l.startsWith("file_paths.db")
                || l.startsWith("stories") || l.startsWith("localstorage.db");
    }

    private static void addDirToZip(ZipOutputStream zos, File dir, String prefix, boolean skipCacheDbs) throws Exception {
        addDirToZip(zos, dir, prefix, skipCacheDbs, 0);
    }

    private static void addDirToZip(ZipOutputStream zos, File dir, String prefix, boolean skipCacheDbs, int depth) throws Exception {
        if (depth > 16) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File c : children) {
            if (c.isDirectory()) {
                if (skipCacheDbs && "stories".equalsIgnoreCase(c.getName())) continue;
                addDirToZip(zos, c, prefix + "/" + c.getName(), skipCacheDbs, depth + 1);
            } else {
                if (skipCacheDbs && isSkippableBackupDbFile(c.getName())) continue;
                addFileToZip(zos, c, prefix + "/" + c.getName());
            }
        }
    }

    private static void addFileToZip(ZipOutputStream zos, File file, String entryName) throws Exception {
        zos.putNextEntry(new ZipEntry(entryName));
        try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                zos.write(buf, 0, n);
            }
        }
        zos.closeEntry();
    }
}
