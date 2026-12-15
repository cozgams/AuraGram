package org.auragram;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.net.Uri;
import android.text.TextUtils;
import android.webkit.CookieManager;
import android.webkit.WebStorage;

import org.telegram.messenger.ApplicationLoader;

import java.io.File;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.List;

/**
 * Telegram Mini App Power Utilities:
 * - Captures exact full launch URL (including #tgWebAppData=... BEFORE the page redirects/strips hash)
 * - 1-tap Copy Full WebApp URL & 1-tap Copy decoded tgWebAppData (initData)
 * - In-memory ring buffer of last 10 opened Mini App URLs (also readable by Aura AI)
 * - 1-tap Clear Mini App WebView Cache & Cookies (huge RAM/storage saver on 4/64 phones)
 */
public final class AuraWebAppHelper {

    public static final class WebAppEntry {
        public final String botTitle;
        public final String fullUrl;
        public final long openedMs;

        public WebAppEntry(String botTitle, String fullUrl, long openedMs) {
            this.botTitle = botTitle != null ? botTitle : "Mini App";
            this.fullUrl = fullUrl != null ? fullUrl : "";
            this.openedMs = openedMs;
        }
    }

    public static final String[] PLATFORM_VALUES = new String[]{"android", "ios", "tdesktop", "weba"};
    public static final String[] PLATFORM_LABELS = new String[]{"Android (Default)", "iOS", "Desktop", "Web"};

    private static final List<WebAppEntry> RECENT = new ArrayList<>();
    private static volatile String lastCapturedUrl = "";

    private AuraWebAppHelper() {
    }

    public static synchronized void recordWebAppUrl(String botTitle, String url) {
        if (TextUtils.isEmpty(url)) return;
        lastCapturedUrl = url;
        RECENT.add(0, new WebAppEntry(botTitle, url, System.currentTimeMillis()));
        while (RECENT.size() > 10) {
            RECENT.remove(RECENT.size() - 1);
        }
    }

    public static String getLastCapturedUrl() {
        return lastCapturedUrl != null ? lastCapturedUrl : "";
    }

    public static synchronized List<WebAppEntry> getRecentUrls() {
        return new ArrayList<>(RECENT);
    }

    public static synchronized void clearRecentUrls() {
        RECENT.clear();
        lastCapturedUrl = "";
    }

    /**
     * Extracts and URL-decodes the exact tgWebAppData (initData) string from a Mini App launch URL.
     */
    public static String extractTgWebAppData(String url) {
        if (TextUtils.isEmpty(url)) return "";
        try {
            int hashIdx = url.indexOf('#');
            String frag = hashIdx >= 0 ? url.substring(hashIdx + 1) : url;
            String[] pairs = frag.split("&");
            for (String p : pairs) {
                if (p.startsWith("tgWebAppData=")) {
                    String raw = p.substring("tgWebAppData=".length());
                    return URLDecoder.decode(raw, "UTF-8");
                }
            }
            // Fallback query parameter check
            Uri u = Uri.parse(url);
            String q = u.getQueryParameter("tgWebAppData");
            if (!TextUtils.isEmpty(q)) return q;
        } catch (Throwable ignore) {
        }
        return "";
    }

    public static String applyPlatformOverride(String url) {
        if (TextUtils.isEmpty(url)) return url;
        int mode = AuraConfig.miniAppPlatformMode;
        if (mode <= 0 || mode >= PLATFORM_VALUES.length) return url;
        String target = PLATFORM_VALUES[mode];
        if (url.contains("tgWebAppPlatform=")) {
            return url.replaceAll("tgWebAppPlatform=[^&#]+", "tgWebAppPlatform=" + target);
        }
        return url;
    }

    public static void copyToClipboard(Context ctx, String label, String text) {
        Context app = ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
        if (app == null || TextUtils.isEmpty(text)) return;
        ClipboardManager cm = (ClipboardManager) app.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, text));
        }
    }

    /**
     * Clears WebView HTTP cache, cookies, and localStorage to keep 4/64 phones fast
     * and isolate Mini App sessions across accounts.
     */
    public static long clearWebViewCacheAndCookies(Context ctx, boolean includeCookies) {
        long freed = 0L;
        try {
            if (includeCookies) {
                CookieManager cm = CookieManager.getInstance();
                if (cm != null) {
                    cm.removeAllCookies(null);
                    cm.flush();
                }
                WebStorage ws = WebStorage.getInstance();
                if (ws != null) {
                    ws.deleteAllData();
                }
            }
        } catch (Throwable ignore) {
        }
        freed += AuraCacheManager.cleanWebViewCacheDirs(ctx);
        return freed;
    }

    /**
     * Safe filesystem-only reset called during :swap before Chromium WebView starts,
     * guaranteeing Account A and Account B never share Mini App cookies/localStorage.
     */
    public static void resetWebViewStorageOnSwap(Context ctx) {
        if (ctx == null) return;
        try {
            File dataDir = ctx.getFilesDir().getParentFile();
            if (dataDir == null) return;
            File webDefault = new File(new File(dataDir, "app_webview"), "Default");
            if (!webDefault.exists()) return;
            String[] sessionTargets = new String[]{
                    "Cookies", "Cookies-journal", "Local Storage", "Session Storage", "IndexedDB", "Cache", "Code Cache", "GPUCache"
            };
            for (String name : sessionTargets) {
                File f = new File(webDefault, name);
                if (f.exists()) {
                    AuraVaultManager.deleteRecursive(f);
                }
            }
        } catch (Throwable ignore) {
        }
    }
}
