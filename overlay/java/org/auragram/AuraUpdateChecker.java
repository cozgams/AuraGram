package org.auragram;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.BuildVars;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.browser.Browser;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;

import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 100% Free In-App Updater using GitHub Releases API (cozgams/AuraGram).
 * - Detects CI build number (-ci-XX) vs AuraConfig.BUILD_NUMBER
 * - Streams signed APK with progress bar + Cancel (handles 301/302/307/308 redirects safely)
 * - Launches system package installer via FileProvider + guides unknown-sources permission if needed
 */
public final class AuraUpdateChecker {

    private static final String CDN_MANIFEST_URL = "https://auragram-dl.pages.dev/latest.json";
    private static final String LATEST_RELEASE_API = "https://api.github.com/repos/cozgams/AuraGram/releases/latest";
    private static final ExecutorService EXEC = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "AuraUpdater");
        t.setDaemon(true);
        return t;
    });
    private static final AtomicBoolean CHECKING = new AtomicBoolean(false);
    private static final AtomicBoolean DOWNLOADING = new AtomicBoolean(false);
    private static final Pattern CI_NUM_RE = Pattern.compile("-ci-(\\d+)");

    private AuraUpdateChecker() {
    }

    private static int parseCiBuild(String tag) {
        if (TextUtils.isEmpty(tag)) return 0;
        Matcher m = CI_NUM_RE.matcher(tag);
        if (m.find()) {
            try {
                return Integer.parseInt(m.group(1));
            } catch (Throwable ignore) {
            }
        }
        return 0;
    }

    private static String optJsonStr(JSONObject o, String key, String def) {
        if (o == null || !o.has(key) || o.isNull(key)) return def;
        return o.optString(key, def);
    }

    public static void checkForUpdates(BaseFragment host) {
        checkForUpdatesInternal(host != null ? host.getParentActivity() : null, host);
    }

    public static void checkForUpdates(Activity activity) {
        checkForUpdatesInternal(activity, null);
    }

    private static void checkForUpdatesInternal(Activity activity, BaseFragment host) {
        if (activity == null || activity.isFinishing() || (Build.VERSION.SDK_INT >= 17 && activity.isDestroyed())) return;
        if (!CHECKING.compareAndSet(false, true)) {
            showNotice(activity, host, "Already checking for updates...", false);
            return;
        }
        showNotice(activity, host, "Checking for updates...", false);
        EXEC.execute(() -> {
            try {
                String jsonBody = fetchReleaseManifestJson(CDN_MANIFEST_URL, false);
                if (!TextUtils.isEmpty(jsonBody)) {
                    try {
                        JSONObject cdnRel = new JSONObject(jsonBody);
                        if (parseCiBuild(optJsonStr(cdnRel, "tag_name", "")) <= AuraConfig.BUILD_NUMBER) {
                            String ghBody = fetchReleaseManifestJson(LATEST_RELEASE_API, true);
                            if (!TextUtils.isEmpty(ghBody)) {
                                JSONObject ghRel = new JSONObject(ghBody);
                                if (parseCiBuild(optJsonStr(ghRel, "tag_name", "")) > parseCiBuild(optJsonStr(cdnRel, "tag_name", ""))) {
                                    jsonBody = ghBody;
                                }
                            }
                        }
                    } catch (Throwable ignore) {
                    }
                } else {
                    jsonBody = fetchReleaseManifestJson(LATEST_RELEASE_API, true);
                }
                if (TextUtils.isEmpty(jsonBody)) {
                    showNotice(activity, host, "Could not reach AuraGram release mirror or GitHub", true);
                    return;
                }

                JSONObject rel = new JSONObject(jsonBody);
                String tag = optJsonStr(rel, "tag_name", "");
                String title = optJsonStr(rel, "name", tag);
                String notes = optJsonStr(rel, "body", "")
                        .replaceAll("(?m)^#{1,6}\\s*", "")
                        .replace("**", "")
                        .replace("`", "")
                        .trim();
                if (notes.length() > 600) {
                    notes = notes.substring(0, 600).trim() + "...";
                }
                String htmlUrl = optJsonStr(rel, "html_url", "https://github.com/cozgams/AuraGram/releases");
                String apkUrl = "";
                long apkSize = 0L;
                String assetSha = "";

                JSONArray assets = rel.optJSONArray("assets");
                if (assets != null) {
                    for (int i = 0; i < assets.length(); i++) {
                        JSONObject a = assets.optJSONObject(i);
                        if (a != null && optJsonStr(a, "name", "").endsWith(".apk")) {
                            String dl = optJsonStr(a, "browser_download_url", "");
                            if (!TextUtils.isEmpty(dl)) {
                                apkUrl = dl;
                                apkSize = a.optLong("size", 0L);
                                String dig = optJsonStr(a, "digest", "").trim().toLowerCase(Locale.US);
                                if (dig.startsWith("sha256:")) dig = dig.substring(7);
                                if (dig.matches("^[0-9a-f]{64}$")) assetSha = dig;
                                break;
                            }
                        }
                    }
                }
                if (TextUtils.isEmpty(apkUrl)) {
                    apkUrl = optJsonStr(rel, "download_url", "");
                }
                if (apkSize <= 0) {
                    apkSize = rel.optLong("size", 0L);
                }
                String topSha = optJsonStr(rel, "sha256", "").trim().toLowerCase(Locale.US);
                final String finalSha256 = topSha.matches("^[0-9a-f]{64}$") ? topSha : assetSha;

                final int remoteBuild = parseCiBuild(tag);
                final boolean isUpToDate = AuraConfig.BUILD_NUMBER > 0 && remoteBuild > 0 && remoteBuild <= AuraConfig.BUILD_NUMBER;
                final String finalTitle = !TextUtils.isEmpty(title) ? title : "AuraGram Latest";
                final String finalTag = tag;
                final String finalNotes = notes;
                final String finalHtmlUrl = htmlUrl;
                final String finalApkUrl = apkUrl;
                final long finalApkSize = apkSize;
                final String sizeStr = apkSize > 0 ? (" (" + AuraCacheManager.formatBytes(apkSize) + ")") : "";

                AndroidUtilities.runOnUIThread(() -> {
                    if (activity.isFinishing() || (Build.VERSION.SDK_INT >= 17 && activity.isDestroyed())) return;
                    AlertDialog.Builder b = new AlertDialog.Builder(activity);
                    if (isUpToDate) {
                        b.setTitle("AuraGram is Up to Date");
                    } else if (AuraConfig.BUILD_NUMBER > 0 && remoteBuild > AuraConfig.BUILD_NUMBER) {
                        b.setTitle("Update Available (Build #" + remoteBuild + ")");
                    } else {
                        b.setTitle("Latest Release");
                    }

                    StringBuilder msg = new StringBuilder();
                    msg.append(finalTitle).append("\n");
                    msg.append("Latest Tag: ").append(finalTag).append(sizeStr).append("\n");
                    msg.append("Installed: AuraGram ").append(AuraConfig.getVersionSummary());
                    if (!TextUtils.isEmpty(finalNotes)) {
                        msg.append("\n\nRelease Notes:\n").append(finalNotes);
                    }
                    b.setMessage(msg.toString());

                    if (!TextUtils.isEmpty(finalApkUrl)) {
                        b.setPositiveButton(isUpToDate ? "Re-download & Install" : "Download & Install", (d, w) ->
                                AndroidUtilities.runOnUIThread(() -> {
                                    if (!activity.isFinishing() && (Build.VERSION.SDK_INT < 17 || !activity.isDestroyed())) {
                                        downloadAndInstallApk(activity, finalApkUrl, finalTag, finalApkSize, finalSha256);
                                    }
                                }));
                        b.setNeutralButton("Browser", (d, w) -> Browser.openUrl(activity, finalApkUrl));
                        b.setNegativeButton(isUpToDate ? "Close" : "Later", null);
                    } else {
                        b.setPositiveButton("Open Releases", (d, w) -> Browser.openUrl(activity, finalHtmlUrl));
                        b.setNegativeButton("Close", null);
                    }
                    b.show();
                });
            } catch (Throwable e) {
                FileLog.e(e);
                showNotice(activity, host, AuraUiHelper.friendlyNetworkError(e, "Update check failed"), true);
            } finally {
                CHECKING.set(false);
            }
        });
    }

    private static String fetchReleaseManifestJson(String urlStr, boolean isGitHubApi) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("Accept", isGitHubApi ? "application/vnd.github+json" : "application/json");
            conn.setRequestProperty("User-Agent", "AuraGram-Android/" + BuildVars.BUILD_VERSION_STRING);
            int code = conn.getResponseCode();
            if (code != 200) {
                return null;
            }
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null && sb.length() < 262_144) {
                    sb.append(line);
                }
            }
            String txt = sb.toString().trim();
            if (txt.isEmpty()) return null;
            JSONObject probe = new JSONObject(txt);
            return !TextUtils.isEmpty(optJsonStr(probe, "tag_name", "")) ? txt : null;
        } catch (Throwable ignore) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static boolean isAllowedUpdateUrl(String rawUrl) {
        if (TextUtils.isEmpty(rawUrl)) return false;
        try {
            java.net.URL u = new java.net.URL(rawUrl.trim());
            if (!"https".equalsIgnoreCase(u.getProtocol())) return false;
            String host = u.getHost() != null ? u.getHost().toLowerCase(Locale.US) : "";
            return "github.com".equals(host)
                    || "auragram-dl.pages.dev".equals(host)
                    || "objects.githubusercontent.com".equals(host)
                    || "release-assets.githubusercontent.com".equals(host)
                    || host.endsWith(".githubusercontent.com");
        } catch (Throwable ignore) {
            return false;
        }
    }

    private static String sha256FileHex(File f) {
        try (InputStream is = new java.io.BufferedInputStream(new java.io.FileInputStream(f))) {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[16384];
            int n;
            while ((n = is.read(buf)) > 0) md.update(buf, 0, n);
            return bytesToHex(md.digest());
        } catch (Throwable ignore) {
            return "";
        }
    }

    private static String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format(Locale.US, "%02x", b & 0xFF));
        return sb.toString();
    }

    public static void downloadAndInstallApk(Activity activity, String apkUrl, String tag, long expectedSize) {
        downloadAndInstallApk(activity, apkUrl, tag, expectedSize, "");
    }

    public static void downloadAndInstallApk(Activity activity, String apkUrl, String tag, long expectedSize, String expectedSha256) {
        if (activity == null || activity.isFinishing()
                || (Build.VERSION.SDK_INT >= 17 && activity.isDestroyed())
                || TextUtils.isEmpty(apkUrl)) {
            return;
        }
        if (!isAllowedUpdateUrl(apkUrl)) {
            showToast(activity, "Blocked untrusted update download URL");
            return;
        }
        final String wantSha = expectedSha256 != null ? expectedSha256.trim().toLowerCase(Locale.US) : "";
        final boolean checkSha = wantSha.matches("^[0-9a-f]{64}$");
        if (!DOWNLOADING.compareAndSet(false, true)) {
            showToast(activity, "An update download is already in progress");
            return;
        }
        final Context app = activity.getApplicationContext();
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final AtomicReference<HttpURLConnection> activeConn = new AtomicReference<>();

        LinearLayout wrap = new LinearLayout(activity);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(AndroidUtilities.dp(22), AndroidUtilities.dp(12), AndroidUtilities.dp(22), AndroidUtilities.dp(8));

        TextView statusTv = new TextView(activity);
        statusTv.setText("Connecting to download server...");
        statusTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        statusTv.setTextColor(AuraUiHelper.textPrimary());
        wrap.addView(statusTv);

        ProgressBar bar = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setProgress(0);
        bar.setIndeterminate(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = AndroidUtilities.dp(12);
        wrap.addView(bar, lp);

        final Runnable cancelAction = () -> {
            cancelled.set(true);
            final HttpURLConnection c = activeConn.get();
            if (c != null) {
                Thread cancelThread = new Thread(() -> {
                    try {
                        c.disconnect();
                    } catch (Throwable ignore) {
                    }
                }, "AuraUpdateCancel");
                cancelThread.setDaemon(true);
                cancelThread.start();
            }
        };

        AlertDialog.Builder pb = new AlertDialog.Builder(activity);
        pb.setTitle("Downloading Update");
        pb.setView(wrap);
        pb.setNegativeButton("Cancel", (d, w) -> cancelAction.run());
        final android.app.Application appObj = activity.getApplication();
        final android.app.Application.ActivityLifecycleCallbacks[] lifeRef = new android.app.Application.ActivityLifecycleCallbacks[1];
        final Runnable unregisterLife = () -> {
            if (appObj != null && lifeRef[0] != null) {
                try { appObj.unregisterActivityLifecycleCallbacks(lifeRef[0]); } catch (Throwable ignore) {}
                lifeRef[0] = null;
            }
        };
        AlertDialog progDlg = pb.create();
        progDlg.setCanceledOnTouchOutside(false);
        progDlg.setOnCancelListener(d -> cancelAction.run());
        progDlg.setOnDismissListener(d -> unregisterLife.run());
        if (appObj != null) {
            lifeRef[0] = new android.app.Application.ActivityLifecycleCallbacks() {
                @Override public void onActivityCreated(Activity a, android.os.Bundle b) {}
                @Override public void onActivityStarted(Activity a) {}
                @Override public void onActivityResumed(Activity a) {}
                @Override public void onActivityPaused(Activity a) {}
                @Override public void onActivityStopped(Activity a) {}
                @Override public void onActivitySaveInstanceState(Activity a, android.os.Bundle b) {}
                @Override public void onActivityDestroyed(Activity a) {
                    if (a == activity) {
                        cancelAction.run();
                        try { if (progDlg.isShowing()) progDlg.dismiss(); } catch (Throwable ignore) {}
                        unregisterLife.run();
                    }
                }
            };
            appObj.registerActivityLifecycleCallbacks(lifeRef[0]);
        }
        try {
            progDlg.show();
        } catch (Throwable t) {
            unregisterLife.run();
            DOWNLOADING.set(false);
            return;
        }

        EXEC.execute(() -> {
            File partFile = null;
            HttpURLConnection conn = null;
            try {
                File dlDir;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    dlDir = new File(app.getFilesDir(), "cache");
                } else {
                    dlDir = app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                    if (dlDir == null) dlDir = new File(app.getFilesDir(), "cache");
                }
                if (!dlDir.exists()) dlDir.mkdirs();

                String safeTag = !TextUtils.isEmpty(tag) ? tag.replaceAll("[^a-zA-Z0-9._-]+", "_") : "latest";
                File outFile = new File(dlDir, "AuraGram-" + safeTag + ".apk");
                partFile = new File(dlDir, "AuraGram-" + safeTag + ".apk.part");

                // Prune older downloaded release APKs in dlDir while preserving an exact cached hit
                File[] existing = dlDir.listFiles();
                if (existing != null) {
                    for (File f : existing) {
                        String n = f.getName();
                        if (n.startsWith("AuraGram-") && (n.endsWith(".apk") || n.endsWith(".apk.part"))
                                && !n.equals(outFile.getName())) {
                            f.delete();
                        }
                    }
                }
                if (outFile.exists() && expectedSize > 0 && outFile.length() == expectedSize
                        && (!checkSha || wantSha.equals(sha256FileHex(outFile)))) {
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
                        try { outFile.setReadable(true, false); } catch (Throwable ignore) {}
                    }
                    AndroidUtilities.runOnUIThread(() -> {
                        unregisterLife.run();
                        if (activity.isFinishing() || (Build.VERSION.SDK_INT >= 17 && activity.isDestroyed())) return;
                        try {
                            if (progDlg.isShowing()) progDlg.dismiss();
                        } catch (Throwable ignore) {
                        }
                        launchApkInstaller(activity, outFile);
                    });
                    return;
                }
                if (outFile.exists() && checkSha && !wantSha.equals(sha256FileHex(outFile))) {
                    outFile.delete();
                }
                if (partFile.exists()) partFile.delete();

                String currentUrl = apkUrl;
                for (int hop = 0; hop < 6; hop++) {
                    if (cancelled.get()) throw new InterruptedException("Cancelled");
                    if (!isAllowedUpdateUrl(currentUrl)) {
                        throw new SecurityException("Blocked redirect to untrusted host");
                    }
                    conn = (HttpURLConnection) new URL(currentUrl).openConnection();
                    activeConn.set(conn);
                    conn.setInstanceFollowRedirects(false);
                    conn.setConnectTimeout(12000);
                    conn.setReadTimeout(25000);
                    conn.setRequestProperty("User-Agent", "AuraGram-Android/" + BuildVars.BUILD_VERSION_STRING);
                    int code = conn.getResponseCode();
                    if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                        String loc = conn.getHeaderField("Location");
                        activeConn.compareAndSet(conn, null);
                        conn.disconnect();
                        conn = null;
                        if (TextUtils.isEmpty(loc)) {
                            throw new IllegalStateException("Redirect without Location header");
                        }
                        currentUrl = new URL(new URL(currentUrl), loc).toString();
                        continue;
                    }
                    if (code != 200) {
                        throw new IllegalStateException("HTTP " + code);
                    }
                    break;
                }
                if (conn == null) {
                    throw new IllegalStateException("Too many redirects");
                }

                long totalBytes = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N
                        ? conn.getContentLengthLong()
                        : conn.getContentLength();
                if (totalBytes <= 0 && expectedSize > 0) totalBytes = expectedSize;
                final long totalFinal = totalBytes;
                final java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");

                try (InputStream is = conn.getInputStream();
                     BufferedOutputStream bos = new BufferedOutputStream(new FileOutputStream(partFile))) {
                    byte[] buf = new byte[16384];
                    long downloaded = 0L;
                    long lastUiMs = 0L;
                    int n;
                    while ((n = is.read(buf)) > 0) {
                        if (cancelled.get()) {
                            throw new InterruptedException("Download cancelled");
                        }
                        bos.write(buf, 0, n);
                        md.update(buf, 0, n);
                        downloaded += n;
                        long now = System.currentTimeMillis();
                        if (now - lastUiMs >= 180L || (totalFinal > 0 && downloaded >= totalFinal)) {
                            lastUiMs = now;
                            final long dFinal = downloaded;
                            AndroidUtilities.runOnUIThread(() -> {
                                if (activity.isFinishing() || (Build.VERSION.SDK_INT >= 17 && activity.isDestroyed()) || !progDlg.isShowing()) return;
                                if (totalFinal > 0) {
                                    int pct = (int) Math.min(100L, (dFinal * 100L) / totalFinal);
                                    bar.setIndeterminate(false);
                                    bar.setProgress(pct);
                                    statusTv.setText("Downloaded " + AuraCacheManager.formatBytes(dFinal)
                                            + " / " + AuraCacheManager.formatBytes(totalFinal) + " (" + pct + "%)");
                                } else {
                                    bar.setIndeterminate(true);
                                    statusTv.setText("Downloaded " + AuraCacheManager.formatBytes(dFinal));
                                }
                            });
                        }
                    }
                }

                if (cancelled.get()) {
                    throw new InterruptedException("Download cancelled");
                }
                if (!partFile.exists() || partFile.length() < 1_000_000L
                        || (expectedSize > 0 && partFile.length() != expectedSize)) {
                    throw new IllegalStateException("Downloaded APK verification failed (size " + partFile.length() + ")");
                }
                if (checkSha) {
                    String gotSha = bytesToHex(md.digest());
                    if (!wantSha.equals(gotSha)) {
                        partFile.delete();
                        throw new SecurityException("APK SHA-256 verification failed");
                    }
                }
                if (outFile.exists()) outFile.delete();
                if (!partFile.renameTo(outFile)) {
                    throw new IllegalStateException("Could not finalize downloaded APK file");
                }
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
                    try { outFile.setReadable(true, false); } catch (Throwable ignore) {}
                }

                AndroidUtilities.runOnUIThread(() -> {
                    unregisterLife.run();
                    if (activity.isFinishing() || (Build.VERSION.SDK_INT >= 17 && activity.isDestroyed())) return;
                    try {
                        if (progDlg.isShowing()) progDlg.dismiss();
                    } catch (Throwable ignore) {
                    }
                    launchApkInstaller(activity, outFile);
                });
            } catch (Throwable e) {
                if (partFile != null && partFile.exists()) partFile.delete();
                final boolean wasCancelled = cancelled.get() || (e instanceof InterruptedException);
                AndroidUtilities.runOnUIThread(() -> {
                    unregisterLife.run();
                    if (activity.isFinishing() || (Build.VERSION.SDK_INT >= 17 && activity.isDestroyed())) return;
                    try {
                        if (progDlg.isShowing()) progDlg.dismiss();
                    } catch (Throwable ignore) {
                    }
                    if (!wasCancelled) {
                        showToast(activity, AuraUiHelper.friendlyNetworkError(e, "Download failed"));
                    } else {
                        showToast(activity, "Update download cancelled");
                    }
                });
            } finally {
                DOWNLOADING.set(false);
                activeConn.set(null);
                if (conn != null) conn.disconnect();
            }
        });
    }

    public static void launchApkInstaller(Activity activity, File apkFile) {
        if (activity == null || activity.isFinishing()
                || (Build.VERSION.SDK_INT >= 17 && activity.isDestroyed())
                || apkFile == null || !apkFile.exists()) {
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !activity.getPackageManager().canRequestPackageInstalls()) {
            AlertDialog.Builder perm = new AlertDialog.Builder(activity);
            perm.setTitle("Allow App Installs");
            perm.setMessage("AuraGram needs permission to install the downloaded APK ("
                    + apkFile.getName() + "). Enable 'Allow from this source' on the next screen, then tap Install again.");
            perm.setPositiveButton("Open Settings", (d, w) -> {
                try {
                    Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + activity.getPackageName()));
                    activity.startActivity(i);
                } catch (Throwable e) {
                    showToast(activity, "Enable Install unknown apps in Android Settings");
                }
                AndroidUtilities.runOnUIThread(() -> {
                    if (!activity.isFinishing() && (Build.VERSION.SDK_INT < 17 || !activity.isDestroyed())) {
                        AlertDialog.Builder retry = new AlertDialog.Builder(activity);
                        retry.setTitle("Ready to Install");
                        retry.setMessage("After enabling 'Allow from this source', tap Install Now.");
                        retry.setPositiveButton("Install Now", (rd, rw) -> AndroidUtilities.runOnUIThread(() -> launchApkInstaller(activity, apkFile)));
                        retry.setNegativeButton("Later", null);
                        retry.show();
                    }
                });
            });
            perm.setNeutralButton("Retry Install", (d, w) -> AndroidUtilities.runOnUIThread(() -> launchApkInstaller(activity, apkFile)));
            perm.setNegativeButton("Cancel", null);
            perm.show();
            return;
        }
        try {
            Uri uri;
            Intent install = new Intent(Intent.ACTION_VIEW);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                uri = FileProvider.getUriForFile(activity, ApplicationLoader.getApplicationId() + ".provider", apkFile);
                install.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            } else {
                uri = Uri.fromFile(apkFile);
                install.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            install.setDataAndType(uri, "application/vnd.android.package-archive");
            activity.startActivity(install);
        } catch (Throwable e) {
            FileLog.e(e);
            showToast(activity, "Could not open APK installer");
        }
    }

    private static void showNotice(Activity act, BaseFragment host, String msg, boolean isError) {
        AndroidUtilities.runOnUIThread(() -> {
            if (host != null && host.getParentActivity() != null
                    && !host.getParentActivity().isFinishing()
                    && (Build.VERSION.SDK_INT < 17 || !host.getParentActivity().isDestroyed())) {
                if (isError) AuraUiHelper.showErrorBulletin(host, msg);
                else AuraUiHelper.showInfoBulletin(host, msg);
                return;
            }
            if (act != null && !act.isFinishing() && (Build.VERSION.SDK_INT < 17 || !act.isDestroyed())) {
                Toast.makeText(act, msg, isError ? Toast.LENGTH_LONG : Toast.LENGTH_SHORT).show();
            }
        });
    }

    private static void showToast(Activity act, String msg) {
        AndroidUtilities.runOnUIThread(() -> {
            if (!act.isFinishing() && (Build.VERSION.SDK_INT < 17 || !act.isDestroyed())) {
                Toast.makeText(act, msg, Toast.LENGTH_LONG).show();
            }
        });
    }
}
