package org.auragram;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.MutableContextWrapper;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.pdf.PdfDocument;
import android.net.Uri;
import android.os.Build;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Base64;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.INavigationLayout;
import org.telegram.ui.LaunchActivity;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * AuraGram v40.1 Unified Cloud Browser Engine.
 *
 * Persistent MutableContextWrapper-backed WebView allows Aura AI to keep browsing,
 * clicking, typing, and streaming thumbnails even when the user closes the full-screen UI
 * back to Aura AI Chat (zero Activity leaks, zero duplicate fragments).
 */
public final class AuraCloudBrowserEngine {

    private static final String PREFS = "auragram_cloud_browser";
    private static final String KEY_ENGINE = "engine_mode";
    private static final String KEY_DESKTOP_MODE = "desktop_mode";
    private static final String KEY_KERNEL = "enc_kernel_key";
    private static final String KEY_STEEL = "enc_steel_key";
    private static final String KEY_HYPER = "enc_hyper_key";
    private static final String KEY_SELF_STEEL_URL = "self_steel_url";
    private static final String KEY_BROWSER_PROFILES = "browser_profiles_json";
    private static final String KEY_ACTIVE_PROFILE = "active_browser_profile";
    private static final String KEY_BOOKMARKS_JSON = "cb_bookmarks_v1";
    private static final int MAX_BOOKMARKS = 24;
    private static final AtomicLong PROFILE_SWITCH_GEN = new AtomicLong(0L);
    private static final AtomicLong NAV_WORKING_GEN = new AtomicLong(0L);
    private static final String KEY_PROFILE_ORIGINS_PREFIX = "prof_origins_";
    private static final String KEY_PROFILE_COOKIES_PREFIX = "enc_prof_cookies_";
    private static final String KEY_PROFILE_LAST_URL_PREFIX = "prof_url_";
    private static final String KEY_PROFILE_TABS_PREFIX = "prof_tabs_";
    private static final String KEY_PROFILE_ACTIVE_TAB_PREFIX = "prof_active_tab_";
    private static final String KEY_RESTORE_ON_NEXT_START = "restore_cookies_next_start";
    private static final AtomicBoolean PROFILE_SWAP_IN_PROGRESS = new AtomicBoolean(false);
    private static volatile String LOADED_COOKIE_PROFILE = null;
    public static final String DEFAULT_PROFILE = "Default";
    private static final int MAX_PROFILES = 20;

    public static final int ENGINE_BUILTIN = 0;
    public static final int ENGINE_KERNEL = 1;
    public static final int ENGINE_STEEL = 2;
    public static final int ENGINE_HYPERBROWSER = 3;
    public static final int ENGINE_CLOUD_NODE = 4;

    public static final String[] ENGINE_NAMES = new String[]{
            "Built-In Phone Browser (Free)",
            "Kernel Cloud Chrome ($5/mo free)",
            "Steel.dev Cloud Chrome ($30 credit)",
            "Hyperbrowser Cloud Chrome (5k free)",
            "Free Cloud Node (Colab · Shell · VPS)"
    };

    public static final String DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    public static final class TabInfo {
        public String id;
        public String title;
        public String url;

        public TabInfo(String id, String title, String url) {
            this.id = id;
            this.title = title;
            this.url = url;
        }
    }

    public static final class SessionState {
        public boolean active;
        public boolean aiDriving;
        public boolean userTookOver;
        public boolean waitingForHuman;
        public boolean pageLoading;
        public int loadProgress = 0;
        public String lastError = "";
        public String humanPrompt = "";
        public String currentUrl = "";
        public String pageTitle = "";
        public String statusText = "Ready";
        public String latestThumbRelPath = "";
        public long lastUpdatedMs = 0L;
        public String remoteProvider = "";
        public String remoteSessionId = "";
        public String remoteLiveUrl = "";
        public String remoteCdpUrl = "";
        public String remoteBaseUrl = "";
        String remoteToken = "";

        public SessionState copy() {
            SessionState s = new SessionState();
            s.active = active;
            s.aiDriving = aiDriving;
            s.userTookOver = userTookOver;
            s.waitingForHuman = waitingForHuman;
            s.pageLoading = pageLoading;
            s.loadProgress = loadProgress;
            s.lastError = lastError;
            s.humanPrompt = humanPrompt;
            s.currentUrl = currentUrl;
            s.pageTitle = pageTitle;
            s.statusText = statusText;
            s.latestThumbRelPath = latestThumbRelPath;
            s.lastUpdatedMs = lastUpdatedMs;
            s.remoteProvider = remoteProvider;
            s.remoteSessionId = remoteSessionId;
            s.remoteLiveUrl = remoteLiveUrl;
            s.remoteCdpUrl = remoteCdpUrl;
            s.remoteBaseUrl = remoteBaseUrl;
            s.remoteToken = remoteToken;
            return s;
        }
    }

    public interface StateListener {
        void onBrowserStateChanged(SessionState state);
    }

    private static final Object STATE_LOCK = new Object();
    private static final SessionState STATE = new SessionState();
    private static final CopyOnWriteArrayList<StateListener> LISTENERS = new CopyOnWriteArrayList<>();
    private static final ExecutorService THUMB_EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "AuraCbThumb");
        t.setDaemon(true);
        return t;
    });

    private static String optJsonStr(JSONObject o, String key, String def) {
        if (o == null || !o.has(key) || o.isNull(key)) return def;
        String v = o.optString(key, def);
        return v != null ? v : def;
    }
    private static volatile WebView PERSISTENT_WEBVIEW = null;
    private static volatile MutableContextWrapper WEBVIEW_CTX = null;
    private static final class WaitSlot {
        final CountDownLatch latch = new CountDownLatch(1);
        boolean handedBack;
        boolean superseded;
    }

    private static volatile WeakReference<AuraCloudBrowserActivity> ACTIVE_FRAGMENT = new WeakReference<>(null);
    private static WaitSlot HAND_BACK_SLOT = null;
    private static final String KEYSTORE_ALIAS = "auragram_cb_aes_v2";
    private static final ConcurrentHashMap<String, long[]> HOST_DNS_CACHE = new ConcurrentHashMap<>();
    private static final long HOST_DNS_POS_TTL_MS = 1_000L;
    private static final long HOST_DNS_NEG_TTL_MS = 10_000L;
    private static final List<TabInfo> TABS = new ArrayList<>();
    private static volatile int ACTIVE_TAB_INDEX = 0;

    public interface FileChooserBridge {
        boolean onShowFileChooser(ValueCallback<Uri[]> filePathCallback, WebChromeClient.FileChooserParams params);
    }

    private static volatile FileChooserBridge FILE_CHOOSER_BRIDGE = null;

    public static void setFileChooserBridge(FileChooserBridge bridge) {
        FILE_CHOOSER_BRIDGE = bridge;
    }

    public static void clearFileChooserBridge(FileChooserBridge expected) {
        if (FILE_CHOOSER_BRIDGE == expected) {
            FILE_CHOOSER_BRIDGE = null;
        }
    }

    private AuraCloudBrowserEngine() {
    }

    // ---- Preferences & AES-256-GCM Secret Storage ----

    private static SharedPreferences prefs(Context ctx) {
        Context app = ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
        return app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static byte[] deriveKey(Context ctx) {
        try {
            String aid = "";
            try {
                aid = Settings.Secure.getString(ctx.getContentResolver(), Settings.Secure.ANDROID_ID);
            } catch (Throwable ignore) {
            }
            String seed = "auragram_cb_v40:" + ctx.getPackageName() + ":" + (aid != null ? aid : "local");
            return MessageDigest.getInstance("SHA-256").digest(seed.getBytes(StandardCharsets.UTF_8));
        } catch (Throwable t) {
            byte[] fallback = new byte[32];
            for (int i = 0; i < 32; i++) fallback[i] = (byte) (i * 19 + 7);
            return fallback;
        }
    }

    private static String encryptSecret(Context ctx, String plain) {
        if (TextUtils.isEmpty(plain)) return "";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            String v2 = AuraSecretStore.encryptV2(KEYSTORE_ALIAS, plain);
            if (AuraSecretStore.isEncryptedV2(v2)) return v2;
            return null;
        }
        try {
            byte[] iv = new byte[12];
            new SecureRandom().nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(deriveKey(ctx), "AES"), new GCMParameterSpec(128, iv));
            byte[] ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] out = new byte[iv.length + ct.length];
            System.arraycopy(iv, 0, out, 0, iv.length);
            System.arraycopy(ct, 0, out, iv.length, ct.length);
            return "v1:" + Base64.encodeToString(out, Base64.NO_WRAP);
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * Returns decrypted string, "" if empty/permanently corrupted, or null if KeyStore is temporarily locked.
     */
    private static String decryptSecret(Context ctx, String enc) {
        if (TextUtils.isEmpty(enc)) return "";
        if (AuraSecretStore.isEncryptedV2(enc)) {
            return AuraSecretStore.decryptV2(KEYSTORE_ALIAS, enc);
        }
        if (!enc.startsWith("v1:")) return "";
        try {
            byte[] raw = Base64.decode(enc.substring(3), Base64.NO_WRAP);
            if (raw.length < 13) return "";
            byte[] iv = new byte[12];
            byte[] ct = new byte[raw.length - 12];
            System.arraycopy(raw, 0, iv, 0, 12);
            System.arraycopy(raw, 12, ct, 0, ct.length);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(deriveKey(ctx), "AES"), new GCMParameterSpec(128, iv));
            return new String(c.doFinal(ct), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return "";
        }
    }

    public static int getEngineMode(Context ctx) {
        int m = prefs(ctx).getInt(KEY_ENGINE, ENGINE_BUILTIN);
        return (m >= 0 && m < ENGINE_NAMES.length) ? m : ENGINE_BUILTIN;
    }

    public static void setEngineMode(Context ctx, int mode) {
        int clamped = (mode >= 0 && mode < ENGINE_NAMES.length) ? mode : ENGINE_BUILTIN;
        prefs(ctx).edit().putInt(KEY_ENGINE, clamped).apply();
    }

    public static String getEngineShortLabel(Context ctx) {
        int m = getEngineMode(ctx);
        switch (m) {
            case ENGINE_KERNEL: return "Kernel";
            case ENGINE_STEEL: return "Steel.dev";
            case ENGINE_HYPERBROWSER: return "Hyperbrowser";
            case ENGINE_CLOUD_NODE: return "Cloud Node";
            default: return "Built-In";
        }
    }

    public static boolean isDesktopMode(Context ctx) {
        return prefs(ctx).getBoolean(KEY_DESKTOP_MODE, true);
    }

    public static void setDesktopMode(Context ctx, boolean desktop) {
        prefs(ctx).edit().putBoolean(KEY_DESKTOP_MODE, desktop).apply();
        Runnable applyUa = () -> {
            if (PERSISTENT_WEBVIEW != null) {
                try {
                    PERSISTENT_WEBVIEW.getSettings().setUserAgentString(desktop ? DESKTOP_UA : null);
                } catch (Throwable ignore) {
                }
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            applyUa.run();
        } else {
            AndroidUtilities.runOnUIThread(applyUa);
        }
    }

    public static String getProviderKeyOrNull(Context ctx, int engine) {
        String k = keyPrefName(engine);
        if (k == null) return "";
        return decryptSecret(ctx, prefs(ctx).getString(k, ""));
    }

    public static String getProviderKey(Context ctx, int engine) {
        String v = getProviderKeyOrNull(ctx, engine);
        return v != null ? v : "";
    }

    public static void setProviderKey(Context ctx, int engine, String apiKey) {
        String k = keyPrefName(engine);
        if (k == null) return;
        String clean = apiKey != null ? apiKey.trim() : "";
        if (TextUtils.isEmpty(clean)) {
            prefs(ctx).edit().putString(k, "").apply();
            return;
        }
        String enc = encryptSecret(ctx, clean);
        if (enc == null) {
            return; // KeyStore temporarily locked — never wipe or downgrade existing v2: key
        }
        prefs(ctx).edit().putString(k, enc).apply();
    }

    public static String getSelfHostedSteelUrl(Context ctx) {
        return prefs(ctx).getString(KEY_SELF_STEEL_URL, "").trim();
    }

    public static boolean isValidSelfHostedSteelUrl(String url) {
        String u = url != null ? url.trim() : "";
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        if (u.isEmpty()) return true;
        return (u.startsWith("http://") || u.startsWith("https://"))
                && !AuraMcpClient.isBlockedSelfMcpUrl(u);
    }

    public static void setSelfHostedSteelUrl(Context ctx, String url) {
        String u = url != null ? url.trim() : "";
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        if (!isValidSelfHostedSteelUrl(u)) {
            return;
        }
        prefs(ctx).edit().putString(KEY_SELF_STEEL_URL, u).apply();
    }

    private static String keyPrefName(int engine) {
        if (engine == ENGINE_KERNEL) return KEY_KERNEL;
        if (engine == ENGINE_STEEL) return KEY_STEEL;
        if (engine == ENGINE_HYPERBROWSER) return KEY_HYPER;
        return null;
    }

    public static int resolveEffectiveEngine(Context ctx, String requested) {
        if (!TextUtils.isEmpty(requested)) {
            String r = requested.trim().toLowerCase(Locale.US);
            if (r.startsWith("node:")) return ENGINE_CLOUD_NODE;
            if (r.contains("kernel")) return ENGINE_KERNEL;
            if (r.contains("steel")) return ENGINE_STEEL;
            if (r.contains("hyper")) return ENGINE_HYPERBROWSER;
            if (r.contains("node") || r.contains("colab") || r.contains("shell")
                    || r.contains("kaggle") || r.contains("codespace") || r.contains("vps")) {
                return ENGINE_CLOUD_NODE;
            }
            if (r.contains("builtin") || r.contains("local") || r.contains("phone")) return ENGINE_BUILTIN;
        }
        int sel = getEngineMode(ctx);
        if (sel != ENGINE_BUILTIN) {
            if (sel == ENGINE_CLOUD_NODE) return ENGINE_CLOUD_NODE;
            if (sel == ENGINE_STEEL && !TextUtils.isEmpty(getSelfHostedSteelUrl(ctx))) return ENGINE_STEEL;
            if (!TextUtils.isEmpty(getProviderKey(ctx, sel))) return sel;
        }
        return ENGINE_BUILTIN;
    }

    // ---- Persistent Headless/Attached WebView Lifecycle ----

    @SuppressLint("SetJavaScriptEnabled")
    public static WebView getOrCreateWebViewOnMain(Context ctx) {
        Context app = ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
        if (PERSISTENT_WEBVIEW != null) {
            return PERSISTENT_WEBVIEW;
        }
        WEBVIEW_CTX = new MutableContextWrapper(app);
        WebView wv = new WebView(WEBVIEW_CTX);
        wv.setBackgroundColor(0xFFFFFFFF);
        WebSettings ws = wv.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setDatabaseEnabled(true);
        ws.setUseWideViewPort(true);
        ws.setLoadWithOverviewMode(true);
        ws.setBuiltInZoomControls(true);
        ws.setDisplayZoomControls(false);
        ws.setSupportMultipleWindows(false);
        ws.setJavaScriptCanOpenWindowsAutomatically(false);
        ws.setMediaPlaybackRequiresUserGesture(false);
        ws.setAllowFileAccess(false);
        ws.setAllowContentAccess(false);
        ws.setAllowFileAccessFromFileURLs(false);
        ws.setAllowUniversalAccessFromFileURLs(false);
        ws.setGeolocationEnabled(false);
        if (Build.VERSION.SDK_INT >= 21) {
            ws.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        }
        if (Build.VERSION.SDK_INT >= 26) {
            ws.setSafeBrowsingEnabled(true);
        }
        if (isDesktopMode(app)) {
            ws.setUserAgentString(DESKTOP_UA);
        }
        try {
            CookieManager cm = CookieManager.getInstance();
            cm.setAcceptCookie(true);
            if (Build.VERSION.SDK_INT >= 21) cm.setAcceptThirdPartyCookies(wv, true);
            SharedPreferences cbPrefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            if (cbPrefs.getBoolean(KEY_RESTORE_ON_NEXT_START, false)) {
                restoreSavedProfileCookiesOnMain(app, cm);
                cbPrefs.edit().putBoolean(KEY_RESTORE_ON_NEXT_START, false).apply();
            } else {
                LOADED_COOKIE_PROFILE = getActiveProfileName(app);
            }
        } catch (Throwable ignore) {
        }
        wv.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri u = request != null ? request.getUrl() : null;
                if (u == null) return false;
                String scheme = u.getScheme();
                if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
                    return true;
                }
                if (isBlockedLocalTarget(u)) {
                    return true;
                }
                return false;
            }

            @SuppressWarnings("deprecation")
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                if (TextUtils.isEmpty(url)) return true;
                Uri u = Uri.parse(url);
                String scheme = u.getScheme();
                if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
                    return true;
                }
                return isBlockedLocalTarget(u);
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri u = request != null ? request.getUrl() : null;
                if (u != null) {
                    String scheme = u.getScheme() != null ? u.getScheme().toLowerCase(Locale.US) : "";
                    if (!"data".equals(scheme) && !"blob".equals(scheme) && !"about".equals(scheme)) {
                        if ((!"http".equals(scheme) && !"https".equals(scheme))
                                || u.getPort() == 8765
                                || !isSafePublicUrlResolved(u.toString())) {
                            return new WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", null,
                                    new ByteArrayInputStream(new byte[0]));
                        }
                    }
                }
                return super.shouldInterceptRequest(view, request);
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                super.onPageStarted(view, url, favicon);
                if (view != PERSISTENT_WEBVIEW) return;
                if (!isRemoteLiveViewUrl(url)) {
                    recordVisitedOrigin(app, url);
                }
                synchronized (STATE_LOCK) {
                    STATE.pageLoading = true;
                    STATE.loadProgress = 10;
                    STATE.lastError = "";
                }
                if (!isRemoteLiveViewUrl(url)) {
                    updatePageMeta(url, view.getTitle());
                } else {
                    notifyListeners();
                }
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if (view != PERSISTENT_WEBVIEW) return;
                boolean isRemoteUi = isRemoteLiveViewUrl(url);
                if (!isRemoteUi) {
                    recordVisitedOrigin(app, url);
                }
                String t = view.getTitle();
                synchronized (STATE_LOCK) {
                    STATE.pageLoading = false;
                    STATE.loadProgress = 100;
                    if (!STATE.waitingForHuman) {
                        STATE.aiDriving = false;
                        if (!"Taking control...".equals(STATE.statusText)) {
                            STATE.statusText = formatIdleStatusLocked(isRemoteUi ? STATE.pageTitle : t, isRemoteUi ? STATE.currentUrl : url);
                        }
                    }
                }
                NAV_WORKING_GEN.incrementAndGet();
                if (!isRemoteUi) {
                    updatePageMeta(url, t);
                } else {
                    notifyListeners();
                }
                captureActiveWebViewThumbnailAsync(app);
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, android.webkit.WebResourceError error) {
                super.onReceivedError(view, request, error);
                if (view != PERSISTENT_WEBVIEW || request == null || !request.isForMainFrame()) return;
                String msg = (Build.VERSION.SDK_INT >= 23 && error != null && error.getDescription() != null)
                        ? error.getDescription().toString() : "Page load error";
                synchronized (STATE_LOCK) {
                    STATE.pageLoading = false;
                    if (!STATE.waitingForHuman) STATE.aiDriving = false;
                    STATE.lastError = msg;
                    STATE.statusText = "Load error: " + msg;
                    STATE.lastUpdatedMs = System.currentTimeMillis();
                }
                NAV_WORKING_GEN.incrementAndGet();
                notifyListeners();
            }
        });
        wv.setDownloadListener((dlUrl, userAgent, contentDisposition, mimeType, contentLength) -> {
            if (TextUtils.isEmpty(dlUrl)) return;
            final String cleanUrl = dlUrl.trim();
            final String low = cleanUrl.toLowerCase(Locale.US);
            if ((!low.startsWith("http://") && !low.startsWith("https://")) || Uri.parse(cleanUrl).getPort() == 8765) {
                setAiIdle("Blocked unsafe download");
                return;
            }
            Thread dlCheckT = new Thread(() -> {
                if (!isSafePublicUrlResolved(cleanUrl)) {
                    setAiIdle("Blocked unsafe download");
                    return;
                }
                AndroidUtilities.runOnUIThread(() -> {
                    try {
                        android.app.DownloadManager.Request req = new android.app.DownloadManager.Request(Uri.parse(cleanUrl));
                        req.setMimeType(mimeType);
                        String fn = android.webkit.URLUtil.guessFileName(cleanUrl, contentDisposition, mimeType);
                        fn = fn != null ? fn.replaceAll("[\\\\/]+", "_").replace("..", "_").trim() : "download";
                        if (TextUtils.isEmpty(fn)) fn = "download";
                        req.setTitle(fn);
                        req.setNotificationVisibility(android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                        try {
                            req.setDestinationInExternalPublicDir(android.os.Environment.DIRECTORY_DOWNLOADS, fn);
                        } catch (SecurityException se) {
                            req.setDestinationInExternalFilesDir(app, android.os.Environment.DIRECTORY_DOWNLOADS, fn);
                        }
                        if (!TextUtils.isEmpty(userAgent)) req.addRequestHeader("User-Agent", userAgent);
                        String ck = CookieManager.getInstance().getCookie(cleanUrl);
                        if (!TextUtils.isEmpty(ck)) req.addRequestHeader("Cookie", ck);
                        android.app.DownloadManager dm = (android.app.DownloadManager) app.getSystemService(Context.DOWNLOAD_SERVICE);
                        if (dm != null) dm.enqueue(req);
                        setAiIdle("Downloading " + fn);
                    } catch (Throwable ignore) {
                        setAiIdle("Download failed");
                    }
                });
            }, "AuraCbDlCheck");
            dlCheckT.setDaemon(true);
            dlCheckT.start();
        });
        wv.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onReceivedTitle(WebView view, String title) {
                super.onReceivedTitle(view, title);
                if (view != PERSISTENT_WEBVIEW) return;
                String curUrl = view.getUrl();
                synchronized (STATE_LOCK) {
                    if (!STATE.pageLoading && !STATE.aiDriving && !STATE.waitingForHuman
                            && !"Taking control...".equals(STATE.statusText)
                            && TextUtils.isEmpty(STATE.remoteProvider)
                            && !TextUtils.isEmpty(title) && !"Loading...".equals(title.trim())
                            && !"about:blank".equalsIgnoreCase(title.trim())) {
                        STATE.statusText = title.trim();
                    }
                }
                updatePageMeta(curUrl, title);
            }

            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                super.onProgressChanged(view, newProgress);
                if (view != PERSISTENT_WEBVIEW) return;
                synchronized (STATE_LOCK) {
                    STATE.loadProgress = Math.max(0, Math.min(100, newProgress));
                    STATE.pageLoading = newProgress < 100;
                }
                notifyListeners();
            }

            @Override
            public boolean onShowFileChooser(WebView webView, ValueCallback<Uri[]> filePathCallback, FileChooserParams fileChooserParams) {
                FileChooserBridge b = FILE_CHOOSER_BRIDGE;
                if (b != null) {
                    return b.onShowFileChooser(filePathCallback, fileChooserParams);
                }
                return super.onShowFileChooser(webView, filePathCallback, fileChooserParams);
            }
        });
        // Give offscreen WebView valid layout bounds so headless rendering & screenshots work even when closed back to chat
        wv.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1440, View.MeasureSpec.EXACTLY)
        );
        wv.layout(0, 0, 1080, 1440);
        PERSISTENT_WEBVIEW = wv;
        synchronized (STATE_LOCK) {
            if (TABS.isEmpty() && restoreProfileTabsLocked(app, getActiveProfileName(app))) {
                TabInfo activeTab = TABS.get(ACTIVE_TAB_INDEX);
                if (TextUtils.isEmpty(STATE.currentUrl)) {
                    STATE.currentUrl = activeTab.url;
                    STATE.pageTitle = activeTab.title;
                }
            }
        }
        return wv;
    }

    public static WebView attachHostContainer(AuraCloudBrowserActivity frag, Activity act, ViewGroup container) {
        ACTIVE_FRAGMENT = new WeakReference<>(frag);
        WebView wv = getOrCreateWebViewOnMain(act);
        if (WEBVIEW_CTX != null && act != null) {
            WEBVIEW_CTX.setBaseContext(act);
        }
        if (wv.getParent() instanceof ViewGroup) {
            ((ViewGroup) wv.getParent()).removeView(wv);
        }
        container.addView(wv, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        try {
            wv.onResume();
        } catch (Throwable ignore) {
        }
        return wv;
    }

    public static void detachHostContainer(AuraCloudBrowserActivity frag) {
        AuraCloudBrowserActivity cur = ACTIVE_FRAGMENT.get();
        if (cur != null && cur != frag) {
            return;
        }
        if (cur == frag) {
            ACTIVE_FRAGMENT = new WeakReference<>(null);
        }
        WebView wv = PERSISTENT_WEBVIEW;
        if (wv != null && wv.getParent() instanceof ViewGroup) {
            ((ViewGroup) wv.getParent()).removeView(wv);
            // Re-apply offscreen dimensions so headless thumbnails continue working while in chat
            wv.measure(
                    View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(1440, View.MeasureSpec.EXACTLY)
            );
            wv.layout(0, 0, 1080, 1440);
        }
        if (WEBVIEW_CTX != null && ApplicationLoader.applicationContext != null) {
            WEBVIEW_CTX.setBaseContext(ApplicationLoader.applicationContext);
        }
    }

    public static WebView getPersistentWebView() {
        return PERSISTENT_WEBVIEW;
    }

    public static boolean loadUrlSafeOnMain(WebView wv, String rawUrl) {
        if (wv == null || TextUtils.isEmpty(rawUrl)) return false;
        String clean = normalizeUrl(rawUrl);
        if (!isSafePublicUrl(clean)) return false;
        try {
            Uri u = Uri.parse(clean);
            if (isBlockedLocalTarget(u)) return false;
        } catch (Throwable t) {
            return false;
        }
        wv.loadUrl(clean);
        return true;
    }

    public static void destroySession(Context ctx) {
        stopRemoteSession(ctx);
        WaitSlot slot;
        synchronized (STATE_LOCK) {
            slot = HAND_BACK_SLOT;
            HAND_BACK_SLOT = null;
            TABS.clear();
            ACTIVE_TAB_INDEX = 0;
            STATE.active = false;
            STATE.aiDriving = false;
            STATE.userTookOver = false;
            STATE.waitingForHuman = false;
            STATE.pageLoading = false;
            STATE.currentUrl = "";
            STATE.pageTitle = "";
            STATE.latestThumbRelPath = "";
            STATE.humanPrompt = "";
            STATE.statusText = "Closed";
            STATE.lastUpdatedMs = System.currentTimeMillis();
        }
        if (slot != null) slot.latch.countDown();
        AndroidUtilities.runOnUIThread(() -> {
            AuraCloudBrowserActivity f = ACTIVE_FRAGMENT.get();
            WebView wv = PERSISTENT_WEBVIEW;
            PERSISTENT_WEBVIEW = null;
            WEBVIEW_CTX = null;
            if (wv != null) {
                try {
                    wv.setWebViewClient(new WebViewClient());
                    wv.setWebChromeClient(null);
                    if (wv.getParent() instanceof ViewGroup) ((ViewGroup) wv.getParent()).removeView(wv);
                    wv.stopLoading();
                    wv.destroy();
                } catch (Throwable ignore) {
                }
            }
            if (f != null && !f.isUiFinishing()) {
                try {
                    f.finishFragment();
                } catch (Throwable ignore) {
                }
            }
        });
        notifyListeners();
    }

    /**
     * Opens or reuses an existing AuraCloudBrowserActivity (zero stacked duplicate fragments).
     * When openUi=false, initializes/loads in the persistent background WebView cleanly.
     */
    public static void openOrReuseBrowserOnMain(Context ctx, LaunchActivity act, String url, boolean openUi) {
        String cleanUrl = TextUtils.isEmpty(url) ? "" : normalizeUrl(url);
        WebView wv = getOrCreateWebViewOnMain(act != null ? act : ctx);
        boolean didLoad = false;
        SessionState st = getState();
        if (!TextUtils.isEmpty(st.remoteLiveUrl)) {
            String curWv = wv.getUrl();
            if (!sameRemoteUiEndpoint(curWv, st.remoteLiveUrl)) {
                if (loadUrlSafeOnMain(wv, st.remoteLiveUrl)) {
                    didLoad = true;
                }
            } else {
                setAiIdleRestorePage();
            }
        } else if (!TextUtils.isEmpty(cleanUrl)) {
            if (loadUrlSafeOnMain(wv, cleanUrl)) {
                didLoad = true;
                updatePageMeta(cleanUrl, "Loading...");
            } else {
                setAiIdle("Blocked URL");
            }
        }
        if (!openUi || act == null || act.isFinishing()) return;

        INavigationLayout nav = act.getActionBarLayout();
        if (nav != null) {
            List<BaseFragment> stack = nav.getFragmentStack();
            for (int i = stack.size() - 1; i >= 0; i--) {
                if (stack.get(i) instanceof AuraCloudBrowserActivity) {
                    while (nav.getFragmentStack().size() - 1 > i) {
                        nav.closeLastFragment(false, true);
                    }
                    return;
                }
            }
        }
        act.presentFragment(new AuraCloudBrowserActivity(cleanUrl, didLoad));
    }

    static boolean isRemoteLiveViewUrl(String url) {
        if (TextUtils.isEmpty(url)) return false;
        String low = url.trim().toLowerCase(Locale.US);
        synchronized (STATE_LOCK) {
            if (!TextUtils.isEmpty(STATE.remoteLiveUrl)) {
                if (sameRemoteUiEndpoint(url, STATE.remoteLiveUrl)) return true;
            }
            if (!TextUtils.isEmpty(STATE.remoteBaseUrl)) {
                String b = STATE.remoteBaseUrl.trim().toLowerCase(Locale.US).replaceAll("/+$", "");
                if (!TextUtils.isEmpty(b) && low.startsWith(b)) return true;
            }
        }
        return low.contains(".trycloudflare.com/ui");
    }

    static boolean sameRemoteUiEndpoint(String a, String b) {
        if (TextUtils.isEmpty(a) || TextUtils.isEmpty(b)) return false;
        try {
            Uri ua = Uri.parse(a.trim());
            Uri ub = Uri.parse(b.trim());
            String ha = ua.getHost() != null ? ua.getHost().toLowerCase(Locale.US) : "";
            String hb = ub.getHost() != null ? ub.getHost().toLowerCase(Locale.US) : "";
            String pa = ua.getPath() != null ? ua.getPath() : "";
            String pb = ub.getPath() != null ? ub.getPath() : "";
            return !TextUtils.isEmpty(ha) && ha.equals(hb) && pa.equals(pb);
        } catch (Throwable ignore) {
            return a.trim().equals(b.trim());
        }
    }

    public static String getEffectiveCurrentUrl(WebView wv) {
        SessionState st = getState();
        if (!TextUtils.isEmpty(st.remoteLiveUrl) || !TextUtils.isEmpty(st.remoteBaseUrl)) {
            if (!TextUtils.isEmpty(st.currentUrl) && !isRemoteLiveViewUrl(st.currentUrl)) return st.currentUrl;
            return "";
        }
        String u = wv != null ? wv.getUrl() : st.currentUrl;
        if (isRemoteLiveViewUrl(u)) return "";
        return u != null ? u : "";
    }

    public static String getEffectivePageTitle(WebView wv) {
        SessionState st = getState();
        if (!TextUtils.isEmpty(st.remoteLiveUrl) || !TextUtils.isEmpty(st.remoteBaseUrl)) {
            String t = st.pageTitle != null ? st.pageTitle.trim() : "";
            return "AuraGram Cloud Chrome".equals(t) ? "" : t;
        }
        String t = wv != null ? wv.getTitle() : st.pageTitle;
        return t != null ? t : "";
    }

    // ---- Listener & State Management ----

    public static void addListener(StateListener l) {
        if (l != null && !LISTENERS.contains(l)) LISTENERS.add(l);
    }

    public static void removeListener(StateListener l) {
        if (l != null) LISTENERS.remove(l);
    }

    public static SessionState getState() {
        synchronized (STATE_LOCK) {
            return STATE.copy();
        }
    }

    private static void notifyListeners() {
        final SessionState snap = getState();
        AndroidUtilities.runOnUIThread(() -> {
            for (StateListener l : LISTENERS) {
                try {
                    l.onBrowserStateChanged(snap);
                } catch (Throwable ignore) {
                }
            }
        });
    }

    public static List<TabInfo> getTabsSnapshot() {
        synchronized (STATE_LOCK) {
            if (TABS.isEmpty()) {
                TABS.add(new TabInfo("tab_1", TextUtils.isEmpty(STATE.pageTitle) ? "New Tab" : STATE.pageTitle,
                        TextUtils.isEmpty(STATE.currentUrl) ? "https://www.google.com" : STATE.currentUrl));
            }
            return new ArrayList<>(TABS);
        }
    }

    public static int getActiveTabIndex() {
        return ACTIVE_TAB_INDEX;
    }

    public static void setActiveTab(int index) {
        String targetUrl = null;
        boolean hasRemote = false;
        synchronized (STATE_LOCK) {
            if (index >= 0 && index < TABS.size()) {
                hasRemote = !TextUtils.isEmpty(STATE.remoteLiveUrl) || !TextUtils.isEmpty(STATE.remoteBaseUrl);
                ACTIVE_TAB_INDEX = index;
                targetUrl = TABS.get(index).url;
                STATE.currentUrl = targetUrl;
                STATE.pageTitle = TABS.get(index).title;
            }
        }
        if (hasRemote) stopRemoteSession(ApplicationLoader.applicationContext);
        if (!TextUtils.isEmpty(targetUrl)) {
            saveActiveProfileTabs(ApplicationLoader.applicationContext);
            final String u = targetUrl;
            AndroidUtilities.runOnUIThread(() -> {
                if (PERSISTENT_WEBVIEW != null) loadUrlSafeOnMain(PERSISTENT_WEBVIEW, u);
            });
            notifyListeners();
        }
    }

    public static void addNewTab(String url) {
        String clean = normalizeUrl(url);
        if (!isSafePublicUrl(clean)) return;
        boolean hasRemote;
        synchronized (STATE_LOCK) {
            hasRemote = !TextUtils.isEmpty(STATE.remoteLiveUrl) || !TextUtils.isEmpty(STATE.remoteBaseUrl);
            if (TABS.size() >= 12) TABS.remove(0);
            TABS.add(new TabInfo("tab_" + System.currentTimeMillis(), "Loading...", clean));
            ACTIVE_TAB_INDEX = TABS.size() - 1;
            STATE.currentUrl = clean;
            STATE.active = true;
            STATE.lastUpdatedMs = System.currentTimeMillis();
        }
        if (hasRemote) stopRemoteSession(ApplicationLoader.applicationContext);
        saveActiveProfileTabs(ApplicationLoader.applicationContext);
        AndroidUtilities.runOnUIThread(() -> {
            if (PERSISTENT_WEBVIEW != null) loadUrlSafeOnMain(PERSISTENT_WEBVIEW, clean);
        });
        notifyListeners();
    }

    public static void closeTab(int index) {
        String nextUrl = null;
        boolean closingActive;
        boolean hasRemote = false;
        synchronized (STATE_LOCK) {
            if (TABS.size() <= 1 || index < 0 || index >= TABS.size()) return;
            closingActive = (index == ACTIVE_TAB_INDEX);
            hasRemote = closingActive && (!TextUtils.isEmpty(STATE.remoteLiveUrl) || !TextUtils.isEmpty(STATE.remoteBaseUrl));
            TABS.remove(index);
            if (index < ACTIVE_TAB_INDEX) {
                ACTIVE_TAB_INDEX--;
            } else if (ACTIVE_TAB_INDEX >= TABS.size()) {
                ACTIVE_TAB_INDEX = TABS.size() - 1;
            }
            if (closingActive) {
                nextUrl = TABS.get(ACTIVE_TAB_INDEX).url;
                STATE.currentUrl = nextUrl;
                STATE.pageTitle = TABS.get(ACTIVE_TAB_INDEX).title;
            }
        }
        if (hasRemote) stopRemoteSession(ApplicationLoader.applicationContext);
        saveActiveProfileTabs(ApplicationLoader.applicationContext);
        if (closingActive && !TextUtils.isEmpty(nextUrl)) {
            final String u = nextUrl;
            AndroidUtilities.runOnUIThread(() -> {
                if (PERSISTENT_WEBVIEW != null && !loadUrlSafeOnMain(PERSISTENT_WEBVIEW, u)) {
                    PERSISTENT_WEBVIEW.loadUrl("about:blank");
                }
            });
        }
        notifyListeners();
    }

    public static void updatePageMeta(String url, String title) {
        if (TextUtils.isEmpty(url) && TextUtils.isEmpty(title)) return;
        boolean remoteActive;
        synchronized (STATE_LOCK) {
            if (!STATE.active && PERSISTENT_WEBVIEW == null) return;
            remoteActive = !TextUtils.isEmpty(STATE.remoteLiveUrl) || !TextUtils.isEmpty(STATE.remoteBaseUrl) || isRemoteLiveViewUrl(url);
            if (remoteActive) {
                if (!TextUtils.isEmpty(url) && !isRemoteLiveViewUrl(url)) STATE.currentUrl = url;
                if (!TextUtils.isEmpty(title) && !"AuraGram Cloud Chrome".equals(title.trim())) STATE.pageTitle = title;
                STATE.active = true;
                STATE.lastUpdatedMs = System.currentTimeMillis();
            } else {
                if (!TextUtils.isEmpty(url)) STATE.currentUrl = url;
                if (!TextUtils.isEmpty(title)) STATE.pageTitle = title;
                STATE.active = true;
                STATE.lastUpdatedMs = System.currentTimeMillis();
                if (TABS.isEmpty()) {
                    TABS.add(new TabInfo("tab_1", STATE.pageTitle, STATE.currentUrl));
                    ACTIVE_TAB_INDEX = 0;
                } else if (ACTIVE_TAB_INDEX >= 0 && ACTIVE_TAB_INDEX < TABS.size()) {
                    TabInfo t = TABS.get(ACTIVE_TAB_INDEX);
                    if (!TextUtils.isEmpty(url)) t.url = url;
                    if (!TextUtils.isEmpty(title)) t.title = title;
                }
            }
        }
        if (!remoteActive) {
            saveActiveProfileTabs(ApplicationLoader.applicationContext);
        }
        notifyListeners();
    }

    private static String formatIdleStatusLocked(String title, String url) {
        if (!TextUtils.isEmpty(STATE.remoteProvider)) return STATE.remoteProvider + " Chrome Live";
        if (!TextUtils.isEmpty(title) && !"Loading...".equals(title.trim()) && !"about:blank".equalsIgnoreCase(title.trim())) {
            return title.trim();
        }
        if (!TextUtils.isEmpty(url) && !"about:blank".equalsIgnoreCase(url.trim())) {
            try {
                String host = Uri.parse(url).getHost();
                if (!TextUtils.isEmpty(host)) return host;
            } catch (Throwable ignore) {
            }
            return url.trim();
        }
        return "Ready";
    }

    private static void setAiIdleRestorePage() {
        NAV_WORKING_GEN.incrementAndGet();
        synchronized (STATE_LOCK) {
            if (!STATE.waitingForHuman) {
                STATE.aiDriving = false;
                if (!STATE.pageLoading && !"Taking control...".equals(STATE.statusText)) {
                    STATE.statusText = formatIdleStatusLocked(STATE.pageTitle, STATE.currentUrl);
                }
            }
            STATE.lastUpdatedMs = System.currentTimeMillis();
        }
        notifyListeners();
    }

    public static void setAiWorking(String status, String url) {
        NAV_WORKING_GEN.incrementAndGet();
        synchronized (STATE_LOCK) {
            STATE.active = true;
            if (!STATE.userTookOver) STATE.aiDriving = true;
            if (!TextUtils.isEmpty(status)) STATE.statusText = status;
            if (!TextUtils.isEmpty(url)) STATE.currentUrl = url;
            STATE.lastUpdatedMs = System.currentTimeMillis();
        }
        notifyListeners();
    }

    public static void setAiIdle(String status) {
        NAV_WORKING_GEN.incrementAndGet();
        synchronized (STATE_LOCK) {
            STATE.aiDriving = false;
            if (!TextUtils.isEmpty(status)) STATE.statusText = status;
            STATE.lastUpdatedMs = System.currentTimeMillis();
        }
        notifyListeners();
    }

    public static void takeOver() {
        synchronized (STATE_LOCK) {
            STATE.active = true;
            STATE.userTookOver = true;
            STATE.aiDriving = false;
            STATE.statusText = "Taking control...";
            STATE.lastUpdatedMs = System.currentTimeMillis();
        }
        notifyListeners();
        AndroidUtilities.runOnUIThread(() -> {
            synchronized (STATE_LOCK) {
                if (STATE.userTookOver && "Taking control...".equals(STATE.statusText)) {
                    String idle = formatIdleStatusLocked(STATE.pageTitle, STATE.currentUrl);
                    STATE.statusText = "Ready".equals(idle) ? "You're in control" : idle;
                }
            }
            notifyListeners();
        }, 600);
    }

    public static void handBack(Context ctx) {
        WaitSlot slot;
        synchronized (STATE_LOCK) {
            slot = HAND_BACK_SLOT;
            HAND_BACK_SLOT = null;
            boolean hasWaiter = (slot != null);
            if (slot != null) slot.handedBack = true;
            STATE.userTookOver = false;
            STATE.waitingForHuman = false;
            STATE.humanPrompt = "";
            STATE.aiDriving = hasWaiter;
            STATE.statusText = hasWaiter ? "Resuming task..." : "Ready";
            STATE.lastUpdatedMs = System.currentTimeMillis();
        }
        if (ctx != null) captureActiveWebViewThumbnailAsync(ctx.getApplicationContext());
        if (slot != null) slot.latch.countDown();
        notifyListeners();
    }

    public static String waitForHumanHandBack(Context ctx, String prompt, int timeoutSec) {
        return waitForHumanHandBack(ctx, prompt, timeoutSec, null);
    }

    public static String waitForHumanHandBack(Context ctx, String prompt, int timeoutSec, java.util.concurrent.atomic.AtomicBoolean cancelled) {
        if (cancelled != null && cancelled.get()) return "[Browser wait cancelled]";
        WaitSlot prev;
        final WaitSlot slot = new WaitSlot();
        synchronized (STATE_LOCK) {
            prev = HAND_BACK_SLOT;
            if (prev != null) prev.superseded = true;
            HAND_BACK_SLOT = slot;
            STATE.active = true;
            STATE.userTookOver = true;
            STATE.aiDriving = false;
            STATE.waitingForHuman = true;
            STATE.humanPrompt = TextUtils.isEmpty(prompt) ? "Complete action in browser, then tap Hand back." : prompt;
            STATE.statusText = "Waiting for you...";
            STATE.lastUpdatedMs = System.currentTimeMillis();
        }
        if (prev != null) prev.latch.countDown();
        notifyListeners();
        int wait = Math.max(10, Math.min(180, timeoutSec));
        long deadline = System.currentTimeMillis() + wait * 1000L;
        try {
            while (System.currentTimeMillis() < deadline) {
                if (cancelled != null && cancelled.get()) {
                    boolean owned;
                    synchronized (STATE_LOCK) {
                        owned = (HAND_BACK_SLOT == slot);
                        if (owned) {
                            HAND_BACK_SLOT = null;
                            STATE.waitingForHuman = false;
                            STATE.statusText = "Paused";
                        }
                    }
                    if (owned) notifyListeners();
                    return "[Browser wait cancelled]";
                }
                long rem = Math.min(250L, deadline - System.currentTimeMillis());
                if (rem <= 0) break;
                if (slot.latch.await(rem, TimeUnit.MILLISECONDS)) {
                    break;
                }
            }
            boolean handed;
            boolean superseded;
            SessionState cur;
            synchronized (STATE_LOCK) {
                handed = slot.handedBack;
                superseded = slot.superseded;
                if (HAND_BACK_SLOT == slot) {
                    HAND_BACK_SLOT = null;
                }
                cur = STATE.copy();
            }
            if (superseded) {
                return "CANCELLED: Wait was superseded by a newer browser hand-back request.";
            }
            if (!cur.active) return "CANCELLED: Browser session was closed.";
            if (handed) {
                return "USER_HANDED_BACK: User handed control back. Current URL: "
                        + cur.currentUrl + " | Title: " + cur.pageTitle;
            }
            return "WAITING_FOR_USER: Browser is waiting for user (" + wait + "s elapsed). Tell the user to tap 'Open browser' -> complete action -> tap 'Hand back'.";
        } catch (InterruptedException e) {
            boolean owned;
            synchronized (STATE_LOCK) {
                owned = (HAND_BACK_SLOT == slot);
                if (owned) {
                    HAND_BACK_SLOT = null;
                    STATE.waitingForHuman = false;
                    STATE.statusText = "Paused";
                }
            }
            if (owned) notifyListeners();
            Thread.currentThread().interrupt();
            return "CANCELLED: Wait for hand-back interrupted.";
        } finally {
            synchronized (STATE_LOCK) {
                if (HAND_BACK_SLOT == slot) HAND_BACK_SLOT = null;
            }
        }
    }

    public static void clearActiveProfileSnapshot(Context ctx) {
        if (ctx == null) return;
        try {
            Context app = ctx.getApplicationContext();
            SharedPreferences p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String suf = profileKeySuffix(getActiveProfileName(app));
            p.edit()
                    .remove(KEY_PROFILE_COOKIES_PREFIX + suf)
                    .remove(KEY_PROFILE_ORIGINS_PREFIX + suf)
                    .remove(KEY_PROFILE_LAST_URL_PREFIX + suf)
                    .remove(KEY_PROFILE_TABS_PREFIX + suf)
                    .remove(KEY_PROFILE_ACTIVE_TAB_PREFIX + suf)
                    .apply();
        } catch (Throwable ignore) {
        }
    }

    public static void clearBrowserData(Context ctx) {
        clearActiveProfileSnapshot(ctx);
        AndroidUtilities.runOnUIThread(() -> {
            try {
                CookieManager cm = CookieManager.getInstance();
                cm.removeAllCookies(ignored -> {
                    try { cm.flush(); } catch (Throwable ignore) {}
                });
            } catch (Throwable ignore) {
            }
            try {
                WebStorage.getInstance().deleteAllData();
            } catch (Throwable ignore) {
            }
            if (PERSISTENT_WEBVIEW != null) {
                try {
                    PERSISTENT_WEBVIEW.clearCache(true);
                    PERSISTENT_WEBVIEW.clearHistory();
                } catch (Throwable ignore) {
                }
            }
        });
    }

    // ---- Strict URL Validation & SSRF / Local-MCP Protection ----

    public static String normalizeUrl(String raw) {
        if (TextUtils.isEmpty(raw)) return "https://www.google.com";
        String u = raw.trim();
        if (!u.contains("://")) {
            if (u.contains(".") && !u.contains(" ")) {
                u = "https://" + u;
            } else {
                u = "https://www.google.com/search?q=" + Uri.encode(u);
            }
        }
        return u;
    }

    private static boolean isBlockedLocalTarget(Uri u) {
        if (u == null) return true;
        String scheme = u.getScheme();
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) return true;
        if (u.getPort() == 8765) return true;
        return !isSafePublicUrl(u.toString());
    }

    private static boolean isPrivateIpv4Octets(int a, int b) {
        if (a == 0 || a == 10 || a == 127 || a >= 224) return true;
        if (a == 169 && b == 254) return true;
        if (a == 172 && b >= 16 && b <= 31) return true;
        if (a == 192 && b == 168) return true;
        if (a == 100 && b >= 64 && b <= 127) return true;
        if (a == 198 && (b == 18 || b == 19)) return true;
        return false;
    }

    private static boolean isPublicInetAddress(InetAddress addr) {
        if (addr == null) return false;
        if (addr.isAnyLocalAddress() || addr.isLoopbackAddress() || addr.isLinkLocalAddress()
                || addr.isSiteLocalAddress() || addr.isMulticastAddress()) {
            return false;
        }
        byte[] b = addr.getAddress();
        if (b.length == 4) {
            return !isPrivateIpv4Octets(b[0] & 0xFF, b[1] & 0xFF);
        }
        if (b.length == 16) {
            int b0 = b[0] & 0xFF;
            int b1 = b[1] & 0xFF;
            // ULA fc00::/7, link-local fe80::/10, deprecated site-local fec0::/10, discard 100::/64, NAT64 64:ff9b::/96
            if ((b0 & 0xFE) == 0xFC) return false;
            if (b0 == 0xFE && (b1 & 0xC0) == 0x80) return false;
            if (b0 == 0xFE && (b1 & 0xC0) == 0xC0) return false;
            if (b0 == 0x01 && b1 == 0x00) return false;
            if (b0 == 0x00 && b1 == 0x64 && (b[2] & 0xFF) == 0xFF && (b[3] & 0xFF) == 0x9B) return false;
            boolean first10Zero = true;
            for (int i = 0; i < 10; i++) {
                if (b[i] != 0) { first10Zero = false; break; }
            }
            if (first10Zero) {
                int m10 = b[10] & 0xFF;
                int m11 = b[11] & 0xFF;
                if ((m10 == 0 && m11 == 0) || (m10 == 0xFF && m11 == 0xFF)) {
                    return !isPrivateIpv4Octets(b[12] & 0xFF, b[13] & 0xFF);
                }
            }
            // SIIT IPv4-translated ::ffff:0:0:0/96
            boolean siit = true;
            for (int i = 0; i < 8; i++) {
                if (b[i] != 0) { siit = false; break; }
            }
            if (siit && (b[8] & 0xFF) == 0xFF && (b[9] & 0xFF) == 0xFF && b[10] == 0 && b[11] == 0) {
                return !isPrivateIpv4Octets(b[12] & 0xFF, b[13] & 0xFF);
            }
        }
        return true;
    }

    public static boolean isSafePublicUrl(String rawUrl) {
        if (TextUtils.isEmpty(rawUrl)) return false;
        String trimmed = rawUrl.trim();
        if (trimmed.indexOf('\\') >= 0 || trimmed.indexOf('\r') >= 0
                || trimmed.indexOf('\n') >= 0 || trimmed.indexOf('\t') >= 0) {
            return false;
        }
        try {
            Uri u = Uri.parse(trimmed);
            String scheme = u.getScheme();
            if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) return false;
            if (!TextUtils.isEmpty(u.getUserInfo())) return false;
            String host = u.getHost();
            if (TextUtils.isEmpty(host)) return false;
            if (host.indexOf('\\') >= 0 || host.indexOf('\r') >= 0 || host.indexOf('\n') >= 0) return false;
            String h = host.toLowerCase(Locale.US).replace("[", "").replace("]", "").replaceAll("\\.+$", "");
            if (TextUtils.isEmpty(h)) return false;
            if ("localhost".equals(h) || h.endsWith(".localhost") || h.endsWith(".local") || h.endsWith(".internal")) return false;
            if (h.contains(":")) {
                if (!h.matches("^[0-9a-f:.]+$")) return false;
                InetAddress addr = InetAddress.getByName("[" + h + "]");
                return isPublicInetAddress(addr);
            }
            if (!h.matches("^[a-z0-9.-]+$")) return false;
            String[] parts = h.split("\\.", -1);
            if (parts.length < 2) return false;
            boolean allNumericLike = true;
            for (String part : parts) {
                if (TextUtils.isEmpty(part)) return false;
                if (!part.matches("^(0x[0-9a-f]+|0[0-7]+|\\d+)$")) {
                    allNumericLike = false;
                }
            }
            if (allNumericLike) {
                if (parts.length != 4) return false;
                int[] oct = new int[4];
                for (int i = 0; i < 4; i++) {
                    if (!parts[i].matches("^(0|[1-9]\\d{0,2})$")) return false;
                    oct[i] = Integer.parseInt(parts[i]);
                    if (oct[i] > 255) return false;
                }
                return !isPrivateIpv4Octets(oct[0], oct[1]);
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * DNS-resolving SSRF guard (10s TTL cache) for background threads / shouldInterceptRequest.
     * Never blocks the UI thread with DNS queries.
     */
    public static boolean isSafePublicUrlResolved(String rawUrl) {
        if (!isSafePublicUrl(rawUrl)) return false;
        try {
            Uri u = Uri.parse(rawUrl.trim());
            String host = u.getHost();
            if (TextUtils.isEmpty(host)) return false;
            String h = host.toLowerCase(Locale.US).replace("[", "").replace("]", "").replaceAll("\\.+$", "");
            if (h.contains(":") || h.matches("^\\d+\\.\\d+\\.\\d+\\.\\d+$")) {
                return true; // already validated numerically in isSafePublicUrl
            }
            long now = System.currentTimeMillis();
            long[] cached = HOST_DNS_CACHE.get(h);
            if (cached != null && now < cached[1]) {
                return cached[0] == 1L;
            }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                return true;
            }
            if (HOST_DNS_CACHE.size() > 512) {
                HOST_DNS_CACHE.clear();
            }
            InetAddress[] addrs = InetAddress.getAllByName(h);
            if (addrs == null || addrs.length == 0) {
                HOST_DNS_CACHE.put(h, new long[]{0L, now + HOST_DNS_NEG_TTL_MS});
                return false;
            }
            for (InetAddress a : addrs) {
                if (!isPublicInetAddress(a)) {
                    HOST_DNS_CACHE.put(h, new long[]{0L, now + HOST_DNS_NEG_TTL_MS});
                    return false;
                }
            }
            HOST_DNS_CACHE.put(h, new long[]{1L, now + HOST_DNS_POS_TTL_MS});
            return true;
        } catch (Throwable ignore) {
            return false;
        }
    }

    // ---- Atomic Thumbnail Capture & DOM Interaction ----

    public static void captureActiveWebViewThumbnailAsync(Context ctx) {
        final Context app = ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
        AndroidUtilities.runOnUIThread(() -> {
            WebView wv = PERSISTENT_WEBVIEW;
            if (wv == null || wv.getWidth() < 40 || wv.getHeight() < 40) return;
            try {
                int w = Math.min(wv.getWidth(), 720);
                int h = Math.min(wv.getHeight(), 520);
                Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565);
                Canvas canvas = new Canvas(bmp);
                float sx = (float) w / (float) wv.getWidth();
                canvas.scale(sx, sx);
                wv.draw(canvas);
                THUMB_EXEC.execute(() -> saveThumbBitmapAtomic(app, bmp, "projects/browser/live_thumb.png"));
            } catch (Throwable ignore) {
            }
        });
    }

    private static String saveThumbBitmapAtomic(Context ctx, Bitmap bmp, String relPath) {
        if (ctx == null || bmp == null || bmp.isRecycled()) return "";
        File tmp = null;
        try {
            File target = AuraAiWorkspace.resolveSafe(ctx, relPath);
            if (target == null) {
                return "";
            }
            File p = target.getParentFile();
            if (p != null && !p.exists()) p.mkdirs();
            tmp = File.createTempFile("thumb_", ".tmp", p);
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                bmp.compress(Bitmap.CompressFormat.PNG, 85, fos);
                fos.flush();
            }
            if (!tmp.renameTo(target)) {
                try (java.io.FileInputStream fis = new java.io.FileInputStream(tmp);
                     FileOutputStream fos = new FileOutputStream(target)) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = fis.read(buf)) != -1) fos.write(buf, 0, n);
                    fos.flush();
                }
            }
            synchronized (STATE_LOCK) {
                STATE.latestThumbRelPath = relPath;
                STATE.lastUpdatedMs = System.currentTimeMillis();
            }
            notifyListeners();
            return relPath;
        } catch (Throwable t) {
            return "";
        } finally {
            if (tmp != null && tmp.exists()) {
                try { tmp.delete(); } catch (Throwable ignore) {}
            }
            try { if (!bmp.isRecycled()) bmp.recycle(); } catch (Throwable ignore) {}
        }
    }

    public static String captureActiveWebViewScreenshotSync(Context ctx) {
        final AtomicReference<Bitmap> ref = new AtomicReference<>(null);
        final CountDownLatch latch = new CountDownLatch(1);
        AndroidUtilities.runOnUIThread(() -> {
            try {
                WebView wv = PERSISTENT_WEBVIEW;
                if (wv != null && wv.getWidth() >= 40 && wv.getHeight() >= 40) {
                    int w = Math.min(wv.getWidth(), 1080);
                    int h = Math.min(wv.getHeight(), 1440);
                    Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565);
                    Canvas canvas = new Canvas(bmp);
                    float sx = (float) w / (float) wv.getWidth();
                    canvas.scale(sx, sx);
                    wv.draw(canvas);
                    ref.set(bmp);
                }
            } catch (Throwable ignore) {
            } finally {
                latch.countDown();
            }
        });
        try {
            latch.await(4, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        Bitmap bmp = ref.get();
        if (bmp == null) return "";
        String rel = "projects/browser/shot_" + System.currentTimeMillis() + ".png";
        return saveThumbBitmapAtomic(ctx, bmp, rel);
    }

    public static String evalInActiveBrowserSync(Context ctx, String js, int timeoutSec) {
        if (PERSISTENT_WEBVIEW == null) {
            return "ERROR: Browser session not started. Call cloud_browser_open first (or use cloud_browser_screenshot / cloud_browser_extract for headless Cloudflare rendering).";
        }
        final AtomicReference<String> out = new AtomicReference<>("");
        final CountDownLatch latch = new CountDownLatch(1);
        AndroidUtilities.runOnUIThread(() -> {
            WebView cur = PERSISTENT_WEBVIEW;
            if (cur == null) {
                out.set("ERROR: Browser closed.");
                latch.countDown();
                return;
            }
            try {
                cur.evaluateJavascript(js, value -> {
                    out.set(unquoteJsResult(value));
                    latch.countDown();
                });
            } catch (Throwable t) {
                out.set("ERROR: " + AuraUiHelper.friendlyNetworkError(t, "Browser script failed"));
                latch.countDown();
            }
        });
        try {
            if (!latch.await(Math.max(3, timeoutSec), TimeUnit.SECONDS)) {
                return "ERROR: Timed out waiting for browser script.";
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "ERROR: Interrupted.";
        }
        return out.get();
    }

    public static String inspectActiveBrowser(Context ctx) {
        String js = "(function(){try{"
                + "var out={url:location.href,title:document.title||'',text:(document.body?document.body.innerText:'').slice(0,2400),elements:[]};"
                + "var els=document.querySelectorAll('a,button,input,textarea,select,[role=\"button\"],[contenteditable=\"true\"]');"
                + "var idx=0;"
                + "for(var i=0;i<els.length&&idx<45;i++){"
                + "  var el=els[i]; var r=el.getBoundingClientRect();"
                + "  if(r.width<4||r.height<4) continue;"
                + "  idx++; el.setAttribute('data-aura-idx', String(idx));"
                + "  var lbl=(el.innerText||el.value||el.placeholder||el.getAttribute('aria-label')||el.name||'').replace(/\\s+/g,' ').trim().slice(0,80);"
                + "  var type=(el.type||'').toLowerCase();"
                + "  if(type==='password') lbl='[password input]';"
                + "  out.elements.push({i:idx,tag:el.tagName.toLowerCase(),type:type,label:lbl,href:(el.href||'').slice(0,120)});"
                + "}"
                + "return JSON.stringify(out);"
                + "}catch(e){return 'ERROR: '+e.message;}})()";
        String res = evalInActiveBrowserSync(ctx, js, 8);
        captureActiveWebViewThumbnailAsync(ctx);
        return res;
    }

    public static String runBuiltInAction(Context ctx, String action, String selector, String text, String direction, String script, boolean submit) {
        return runBuiltInAction(ctx, action, selector, text, direction, script, submit, false);
    }

    public static String runBuiltInAction(Context ctx, String action, String selector, String text, String direction, String script, boolean submit, boolean userInitiated) {
        String act = action != null ? action.trim().toLowerCase(Locale.US) : "";
        SessionState st = getState();
        if (!userInitiated && st.userTookOver && !"inspect".equals(act) && !"close".equals(act) && !"paste".equals(act)) {
            return "PAUSED_USER_IN_CONTROL: The user currently tapped 'Take over'. Wait for them to tap 'Hand back'.";
        }
        if (!TextUtils.isEmpty(st.remoteBaseUrl) && !TextUtils.isEmpty(st.remoteToken) && !"close".equals(act)) {
            boolean driveStatus = !"inspect".equals(act) && !"paste".equals(act) && !"meta".equals(act);
            if (driveStatus) setAiWorking("Cloud Chrome: " + act + "...", null);
            try {
                JSONObject req = new JSONObject();
                req.put("action", "paste".equals(act) ? "input_text" : act);
                if (!TextUtils.isEmpty(selector)) req.put("selector", selector);
                if (!TextUtils.isEmpty(text)) req.put("text", text);
                if (!TextUtils.isEmpty(direction)) req.put("direction", direction);
                if (!TextUtils.isEmpty(script)) req.put("script", script);
                req.put("submit", submit);
                JSONObject res = callRemoteNodeActionSync(st.remoteBaseUrl, st.remoteToken, req, 18000);
                String rUrl = optJsonStr(res, "url", "");
                String rTitle = optJsonStr(res, "title", "");
                if (!TextUtils.isEmpty(rUrl) || !TextUtils.isEmpty(rTitle)) {
                    updatePageMeta(rUrl, rTitle);
                }
                String out = optJsonStr(res, "result", "");
                if (!TextUtils.isEmpty(out)) return out;
                return res.optBoolean("ok", false) ? "OK" : "ERROR: Remote Cloud Chrome action failed.";
            } catch (Throwable t) {
                return "ERROR: " + AuraUiHelper.friendlyNetworkError(t, "Cloud Node Chrome action failed");
            } finally {
                if (driveStatus) setAiIdleRestorePage();
            }
        }
        if (!TextUtils.isEmpty(st.remoteLiveUrl) && !"close".equals(act)) {
            return "REMOTE_LIVE_VIEW_ACTIVE: Currently streaming " + st.remoteProvider
                    + " Live View. User can interact directly via 'Take over' / 'Hand back', or use cloud_browser_extract / cloud_browser_screenshot for headless data, or switch to Built-In Agent Browser for direct DOM click/type.";
        }
        switch (act) {
            case "inspect":
                setAiWorking("Inspecting page...", null);
                try {
                    return inspectActiveBrowser(ctx);
                } finally {
                    setAiIdleRestorePage();
                }
            case "click": {
                setAiWorking("Clicking " + (!TextUtils.isEmpty(text) ? text : selector) + "...", null);
                try {
                String selJs = JSONObject.quote(selector != null ? selector.trim() : "");
                String txtJs = JSONObject.quote(text != null ? text.trim() : "");
                // Prioritize explicit selector/index, then interactive elements, then deepest leaf text match (never root <div>!)
                String js = "(function(){try{"
                        + "var sel=" + selJs + ", txt=" + txtJs + ";"
                        + "var el=null;"
                        + "if(/^\\d+$/.test(sel)) el=document.querySelector('[data-aura-idx=\"'+sel+'\"]');"
                        + "if(!el && sel) el=document.querySelector(sel);"
                        + "if(!el && txt){"
                        + "  var q=txt.toLowerCase();"
                        + "  var pools=['a,button,input,[role=\"button\"]','span,label,li,div'];"
                        + "  for(var p=0;p<pools.length&&!el;p++){"
                        + "    var all=document.querySelectorAll(pools[p]); var best=null; var bestScore=999999;"
                        + "    for(var i=0;i<all.length;i++){"
                        + "      var cur=all[i]; var r=cur.getBoundingClientRect();"
                        + "      if(r.width<4||r.height<4) continue;"
                        + "      var s=(cur.innerText||cur.value||cur.getAttribute('aria-label')||'').replace(/\\s+/g,' ').trim().toLowerCase();"
                        + "      if(!s) continue;"
                        + "      if(s===q){ best=cur; break; }"
                        + "      if(s.indexOf(q)>=0 && s.length<bestScore){ best=cur; bestScore=s.length; }"
                        + "    }"
                        + "    if(best) el=best;"
                        + "  }"
                        + "}"
                        + "if(!el) return 'NOT_FOUND: No matching visible element for selector/text.';"
                        + "el.scrollIntoView({block:'center'});"
                        + "el.click();"
                        + "return 'CLICKED: '+(el.tagName||'')+' '+(el.innerText||el.value||el.getAttribute('aria-label')||'').replace(/\\s+/g,' ').trim().slice(0,60);"
                        + "}catch(e){return 'ERROR: '+e.message;}})()";
                String r = evalInActiveBrowserSync(ctx, js, 8);
                AndroidUtilities.runOnUIThread(() -> captureActiveWebViewThumbnailAsync(ctx), 900);
                return r;
                } finally {
                    setAiIdleRestorePage();
                }
            }
            case "type": {
                setAiWorking("Typing into page...", null);
                try {
                String selJs = JSONObject.quote(selector != null ? selector.trim() : "");
                String valJs = JSONObject.quote(text != null ? text : "");
                // Uses native HTMLInputElement/HTMLTextAreaElement prototype setter so React/Vue/Next.js controlled inputs update!
                String js = "(function(){try{"
                        + "var sel=" + selJs + ", val=" + valJs + ", doSub=" + (submit ? "true" : "false") + ";"
                        + "var el=null;"
                        + "if(/^\\d+$/.test(sel)) el=document.querySelector('[data-aura-idx=\"'+sel+'\"]');"
                        + "if(!el && sel) el=document.querySelector(sel);"
                        + "if(!el){ var ae=document.activeElement; el=(ae && (ae.tagName==='INPUT'||ae.tagName==='TEXTAREA'||ae.isContentEditable)) ? ae : document.querySelector('input:not([type=hidden]),textarea,[contenteditable=\"true\"]'); }"
                        + "if(!el) return 'NOT_FOUND: No input field found.';"
                        + "el.focus();"
                        + "if(el.isContentEditable){ el.innerText=val; }"
                        + "else if(el.tagName==='TEXTAREA'){ var d=Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype,'value'); if(d&&d.set) d.set.call(el,val); else el.value=val; }"
                        + "else if(el.tagName==='INPUT'){ var d=Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value'); if(d&&d.set) d.set.call(el,val); else el.value=val; }"
                        + "else { el.value=val; }"
                        + "el.dispatchEvent(new Event('input',{bubbles:true}));"
                        + "el.dispatchEvent(new Event('change',{bubbles:true}));"
                        + "if(doSub){"
                        + "  if(el.form){ if(el.form.requestSubmit){ el.form.requestSubmit(); } else { el.form.submit(); } } else {"
                        + "    el.dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true}));"
                        + "    el.dispatchEvent(new KeyboardEvent('keyup',{key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true}));"
                        + "  }"
                        + "}"
                        + "return 'TYPED into '+(el.tagName||'')+(doSub?' + submitted':'');"
                        + "}catch(e){return 'ERROR: '+e.message;}})()";
                String r = evalInActiveBrowserSync(ctx, js, 8);
                AndroidUtilities.runOnUIThread(() -> captureActiveWebViewThumbnailAsync(ctx), 900);
                return r;
                } finally {
                    setAiIdleRestorePage();
                }
            }
            case "scroll": {
                String dir = direction != null ? direction.trim().toLowerCase(Locale.US) : "down";
                int dy = "up".equals(dir) ? -650 : ("top".equals(dir) ? -99999 : ("bottom".equals(dir) ? 99999 : 650));
                setAiWorking("Scrolling " + dir + "...", null);
                try {
                String r = evalInActiveBrowserSync(ctx, "(function(){window.scrollBy(0," + dy + ");return 'SCROLLED y='+window.scrollY;})()", 5);
                AndroidUtilities.runOnUIThread(() -> captureActiveWebViewThumbnailAsync(ctx), 400);
                return r;
                } finally {
                    setAiIdleRestorePage();
                }
            }
            case "back": {
                final boolean[] moved = new boolean[]{false};
                final CountDownLatch l = new CountDownLatch(1);
                AndroidUtilities.runOnUIThread(() -> {
                    try {
                        if (PERSISTENT_WEBVIEW != null && PERSISTENT_WEBVIEW.canGoBack()) {
                            setAiWorking("Going back...", null);
                            final long navGen = NAV_WORKING_GEN.get();
                            PERSISTENT_WEBVIEW.goBack();
                            moved[0] = true;
                            AndroidUtilities.runOnUIThread(() -> {
                                if (NAV_WORKING_GEN.get() == navGen) {
                                    setAiIdleRestorePage();
                                }
                            }, 3500L);
                        }
                    } finally {
                        l.countDown();
                    }
                });
                try { l.await(2, TimeUnit.SECONDS); } catch (InterruptedException ignore) { Thread.currentThread().interrupt(); }
                if (!moved[0]) return "No previous page in browser history.";
                return "Navigated back.";
            }
            case "reload": {
                final boolean[] didReload = new boolean[]{false};
                final CountDownLatch l = new CountDownLatch(1);
                AndroidUtilities.runOnUIThread(() -> {
                    try {
                        if (PERSISTENT_WEBVIEW != null && !TextUtils.isEmpty(PERSISTENT_WEBVIEW.getUrl())) {
                            setAiWorking("Reloading page...", null);
                            final long navGen = NAV_WORKING_GEN.get();
                            PERSISTENT_WEBVIEW.reload();
                            didReload[0] = true;
                            AndroidUtilities.runOnUIThread(() -> {
                                if (NAV_WORKING_GEN.get() == navGen) {
                                    setAiIdleRestorePage();
                                }
                            }, 3500L);
                        }
                    } finally {
                        l.countDown();
                    }
                });
                try { l.await(2, TimeUnit.SECONDS); } catch (InterruptedException ignore) { Thread.currentThread().interrupt(); }
                if (!didReload[0]) return "ERROR: No active page to reload.";
                return "Reloaded page.";
            }
            case "eval":
            case "eval_js":
                if (TextUtils.isEmpty(script)) return "ERROR: script is required for eval_js.";
                setAiWorking("Running page script...", null);
                try {
                    return evalUserScriptInActiveBrowser(ctx, script);
                } finally {
                    setAiIdleRestorePage();
                }
            case "paste": {
                String valJs = JSONObject.quote(text != null ? text : "");
                return evalInActiveBrowserSync(ctx, "(function(){try{var ae=document.activeElement;var el=(ae && (ae.tagName==='INPUT'||ae.tagName==='TEXTAREA'||ae.isContentEditable))?ae:document.querySelector('input:not([type=hidden]),textarea,[contenteditable=\"true\"]');if(!el)return 'NO_INPUT';el.focus();var val=(el.value||'')+" + valJs + ";if(el.isContentEditable){el.innerText=(el.innerText||'')+" + valJs + ";}else if(el.tagName==='TEXTAREA'){var d=Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype,'value');if(d&&d.set)d.set.call(el,val);else el.value=val;}else if(el.tagName==='INPUT'){var d=Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value');if(d&&d.set)d.set.call(el,val);else el.value=val;}else{el.value=val;}el.dispatchEvent(new Event('input',{bubbles:true}));el.dispatchEvent(new Event('change',{bubbles:true}));return 'PASTED';}catch(e){return 'ERROR: '+e.message;}})()", 5);
            }
            case "close":
                destroySession(ctx);
                return "Cloud Browser session closed and RAM released.";
            default:
                return "ERROR: Unknown browser action '" + action + "'. Use: inspect, click, type, scroll, back, reload, eval_js, wait_for_human, close.";
        }
    }

    private static String buildBrowserEvalWrapper(String code, boolean asExpression) {
        String body = asExpression
                ? ("  var __r=(function(){return (\n" + code + "\n);})();")
                : ("  var __r=(function(){\n" + code + "\n})();");
        return "(function(){"
                + "var __ser=function(v){if(v===undefined)return 'undefined';if(v===null)return 'null';if(typeof v==='string')return v;try{var __s=JSON.stringify(v);return __s===undefined?String(v):__s;}catch(e){return String(v);}};"
                + "try{"
                + body
                + "  return JSON.stringify({ok:true,val:__ser(__r)});"
                + "}catch(e){"
                + "  var __em=(e&&e.message)?String(e.message):(e==null?'':String(e));"
                + "  return JSON.stringify({ok:false,err:__em});"
                + "}"
                + "})()";
    }

    private static String evalUserScriptInActiveBrowser(Context ctx, String script) {
        String raw = evalInActiveBrowserSync(ctx, buildBrowserEvalWrapper(script, true), 10);
        if (raw != null && raw.startsWith("ERROR:")) return raw;
        if (raw == null || raw.isEmpty() || !raw.startsWith("{")) {
            raw = evalInActiveBrowserSync(ctx, buildBrowserEvalWrapper(script, false), 10);
            if (raw != null && raw.startsWith("ERROR:")) return raw;
            if (raw == null || raw.isEmpty() || !raw.startsWith("{")) {
                return "ERROR: Syntax error in script.";
            }
        }
        try {
            JSONObject obj = new JSONObject(raw);
            if (!obj.optBoolean("ok", false)) {
                String errMsg = obj.isNull("err") ? "" : obj.optString("err", "").trim();
                if ("null".equalsIgnoreCase(errMsg) || "undefined".equalsIgnoreCase(errMsg)) errMsg = "";
                return "ERROR: " + (TextUtils.isEmpty(errMsg) ? "Script execution failed." : errMsg);
            }
            String val = obj.isNull("val") ? "null" : obj.optString("val", "");
            return val.length() > 16000 ? (val.substring(0, 16000) + "... [truncated]") : val;
        } catch (Throwable e) {
            return raw;
        }
    }

    private static String unquoteJsResult(String raw) {
        if (raw == null || "null".equals(raw)) return "";
        if (raw.length() >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) {
            try {
                JSONObject o = new JSONObject("{\"v\":" + raw + "}");
                return o.isNull("v") ? "" : o.optString("v", raw);
            } catch (Throwable ignore) {
            }
        }
        return raw;
    }

    // ---- 3-Tier Unlimited Real Browser Engine (Compute Node -> On-Device Chromium -> Cloudflare Backup) ----

    private static boolean isBitmapVisuallyNonBlank(Bitmap bmp) {
        if (bmp == null || bmp.isRecycled()) return false;
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        if (w < 8 || h < 8) return false;
        int ref = bmp.getPixel(w / 10, h / 10);
        for (int r = 1; r <= 8; r++) {
            int y = Math.min(h - 1, (h * r) / 9);
            for (int c = 1; c <= 8; c++) {
                int x = Math.min(w - 1, (w * c) / 9);
                if (bmp.getPixel(x, y) != ref) return true;
            }
        }
        return false;
    }

    private static String normalizeComparableUrl(String u) {
        if (TextUtils.isEmpty(u)) return "";
        String s = u.trim();
        int hash = s.indexOf('#');
        if (hash >= 0) s = s.substring(0, hash);
        while (s.endsWith("/") && s.length() > 8) s = s.substring(0, s.length() - 1);
        return s.toLowerCase(Locale.US);
    }

    private static boolean urlsRoughlyMatch(String a, String b) {
        String na = normalizeComparableUrl(a);
        String nb = normalizeComparableUrl(b);
        return !TextUtils.isEmpty(na) && na.equals(nb);
    }

    private static void saveBytesToWorkspaceAtomic(Context ctx, byte[] data, String relPath) throws Exception {
        File out = AuraAiWorkspace.resolveSafe(ctx, relPath);
        if (out == null) throw new Exception("Workspace path unavailable.");
        File parent = out.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        File tmp = File.createTempFile("aura_br_", ".tmp", parent);
        try {
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(data);
                fos.flush();
            }
            if (!tmp.renameTo(out)) {
                try (java.io.FileInputStream fis = new java.io.FileInputStream(tmp);
                     FileOutputStream fos = new FileOutputStream(out)) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = fis.read(buf)) != -1) fos.write(buf, 0, n);
                    fos.flush();
                }
            }
        } finally {
            if (tmp.exists()) {
                try { tmp.delete(); } catch (Throwable ignore) {}
            }
        }
    }

    private static boolean isDefiniteClientHttpError(int code) {
        return code == 400 || code == 404 || code == 405 || code == 410 || code == 451;
    }

    private static WebViewClient buildHeadlessWebViewClient(
            boolean allowNetwork,
            boolean ignoreAboutBlank,
            CountDownLatch done,
            java.util.concurrent.atomic.AtomicBoolean mainErr,
            java.util.concurrent.atomic.AtomicInteger httpErrCode) {
        return new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (!allowNetwork) return true;
                Uri u = request != null ? request.getUrl() : null;
                if (u == null) return true;
                String scheme = u.getScheme();
                if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) return true;
                return isBlockedLocalTarget(u);
            }

            @SuppressWarnings("deprecation")
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                if (!allowNetwork || TextUtils.isEmpty(url)) return true;
                Uri u = Uri.parse(url);
                String scheme = u.getScheme();
                if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) return true;
                return isBlockedLocalTarget(u);
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri u = request != null ? request.getUrl() : null;
                if (u == null) return null;
                String scheme = u.getScheme() != null ? u.getScheme().toLowerCase(Locale.US) : "";
                if ("about".equals(scheme) || "data".equals(scheme)) return null;
                if (!allowNetwork) {
                    return new WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", null,
                            new ByteArrayInputStream(new byte[0]));
                }
                if ("blob".equals(scheme)) return null;
                if ((!"http".equals(scheme) && !"https".equals(scheme))
                        || u.getPort() == 8765
                        || !isSafePublicUrlResolved(u.toString())) {
                    return new WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", null,
                            new ByteArrayInputStream(new byte[0]));
                }
                return super.shouldInterceptRequest(view, request);
            }

            @Override
            public void onPageFinished(WebView view, String finishedUrl) {
                if (done == null) return;
                if (ignoreAboutBlank && (TextUtils.isEmpty(finishedUrl) || "about:blank".equalsIgnoreCase(finishedUrl))) {
                    return;
                }
                done.countDown();
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, android.webkit.WebResourceError error) {
                if (done != null && mainErr != null && request != null && request.isForMainFrame()) {
                    mainErr.set(true);
                    done.countDown();
                }
            }

            @Override
            public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse errorResponse) {
                if (Build.VERSION.SDK_INT >= 23 && done != null && mainErr != null
                        && request != null && request.isForMainFrame()
                        && errorResponse != null && errorResponse.getStatusCode() >= 400) {
                    if (httpErrCode != null) httpErrCode.compareAndSet(0, errorResponse.getStatusCode());
                    mainErr.set(true);
                    done.countDown();
                }
            }
        };
    }

    private static String getLivePersistentUrlSync() {
        WebView wv = PERSISTENT_WEBVIEW;
        if (wv == null) return "";
        if (Looper.myLooper() == Looper.getMainLooper()) {
            try {
                String u = wv.getUrl();
                return u != null ? u : "";
            } catch (Throwable ignore) {
                return "";
            }
        }
        final AtomicReference<String> ref = new AtomicReference<>("");
        final CountDownLatch latch = new CountDownLatch(1);
        AndroidUtilities.runOnUIThread(() -> {
            try {
                WebView cur = PERSISTENT_WEBVIEW;
                String u = cur != null ? cur.getUrl() : null;
                ref.set(u != null ? u : "");
            } catch (Throwable ignore) {
            } finally {
                latch.countDown();
            }
        });
        try {
            latch.await(1, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return ref.get();
    }

    private static WebView createHeadlessWebViewOnMain(Context app, int w, int h, boolean allowJs, boolean allowNetwork) {
        return createHeadlessWebViewOnMain(app, w, h, allowJs, allowNetwork, true);
    }

    @SuppressLint("SetJavaScriptEnabled")
    private static WebView createHeadlessWebViewOnMain(Context app, int w, int h, boolean allowJs, boolean allowNetwork, boolean wideViewport) {
        WebView wv = new WebView(app);
        wv.setLayerType(View.LAYER_TYPE_SOFTWARE, null);
        wv.setBackgroundColor(Color.WHITE);
        WebSettings ws = wv.getSettings();
        ws.setJavaScriptEnabled(allowJs);
        ws.setDomStorageEnabled(allowJs);
        ws.setDatabaseEnabled(false);
        ws.setAllowFileAccess(false);
        ws.setAllowContentAccess(false);
        ws.setLoadWithOverviewMode(wideViewport);
        ws.setUseWideViewPort(wideViewport);
        ws.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        if (isDesktopMode(app)) {
            ws.setUserAgentString(DESKTOP_UA);
        }
        wv.setWebViewClient(buildHeadlessWebViewClient(allowNetwork, false, null, null, null));
        wv.measure(
                View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        );
        wv.layout(0, 0, w, h);
        return wv;
    }

    private static void destroyTempWebViewOnMain(WebView wv) {
        if (wv == null) return;
        try {
            wv.stopLoading();
            wv.setWebViewClient(new WebViewClient());
            wv.setWebChromeClient(null);
            wv.destroy();
        } catch (Throwable ignore) {
        }
    }

    private static String evalOnWebViewSync(WebView wv, String js, int timeoutSec) {
        if (wv == null) return "";
        final AtomicReference<String> ref = new AtomicReference<>("");
        final CountDownLatch latch = new CountDownLatch(1);
        AndroidUtilities.runOnUIThread(() -> {
            try {
                wv.evaluateJavascript(js, val -> {
                    ref.set(unquoteJsResult(val));
                    latch.countDown();
                });
            } catch (Throwable ignore) {
                latch.countDown();
            }
        });
        try {
            latch.await(Math.max(2, timeoutSec), TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return ref.get();
    }

    private static boolean loadInHeadlessWebViewSync(WebView wv, String url, String html, boolean ignoreAboutBlank, int timeoutSec, int settleMs) {
        return loadInHeadlessWebViewSync(wv, url, html, ignoreAboutBlank, timeoutSec, settleMs, null);
    }

    private static boolean loadInHeadlessWebViewSync(WebView wv, String url, String html, boolean ignoreAboutBlank, int timeoutSec, int settleMs, java.util.concurrent.atomic.AtomicInteger httpErrCodeOut) {
        final CountDownLatch done = new CountDownLatch(1);
        final java.util.concurrent.atomic.AtomicBoolean mainErr = new java.util.concurrent.atomic.AtomicBoolean(false);
        final boolean allowNetwork = TextUtils.isEmpty(html);
        AndroidUtilities.runOnUIThread(() -> {
            try {
                wv.setWebViewClient(buildHeadlessWebViewClient(allowNetwork, ignoreAboutBlank, done, mainErr, httpErrCodeOut));
                if (!TextUtils.isEmpty(html)) {
                    wv.loadDataWithBaseURL("about:blank", html, "text/html", "UTF-8", null);
                } else {
                    wv.loadUrl(url);
                }
            } catch (Throwable ignore) {
                mainErr.set(true);
                done.countDown();
            }
        });
        boolean ok = false;
        try {
            ok = done.await(Math.max(4, timeoutSec), TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        if (!ok || mainErr.get()) return false;
        if (settleMs > 0) {
            try {
                Thread.sleep(settleMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return true;
    }

    private static String captureLocalUrlScreenshotSync(Context ctx, String cleanUrl, boolean fullPage, int width, int height) {
        if (Looper.myLooper() == Looper.getMainLooper()) return null;
        final Context app = ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
        if (app == null) return null;
        SessionState st = getState();
        if (!fullPage && width <= 0 && height <= 0 && PERSISTENT_WEBVIEW != null && !st.pageLoading && urlsRoughlyMatch(getLivePersistentUrlSync(), cleanUrl)) {
            String shot = captureActiveWebViewScreenshotSync(app);
            if (!TextUtils.isEmpty(shot)) {
                return "On-Device Chromium PNG screenshot saved -> " + shot + " (active session)";
            }
        }
        final int targetW = Math.max(320, Math.min(1440, width > 0 ? width : 1080));
        final int baseH = Math.max(320, Math.min(2000, height > 0 ? height : 1440));
        final AtomicReference<WebView> wvRef = new AtomicReference<>(null);
        final AtomicBoolean abandoned = new AtomicBoolean(false);
        final CountDownLatch createLatch = new CountDownLatch(1);
        AndroidUtilities.runOnUIThread(() -> {
            try {
                WebView created = createHeadlessWebViewOnMain(app, targetW, baseH, true, true);
                if (abandoned.get()) {
                    destroyTempWebViewOnMain(created);
                    return;
                }
                wvRef.set(created);
            } catch (Throwable ignore) {
            } finally {
                createLatch.countDown();
            }
        });
        try {
            if (!createLatch.await(5, TimeUnit.SECONDS)) {
                abandoned.set(true);
                return null;
            }
        } catch (InterruptedException e) {
            abandoned.set(true);
            Thread.currentThread().interrupt();
            return null;
        }
        final WebView wv = wvRef.get();
        if (wv == null) return null;
        try {
            java.util.concurrent.atomic.AtomicInteger httpCode = new java.util.concurrent.atomic.AtomicInteger(0);
            if (!loadInHeadlessWebViewSync(wv, cleanUrl, null, true, 14, 500, httpCode)) {
                if (isDefiniteClientHttpError(httpCode.get())) {
                    return "ERROR: Page returned HTTP " + httpCode.get() + " (" + cleanUrl + ")";
                }
                return null;
            }
            int scrollH = baseH;
            int textLen = 0;
            String metrics = evalOnWebViewSync(wv,
                    "(function(){var h=Math.max(document.body?document.body.scrollHeight:0,document.documentElement?document.documentElement.scrollHeight:0);"
                            + "var iw=window.innerWidth||0;"
                            + "var sc=iw>0?Math.max(0.25,Math.min(4.0," + targetW + "/iw)):1.0;"
                            + "var t=(document.body&&document.body.innerText?document.body.innerText:'').trim().length;"
                            + "return Math.round(h*sc)+':'+t;})()", 4);
            if (!TextUtils.isEmpty(metrics) && metrics.contains(":")) {
                String[] parts = metrics.split(":", 2);
                try { scrollH = Integer.parseInt(parts[0].trim()); } catch (Throwable ignore) {}
                try { textLen = Integer.parseInt(parts[1].trim()); } catch (Throwable ignore) {}
            }
            final int capH = fullPage ? Math.max(baseH, Math.min(scrollH, 4096)) : baseH;
            if (fullPage && capH != baseH) {
                final CountDownLatch relayoutLatch = new CountDownLatch(1);
                AndroidUtilities.runOnUIThread(() -> {
                    try {
                        wv.measure(
                                View.MeasureSpec.makeMeasureSpec(targetW, View.MeasureSpec.EXACTLY),
                                View.MeasureSpec.makeMeasureSpec(capH, View.MeasureSpec.EXACTLY)
                        );
                        wv.layout(0, 0, targetW, capH);
                    } finally {
                        relayoutLatch.countDown();
                    }
                });
                try { relayoutLatch.await(3, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return null; }
                try { Thread.sleep(250); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return null; }
            }
            final AtomicReference<Bitmap> bmpRef = new AtomicReference<>(null);
            final AtomicBoolean drawAbandoned = new AtomicBoolean(false);
            final CountDownLatch drawLatch = new CountDownLatch(1);
            AndroidUtilities.runOnUIThread(() -> {
                Bitmap bmp = null;
                try {
                    if (drawAbandoned.get()) return;
                    Bitmap.Config cfg = ((long) targetW * capH <= 2_200_000L) ? Bitmap.Config.ARGB_8888 : Bitmap.Config.RGB_565;
                    bmp = Bitmap.createBitmap(targetW, capH, cfg);
                    Canvas canvas = new Canvas(bmp);
                    canvas.drawColor(Color.WHITE);
                    wv.draw(canvas);
                    if (drawAbandoned.get()) {
                        bmp.recycle();
                        return;
                    }
                    bmpRef.set(bmp);
                    bmp = null;
                } catch (Throwable ignore) {
                    if (bmp != null && !bmp.isRecycled()) bmp.recycle();
                } finally {
                    drawLatch.countDown();
                }
            });
            try {
                if (!drawLatch.await(6, TimeUnit.SECONDS)) {
                    drawAbandoned.set(true);
                    Bitmap late = bmpRef.getAndSet(null);
                    if (late != null && !late.isRecycled()) late.recycle();
                    return null;
                }
            } catch (InterruptedException e) {
                drawAbandoned.set(true);
                Bitmap late = bmpRef.getAndSet(null);
                if (late != null && !late.isRecycled()) late.recycle();
                Thread.currentThread().interrupt();
                return null;
            }
            Bitmap bmp = bmpRef.get();
            if (bmp == null) return null;
            try {
                if (textLen > 10 && !isBitmapVisuallyNonBlank(bmp)) {
                    return null;
                }
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                bmp.compress(Bitmap.CompressFormat.PNG, 92, baos);
                byte[] png = baos.toByteArray();
                if (png.length < 500) return null;
                String rel = "projects/browser/shot_" + System.currentTimeMillis() + ".png";
                saveBytesToWorkspaceAtomic(app, png, rel);
                synchronized (STATE_LOCK) {
                    if (PERSISTENT_WEBVIEW == null) {
                        STATE.active = true;
                        STATE.currentUrl = cleanUrl;
                        STATE.statusText = "Screenshot ready";
                    } else if (!STATE.waitingForHuman) {
                        STATE.statusText = formatIdleStatusLocked(STATE.pageTitle, STATE.currentUrl);
                    }
                    STATE.latestThumbRelPath = rel;
                    STATE.aiDriving = false;
                    STATE.lastUpdatedMs = System.currentTimeMillis();
                }
                notifyListeners();
                return "On-Device Chromium PNG screenshot saved -> " + rel
                        + " (" + targetW + "x" + capH + ", " + AuraCacheManager.formatBytes(png.length) + ")";
            } finally {
                if (!bmp.isRecycled()) bmp.recycle();
            }
        } catch (Throwable ignore) {
            return null;
        } finally {
            AndroidUtilities.runOnUIThread(() -> destroyTempWebViewOnMain(wv));
        }
    }

    private static String renderLocalPdfSync(Context ctx, String cleanUrl, String html, boolean landscape) {
        if (Looper.myLooper() == Looper.getMainLooper()) return null;
        final Context app = ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
        if (app == null) return null;
        final int pageW = landscape ? 842 : 595;
        final int pageH = landscape ? 595 : 842;
        final int defaultContentW = landscape ? 1122 : 794;
        final boolean hasHtml = !TextUtils.isEmpty(html);
        String targetUrl = cleanUrl;
        if (!hasHtml && TextUtils.isEmpty(targetUrl)) {
            SessionState st = getState();
            if (!TextUtils.isEmpty(st.currentUrl) && isSafePublicUrlResolved(st.currentUrl)) {
                targetUrl = normalizeUrl(st.currentUrl);
            }
        }

        WebView tempWv = null;
        try {
            WebView wv = null;
            int contentW = defaultContentW;
            boolean usingPersistent = false;
            final int initH = hasHtml ? 120 : Math.round(pageH * (defaultContentW / (float) pageW));

            if (hasHtml || (!TextUtils.isEmpty(targetUrl) && isSafePublicUrlResolved(targetUrl))) {
                final AtomicReference<WebView> wvRef = new AtomicReference<>(null);
                final AtomicBoolean abandoned = new AtomicBoolean(false);
                final CountDownLatch cLatch = new CountDownLatch(1);
                AndroidUtilities.runOnUIThread(() -> {
                    try {
                        WebView created = createHeadlessWebViewOnMain(app, defaultContentW, initH, !hasHtml, !hasHtml, !hasHtml);
                        if (abandoned.get()) {
                            destroyTempWebViewOnMain(created);
                            return;
                        }
                        wvRef.set(created);
                    } catch (Throwable ignore) {
                    } finally {
                        cLatch.countDown();
                    }
                });
                try {
                    if (!cLatch.await(5, TimeUnit.SECONDS)) {
                        abandoned.set(true);
                        return null;
                    }
                } catch (InterruptedException e) {
                    abandoned.set(true);
                    Thread.currentThread().interrupt();
                    return null;
                }
                tempWv = wvRef.get();
                java.util.concurrent.atomic.AtomicInteger httpCode = new java.util.concurrent.atomic.AtomicInteger(0);
                if (tempWv != null && loadInHeadlessWebViewSync(tempWv, targetUrl, hasHtml ? html : null, !hasHtml, 14, hasHtml ? 350 : 500, httpCode)) {
                    wv = tempWv;
                } else if (!hasHtml && isDefiniteClientHttpError(httpCode.get())) {
                    return "ERROR: Page returned HTTP " + httpCode.get() + " (" + targetUrl + ")";
                }
            }

            // Fallback only for POST-only/dynamic pages that couldn't reload in temp headless WebView
            if (wv == null && !hasHtml && PERSISTENT_WEBVIEW != null) {
                final int[] pw = new int[]{0};
                final CountDownLatch pwLatch = new CountDownLatch(1);
                AndroidUtilities.runOnUIThread(() -> {
                    try {
                        if (PERSISTENT_WEBVIEW != null) pw[0] = PERSISTENT_WEBVIEW.getWidth();
                    } finally {
                        pwLatch.countDown();
                    }
                });
                try { pwLatch.await(2, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return null; }
                if (pw[0] >= 100 && PERSISTENT_WEBVIEW != null) {
                    wv = PERSISTENT_WEBVIEW;
                    contentW = pw[0];
                    usingPersistent = true;
                }
            }
            if (wv == null) return null;

            final WebView renderWv = wv;
            final int finalContentW = contentW;
            final boolean isPersistentFallback = usingPersistent;
            final float scale = pageW / (float) finalContentW;
            final int pageContentH = Math.max(200, Math.round(pageH / scale));
            int rawScrollH = pageContentH;
            if (hasHtml) {
                final int[] hOut = new int[]{0};
                final CountDownLatch hLatch = new CountDownLatch(1);
                AndroidUtilities.runOnUIThread(() -> {
                    try {
                        int cssH = Math.max(0, renderWv.getContentHeight());
                        float density = app.getResources().getDisplayMetrics().density;
                        hOut[0] = Math.round(cssH * Math.max(1.0f, density));
                    } catch (Throwable ignore) {
                    } finally {
                        hLatch.countDown();
                    }
                });
                try { hLatch.await(2, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return null; }
                if (hOut[0] > 0) rawScrollH = hOut[0];
            } else {
                String shStr = evalOnWebViewSync(renderWv,
                        "(function(){var sh=Math.max(document.body?document.body.scrollHeight:0,document.documentElement?document.documentElement.scrollHeight:0);"
                                + "var iw=window.innerWidth||0;"
                                + "var sc=iw>0?Math.max(0.25,Math.min(4.0," + finalContentW + "/iw)):1.0;"
                                + "return String(Math.round(sh*sc));})()", 4);
                try {
                    int parsed = Integer.parseInt(shStr.trim());
                    if (parsed > 0) rawScrollH = parsed;
                } catch (Throwable ignore) {
                }
            }
            final int clampedH = Math.max(pageContentH, Math.min(rawScrollH, pageContentH * 10));
            final int totalPages = (clampedH <= pageContentH + 24)
                    ? 1
                    : Math.max(1, Math.min(10, (int) Math.ceil(clampedH / (double) pageContentH)));
            if (!isPersistentFallback) {
                final int layoutH = totalPages * pageContentH;
                final CountDownLatch relLatch = new CountDownLatch(1);
                AndroidUtilities.runOnUIThread(() -> {
                    try {
                        renderWv.measure(
                                View.MeasureSpec.makeMeasureSpec(finalContentW, View.MeasureSpec.EXACTLY),
                                View.MeasureSpec.makeMeasureSpec(layoutH, View.MeasureSpec.EXACTLY)
                        );
                        renderWv.layout(0, 0, finalContentW, layoutH);
                    } finally {
                        relLatch.countDown();
                    }
                });
                try { relLatch.await(3, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return null; }
                try { Thread.sleep(250); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return null; }
            }

            final AtomicReference<byte[]> pdfRef = new AtomicReference<>(null);
            final CountDownLatch drawLatch = new CountDownLatch(1);
            AndroidUtilities.runOnUIThread(() -> {
                PdfDocument doc = new PdfDocument();
                int origScrollX = 0;
                int origScrollY = 0;
                try {
                    if (isPersistentFallback) {
                        origScrollX = renderWv.getScrollX();
                        origScrollY = renderWv.getScrollY();
                        renderWv.scrollTo(0, 0);
                    }
                    int drawPages = isPersistentFallback ? 1 : totalPages;
                    for (int i = 0; i < drawPages; i++) {
                        PdfDocument.PageInfo info = new PdfDocument.PageInfo.Builder(pageW, pageH, i + 1).create();
                        PdfDocument.Page page = doc.startPage(info);
                        Canvas c = page.getCanvas();
                        c.drawColor(Color.WHITE);
                        c.save();
                        c.scale(scale, scale);
                        c.translate(0, -i * pageContentH);
                        renderWv.draw(c);
                        c.restore();
                        doc.finishPage(page);
                    }
                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    doc.writeTo(baos);
                    pdfRef.set(baos.toByteArray());
                } catch (Throwable ignore) {
                } finally {
                    if (isPersistentFallback) {
                        try { renderWv.scrollTo(origScrollX, origScrollY); } catch (Throwable ignore) {}
                    }
                    try { doc.close(); } catch (Throwable ignore) {}
                    drawLatch.countDown();
                }
            });
            try {
                if (!drawLatch.await(10, TimeUnit.SECONDS)) return null;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            }
            byte[] pdfBytes = pdfRef.get();
            if (pdfBytes == null || pdfBytes.length < 500
                    || pdfBytes[0] != '%' || pdfBytes[1] != 'P' || pdfBytes[2] != 'D' || pdfBytes[3] != 'F') {
                return null;
            }
            String rel = "projects/browser/doc_" + System.currentTimeMillis() + ".pdf";
            saveBytesToWorkspaceAtomic(app, pdfBytes, rel);
            int reportPages = isPersistentFallback ? 1 : totalPages;
            return "On-Device Chromium PDF saved -> " + rel + " (" + reportPages + "p, " + AuraCacheManager.formatBytes(pdfBytes.length) + ")";
        } catch (Throwable ignore) {
            return null;
        } finally {
            if (tempWv != null) {
                final WebView toDestroy = tempWv;
                AndroidUtilities.runOnUIThread(() -> destroyTempWebViewOnMain(toDestroy));
            }
        }
    }

    private static String extractLocalSync(Context ctx, String cleanUrl, String mode, JSONArray selectors, String prompt) {
        if (Looper.myLooper() == Looper.getMainLooper()) return null;
        final Context app = ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
        if (app == null) return null;
        String m = TextUtils.isEmpty(mode) ? "markdown" : mode.trim().toLowerCase(Locale.US);
        SessionState st = getState();
        final boolean usePersistent = PERSISTENT_WEBVIEW != null && !st.pageLoading && urlsRoughlyMatch(getLivePersistentUrlSync(), cleanUrl);
        WebView tempWv = null;
        try {
            final WebView wv;
            if (usePersistent) {
                wv = PERSISTENT_WEBVIEW;
            } else {
                final AtomicReference<WebView> wvRef = new AtomicReference<>(null);
                final AtomicBoolean abandoned = new AtomicBoolean(false);
                final CountDownLatch cLatch = new CountDownLatch(1);
                AndroidUtilities.runOnUIThread(() -> {
                    try {
                        WebView created = createHeadlessWebViewOnMain(app, 1080, 1440, true, true);
                        if (abandoned.get()) {
                            destroyTempWebViewOnMain(created);
                            return;
                        }
                        wvRef.set(created);
                    } catch (Throwable ignore) {
                    } finally {
                        cLatch.countDown();
                    }
                });
                try {
                    if (!cLatch.await(5, TimeUnit.SECONDS)) {
                        abandoned.set(true);
                        return null;
                    }
                } catch (InterruptedException e) {
                    abandoned.set(true);
                    Thread.currentThread().interrupt();
                    return null;
                }
                tempWv = wvRef.get();
                if (tempWv == null) return null;
                wv = tempWv;
                java.util.concurrent.atomic.AtomicInteger httpCode = new java.util.concurrent.atomic.AtomicInteger(0);
                if (!loadInHeadlessWebViewSync(wv, cleanUrl, null, true, 14, 500, httpCode)) {
                    if (isDefiniteClientHttpError(httpCode.get())) {
                        return "ERROR: Page returned HTTP " + httpCode.get() + " (" + cleanUrl + ")";
                    }
                    return null;
                }
            }

            if ("links".equals(m)) {
                String raw = evalOnWebViewSync(wv,
                        "(function(){try{var s=[];var seen={};var as=document.querySelectorAll('a[href]');"
                                + "for(var i=0;i<as.length&&s.length<80;i++){var u=as[i].href||'';"
                                + "if(/^https?:\\/\\//i.test(u)&&!seen[u]){seen[u]=1;s.push(u);}}"
                                + "return JSON.stringify(s);}catch(e){return '[]';}})()", 6);
                JSONArray arr = new JSONArray(TextUtils.isEmpty(raw) ? "[]" : raw);
                StringBuilder sb = new StringBuilder();
                sb.append("Extracted ").append(arr.length()).append(" link(s) from ").append(cleanUrl).append(" (On-Device Chromium):\n");
                for (int i = 0; i < arr.length(); i++) {
                    if (!arr.isNull(i)) sb.append("- ").append(arr.optString(i, "")).append('\n');
                }
                return sb.toString();
            }
            if ("content".equals(m) || "html".equals(m)) {
                String html = evalOnWebViewSync(wv,
                        "(function(){return document.documentElement?document.documentElement.outerHTML.slice(0,12000):'';})()", 6);
                if (TextUtils.isEmpty(html) || html.trim().length() < 16) return null;
                return html;
            }
            if ("scrape".equals(m)) {
                JSONArray sels = selectors != null ? selectors : new JSONArray();
                String selsJs = JSONObject.quote(sels.toString());
                String raw = evalOnWebViewSync(wv,
                        "(function(){try{var list=JSON.parse(" + selsJs + ");var out={};"
                                + "for(var i=0;i<Math.min(list.length,20);i++){var sel=String(list[i]||'').trim();if(!sel)continue;"
                                + "var els=document.querySelectorAll(sel);var vals=[];"
                                + "for(var j=0;j<Math.min(els.length,30);j++){var t=(els[j].innerText||els[j].textContent||'').replace(/\\s+/g,' ').trim();if(t)vals.push(t);}"
                                + "out[sel]=vals;}return JSON.stringify(out);}catch(e){return '';}})()", 6);
                if (TextUtils.isEmpty(raw) || "{}".equals(raw.trim())) return null;
                return raw.length() > 12000 ? raw.substring(0, 12000) + "\n...[truncated]" : raw;
            }

            // Default: clean Markdown extraction via Chromium DOM walk
            String md = evalOnWebViewSync(wv,
                    "(function(){try{"
                            + "var skip={SCRIPT:1,STYLE:1,NOSCRIPT:1,SVG:1,PATH:1};"
                            + "var out=[]; var chars=0;"
                            + "function pushNl(){if(out.length>0&&out[out.length-1]!=='\\n')out.push('\\n');}"
                            + "function walk(n){"
                            + "  if(!n||chars>14000)return;"
                            + "  if(n.nodeType===3){var t=(n.nodeValue||'').replace(/\\s+/g,' ').trim();if(t){out.push(t);chars+=t.length;}return;}"
                            + "  if(n.nodeType!==1||skip[n.tagName])return;"
                            + "  var tg=n.tagName;"
                            + "  if(/^H[1-6]$/.test(tg)){var lv=parseInt(tg.charAt(1),10);var txt=(n.innerText||'').replace(/\\s+/g,' ').trim();if(txt){pushNl();out.push('#'.repeat(lv)+' '+txt);pushNl();chars+=txt.length;}return;}"
                            + "  if(tg==='LI'){var lt=(n.innerText||'').replace(/\\s+/g,' ').trim();if(lt){pushNl();out.push('- '+lt);chars+=lt.length;}return;}"
                            + "  if(tg==='PRE'||tg==='CODE'){var ct=(n.innerText||'').trim();if(ct){if(tg==='PRE'){pushNl();out.push('```\\n'+ct+'\\n```');pushNl();}else{out.push('`'+ct+'`');}chars+=ct.length;}return;}"
                            + "  if(tg==='A'&&n.href&&/^https?:\\/\\//i.test(n.href)){var at=(n.innerText||'').replace(/\\s+/g,' ').trim();if(at){out.push('['+at+']('+n.href+')');chars+=at.length;}return;}"
                            + "  if(tg==='P'||tg==='DIV'||tg==='SECTION'||tg==='ARTICLE'||tg==='BR'){pushNl();}"
                            + "  for(var i=0;i<n.childNodes.length;i++)walk(n.childNodes[i]);"
                            + "  if(tg==='P'||tg==='DIV'||tg==='SECTION'||tg==='ARTICLE')pushNl();"
                            + "}"
                            + "if(document.title){out.push('# '+document.title);pushNl();chars+=document.title.length;}"
                            + "walk(document.body);"
                            + "return out.join(' ').replace(/[ \\t]+\\n/g,'\\n').replace(/\\n[ \\t]+/g,'\\n').replace(/\\n{3,}/g,'\\n\\n').trim().slice(0,12000);"
                            + "}catch(e){return '';}})()", 6);
            if (TextUtils.isEmpty(md) || md.trim().length() < 16) return null;
            if ("json".equals(m)) {
                if (TextUtils.isEmpty(prompt)) return null;
                try {
                    List<AuraAiKeyRouter.ChatMsg> msgs = new ArrayList<>();
                    msgs.add(new AuraAiKeyRouter.ChatMsg("system", "Extract structured data as valid JSON only. No markdown fences."));
                    msgs.add(new AuraAiKeyRouter.ChatMsg("user", "Task: " + prompt + "\n\nPage content:\n" + md));
                    AuraAiKeyRouter.CompletionResult cr = AuraAiKeyRouter.complete(app, msgs, AuraAiKeyRouter.TIER_FAST, false, null, null);
                    if (cr != null && cr.ok && !TextUtils.isEmpty(cr.text)) {
                        String j = AuraAiAgent.stripThinkTags(cr.text);
                        j = j.replaceFirst("^```[a-zA-Z0-9_-]*\\s*", "").replaceFirst("\\s*```$", "").trim();
                        if (!TextUtils.isEmpty(j)) {
                            return j.length() > 12000 ? j.substring(0, 12000) + "\n...[truncated]" : j;
                        }
                    }
                } catch (Throwable ignore) {
                }
                return null;
            }
            return md;
        } catch (Throwable ignore) {
            return null;
        } finally {
            if (tempWv != null) {
                final WebView toDestroy = tempWv;
                AndroidUtilities.runOnUIThread(() -> destroyTempWebViewOnMain(toDestroy));
            }
        }
    }

    public static String extractLocalMarkdownSync(Context ctx, String url) {
        if (TextUtils.isEmpty(url)) return "";
        String cleanUrl = normalizeUrl(url);
        if (!isSafePublicUrlResolved(cleanUrl)) return "";
        try {
            AuraComputeNodeManager.NodeInfo node = AuraComputeNodeManager.findOnlineBrowserNodeSync(ctx, true);
            if (node != null) {
                JSONObject params = new JSONObject();
                params.put("url", cleanUrl);
                params.put("mode", "markdown");
                JSONObject res = AuraComputeNodeManager.runBrowserTaskOnNodeSync(ctx, node, "extract", params, null);
                if (res != null && res.optBoolean("ok", false)) {
                    String md = optJsonStr(res, "markdown", "").trim();
                    if (md.length() >= 16) {
                        if (md.length() > 10_000) md = md.substring(0, 10_000) + "\n... [truncated]";
                        return "[Compute Node Chromium: " + node.name + "]\n" + md;
                    }
                }
            }
        } catch (Throwable ignore) {
        }
        String local = extractLocalSync(ctx, cleanUrl, "markdown", null, null);
        if (!TextUtils.isEmpty(local) && !local.startsWith("ERROR:")) {
            if (local.length() > 10_000) local = local.substring(0, 10_000) + "\n... [truncated]";
            return "[On-Device Chromium]\n" + local;
        }
        return "";
    }

    private static String normalizeHeadlessEngine(String engine) {
        String e = engine != null ? engine.trim().toLowerCase(Locale.US) : "auto";
        if ("node".equals(e) || "compute".equals(e) || "vps".equals(e)) return "node";
        if ("local".equals(e) || "chromium".equals(e) || "webview".equals(e) || "builtin".equals(e)) return "local";
        if ("cloudflare".equals(e) || "cf".equals(e)) return "cloudflare";
        return "auto";
    }

    // ---- Zero-Key Cloudflare Cloud Browser Fallback (auragram-hub) ----

    private static JSONObject callHubBrowser(Context ctx, String subEndpoint, JSONObject payload, int timeoutMs) throws Exception {
        String hubBase = AuraAiKeyRouter.getHubGatewayUrl(ctx);
        String token = AuraAiKeyRouter.getOrCreateAiGatewayToken(ctx);
        URL u = new URL(hubBase + "/browser/" + subEndpoint);
        HttpURLConnection conn = (HttpURLConnection) u.openConnection();
        try {
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(timeoutMs);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("Authorization", "Bearer " + token);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("User-Agent", "AuraGram/45.7");
            byte[] body = payload.toString().getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(body);
            }
            int code = conn.getResponseCode();
            InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
            String respText = readStream(is, 7_500_000);
            JSONObject obj = new JSONObject(TextUtils.isEmpty(respText) ? "{}" : respText);
            if (code < 200 || code >= 300 || !obj.optBoolean("ok", false)) {
                throw new Exception(optJsonStr(obj, "error", "Cloud Browser HTTP " + code));
            }
            return obj;
        } finally {
            try { conn.disconnect(); } catch (Throwable ignore) {}
        }
    }

    public static String cloudScreenshot(Context ctx, String url, boolean fullPage, int width, int height) {
        return cloudScreenshot(ctx, url, fullPage, width, height, "auto");
    }

    public static String cloudScreenshot(Context ctx, String url, boolean fullPage, int width, int height, String engine) {
        if (TextUtils.isEmpty(url)) {
            SessionState curSt = getState();
            if (!TextUtils.isEmpty(curSt.remoteBaseUrl) && !TextUtils.isEmpty(curSt.remoteToken)) {
                try {
                    JSONObject req = new JSONObject();
                    req.put("action", "screenshot");
                    JSONObject nr = callRemoteNodeActionSync(curSt.remoteBaseUrl, curSt.remoteToken, req, 20000);
                    String b64 = optJsonStr(nr, "base64", "");
                    if (!TextUtils.isEmpty(b64)) {
                        byte[] png = Base64.decode(b64, Base64.DEFAULT);
                        String rel = "projects/browser/cloud_shot_" + System.currentTimeMillis() + ".png";
                        saveBytesToWorkspaceAtomic(ctx, png, rel);
                        synchronized (STATE_LOCK) {
                            STATE.latestThumbRelPath = rel;
                            STATE.lastUpdatedMs = System.currentTimeMillis();
                        }
                        notifyListeners();
                        return "Captured Cloud Chrome screenshot -> " + rel + " (" + AuraCacheManager.formatBytes(png.length) + ")";
                    }
                } catch (Throwable ignore) {
                }
            }
            String localShot = captureActiveWebViewScreenshotSync(ctx);
            if (!TextUtils.isEmpty(localShot)) return "Captured active browser screenshot -> " + localShot;
            return "ERROR: url is required when no active browser session is open.";
        }
        String cleanUrl = normalizeUrl(url);
        if (!isSafePublicUrlResolved(cleanUrl)) return "ERROR: URL blocked or invalid.";
        String eng = normalizeHeadlessEngine(engine);

        // Tier 1: Connected Compute Node (Playwright / headless desktop Chromium)
        if ("auto".equals(eng) || "node".equals(eng)) {
            AuraComputeNodeManager.NodeInfo node = AuraComputeNodeManager.findOnlineBrowserNodeSync(ctx);
            if (node != null) {
                setAiWorking("Capturing screenshot on " + node.name + "...", null);
                try {
                    String rel = "projects/browser/node_shot_" + System.currentTimeMillis() + ".png";
                    JSONObject params = new JSONObject();
                    params.put("url", cleanUrl);
                    params.put("fullPage", fullPage);
                    if (width > 0) params.put("width", width);
                    if (height > 0) params.put("height", height);
                    JSONObject nr = AuraComputeNodeManager.runBrowserTaskOnNodeSync(ctx, node, "screenshot", params, rel);
                    if (nr != null && nr.optBoolean("ok", false)) {
                        File saved = AuraAiWorkspace.resolveSafe(ctx, rel);
                        long sz = (saved != null && saved.exists()) ? saved.length() : 0L;
                        synchronized (STATE_LOCK) {
                            if (PERSISTENT_WEBVIEW == null) {
                                STATE.active = true;
                                STATE.currentUrl = cleanUrl;
                                STATE.statusText = "Screenshot ready";
                            } else if (!STATE.waitingForHuman) {
                                STATE.statusText = formatIdleStatusLocked(STATE.pageTitle, STATE.currentUrl);
                            }
                            STATE.latestThumbRelPath = rel;
                            STATE.aiDriving = false;
                            STATE.lastUpdatedMs = System.currentTimeMillis();
                        }
                        notifyListeners();
                        return "Compute Node Chromium PNG screenshot saved (" + node.name + ") -> " + rel
                                + " (" + nr.optInt("width", 1280) + "x" + nr.optInt("height", 800)
                                + ", " + AuraCacheManager.formatBytes(sz) + ")";
                    }
                } catch (Throwable ignore) {
                }
            }
            if ("node".equals(eng)) {
                setAiIdle("Screenshot error");
                return "ERROR: No online Compute Node with Chromium/Playwright connected.";
            }
        }

        // Tier 2: On-Device Real Chromium (unlimited $0, zero rate limit)
        if ("auto".equals(eng) || "local".equals(eng)) {
            setAiWorking("Capturing screenshot (Chromium)...", null);
            String localRes = captureLocalUrlScreenshotSync(ctx, cleanUrl, fullPage, width, height);
            if (!TextUtils.isEmpty(localRes)) {
                if (localRes.startsWith("ERROR:")) setAiIdle("Page HTTP error");
                return localRes;
            }
            if ("local".equals(eng)) {
                setAiIdle("Screenshot error");
                return "ERROR: On-device Chromium could not render screenshot for " + cleanUrl;
            }
        }

        // Tier 3: Cloudflare Browser Rendering zero-key backup
        setAiWorking("Capturing cloud screenshot...", null);
        try {
            JSONObject payload = new JSONObject();
            payload.put("url", cleanUrl);
            payload.put("fullPage", fullPage);
            if (width > 0) payload.put("width", width);
            if (height > 0) payload.put("height", height);
            JSONObject res = callHubBrowser(ctx, "screenshot", payload, 28000);
            String b64 = optJsonStr(res, "base64", "");
            if (TextUtils.isEmpty(b64)) {
                setAiIdle("Screenshot error");
                return "ERROR: Empty screenshot returned.";
            }
            byte[] png = Base64.decode(b64, Base64.DEFAULT);
            String rel = "projects/browser/cf_shot_" + System.currentTimeMillis() + ".png";
            saveBytesToWorkspaceAtomic(ctx, png, rel);
            synchronized (STATE_LOCK) {
                if (PERSISTENT_WEBVIEW == null) {
                    STATE.active = true;
                    STATE.currentUrl = cleanUrl;
                    STATE.statusText = "Screenshot ready";
                } else if (!STATE.waitingForHuman) {
                    STATE.statusText = formatIdleStatusLocked(STATE.pageTitle, STATE.currentUrl);
                }
                STATE.latestThumbRelPath = rel;
                STATE.aiDriving = false;
                STATE.lastUpdatedMs = System.currentTimeMillis();
            }
            notifyListeners();
            return "Cloudflare Cloud Browser PNG screenshot saved -> " + rel
                    + " (" + res.optInt("width", 1280) + "x" + res.optInt("height", 800)
                    + ", " + AuraCacheManager.formatBytes(png.length) + ")";
        } catch (Throwable t) {
            setAiIdle("Screenshot error");
            return "ERROR: " + AuraUiHelper.friendlyNetworkError(t, "Cloud screenshot failed");
        }
    }

    public static String cloudPdf(Context ctx, String url, String html, boolean landscape) {
        return cloudPdf(ctx, url, html, landscape, "auto");
    }

    public static String cloudPdf(Context ctx, String url, String html, boolean landscape, String engine) {
        String eng = normalizeHeadlessEngine(engine);
        boolean hasHtml = !TextUtils.isEmpty(html);
        String cleanUrl = "";
        if (!hasHtml) {
            if (TextUtils.isEmpty(url)) {
                SessionState st = getState();
                if (PERSISTENT_WEBVIEW != null && !TextUtils.isEmpty(st.currentUrl) && !"about:blank".equalsIgnoreCase(st.currentUrl)) {
                    String activePdf = renderLocalPdfSync(ctx, "", null, landscape);
                    if (!TextUtils.isEmpty(activePdf)) {
                        setAiIdle("PDF saved");
                        return activePdf;
                    }
                    return "ERROR: Could not export active browser page to PDF.";
                }
                return "ERROR: Valid public url or html is required.";
            }
            cleanUrl = normalizeUrl(url);
            if (!isSafePublicUrlResolved(cleanUrl)) return "ERROR: Valid public url or html is required.";
        }

        // Tier 1: Connected Compute Node (Playwright / headless desktop Chromium)
        if ("auto".equals(eng) || "node".equals(eng)) {
            AuraComputeNodeManager.NodeInfo node = AuraComputeNodeManager.findOnlineBrowserNodeSync(ctx);
            if (node != null) {
                setAiWorking("Rendering PDF on " + node.name + "...", null);
                try {
                    String rel = "projects/browser/node_doc_" + System.currentTimeMillis() + ".pdf";
                    JSONObject params = new JSONObject();
                    params.put("landscape", landscape);
                    if (hasHtml) params.put("html", html);
                    else params.put("url", cleanUrl);
                    JSONObject nr = AuraComputeNodeManager.runBrowserTaskOnNodeSync(ctx, node, "pdf", params, rel);
                    if (nr != null && nr.optBoolean("ok", false)) {
                        File saved = AuraAiWorkspace.resolveSafe(ctx, rel);
                        long sz = (saved != null && saved.exists()) ? saved.length() : 0L;
                        setAiIdle("PDF saved");
                        return "Compute Node Chromium PDF saved (" + node.name + ") -> " + rel
                                + " (" + AuraCacheManager.formatBytes(sz) + ")";
                    }
                } catch (Throwable ignore) {
                }
            }
            if ("node".equals(eng)) {
                setAiIdle("PDF error");
                return "ERROR: No online Compute Node with Chromium/Playwright connected.";
            }
        }

        // Tier 2: On-Device Real Chromium PdfDocument (unlimited $0, zero rate limit)
        if ("auto".equals(eng) || "local".equals(eng)) {
            setAiWorking(hasHtml ? "Rendering HTML to PDF..." : "Rendering page to PDF...", null);
            String localRes = renderLocalPdfSync(ctx, cleanUrl, hasHtml ? html : null, landscape);
            if (!TextUtils.isEmpty(localRes)) {
                setAiIdle(localRes.startsWith("ERROR:") ? "Page HTTP error" : "PDF saved");
                return localRes;
            }
            if ("local".equals(eng)) {
                setAiIdle("PDF error");
                return "ERROR: On-device Chromium could not render PDF.";
            }
        }

        // Tier 3: Cloudflare Browser Rendering zero-key backup
        try {
            JSONObject payload = new JSONObject();
            payload.put("landscape", landscape);
            if (hasHtml) {
                payload.put("html", html);
                setAiWorking("Rendering HTML to PDF...", null);
            } else {
                payload.put("url", cleanUrl);
                setAiWorking("Rendering page to PDF...", null);
            }
            JSONObject res = callHubBrowser(ctx, "pdf", payload, 30000);
            String b64 = optJsonStr(res, "base64", "");
            if (TextUtils.isEmpty(b64)) {
                setAiIdle("PDF error");
                return "ERROR: Empty PDF returned.";
            }
            byte[] pdfBytes = Base64.decode(b64, Base64.DEFAULT);
            String rel = "projects/browser/doc_" + System.currentTimeMillis() + ".pdf";
            saveBytesToWorkspaceAtomic(ctx, pdfBytes, rel);
            setAiIdle("PDF saved");
            return "Cloudflare Cloud Browser PDF saved -> " + rel + " (" + AuraCacheManager.formatBytes(pdfBytes.length) + ")";
        } catch (Throwable t) {
            setAiIdle("PDF error");
            return "ERROR: " + AuraUiHelper.friendlyNetworkError(t, "Cloud PDF failed");
        }
    }

    public static String cloudExtract(Context ctx, String url, String mode, JSONArray selectors, String prompt) {
        return cloudExtract(ctx, url, mode, selectors, prompt, "auto");
    }

    public static String cloudExtract(Context ctx, String url, String mode, JSONArray selectors, String prompt, String engine) {
        String cleanUrl = normalizeUrl(url);
        if (!isSafePublicUrlResolved(cleanUrl)) return "ERROR: Invalid or blocked URL.";
        String m = TextUtils.isEmpty(mode) ? "markdown" : mode.trim().toLowerCase(Locale.US);
        String eng = normalizeHeadlessEngine(engine);

        // Tier 1: Connected Compute Node (Playwright / headless desktop Chromium)
        if (("auto".equals(eng) || "node".equals(eng)) && !"json".equals(m)) {
            AuraComputeNodeManager.NodeInfo node = AuraComputeNodeManager.findOnlineBrowserNodeSync(ctx, true);
            if (node != null) {
                setAiWorking("Extracting on " + node.name + " (" + m + ")...", null);
                try {
                    JSONObject params = new JSONObject();
                    params.put("url", cleanUrl);
                    params.put("mode", m);
                    if (selectors != null && selectors.length() > 0) params.put("selectors", selectors);
                    JSONObject nr = AuraComputeNodeManager.runBrowserTaskOnNodeSync(ctx, node, "extract", params, null);
                    if (nr != null && nr.optBoolean("ok", false)) {
                        setAiIdle("Extraction complete");
                        if ("content".equals(m) || "html".equals(m)) {
                            String h = optJsonStr(nr, "html", "");
                            if (h.length() >= 16) return h.length() > 12000 ? h.substring(0, 12000) + "\n...[truncated]" : h;
                        } else if ("links".equals(m)) {
                            JSONArray arr = nr.optJSONArray("links");
                            if (arr != null) {
                                StringBuilder sb = new StringBuilder();
                                sb.append("Extracted ").append(arr.length()).append(" link(s) from ").append(cleanUrl).append(" (Compute Node ").append(node.name).append("):\n");
                                for (int i = 0; i < Math.min(arr.length(), 80); i++) {
                                    if (!arr.isNull(i)) sb.append("- ").append(arr.optString(i, "")).append('\n');
                                }
                                return sb.toString();
                            }
                        } else if ("scrape".equals(m)) {
                            Object ro = nr.opt("result");
                            if (ro != null) {
                                String txt = ro.toString();
                                return txt.length() > 12000 ? txt.substring(0, 12000) + "\n...[truncated]" : txt;
                            }
                        } else {
                            String md = optJsonStr(nr, "markdown", "");
                            if (md.length() >= 16) return md;
                        }
                    }
                } catch (Throwable ignore) {
                }
            }
            if ("node".equals(eng)) {
                setAiIdle("Extract error");
                return "ERROR: No online Compute Node with Chromium/Playwright connected.";
            }
        } else if ("node".equals(eng)) {
            return "ERROR: Compute Node extract supports markdown, content, links, and scrape modes.";
        }

        // Tier 2: On-Device Real Chromium (unlimited $0, zero rate limit)
        if ("auto".equals(eng) || "local".equals(eng)) {
            setAiWorking("Extracting (" + m + ", Chromium)...", null);
            String localRes = extractLocalSync(ctx, cleanUrl, m, selectors, prompt);
            if (!TextUtils.isEmpty(localRes)) {
                setAiIdle(localRes.startsWith("ERROR:") ? "Page HTTP error" : "Extraction complete");
                return localRes;
            }
            if ("local".equals(eng)) {
                setAiIdle("Extract error");
                return "ERROR: On-device Chromium could not extract (" + m + ") from " + cleanUrl;
            }
        }

        // Tier 3: Cloudflare Browser Rendering zero-key backup
        setAiWorking("Extracting (" + m + ")...", null);
        try {
            JSONObject payload = new JSONObject();
            payload.put("url", cleanUrl);
            String sub;
            if ("links".equals(m)) sub = "links";
            else if ("scrape".equals(m)) {
                sub = "scrape";
                if (selectors != null && selectors.length() > 0) payload.put("selectors", selectors);
            } else if ("json".equals(m)) {
                sub = "json";
                if (!TextUtils.isEmpty(prompt)) payload.put("prompt", prompt);
            } else if ("content".equals(m) || "html".equals(m)) sub = "content";
            else sub = "render";

            JSONObject res = callHubBrowser(ctx, sub, payload, 28000);
            setAiIdle("Extraction complete");
            if ("render".equals(sub)) return optJsonStr(res, "markdown", "");
            if ("content".equals(sub)) {
                String h = optJsonStr(res, "html", "");
                return h.length() > 12000 ? h.substring(0, 12000) + "\n...[truncated]" : h;
            }
            if ("links".equals(sub)) {
                JSONArray arr = res.optJSONArray("links");
                StringBuilder sb = new StringBuilder();
                int n = arr != null ? arr.length() : 0;
                sb.append("Extracted ").append(n).append(" link(s) from ").append(cleanUrl).append(":\n");
                for (int i = 0; i < Math.min(n, 80); i++) {
                    if (!arr.isNull(i)) sb.append("- ").append(arr.optString(i, "")).append('\n');
                }
                return sb.toString();
            }
            Object resultObj = res.opt("result");
            String txt = resultObj != null ? resultObj.toString() : res.toString();
            return txt.length() > 12000 ? txt.substring(0, 12000) + "\n...[truncated]" : txt;
        } catch (Throwable t) {
            setAiIdle("Extract error");
            return "ERROR: " + AuraUiHelper.friendlyNetworkError(t, "Cloud Browser extract failed");
        }
    }

    // ---- Live Cloud Chrome Providers (Kernel / Steel.dev / Hyperbrowser) ----

    public static String startRemoteSession(Context ctx, String providerHint) {
        int engine = resolveEffectiveEngine(ctx, providerHint);
        if (engine == ENGINE_CLOUD_NODE) {
            return startCloudNodeLiveSession(ctx, providerHint);
        }
        if (engine == ENGINE_BUILTIN) {
            return "Built-In Agent Browser is active (unlimited $0 on-device WebView with Desktop Mode). Connect Google Colab, Cloud Shell, Kaggle, or a VPS in VPS & Cloud Nodes -> 1-Line Connect for free Cloud Chrome, or add a Kernel/Steel.dev/Hyperbrowser API key.";
        }
        String apiKey = getProviderKey(ctx, engine);
        String selfSteel = getSelfHostedSteelUrl(ctx);
        if (engine != ENGINE_STEEL && TextUtils.isEmpty(apiKey)) {
            return "ERROR: No API key configured for " + ENGINE_NAMES[engine] + ".";
        }
        if (engine == ENGINE_STEEL && TextUtils.isEmpty(apiKey) && TextUtils.isEmpty(selfSteel)) {
            return "ERROR: No Steel.dev API key or self-hosted Steel URL configured.";
        }
        // Close any previously running remote session before allocating a new one
        if (!TextUtils.isEmpty(STATE.remoteSessionId)) {
            stopRemoteSession(ctx);
        }
        try {
            String endpoint, authHeader, authValue, provLabel;
            JSONObject body = new JSONObject();
            if (engine == ENGINE_STEEL) {
                provLabel = TextUtils.isEmpty(selfSteel) ? "Steel.dev" : "Self-Hosted Steel";
                endpoint = TextUtils.isEmpty(selfSteel) ? "https://api.steel.dev/v1/sessions" : (selfSteel + "/v1/sessions");
                authHeader = "Steel-Api-Key";
                authValue = apiKey;
                body.put("useProxy", false);
                body.put("solveCaptcha", false);
            } else if (engine == ENGINE_KERNEL) {
                provLabel = "Kernel";
                endpoint = "https://api.onkernel.com/browsers";
                authHeader = "Authorization";
                authValue = "Bearer " + apiKey;
                body.put("headless", false);
                body.put("stealth", true);
            } else {
                provLabel = "Hyperbrowser";
                endpoint = "https://api.hyperbrowser.ai/api/session";
                authHeader = "x-api-key";
                authValue = apiKey;
                body.put("useStealth", true);
            }

            if (AuraMcpClient.isBlockedSelfMcpUrl(endpoint)) {
                return "ERROR: Internal AuraGram port 8765 URLs cannot be used as a Cloud Chrome endpoint.";
            }
            setAiWorking("Starting " + provLabel + " Chrome...", null);
            HttpURLConnection conn = (HttpURLConnection) new URL(endpoint).openConnection();
            int code;
            String resp;
            try {
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(20000);
                conn.setRequestMethod("POST");
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json");
                conn.setRequestProperty("User-Agent", "AuraGram/45.7");
                if (!TextUtils.isEmpty(authValue)) conn.setRequestProperty(authHeader, authValue);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(body.toString().getBytes(StandardCharsets.UTF_8));
                }
                code = conn.getResponseCode();
                resp = readStream((code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream(), 256_000);
            } finally {
                try { conn.disconnect(); } catch (Throwable ignore) {}
            }
            if (code < 200 || code >= 300) {
                setAiIdle("Cloud session error");
                return "ERROR: " + provLabel + " start failed (HTTP " + code + "): " + (resp.length() > 200 ? resp.substring(0, 200) : resp);
            }
            JSONObject obj = new JSONObject(resp);
            String sid = firstNonNullJson(obj, "id", "session_id", "sessionId");
            String liveUrl = firstNonNullJson(obj, "debugUrl", "liveUrl", "browser_live_view_url", "sessionViewerUrl");
            String cdpUrl = firstNonNullJson(obj, "websocketUrl", "wsEndpoint", "cdp_ws_url");

            synchronized (STATE_LOCK) {
                STATE.active = true;
                STATE.aiDriving = false;
                STATE.remoteProvider = provLabel;
                STATE.remoteSessionId = sid;
                STATE.remoteLiveUrl = liveUrl;
                STATE.remoteCdpUrl = cdpUrl;
                STATE.statusText = provLabel + " Chrome Live";
                STATE.lastUpdatedMs = System.currentTimeMillis();
            }
            notifyListeners();
            return "CLOUD_CHROME_STARTED\nprovider: " + provLabel + "\nsessionId: " + sid
                    + "\nliveViewUrl: " + (TextUtils.isEmpty(liveUrl) ? "(none)" : liveUrl);
        } catch (Throwable t) {
            setAiIdle("Cloud session error");
            return "ERROR: " + AuraUiHelper.friendlyNetworkError(t, "Cloud Chrome start failed");
        }
    }

    private static String firstNonNullJson(JSONObject obj, String... keys) {
        if (obj == null || keys == null) return "";
        for (String k : keys) {
            if (!obj.isNull(k)) {
                String v = obj.optString(k, "").trim();
                if (!TextUtils.isEmpty(v) && !"null".equalsIgnoreCase(v)) return v;
            }
        }
        return "";
    }

    public static String stopRemoteSession(Context ctx) {
        final String prov, sid, baseUrl, token;
        synchronized (STATE_LOCK) {
            prov = STATE.remoteProvider;
            sid = STATE.remoteSessionId;
            baseUrl = STATE.remoteBaseUrl;
            token = STATE.remoteToken;
            STATE.remoteProvider = "";
            STATE.remoteSessionId = "";
            STATE.remoteLiveUrl = "";
            STATE.remoteCdpUrl = "";
            STATE.remoteBaseUrl = "";
            STATE.remoteToken = "";
            STATE.statusText = formatIdleStatusLocked(STATE.pageTitle, STATE.currentUrl);
            STATE.lastUpdatedMs = System.currentTimeMillis();
        }
        notifyListeners();
        if (TextUtils.isEmpty(sid)) return "No active remote Cloud Chrome session.";
        final Context appCtx = ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            Thread stopThread = new Thread(() -> releaseRemoteSessionHttp(appCtx, prov, sid, baseUrl, token), "AuraCbStopRemote");
            stopThread.setDaemon(true);
            stopThread.start();
            return "Releasing " + prov + " session " + sid + "...";
        }
        return releaseRemoteSessionHttp(appCtx, prov, sid, baseUrl, token);
    }

    private static String startCloudNodeLiveSession(Context ctx, String providerHint) {
        if (ctx == null || Looper.myLooper() == Looper.getMainLooper()) {
            return "ERROR: Start Cloud Node Chrome from a background thread.";
        }
        String hint = providerHint != null ? providerHint.trim() : "";
        if (hint.toLowerCase(Locale.US).startsWith("node:")) {
            hint = hint.substring(5).trim();
        }
        if (!TextUtils.isEmpty(getState().remoteSessionId)) {
            stopRemoteSession(ctx);
        }
        AuraComputeNodeManager.NodeInfo node = AuraComputeNodeManager.findOnlineLiveBrowserNodeSync(ctx, hint);
        if (node == null) {
            AuraComputeNodeManager.NodeInfo candidate = AuraComputeNodeManager.findAnyOnlineNodeSync(ctx, hint);
            if (candidate == null) {
                return "ERROR: No Cloud Compute Node is online. Open VPS & Cloud Nodes -> 1-Line Connect to link Google Colab, Cloud Shell, Kaggle, Codespaces, or a VPS in 5 seconds.";
            }
            setAiWorking("Starting Cloud Chrome on " + candidate.name + "...", null);
            String stRes = AuraComputeNodeManager.startLiveBrowserOnNodeSync(ctx, candidate.nodeId);
            if (stRes.startsWith("ERROR:")) {
                setAiIdle("Cloud Chrome start error");
                return stRes;
            }
            node = AuraComputeNodeManager.findOnlineLiveBrowserNodeSync(ctx, candidate.nodeId);
            if (node == null) {
                try {
                    JSONObject obj = new JSONObject(stRes);
                    String u = optJsonStr(obj, "liveBrowserUrl", "");
                    String t = optJsonStr(obj, "liveBrowserToken", "");
                    if (!TextUtils.isEmpty(u)) {
                        candidate.liveBrowserUrl = u;
                        candidate.liveBrowserToken = t;
                        node = candidate;
                    }
                } catch (Throwable ignore) {
                }
            }
        }
        if (node == null || TextUtils.isEmpty(node.liveBrowserUrl)) {
            setAiIdle("Cloud Chrome error");
            return "ERROR: Cloud Chrome started but did not report an HTTPS Live View URL.";
        }
        String baseUrl = node.liveBrowserUrl.replaceAll("/+$", "");
        String token = node.liveBrowserToken;
        if (!isSafePublicUrlResolved(baseUrl) || AuraMcpClient.isBlockedSelfMcpUrl(baseUrl)) {
            setAiIdle("Blocked URL");
            return "ERROR: Unsafe Cloud Chrome URL rejected.";
        }
        for (int attempt = 0; attempt < 2; attempt++) {
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(baseUrl + "/v1/sessions").openConnection();
                conn.setInstanceFollowRedirects(false);
                conn.setRequestMethod("POST");
                conn.setDoOutput(true);
                conn.setConnectTimeout(12000);
                conn.setReadTimeout(20000);
                conn.setRequestProperty("Content-Type", "application/json");
                conn.setRequestProperty("User-Agent", "AuraGram/45.7");
                if (!TextUtils.isEmpty(token)) conn.setRequestProperty("Authorization", "Bearer " + token);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write("{}".getBytes(StandardCharsets.UTF_8));
                }
                int code = conn.getResponseCode();
                String resp = readStream((code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream(), 64_000);
                if (code >= 200 && code < 300) {
                    JSONObject obj = new JSONObject(resp);
                    String sid = firstNonNullJson(obj, "id", "session_id");
                    String liveUrl = firstNonNullJson(obj, "sessionViewerUrl", "debugUrl");
                    String provLabel = node.name + " (" + node.shortKindLabel() + ")";
                    synchronized (STATE_LOCK) {
                        STATE.active = true;
                        STATE.aiDriving = false;
                        STATE.remoteProvider = provLabel;
                        STATE.remoteSessionId = sid;
                        STATE.remoteLiveUrl = liveUrl;
                        STATE.remoteCdpUrl = "";
                        STATE.remoteBaseUrl = baseUrl;
                        STATE.remoteToken = token;
                        STATE.statusText = provLabel + " Chrome Live";
                        STATE.lastUpdatedMs = System.currentTimeMillis();
                    }
                    notifyListeners();
                    return "CLOUD_CHROME_STARTED\nprovider: " + provLabel + "\nsessionId: " + sid + "\nliveViewUrl: " + liveUrl;
                }
                if (attempt == 0 && code == 530) {
                    setAiWorking("Waiting for Cloud Chrome tunnel DNS...", null);
                    try { Thread.sleep(2000L); } catch (InterruptedException ignore) {}
                    continue;
                }
                if (attempt == 0 && (code == 502 || code == 503 || code == 404)) {
                    setAiWorking("Restarting dead Cloud Chrome tunnel...", null);
                    AuraComputeNodeManager.stopLiveBrowserOnNodeSync(ctx, node.nodeId);
                    String restartRes = AuraComputeNodeManager.startLiveBrowserOnNodeSync(ctx, node.nodeId);
                    if (!restartRes.startsWith("ERROR:")) {
                        AuraComputeNodeManager.NodeInfo refreshed = AuraComputeNodeManager.findOnlineLiveBrowserNodeSync(ctx, node.nodeId);
                        if (refreshed != null && !TextUtils.isEmpty(refreshed.liveBrowserUrl)) {
                            node = refreshed;
                            baseUrl = node.liveBrowserUrl.replaceAll("/+$", "");
                            token = node.liveBrowserToken;
                            if (isSafePublicUrlResolved(baseUrl) && !AuraMcpClient.isBlockedSelfMcpUrl(baseUrl)) continue;
                        }
                    }
                }
                setAiIdle("Cloud session error");
                return "ERROR: Cloud Node Chrome HTTP " + code + ": " + resp.substring(0, Math.min(180, resp.length()));
            } catch (Throwable t) {
                if (attempt == 0 && t instanceof java.net.UnknownHostException) {
                    setAiWorking("Waiting for Cloud Chrome tunnel DNS...", null);
                    try { Thread.sleep(2000L); } catch (InterruptedException ignore) {}
                    continue;
                }
                if (attempt == 0) {
                    setAiWorking("Recovering Cloud Chrome tunnel...", null);
                    AuraComputeNodeManager.stopLiveBrowserOnNodeSync(ctx, node.nodeId);
                    String restartRes = AuraComputeNodeManager.startLiveBrowserOnNodeSync(ctx, node.nodeId);
                    if (!restartRes.startsWith("ERROR:")) {
                        AuraComputeNodeManager.NodeInfo refreshed = AuraComputeNodeManager.findOnlineLiveBrowserNodeSync(ctx, node.nodeId);
                        if (refreshed != null && !TextUtils.isEmpty(refreshed.liveBrowserUrl)) {
                            node = refreshed;
                            baseUrl = node.liveBrowserUrl.replaceAll("/+$", "");
                            token = node.liveBrowserToken;
                            if (isSafePublicUrlResolved(baseUrl) && !AuraMcpClient.isBlockedSelfMcpUrl(baseUrl)) continue;
                        }
                    }
                }
                setAiIdle("Cloud session error");
                return "ERROR: " + AuraUiHelper.friendlyNetworkError(t, "Could not connect to Cloud Node Chrome");
            } finally {
                if (conn != null) try { conn.disconnect(); } catch (Throwable ignore) {}
            }
        }
        setAiIdle("Cloud session error");
        return "ERROR: Could not connect to Cloud Node Chrome.";
    }

    public static JSONObject fetchRemotePageMetaSync() {
        SessionState st = getState();
        if (TextUtils.isEmpty(st.remoteBaseUrl) || TextUtils.isEmpty(st.remoteToken)) return null;
        try {
            JSONObject req = new JSONObject();
            req.put("action", "meta");
            JSONObject res = callRemoteNodeActionSync(st.remoteBaseUrl, st.remoteToken, req, 8000);
            String rUrl = optJsonStr(res, "url", "");
            String rTitle = optJsonStr(res, "title", "");
            if (!TextUtils.isEmpty(rUrl) || !TextUtils.isEmpty(rTitle)) {
                updatePageMeta(rUrl, rTitle);
            }
            return res;
        } catch (Throwable ignore) {
            return null;
        }
    }

    private static JSONObject callRemoteNodeActionSync(String baseUrl, String token, JSONObject body, int timeoutMs) throws Exception {
        String clean = baseUrl != null ? baseUrl.trim().replaceAll("/+$", "") : "";
        if (!isSafePublicUrlResolved(clean) || AuraMcpClient.isBlockedSelfMcpUrl(clean)) {
            throw new Exception("Blocked unsafe Cloud Chrome endpoint.");
        }
        HttpURLConnection conn = (HttpURLConnection) new URL(clean + "/v1/action").openConnection();
        try {
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(Math.max(5000, timeoutMs));
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("User-Agent", "AuraGram/45.7");
            if (!TextUtils.isEmpty(token)) conn.setRequestProperty("Authorization", "Bearer " + token);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = conn.getResponseCode();
            String resp = readStream((code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream(), 256_000);
            if (code < 200 || code >= 300) {
                throw new Exception("Cloud Node Chrome HTTP " + code);
            }
            return TextUtils.isEmpty(resp) ? new JSONObject() : new JSONObject(resp);
        } finally {
            try { conn.disconnect(); } catch (Throwable ignore) {}
        }
    }

    public static String navigateRemoteLiveChromeSync(Context ctx, String url) {
        SessionState st = getState();
        if (TextUtils.isEmpty(st.remoteBaseUrl) || TextUtils.isEmpty(st.remoteToken)) return "";
        try {
            JSONObject req = new JSONObject();
            req.put("action", "navigate");
            req.put("url", url);
            JSONObject res = callRemoteNodeActionSync(st.remoteBaseUrl, st.remoteToken, req, 20000);
            String rUrl = optJsonStr(res, "url", "");
            String rTitle = optJsonStr(res, "title", "");
            if (!TextUtils.isEmpty(rUrl) || !TextUtils.isEmpty(rTitle)) {
                updatePageMeta(rUrl, rTitle);
            }
            return optJsonStr(res, "result", "Navigated -> " + url);
        } catch (Throwable t) {
            return "ERROR: " + AuraUiHelper.friendlyNetworkError(t, "Cloud Chrome navigate failed");
        }
    }

    public static String installCloudChromeOnVpsSync(Context ctx, String profileId) {
        if (ctx == null || TextUtils.isEmpty(profileId)) return "ERROR: Select a VPS first.";
        String liveScriptUrl = AuraAiKeyRouter.getHubGatewayUrl(ctx) + "/nodes/live-browser";
        String cmd = "set -e; mkdir -p ~/.auragram_bin; "
                + "if command -v docker >/dev/null 2>&1 && docker info >/dev/null 2>&1; then "
                + "  if ! docker ps -a --format '{{.Names}}' | grep -q '^auragram-steel$'; then "
                + "    docker run -d --restart unless-stopped --name auragram-steel -p 127.0.0.1:3000:3000 ghcr.io/steel-dev/steel-browser:latest >/dev/null; "
                + "  else docker start auragram-steel >/dev/null 2>&1 || true; fi; "
                + "  CF=$(command -v cloudflared || echo ~/.auragram_bin/cloudflared); "
                + "  if [ ! -x \"$CF\" ]; then ARCH=$(uname -m); case \"$ARCH\" in aarch64|arm64) U=cloudflared-linux-arm64;; *) U=cloudflared-linux-amd64;; esac; curl -fsSL \"https://github.com/cloudflare/cloudflared/releases/latest/download/$U\" -o ~/.auragram_bin/cloudflared && chmod 755 ~/.auragram_bin/cloudflared; CF=~/.auragram_bin/cloudflared; fi; "
                + "  pkill -f '[c]loudflared tunnel --url http://127.0.0.1:3000' >/dev/null 2>&1 || true; sleep 1; "
                + "  : > ~/.auragram_bin/steel_tunnel.log; "
                + "  nohup \"$CF\" tunnel --url http://127.0.0.1:3000 --no-autoupdate > ~/.auragram_bin/steel_tunnel.log 2>&1 </dev/null & "
                + "  for i in $(seq 1 25); do URL=$(grep -oE 'https://[a-z0-9-]+\\.trycloudflare\\.com' ~/.auragram_bin/steel_tunnel.log | head -n1); if [ -n \"$URL\" ]; then echo \"AURA_VPS_STEEL_URL=$URL\"; exit 0; fi; sleep 1; done; "
                + "  echo 'AURA_VPS_ERR=Tunnel timed out'; exit 1; "
                + "else "
                + "  curl -fsSL '" + liveScriptUrl.replace("'", "'\"'\"'") + "' -o ~/.auragram_bin/aura_live_browser.py && chmod 755 ~/.auragram_bin/aura_live_browser.py; "
                + "  pkill -f '[a]ura_live_browser.py' >/dev/null 2>&1 || true; sleep 1; "
                + "  : > ~/.auragram_bin/live_browser.log; "
                + "  nohup python3 ~/.auragram_bin/aura_live_browser.py > ~/.auragram_bin/live_browser.log 2>&1 </dev/null & "
                + "  for i in $(seq 1 80); do LINE=$(grep 'AURA_LIVE_BROWSER_READY ' ~/.auragram_bin/live_browser.log | head -n1); if [ -n \"$LINE\" ]; then echo \"$LINE\"; exit 0; fi; sleep 1; done; "
                + "  tail -n 3 ~/.auragram_bin/live_browser.log; exit 1; "
                + "fi";
        String out = AuraVpsManager.execSshCommand(ctx, profileId, cmd, 110);
        if (TextUtils.isEmpty(out) || out.startsWith("ERROR:")) {
            return TextUtils.isEmpty(out) ? "ERROR: VPS setup failed." : out;
        }
        for (String line : out.split("\n")) {
            String s = line.trim();
            if (s.startsWith("AURA_VPS_STEEL_URL=")) {
                String u = s.substring("AURA_VPS_STEEL_URL=".length()).trim();
                if (isValidSelfHostedSteelUrl(u) && isSafePublicUrl(u)) {
                    stopRemoteSession(ctx);
                    setSelfHostedSteelUrl(ctx, u);
                    setEngineMode(ctx, ENGINE_STEEL);
                    return "Installed Steel Cloud Chrome on VPS!\nSaved Self-Hosted Steel URL: " + u;
                }
            }
            if (s.startsWith("AURA_LIVE_BROWSER_READY ")) {
                try {
                    JSONObject obj = new JSONObject(s.substring("AURA_LIVE_BROWSER_READY ".length()).trim());
                    String u = optJsonStr(obj, "liveBrowserUrl", "");
                    String t = optJsonStr(obj, "liveBrowserToken", "");
                    String lv = optJsonStr(obj, "liveViewUrl", "");
                    if (isSafePublicUrlResolved(u) && !AuraMcpClient.isBlockedSelfMcpUrl(u)) {
                        stopRemoteSession(ctx);
                        synchronized (STATE_LOCK) {
                            STATE.active = true;
                            STATE.aiDriving = false;
                            STATE.remoteProvider = "VPS Cloud Chrome";
                            STATE.remoteSessionId = "vps_live";
                            STATE.remoteLiveUrl = lv;
                            STATE.remoteBaseUrl = u;
                            STATE.remoteToken = t;
                            STATE.statusText = "VPS Cloud Chrome Live";
                            STATE.lastUpdatedMs = System.currentTimeMillis();
                        }
                        notifyListeners();
                        return "Started Zero-Docker Cloud Chrome on VPS!\nLive View URL: " + lv;
                    }
                } catch (Throwable ignore) {
                }
            }
        }
        return "ERROR: Could not parse Cloud Chrome URL from VPS output: " + (out.length() > 220 ? out.substring(0, 220) : out);
    }

    private static String releaseRemoteSessionHttp(Context ctx, String prov, String sid, String baseUrl, String token) {
        HttpURLConnection c = null;
        try {
            String encSid = Uri.encode(sid);
            if (!TextUtils.isEmpty(baseUrl) && isSafePublicUrl(baseUrl) && !AuraMcpClient.isBlockedSelfMcpUrl(baseUrl)) {
                c = (HttpURLConnection) new URL(baseUrl.replaceAll("/+$", "") + "/v1/sessions/" + encSid + "/release").openConnection();
                c.setInstanceFollowRedirects(false);
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setFixedLengthStreamingMode(0);
                if (!TextUtils.isEmpty(token)) c.setRequestProperty("Authorization", "Bearer " + token);
            } else if ("Steel.dev".equals(prov) || "Self-Hosted Steel".equals(prov)) {
                String base = "Self-Hosted Steel".equals(prov) ? getSelfHostedSteelUrl(ctx) : "https://api.steel.dev";
                if (TextUtils.isEmpty(base) || AuraMcpClient.isBlockedSelfMcpUrl(base)) {
                    return "Cleared local session state (blocked/empty endpoint).";
                }
                String key = getProviderKey(ctx, ENGINE_STEEL);
                c = (HttpURLConnection) new URL(base + "/v1/sessions/" + encSid + "/release").openConnection();
                c.setInstanceFollowRedirects(false);
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setFixedLengthStreamingMode(0);
                if (!TextUtils.isEmpty(key)) c.setRequestProperty("Steel-Api-Key", key);
            } else if ("Kernel".equals(prov)) {
                c = (HttpURLConnection) new URL("https://api.onkernel.com/browsers/" + encSid).openConnection();
                c.setInstanceFollowRedirects(false);
                c.setRequestMethod("DELETE");
                c.setRequestProperty("Authorization", "Bearer " + getProviderKey(ctx, ENGINE_KERNEL));
            } else if ("Hyperbrowser".equals(prov)) {
                c = (HttpURLConnection) new URL("https://api.hyperbrowser.ai/api/session/" + encSid + "/stop").openConnection();
                c.setInstanceFollowRedirects(false);
                c.setRequestMethod("PUT");
                c.setDoOutput(true);
                c.setFixedLengthStreamingMode(0);
                c.setRequestProperty("x-api-key", getProviderKey(ctx, ENGINE_HYPERBROWSER));
            }
            if (c != null) {
                c.setConnectTimeout(8000);
                c.setReadTimeout(8000);
                c.setRequestProperty("User-Agent", "AuraGram/45.7");
                int code = c.getResponseCode();
                InputStream is = (code >= 200 && code < 300) ? c.getInputStream() : c.getErrorStream();
                if (is != null) try { is.close(); } catch (Throwable ignore) {}
            }
            return "Released " + prov + " session " + sid + ".";
        } catch (Throwable t) {
            return "Cleared local session state (" + AuraUiHelper.friendlyNetworkError(t, "remote stop skipped") + ").";
        } finally {
            if (c != null) try { c.disconnect(); } catch (Throwable ignore) {}
        }
    }

    public static String describeProviders(Context ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("Active Engine: ").append(ENGINE_NAMES[getEngineMode(ctx)]).append('\n');
        sb.append("Active Profile: ").append(getActiveProfileName(ctx)).append('\n');
        sb.append("Desktop Mode: ").append(isDesktopMode(ctx) ? "ON" : "OFF").append('\n');
        sb.append("- Routing Order (screenshot/pdf/extract): 1) Compute Node (Lightpanda/Chromium) -> 2) On-Device Chromium (unlimited) -> 3) Cloudflare backup\n");
        sb.append("- On-Device Chromium (Built-In): Ready (Unlimited $0, Desktop Mode, Multi-Tab, Multi-Profile, PDF/Screenshot/Extract)\n");
        sb.append("- Free Cloud Node Chrome (Colab/Cloud Shell/Kaggle/Codespaces/VPS): ").append(AuraComputeNodeManager.getCachedSummary()).append(" (zero-Docker Muse-style Live View + Lightpanda fast scraper)\n");
        sb.append("- Kernel Cloud Chrome: ").append(TextUtils.isEmpty(getProviderKey(ctx, ENGINE_KERNEL)) ? "Not configured (~$5/mo renewing free)" : "Configured").append('\n');
        sb.append("- Steel.dev Cloud Chrome: ").append((TextUtils.isEmpty(getProviderKey(ctx, ENGINE_STEEL)) && TextUtils.isEmpty(getSelfHostedSteelUrl(ctx))) ? "Not configured ($30 free credit or self-hosted)" : "Configured").append('\n');
        sb.append("- Hyperbrowser Cloud Chrome: ").append(TextUtils.isEmpty(getProviderKey(ctx, ENGINE_HYPERBROWSER)) ? "Not configured (5,000 free credits)" : "Configured").append('\n');
        sb.append("- Cloudflare Browser Rendering (backup): Ready (Zero-key fallback, 6 req/min free)");
        return sb.toString();
    }

    // ---- Multi-Account Browser Login Profiles (Encrypted Cookie Jar Switching) ----

    private static String profileKeySuffix(String name) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] dig = md.digest((name != null ? name.trim().toLowerCase(Locale.US) : "default").getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (int i = 0; i < 8; i++) {
                hex.append(String.format(Locale.US, "%02x", dig[i] & 0xff));
            }
            return hex.toString();
        } catch (Throwable ignore) {
            return "default";
        }
    }

    private static String sanitizeProfileName(String raw) {
        if (raw == null) return "";
        String s = raw.trim().replaceAll("[\\r\\n\\t]+", " ");
        if (s.length() > 28) s = s.substring(0, 28).trim();
        return s;
    }

    public static synchronized String getActiveProfileName(Context ctx) {
        if (ctx == null) return DEFAULT_PROFILE;
        SharedPreferences p = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String name = p.getString(KEY_ACTIVE_PROFILE, DEFAULT_PROFILE);
        if (TextUtils.isEmpty(name)) return DEFAULT_PROFILE;
        for (String existing : listProfileNames(ctx)) {
            if (existing.equalsIgnoreCase(name)) return existing;
        }
        p.edit().putString(KEY_ACTIVE_PROFILE, DEFAULT_PROFILE).apply();
        return DEFAULT_PROFILE;
    }

    public static synchronized List<String> listProfileNames(Context ctx) {
        List<String> out = new ArrayList<>();
        out.add(DEFAULT_PROFILE);
        if (ctx == null) return out;
        SharedPreferences p = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        try {
            JSONArray arr = new JSONArray(p.getString(KEY_BROWSER_PROFILES, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                if (arr.isNull(i)) continue;
                String n = sanitizeProfileName(arr.optString(i, ""));
                if (!TextUtils.isEmpty(n) && !DEFAULT_PROFILE.equalsIgnoreCase(n) && !out.contains(n)) {
                    out.add(n);
                }
            }
        } catch (Throwable ignore) {
        }
        return out;
    }

    private static synchronized void saveProfileList(Context ctx, List<String> list) {
        JSONArray arr = new JSONArray();
        for (String n : list) {
            String clean = sanitizeProfileName(n);
            if (!TextUtils.isEmpty(clean) && !DEFAULT_PROFILE.equalsIgnoreCase(clean)) {
                arr.put(clean);
            }
        }
        ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_BROWSER_PROFILES, arr.toString()).apply();
    }

    public static String getProfileSummary(Context ctx, String name) {
        if (ctx == null) return "0 saved sites";
        SharedPreferences p = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String suf = profileKeySuffix(name);
        int originsCount = 0;
        try {
            JSONArray arr = new JSONArray(p.getString(KEY_PROFILE_ORIGINS_PREFIX + suf, "[]"));
            originsCount = arr.length();
        } catch (Throwable ignore) {
        }
        String lastUrl = p.getString(KEY_PROFILE_LAST_URL_PREFIX + suf, "");
        String base = originsCount + (originsCount == 1 ? " site" : " sites");
        if (!TextUtils.isEmpty(lastUrl)) {
            try {
                String h = Uri.parse(lastUrl).getHost();
                if (!TextUtils.isEmpty(h)) return base + " · " + h;
            } catch (Throwable ignore) {
            }
        }
        return base;
    }

    private static void recordVisitedOrigin(Context ctx, String rawUrl) {
        if (ctx == null || TextUtils.isEmpty(rawUrl)) return;
        try {
            Uri u = Uri.parse(rawUrl);
            String sch = u.getScheme() != null ? u.getScheme().toLowerCase(Locale.US) : "";
            String host = u.getHost() != null ? u.getHost().toLowerCase(Locale.US) : "";
            if ((!"http".equals(sch) && !"https".equals(sch)) || TextUtils.isEmpty(host)) return;
            String origin = sch + "://" + host;
            String active = getActiveProfileName(ctx);
            String suf = profileKeySuffix(active);
            SharedPreferences p = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            List<String> origins = loadOriginList(p, suf);
            addOriginIfMissing(origins, origin);
            if (host.endsWith("google.com") || host.endsWith("youtube.com") || host.endsWith("googleusercontent.com")) {
                addOriginIfMissing(origins, "https://accounts.google.com");
                addOriginIfMissing(origins, "https://google.com");
                addOriginIfMissing(origins, "https://drive.google.com");
                addOriginIfMissing(origins, "https://docs.google.com");
                addOriginIfMissing(origins, "https://mail.google.com");
                addOriginIfMissing(origins, "https://youtube.com");
            } else if (host.endsWith("github.com")) {
                addOriginIfMissing(origins, "https://github.com");
            }
            while (origins.size() > 64) origins.remove(0);
            JSONArray arr = new JSONArray();
            for (String o : origins) arr.put(o);
            p.edit()
                    .putString(KEY_PROFILE_ORIGINS_PREFIX + suf, arr.toString())
                    .putString(KEY_PROFILE_LAST_URL_PREFIX + suf, rawUrl)
                    .apply();
        } catch (Throwable ignore) {
        }
    }

    private static void addOriginIfMissing(List<String> list, String origin) {
        if (!list.contains(origin)) list.add(origin);
    }

    private static List<String> loadOriginList(SharedPreferences p, String suf) {
        List<String> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(p.getString(KEY_PROFILE_ORIGINS_PREFIX + suf, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                if (arr.isNull(i)) continue;
                String v = arr.optString(i, "");
                if (!TextUtils.isEmpty(v) && !out.contains(v)) out.add(v);
            }
        } catch (Throwable ignore) {
        }
        return out;
    }

    public static void saveActiveProfileCookiesForSwapSync(Context ctx) {
        saveActiveProfileCookiesSync(ctx, true);
    }

    public static void saveActiveProfileCookiesSync(Context ctx) {
        saveActiveProfileCookiesSync(ctx, false);
    }

    private static void saveActiveProfileCookiesSync(Context ctx, boolean forSwap) {
        if (ctx == null) return;
        try {
            Context app = ctx.getApplicationContext();
            SharedPreferences p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String active = getActiveProfileName(app);
            String suf = profileKeySuffix(active);
            CookieManager cm = CookieManager.getInstance();
            cm.flush();
            List<String> origins = loadOriginList(p, suf);
            if (!origins.contains("https://accounts.google.com")) origins.add("https://accounts.google.com");
            JSONObject jar = new JSONObject();
            for (String origin : origins) {
                String c = cm.getCookie(origin);
                if (!TextUtils.isEmpty(c)) {
                    jar.put(origin, c);
                }
            }
            SharedPreferences.Editor ed = p.edit();
            String enc = encryptSecret(app, jar.toString());
            if (!TextUtils.isEmpty(enc)) {
                ed.putString(KEY_PROFILE_COOKIES_PREFIX + suf, enc);
            }
            String curUrl = "";
            synchronized (STATE_LOCK) { curUrl = STATE.currentUrl; }
            if (!TextUtils.isEmpty(curUrl) && !"about:blank".equalsIgnoreCase(curUrl)) {
                ed.putString(KEY_PROFILE_LAST_URL_PREFIX + suf, curUrl);
            }
            if (forSwap) {
                ed.putBoolean(KEY_RESTORE_ON_NEXT_START, true);
                ed.commit();
            } else {
                ed.apply();
            }
        } catch (Throwable ignore) {
        }
    }

    private static void applyCookieJarJson(CookieManager cm, String jsonStr) {
        if (cm == null || TextUtils.isEmpty(jsonStr)) return;
        try {
            JSONObject jar = new JSONObject(jsonStr);
            java.util.Iterator<String> keys = jar.keys();
            while (keys.hasNext()) {
                String origin = keys.next();
                if (jar.isNull(origin)) continue;
                String cookieBlob = jar.optString(origin, "");
                if (TextUtils.isEmpty(cookieBlob)) continue;
                boolean isHttps = origin.toLowerCase(Locale.US).startsWith("https://");
                for (String pair : cookieBlob.split(";")) {
                    String trimmed = pair.trim();
                    if (trimmed.contains("=")) {
                        cm.setCookie(origin, trimmed + (isHttps ? "; Path=/; Max-Age=2592000; Secure" : "; Path=/; Max-Age=2592000"));
                    }
                }
            }
        } catch (Throwable ignore) {
        }
    }

    private static void restoreSavedProfileCookiesOnMain(Context app, CookieManager cm) {
        try {
            SharedPreferences p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String active = getActiveProfileName(app);
            String suf = profileKeySuffix(active);
            String stored = p.getString(KEY_PROFILE_COOKIES_PREFIX + suf, "");
            if (!TextUtils.isEmpty(stored)) {
                String jsonStr = decryptSecret(app, stored);
                if (!TextUtils.isEmpty(jsonStr)) {
                    applyCookieJarJson(cm, jsonStr);
                    cm.flush();
                }
            }
            LOADED_COOKIE_PROFILE = active;
        } catch (Throwable ignore) {
        }
    }

    public static boolean createProfile(Context ctx, String rawName) {
        if (ctx == null) return false;
        String name = sanitizeProfileName(rawName);
        if (TextUtils.isEmpty(name)) return false;
        List<String> list = listProfileNames(ctx);
        for (String existing : list) {
            if (existing.equalsIgnoreCase(name)) return false;
        }
        if (list.size() >= MAX_PROFILES) return false;
        list.add(name);
        saveProfileList(ctx, list);
        return true;
    }

    public static boolean deleteProfile(Context ctx, String rawName) {
        if (ctx == null) return false;
        Context app = ctx.getApplicationContext();
        String name = sanitizeProfileName(rawName);
        if (TextUtils.isEmpty(name) || DEFAULT_PROFILE.equalsIgnoreCase(name)) return false;
        boolean wasActive = getActiveProfileName(app).equalsIgnoreCase(name);
        List<String> list = listProfileNames(app);
        boolean removed = false;
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i).equalsIgnoreCase(name)) {
                list.remove(i);
                removed = true;
            }
        }
        if (!removed) return false;
        saveProfileList(app, list);
        SharedPreferences p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String suf = profileKeySuffix(name);
        p.edit()
                .remove(KEY_PROFILE_COOKIES_PREFIX + suf)
                .remove(KEY_PROFILE_ORIGINS_PREFIX + suf)
                .remove(KEY_PROFILE_LAST_URL_PREFIX + suf)
                .remove(KEY_PROFILE_TABS_PREFIX + suf)
                .remove(KEY_PROFILE_ACTIVE_TAB_PREFIX + suf)
                .apply();
        if (wasActive) {
            long gen = PROFILE_SWITCH_GEN.incrementAndGet();
            p.edit().putString(KEY_ACTIVE_PROFILE, DEFAULT_PROFILE).apply();
            notifyListeners();
            swapCookiesToProfileAsync(app, DEFAULT_PROFILE, name, gen, null);
        }
        return true;
    }

    private static void swapCookiesToProfileAsync(Context app, String targetName, String previousProfile, long gen, Runnable onDone) {
        final SharedPreferences p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        final String nextSuf = profileKeySuffix(targetName);
        final String stored = p.getString(KEY_PROFILE_COOKIES_PREFIX + nextSuf, "");
        final String savedLastUrl = p.getString(KEY_PROFILE_LAST_URL_PREFIX + nextSuf, "");
        final String jsonStr = TextUtils.isEmpty(stored) ? "" : decryptSecret(app, stored);

        // If encrypted cookies exist but KeyStore is temporarily locked, abort without wiping cookies!
        if (!TextUtils.isEmpty(stored) && jsonStr == null) {
            if (!TextUtils.isEmpty(previousProfile)) {
                p.edit().putString(KEY_ACTIVE_PROFILE, previousProfile).apply();
            }
            PROFILE_SWAP_IN_PROGRESS.set(false);
            notifyListeners();
            if (onDone != null) AndroidUtilities.runOnUIThread(onDone);
            return;
        }

        PROFILE_SWAP_IN_PROGRESS.set(true);
        if (!TextUtils.isEmpty(getState().remoteLiveUrl) || !TextUtils.isEmpty(getState().remoteBaseUrl)) {
            stopRemoteSession(app);
        }
        AndroidUtilities.runOnUIThread(() -> {
            if (gen != PROFILE_SWITCH_GEN.get()) {
                if (onDone != null) onDone.run();
                return;
            }
            try {
                if (PERSISTENT_WEBVIEW != null) {
                    try {
                        PERSISTENT_WEBVIEW.stopLoading();
                        PERSISTENT_WEBVIEW.loadUrl("about:blank");
                    } catch (Throwable ignore) {
                    }
                }
                CookieManager cm = CookieManager.getInstance();
                cm.removeAllCookies(ignored -> {
                    if (gen != PROFILE_SWITCH_GEN.get()) {
                        if (onDone != null) onDone.run();
                        return;
                    }
                    try {
                        try {
                            WebStorage.getInstance().deleteAllData();
                        } catch (Throwable ignore) {
                        }
                        if (!TextUtils.isEmpty(jsonStr)) {
                            applyCookieJarJson(cm, jsonStr);
                        }
                        cm.flush();
                        LOADED_COOKIE_PROFILE = targetName;
                    } finally {
                        PROFILE_SWAP_IN_PROGRESS.set(false);
                    }
                    String targetUrl = (!TextUtils.isEmpty(savedLastUrl) && isSafePublicUrl(savedLastUrl))
                            ? savedLastUrl
                            : "https://www.google.com";
                    String targetTitle = targetName;
                    synchronized (STATE_LOCK) {
                        if (restoreProfileTabsLocked(app, targetName)) {
                            TabInfo activeTab = TABS.get(ACTIVE_TAB_INDEX);
                            targetUrl = activeTab.url;
                            targetTitle = !TextUtils.isEmpty(activeTab.title) ? activeTab.title : targetName;
                        } else {
                            TABS.clear();
                            TABS.add(new TabInfo("tab_" + System.currentTimeMillis(), targetName, targetUrl));
                            ACTIVE_TAB_INDEX = 0;
                        }
                        if (PERSISTENT_WEBVIEW != null) {
                            STATE.currentUrl = targetUrl;
                            STATE.pageTitle = targetTitle;
                            STATE.statusText = formatIdleStatusLocked(targetTitle, targetUrl);
                        }
                    }
                    if (PERSISTENT_WEBVIEW != null) {
                        try { PERSISTENT_WEBVIEW.clearHistory(); } catch (Throwable ignore) {}
                        PERSISTENT_WEBVIEW.loadUrl(targetUrl);
                    }
                    notifyListeners();
                    if (onDone != null) onDone.run();
                });
            } catch (Throwable ignore) {
                PROFILE_SWAP_IN_PROGRESS.set(false);
                notifyListeners();
                if (onDone != null) onDone.run();
            }
        });
    }

    public static void switchProfile(Context ctx, String rawTarget, Runnable onDone) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext();
        String cleanTarget = sanitizeProfileName(rawTarget);
        if (TextUtils.isEmpty(cleanTarget)) cleanTarget = DEFAULT_PROFILE;
        List<String> list = listProfileNames(app);
        String matched = null;
        for (String n : list) {
            if (n.equalsIgnoreCase(cleanTarget)) { matched = n; break; }
        }
        if (matched == null) {
            if (list.size() < MAX_PROFILES) {
                list.add(cleanTarget);
                saveProfileList(app, list);
                matched = cleanTarget;
            } else {
                if (onDone != null) AndroidUtilities.runOnUIThread(onDone);
                return;
            }
        }
        final String targetName = matched;
        final String currentActive = getActiveProfileName(app);
        if (targetName.equals(currentActive)) {
            if (onDone != null) AndroidUtilities.runOnUIThread(onDone);
            return;
        }
        // Only snapshot cookies when no swap is in progress and CookieManager matches the active profile
        if (!PROFILE_SWAP_IN_PROGRESS.get() && (LOADED_COOKIE_PROFILE == null || currentActive.equals(LOADED_COOKIE_PROFILE))) {
            saveActiveProfileCookiesSync(app, false);
        }

        final long gen = PROFILE_SWITCH_GEN.incrementAndGet();
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_ACTIVE_PROFILE, targetName).apply();
        notifyListeners();
        swapCookiesToProfileAsync(app, targetName, currentActive, gen, onDone);
    }

    public static boolean switchProfileSync(Context ctx, String rawTarget, long timeoutMs) {
        if (ctx == null) return false;
        Context app = ctx.getApplicationContext();
        String cleanTarget = sanitizeProfileName(rawTarget);
        if (TextUtils.isEmpty(cleanTarget)) cleanTarget = DEFAULT_PROFILE;
        List<String> list = listProfileNames(app);
        boolean found = false;
        for (String n : list) {
            if (n.equalsIgnoreCase(cleanTarget)) { found = true; break; }
        }
        if (!found && list.size() >= MAX_PROFILES) return false;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            switchProfile(app, rawTarget, null);
            return true;
        }
        CountDownLatch latch = new CountDownLatch(1);
        switchProfile(app, rawTarget, latch::countDown);
        try {
            boolean completed = latch.await(Math.max(1000L, timeoutMs), TimeUnit.MILLISECONDS);
            return completed && cleanTarget.equalsIgnoreCase(getActiveProfileName(app));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    public static String handleProfileTool(Context ctx, String action, String name) {
        String act = action != null ? action.trim().toLowerCase(Locale.US) : "list";
        switch (act) {
            case "list": {
                String active = getActiveProfileName(ctx);
                List<String> names = listProfileNames(ctx);
                StringBuilder sb = new StringBuilder();
                sb.append("Cloud Browser Profiles (active: ").append(active).append("):\n");
                for (String n : names) {
                    sb.append("- ").append(n);
                    if (n.equals(active)) sb.append(" [ACTIVE]");
                    sb.append(" (").append(getProfileSummary(ctx, n)).append(")\n");
                }
                return sb.toString().trim();
            }
            case "create": {
                if (TextUtils.isEmpty(name)) return "ERROR: Provide profile name.";
                if (!createProfile(ctx, name)) {
                    return "ERROR: Could not create profile '" + name + "' (duplicate, invalid, or max 20 reached).";
                }
                return "Created Cloud Browser profile '" + sanitizeProfileName(name) + "'.";
            }
            case "switch": {
                if (TextUtils.isEmpty(name)) return "ERROR: Provide profile name to switch to.";
                if (!switchProfileSync(ctx, name, 4000L)) {
                    return "ERROR: Could not switch profile (max " + MAX_PROFILES + " profiles reached).";
                }
                return "Switched Cloud Browser profile to '" + getActiveProfileName(ctx) + "'.";
            }
            case "delete": {
                if (TextUtils.isEmpty(name)) return "ERROR: Provide profile name to delete.";
                if (!deleteProfile(ctx, name)) {
                    return "ERROR: Could not delete profile '" + name + "' (Default cannot be deleted or profile not found).";
                }
                return "Deleted Cloud Browser profile '" + sanitizeProfileName(name) + "'.";
            }
            default:
                return "ERROR: Unknown browser profile action '" + act + "'. Use: list, create, switch, delete.";
        }
    }

    public static final class BookmarkInfo {
        public final String title;
        public final String url;

        public BookmarkInfo(String title, String url) {
            this.title = title != null ? title : "";
            this.url = url != null ? url : "";
        }
    }

    public static List<BookmarkInfo> listBookmarks(Context ctx) {
        List<BookmarkInfo> out = new ArrayList<>();
        if (ctx == null) return out;
        try {
            String raw = prefs(ctx).getString(KEY_BOOKMARKS_JSON, "[]");
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length() && out.size() < MAX_BOOKMARKS; i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String u = optJsonStr(o, "url", "").trim();
                String t = optJsonStr(o, "title", "").trim();
                if (!TextUtils.isEmpty(u)) {
                    out.add(new BookmarkInfo(TextUtils.isEmpty(t) ? u : t, u));
                }
            }
        } catch (Throwable ignore) {
        }
        return out;
    }

    public static boolean isBookmarked(Context ctx, String url) {
        if (ctx == null || TextUtils.isEmpty(url)) return false;
        String target = url.trim();
        for (BookmarkInfo bm : listBookmarks(ctx)) {
            if (target.equalsIgnoreCase(bm.url)) return true;
        }
        return false;
    }

    public static boolean toggleBookmark(Context ctx, String title, String url) {
        if (ctx == null || TextUtils.isEmpty(url)) return false;
        String cleanUrl = url.trim();
        if ((!cleanUrl.startsWith("http://") && !cleanUrl.startsWith("https://"))
                || !isSafePublicUrl(cleanUrl) || AuraMcpClient.isBlockedSelfMcpUrl(cleanUrl)) {
            return false;
        }
        List<BookmarkInfo> cur = listBookmarks(ctx);
        for (int i = 0; i < cur.size(); i++) {
            if (cleanUrl.equalsIgnoreCase(cur.get(i).url)) {
                cur.remove(i);
                saveBookmarks(ctx, cur);
                return false;
            }
        }
        String cleanTitle = !TextUtils.isEmpty(title) ? title.trim() : cleanUrl;
        if (cleanTitle.length() > 64) cleanTitle = cleanTitle.substring(0, 64).trim();
        cur.add(0, new BookmarkInfo(cleanTitle, cleanUrl));
        while (cur.size() > MAX_BOOKMARKS) cur.remove(cur.size() - 1);
        saveBookmarks(ctx, cur);
        return true;
    }

    public static void removeBookmark(Context ctx, String url) {
        if (ctx == null || TextUtils.isEmpty(url)) return;
        String target = url.trim();
        List<BookmarkInfo> cur = listBookmarks(ctx);
        boolean changed = false;
        for (int i = cur.size() - 1; i >= 0; i--) {
            if (target.equalsIgnoreCase(cur.get(i).url)) {
                cur.remove(i);
                changed = true;
            }
        }
        if (changed) saveBookmarks(ctx, cur);
    }

    private static void saveActiveProfileTabs(Context ctx) {
        if (ctx == null) return;
        try {
            Context app = ctx.getApplicationContext();
            List<TabInfo> snap;
            int activeIdx;
            synchronized (STATE_LOCK) {
                if (TABS.isEmpty()) return;
                snap = new ArrayList<>();
                for (TabInfo t : TABS) {
                    if (t != null && !TextUtils.isEmpty(t.url)) {
                        snap.add(new TabInfo(t.id, t.title, t.url));
                    }
                }
                activeIdx = Math.max(0, Math.min(ACTIVE_TAB_INDEX, Math.max(0, snap.size() - 1)));
            }
            JSONArray arr = new JSONArray();
            for (TabInfo t : snap) {
                if (arr.length() >= 12) break;
                String u = t.url.trim();
                if ((!u.startsWith("http://") && !u.startsWith("https://")) || !isSafePublicUrl(u)) continue;
                JSONObject o = new JSONObject();
                o.put("id", !TextUtils.isEmpty(t.id) ? t.id : ("tab_" + System.currentTimeMillis()));
                o.put("title", !TextUtils.isEmpty(t.title) ? t.title : u);
                o.put("url", u);
                arr.put(o);
            }
            if (arr.length() == 0) return;
            String suf = profileKeySuffix(getActiveProfileName(app));
            prefs(app).edit()
                    .putString(KEY_PROFILE_TABS_PREFIX + suf, arr.toString())
                    .putInt(KEY_PROFILE_ACTIVE_TAB_PREFIX + suf, Math.min(activeIdx, arr.length() - 1))
                    .apply();
        } catch (Throwable ignore) {
        }
    }

    private static boolean restoreProfileTabsLocked(Context ctx, String profileName) {
        if (ctx == null) return false;
        try {
            Context app = ctx.getApplicationContext();
            SharedPreferences p = prefs(app);
            String suf = profileKeySuffix(profileName);
            String raw = p.getString(KEY_PROFILE_TABS_PREFIX + suf, "");
            if (TextUtils.isEmpty(raw)) return false;
            JSONArray arr = new JSONArray(raw);
            List<TabInfo> restored = new ArrayList<>();
            for (int i = 0; i < arr.length() && restored.size() < 12; i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String u = optJsonStr(o, "url", "").trim();
                if ((!u.startsWith("http://") && !u.startsWith("https://")) || !isSafePublicUrl(u)) continue;
                String id = optJsonStr(o, "id", "tab_" + i);
                String t = optJsonStr(o, "title", u);
                restored.add(new TabInfo(id, TextUtils.isEmpty(t) ? u : t, u));
            }
            if (restored.isEmpty()) return false;
            TABS.clear();
            TABS.addAll(restored);
            int savedIdx = p.getInt(KEY_PROFILE_ACTIVE_TAB_PREFIX + suf, 0);
            ACTIVE_TAB_INDEX = Math.max(0, Math.min(savedIdx, TABS.size() - 1));
            return true;
        } catch (Throwable ignore) {
            return false;
        }
    }

    private static void saveBookmarks(Context ctx, List<BookmarkInfo> list) {
        try {
            JSONArray arr = new JSONArray();
            for (BookmarkInfo bm : list) {
                if (arr.length() >= MAX_BOOKMARKS) break;
                JSONObject o = new JSONObject();
                o.put("title", bm.title);
                o.put("url", bm.url);
                arr.put(o);
            }
            prefs(ctx).edit().putString(KEY_BOOKMARKS_JSON, arr.toString()).apply();
        } catch (Throwable ignore) {
        }
    }

    private static String firstNonEmpty(String... vals) {
        if (vals == null) return "";
        for (String v : vals) {
            if (!TextUtils.isEmpty(v)) return v.trim();
        }
        return "";
    }

    private static String readStream(InputStream is, int maxBytes) throws Exception {
        if (is == null) return "";
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int total = 0;
            int n;
            while ((n = is.read(buf)) != -1) {
                int take = Math.min(n, maxBytes - total);
                if (take > 0) {
                    baos.write(buf, 0, take);
                    total += take;
                }
                if (total >= maxBytes) break;
            }
            return new String(baos.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            try { is.close(); } catch (Throwable ignore) {}
        }
    }
}
