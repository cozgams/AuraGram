package org.auragram;

import android.app.Activity;
import android.content.Context;
import android.os.Build;
import android.text.TextUtils;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.BuildVars;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.browser.Browser;
import org.telegram.ui.ActionBar.AlertDialog;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 100% Free 1-Tap Update Checker using GitHub Releases API (cozgams/AuraGram).
 */
public final class AuraUpdateChecker {

    private static final String LATEST_RELEASE_API = "https://api.github.com/repos/cozgams/AuraGram/releases/latest";
    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor();

    private AuraUpdateChecker() {
    }

    public static void checkForUpdates(Activity activity) {
        if (activity == null) return;
        Toast.makeText(activity, "Checking GitHub Releases for updates...", Toast.LENGTH_SHORT).show();
        final Context app = activity.getApplicationContext();
        EXEC.execute(() -> {
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(LATEST_RELEASE_API).openConnection();
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(10000);
                conn.setRequestProperty("Accept", "application/vnd.github+json");
                conn.setRequestProperty("User-Agent", "AuraGram-Android/" + BuildVars.BUILD_VERSION_STRING);
                int code = conn.getResponseCode();
                if (code != 200) {
                    showToast(activity, "Could not reach GitHub (" + code + ")");
                    return;
                }
                StringBuilder sb = new StringBuilder();
                try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) sb.append(line);
                }
                conn.disconnect();
                conn = null;
                JSONObject rel = new JSONObject(sb.toString());
                String tag = rel.optString("tag_name", "");
                String title = rel.optString("name", tag);
                String htmlUrl = rel.optString("html_url", "https://github.com/cozgams/AuraGram/releases");
                String apkUrl = htmlUrl;
                long apkSize = 0;

                JSONArray assets = rel.optJSONArray("assets");
                if (assets != null) {
                    for (int i = 0; i < assets.length(); i++) {
                        JSONObject a = assets.optJSONObject(i);
                        if (a != null && a.optString("name", "").endsWith(".apk")) {
                            String dl = a.optString("browser_download_url", "");
                            if (!TextUtils.isEmpty(dl)) {
                                apkUrl = dl;
                                apkSize = a.optLong("size", 0L);
                                break;
                            }
                        }
                    }
                }

                final String finalTag = tag;
                final String finalTitle = !TextUtils.isEmpty(title) ? title : "AuraGram Latest";
                final String finalApkUrl = apkUrl;
                final String sizeStr = apkSize > 0 ? (" (" + AuraCacheManager.formatBytes(apkSize) + ")") : "";

                AndroidUtilities.runOnUIThread(() -> {
                    if (activity.isFinishing() || (Build.VERSION.SDK_INT >= 17 && activity.isDestroyed())) return;
                    AlertDialog.Builder b = new AlertDialog.Builder(activity);
                    b.setTitle("AuraGram Update");
                    b.setMessage(finalTitle + "\nTag: " + finalTag + sizeStr + "\nInstalled: AuraGram " + BuildVars.BUILD_VERSION_STRING + " (7421)\n\nTap Download APK to install the latest build.");
                    b.setPositiveButton("Download APK", (d, w) -> Browser.openUrl(app, finalApkUrl));
                    b.setNegativeButton("Close", null);
                    b.show();
                });
            } catch (Throwable e) {
                FileLog.e(e);
                showToast(activity, "Update check failed: " + e.getMessage());
            } finally {
                if (conn != null) conn.disconnect();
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
