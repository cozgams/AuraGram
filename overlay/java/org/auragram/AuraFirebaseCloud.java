package org.auragram;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.text.TextUtils;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.SQLite.SQLiteCursor;
import org.telegram.SQLite.SQLiteDatabase;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.MessagesStorage;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.NativeByteBuffer;
import org.telegram.tgnet.TLRPC;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Firebase Auth (Email/Password + Google Sign-In) & Encrypted Cloud Firestore Vault Sync
 * targeting the user's Firebase project (aaa-aura) via official Firebase REST APIs.
 * Zero extra heavy SDK bloat; 100% Spark Free Plan compatible.
 */
public final class AuraFirebaseCloud {

    private static final String PREFS = "auragram_firebase_cloud";
    private static final String KEY_UID = "uid";
    private static final String KEY_EMAIL = "email";
    private static final String KEY_ID_TOKEN = "id_token";
    private static final String KEY_REFRESH_TOKEN = "refresh_token";
    private static final String KEY_TOKEN_EXPIRY = "token_expiry";
    private static final String KEY_LAST_SYNC_MS = "last_sync_ms";
    private static final String KEY_AUTO_SYNC = "auto_sync";
    private static final String KEY_CLOUD_COUNT = "cloud_account_count";
    private static final String KEY_AUTO_VAULT_BACKUP = "auto_vault_backup";
    private static final String KEY_AUTO_BACKUP_CHARGING = "auto_backup_charging_only";
    private static final String KEY_LAST_VAULT_BACKUP_MS = "last_vault_backup_ms";
    public static final int JOB_ID_AUTO_BACKUP = 9429;

    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "AuraCloudIo");
        t.setDaemon(true);
        return t;
    });
    private static final ExecutorService LIGHT_EXEC = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "AuraCloudLight");
        t.setDaemon(true);
        return t;
    });

    private static String optJsonStr(JSONObject o, String key, String def) {
        if (o == null || !o.has(key) || o.isNull(key)) return def;
        String v = o.optString(key, def);
        return v != null ? v : def;
    }
    private static final AtomicBoolean FULL_SYNC_IN_PROGRESS = new AtomicBoolean(false);
    private static Runnable pendingAutoSyncRunnable;

    public interface CloudCallback {
        void onComplete(boolean success, String message);
    }

    private AuraFirebaseCloud() {
    }

    private static SharedPreferences prefs(Context ctx) {
        Context app = ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
        if (app == null) {
            throw new IllegalStateException("Application context unavailable");
        }
        return app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static String capStr(String s, int maxLen) {
        if (s == null) return "";
        return s.length() <= maxLen ? s : s.substring(0, maxLen);
    }

    public static String getFirebaseApiKey(Context ctx) {
        try {
            int resId = ctx.getResources().getIdentifier("google_api_key", "string", ctx.getPackageName());
            if (resId != 0) {
                return ctx.getString(resId);
            }
        } catch (Throwable ignore) {
        }
        return "";
    }

    public static String getFirebaseProjectId(Context ctx) {
        try {
            int resId = ctx.getResources().getIdentifier("project_id", "string", ctx.getPackageName());
            if (resId != 0) {
                return ctx.getString(resId);
            }
        } catch (Throwable ignore) {
        }
        return "aaa-aura";
    }

    public static boolean isSignedIn(Context ctx) {
        SharedPreferences p = prefs(ctx);
        return !TextUtils.isEmpty(p.getString(KEY_UID, "")) && !TextUtils.isEmpty(p.getString(KEY_REFRESH_TOKEN, ""));
    }

    public static String getSignedInEmail(Context ctx) {
        return prefs(ctx).getString(KEY_EMAIL, "");
    }

    public static String getSignedInUid(Context ctx) {
        return prefs(ctx).getString(KEY_UID, "");
    }

    public static long getLastSyncMs(Context ctx) {
        return prefs(ctx).getLong(KEY_LAST_SYNC_MS, 0L);
    }

    public static long getLastVaultBackupMs(Context ctx) {
        return prefs(ctx).getLong(KEY_LAST_VAULT_BACKUP_MS, 0L);
    }

    public static int getLastCloudAccountCount(Context ctx) {
        return prefs(ctx).getInt(KEY_CLOUD_COUNT, -1);
    }

    public static boolean isAutoSyncEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_AUTO_SYNC, false);
    }

    public static void setAutoSyncEnabled(Context ctx, boolean enabled) {
        prefs(ctx).edit().putBoolean(KEY_AUTO_SYNC, enabled).apply();
        if (enabled) {
            scheduleAutoSyncSettings(ctx);
        }
    }

    public static boolean isAutoVaultBackupEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_AUTO_VAULT_BACKUP, false);
    }

    public static void setAutoVaultBackupEnabled(Context ctx, boolean enabled) {
        prefs(ctx).edit().putBoolean(KEY_AUTO_VAULT_BACKUP, enabled).apply();
        scheduleAutoBackupJob(ctx);
    }

    public static boolean isAutoBackupChargingOnly(Context ctx) {
        return prefs(ctx).getBoolean(KEY_AUTO_BACKUP_CHARGING, false);
    }

    public static void setAutoBackupChargingOnly(Context ctx, boolean enabled) {
        prefs(ctx).edit().putBoolean(KEY_AUTO_BACKUP_CHARGING, enabled).apply();
        scheduleAutoBackupJob(ctx);
    }

    /**
     * Schedules a 24h periodic unmetered Wi-Fi JobScheduler backup of encrypted Vault + Settings + AI.
     */
    public static void scheduleAutoBackupJob(Context ctx) {
        if (ctx == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) return;
        Context app = ctx.getApplicationContext();
        try {
            JobScheduler js = (JobScheduler) app.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null) return;
            if (!isAutoVaultBackupEnabled(app) || !isSignedIn(app)) {
                js.cancel(JOB_ID_AUTO_BACKUP);
                return;
            }
            ComponentName cn = new ComponentName(app, AuraAutoBackupJobService.class);
            long intervalMs = 24L * 3600L * 1000L;
            boolean chargingOnly = isAutoBackupChargingOnly(app);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                JobInfo existing = js.getPendingJob(JOB_ID_AUTO_BACKUP);
                if (existing != null && existing.isRequireCharging() == chargingOnly) {
                    return;
                }
            }
            JobInfo.Builder b = new JobInfo.Builder(JOB_ID_AUTO_BACKUP, cn)
                    .setPeriodic(intervalMs)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                    .setRequiresCharging(chargingOnly);
            try {
                b.setPersisted(true);
                js.schedule(b.build());
            } catch (Throwable permFallback) {
                JobInfo.Builder fb = new JobInfo.Builder(JOB_ID_AUTO_BACKUP, cn)
                        .setPeriodic(intervalMs)
                        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                        .setRequiresCharging(chargingOnly);
                js.schedule(fb.build());
            }
        } catch (Throwable ignore) {
        }
    }

    /**
     * Debounced background settings auto-sync whenever Auto Sync is enabled.
     */
    public static void scheduleAutoSyncSettings(Context ctx) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext();
        if (!isSignedIn(app) || !isAutoSyncEnabled(app)) return;
        AndroidUtilities.runOnUIThread(() -> {
            if (pendingAutoSyncRunnable != null) {
                AndroidUtilities.cancelRunOnUIThread(pendingAutoSyncRunnable);
            }
            pendingAutoSyncRunnable = () -> EXEC.execute(() -> {
                try {
                    String token = ensureFreshIdToken(app);
                    String uid = getSignedInUid(app);
                    String projectId = getFirebaseProjectId(app);
                    syncSettingsInternal(app, token, uid, projectId);
                    prefs(app).edit().putLong(KEY_LAST_SYNC_MS, System.currentTimeMillis()).apply();
                } catch (Throwable ignore) {
                }
            });
            AndroidUtilities.runOnUIThread(pendingAutoSyncRunnable, 5000L);
        });
    }

    public static void signOut(Context ctx) {
        prefs(ctx).edit()
                .remove(KEY_UID)
                .remove(KEY_EMAIL)
                .remove(KEY_ID_TOKEN)
                .remove(KEY_REFRESH_TOKEN)
                .remove(KEY_TOKEN_EXPIRY)
                .remove(KEY_LAST_SYNC_MS)
                .remove(KEY_LAST_VAULT_BACKUP_MS)
                .remove(KEY_CLOUD_COUNT)
                .apply();
        scheduleAutoBackupJob(ctx);
    }

    public static void signUpWithEmail(Context ctx, String email, String password, CloudCallback cb) {
        authWithEmail(ctx, "signUp", email, password, cb);
    }

    public static void signInWithEmail(Context ctx, String email, String password, CloudCallback cb) {
        authWithEmail(ctx, "signInWithPassword", email, password, cb);
    }

    public static void sendPasswordResetEmail(Context ctx, String email, CloudCallback cb) {
        final Context app = ctx.getApplicationContext();
        LIGHT_EXEC.execute(() -> {
            try {
                if (TextUtils.isEmpty(email) || !email.contains("@")) {
                    post(cb, false, "Enter a valid email address");
                    return;
                }
                String apiKey = getFirebaseApiKey(app);
                if (TextUtils.isEmpty(apiKey)) {
                    post(cb, false, "Firebase API key not found in google-services.json");
                    return;
                }
                String url = "https://identitytoolkit.googleapis.com/v1/accounts:sendOobCode?key=" + URLEncoder.encode(apiKey, "UTF-8");
                JSONObject body = new JSONObject();
                body.put("requestType", "PASSWORD_RESET");
                body.put("email", email.trim());
                HttpResult res = httpJson("POST", url, null, body.toString());
                if (res.code >= 200 && res.code < 300) {
                    post(cb, true, "Password reset email sent to " + email.trim());
                } else {
                    post(cb, false, parseFirebaseError(res.body, "Could not send reset email (" + res.code + ")"));
                }
            } catch (Throwable e) {
                FileLog.e(e);
                post(cb, false, "Could not send reset email: " + AuraUiHelper.friendlyNetworkError(e, "Please try again."));
            }
        });
    }

    public static String getLastBackupSummary(Context ctx) {
        if (ctx == null) return "0 items";
        int accts = AuraVaultManager.loadAccounts(ctx).size();
        int keys = AuraAiKeyRouter.getEnabledCount(ctx);
        int mcps = AuraMcpClient.countEnabledServers(ctx);
        int skills = AuraAiWorkspace.listSkillFiles(ctx).size();
        int bookmarks = AuraWebAppHelper.loadBookmarks(ctx).size();
        return accts + " acct · " + keys + " key · " + mcps + " MCP · " + skills + " skill · " + bookmarks + " bookmark";
    }

    private static void authWithEmail(Context ctx, String endpoint, String email, String password, CloudCallback cb) {
        final Context app = ctx.getApplicationContext();
        LIGHT_EXEC.execute(() -> {
            try {
                String apiKey = getFirebaseApiKey(app);
                if (TextUtils.isEmpty(apiKey)) {
                    post(cb, false, "Firebase API key not found in google-services.json");
                    return;
                }
                String url = "https://identitytoolkit.googleapis.com/v1/accounts:" + endpoint + "?key=" + URLEncoder.encode(apiKey, "UTF-8");
                JSONObject body = new JSONObject();
                body.put("email", email.trim());
                body.put("password", password);
                body.put("returnSecureToken", true);

                HttpResult res = httpJson("POST", url, null, body.toString());
                if (res.code >= 200 && res.code < 300) {
                    JSONObject obj = new JSONObject(res.body);
                    saveAuthSession(app, obj);
                    post(cb, true, "Signed in as " + optJsonStr(obj, "email", email));
                } else {
                    post(cb, false, parseFirebaseError(res.body, "Authentication failed (" + res.code + ")"));
                }
            } catch (Throwable e) {
                FileLog.e(e);
                post(cb, false, AuraUiHelper.friendlyNetworkError(e, "Could not connect. Please try again."));
            }
        });
    }

    /**
     * Exchanges a Google Sign-In ID token for a Firebase Auth session.
     */
    public static void signInWithGoogleIdToken(Context ctx, String googleIdToken, CloudCallback cb) {
        final Context app = ctx.getApplicationContext();
        LIGHT_EXEC.execute(() -> {
            try {
                String apiKey = getFirebaseApiKey(app);
                if (TextUtils.isEmpty(apiKey)) {
                    post(cb, false, "Firebase API key not found in google-services.json");
                    return;
                }
                String url = "https://identitytoolkit.googleapis.com/v1/accounts:signInWithIdp?key=" + URLEncoder.encode(apiKey, "UTF-8");
                JSONObject body = new JSONObject();
                body.put("postBody", "id_token=" + URLEncoder.encode(googleIdToken, "UTF-8") + "&providerId=google.com");
                body.put("requestUri", "http://localhost");
                body.put("returnIdpCredential", true);
                body.put("returnSecureToken", true);

                HttpResult res = httpJson("POST", url, null, body.toString());
                if (res.code >= 200 && res.code < 300) {
                    JSONObject obj = new JSONObject(res.body);
                    saveAuthSession(app, obj);
                    post(cb, true, "Signed in with Google (" + optJsonStr(obj, "email", "") + ")");
                } else {
                    post(cb, false, parseFirebaseError(res.body, "Google Sign-In failed (" + res.code + ")"));
                }
            } catch (Throwable e) {
                FileLog.e(e);
                post(cb, false, "Google Sign-In failed: " + AuraUiHelper.friendlyNetworkError(e, "Please try again or use Email."));
            }
        });
    }

    private static final String FB_AUTH_KEY_ALIAS = "auragram_fb_auth_v2";

    private static void saveAuthSession(Context app, JSONObject obj) {
        long expiresIn = obj.optLong("expiresIn", 3600L);
        SharedPreferences p = prefs(app);
        // Clear old tokens first so switching users while KeyStore is locked can never pair a new UID with an old refresh token
        p.edit()
                .remove(KEY_ID_TOKEN)
                .remove(KEY_REFRESH_TOKEN)
                .putString(KEY_UID, optJsonStr(obj, "localId", ""))
                .putString(KEY_EMAIL, optJsonStr(obj, "email", ""))
                .putLong(KEY_TOKEN_EXPIRY, System.currentTimeMillis() + (expiresIn - 120L) * 1000L)
                .commit();
        AuraSecretStore.writePrefSecret(p, KEY_ID_TOKEN, FB_AUTH_KEY_ALIAS, optJsonStr(obj, "idToken", ""));
        AuraSecretStore.writePrefSecret(p, KEY_REFRESH_TOKEN, FB_AUTH_KEY_ALIAS, optJsonStr(obj, "refreshToken", ""));
        scheduleAutoBackupJob(app);
    }

    private static synchronized String ensureFreshIdToken(Context app) throws Exception {
        SharedPreferences p = prefs(app);
        String idToken = AuraSecretStore.readPrefSecret(p, KEY_ID_TOKEN, FB_AUTH_KEY_ALIAS);
        if (idToken == null) {
            throw new IllegalStateException("Secure storage temporarily locked. Please retry shortly.");
        }
        long expiry = p.getLong(KEY_TOKEN_EXPIRY, 0L);
        if (!TextUtils.isEmpty(idToken) && System.currentTimeMillis() < expiry) {
            return idToken;
        }
        String refresh = AuraSecretStore.readPrefSecret(p, KEY_REFRESH_TOKEN, FB_AUTH_KEY_ALIAS);
        if (refresh == null) {
            throw new IllegalStateException("Secure storage temporarily locked. Please retry shortly.");
        }
        String apiKey = getFirebaseApiKey(app);
        if (TextUtils.isEmpty(refresh) && p.contains(KEY_REFRESH_TOKEN)) {
            signOut(app);
            throw new IllegalStateException("Session expired. Please sign in again.");
        }
        if (TextUtils.isEmpty(refresh) || TextUtils.isEmpty(apiKey)) {
            throw new IllegalStateException("Please sign in to AuraGram Cloud first.");
        }
        String url = "https://securetoken.googleapis.com/v1/token?key=" + URLEncoder.encode(apiKey, "UTF-8");
        String form = "grant_type=refresh_token&refresh_token=" + URLEncoder.encode(refresh, "UTF-8");
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        int code;
        String resp;
        try {
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(12000);
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            conn.setRequestProperty("User-Agent", "AuraGram/45.7");
            try (OutputStream os = conn.getOutputStream()) {
                os.write(form.getBytes(StandardCharsets.UTF_8));
            }
            code = conn.getResponseCode();
            resp = readStream(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
        } finally {
            conn.disconnect();
        }
        if (code == 429 || code >= 500) {
            throw new IllegalStateException("Temporary Firebase auth server error (HTTP " + code + ").");
        }
        if (code < 200 || code >= 300) {
            throw new IllegalStateException("Session expired. Please sign in again.");
        }
        JSONObject o = new JSONObject(resp);
        String newToken = o.getString("id_token");
        long expiresIn = 3600L;
        try {
            expiresIn = Long.parseLong(optJsonStr(o, "expires_in", "3600"));
        } catch (Throwable ignore) {
        }
        String nextRefresh = o.isNull("refresh_token") ? "" : o.optString("refresh_token", "");
        AuraSecretStore.writePrefSecret(p, KEY_ID_TOKEN, FB_AUTH_KEY_ALIAS, newToken);
        AuraSecretStore.writePrefSecret(p, KEY_REFRESH_TOKEN, FB_AUTH_KEY_ALIAS, TextUtils.isEmpty(nextRefresh) ? refresh : nextRefresh);
        p.edit().putLong(KEY_TOKEN_EXPIRY, System.currentTimeMillis() + Math.max(60L, expiresIn - 120L) * 1000L).apply();
        return newToken;
    }

    /**
     * Encrypts and syncs all Telegram account sessions (active + sleeping, compact auth files only)
     * plus AuraGram settings to the user's private Firestore database under users/{uid}/...
     */
    public static void syncAllToCloud(Context ctx, CloudCallback cb) {
        final Context app = ctx.getApplicationContext();
        EXEC.execute(() -> {
            try {
                String summary = syncAllToCloudSync(app);
                post(cb, true, summary);
            } catch (Throwable e) {
                FileLog.e(e);
                post(cb, false, friendlyCloudError(e, "Cloud sync failed \u2014 please check your connection and retry."));
            }
        });
    }

    public static String syncAllToCloudSync(Context ctx) throws Exception {
        return syncAllToCloudSync(ctx, null);
    }

    public static String syncAllToCloudSync(Context ctx, AtomicBoolean cancelled) throws Exception {
        Context app = ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
        if (!isSignedIn(app)) {
            throw new Exception("Sign in to AuraGram Cloud first.");
        }
        if (!FULL_SYNC_IN_PROGRESS.compareAndSet(false, true)) {
            throw new Exception("Cloud sync already in progress.");
        }
        try {
            String token = ensureFreshIdToken(app);
            String uid = getSignedInUid(app);
            String projectId = getFirebaseProjectId(app);

            AuraVaultManager.syncActiveSlotsFromLive(app);
            List<AuraVaultManager.AccountRecord> accounts = AuraVaultManager.loadAccounts(app);
            int synced = 0;
            int failed = 0;
            String firstSyncErr = null;
            Set<String> syncedIds = new HashSet<>();
            long nowMs = System.currentTimeMillis();

            int skippedMissing = 0;
            for (AuraVaultManager.AccountRecord rec : accounts) {
                if (cancelled != null && cancelled.get()) {
                    throw new InterruptedException("Backup cancelled");
                }
                token = ensureFreshIdToken(app);
                byte[] rawZip = packCompactSessionBytes(app, rec);
                if (rawZip == null || rawZip.length == 0) {
                    skippedMissing++;
                    continue;
                }
                EncryptedBlob enc = encryptAesGcm(rawZip, uid);
                if (enc.cipherB64.length() > 750000) {
                    failed++;
                    continue; // Respect 1 MB Firestore doc limit
                }

                String safeId = capStr(rec.id, 64);
                JSONObject fields = new JSONObject();
                fields.put("id", fsString(safeId));
                fields.put("label", fsString(capStr(rec.label != null ? rec.label : "", 128)));
                fields.put("group", fsString(capStr(!TextUtils.isEmpty(rec.group) ? rec.group : AuraVaultManager.DEFAULT_GROUP, 64)));
                fields.put("displayName", fsString(capStr(rec.displayName != null ? rec.displayName : "", 128)));
                fields.put("username", fsString(capStr(rec.username != null ? rec.username : "", 64)));
                fields.put("phone", fsString(capStr(rec.phone != null ? rec.phone : "", 32)));
                fields.put("userId", fsInt(rec.userId));
                fields.put("pinned", fsBool(rec.pinned));
                fields.put("colorIndex", fsInt(Math.max(0, Math.min(100, rec.colorIndex))));
                fields.put("encryptedSession", fsString(enc.cipherB64));
                fields.put("salt", fsString(enc.saltB64));
                fields.put("iv", fsString(enc.ivB64));
                fields.put("updatedAt", fsInt(nowMs));
                fields.put("version", fsInt(1));

                JSONObject doc = new JSONObject();
                doc.put("fields", fields);

                String url = "https://firestore.googleapis.com/v1/projects/" + projectId
                        + "/databases/(default)/documents/users/" + uid + "/vault_accounts/" + URLEncoder.encode(safeId, "UTF-8");
                HttpResult res = httpJson("PATCH", url, token, doc.toString());
                if (res.code == 401) {
                    prefs(app).edit().remove(KEY_ID_TOKEN).apply();
                    token = ensureFreshIdToken(app);
                    res = httpJson("PATCH", url, token, doc.toString());
                }
                if (res.code >= 200 && res.code < 300) {
                    synced++;
                    syncedIds.add(rec.id);
                } else {
                    failed++;
                    if (firstSyncErr == null) {
                        firstSyncErr = parseFirebaseError(res.body, "HTTP " + res.code);
                    }
                }
            }
            if (!syncedIds.isEmpty()) {
                synchronized (AuraVaultManager.class) {
                    List<AuraVaultManager.AccountRecord> fresh = AuraVaultManager.loadAccounts(app);
                    for (AuraVaultManager.AccountRecord rec : fresh) {
                        if (syncedIds.contains(rec.id)) {
                            rec.cloudSyncedMs = nowMs;
                        }
                    }
                    AuraVaultManager.saveAccounts(app, fresh);
                }
            }

            syncSettingsInternal(app, token, uid, projectId);
            String aiNote = "";
            try {
                syncAiBackupInternal(app, token, uid, projectId);
            } catch (Throwable aiErr) {
                aiNote = " (AI sync note: " + friendlyCloudError(aiErr, "AI sync paused") + ")";
            }
            if (failed > 0 && firstSyncErr != null) {
                aiNote += " (first account error: " + firstSyncErr + ")";
            }
            if (skippedMissing > 0) {
                aiNote += " (" + skippedMissing + " skipped — missing session files)";
            }
            if (!(synced == 0 && failed > 0)) {
                SharedPreferences.Editor ed = prefs(app).edit().putLong(KEY_LAST_SYNC_MS, nowMs);
                if (failed == 0) {
                    ed.putLong(KEY_LAST_VAULT_BACKUP_MS, nowMs);
                }
                if (failed == 0 || synced > getLastCloudAccountCount(app)) {
                    ed.putInt(KEY_CLOUD_COUNT, synced);
                }
                ed.apply();
            } else {
                throw new java.io.IOException("Temporary backup failure" + (firstSyncErr != null ? (": " + firstSyncErr) : ""));
            }
            String extra = failed > 0 ? (" (" + failed + " failed/skipped)") : "";
            return "Synced " + synced + " account(s)" + extra + ", settings & AI backup" + aiNote;
        } finally {
            FULL_SYNC_IN_PROGRESS.set(false);
        }
    }

    /**
     * Restores all encrypted Telegram account sessions and AuraGram settings from Firebase Firestore.
     */
    public static void restoreAllFromCloud(Context ctx, CloudCallback cb) {
        final Context app = ctx.getApplicationContext();
        EXEC.execute(() -> {
            if (!FULL_SYNC_IN_PROGRESS.compareAndSet(false, true)) {
                post(cb, false, "Cloud sync/restore already in progress.");
                return;
            }
            try {
                String token = ensureFreshIdToken(app);
                String uid = getSignedInUid(app);
                String projectId = getFirebaseProjectId(app);

                List<AuraVaultManager.AccountRecord> initialLocal = AuraVaultManager.loadAccounts(app);
                List<AuraVaultManager.AccountRecord> newlyRestored = new ArrayList<>();
                int restored = 0;
                int totalCloudDocs = 0;
                String pageToken = null;

                do {
                    token = ensureFreshIdToken(app);
                    String url = "https://firestore.googleapis.com/v1/projects/" + projectId
                            + "/databases/(default)/documents/users/" + uid + "/vault_accounts?pageSize=15"
                            + (!TextUtils.isEmpty(pageToken) ? "&pageToken=" + URLEncoder.encode(pageToken, "UTF-8") : "");
                    HttpResult res = httpJsonAuthRetry(app, "GET", url, token, null);
                    if (res.code < 200 || res.code >= 300) {
                        post(cb, false, parseFirebaseError(res.body, "Restore failed (" + res.code + ")"));
                        return;
                    }

                    JSONObject root = new JSONObject(res.body);
                    JSONArray docs = root.optJSONArray("documents");
                    pageToken = root.isNull("nextPageToken") ? "" : root.optString("nextPageToken", "");

                    if (docs != null) {
                        totalCloudDocs += docs.length();
                        for (int i = 0; i < docs.length(); i++) {
                            JSONObject d = docs.optJSONObject(i);
                            if (d == null) continue;
                            JSONObject fields = d.optJSONObject("fields");
                            if (fields == null) continue;

                            String id = readFsString(fields, "id");
                            String encB64 = readFsString(fields, "encryptedSession");
                            String saltB64 = readFsString(fields, "salt");
                            String ivB64 = readFsString(fields, "iv");
                            if (TextUtils.isEmpty(id) || !id.matches("^[a-zA-Z0-9_-]{1,64}$") || TextUtils.isEmpty(encB64)) continue;
                            long cloudUid = readFsLong(fields, "userId");

                            AuraVaultManager.AccountRecord repairTarget = null;
                            boolean exists = false;
                            for (AuraVaultManager.AccountRecord existing : initialLocal) {
                                if (id.equals(existing.id) || (cloudUid > 0 && cloudUid == existing.userId)) {
                                    exists = true;
                                    if (existing.activeSlot < 0 && !AuraVaultManager.hasValidSleepingSession(app, existing.id)) {
                                        repairTarget = existing;
                                    }
                                    break;
                                }
                            }
                            if (!exists) {
                                for (AuraVaultManager.AccountRecord existing : newlyRestored) {
                                    if (id.equals(existing.id) || (cloudUid > 0 && cloudUid == existing.userId)) {
                                        exists = true;
                                        break;
                                    }
                                }
                            }
                            if (exists && repairTarget == null) continue;

                            try {
                                byte[] rawZip = decryptAesGcm(encB64, saltB64, ivB64, uid);
                                String targetVaultId = repairTarget != null ? repairTarget.id : id;
                                String restoredNote = unpackCompactSessionBytes(app, targetVaultId, rawZip);
                                if (repairTarget != null) {
                                    repairTarget.cloudSyncedMs = System.currentTimeMillis();
                                    if (!TextUtils.isEmpty(restoredNote) && TextUtils.isEmpty(repairTarget.note)) {
                                        repairTarget.note = restoredNote;
                                    }
                                    final String rId = repairTarget.id;
                                    final long rSync = repairTarget.cloudSyncedMs;
                                    synchronized (AuraVaultManager.class) {
                                        List<AuraVaultManager.AccountRecord> curList = AuraVaultManager.loadAccounts(app);
                                        for (AuraVaultManager.AccountRecord cRec : curList) {
                                            if (rId.equals(cRec.id)) {
                                                cRec.cloudSyncedMs = rSync;
                                                if (!TextUtils.isEmpty(restoredNote) && TextUtils.isEmpty(cRec.note)) {
                                                    cRec.note = restoredNote;
                                                }
                                                break;
                                            }
                                        }
                                        AuraVaultManager.saveAccounts(app, curList);
                                    }
                                    restored++;
                                    continue;
                                }

                                AuraVaultManager.AccountRecord rec = new AuraVaultManager.AccountRecord();
                                rec.id = id;
                                rec.label = readFsString(fields, "label");
                                rec.group = readFsString(fields, "group");
                                rec.note = restoredNote != null ? restoredNote : "";
                                rec.displayName = readFsString(fields, "displayName");
                                rec.username = readFsString(fields, "username");
                                rec.phone = readFsString(fields, "phone");
                                rec.userId = cloudUid;
                                rec.pinned = readFsBool(fields, "pinned");
                                rec.colorIndex = (int) readFsLong(fields, "colorIndex");
                                rec.activeSlot = -1; // Restore safely as sleeping (0 MB RAM)
                                rec.lastUsedMs = System.currentTimeMillis();
                                rec.createdMs = System.currentTimeMillis();
                                rec.cloudSyncedMs = System.currentTimeMillis();
                                newlyRestored.add(rec);
                                restored++;
                            } catch (Throwable docErr) {
                                FileLog.e(docErr);
                            }
                        }
                    }
                } while (!TextUtils.isEmpty(pageToken));

                if (!newlyRestored.isEmpty()) {
                    synchronized (AuraVaultManager.class) {
                        List<AuraVaultManager.AccountRecord> latest = AuraVaultManager.loadAccounts(app);
                        for (AuraVaultManager.AccountRecord nr : newlyRestored) {
                            boolean existsNow = false;
                            for (AuraVaultManager.AccountRecord cur : latest) {
                                if (nr.id.equals(cur.id) || (nr.userId > 0 && nr.userId == cur.userId)) {
                                    existsNow = true;
                                    break;
                                }
                            }
                            if (!existsNow) latest.add(nr);
                        }
                        AuraVaultManager.saveAccounts(app, latest);
                    }
                }

                token = ensureFreshIdToken(app);
                restoreSettingsInternal(app, token, uid, projectId);
                String aiNote = "";
                try {
                    restoreAiBackupInternal(app, token, uid, projectId);
                } catch (Throwable aiErr) {
                    aiNote = " (AI restore note: " + friendlyCloudError(aiErr, "AI restore skipped") + ")";
                }
                prefs(app).edit()
                        .putLong(KEY_LAST_SYNC_MS, System.currentTimeMillis())
                        .putInt(KEY_CLOUD_COUNT, totalCloudDocs)
                        .apply();
                post(cb, true, "Restored " + restored + " new account(s) (" + totalCloudDocs + " in Cloud), settings & AI" + aiNote);
            } catch (Throwable e) {
                FileLog.e(e);
                post(cb, false, friendlyCloudError(e, "Cloud restore failed"));
            } finally {
                FULL_SYNC_IN_PROGRESS.set(false);
            }
        });
    }

    /**
     * Encrypts and backs up all Aura AI config (API Keys, Router, MCP Servers, Skills,
     * Plugins, Loops, Persona, MEMORY.md & USER.md) using AES-256-GCM to Firebase Firestore.
     */
    public static void syncAiBackupToCloud(Context ctx, CloudCallback cb) {
        final Context app = ctx.getApplicationContext();
        EXEC.execute(() -> {
            try {
                if (!isSignedIn(app)) {
                    post(cb, false, "Sign in to AuraGram Cloud first.");
                    return;
                }
                String token = ensureFreshIdToken(app);
                String uid = getSignedInUid(app);
                String projectId = getFirebaseProjectId(app);
                String summary = syncAiBackupInternal(app, token, uid, projectId);
                post(cb, true, summary);
            } catch (Throwable e) {
                FileLog.e(e);
                post(cb, false, friendlyCloudError(e, "AI cloud backup failed"));
            }
        });
    }

    public static void restoreAiBackupFromCloud(Context ctx, CloudCallback cb) {
        final Context app = ctx.getApplicationContext();
        EXEC.execute(() -> {
            try {
                if (!isSignedIn(app)) {
                    post(cb, false, "Sign in to AuraGram Cloud first.");
                    return;
                }
                String token = ensureFreshIdToken(app);
                String uid = getSignedInUid(app);
                String projectId = getFirebaseProjectId(app);
                String summary = restoreAiBackupInternal(app, token, uid, projectId);
                post(cb, true, summary);
            } catch (Throwable e) {
                FileLog.e(e);
                post(cb, false, friendlyCloudError(e, "AI cloud restore failed"));
            }
        });
    }

    private static String friendlyCloudError(Throwable e, String fallback) {
        Throwable cur = e;
        while (cur != null) {
            if (cur instanceof javax.crypto.AEADBadTagException
                    || cur instanceof javax.crypto.BadPaddingException) {
                return "Wrong passphrase or corrupted backup \u2014 check your password and try again.";
            }
            cur = cur.getCause();
        }
        if (e != null) {
            String msg = e.getMessage();
            if (!TextUtils.isEmpty(msg)
                    && (msg.startsWith("Sign in ")
                    || msg.startsWith("Please sign in ")
                    || msg.startsWith("Session expired")
                    || msg.startsWith("Secure storage")
                    || msg.startsWith("Temporary Firebase")
                    || msg.startsWith("AI backup exceeds")
                    || msg.startsWith("Missing workspace chunk")
                    || msg.startsWith("Cloud sync already")
                    || msg.startsWith("Access denied")
                    || msg.startsWith("Cloud daily limit")
                    || msg.startsWith("Too many attempts")
                    || msg.startsWith("An account already")
                    || msg.startsWith("Password is too weak")
                    || msg.startsWith("This account has been disabled")
                    || msg.startsWith("This sign-in method")
                    || msg.startsWith("Backup exceeds")
                    || msg.startsWith("Wrong ")
                    || msg.startsWith("No ")
                    || msg.startsWith("Encrypted workspace exceeds")
                    || msg.startsWith("Backup too large")
                    || msg.startsWith("Firebase ")
                    || msg.startsWith("Incorrect ")
                    || msg.startsWith("Invalid "))) {
                return msg;
            }
        }
        return AuraUiHelper.friendlyNetworkError(e, fallback);
    }

    private static JSONObject buildAiBackupBundleJson(Context app) throws Exception {
        // Guard against uploading blank data to Firestore if AndroidKeyStore is transiently locked!
        SharedPreferences aiP = app.getSharedPreferences("auragram_ai_keys", Context.MODE_PRIVATE);
        SharedPreferences mcpP = app.getSharedPreferences("auragram_mcp_servers", Context.MODE_PRIVATE);
        SharedPreferences wsP = app.getSharedPreferences("auragram_ai_workspace", Context.MODE_PRIVATE);
        SharedPreferences plugP = app.getSharedPreferences("auragram_builtin_plugins", Context.MODE_PRIVATE);
        SharedPreferences vpsP = app.getSharedPreferences("auragram_vps_manager", Context.MODE_PRIVATE);
        SharedPreferences cbP = app.getSharedPreferences("auragram_cloud_browser", Context.MODE_PRIVATE);
        SharedPreferences cnP = app.getSharedPreferences("auragram_compute_nodes", Context.MODE_PRIVATE);
        if (AuraSecretStore.isSecretUnreadable(aiP, "entries_json_v1", "auragram_ai_aes_v2")
                || AuraSecretStore.isSecretUnreadable(aiP, "ai_gateway_token", "auragram_ai_aes_v2")
                || AuraSecretStore.isSecretUnreadable(mcpP, "servers_v1", "auragram_mcp_aes_v2")
                || AuraSecretStore.isSecretUnreadable(wsP, "custom_plugins_v1", "auragram_ws_aes_v2")
                || AuraSecretStore.isSecretUnreadable(wsP, "remote_bridge_token", "auragram_ws_aes_v2")
                || AuraSecretStore.isSecretUnreadable(wsP, "e2b_api_key", "auragram_ws_aes_v2")
                || AuraSecretStore.isSecretUnreadable(wsP, "modal_sandbox_token", "auragram_ws_aes_v2")
                || AuraSecretStore.isSecretUnreadable(plugP, "github_optional_pat", "auragram_plug_aes_v2")
                || AuraSecretStore.isSecretUnreadable(plugP, "tavily_api_key", "auragram_plug_aes_v2")
                || AuraSecretStore.isSecretUnreadable(plugP, "jina_api_key", "auragram_plug_aes_v2")
                || AuraSecretStore.isSecretUnreadable(plugP, "brave_api_key", "auragram_plug_aes_v2")
                || AuraSecretStore.isSecretUnreadable(plugP, "onlinecompiler_api_key", "auragram_plug_aes_v2")
                || AuraSecretStore.isSecretUnreadable(vpsP, "profiles_enc_v1", "auragram_vps_aes_v2")
                || AuraSecretStore.isSecretUnreadable(cbP, "enc_kernel_key", "auragram_cb_aes_v2")
                || AuraSecretStore.isSecretUnreadable(cbP, "enc_steel_key", "auragram_cb_aes_v2")
                || AuraSecretStore.isSecretUnreadable(cbP, "enc_hyper_key", "auragram_cb_aes_v2")
                || AuraSecretStore.isSecretUnreadable(cnP, "node_token_v1", "auragram_node_aes_v2")) {
            throw new IllegalStateException("Secure storage temporarily locked — skipped AI backup to protect cloud data.");
        }

        JSONObject bundle = new JSONObject();
        // 1. API Keys & Routing Mode
        JSONArray keysArr = new JSONArray();
        List<AuraAiKeyRouter.KeyEntry> keys = AuraAiKeyRouter.loadKeys(app);
        for (AuraAiKeyRouter.KeyEntry k : keys) keysArr.put(k.toJson());
        bundle.put("keys", keysArr);
        bundle.put("routingMode", AuraAiKeyRouter.getRoutingMode(app));

        // 2. MCP Servers
        JSONArray mcpArr = new JSONArray();
        List<AuraMcpClient.McpServer> mcps = AuraMcpClient.loadServers(app);
        for (AuraMcpClient.McpServer m : mcps) mcpArr.put(m.toJson());
        bundle.put("mcps", mcpArr);

        // 3. Plugins, Loops, Remote Bridge, Cloud Sandboxes & Persona
        JSONArray plugArr = new JSONArray();
        for (AuraAiWorkspace.CustomPlugin p : AuraAiWorkspace.loadCustomPlugins(app)) plugArr.put(p.toJson());
        bundle.put("plugins", plugArr);
        JSONArray loopArr = new JSONArray();
        for (AuraAiWorkspace.LoopTask l : AuraAiWorkspace.loadLoops(app)) {
            JSONObject lo = l.toJson();
            lo.remove("lastRunOutput");
            loopArr.put(lo);
        }
        bundle.put("loops", loopArr);
        bundle.put("workflows", AuraWorkflowManager.exportJson(app));
        bundle.put("triggers", AuraTriggerEngine.exportJson(app));
        bundle.put("remoteBridgeUrl", AuraAiWorkspace.getRemoteBridgeUrl(app));
        bundle.put("remoteBridgeToken", AuraAiWorkspace.getRemoteBridgeToken(app));
        bundle.put("e2bApiKey", AuraAiWorkspace.getE2bApiKey(app));
        bundle.put("modalSandboxUrl", AuraAiWorkspace.getModalSandboxUrl(app));
        bundle.put("modalSandboxToken", AuraAiWorkspace.getModalSandboxToken(app));
        bundle.put("remoteMcpCloudflareUrl", AuraRemoteControl.getCloudflareUrl(app));
        bundle.put("remoteFullControl", AuraRemoteControl.isFullControl(app));
        bundle.put("remoteEnableLocal", AuraRemoteControl.isLocalEnabled(app));
        bundle.put("remoteEnableCf", AuraRemoteControl.isCloudflareEnabled(app));
        bundle.put("remoteAutoOffMin", AuraRemoteControl.getAutoOffMinutes(app));
        bundle.put("aiGatewayUrl", AuraAiKeyRouter.getAiGatewayUrl(app));
        bundle.put("hubGatewayUrl", AuraAiKeyRouter.getHubGatewayUrl(app));
        bundle.put("aiGatewayToken", AuraAiKeyRouter.getOrCreateAiGatewayToken(app));
        bundle.put("customPersona", AuraAiAgent.getCustomPersona(app));
        bundle.put("aiMode", AuraAiAgent.getMode(app));
        bundle.put("fullAccess", AuraAiAgent.isFullAccess(app));
        bundle.put("protectSecrets", AuraAiAgent.isProtectSecrets(app));
        bundle.put("maxSteps", AuraAiAgent.getMaxSteps(app));
        bundle.put("autoCompact", AuraAiAgent.isAutoCompact(app));
        bundle.put("teamMode", AuraAiTeam.getTeamMode(app));
        bundle.put("builtinPlugins", AuraBuiltInPlugins.exportSettingsJson(app));
        bundle.put("monitorAuto", AuraVaultMonitor.isAutoMonitorEnabled(app));
        bundle.put("monitorIdleWarnDays", AuraVaultMonitor.getIdleWarnDays(app));
        bundle.put("monitorIntervalHrs", AuraVaultMonitor.getScanIntervalHours(app));
        bundle.put("monitorAutoClean", AuraVaultMonitor.isAutoCleanSleepingCacheEnabled(app));
        bundle.put("vaultLockSlotOne", AuraVaultManager.isSlotOneLocked(app));
        bundle.put("vaultDailyResetUtc", AuraVaultManager.isDailyResetUtc(app));
        // VPS profiles, Cloud Browser config/keys, and Compute Node token (keeps remoteMcpToken isolated per device!)
        JSONArray vpsArr = new JSONArray();
        for (AuraVpsManager.VpsProfile vp : AuraVpsManager.loadProfiles(app)) {
            JSONObject vo = vp.toJson();
            if (optJsonStr(vo, "secret", "").length() > 8192) vo.put("secret", "");
            vpsArr.put(vo);
        }
        bundle.put("vpsProfiles", vpsArr);
        bundle.put("vpsDefaultId", AuraVpsManager.getDefaultProfileId(app));
        JSONObject cbObj = new JSONObject();
        cbObj.put("engineMode", AuraCloudBrowserEngine.getEngineMode(app));
        cbObj.put("desktopMode", AuraCloudBrowserEngine.isDesktopMode(app));
        cbObj.put("selfSteelUrl", AuraCloudBrowserEngine.getSelfHostedSteelUrl(app));
        cbObj.put("kernelKey", AuraCloudBrowserEngine.getProviderKey(app, AuraCloudBrowserEngine.ENGINE_KERNEL));
        cbObj.put("steelKey", AuraCloudBrowserEngine.getProviderKey(app, AuraCloudBrowserEngine.ENGINE_STEEL));
        cbObj.put("hyperKey", AuraCloudBrowserEngine.getProviderKey(app, AuraCloudBrowserEngine.ENGINE_HYPERBROWSER));
        bundle.put("cloudBrowser", cbObj);
        String nodeTok = AuraComputeNodeManager.getOrCreateNodeToken(app);
        if (!TextUtils.isEmpty(nodeTok)) {
            bundle.put("computeNodeToken", nodeTok);
        }
        JSONArray bmArr = new JSONArray();
        for (AuraWebAppHelper.BookmarkEntry b : AuraWebAppHelper.loadBookmarks(app)) {
            bmArr.put(new JSONObject().put("title", b.title).put("url", b.url));
        }
        bundle.put("miniAppBookmarks", bmArr);
        JSONArray rtArr = new JSONArray();
        for (AuraWebAppHelper.RoutineBot rb : AuraWebAppHelper.loadRoutineBots(app)) {
            rtArr.put(new JSONObject().put("title", rb.title).put("url", rb.url));
        }
        bundle.put("routineBots", rtArr);

        // 4. Hermes Memory & Skills (bounded cleanly to keep encrypted bundle compact)
        File wsRoot = AuraAiWorkspace.getRoot(app);
        File memFile = new File(wsRoot, "memory/MEMORY.md");
        String memMd = memFile.isFile() ? AuraAiWorkspace.readTextRaw(memFile, 8192) : "";
        File usrFile = new File(wsRoot, "memory/USER.md");
        String usrMd = usrFile.isFile() ? AuraAiWorkspace.readTextRaw(usrFile, 8192) : "";
        bundle.put("memoryMd", memMd);
        bundle.put("userMd", usrMd);
        JSONObject skillsObj = new JSONObject();
        JSONArray disabledSkillsArr = new JSONArray();
        for (File sf : AuraAiWorkspace.listSkillFiles(app)) {
            String txt = AuraAiWorkspace.readTextRaw(sf, 4096);
            skillsObj.put(sf.getName(), txt);
            if (!AuraAiWorkspace.isSkillEnabled(app, sf.getName())) {
                disabledSkillsArr.put(sf.getName());
            }
        }
        bundle.put("skills", skillsObj);
        bundle.put("disabledSkills", disabledSkillsArr);
        return bundle;
    }

    private static String applyAiBackupBundleJson(Context app, JSONObject bundle) throws Exception {
        // 1. Restore API Keys
        JSONArray keysArr = bundle.optJSONArray("keys");
        int kCount = 0;
        if (keysArr != null) {
            List<AuraAiKeyRouter.KeyEntry> keys = new ArrayList<>();
            for (int i = 0; i < keysArr.length(); i++) {
                JSONObject item = keysArr.optJSONObject(i);
                if (item != null) keys.add(AuraAiKeyRouter.KeyEntry.fromJson(item));
            }
            AuraAiKeyRouter.saveKeys(app, keys);
            kCount = keys.size();
        }
        if (bundle.has("routingMode")) AuraAiKeyRouter.setRoutingMode(app, bundle.optInt("routingMode", 0));

        // 2. Restore MCP Servers
        JSONArray mcpArr = bundle.optJSONArray("mcps");
        int mCount = 0;
        if (mcpArr != null) {
            List<AuraMcpClient.McpServer> mcps = new ArrayList<>();
            for (int i = 0; i < mcpArr.length(); i++) {
                JSONObject item = mcpArr.optJSONObject(i);
                if (item != null) mcps.add(AuraMcpClient.McpServer.fromJson(item));
            }
            AuraMcpClient.saveServers(app, mcps);
            mCount = mcps.size();
        }

        // 3. Restore Plugins, Loops, Bridge, Sandboxes & Persona (keeps per-device remoteMcpToken isolated!)
        JSONArray plugArr = bundle.optJSONArray("plugins");
        if (plugArr != null) {
            List<AuraAiWorkspace.CustomPlugin> plugs = new ArrayList<>();
            for (int i = 0; i < plugArr.length(); i++) {
                JSONObject item = plugArr.optJSONObject(i);
                if (item != null) plugs.add(AuraAiWorkspace.CustomPlugin.fromJson(item));
            }
            AuraAiWorkspace.saveCustomPlugins(app, plugs);
        }
        JSONArray loopArr = bundle.optJSONArray("loops");
        if (loopArr != null) {
            List<AuraAiWorkspace.LoopTask> loops = new ArrayList<>();
            for (int i = 0; i < loopArr.length(); i++) {
                JSONObject item = loopArr.optJSONObject(i);
                if (item != null) loops.add(AuraAiWorkspace.LoopTask.fromJson(item));
            }
            AuraAiWorkspace.saveLoops(app, loops);
            AuraAiWorkspace.syncLoopSchedule(app);
        }
        JSONArray wfArr = bundle.optJSONArray("workflows");
        if (wfArr != null) {
            AuraWorkflowManager.importJson(app, wfArr);
        }
        JSONArray trArr = bundle.optJSONArray("triggers");
        if (trArr != null) {
            AuraTriggerEngine.importJson(app, trArr);
        }
        if (bundle.has("remoteBridgeUrl")) {
            AuraAiWorkspace.setRemoteBridge(app, optJsonStr(bundle, "remoteBridgeUrl", ""), optJsonStr(bundle, "remoteBridgeToken", ""));
        }
        if (bundle.has("e2bApiKey")) {
            AuraAiWorkspace.setE2bApiKey(app, optJsonStr(bundle, "e2bApiKey", ""));
        }
        if (bundle.has("modalSandboxUrl")) {
            AuraAiWorkspace.setModalSandbox(app, optJsonStr(bundle, "modalSandboxUrl", ""), optJsonStr(bundle, "modalSandboxToken", ""));
        }
        if (bundle.has("remoteMcpCloudflareUrl")) {
            AuraRemoteControl.setCloudflareUrl(app, optJsonStr(bundle, "remoteMcpCloudflareUrl", ""));
        }
        if (bundle.has("remoteFullControl")) AuraRemoteControl.setFullControl(app, bundle.optBoolean("remoteFullControl", true));
        if (bundle.has("remoteEnableLocal")) AuraRemoteControl.setLocalEnabled(app, bundle.optBoolean("remoteEnableLocal", true));
        if (bundle.has("remoteEnableCf")) AuraRemoteControl.setCloudflareEnabled(app, bundle.optBoolean("remoteEnableCf", true));
        if (bundle.has("remoteAutoOffMin")) AuraRemoteControl.setAutoOffMinutes(app, bundle.optInt("remoteAutoOffMin", 120));
        if (bundle.has("aiGatewayUrl")) {
            AuraAiKeyRouter.setAiGatewayUrl(app, optJsonStr(bundle, "aiGatewayUrl", ""));
        }
        if (bundle.has("hubGatewayUrl")) {
            AuraAiKeyRouter.setHubGatewayUrl(app, optJsonStr(bundle, "hubGatewayUrl", ""));
        }
        if (bundle.has("aiGatewayToken")) {
            String gt = optJsonStr(bundle, "aiGatewayToken", "");
            if (!TextUtils.isEmpty(gt)) AuraAiKeyRouter.setAiGatewayToken(app, gt);
        }
        if (bundle.has("customPersona")) AuraAiAgent.setCustomPersona(app, optJsonStr(bundle, "customPersona", ""));
        if (bundle.has("aiMode")) AuraAiAgent.setMode(app, bundle.optInt("aiMode", 0));
        if (bundle.has("fullAccess")) AuraAiAgent.setFullAccess(app, bundle.optBoolean("fullAccess", true));
        if (bundle.has("protectSecrets")) AuraAiAgent.setProtectSecrets(app, bundle.optBoolean("protectSecrets", true));
        if (bundle.has("maxSteps")) AuraAiAgent.setMaxSteps(app, bundle.optInt("maxSteps", 8));
        if (bundle.has("autoCompact")) AuraAiAgent.setAutoCompact(app, bundle.optBoolean("autoCompact", true));
        if (bundle.has("teamMode")) AuraAiTeam.setTeamMode(app, bundle.optInt("teamMode", AuraAiTeam.TEAM_AUTO));
        if (bundle.has("builtinPlugins")) AuraBuiltInPlugins.importSettingsJson(app, bundle.optJSONObject("builtinPlugins"));
        if (bundle.has("monitorAuto")) AuraVaultMonitor.setAutoMonitorEnabled(app, bundle.optBoolean("monitorAuto", true));
        if (bundle.has("monitorIdleWarnDays")) AuraVaultMonitor.setIdleWarnDays(app, bundle.optInt("monitorIdleWarnDays", 30));
        if (bundle.has("monitorIntervalHrs")) AuraVaultMonitor.setScanIntervalHours(app, bundle.optInt("monitorIntervalHrs", 24));
        if (bundle.has("monitorAutoClean")) AuraVaultMonitor.setAutoCleanSleepingCacheEnabled(app, bundle.optBoolean("monitorAutoClean", true));
        if (bundle.has("vaultLockSlotOne")) AuraVaultManager.setSlotOneLocked(app, bundle.optBoolean("vaultLockSlotOne", false));
        if (bundle.has("vaultDailyResetUtc")) AuraVaultManager.setDailyResetUtc(app, bundle.optBoolean("vaultDailyResetUtc", false));
        JSONArray vpsArr = bundle.optJSONArray("vpsProfiles");
        if (vpsArr != null) {
            java.util.Map<String, AuraVpsManager.VpsProfile> existingById = new java.util.HashMap<>();
            for (AuraVpsManager.VpsProfile ep : AuraVpsManager.loadProfiles(app)) {
                if (ep != null && !TextUtils.isEmpty(ep.id)) existingById.put(ep.id, ep);
            }
            for (int i = 0; i < vpsArr.length(); i++) {
                JSONObject vo = vpsArr.optJSONObject(i);
                if (vo == null) continue;
                AuraVpsManager.VpsProfile incoming = AuraVpsManager.VpsProfile.fromJson(vo);
                AuraVpsManager.VpsProfile existing = !TextUtils.isEmpty(incoming.id) ? existingById.get(incoming.id) : null;
                if (existing != null && TextUtils.isEmpty(incoming.secret) && !TextUtils.isEmpty(existing.secret)) {
                    incoming.secret = existing.secret;
                    if (TextUtils.isEmpty(incoming.passphrase) && !TextUtils.isEmpty(existing.passphrase)) {
                        incoming.passphrase = existing.passphrase;
                    }
                }
                AuraVpsManager.upsertProfile(app, incoming);
            }
        }
        if (bundle.has("vpsDefaultId")) {
            AuraVpsManager.setDefaultProfileId(app, optJsonStr(bundle, "vpsDefaultId", ""));
        }
        JSONObject cbObj = bundle.optJSONObject("cloudBrowser");
        if (cbObj != null) {
            if (cbObj.has("engineMode")) AuraCloudBrowserEngine.setEngineMode(app, cbObj.optInt("engineMode", 0));
            if (cbObj.has("desktopMode")) AuraCloudBrowserEngine.setDesktopMode(app, cbObj.optBoolean("desktopMode", true));
            if (cbObj.has("selfSteelUrl")) AuraCloudBrowserEngine.setSelfHostedSteelUrl(app, optJsonStr(cbObj, "selfSteelUrl", ""));
            if (!TextUtils.isEmpty(optJsonStr(cbObj, "kernelKey", ""))) AuraCloudBrowserEngine.setProviderKey(app, AuraCloudBrowserEngine.ENGINE_KERNEL, optJsonStr(cbObj, "kernelKey", ""));
            if (!TextUtils.isEmpty(optJsonStr(cbObj, "steelKey", ""))) AuraCloudBrowserEngine.setProviderKey(app, AuraCloudBrowserEngine.ENGINE_STEEL, optJsonStr(cbObj, "steelKey", ""));
            if (!TextUtils.isEmpty(optJsonStr(cbObj, "hyperKey", ""))) AuraCloudBrowserEngine.setProviderKey(app, AuraCloudBrowserEngine.ENGINE_HYPERBROWSER, optJsonStr(cbObj, "hyperKey", ""));
        }
        String restoreNodeTok = optJsonStr(bundle, "computeNodeToken", "").trim();
        if (restoreNodeTok.length() >= 16) {
            AuraComputeNodeManager.setNodeToken(app, restoreNodeTok);
        }
        JSONObject ac = bundle.optJSONObject("auraConfig");
        if (ac != null) applyAuraConfigJson(ac);
        JSONArray bmArr = bundle.optJSONArray("miniAppBookmarks");
        if (bmArr != null) {
            for (int i = bmArr.length() - 1; i >= 0; i--) {
                JSONObject b = bmArr.optJSONObject(i);
                if (b != null) AuraWebAppHelper.addBookmark(app, optJsonStr(b, "title", "Mini App"), optJsonStr(b, "url", ""));
            }
        }
        JSONArray rtArr = bundle.optJSONArray("routineBots");
        if (rtArr != null) {
            for (int i = 0; i < rtArr.length(); i++) {
                JSONObject r = rtArr.optJSONObject(i);
                if (r != null) AuraWebAppHelper.addRoutineBot(app, optJsonStr(r, "title", "Bot Routine"), optJsonStr(r, "url", ""));
            }
        }

        // 4. Restore Hermes Memory & Skills
        String mem = optJsonStr(bundle, "memoryMd", "");
        if (!TextUtils.isEmpty(mem)) AuraAiWorkspace.writeFileInternal(app, "memory/MEMORY.md", mem, false);
        String usr = optJsonStr(bundle, "userMd", "");
        if (!TextUtils.isEmpty(usr)) AuraAiWorkspace.writeFileInternal(app, "memory/USER.md", usr, false);
        JSONObject skillsObj = bundle.optJSONObject("skills");
        int sCount = 0;
        if (skillsObj != null) {
            java.util.Iterator<String> it = skillsObj.keys();
            while (it.hasNext()) {
                String k = it.next();
                if (k != null && !k.contains("..") && k.matches("^[A-Za-z0-9._-]{1,80}\\.md$")) {
                    AuraAiWorkspace.writeFileInternal(app, "skills/" + k, optJsonStr(skillsObj, k, ""), false);
                    sCount++;
                }
            }
        }
        if (bundle.has("disabledSkills")) {
            Set<String> disabledSet = new HashSet<>();
            JSONArray disArr = bundle.optJSONArray("disabledSkills");
            if (disArr != null) {
                for (int i = 0; i < disArr.length(); i++) {
                    if (disArr.isNull(i)) continue;
                    String fn = disArr.optString(i, "");
                    if (!TextUtils.isEmpty(fn)) disabledSet.add(fn);
                }
            }
            for (File sf : AuraAiWorkspace.listSkillFiles(app)) {
                AuraAiWorkspace.setSkillEnabled(app, sf.getName(), !disabledSet.contains(sf.getName()));
            }
        }
        return kCount + " key(s), " + mCount + " MCP, " + sCount + " skill(s)";
    }

    private static String encryptAiEnvelope(JSONObject bundle, String uid) throws Exception {
        byte[] plain = gzipBytes(bundle.toString().getBytes(StandardCharsets.UTF_8));
        EncryptedBlob enc = encryptAesGcm(plain, uid + "_aura_ai");
        JSONObject envelope = new JSONObject();
        envelope.put("gz", true);
        envelope.put("c", enc.cipherB64);
        envelope.put("s", enc.saltB64);
        envelope.put("i", enc.ivB64);
        return envelope.toString();
    }

    private static String syncAiBackupInternal(Context app, String token, String uid, String projectId) throws Exception {
        JSONObject bundle = buildAiBackupBundleJson(app);
        int keys = bundle.optJSONArray("keys") != null ? bundle.optJSONArray("keys").length() : 0;
        int mcps = bundle.optJSONArray("mcps") != null ? bundle.optJSONArray("mcps").length() : 0;
        int skills = bundle.optJSONObject("skills") != null ? bundle.optJSONObject("skills").length() : 0;

        String payloadStr = encryptAiEnvelope(bundle, uid);
        if (payloadStr.length() > 60_000) {
            // Strip cached MCP tools/resources/prompts schemas so 15+ connectors fit under Firestore's 64 KB limit.
            JSONArray mcpsArr = bundle.optJSONArray("mcps");
            if (mcpsArr != null) {
                for (int i = 0; i < mcpsArr.length(); i++) {
                    JSONObject mo = mcpsArr.optJSONObject(i);
                    if (mo != null) {
                        mo.remove("tools");
                        mo.remove("resources");
                        mo.remove("prompts");
                    }
                }
                payloadStr = encryptAiEnvelope(bundle, uid);
            }
        }
        if (payloadStr.length() > 64000) {
            throw new Exception("AI backup exceeds 64 KB limit (" + payloadStr.length() + " chars)");
        }

        JSONObject fields = new JSONObject();
        fields.put("payload", fsString(payloadStr));
        fields.put("updatedAt", fsInt(System.currentTimeMillis()));
        fields.put("version", fsInt(1));
        JSONObject doc = new JSONObject().put("fields", fields);

        String url = "https://firestore.googleapis.com/v1/projects/" + projectId
                + "/databases/(default)/documents/users/" + uid + "/settings/aura_ai";
        HttpResult res = httpJsonAuthRetry(app, "PATCH", url, token, doc.toString());
        if (res.code < 200 || res.code >= 300) {
            throw new Exception(parseFirebaseError(res.body, "HTTP " + res.code));
        }
        return "Encrypted AI backup saved (" + keys + " key(s), " + mcps + " MCP, " + skills + " skill(s))";
    }

    private static String restoreAiBackupInternal(Context app, String token, String uid, String projectId) throws Exception {
        String url = "https://firestore.googleapis.com/v1/projects/" + projectId
                + "/databases/(default)/documents/users/" + uid + "/settings/aura_ai";
        HttpResult res = httpJsonAuthRetry(app, "GET", url, token, null);
        if (res.code == 404) {
            return "No AI Cloud backup found yet.";
        }
        if (res.code < 200 || res.code >= 300) {
            throw new Exception(parseFirebaseError(res.body, "HTTP " + res.code));
        }
        JSONObject root = new JSONObject(res.body);
        JSONObject fields = root.optJSONObject("fields");
        if (fields == null) return "AI Cloud backup empty.";
        String payloadStr = readFsString(fields, "payload");
        if (TextUtils.isEmpty(payloadStr)) return "AI Cloud backup empty.";

        JSONObject envelope = new JSONObject(payloadStr);
        byte[] plain = decryptAesGcm(envelope.getString("c"), envelope.getString("s"), envelope.getString("i"), uid + "_aura_ai");
        if (envelope.optBoolean("gz", false)) {
            plain = gunzipBytes(plain);
        }
        JSONObject bundle = new JSONObject(new String(plain, StandardCharsets.UTF_8));
        return "Restored AI backup (" + applyAiBackupBundleJson(app, bundle) + ")";
    }

    /**
     * Unlimited $0 AES-256-GCM Encrypted Backup directly to the user's own Telegram Saved Messages.
     */
    public static void backupToSavedMessages(Context ctx, String passphrase, CloudCallback cb) {
        final Context app = ctx.getApplicationContext();
        final int account = UserConfig.selectedAccount;
        LIGHT_EXEC.execute(() -> {
            String res = backupToSavedMessagesSync(app, account, passphrase);
            post(cb, !res.startsWith("ERROR"), res);
        });
    }

    public static void restoreFromSavedMessages(Context ctx, String passphrase, CloudCallback cb) {
        final Context app = ctx.getApplicationContext();
        final int account = UserConfig.selectedAccount;
        LIGHT_EXEC.execute(() -> {
            String res = restoreFromSavedMessagesSync(app, account, passphrase);
            post(cb, !res.startsWith("ERROR"), res);
        });
    }

    public static String backupToSavedMessagesSync(Context ctx, int account, String passphrase) {
        try {
            Context app = ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
            if (app == null) return "ERROR: Saved Messages backup failed \u2014 missing context.";
            UserConfig uc = UserConfig.getInstance(account);
            if (uc == null || !uc.isClientActivated()) {
                return "ERROR: Log in to a Telegram account first.";
            }
            long myUid = uc.getClientUserId();
            if (myUid <= 0) return "ERROR: Invalid Telegram account ID.";

            JSONObject bundle = buildAiBackupBundleJson(app);
            JSONArray mcpsArr = bundle.optJSONArray("mcps");
            if (mcpsArr != null) {
                for (int i = 0; i < mcpsArr.length(); i++) {
                    JSONObject mo = mcpsArr.optJSONObject(i);
                    if (mo != null) {
                        mo.remove("tools");
                        mo.remove("resources");
                        mo.remove("prompts");
                    }
                }
            }
            bundle.put("auraConfig", buildAuraConfigJson());
            int keys = bundle.optJSONArray("keys") != null ? bundle.optJSONArray("keys").length() : 0;
            int mcps = bundle.optJSONArray("mcps") != null ? bundle.optJSONArray("mcps").length() : 0;
            int skills = bundle.optJSONObject("skills") != null ? bundle.optJSONObject("skills").length() : 0;

            boolean hasPass = !TextUtils.isEmpty(passphrase) && !TextUtils.isEmpty(passphrase.trim());
            String seed = hasPass ? ("saved_pw_" + passphrase.trim()) : ("saved_uid_" + myUid);
            byte[] gz = gzipBytes(bundle.toString().getBytes(StandardCharsets.UTF_8));
            EncryptedBlob enc = encryptAesGcm(gz, seed);

            JSONObject env = new JSONObject();
            env.put("v", 1);
            env.put("gz", true);
            env.put("pw", hasPass);
            env.put("c", enc.cipherB64);
            env.put("s", enc.saltB64);
            env.put("i", enc.ivB64);
            String tokenPayload = "AURABAK1:" + Base64.encodeToString(env.toString().getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);

            List<String> msgs = new ArrayList<>();
            if (tokenPayload.length() <= 3600) {
                String stamp = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date());
                msgs.add("#AuraGramBackup v1 (" + stamp + ", " + keys + " keys, " + mcps + " MCP, " + skills + " skills)\n" + tokenPayload);
            } else {
                String partId = String.valueOf(System.currentTimeMillis());
                int chunkSize = 3500;
                int total = (tokenPayload.length() + chunkSize - 1) / chunkSize;
                if (total > 25) {
                    return "ERROR: Saved Messages backup failed \u2014 Backup too large (" + total + " parts, max 25).";
                }
                for (int i = 0; i < total; i++) {
                    int start = i * chunkSize;
                    int end = Math.min(tokenPayload.length(), start + chunkSize);
                    msgs.add("#AuraGramBackupPart " + (i + 1) + "/" + total + " id=" + partId + " #AuraGramBackup\n" + tokenPayload.substring(start, end));
                }
            }

            ConnectionsManager cm = ConnectionsManager.getInstance(account);
            for (int i = 0; i < msgs.size(); i++) {
                final String msgText = msgs.get(i);
                CountDownLatch latch = new CountDownLatch(1);
                final String[] sendErr = new String[1];
                final int[] reqId = new int[]{0};
                TLRPC.TL_messages_sendMessage req = new TLRPC.TL_messages_sendMessage();
                req.peer = new TLRPC.TL_inputPeerSelf();
                req.message = msgText;
                req.random_id = Math.abs(UUID.randomUUID().getMostSignificantBits());
                req.no_webpage = true;
                req.silent = true;
                reqId[0] = cm.sendRequest(req, (response, error) -> {
                    try {
                        if (error != null) {
                            sendErr[0] = error.text != null ? error.text : ("RPC " + error.code);
                        } else if (response instanceof TLRPC.Updates) {
                            MessagesController.getInstance(account).processUpdates((TLRPC.Updates) response, false);
                        }
                    } catch (Throwable t) {
                        sendErr[0] = friendlyCloudError(t, "Could not send backup message");
                    } finally {
                        latch.countDown();
                    }
                });
                if (!latch.await(12, TimeUnit.SECONDS)) {
                    if (reqId[0] != 0) cm.cancelRequest(reqId[0], true);
                    return "ERROR: Saved Messages backup failed \u2014 Timed out sending to Saved Messages.";
                }
                if (!TextUtils.isEmpty(sendErr[0])) {
                    return "ERROR: Saved Messages backup failed \u2014 " + sendErr[0];
                }
                if (msgs.size() > 1 && i + 1 < msgs.size()) {
                    try { Thread.sleep(350); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); return "ERROR: Saved Messages backup cancelled before all parts were sent."; }
                }
            }
            return "Saved encrypted backup to Telegram Saved Messages (" + keys + " key(s), " + mcps + " MCP, " + skills + " skill(s), " + msgs.size() + " msg).";
        } catch (Throwable e) {
            return "ERROR: " + friendlyCloudError(e, "Saved Messages backup failed");
        }
    }

    public static String restoreFromSavedMessagesSync(Context ctx, int account, String passphrase) {
        try {
            Context app = ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
            if (app == null) return "ERROR: Saved Messages restore failed \u2014 missing context.";
            UserConfig uc = UserConfig.getInstance(account);
            if (uc == null || !uc.isClientActivated()) {
                return "ERROR: Log in to a Telegram account first.";
            }
            long myUid = uc.getClientUserId();
            if (myUid <= 0) return "ERROR: Invalid Telegram account ID.";

            // 1. Query live MTProto Saved Messages first so fresh devices & latest backups are always seen immediately
            final List<String> remoteTexts = new ArrayList<>();
            CountDownLatch rpcLatch = new CountDownLatch(1);
            TLRPC.TL_messages_getHistory req = new TLRPC.TL_messages_getHistory();
            req.peer = new TLRPC.TL_inputPeerSelf();
            req.limit = 100;
            ConnectionsManager cm = ConnectionsManager.getInstance(account);
            int histReqId = cm.sendRequest(req, (response, error) -> {
                try {
                    if (response instanceof TLRPC.messages_Messages) {
                        TLRPC.messages_Messages mm = (TLRPC.messages_Messages) response;
                        if (mm.messages != null) {
                            synchronized (remoteTexts) {
                                for (TLRPC.Message m : mm.messages) {
                                    if (m != null && !TextUtils.isEmpty(m.message)) {
                                        remoteTexts.add(m.message);
                                    }
                                }
                            }
                        }
                    }
                } finally {
                    rpcLatch.countDown();
                }
            });
            if (!rpcLatch.await(12, TimeUnit.SECONDS) && histReqId != 0) {
                cm.cancelRequest(histReqId, true);
            }
            String tokenPayload;
            synchronized (remoteTexts) {
                tokenPayload = extractSavedBackupPayload(remoteTexts);
            }

            // 1b. Search deeper in Saved Messages for #AuraGramBackup if latest 100 didn't contain it
            if (TextUtils.isEmpty(tokenPayload)) {
                final List<String> searchTexts = new ArrayList<>();
                CountDownLatch searchLatch = new CountDownLatch(1);
                TLRPC.TL_messages_search sReq = new TLRPC.TL_messages_search();
                sReq.peer = new TLRPC.TL_inputPeerSelf();
                sReq.q = "#AuraGramBackup";
                sReq.filter = new TLRPC.TL_inputMessagesFilterEmpty();
                sReq.limit = 50;
                int searchReqId = cm.sendRequest(sReq, (response, error) -> {
                    try {
                        if (response instanceof TLRPC.messages_Messages) {
                            TLRPC.messages_Messages mm = (TLRPC.messages_Messages) response;
                            if (mm.messages != null) {
                                synchronized (searchTexts) {
                                    for (TLRPC.Message m : mm.messages) {
                                        if (m != null && !TextUtils.isEmpty(m.message)) {
                                            searchTexts.add(m.message);
                                        }
                                    }
                                }
                            }
                        }
                    } finally {
                        searchLatch.countDown();
                    }
                });
                if (!searchLatch.await(12, TimeUnit.SECONDS) && searchReqId != 0) {
                    cm.cancelRequest(searchReqId, true);
                }
                synchronized (searchTexts) {
                    tokenPayload = extractSavedBackupPayload(searchTexts);
                }
            }
            if (TextUtils.isEmpty(tokenPayload)) {
                final List<String> partSearchTexts = new ArrayList<>();
                CountDownLatch partLatch = new CountDownLatch(1);
                TLRPC.TL_messages_search pReq = new TLRPC.TL_messages_search();
                pReq.peer = new TLRPC.TL_inputPeerSelf();
                pReq.q = "#AuraGramBackupPart";
                pReq.filter = new TLRPC.TL_inputMessagesFilterEmpty();
                pReq.limit = 50;
                int partReqId = cm.sendRequest(pReq, (response, error) -> {
                    try {
                        if (response instanceof TLRPC.messages_Messages) {
                            TLRPC.messages_Messages mm = (TLRPC.messages_Messages) response;
                            if (mm.messages != null) {
                                synchronized (partSearchTexts) {
                                    for (TLRPC.Message m : mm.messages) {
                                        if (m != null && !TextUtils.isEmpty(m.message)) {
                                            partSearchTexts.add(m.message);
                                        }
                                    }
                                }
                            }
                        }
                    } finally {
                        partLatch.countDown();
                    }
                });
                if (!partLatch.await(12, TimeUnit.SECONDS) && partReqId != 0) {
                    cm.cancelRequest(partReqId, true);
                }
                synchronized (partSearchTexts) {
                    tokenPayload = extractSavedBackupPayload(partSearchTexts);
                }
            }

            // 2. Fallback to local SQLite Saved Messages if offline or MTProto returned empty
            if (TextUtils.isEmpty(tokenPayload)) {
                final List<String> localTexts = new ArrayList<>();
                CountDownLatch dbLatch = new CountDownLatch(1);
                MessagesStorage ms = MessagesStorage.getInstance(account);
                ms.getStorageQueue().postRunnable(() -> {
                    SQLiteCursor cursor = null;
                    try {
                        SQLiteDatabase db = ms.getDatabase();
                        if (db != null) {
                            cursor = db.queryFinalized("SELECT data FROM messages_v2 WHERE uid = ? ORDER BY date DESC, mid DESC LIMIT 100", myUid);
                            while (cursor.next()) {
                                NativeByteBuffer data = cursor.byteBufferValue(0);
                                if (data != null) {
                                    try {
                                        TLRPC.Message m = TLRPC.Message.TLdeserialize(data, data.readInt32(false), false);
                                        if (m != null && !TextUtils.isEmpty(m.message)) {
                                            synchronized (localTexts) {
                                                localTexts.add(m.message);
                                            }
                                        }
                                    } catch (Throwable ignore) {
                                    } finally {
                                        data.reuse();
                                    }
                                }
                            }
                        }
                    } catch (Throwable ignore) {
                    } finally {
                        if (cursor != null) cursor.dispose();
                        dbLatch.countDown();
                    }
                });
                dbLatch.await(5, TimeUnit.SECONDS);
                synchronized (localTexts) {
                    tokenPayload = extractSavedBackupPayload(localTexts);
                }
            }

            if (TextUtils.isEmpty(tokenPayload) || !tokenPayload.startsWith("AURABAK1:")) {
                return "ERROR: No #AuraGramBackup found in Saved Messages.";
            }

            JSONObject env;
            try {
                String b64Env = tokenPayload.substring("AURABAK1:".length()).trim();
                env = new JSONObject(new String(Base64.decode(b64Env, Base64.DEFAULT), StandardCharsets.UTF_8));
            } catch (Throwable parseErr) {
                return "ERROR: Corrupted Saved Messages backup payload.";
            }
            boolean requiresPass = env.optBoolean("pw", false);
            String pass = passphrase != null ? passphrase.trim() : "";
            if (requiresPass && TextUtils.isEmpty(pass)) {
                return "ERROR: This Saved Messages backup requires a passphrase.";
            }
            if (!requiresPass && !TextUtils.isEmpty(pass)) {
                return "ERROR: This backup does not use a passphrase — leave the passphrase field blank.";
            }
            String seed = !TextUtils.isEmpty(pass) ? ("saved_pw_" + pass) : ("saved_uid_" + myUid);
            byte[] plain;
            try {
                plain = decryptAesGcm(env.getString("c"), env.getString("s"), env.getString("i"), seed);
            } catch (Throwable decErr) {
                return "ERROR: Could not decrypt Saved Messages backup (wrong passphrase or different account ID).";
            }
            if (env.optBoolean("gz", true)) {
                plain = gunzipBytes(plain);
            }
            JSONObject bundle;
            try {
                bundle = new JSONObject(new String(plain, StandardCharsets.UTF_8));
            } catch (Throwable jsonErr) {
                return "ERROR: Corrupted Saved Messages backup payload.";
            }
            return "Restored encrypted backup from Telegram Saved Messages: " + applyAiBackupBundleJson(app, bundle);
        } catch (Throwable e) {
            return "ERROR: " + friendlyCloudError(e, "Saved Messages restore failed");
        }
    }

    private static String extractSavedBackupPayload(List<String> msgsNewestFirst) {
        if (msgsNewestFirst == null || msgsNewestFirst.isEmpty()) return "";
        Map<String, String[]> buckets = new LinkedHashMap<>();
        Pattern singlePat = Pattern.compile("AURABAK1:[A-Za-z0-9+/=\\s]+");
        Pattern partPat = Pattern.compile("^#AuraGramBackupPart\\s+(\\d{1,2})/(\\d{1,2})\\s+id=([A-Za-z0-9_-]+)[^\\r\\n]*\\r?\\n([\\s\\S]+)$");
        for (String raw : msgsNewestFirst) {
            if (TextUtils.isEmpty(raw)) continue;
            if (raw.contains("#AuraGramBackup ") || raw.startsWith("#AuraGramBackup\n") || raw.startsWith("#AuraGramBackup\r\n")) {
                Matcher sm = singlePat.matcher(raw);
                if (sm.find()) {
                    String cand = sm.group(0).replaceAll("\\s+", "");
                    if (cand.startsWith("AURABAK1:")) return cand;
                }
            }
            Matcher pm = partPat.matcher(raw);
            if (pm.matches()) {
                int pNum;
                int pTot;
                try {
                    pNum = Integer.parseInt(pm.group(1));
                    pTot = Integer.parseInt(pm.group(2));
                } catch (NumberFormatException nfe) {
                    continue;
                }
                String pId = pm.group(3);
                String pBody = pm.group(4).replaceAll("\\s+", "");
                if (pTot < 1 || pTot > 25 || pNum < 1 || pNum > pTot) continue;
                String bucketKey = pId + ":" + pTot;
                String[] parts = buckets.get(bucketKey);
                if (parts == null) {
                    parts = new String[pTot];
                    buckets.put(bucketKey, parts);
                }
                parts[pNum - 1] = pBody;
                boolean complete = true;
                StringBuilder joined = new StringBuilder();
                for (String s : parts) {
                    if (s == null) {
                        complete = false;
                        break;
                    }
                    joined.append(s);
                }
                if (complete) {
                    String assembled = joined.toString();
                    if (assembled.startsWith("AURABAK1:")) return assembled;
                }
            }
        }
        return "";
    }

    /**
     * Compresses (GZIP) and encrypts (AES-256-GCM) all workspace text files
     * (projects/, skills/, memory/, sessions/) into chunked Firestore settings docs
     * (each <= 58 KB payload, complying with firestore.rules 65536 char limit).
     */
    public static void syncWorkspaceFilesToCloud(Context ctx, CloudCallback cb) {
        final Context app = ctx.getApplicationContext();
        EXEC.execute(() -> {
            try {
                String msg = syncWorkspaceFilesToCloudSync(app);
                post(cb, true, msg);
            } catch (Throwable e) {
                FileLog.e(e);
                post(cb, false, friendlyCloudError(e, "Workspace cloud backup failed"));
            }
        });
    }

    public static String syncWorkspaceFilesToCloudSync(Context ctx) throws Exception {
        Context app = ctx.getApplicationContext();
        if (!isSignedIn(app)) throw new Exception("Sign in to AuraGram Cloud first.");
        String token = ensureFreshIdToken(app);
        String uid = getSignedInUid(app);
        String projectId = getFirebaseProjectId(app);

        JSONObject bundle = AuraAiWorkspace.exportWorkspaceTextBundle(app);
        int fileCount = bundle.optInt("count", 0);
        byte[] gz = gzipBytes(bundle.toString().getBytes(StandardCharsets.UTF_8));
        EncryptedBlob enc = encryptAesGcm(gz, uid + "_aura_workspace");
        if (enc.cipherB64.length() > 600_000) {
            throw new Exception("Encrypted workspace exceeds 600 KB cloud limit (" + enc.cipherB64.length() + " chars)");
        }

        long prevGen = 0L;
        int prevChunks = 0;
        try {
            String prevPayload = readSettingsDocPayload(app, projectId, uid, token, "aura_workspace");
            if (!TextUtils.isEmpty(prevPayload)) {
                JSONObject prevMan = new JSONObject(prevPayload);
                prevGen = prevMan.optLong("gen", 0L);
                prevChunks = prevMan.optInt("chunks", 0);
            }
        } catch (Throwable ignore) {
        }

        final int chunkSize = 58_000;
        JSONObject manifest = new JSONObject();
        manifest.put("v", 2);
        manifest.put("files", fileCount);
        manifest.put("s", enc.saltB64);
        manifest.put("i", enc.ivB64);
        long now = System.currentTimeMillis();

        if (enc.cipherB64.length() <= chunkSize) {
            manifest.put("chunks", 1);
            manifest.put("c", enc.cipherB64);
        } else {
            int chunks = (enc.cipherB64.length() + chunkSize - 1) / chunkSize;
            manifest.put("chunks", chunks);
            manifest.put("gen", now);
            for (int idx = 0; idx < chunks; idx++) {
                token = ensureFreshIdToken(app);
                int start = idx * chunkSize;
                int end = Math.min(enc.cipherB64.length(), start + chunkSize);
                String slice = enc.cipherB64.substring(start, end);
                patchSettingsDoc(app, projectId, uid, token, "aura_workspace_g" + now + "_c" + idx, slice, now, 2);
            }
        }
        patchSettingsDoc(app, projectId, uid, token, "aura_workspace", manifest.toString(), now, 2);
        if (prevGen > 0 && prevChunks > 1 && prevGen != now) {
            for (int idx = 0; idx < prevChunks; idx++) {
                try {
                    String delUrl = "https://firestore.googleapis.com/v1/projects/" + projectId
                            + "/databases/(default)/documents/users/" + uid + "/settings/"
                            + URLEncoder.encode("aura_workspace_g" + prevGen + "_c" + idx, "UTF-8");
                    httpJsonAuthRetry(app, "DELETE", delUrl, token, null);
                } catch (Throwable ignore) {
                }
            }
        }
        return "Synced " + fileCount + " workspace file(s) (" + AuraCacheManager.formatBytes(gz.length) + " compressed) to Cloud";
    }

    public static void restoreWorkspaceFilesFromCloud(Context ctx, CloudCallback cb) {
        final Context app = ctx.getApplicationContext();
        EXEC.execute(() -> {
            try {
                String msg = restoreWorkspaceFilesFromCloudSync(app);
                post(cb, true, msg);
            } catch (Throwable e) {
                FileLog.e(e);
                post(cb, false, friendlyCloudError(e, "Workspace cloud restore failed"));
            }
        });
    }

    public static String restoreWorkspaceFilesFromCloudSync(Context ctx) throws Exception {
        Context app = ctx.getApplicationContext();
        if (!isSignedIn(app)) throw new Exception("Sign in to AuraGram Cloud first.");
        String token = ensureFreshIdToken(app);
        String uid = getSignedInUid(app);
        String projectId = getFirebaseProjectId(app);

        String manifestPayload = readSettingsDocPayload(app, projectId, uid, token, "aura_workspace");
        if (TextUtils.isEmpty(manifestPayload)) {
            return "No Workspace Cloud backup found yet.";
        }
        JSONObject manifest = new JSONObject(manifestPayload);
        int chunks = Math.max(1, manifest.optInt("chunks", 1));
        if (chunks > 32) {
            throw new Exception("Invalid workspace backup chunk count (" + chunks + ").");
        }
        String cipherB64;
        if (chunks == 1 && !TextUtils.isEmpty(optJsonStr(manifest, "c", ""))) {
            cipherB64 = manifest.getString("c");
        } else {
            long gen = manifest.optLong("gen", 0L);
            StringBuilder joined = new StringBuilder();
            for (int idx = 0; idx < chunks; idx++) {
                token = ensureFreshIdToken(app);
                String docKey = gen > 0 ? ("aura_workspace_g" + gen + "_c" + idx) : ("aura_workspace_c" + idx);
                String part = readSettingsDocPayload(app, projectId, uid, token, docKey);
                if (TextUtils.isEmpty(part)) {
                    throw new Exception("Missing workspace chunk " + idx);
                }
                joined.append(part);
            }
            cipherB64 = joined.toString();
        }
        byte[] gz = decryptAesGcm(cipherB64, manifest.getString("s"), manifest.getString("i"), uid + "_aura_workspace");
        byte[] raw = gunzipBytes(gz);
        JSONObject bundle = new JSONObject(new String(raw, StandardCharsets.UTF_8));
        int restored = AuraAiWorkspace.importWorkspaceTextBundle(app, bundle);
        return "Restored " + restored + " workspace file(s) from Cloud";
    }

    private static void patchSettingsDoc(Context app, String projectId, String uid, String token, String docId, String payloadStr, long updatedAt, int version) throws Exception {
        JSONObject fields = new JSONObject();
        fields.put("payload", fsString(payloadStr));
        fields.put("updatedAt", fsInt(updatedAt));
        fields.put("version", fsInt(version));
        JSONObject doc = new JSONObject().put("fields", fields);
        String url = "https://firestore.googleapis.com/v1/projects/" + projectId
                + "/databases/(default)/documents/users/" + uid + "/settings/" + URLEncoder.encode(docId, "UTF-8");
        HttpResult res = httpJsonAuthRetry(app, "PATCH", url, token, doc.toString());
        if (res.code < 200 || res.code >= 300) {
            throw new Exception(parseFirebaseError(res.body, "HTTP " + res.code));
        }
    }

    private static String readSettingsDocPayload(Context app, String projectId, String uid, String token, String docId) throws Exception {
        String url = "https://firestore.googleapis.com/v1/projects/" + projectId
                + "/databases/(default)/documents/users/" + uid + "/settings/" + URLEncoder.encode(docId, "UTF-8");
        HttpResult res = httpJsonAuthRetry(app, "GET", url, token, null);
        if (res.code == 404) return "";
        if (res.code < 200 || res.code >= 300) {
            throw new Exception(parseFirebaseError(res.body, "HTTP " + res.code));
        }
        JSONObject root = new JSONObject(res.body);
        JSONObject fields = root.optJSONObject("fields");
        return fields != null ? readFsString(fields, "payload") : "";
    }

    private static byte[] gzipBytes(byte[] raw) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (GZIPOutputStream gos = new GZIPOutputStream(bos)) {
            gos.write(raw);
        }
        return bos.toByteArray();
    }

    private static byte[] gunzipBytes(byte[] gz) throws Exception {
        final int maxOutBytes = 4 * 1024 * 1024;
        try (GZIPInputStream gis = new GZIPInputStream(new ByteArrayInputStream(gz));
             ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = gis.read(buf)) > 0) {
                if (bos.size() + n > maxOutBytes) {
                    throw new Exception("Backup exceeds 4 MB safety limit");
                }
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        }
    }

    private static JSONObject buildAuraConfigJson() throws Exception {
        AuraConfig.ensureLoaded();
        JSONObject payload = new JSONObject();
        payload.put("configSchema", 42);
        payload.put("maxActiveSlots", AuraConfig.maxActiveSlots);
        payload.put("autoCleanOnSwitch", AuraConfig.autoCleanOnSwitch);
        payload.put("perAccountCacheLimitMb", AuraConfig.perAccountCacheLimitMb);
        payload.put("globalCacheLimitMb", AuraConfig.globalCacheLimitMb);
        payload.put("autoCleanMaxAgeDays", AuraConfig.autoCleanMaxAgeDays);
        payload.put("lowRamMode", AuraConfig.lowRamMode);
        payload.put("blockSponsoredAds", AuraConfig.blockSponsoredAds);
        payload.put("hidePremiumUpsells", AuraConfig.hidePremiumUpsells);
        payload.put("translatorProvider", AuraConfig.translatorProvider);
        payload.put("translatorWithOriginal", AuraConfig.translatorWithOriginal);
        payload.put("translatorTargetLang", AuraConfig.translatorTargetLang);
        payload.put("translatorAutoTranslate", AuraConfig.translatorAutoTranslate);
        payload.put("chatIdDisplayMode", AuraConfig.chatIdDisplayMode);
        payload.put("showIdAndDc", AuraConfig.showIdAndDc);
        payload.put("hideStoriesBar", AuraConfig.hideStoriesBar);
        payload.put("disableAttachCamera", AuraConfig.disableAttachCamera);
        payload.put("keepDeletedMessages", AuraConfig.keepDeletedMessages);
        payload.put("keepEditHistory", AuraConfig.keepEditHistory);
        payload.put("forwardNoQuote", AuraConfig.forwardNoQuote);
        payload.put("doubleTapAction", AuraConfig.doubleTapAction);
        payload.put("hideJoinLeaveMessages", AuraConfig.hideJoinLeaveMessages);
        payload.put("hideBlockedMessages", AuraConfig.hideBlockedMessages);
        payload.put("openArchiveOnPulldown", AuraConfig.openArchiveOnPulldown);
        payload.put("disableAutoPlayMedia", AuraConfig.disableAutoPlayMedia);
        payload.put("autoCleanWebView", AuraConfig.autoCleanWebView);
        payload.put("trimSleepingDb", AuraConfig.trimSleepingDb);
        payload.put("showAiBottomTab", AuraConfig.showAiBottomTab);
        payload.put("unlockLocalStt", AuraConfig.unlockLocalStt);
        payload.put("allowSaveRestrictedMedia", AuraConfig.allowSaveRestrictedMedia);
        payload.put("silenceNonContacts", AuraConfig.silenceNonContacts);
        payload.put("miniAppPlatformMode", AuraConfig.miniAppPlatformMode);
        payload.put("miniAppBackgroundKeepAlive", AuraConfig.miniAppBackgroundKeepAlive);
        payload.put("miniAppMuteAudio", AuraConfig.miniAppMuteAudio);
        payload.put("skipMiniAppCloseConfirm", AuraConfig.skipMiniAppCloseConfirm);
        payload.put("ghostReadMode", AuraConfig.ghostReadMode);
        payload.put("hideTypingStatus", AuraConfig.hideTypingStatus);
        payload.put("anonymousStories", AuraConfig.anonymousStories);
        payload.put("downloadSpeedBoost", AuraConfig.downloadSpeedBoost);
        payload.put("confirmBeforeCalls", AuraConfig.confirmBeforeCalls);
        payload.put("hidePhoneNumber", AuraConfig.hidePhoneNumber);
        payload.put("disableNextChannelSwipe", AuraConfig.disableNextChannelSwipe);
        payload.put("exactTimestampsSeconds", AuraConfig.exactTimestampsSeconds);
        payload.put("disableTrendingStickers", AuraConfig.disableTrendingStickers);
        payload.put("skipUndoDelay", AuraConfig.skipUndoDelay);
        payload.put("translatorType", AuraConfig.translatorType);
        payload.put("translatorDoNotTranslate", AuraConfig.translatorDoNotTranslate != null ? AuraConfig.translatorDoNotTranslate : "en");
        payload.put("preferIpv6", AuraConfig.preferIpv6);
        payload.put("nameOrder", AuraConfig.nameOrder);
        payload.put("disableHeavyAnimations", AuraConfig.disableHeavyAnimations);
        payload.put("chatSpamKeywords", capStr(AuraConfig.chatSpamKeywords != null ? AuraConfig.chatSpamKeywords : "", 16384));
        payload.put("disableAutoContactSync", AuraConfig.disableAutoContactSync);
        payload.put("forceLightTheme", AuraConfig.forceLightTheme);
        payload.put("freeTranslation", AuraConfig.freeTranslation);
        payload.put("hideKeyboardOnScroll", AuraConfig.hideKeyboardOnScroll);
        payload.put("confirmSendSticker", AuraConfig.confirmSendSticker);
        payload.put("outgoingTranslateLang", AuraConfig.outgoingTranslateLang != null ? AuraConfig.outgoingTranslateLang : "en");
        return payload;
    }

    private static void applyAuraConfigJson(JSONObject p) {
        if (p == null) return;
        AuraConfig.ensureLoaded();
        AuraConfig.setSuppressAutoSync(true);
        try {
            AuraConfig.setInt(AuraConfig.KEY_MAX_ACTIVE_SLOTS, p.optInt("maxActiveSlots", 2));
            AuraConfig.setBoolean(AuraConfig.KEY_AUTO_CLEAN_ON_SWITCH, p.optBoolean("autoCleanOnSwitch", true));
            AuraConfig.setInt(AuraConfig.KEY_PER_ACCOUNT_CACHE_MB, p.optInt("perAccountCacheLimitMb", 100));
            AuraConfig.setInt(AuraConfig.KEY_GLOBAL_CACHE_MB, p.optInt("globalCacheLimitMb", 500));
            AuraConfig.setInt(AuraConfig.KEY_AUTO_CLEAN_MAX_AGE_DAYS, p.optInt("autoCleanMaxAgeDays", 3));
            AuraConfig.setBoolean(AuraConfig.KEY_LOW_RAM_MODE, p.optBoolean("lowRamMode", true));
            boolean isV42 = p.optInt("configSchema", 0) >= 42;
            AuraConfig.setBoolean(AuraConfig.KEY_BLOCK_SPONSORED_ADS, p.optBoolean("blockSponsoredAds", true));
            if (isV42 && p.has("hidePremiumUpsells")) {
                AuraConfig.setBoolean(AuraConfig.KEY_HIDE_PREMIUM_UPSELLS, p.optBoolean("hidePremiumUpsells", false));
            } else if (!isV42) {
                AuraConfig.setBoolean(AuraConfig.KEY_HIDE_PREMIUM_UPSELLS, false);
            }
            AuraConfig.setInt(AuraConfig.KEY_TRANSLATOR_PROVIDER, p.optInt("translatorProvider", 0));
            AuraConfig.setBoolean(AuraConfig.KEY_TRANSLATOR_WITH_ORIGINAL, p.optBoolean("translatorWithOriginal", true));
            AuraConfig.setString(AuraConfig.KEY_TRANSLATOR_TARGET_LANG, optJsonStr(p, "translatorTargetLang", "app"));
            AuraConfig.setBoolean(AuraConfig.KEY_TRANSLATOR_AUTO, p.optBoolean("translatorAutoTranslate", true));
            AuraConfig.setInt(AuraConfig.KEY_CHAT_ID_MODE, p.optInt("chatIdDisplayMode", 1));
            AuraConfig.setBoolean(AuraConfig.KEY_HIDE_STORIES_BAR, p.optBoolean("hideStoriesBar", false));
            if (isV42 && p.has("disableAttachCamera")) {
                AuraConfig.setBoolean(AuraConfig.KEY_DISABLE_ATTACH_CAMERA, p.optBoolean("disableAttachCamera", false));
            } else if (!isV42) {
                AuraConfig.setBoolean(AuraConfig.KEY_DISABLE_ATTACH_CAMERA, false);
            }
            AuraConfig.setBoolean(AuraConfig.KEY_KEEP_DELETED_MESSAGES, p.optBoolean("keepDeletedMessages", true));
            AuraConfig.setBoolean(AuraConfig.KEY_KEEP_EDIT_HISTORY, p.optBoolean("keepEditHistory", true));
            AuraConfig.setBoolean(AuraConfig.KEY_FORWARD_NO_QUOTE, p.optBoolean("forwardNoQuote", false));
            AuraConfig.setInt(AuraConfig.KEY_DOUBLE_TAP_ACTION, p.optInt("doubleTapAction", 0));
            AuraConfig.setBoolean(AuraConfig.KEY_HIDE_JOIN_LEAVE, p.optBoolean("hideJoinLeaveMessages", false));
            AuraConfig.setBoolean(AuraConfig.KEY_HIDE_BLOCKED_MSGS, p.optBoolean("hideBlockedMessages", false));
            AuraConfig.setBoolean(AuraConfig.KEY_OPEN_ARCHIVE_PULLDOWN, p.optBoolean("openArchiveOnPulldown", false));
            AuraConfig.setBoolean(AuraConfig.KEY_DISABLE_AUTOPLAY_MEDIA, p.optBoolean("disableAutoPlayMedia", true));
            if (p.has("autoCleanWebView")) AuraConfig.setBoolean(AuraConfig.KEY_AUTO_CLEAN_WEBVIEW, p.optBoolean("autoCleanWebView", true));
            if (p.has("trimSleepingDb")) AuraConfig.setBoolean(AuraConfig.KEY_TRIM_SLEEPING_DB, p.optBoolean("trimSleepingDb", false));
            if (p.has("showAiBottomTab")) AuraConfig.setBoolean(AuraConfig.KEY_SHOW_AI_BOTTOM_TAB, p.optBoolean("showAiBottomTab", true));
            if (p.has("unlockLocalStt")) AuraConfig.setBoolean(AuraConfig.KEY_UNLOCK_LOCAL_STT, p.optBoolean("unlockLocalStt", true));
            if (p.has("allowSaveRestrictedMedia")) AuraConfig.setBoolean(AuraConfig.KEY_ALLOW_SAVE_RESTRICTED, p.optBoolean("allowSaveRestrictedMedia", true));
            if (p.has("silenceNonContacts")) AuraConfig.setBoolean(AuraConfig.KEY_SILENCE_NON_CONTACTS, p.optBoolean("silenceNonContacts", false));
            if (p.has("miniAppPlatformMode")) AuraConfig.setInt(AuraConfig.KEY_MINIAPP_PLATFORM_MODE, p.optInt("miniAppPlatformMode", 0));
            if (p.has("miniAppBackgroundKeepAlive")) AuraConfig.setBoolean(AuraConfig.KEY_MINIAPP_BG_KEEP_ALIVE, p.optBoolean("miniAppBackgroundKeepAlive", true));
            if (p.has("miniAppMuteAudio")) AuraConfig.setBoolean(AuraConfig.KEY_MINIAPP_MUTE_AUDIO, p.optBoolean("miniAppMuteAudio", false));
            if (p.has("skipMiniAppCloseConfirm")) AuraConfig.setBoolean(AuraConfig.KEY_SKIP_MINIAPP_CLOSE_CONFIRM, p.optBoolean("skipMiniAppCloseConfirm", false));
            if (p.has("ghostReadMode")) AuraConfig.setBoolean(AuraConfig.KEY_GHOST_READ_MODE, p.optBoolean("ghostReadMode", false));
            if (p.has("hideTypingStatus")) AuraConfig.setBoolean(AuraConfig.KEY_HIDE_TYPING_STATUS, p.optBoolean("hideTypingStatus", false));
            if (p.has("anonymousStories")) AuraConfig.setBoolean(AuraConfig.KEY_ANONYMOUS_STORIES, p.optBoolean("anonymousStories", false));
            if (p.has("downloadSpeedBoost")) AuraConfig.setBoolean(AuraConfig.KEY_DOWNLOAD_SPEED_BOOST, p.optBoolean("downloadSpeedBoost", true));
            if (p.has("confirmBeforeCalls")) AuraConfig.setBoolean(AuraConfig.KEY_CONFIRM_BEFORE_CALLS, p.optBoolean("confirmBeforeCalls", true));
            if (!p.has("chatIdDisplayMode") && p.has("showIdAndDc")) AuraConfig.setBoolean(AuraConfig.KEY_SHOW_ID_AND_DC, p.optBoolean("showIdAndDc", true));
            if (p.has("hidePhoneNumber")) AuraConfig.setBoolean(AuraConfig.KEY_HIDE_PHONE_NUMBER, p.optBoolean("hidePhoneNumber", false));
            if (p.has("disableNextChannelSwipe")) AuraConfig.setBoolean(AuraConfig.KEY_DISABLE_NEXT_CHANNEL, p.optBoolean("disableNextChannelSwipe", true));
            if (p.has("exactTimestampsSeconds")) AuraConfig.setBoolean(AuraConfig.KEY_EXACT_TIMESTAMPS, p.optBoolean("exactTimestampsSeconds", false));
            if (isV42 && p.has("disableTrendingStickers")) {
                AuraConfig.setBoolean(AuraConfig.KEY_DISABLE_TRENDING_STICKERS, p.optBoolean("disableTrendingStickers", false));
            } else if (!isV42) {
                AuraConfig.setBoolean(AuraConfig.KEY_DISABLE_TRENDING_STICKERS, false);
            }
            if (p.has("skipUndoDelay")) AuraConfig.setBoolean(AuraConfig.KEY_SKIP_UNDO_DELAY, p.optBoolean("skipUndoDelay", false));
            if (p.has("translatorType")) AuraConfig.setInt(AuraConfig.KEY_TRANSLATOR_TYPE, p.optInt("translatorType", 0));
            if (p.has("translatorDoNotTranslate")) AuraConfig.setString(AuraConfig.KEY_TRANSLATOR_DO_NOT_TRANSLATE, optJsonStr(p, "translatorDoNotTranslate", "en"));
            if (p.has("preferIpv6")) AuraConfig.setBoolean(AuraConfig.KEY_PREFER_IPV6, p.optBoolean("preferIpv6", false));
            if (p.has("nameOrder")) AuraConfig.setInt(AuraConfig.KEY_NAME_ORDER, p.optInt("nameOrder", 1));
            if (p.has("disableHeavyAnimations")) AuraConfig.setBoolean(AuraConfig.KEY_DISABLE_HEAVY_ANIMATIONS, p.optBoolean("disableHeavyAnimations", false));
            if (p.has("chatSpamKeywords")) AuraConfig.setString(AuraConfig.KEY_CHAT_SPAM_KEYWORDS, optJsonStr(p, "chatSpamKeywords", ""));
            if (p.has("disableAutoContactSync")) AuraConfig.setBoolean(AuraConfig.KEY_DISABLE_AUTO_CONTACT_SYNC, p.optBoolean("disableAutoContactSync", true));
            if (p.has("forceLightTheme")) AuraConfig.setBoolean(AuraConfig.KEY_FORCE_LIGHT_THEME, p.optBoolean("forceLightTheme", true));
            if (p.has("freeTranslation")) AuraConfig.setBoolean(AuraConfig.KEY_FREE_TRANSLATION, p.optBoolean("freeTranslation", true));
            if (p.has("hideKeyboardOnScroll")) AuraConfig.setBoolean(AuraConfig.KEY_HIDE_KEYBOARD_ON_SCROLL, p.optBoolean("hideKeyboardOnScroll", true));
            if (p.has("confirmSendSticker")) AuraConfig.setBoolean(AuraConfig.KEY_CONFIRM_SEND_STICKER, p.optBoolean("confirmSendSticker", false));
            if (p.has("outgoingTranslateLang")) AuraConfig.setString(AuraConfig.KEY_OUTGOING_TRANSLATE_LANG, optJsonStr(p, "outgoingTranslateLang", "en"));
        } finally {
            AuraConfig.setSuppressAutoSync(false);
        }
    }

    private static void syncSettingsInternal(Context app, String token, String uid, String projectId) throws Exception {
        JSONObject payload = buildAuraConfigJson();

        JSONObject fields = new JSONObject();
        fields.put("payload", fsString(payload.toString()));
        fields.put("updatedAt", fsInt(System.currentTimeMillis()));
        fields.put("version", fsInt(1));
        JSONObject doc = new JSONObject();
        doc.put("fields", fields);

        String url = "https://firestore.googleapis.com/v1/projects/" + projectId
                + "/databases/(default)/documents/users/" + uid + "/settings/auragram";
        HttpResult res = httpJsonAuthRetry(app, "PATCH", url, token, doc.toString());
        if (res.code < 200 || res.code >= 300) {
            throw new IllegalStateException(parseFirebaseError(res.body, "Settings sync failed (" + res.code + ")"));
        }
    }

    private static void restoreSettingsInternal(Context app, String token, String uid, String projectId) throws Exception {
        String url = "https://firestore.googleapis.com/v1/projects/" + projectId
                + "/databases/(default)/documents/users/" + uid + "/settings/auragram";
        HttpResult res = httpJsonAuthRetry(app, "GET", url, token, null);
        if (res.code == 404) return;
        if (res.code < 200 || res.code >= 300) {
            throw new IllegalStateException(parseFirebaseError(res.body, "Settings restore failed (HTTP " + res.code + ")"));
        }
        JSONObject fields = new JSONObject(res.body).optJSONObject("fields");
        if (fields != null) {
            String pStr = readFsString(fields, "payload");
            if (!TextUtils.isEmpty(pStr)) {
                applyAuraConfigJson(new JSONObject(pStr));
            }
        }
    }

    /**
     * Packs ONLY essential lightweight Telegram auth session files (~10-30 KB: tgnet.dat + prefs,
     * skipping heavy cache4.db/media which Telegram Cloud re-syncs automatically).
     */
    private static byte[] packCompactSessionBytes(Context ctx, AuraVaultManager.AccountRecord rec) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        boolean hasTgnet = false;
        boolean hasUserPref = false;
        try (ZipOutputStream zos = new ZipOutputStream(baos)) {
            if (rec.activeSlot >= 0) {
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
                File fDir = rec.activeSlot == 0 ? ctx.getFilesDir() : new File(ctx.getFilesDir(), "account" + rec.activeSlot);
                for (String name : new String[]{"tgnet.dat", "tgnet.dat.bak", "stats2.dat"}) {
                    File f = new File(fDir, name);
                    if (f.exists() && f.isFile() && f.length() > 0) {
                        addFile(zos, f, "files/" + name);
                        if (name.startsWith("tgnet.dat")) hasTgnet = true;
                    }
                }
                File pDir = new File(ctx.getFilesDir().getParentFile(), "shared_prefs");
                String uName = rec.activeSlot == 0 ? "userconfing.xml" : "userconfig" + rec.activeSlot + ".xml";
                File u = new File(pDir, uName);
                if (!u.exists() || u.length() == 0) {
                    File uBak = new File(pDir, uName + ".bak");
                    if (uBak.exists() && uBak.length() > 0) u = uBak;
                }
                File m = new File(pDir, rec.activeSlot == 0 ? "mainconfig.xml" : "mainconfig" + rec.activeSlot + ".xml");
                File n = new File(pDir, rec.activeSlot == 0 ? "Notifications.xml" : "Notifications" + rec.activeSlot + ".xml");
                if (u.exists() && u.length() > 0) { addFile(zos, u, "prefs/userconfing.xml"); hasUserPref = true; }
                if (rec.activeSlot > 0 && m.exists() && m.length() > 0) { addFile(zos, m, "prefs/mainconfig.xml"); }
                if (n.exists() && n.length() > 0) { addFile(zos, n, "prefs/Notifications.xml"); }
            } else {
                File pDir = AuraVaultManager.getProfileDir(ctx, rec.id);
                File fDir = new File(pDir, "files");
                for (String name : new String[]{"tgnet.dat", "tgnet.dat.bak", "stats2.dat"}) {
                    File f = new File(fDir, name);
                    if (f.exists() && f.isFile() && f.length() > 0) {
                        addFile(zos, f, "files/" + name);
                        if (name.startsWith("tgnet.dat")) hasTgnet = true;
                    }
                }
                File prefDir = new File(pDir, "prefs");
                File u = new File(prefDir, "userconfing.xml");
                if (!u.exists() || u.length() == 0) {
                    File uBak = new File(prefDir, "userconfing.xml.bak");
                    if (uBak.exists() && uBak.length() > 0) u = uBak;
                }
                if (u.exists() && u.length() > 0) { addFile(zos, u, "prefs/userconfing.xml"); hasUserPref = true; }
                for (String name : new String[]{"mainconfig.xml", "Notifications.xml"}) {
                    File f = new File(prefDir, name);
                    if (f.exists() && f.isFile() && f.length() > 0) {
                        addFile(zos, f, "prefs/" + name);
                    }
                }
            }
            if (!TextUtils.isEmpty(rec.note)) {
                JSONObject meta = new JSONObject();
                meta.put("note", rec.note);
                zos.putNextEntry(new ZipEntry("meta.json"));
                zos.write(meta.toString().getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
        }
        return (hasTgnet && hasUserPref) ? baos.toByteArray() : null;
    }

    private static String unpackCompactSessionBytes(Context ctx, String vaultId, byte[] zipBytes) throws Exception {
        File profileDir = AuraVaultManager.getProfileDir(ctx, vaultId);
        File stageDir = new File(profileDir.getParentFile(), profileDir.getName() + "_tmp_" + System.currentTimeMillis());
        if (!stageDir.mkdirs() && !stageDir.isDirectory()) {
            throw new java.io.IOException("Could not create staging directory for cloud restore");
        }
        String stageCanon = stageDir.getCanonicalPath();
        String restoredNote = "";
        long totalOut = 0L;
        final long maxOut = 20L * 1024L * 1024L;
        boolean ok = false;
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            ZipEntry entry;
            byte[] buf = new byte[8192];
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.isDirectory()) continue;
                if ("meta.json".equals(entry.getName())) {
                    ByteArrayOutputStream ms = new ByteArrayOutputStream();
                    int n;
                    while ((n = zis.read(buf)) > 0) {
                        totalOut += n;
                        if (totalOut > maxOut) throw new java.io.IOException("Cloud session exceeds 20 MB limit");
                        ms.write(buf, 0, n);
                    }
                    try {
                        restoredNote = optJsonStr(new JSONObject(ms.toString("UTF-8")), "note", "");
                    } catch (Throwable ignore) {
                    }
                    zis.closeEntry();
                    continue;
                }
                File dest = new File(stageDir, entry.getName());
                if (!dest.getCanonicalPath().startsWith(stageCanon + File.separator)) continue;
                if (dest.getParentFile() != null) dest.getParentFile().mkdirs();
                try (BufferedOutputStream out = new BufferedOutputStream(new FileOutputStream(dest))) {
                    int n;
                    while ((n = zis.read(buf)) > 0) {
                        totalOut += n;
                        if (totalOut > maxOut) throw new java.io.IOException("Cloud session exceeds 20 MB limit");
                        out.write(buf, 0, n);
                    }
                }
                zis.closeEntry();
            }
            File oldBak = new File(profileDir.getParentFile(), profileDir.getName() + "_old_" + System.currentTimeMillis());
            boolean hadOld = profileDir.exists() && profileDir.renameTo(oldBak);
            if (!stageDir.renameTo(profileDir)) {
                if (hadOld) oldBak.renameTo(profileDir);
                throw new java.io.IOException("Failed to finalize restored session directory");
            }
            if (hadOld) {
                deleteDirRecursiveQuiet(oldBak);
            }
            ok = true;
            return restoredNote;
        } finally {
            if (!ok && stageDir.exists()) {
                deleteDirRecursiveQuiet(stageDir);
            }
        }
    }

    private static void deleteDirRecursiveQuiet(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) {
                if (k.isDirectory()) deleteDirRecursiveQuiet(k);
                else k.delete();
            }
        }
        f.delete();
    }

    private static void addFile(ZipOutputStream zos, File file, String name) throws Exception {
        zos.putNextEntry(new ZipEntry(name));
        try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) zos.write(buf, 0, n);
        }
        zos.closeEntry();
    }

    private static final class EncryptedBlob {
        String cipherB64;
        String saltB64;
        String ivB64;
    }

    private static EncryptedBlob encryptAesGcm(byte[] plain, String secretSeed) throws Exception {
        SecureRandom rng = new SecureRandom();
        byte[] salt = new byte[16];
        byte[] iv = new byte[12];
        rng.nextBytes(salt);
        rng.nextBytes(iv);
        SecretKeySpec key = deriveKey(secretSeed, salt);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
        byte[] out = cipher.doFinal(plain);
        EncryptedBlob blob = new EncryptedBlob();
        blob.cipherB64 = Base64.encodeToString(out, Base64.NO_WRAP);
        blob.saltB64 = Base64.encodeToString(salt, Base64.NO_WRAP);
        blob.ivB64 = Base64.encodeToString(iv, Base64.NO_WRAP);
        return blob;
    }

    private static byte[] decryptAesGcm(String cipherB64, String saltB64, String ivB64, String secretSeed) throws Exception {
        byte[] salt = Base64.decode(saltB64, Base64.NO_WRAP);
        byte[] iv = Base64.decode(ivB64, Base64.NO_WRAP);
        byte[] enc = Base64.decode(cipherB64, Base64.NO_WRAP);
        SecretKeySpec key = deriveKey(secretSeed, salt);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
        return cipher.doFinal(enc);
    }

    private static SecretKeySpec deriveKey(String seed, byte[] salt) throws Exception {
        String password = "auragram_v1_" + seed;
        try {
            PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, 10000, 256);
            byte[] keyBytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            return new SecretKeySpec(keyBytes, "AES");
        } catch (NoSuchAlgorithmException e) {
            // Android 6.0-7.1 (API 23-25) lacks PBKDF2WithHmacSHA256 in SecretKeyFactory:
            // RFC 2898 PBKDF2-HMAC-SHA256 fallback produces bit-for-bit identical 256-bit keys.
            byte[] keyBytes = pbkdf2HmacSha256(password.getBytes(StandardCharsets.UTF_8), salt, 10000, 32);
            return new SecretKeySpec(keyBytes, "AES");
        }
    }

    private static byte[] pbkdf2HmacSha256(byte[] password, byte[] salt, int iterations, int dkLen) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(password, "HmacSHA256"));
        int hLen = mac.getMacLength();
        int blocks = (dkLen + hLen - 1) / hLen;
        byte[] out = new byte[dkLen];
        byte[] saltBlock = new byte[salt.length + 4];
        System.arraycopy(salt, 0, saltBlock, 0, salt.length);
        int outPos = 0;
        for (int b = 1; b <= blocks; b++) {
            saltBlock[salt.length] = (byte) (b >>> 24);
            saltBlock[salt.length + 1] = (byte) (b >>> 16);
            saltBlock[salt.length + 2] = (byte) (b >>> 8);
            saltBlock[salt.length + 3] = (byte) b;
            byte[] u = mac.doFinal(saltBlock);
            byte[] t = new byte[u.length];
            System.arraycopy(u, 0, t, 0, u.length);
            for (int i = 1; i < iterations; i++) {
                u = mac.doFinal(u);
                for (int j = 0; j < t.length; j++) t[j] ^= u[j];
            }
            int copyLen = Math.min(hLen, dkLen - outPos);
            System.arraycopy(t, 0, out, outPos, copyLen);
            outPos += copyLen;
        }
        return out;
    }

    private static JSONObject fsString(String v) throws Exception {
        return new JSONObject().put("stringValue", v != null ? v : "");
    }

    private static JSONObject fsInt(long v) throws Exception {
        return new JSONObject().put("integerValue", String.valueOf(v));
    }

    private static JSONObject fsBool(boolean v) throws Exception {
        return new JSONObject().put("booleanValue", v);
    }

    private static String readFsString(JSONObject fields, String key) {
        JSONObject f = fields.optJSONObject(key);
        return f != null ? optJsonStr(f, "stringValue", "") : "";
    }

    private static long readFsLong(JSONObject fields, String key) {
        JSONObject f = fields.optJSONObject(key);
        if (f == null) return 0L;
        try {
            return Long.parseLong(optJsonStr(f, "integerValue", "0"));
        } catch (Exception e) {
            return 0L;
        }
    }

    private static boolean readFsBool(JSONObject fields, String key) {
        JSONObject f = fields.optJSONObject(key);
        return f != null && f.optBoolean("booleanValue", false);
    }

    private static final class HttpResult {
        int code;
        String body;
    }

    private static HttpResult httpJsonAuthRetry(Context app, String method, String urlStr, String bearerToken, String jsonBody) throws Exception {
        HttpResult res = httpJson(method, urlStr, bearerToken, jsonBody);
        if (res.code == 401 && app != null && isSignedIn(app)) {
            prefs(app).edit().remove(KEY_ID_TOKEN).apply();
            String freshToken = ensureFreshIdToken(app);
            res = httpJson(method, urlStr, freshToken, jsonBody);
        }
        return res;
    }

    private static HttpResult httpJson(String method, String urlStr, String bearerToken, String jsonBody) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        try {
            conn.setInstanceFollowRedirects(false);
            try {
                conn.setRequestMethod(method);
            } catch (java.net.ProtocolException pe) {
                if ("PATCH".equalsIgnoreCase(method)) {
                    conn.setRequestMethod("POST");
                    conn.setRequestProperty("X-HTTP-Method-Override", "PATCH");
                } else {
                    throw pe;
                }
            }
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(15000);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            conn.setRequestProperty("User-Agent", "AuraGram/45.7");
            if (!TextUtils.isEmpty(bearerToken)) {
                conn.setRequestProperty("Authorization", "Bearer " + bearerToken);
            }
            if (jsonBody != null) {
                conn.setDoOutput(true);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(jsonBody.getBytes(StandardCharsets.UTF_8));
                }
            }
            HttpResult res = new HttpResult();
            res.code = conn.getResponseCode();
            res.body = readStream(res.code >= 400 ? conn.getErrorStream() : conn.getInputStream());
            return res;
        } finally {
            conn.disconnect();
        }
    }

    private static String readStream(InputStream in) throws Exception {
        if (in == null) return "";
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            char[] buf = new char[8192];
            int n;
            int maxChars = 16_777_216;
            while ((n = br.read(buf)) != -1) {
                int take = Math.min(n, maxChars - sb.length());
                if (take > 0) sb.append(buf, 0, take);
                if (sb.length() >= maxChars) break;
            }
        }
        return sb.toString();
    }

    private static String parseFirebaseError(String body, String fallback) {
        try {
            JSONObject o = new JSONObject(body);
            JSONObject err = o.optJSONObject("error");
            if (err != null) {
                String msg = optJsonStr(err, "message", "");
                if (!TextUtils.isEmpty(msg)) {
                    String up = msg.trim().toUpperCase(Locale.US);
                    if (up.startsWith("INVALID_LOGIN_CREDENTIALS") || up.startsWith("INVALID_PASSWORD")) {
                        return "Incorrect email or password.";
                    }
                    if (up.startsWith("EMAIL_NOT_FOUND")) {
                        return "No account found for that email address.";
                    }
                    if (up.startsWith("EMAIL_EXISTS")) {
                        return "An account already exists with that email.";
                    }
                    if (up.startsWith("INVALID_EMAIL")) {
                        return "Please enter a valid email address.";
                    }
                    if (up.startsWith("WEAK_PASSWORD")) {
                        return "Password is too weak \u2014 use at least 6 characters.";
                    }
                    if (up.startsWith("TOO_MANY_ATTEMPTS_TRY_LATER")) {
                        return "Too many attempts \u2014 please wait a few minutes and try again.";
                    }
                    if (up.startsWith("USER_DISABLED")) {
                        return "This account has been disabled.";
                    }
                    if (up.startsWith("OPERATION_NOT_ALLOWED")) {
                        return "This sign-in method isn't enabled right now.";
                    }
                    if (up.startsWith("PERMISSION_DENIED")) {
                        return "Access denied \u2014 please sign in again.";
                    }
                    if (up.startsWith("UNAUTHENTICATED")) {
                        return "Your session expired \u2014 please sign in again.";
                    }
                    if (up.startsWith("QUOTA_EXCEEDED")) {
                        return "Cloud daily limit reached \u2014 please try again later.";
                    }
                    return msg;
                }
            }
        } catch (Throwable ignore) {
        }
        return fallback;
    }

    private static void post(CloudCallback cb, boolean ok, String msg) {
        if (cb != null) {
            AndroidUtilities.runOnUIThread(() -> cb.onComplete(ok, msg));
        }
    }
}
