package org.auragram;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Build;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Base64;
import android.webkit.CookieManager;
import android.webkit.WebStorage;
import android.webkit.WebView;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * AuraGram v40 Unified Cloud Browser Engine.
 *
 * Powers three seamless engines under one Take-Over / Hand-Back UI:
 *  1. Built-In Agent Browser (unlimited $0 on-device WebView with Desktop Mode & multi-tab)
 *  2. Zero-Key Cloudflare Cloud Browser via auragram-hub (screenshot, PDF, scrape, links, json, content, markdown)
 *  3. Optional Live Cloud Chrome providers (Kernel, Steel.dev, Hyperbrowser, or self-hosted VPS Steel Browser)
 */
public final class AuraCloudBrowserEngine {

    private static final String PREFS = "auragram_cloud_browser";
    private static final String KEY_ENGINE = "engine_mode";
    private static final String KEY_DESKTOP_MODE = "desktop_mode";
    private static final String KEY_KERNEL = "enc_kernel_key";
    private static final String KEY_STEEL = "enc_steel_key";
    private static final String KEY_HYPER = "enc_hyper_key";
    private static final String KEY_SELF_STEEL_URL = "self_steel_url";

    public static final int ENGINE_BUILTIN = 0;
    public static final int ENGINE_KERNEL = 1;
    public static final int ENGINE_STEEL = 2;
    public static final int ENGINE_HYPERBROWSER = 3;

    public static final String[] ENGINE_NAMES = new String[]{
            "Built-In Agent Browser (Free)",
            "Kernel Cloud Chrome ($5/mo free)",
            "Steel.dev Cloud Chrome ($30 credit)",
            "Hyperbrowser Cloud Chrome (5k free)"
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

        public SessionState copy() {
            SessionState s = new SessionState();
            s.active = active;
            s.aiDriving = aiDriving;
            s.userTookOver = userTookOver;
            s.waitingForHuman = waitingForHuman;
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
            return s;
        }
    }

    public interface StateListener {
        void onBrowserStateChanged(SessionState state);
    }

    private static final Object STATE_LOCK = new Object();
    private static final SessionState STATE = new SessionState();
    private static final CopyOnWriteArrayList<StateListener> LISTENERS = new CopyOnWriteArrayList<>();
    private static volatile WeakReference<WebView> ACTIVE_WEBVIEW = new WeakReference<>(null);
    private static volatile WeakReference<AuraCloudBrowserActivity> ACTIVE_FRAGMENT = new WeakReference<>(null);
    private static volatile CountDownLatch HAND_BACK_LATCH = null;
    private static final List<TabInfo> TABS = new ArrayList<>();
    private static volatile int ACTIVE_TAB_INDEX = 0;

    private AuraCloudBrowserEngine() {
    }

    // ---- Preferences & AES-256-GCM Secret Storage ----

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static byte[] deriveKey(Context ctx) {
        try {
            String aid = "";
            try {
                aid = Settings.Secure.getString(ctx.getContentResolver(), Settings.Secure.ANDROID_ID);
            } catch (Throwable ignore) {
            }
            String seed = "auragram_cb_v40:" + ctx.getPackageName() + ":" + (aid != null ? aid : "local");
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return md.digest(seed.getBytes(StandardCharsets.UTF_8));
        } catch (Throwable t) {
            byte[] fallback = new byte[32];
            for (int i = 0; i < 32; i++) fallback[i] = (byte) (i * 19 + 7);
            return fallback;
        }
    }

    private static String encryptSecret(Context ctx, String plain) {
        if (TextUtils.isEmpty(plain)) return "";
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

    private static String decryptSecret(Context ctx, String enc) {
        if (TextUtils.isEmpty(enc) || !enc.startsWith("v1:")) return "";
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
            case ENGINE_KERNEL:
                return "Kernel";
            case ENGINE_STEEL:
                return "Steel.dev";
            case ENGINE_HYPERBROWSER:
                return "Hyperbrowser";
            default:
                return "Built-In";
        }
    }

    public static boolean isDesktopMode(Context ctx) {
        return prefs(ctx).getBoolean(KEY_DESKTOP_MODE, true);
    }

    public static void setDesktopMode(Context ctx, boolean desktop) {
        prefs(ctx).edit().putBoolean(KEY_DESKTOP_MODE, desktop).apply();
    }

    public static String getProviderKey(Context ctx, int engine) {
        String k = keyPrefName(engine);
        if (k == null) return "";
        return decryptSecret(ctx, prefs(ctx).getString(k, ""));
    }

    public static void setProviderKey(Context ctx, int engine, String apiKey) {
        String k = keyPrefName(engine);
        if (k == null) return;
        String clean = apiKey != null ? apiKey.trim() : "";
        prefs(ctx).edit().putString(k, TextUtils.isEmpty(clean) ? "" : encryptSecret(ctx, clean)).apply();
    }

    public static String getSelfHostedSteelUrl(Context ctx) {
        return prefs(ctx).getString(KEY_SELF_STEEL_URL, "").trim();
    }

    public static void setSelfHostedSteelUrl(Context ctx, String url) {
        String u = url != null ? url.trim() : "";
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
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
            if (r.contains("kernel")) return ENGINE_KERNEL;
            if (r.contains("steel")) return ENGINE_STEEL;
            if (r.contains("hyper")) return ENGINE_HYPERBROWSER;
            if (r.contains("builtin") || r.contains("local") || r.contains("phone")) return ENGINE_BUILTIN;
        }
        int sel = getEngineMode(ctx);
        if (sel != ENGINE_BUILTIN) {
            if (sel == ENGINE_STEEL && !TextUtils.isEmpty(getSelfHostedSteelUrl(ctx))) return ENGINE_STEEL;
            if (!TextUtils.isEmpty(getProviderKey(ctx, sel))) return sel;
        }
        return ENGINE_BUILTIN;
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

    public static void attachUi(AuraCloudBrowserActivity frag, WebView webView) {
        ACTIVE_FRAGMENT = new WeakReference<>(frag);
        ACTIVE_WEBVIEW = new WeakReference<>(webView);
    }

    public static void detachUi(AuraCloudBrowserActivity frag) {
        AuraCloudBrowserActivity cur = ACTIVE_FRAGMENT.get();
        if (cur == frag) {
            ACTIVE_FRAGMENT = new WeakReference<>(null);
            ACTIVE_WEBVIEW = new WeakReference<>(null);
        }
    }

    public static boolean isUiOpen() {
        AuraCloudBrowserActivity f = ACTIVE_FRAGMENT.get();
        return f != null && f.getParentActivity() != null;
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
        synchronized (STATE_LOCK) {
            if (index >= 0 && index < TABS.size()) {
                ACTIVE_TAB_INDEX = index;
                targetUrl = TABS.get(index).url;
                STATE.currentUrl = targetUrl;
                STATE.pageTitle = TABS.get(index).title;
            }
        }
        if (!TextUtils.isEmpty(targetUrl)) {
            final String u = targetUrl;
            AndroidUtilities.runOnUIThread(() -> {
                WebView wv = ACTIVE_WEBVIEW.get();
                if (wv != null) wv.loadUrl(u);
            });
            notifyListeners();
        }
    }

    public static void addNewTab(String url) {
        String clean = normalizeUrl(url);
        synchronized (STATE_LOCK) {
            if (TABS.size() >= 12) TABS.remove(0);
            TABS.add(new TabInfo("tab_" + System.currentTimeMillis(), "Loading...", clean));
            ACTIVE_TAB_INDEX = TABS.size() - 1;
            STATE.currentUrl = clean;
            STATE.active = true;
            STATE.lastUpdatedMs = System.currentTimeMillis();
        }
        AndroidUtilities.runOnUIThread(() -> {
            WebView wv = ACTIVE_WEBVIEW.get();
            if (wv != null) wv.loadUrl(clean);
        });
        notifyListeners();
    }

    public static void closeTab(int index) {
        String nextUrl = null;
        synchronized (STATE_LOCK) {
            if (TABS.size() <= 1 || index < 0 || index >= TABS.size()) return;
            TABS.remove(index);
            if (ACTIVE_TAB_INDEX >= TABS.size()) ACTIVE_TAB_INDEX = TABS.size() - 1;
            nextUrl = TABS.get(ACTIVE_TAB_INDEX).url;
            STATE.currentUrl = nextUrl;
            STATE.pageTitle = TABS.get(ACTIVE_TAB_INDEX).title;
        }
        if (!TextUtils.isEmpty(nextUrl)) {
            final String u = nextUrl;
            AndroidUtilities.runOnUIThread(() -> {
                WebView wv = ACTIVE_WEBVIEW.get();
                if (wv != null) wv.loadUrl(u);
            });
        }
        notifyListeners();
    }

    public static void updatePageMeta(String url, String title) {
        synchronized (STATE_LOCK) {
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
        notifyListeners();
    }

    public static void setAiWorking(String status, String url) {
        synchronized (STATE_LOCK) {
            STATE.active = true;
            if (!STATE.userTookOver) {
                STATE.aiDriving = true;
            }
            if (!TextUtils.isEmpty(status)) STATE.statusText = status;
            if (!TextUtils.isEmpty(url)) STATE.currentUrl = url;
            STATE.lastUpdatedMs = System.currentTimeMillis();
        }
        notifyListeners();
    }

    public static void setAiIdle(String status) {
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
                    STATE.statusText = TextUtils.isEmpty(STATE.pageTitle) ? "You're in control" : STATE.pageTitle;
                }
            }
            notifyListeners();
        }, 650);
    }

    public static void handBack(Context ctx) {
        synchronized (STATE_LOCK) {
            STATE.userTookOver = false;
            STATE.waitingForHuman = false;
            STATE.humanPrompt = "";
            STATE.aiDriving = true;
            STATE.statusText = "Resuming task...";
            STATE.lastUpdatedMs = System.currentTimeMillis();
        }
        if (ctx != null) {
            captureActiveWebViewThumbnailAsync(ctx.getApplicationContext());
        }
        CountDownLatch latch = HAND_BACK_LATCH;
        if (latch != null) latch.countDown();
        notifyListeners();
    }

    public static String waitForHumanHandBack(Context ctx, String prompt, int timeoutSec) {
        CountDownLatch latch = new CountDownLatch(1);
        HAND_BACK_LATCH = latch;
        synchronized (STATE_LOCK) {
            STATE.active = true;
            STATE.userTookOver = true;
            STATE.aiDriving = false;
            STATE.waitingForHuman = true;
            STATE.humanPrompt = TextUtils.isEmpty(prompt) ? "Sign in or confirm on the page, then tap Hand back." : prompt;
            STATE.statusText = "Waiting for you...";
            STATE.lastUpdatedMs = System.currentTimeMillis();
        }
        notifyListeners();
        int wait = Math.max(15, Math.min(180, timeoutSec));
        try {
            boolean done = latch.await(wait, TimeUnit.SECONDS);
            if (done) {
                return "USER_HANDED_BACK: User completed interaction and handed control back. Current URL: "
                        + getState().currentUrl + " | Title: " + getState().pageTitle;
            }
            return "WAITING_FOR_USER: Browser is still in user control (" + wait + "s elapsed). Ask the user in chat to tap 'Open browser' -> complete verification -> tap 'Hand back'.";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "CANCELLED: Wait for hand-back interrupted.";
        } finally {
            HAND_BACK_LATCH = null;
        }
    }

    public static void clearBrowserData(Context ctx) {
        AndroidUtilities.runOnUIThread(() -> {
            try {
                CookieManager cm = CookieManager.getInstance();
                cm.removeAllCookies(null);
                cm.flush();
            } catch (Throwable ignore) {
            }
            try {
                WebStorage.getInstance().deleteAllData();
            } catch (Throwable ignore) {
            }
            WebView wv = ACTIVE_WEBVIEW.get();
            if (wv != null) {
                try {
                    wv.clearCache(true);
                    wv.clearHistory();
                } catch (Throwable ignore) {
                }
            }
        });
    }

    // ---- Active WebView DOM / Screenshot Actions ----

    public static String normalizeUrl(String raw) {
        if (TextUtils.isEmpty(raw)) return "https://www.google.com";
        String u = raw.trim();
        if (!u.contains("://")) {
            if (u.contains(".") && !u.contains(" ")) {
                u = "https://" + u;
            } else {
                u = "https://www.google.com/search?q=" + android.net.Uri.encode(u);
            }
        }
        return u;
    }

    public static boolean isSafePublicUrl(String url) {
        if (TextUtils.isEmpty(url)) return false;
        String lower = url.trim().toLowerCase(Locale.US);
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false;
        return !lower.contains("://127.") && !lower.contains("://localhost")
                && !lower.contains("://10.") && !lower.contains("://192.168.")
                && !lower.contains("://169.254.") && !lower.contains("://[::1]");
    }

    public static void captureActiveWebViewThumbnailAsync(Context ctx) {
        AndroidUtilities.runOnUIThread(() -> {
            WebView wv = ACTIVE_WEBVIEW.get();
            if (wv == null || wv.getWidth() < 40 || wv.getHeight() < 40) return;
            try {
                int w = Math.min(wv.getWidth(), 720);
                int h = Math.min(wv.getHeight(), 520);
                Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565);
                Canvas canvas = new Canvas(bmp);
                float sx = (float) w / (float) wv.getWidth();
                canvas.scale(sx, sx);
                wv.draw(canvas);
                new Thread(() -> saveThumbBitmap(ctx, bmp, "projects/browser/live_thumb.png"), "AuraCbThumb").start();
            } catch (Throwable ignore) {
            }
        });
    }

    private static String saveThumbBitmap(Context ctx, Bitmap bmp, String relPath) {
        try {
            File f = AuraAiWorkspace.resolveSafe(ctx, relPath);
            if (f == null) {
                bmp.recycle();
                return "";
            }
            File p = f.getParentFile();
            if (p != null && !p.exists()) p.mkdirs();
            try (FileOutputStream fos = new FileOutputStream(f)) {
                bmp.compress(Bitmap.CompressFormat.PNG, 85, fos);
            }
            bmp.recycle();
            synchronized (STATE_LOCK) {
                STATE.latestThumbRelPath = relPath;
                STATE.lastUpdatedMs = System.currentTimeMillis();
            }
            notifyListeners();
            return relPath;
        } catch (Throwable t) {
            try {
                bmp.recycle();
            } catch (Throwable ignore) {
            }
            return "";
        }
    }

    public static String captureActiveWebViewScreenshotSync(Context ctx) {
        final AtomicReference<Bitmap> ref = new AtomicReference<>(null);
        final CountDownLatch latch = new CountDownLatch(1);
        AndroidUtilities.runOnUIThread(() -> {
            try {
                WebView wv = ACTIVE_WEBVIEW.get();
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
        String saved = saveThumbBitmap(ctx, bmp, rel);
        return saved;
    }

    public static String evalInActiveBrowserSync(String js, int timeoutSec) {
        WebView wv = ACTIVE_WEBVIEW.get();
        if (wv == null) {
            return "ERROR: Browser window is not currently attached. Call cloud_browser_open first (or use cloud_browser_screenshot / cloud_browser_extract for headless Cloudflare rendering).";
        }
        final AtomicReference<String> out = new AtomicReference<>("");
        final CountDownLatch latch = new CountDownLatch(1);
        AndroidUtilities.runOnUIThread(() -> {
            WebView cur = ACTIVE_WEBVIEW.get();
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
                out.set("ERROR: " + t.getMessage());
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
                + "}catch(e){return 'ERROR:'+e.message;}})()";
        String res = evalInActiveBrowserSync(js, 8);
        captureActiveWebViewThumbnailAsync(ctx);
        return res;
    }

    public static String runBuiltInAction(Context ctx, String action, String selector, String text, String direction, String script, boolean submit) {
        if (getState().userTookOver && !"inspect".equals(action) && !"close".equals(action)) {
            return "PAUSED_USER_IN_CONTROL: The user currently tapped 'Take over'. Wait for them to tap 'Hand back' before clicking or typing.";
        }
        String act = action != null ? action.trim().toLowerCase(Locale.US) : "";
        switch (act) {
            case "inspect":
                setAiWorking("Inspecting page...", null);
                return inspectActiveBrowser(ctx);
            case "click": {
                setAiWorking("Clicking " + (!TextUtils.isEmpty(text) ? text : selector) + "...", null);
                String selJs = JSONObject.quote(selector != null ? selector.trim() : "");
                String txtJs = JSONObject.quote(text != null ? text.trim() : "");
                String js = "(function(){try{"
                        + "var sel=" + selJs + ", txt=" + txtJs + ";"
                        + "var el=null;"
                        + "if(/^\\d+$/.test(sel)) el=document.querySelector('[data-aura-idx=\"'+sel+'\"]');"
                        + "if(!el && sel) el=document.querySelector(sel);"
                        + "if(!el && txt){"
                        + "  var q=txt.toLowerCase();"
                        + "  var all=document.querySelectorAll('a,button,input,[role=\"button\"],span,div');"
                        + "  for(var i=0;i<all.length;i++){"
                        + "    var s=(all[i].innerText||all[i].value||all[i].getAttribute('aria-label')||'').trim().toLowerCase();"
                        + "    if(s && (s===q || s.indexOf(q)>=0)){ el=all[i]; break; }"
                        + "  }"
                        + "}"
                        + "if(!el) return 'NOT_FOUND: No matching element for selector/text.';"
                        + "el.scrollIntoView({block:'center'});"
                        + "el.click();"
                        + "return 'CLICKED: '+(el.tagName||'')+' '+(el.innerText||el.value||el.getAttribute('aria-label')||'').trim().slice(0,60);"
                        + "}catch(e){return 'ERROR:'+e.message;}})()";
                String r = evalInActiveBrowserSync(js, 8);
                AndroidUtilities.runOnUIThread(() -> captureActiveWebViewThumbnailAsync(ctx), 900);
                return r;
            }
            case "type": {
                setAiWorking("Typing into page...", null);
                String selJs = JSONObject.quote(selector != null ? selector.trim() : "");
                String valJs = JSONObject.quote(text != null ? text : "");
                String js = "(function(){try{"
                        + "var sel=" + selJs + ", val=" + valJs + ", doSub=" + (submit ? "true" : "false") + ";"
                        + "var el=null;"
                        + "if(/^\\d+$/.test(sel)) el=document.querySelector('[data-aura-idx=\"'+sel+'\"]');"
                        + "if(!el && sel) el=document.querySelector(sel);"
                        + "if(!el) el=document.activeElement && (document.activeElement.tagName==='INPUT'||document.activeElement.tagName==='TEXTAREA') ? document.activeElement : document.querySelector('input:not([type=hidden]),textarea,[contenteditable=\"true\"]');"
                        + "if(!el) return 'NOT_FOUND: No input field found.';"
                        + "el.focus();"
                        + "if(el.isContentEditable){ el.innerText=val; } else { el.value=val; }"
                        + "el.dispatchEvent(new Event('input',{bubbles:true}));"
                        + "el.dispatchEvent(new Event('change',{bubbles:true}));"
                        + "if(doSub){"
                        + "  if(el.form){ el.form.submit(); } else {"
                        + "    el.dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true}));"
                        + "    el.dispatchEvent(new KeyboardEvent('keyup',{key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true}));"
                        + "  }"
                        + "}"
                        + "return 'TYPED into '+(el.tagName||'')+(doSub?' + submitted':'');"
                        + "}catch(e){return 'ERROR:'+e.message;}})()";
                String r = evalInActiveBrowserSync(js, 8);
                AndroidUtilities.runOnUIThread(() -> captureActiveWebViewThumbnailAsync(ctx), 900);
                return r;
            }
            case "scroll": {
                String dir = direction != null ? direction.trim().toLowerCase(Locale.US) : "down";
                int dy = "up".equals(dir) ? -650 : ("top".equals(dir) ? -99999 : ("bottom".equals(dir) ? 99999 : 650));
                setAiWorking("Scrolling " + dir + "...", null);
                String r = evalInActiveBrowserSync("(function(){window.scrollBy(0," + dy + ");return 'SCROLLED y='+window.scrollY;})()", 5);
                AndroidUtilities.runOnUIThread(() -> captureActiveWebViewThumbnailAsync(ctx), 400);
                return r;
            }
            case "back":
                setAiWorking("Going back...", null);
                AndroidUtilities.runOnUIThread(() -> {
                    WebView wv = ACTIVE_WEBVIEW.get();
                    if (wv != null && wv.canGoBack()) wv.goBack();
                });
                return "Navigated back.";
            case "reload":
                setAiWorking("Reloading page...", null);
                AndroidUtilities.runOnUIThread(() -> {
                    WebView wv = ACTIVE_WEBVIEW.get();
                    if (wv != null) wv.reload();
                });
                return "Reloaded page.";
            case "eval_js":
                if (TextUtils.isEmpty(script)) return "ERROR: script is required for eval_js.";
                setAiWorking("Running page script...", null);
                return evalInActiveBrowserSync("(function(){try{return String((function(){" + script + "})());}catch(e){return 'ERROR:'+e.message;}})()", 10);
            case "paste": {
                String valJs = JSONObject.quote(text != null ? text : "");
                return evalInActiveBrowserSync("(function(){try{var el=document.activeElement;if(!el||el===document.body) el=document.querySelector('input:not([type=hidden]),textarea,[contenteditable=\"true\"]');if(!el)return 'NO_INPUT';el.focus();if(el.isContentEditable){el.innerText=" + valJs + ";}else{el.value=(el.value||'')+" + valJs + ";}el.dispatchEvent(new Event('input',{bubbles:true}));return 'PASTED';}catch(e){return 'ERROR:'+e.message;}})()", 5);
            }
            case "close":
                stopRemoteSession(ctx);
                synchronized (STATE_LOCK) {
                    STATE.active = false;
                    STATE.aiDriving = false;
                    STATE.userTookOver = false;
                    STATE.waitingForHuman = false;
                    STATE.statusText = "Closed";
                }
                notifyListeners();
                AndroidUtilities.runOnUIThread(() -> {
                    AuraCloudBrowserActivity f = ACTIVE_FRAGMENT.get();
                    if (f != null) f.finishFragment();
                });
                return "Cloud Browser closed.";
            default:
                return "ERROR: Unknown browser action '" + action + "'. Use: inspect, click, type, scroll, back, reload, eval_js, wait_for_human, close.";
        }
    }

    private static String unquoteJsResult(String raw) {
        if (raw == null || "null".equals(raw)) return "";
        if (raw.length() >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) {
            try {
                return new JSONObject("{\"v\":" + raw + "}").optString("v", raw);
            } catch (Throwable ignore) {
            }
        }
        return raw;
    }

    // ---- Zero-Key Cloudflare Cloud Browser (auragram-hub) ----

    private static JSONObject callHubBrowser(Context ctx, String subEndpoint, JSONObject payload, int timeoutMs) throws Exception {
        String hubBase = AuraAiKeyRouter.getHubGatewayUrl(ctx);
        String token = AuraAiKeyRouter.getOrCreateAiGatewayToken(ctx);
        URL u = new URL(hubBase + "/browser/" + subEndpoint);
        HttpURLConnection conn = (HttpURLConnection) u.openConnection();
        conn.setConnectTimeout(12000);
        conn.setReadTimeout(timeoutMs);
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("Authorization", "Bearer " + token);
        conn.setRequestProperty("Content-Type", "application/json");
        conn.setRequestProperty("User-Agent", "AuraGram/40.0");
        byte[] body = payload.toString().getBytes(StandardCharsets.UTF_8);
        try (OutputStream os = conn.getOutputStream()) {
            os.write(body);
        }
        int code = conn.getResponseCode();
        InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
        String respText = readStream(is, 7_500_000);
        conn.disconnect();
        JSONObject obj = new JSONObject(TextUtils.isEmpty(respText) ? "{}" : respText);
        if (code < 200 || code >= 300 || !obj.optBoolean("ok", false)) {
            throw new Exception(obj.optString("error", "Cloud Browser HTTP " + code));
        }
        return obj;
    }

    public static String cloudScreenshot(Context ctx, String url, boolean fullPage, int width, int height) {
        if (TextUtils.isEmpty(url)) {
            String localShot = captureActiveWebViewScreenshotSync(ctx);
            if (!TextUtils.isEmpty(localShot)) {
                return "Captured active browser screenshot -> " + localShot;
            }
            return "ERROR: url is required when no active browser window is open.";
        }
        String cleanUrl = normalizeUrl(url);
        if (!isSafePublicUrl(cleanUrl)) return "ERROR: URL blocked or invalid.";
        setAiWorking("Capturing cloud screenshot...", cleanUrl);
        try {
            JSONObject payload = new JSONObject();
            payload.put("url", cleanUrl);
            payload.put("fullPage", fullPage);
            if (width > 0) payload.put("width", width);
            if (height > 0) payload.put("height", height);
            JSONObject res = callHubBrowser(ctx, "screenshot", payload, 28000);
            String b64 = res.optString("base64", "");
            if (TextUtils.isEmpty(b64)) return "ERROR: Empty screenshot returned.";
            byte[] png = Base64.decode(b64, Base64.DEFAULT);
            String rel = "projects/browser/cf_shot_" + System.currentTimeMillis() + ".png";
            File out = AuraAiWorkspace.resolveSafe(ctx, rel);
            if (out == null) return "ERROR: Workspace path unavailable.";
            File p = out.getParentFile();
            if (p != null && !p.exists()) p.mkdirs();
            try (FileOutputStream fos = new FileOutputStream(out)) {
                fos.write(png);
            }
            synchronized (STATE_LOCK) {
                STATE.active = true;
                STATE.currentUrl = cleanUrl;
                STATE.latestThumbRelPath = rel;
                STATE.aiDriving = false;
                STATE.statusText = "Screenshot ready";
                STATE.lastUpdatedMs = System.currentTimeMillis();
            }
            notifyListeners();
            return "Cloudflare Cloud Browser PNG screenshot saved -> " + rel
                    + " (" + res.optInt("width", 1280) + "x" + res.optInt("height", 800)
                    + ", " + AuraCacheManager.formatBytes(png.length) + ")";
        } catch (Throwable t) {
            setAiIdle("Screenshot error");
            return "ERROR: Cloud screenshot failed — " + t.getMessage();
        }
    }

    public static String cloudPdf(Context ctx, String url, String html, boolean landscape) {
        try {
            JSONObject payload = new JSONObject();
            payload.put("landscape", landscape);
            if (!TextUtils.isEmpty(html)) {
                payload.put("html", html);
                setAiWorking("Rendering HTML to PDF...", null);
            } else {
                String cleanUrl = normalizeUrl(url);
                if (!isSafePublicUrl(cleanUrl)) return "ERROR: Valid public url or html is required.";
                payload.put("url", cleanUrl);
                setAiWorking("Rendering page to PDF...", cleanUrl);
            }
            JSONObject res = callHubBrowser(ctx, "pdf", payload, 30000);
            String b64 = res.optString("base64", "");
            if (TextUtils.isEmpty(b64)) return "ERROR: Empty PDF returned.";
            byte[] pdfBytes = Base64.decode(b64, Base64.DEFAULT);
            String rel = "projects/browser/doc_" + System.currentTimeMillis() + ".pdf";
            File out = AuraAiWorkspace.resolveSafe(ctx, rel);
            if (out == null) return "ERROR: Workspace path unavailable.";
            File p = out.getParentFile();
            if (p != null && !p.exists()) p.mkdirs();
            try (FileOutputStream fos = new FileOutputStream(out)) {
                fos.write(pdfBytes);
            }
            setAiIdle("PDF saved");
            return "Cloudflare Cloud Browser PDF saved -> " + rel + " (" + AuraCacheManager.formatBytes(pdfBytes.length) + ")";
        } catch (Throwable t) {
            setAiIdle("PDF error");
            return "ERROR: Cloud PDF failed — " + t.getMessage();
        }
    }

    public static String cloudExtract(Context ctx, String url, String mode, JSONArray selectors, String prompt) {
        String cleanUrl = normalizeUrl(url);
        if (!isSafePublicUrl(cleanUrl)) return "ERROR: Invalid or blocked URL.";
        String m = TextUtils.isEmpty(mode) ? "markdown" : mode.trim().toLowerCase(Locale.US);
        setAiWorking("Extracting (" + m + ")...", cleanUrl);
        try {
            JSONObject payload = new JSONObject();
            payload.put("url", cleanUrl);
            String sub;
            if ("links".equals(m)) {
                sub = "links";
            } else if ("scrape".equals(m)) {
                sub = "scrape";
                if (selectors != null && selectors.length() > 0) payload.put("selectors", selectors);
            } else if ("json".equals(m)) {
                sub = "json";
                if (!TextUtils.isEmpty(prompt)) payload.put("prompt", prompt);
            } else if ("content".equals(m) || "html".equals(m)) {
                sub = "content";
            } else {
                sub = "render";
            }
            JSONObject res = callHubBrowser(ctx, sub, payload, 28000);
            setAiIdle("Extraction complete");
            if ("render".equals(sub)) return res.optString("markdown", "");
            if ("content".equals(sub)) {
                String h = res.optString("html", "");
                return h.length() > 12000 ? h.substring(0, 12000) + "\n...[truncated]" : h;
            }
            if ("links".equals(sub)) {
                JSONArray arr = res.optJSONArray("links");
                StringBuilder sb = new StringBuilder();
                int n = arr != null ? arr.length() : 0;
                sb.append("Extracted ").append(n).append(" link(s) from ").append(cleanUrl).append(":\n");
                for (int i = 0; i < Math.min(n, 80); i++) {
                    sb.append("- ").append(arr.optString(i)).append('\n');
                }
                return sb.toString();
            }
            Object resultObj = res.opt("result");
            String txt = resultObj != null ? resultObj.toString() : res.toString();
            return txt.length() > 12000 ? txt.substring(0, 12000) + "\n...[truncated]" : txt;
        } catch (Throwable t) {
            setAiIdle("Extract error");
            return "ERROR: Cloud Browser extract failed — " + t.getMessage();
        }
    }

    // ---- Live Cloud Chrome Providers (Kernel / Steel.dev / Hyperbrowser) ----

    public static String startRemoteSession(Context ctx, String providerHint) {
        int engine = resolveEffectiveEngine(ctx, providerHint);
        if (engine == ENGINE_BUILTIN) {
            return "Built-In Agent Browser is active (unlimited $0 on-device WebView with Desktop Mode). To stream a remote Cloud Desktop Chrome, add a free no-card API key for Kernel ($5/mo free), Steel.dev ($30 credit), or Hyperbrowser (5k free credits) in Aura AI Settings -> Cloud Browser.";
        }
        String apiKey = getProviderKey(ctx, engine);
        String selfSteel = getSelfHostedSteelUrl(ctx);
        if (engine != ENGINE_STEEL && TextUtils.isEmpty(apiKey)) {
            return "ERROR: No API key configured for " + ENGINE_NAMES[engine] + ". Add a free key in Aura AI Settings -> Cloud Browser.";
        }
        if (engine == ENGINE_STEEL && TextUtils.isEmpty(apiKey) && TextUtils.isEmpty(selfSteel)) {
            return "ERROR: No Steel.dev API key or self-hosted Steel URL configured.";
        }

        try {
            String endpoint;
            String authHeader;
            String authValue;
            JSONObject body = new JSONObject();
            String provLabel;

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

            setAiWorking("Starting " + provLabel + " Chrome...", null);
            URL u = new URL(endpoint);
            HttpURLConnection conn = (HttpURLConnection) u.openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(20000);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("User-Agent", "AuraGram/40.0");
            if (!TextUtils.isEmpty(authValue)) conn.setRequestProperty(authHeader, authValue);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = conn.getResponseCode();
            String resp = readStream((code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream(), 256_000);
            conn.disconnect();
            if (code < 200 || code >= 300) {
                setAiIdle("Cloud session error");
                return "ERROR: " + provLabel + " session start failed (HTTP " + code + "): " + (resp.length() > 200 ? resp.substring(0, 200) : resp);
            }
            JSONObject obj = new JSONObject(resp);
            String sid = firstNonEmpty(obj.optString("id"), obj.optString("session_id"), obj.optString("sessionId"));
            String liveUrl = firstNonEmpty(
                    obj.optString("debugUrl"),
                    obj.optString("liveUrl"),
                    obj.optString("browser_live_view_url"),
                    obj.optString("sessionViewerUrl")
            );
            String cdpUrl = firstNonEmpty(obj.optString("websocketUrl"), obj.optString("wsEndpoint"), obj.optString("cdp_ws_url"));

            synchronized (STATE_LOCK) {
                STATE.active = true;
                STATE.remoteProvider = provLabel;
                STATE.remoteSessionId = sid;
                STATE.remoteLiveUrl = liveUrl;
                STATE.remoteCdpUrl = cdpUrl;
                STATE.statusText = provLabel + " Chrome Live";
                STATE.lastUpdatedMs = System.currentTimeMillis();
            }
            notifyListeners();
            return "CLOUD_CHROME_STARTED\nprovider: " + provLabel
                    + "\nsessionId: " + sid
                    + "\nliveViewUrl: " + (TextUtils.isEmpty(liveUrl) ? "(none)" : liveUrl)
                    + "\nTap 'Open browser' to watch or take over live.";
        } catch (Throwable t) {
            setAiIdle("Cloud session error");
            return "ERROR: Cloud Chrome start failed — " + t.getMessage();
        }
    }

    public static String stopRemoteSession(Context ctx) {
        String prov;
        String sid;
        synchronized (STATE_LOCK) {
            prov = STATE.remoteProvider;
            sid = STATE.remoteSessionId;
            STATE.remoteProvider = "";
            STATE.remoteSessionId = "";
            STATE.remoteLiveUrl = "";
            STATE.remoteCdpUrl = "";
        }
        notifyListeners();
        if (TextUtils.isEmpty(sid)) return "No active remote Cloud Chrome session.";
        try {
            if ("Steel.dev".equals(prov) || "Self-Hosted Steel".equals(prov)) {
                String base = "Self-Hosted Steel".equals(prov) ? getSelfHostedSteelUrl(ctx) : "https://api.steel.dev";
                String key = getProviderKey(ctx, ENGINE_STEEL);
                HttpURLConnection c = (HttpURLConnection) new URL(base + "/v1/sessions/" + sid + "/release").openConnection();
                c.setRequestMethod("POST");
                c.setConnectTimeout(8000);
                c.setReadTimeout(8000);
                if (!TextUtils.isEmpty(key)) c.setRequestProperty("Steel-Api-Key", key);
                c.getResponseCode();
                c.disconnect();
            } else if ("Kernel".equals(prov)) {
                String key = getProviderKey(ctx, ENGINE_KERNEL);
                HttpURLConnection c = (HttpURLConnection) new URL("https://api.onkernel.com/browsers/" + sid).openConnection();
                c.setRequestMethod("DELETE");
                c.setConnectTimeout(8000);
                c.setReadTimeout(8000);
                c.setRequestProperty("Authorization", "Bearer " + key);
                c.getResponseCode();
                c.disconnect();
            } else if ("Hyperbrowser".equals(prov)) {
                String key = getProviderKey(ctx, ENGINE_HYPERBROWSER);
                HttpURLConnection c = (HttpURLConnection) new URL("https://api.hyperbrowser.ai/api/session/" + sid + "/stop").openConnection();
                c.setRequestMethod("PUT");
                c.setConnectTimeout(8000);
                c.setReadTimeout(8000);
                c.setRequestProperty("x-api-key", key);
                c.getResponseCode();
                c.disconnect();
            }
            return "Released " + prov + " session " + sid + ".";
        } catch (Throwable t) {
            return "Cleared local session state (" + t.getMessage() + ").";
        }
    }

    public static String describeProviders(Context ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("Active Engine: ").append(ENGINE_NAMES[getEngineMode(ctx)]).append('\n');
        sb.append("Desktop Mode: ").append(isDesktopMode(ctx) ? "ON" : "OFF").append('\n');
        sb.append("- Built-In Agent Browser: Ready (Unlimited $0, Desktop Mode, Multi-Tab)\n");
        sb.append("- Cloudflare Cloud Browser (auragram-hub): Ready (Zero-key, 10 min/day free: screenshot/pdf/scrape/links/json/markdown)\n");
        sb.append("- Kernel Cloud Chrome: ").append(TextUtils.isEmpty(getProviderKey(ctx, ENGINE_KERNEL)) ? "Not configured (~$5/mo renewing free)" : "Configured").append('\n');
        sb.append("- Steel.dev Cloud Chrome: ").append((TextUtils.isEmpty(getProviderKey(ctx, ENGINE_STEEL)) && TextUtils.isEmpty(getSelfHostedSteelUrl(ctx))) ? "Not configured ($30 free credit or self-hosted)" : "Configured").append('\n');
        sb.append("- Hyperbrowser Cloud Chrome: ").append(TextUtils.isEmpty(getProviderKey(ctx, ENGINE_HYPERBROWSER)) ? "Not configured (5,000 free credits)" : "Configured");
        return sb.toString();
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
    }
}
