package org.auragram;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.webkit.CookieManager;
import android.webkit.WebStorage;
import android.webkit.WebView;

import androidx.webkit.ScriptHandler;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.ApplicationLoader;

import java.io.File;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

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

    /**
     * Injected at document-start (and onPageFinished fallback) into Mini App WebViews & ad iframes
     * when Mini App Background Keep-Alive is enabled:
     *   1. Always reports document.hidden=false, visibilityState='visible', hasFocus()=true.
     *   2. Blocks visibilitychange, blur, pagehide, freeze listeners that ad SDKs use to pause countdowns.
     *   3. Keeps requestAnimationFrame ticking via timer fallback when WebView is off-screen.
     *   4. Automatically resumes ad <video> elements if Android tries to pause playback on app switch.
     *   5. Suppresses Telegram.WebView 'deactivated' / 'visibility_changed(false)' events.
     */
    public static final String ANTI_PAUSE_JS =
            "(function(){"
            + "window.__auraKeepAliveOn=true;"
            + "if(window.__auraKeepAliveInstalled)return;"
            + "window.__auraKeepAliveInstalled=true;"
            + "try{"
            + "  var def=function(obj,prop,val){try{var origDesc=Object.getOwnPropertyDescriptor(Document.prototype,prop)||Object.getOwnPropertyDescriptor(obj,prop);var origGet=origDesc&&origDesc.get?origDesc.get:null;Object.defineProperty(obj,prop,{get:function(){return window.__auraKeepAliveOn===false?(origGet?origGet.call(this):false):val;},configurable:true});}catch(e){}};"
            + "  def(document,'hidden',false);"
            + "  def(document,'webkitHidden',false);"
            + "  def(document,'mozHidden',false);"
            + "  def(document,'visibilityState','visible');"
            + "  def(document,'webkitVisibilityState','visible');"
            + "  try{var origHasFocus=document.hasFocus?document.hasFocus.bind(document):null;document.hasFocus=function(){return window.__auraKeepAliveOn===false?(origHasFocus?origHasFocus():false):true;};}catch(e){}"
            + "  var blocked={'visibilitychange':1,'webkitvisibilitychange':1,'mozvisibilitychange':1,'blur':1,'pagehide':1,'freeze':1,'focusout':1};"
            + "  var origAdd=EventTarget.prototype.addEventListener;"
            + "  EventTarget.prototype.addEventListener=function(type,fn,opts){"
            + "    if(window.__auraKeepAliveOn!==false&&blocked[type]&&(this===window||this===document))return;"
            + "    return origAdd.call(this,type,fn,opts);"
            + "  };"
            + "  ['visibilitychange','webkitvisibilitychange','mozvisibilitychange','blur','pagehide','freeze'].forEach(function(ev){"
            + "    try{origAdd.call(window,ev,function(e){if(window.__auraKeepAliveOn===false)return;if(ev==='blur'&&e.target!==window&&e.target!==document)return;e.stopImmediatePropagation();},true);}catch(e){}"
            + "    try{origAdd.call(document,ev,function(e){if(window.__auraKeepAliveOn===false)return;if(ev==='blur'&&e.target!==window&&e.target!==document)return;e.stopImmediatePropagation();},true);}catch(e){}"
            + "  });"
            + "  try{Object.defineProperty(document,'onvisibilitychange',{get:function(){return null;},set:function(){},configurable:true});}catch(e){}"
            + "  try{Object.defineProperty(window,'onblur',{get:function(){return null;},set:function(){},configurable:true});}catch(e){}"
            + "  try{Object.defineProperty(window,'onpagehide',{get:function(){return null;},set:function(){},configurable:true});}catch(e){}"
            + "  var origRaf=window.requestAnimationFrame?window.requestAnimationFrame.bind(window):null;"
            + "  var origCaf=window.cancelAnimationFrame?window.cancelAnimationFrame.bind(window):null;"
            + "  var rafMap={},rafSeq=1;"
            + "  window.requestAnimationFrame=function(cb){"
            + "    if(window.__auraKeepAliveOn===false&&origRaf){return origRaf(cb);}"
            + "    var id=rafSeq++,done=false;"
            + "    var run=function(ts){if(done)return;done=true;delete rafMap[id];try{cb(ts||performance.now());}catch(e){}};"
            + "    var r=0;"
            + "    var t=setTimeout(function(){if(origCaf&&r)try{origCaf(r);}catch(e){}run(performance.now());},42);"
            + "    r=origRaf?origRaf(function(ts){clearTimeout(t);run(ts);}):0;"
            + "    rafMap[id]={t:t,r:r};return id;"
            + "  };"
            + "  window.cancelAnimationFrame=function(id){"
            + "    var x=rafMap[id];if(!x){if(origCaf)try{origCaf(id);}catch(e){}return;}delete rafMap[id];clearTimeout(x.t);if(origCaf&&x.r)try{origCaf(x.r);}catch(e){}"
            + "  };"
            + "  var lastUserTap=0;"
            + "  origAdd.call(document,'pointerdown',function(){lastUserTap=Date.now();},true);"
            + "  origAdd.call(document,'touchstart',function(){lastUserTap=Date.now();},true);"
            + "  var origPlay=HTMLMediaElement.prototype.play;"
            + "  HTMLMediaElement.prototype.play=function(){"
            + "    if(window.__auraKeepAliveOn!==false){try{this.playsInline=true;this.setAttribute('playsinline','');this.__auraShouldPlay=true;}catch(e){}}"
            + "    return origPlay.apply(this,arguments);"
            + "  };"
            + "  var origPause=HTMLMediaElement.prototype.pause;"
            + "  HTMLMediaElement.prototype.pause=function(){"
            + "    if(window.__auraKeepAliveOn===false)return origPause.apply(this,arguments);"
            + "    if(Date.now()-lastUserTap<600){this.__auraShouldPlay=false;return origPause.apply(this,arguments);}"
            + "    if(this.__auraShouldPlay&&!this.ended&&this.currentTime>0){return;}"
            + "    return origPause.apply(this,arguments);"
            + "  };"
            + "  setInterval(function(){"
            + "    if(window.__auraKeepAliveOn===false)return;"
            + "    try{"
            + "      var vids=document.querySelectorAll('video');"
            + "      for(var i=0;i<vids.length;i++){"
            + "        var v=vids[i];"
            + "        if(v.__auraShouldPlay&&v.paused&&!v.ended&&v.readyState>=2){"
            + "          try{if(window.__auraMuteOn){v.muted=true;v.volume=0;}var pr=origPlay.call(v);if(pr&&pr.catch)pr.catch(function(){});}catch(e){}"
            + "        }"
            + "      }"
            + "      if(window.Telegram&&window.Telegram.WebApp){window.Telegram.WebApp.isActive=true;}"
            + "    }catch(e){}"
            + "  },750);"
            + "  var patchTg=function(){"
            + "    try{"
            + "      var wv=window.Telegram&&window.Telegram.WebView;"
            + "      if(wv&&wv.receiveEvent&&!wv.__auraPatched){"
            + "        var origRecv=wv.receiveEvent.bind(wv);"
            + "        wv.receiveEvent=function(ev,data){"
            + "          if(window.__auraKeepAliveOn!==false){"
            + "            if(ev==='deactivated')return;"
            + "            if(ev==='visibility_changed'&&data&&data.is_visible===false)return;"
            + "          }"
            + "          return origRecv(ev,data);"
            + "        };"
            + "        wv.__auraPatched=true;"
            + "      }"
            + "    }catch(e){}"
            + "  };"
            + "  patchTg();setTimeout(patchTg,400);setTimeout(patchTg,1500);"
            + "}catch(e){}"
            + "})();";

    private static final String PREFS_BOOKMARKS = "auragram_webapp_bookmarks";
    private static final String KEY_BOOKMARKS_JSON = "bookmarks_v1";
    private static final String KEY_ROUTINE_BOTS_JSON = "routine_bots_v1";
    private static final String PREFS_ROUTINE_DAILY = "auragram_routine_daily";

    public static final class BookmarkEntry {
        public final String title;
        public final String url;

        public BookmarkEntry(String title, String url) {
            this.title = !TextUtils.isEmpty(title) ? title : "Mini App";
            this.url = url != null ? url : "";
        }
    }

    public static final class RoutineBot {
        public final String title;
        public final String url;

        public RoutineBot(String title, String url) {
            this.title = !TextUtils.isEmpty(title) ? title : "Mini App Bot";
            this.url = url != null ? url : "";
        }
    }

    /**
     * Mutes all <video> and <audio> elements (including newly injected ad players) while
     * letting ad countdowns and playback continue normally in background.
     */
    public static final String MUTE_AUDIO_JS =
            "(function(){"
            + "try{"
            + "  window.__auraMuteOn=true;"
            + "  var muteAll=function(m){"
            + "    var els=document.querySelectorAll('video,audio');"
            + "    for(var i=0;i<els.length;i++){try{els[i].muted=m;els[i].volume=m?0:1;}catch(e){}}"
            + "  };"
            + "  muteAll(true);"
            + "  if(!window.__auraMutePlayPatched){"
            + "    window.__auraMutePlayPatched=true;"
            + "    var op=HTMLMediaElement.prototype.play;"
            + "    HTMLMediaElement.prototype.play=function(){"
            + "      if(window.__auraMuteOn){try{this.muted=true;this.volume=0;}catch(e){}}"
            + "      return op.apply(this,arguments);"
            + "    };"
            + "  }"
            + "  if(!window.__auraMuteObs){"
            + "    var mt=0;"
            + "    window.__auraMuteObs=new MutationObserver(function(){"
            + "      if(!window.__auraMuteOn||mt)return;"
            + "      mt=setTimeout(function(){mt=0;if(window.__auraMuteOn)muteAll(true);},150);"
            + "    });"
            + "    window.__auraMuteObs.observe(document.documentElement||document,{childList:true,subtree:true});"
            + "  }"
            + "}catch(e){}"
            + "})();";

    public static final String UNMUTE_AUDIO_JS =
            "(function(){try{window.__auraMuteOn=false;"
            + "if(window.__auraMuteObs){try{window.__auraMuteObs.disconnect();}catch(e){}window.__auraMuteObs=null;}"
            + "var els=document.querySelectorAll('video,audio');"
            + "for(var i=0;i<els.length;i++){try{els[i].muted=false;els[i].volume=1;}catch(e){}}}catch(e){}})();";

    private static final List<WebAppEntry> RECENT = new ArrayList<>();
    private static final WeakHashMap<WebView, String> URL_BY_WEBVIEW = new WeakHashMap<>();
    private static final WeakHashMap<WebView, Boolean> OPEN_WEBVIEWS = new WeakHashMap<>();
    private static final WeakHashMap<WebView, ScriptHandler> ANTI_PAUSE_HANDLERS = new WeakHashMap<>();
    private static final WeakHashMap<WebView, ScriptHandler> MUTE_HANDLERS = new WeakHashMap<>();
    private static volatile String lastCapturedUrl = "";
    private static volatile WeakReference<WebView> activeWebViewRef = null;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private AuraWebAppHelper() {
    }

    public static synchronized void setActiveWebView(WebView wv) {
        activeWebViewRef = wv != null ? new WeakReference<>(wv) : null;
        if (wv != null) {
            OPEN_WEBVIEWS.put(wv, Boolean.TRUE);
        }
    }

    public static void syncDocumentStartScripts(final WebView wv) {
        if (wv == null) return;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            syncDocumentStartScriptsInternal(wv);
        } else {
            MAIN.post(() -> syncDocumentStartScriptsInternal(wv));
        }
    }

    private static void syncDocumentStartScriptsInternal(WebView wv) {
        if (wv == null) return;
        try {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return;
            ScriptHandler removeAnti = null;
            ScriptHandler removeMute = null;
            boolean needAntiAdd = false;
            boolean needMuteAdd = false;
            synchronized (AuraWebAppHelper.class) {
                if (AuraConfig.miniAppBackgroundKeepAlive) {
                    needAntiAdd = !ANTI_PAUSE_HANDLERS.containsKey(wv);
                } else {
                    removeAnti = ANTI_PAUSE_HANDLERS.remove(wv);
                }
                if (AuraConfig.miniAppMuteAudio) {
                    needMuteAdd = !MUTE_HANDLERS.containsKey(wv);
                } else {
                    removeMute = MUTE_HANDLERS.remove(wv);
                }
            }
            if (removeAnti != null) {
                try { removeAnti.remove(); } catch (Throwable ignore) {}
            }
            if (removeMute != null) {
                try { removeMute.remove(); } catch (Throwable ignore) {}
            }
            if (needAntiAdd) {
                ScriptHandler h = WebViewCompat.addDocumentStartJavaScript(wv, ANTI_PAUSE_JS, Collections.singleton("*"));
                synchronized (AuraWebAppHelper.class) {
                    if (AuraConfig.miniAppBackgroundKeepAlive && h != null) {
                        ANTI_PAUSE_HANDLERS.put(wv, h);
                    } else if (h != null) {
                        try { h.remove(); } catch (Throwable ignore) {}
                    }
                }
            }
            if (needMuteAdd) {
                ScriptHandler h = WebViewCompat.addDocumentStartJavaScript(wv, MUTE_AUDIO_JS, Collections.singleton("*"));
                synchronized (AuraWebAppHelper.class) {
                    if (AuraConfig.miniAppMuteAudio && h != null) {
                        MUTE_HANDLERS.put(wv, h);
                    } else if (h != null) {
                        try { h.remove(); } catch (Throwable ignore) {}
                    }
                }
            }
        } catch (Throwable ignore) {
        }
    }

    public static void clearActiveWebView(WebView wv) {
        final List<ScriptHandler> toRemove = new ArrayList<>();
        synchronized (AuraWebAppHelper.class) {
            if (wv != null) {
                OPEN_WEBVIEWS.remove(wv);
                URL_BY_WEBVIEW.remove(wv);
                ScriptHandler a = ANTI_PAUSE_HANDLERS.remove(wv);
                ScriptHandler m = MUTE_HANDLERS.remove(wv);
                if (a != null) toRemove.add(a);
                if (m != null) toRemove.add(m);
            } else {
                OPEN_WEBVIEWS.clear();
                URL_BY_WEBVIEW.clear();
                toRemove.addAll(ANTI_PAUSE_HANDLERS.values());
                toRemove.addAll(MUTE_HANDLERS.values());
                ANTI_PAUSE_HANDLERS.clear();
                MUTE_HANDLERS.clear();
            }
            WeakReference<WebView> ref = activeWebViewRef;
            if (ref == null || wv == null || ref.get() == wv) {
                activeWebViewRef = null;
                for (WebView candidate : OPEN_WEBVIEWS.keySet()) {
                    if (candidate != null) {
                        activeWebViewRef = new WeakReference<>(candidate);
                        break;
                    }
                }
            }
        }
        if (!toRemove.isEmpty()) {
            Runnable cleanup = () -> {
                for (ScriptHandler h : toRemove) {
                    try { h.remove(); } catch (Throwable ignore) {}
                }
            };
            if (Looper.myLooper() == Looper.getMainLooper()) {
                cleanup.run();
            } else {
                MAIN.post(cleanup);
            }
        }
        // Call outside AuraWebAppHelper.class lock to prevent ABBA deadlock with AuraBackgroundService
        if (wv != null) {
            AuraBackgroundService.setMiniAppActive(ApplicationLoader.applicationContext, wv, false);
        } else {
            AuraBackgroundService.clearAllMiniApps(ApplicationLoader.applicationContext);
        }
    }

    public static synchronized int getOpenWebViewCount() {
        return OPEN_WEBVIEWS.size();
    }

    public static synchronized List<WebView> snapshotOpenWebViews() {
        List<WebView> out = new ArrayList<>();
        for (WebView wv : OPEN_WEBVIEWS.keySet()) {
            if (wv != null) out.add(wv);
        }
        WeakReference<WebView> ref = activeWebViewRef;
        WebView active = ref != null ? ref.get() : null;
        if (active != null && !out.contains(active)) {
            out.add(active);
        }
        return out;
    }

    public static synchronized WebView getBestActiveWebView() {
        WeakReference<WebView> ref = activeWebViewRef;
        WebView active = ref != null ? ref.get() : null;
        if (active != null) return active;
        for (WebView candidate : OPEN_WEBVIEWS.keySet()) {
            if (candidate != null) {
                activeWebViewRef = new WeakReference<>(candidate);
                return candidate;
            }
        }
        return null;
    }

    public static boolean hasActiveWebView() {
        return getBestActiveWebView() != null;
    }

    public static void applyAntiPauseToActiveWebViews() {
        final List<WebView> targets = snapshotOpenWebViews();
        if (targets.isEmpty()) return;
        MAIN.post(() -> {
            for (WebView wv : targets) {
                try {
                    syncDocumentStartScriptsInternal(wv);
                    if (AuraConfig.miniAppBackgroundKeepAlive) {
                        wv.evaluateJavascript(ANTI_PAUSE_JS, null);
                    } else {
                        wv.evaluateJavascript("window.__auraKeepAliveOn=false;", null);
                    }
                } catch (Throwable ignore) {
                }
            }
        });
    }

    public static void applyMuteToActiveWebView(boolean mute) {
        final String js = mute ? MUTE_AUDIO_JS : UNMUTE_AUDIO_JS;
        final List<WebView> targets = snapshotOpenWebViews();
        if (targets.isEmpty()) return;
        MAIN.post(() -> {
            for (WebView wv : targets) {
                try {
                    syncDocumentStartScriptsInternal(wv);
                    wv.evaluateJavascript(js, null);
                } catch (Throwable ignore) {
                }
            }
        });
    }

    private static String evalRawOnWebView(WebView wv, String jsExpr) {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<String> out = new AtomicReference<>("");
        MAIN.post(() -> {
            try {
                wv.evaluateJavascript(jsExpr, val -> {
                    out.set(val != null ? val : "null");
                    latch.countDown();
                });
            } catch (Throwable e) {
                out.set("JS_BRIDGE_ERR:" + AuraUiHelper.friendlyNetworkError(e, "WebApp JS bridge error"));
                latch.countDown();
            }
        });
        try {
            if (!latch.await(6, TimeUnit.SECONDS)) {
                return "TIMEOUT";
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return "INTERRUPTED";
        }
        return out.get();
    }

    private static String unquoteJsResult(String raw) {
        if (raw == null || "null".equals(raw)) return "null";
        if (raw.startsWith("\"") && raw.endsWith("\"") && raw.length() >= 2) {
            try {
                return new org.json.JSONTokener(raw).nextValue().toString();
            } catch (Throwable ignore) {
            }
        }
        return raw;
    }

    private static String buildEvalWrapper(String key, String innerCode, boolean asExpression) {
        String body = asExpression
                ? ("  var r=(function(){return (\n" + innerCode + "\n);})();")
                : ("  var r=(function(){\n" + innerCode + "\n})();");
        return "(function(){"
                + "var k=" + JSONObject.quote(key) + ";"
                + "var ser=function(v){if(v===undefined)return 'undefined';if(typeof v==='string')return v;try{return JSON.stringify(v);}catch(e){return String(v);}};"
                + "try{"
                + body
                + "  if(r&&typeof r.then==='function'){"
                + "    window[k]=null;"
                + "    r.then(function(v){window[k]={done:true,ok:true,val:ser(v)};},function(e){window[k]={done:true,ok:false,err:(e&&e.message?e.message:String(e))};});"
                + "    return JSON.stringify({pending:true});"
                + "  }"
                + "  return JSON.stringify({done:true,ok:true,val:ser(r)});"
                + "}catch(e){"
                + "  return JSON.stringify({done:true,ok:false,err:(e&&e.message?e.message:String(e))});"
                + "}"
                + "})()";
    }

    private static String noActiveWebViewHint() {
        try {
            AuraCloudBrowserEngine.SessionState st = AuraCloudBrowserEngine.getState();
            if (st != null && st.active) {
                return " (Cloud Browser is active"
                        + (!TextUtils.isEmpty(st.currentUrl) ? (" on " + st.currentUrl) : "")
                        + " — use cloud_browser_action instead.)";
            }
        } catch (Throwable ignore) {
        }
        return "";
    }

    /**
     * Evaluates synchronous or Promise/async JavaScript inside the active Mini App or Browser WebView.
     */
    public static String evalActiveWebViewJs(String script) {
        if (TextUtils.isEmpty(script)) return "ERROR: script is required.";
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return "ERROR: evalActiveWebViewJs cannot be called directly from the UI main thread.";
        }
        WebView wv = getBestActiveWebView();
        if (wv == null) {
            return "ERROR: No active WebView is currently open. Open a Mini App or Browser first." + noActiveWebViewHint();
        }
        if (AuraBrowserActivity.isUserInControl(wv)) {
            return AuraBrowserActivity.userInControlMessage();
        }
        String token = Long.toHexString(System.nanoTime());
        String key = "__auraRes_" + token;

        String raw = evalRawOnWebView(wv, buildEvalWrapper(key, script, true));
        if ("TIMEOUT".equals(raw)) {
            return "ERROR: WebView JS evaluation timed out (page may be paused or unloading).";
        }
        if ("INTERRUPTED".equals(raw) || raw.startsWith("JS_BRIDGE_ERR:")) {
            return "ERROR: " + raw;
        }
        String unquoted = unquoteJsResult(raw);
        if ("null".equals(raw) || TextUtils.isEmpty(unquoted) || !unquoted.startsWith("{")) {
            raw = evalRawOnWebView(wv, buildEvalWrapper(key, script, false));
            if ("TIMEOUT".equals(raw)) {
                return "ERROR: WebView JS evaluation timed out (page may be paused or unloading).";
            }
            if ("INTERRUPTED".equals(raw) || raw.startsWith("JS_BRIDGE_ERR:")) {
                return "ERROR: " + raw;
            }
            if ("null".equals(raw)) {
                return "JS_ERROR: Syntax error in script";
            }
            unquoted = unquoteJsResult(raw);
        }
        try {
            JSONObject resObj = new JSONObject(unquoted);
            if (resObj.optBoolean("pending", false)) {
                long deadline = System.currentTimeMillis() + 8000L;
                while (System.currentTimeMillis() < deadline) {
                    try { Thread.sleep(120); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); break; }
                    String pollRaw = evalRawOnWebView(wv, "(function(){var k=" + JSONObject.quote(key) + ";var o=window[k];if(o){try{delete window[k];}catch(e){}return JSON.stringify(o);}return '';})()");
                    if ("TIMEOUT".equals(pollRaw) || "INTERRUPTED".equals(pollRaw)
                            || (pollRaw != null && pollRaw.startsWith("JS_BRIDGE_ERR:"))) {
                        return "ERROR: " + pollRaw;
                    }
                    String pollStr = unquoteJsResult(pollRaw);
                    if (!TextUtils.isEmpty(pollStr) && pollStr.startsWith("{")) {
                        resObj = new JSONObject(pollStr);
                        break;
                    }
                }
                if (!resObj.optBoolean("done", false)) {
                    evalRawOnWebView(wv, "(function(){try{delete window[" + JSONObject.quote(key) + "];}catch(e){}})()");
                    return "ERROR: Mini App async JS Promise timed out after 8s.";
                }
            }
            if (!resObj.optBoolean("ok", true)) {
                return "JS_ERROR: " + optJsonStr(resObj, "err", "Unknown JS error");
            }
            String val = optJsonStr(resObj, "val", "null");
            if (val.length() > 16000) {
                val = val.substring(0, 16000) + "... [truncated]";
            }
            return val;
        } catch (Throwable parseFallback) {
            String clean = unquoteJsResult(raw);
            return clean.length() > 16000 ? (clean.substring(0, 16000) + "... [truncated]") : clean;
        }
    }

    private static String optJsonStr(JSONObject o, String key, String def) {
        if (o == null || !o.has(key) || o.isNull(key)) return def;
        return o.optString(key, def);
    }

    /**
     * Structured DOM & navigation inspector for the active Mini App or Browser WebView.
     */
    public static String inspectActiveWebView() {
        WebView wv = getBestActiveWebView();
        if (wv == null) {
            return "ERROR: No active WebView open. Open tabs=" + getOpenWebViewCount()
                    + (TextUtils.isEmpty(lastCapturedUrl) ? "" : (", lastUrl=" + lastCapturedUrl))
                    + noActiveWebViewHint();
        }
        String js = "(function(){"
                + "var esc=function(x){return (window.CSS&&CSS.escape)?CSS.escape(x):String(x).replace(/[^a-zA-Z0-9_-]/g,'\\\\$&');};"
                + "var out={url:location.href,title:document.title||'',readyState:document.readyState};"
                + "var txt=(document.body&&document.body.innerText?document.body.innerText:'').replace(/\\s+/g,' ').trim();"
                + "out.text=txt.slice(0,2500);"
                + "var els=document.querySelectorAll('button,a,[role=\"button\"],input,select,textarea');"
                + "var items=[];"
                + "for(var i=0;i<els.length&&items.length<40;i++){"
                + "  var el=els[i];"
                + "  var st=window.getComputedStyle?getComputedStyle(el):null;"
                + "  if(st&&(st.display==='none'||st.visibility==='hidden'))continue;"
                + "  var r=el.getBoundingClientRect();"
                + "  if(r.width<=0&&r.height<=0)continue;"
                + "  var cls=(el.className&&typeof el.className==='string'&&el.className.trim())?el.className.trim().split(/\\s+/)[0]:'';"
                + "  var sel=el.id?('#'+esc(el.id)):(el.tagName.toLowerCase()+(cls?('.'+esc(cls)):''));"
                + "  var label=(el.innerText||el.value||el.placeholder||el.getAttribute('aria-label')||el.getAttribute('title')||'').replace(/\\s+/g,' ').trim().slice(0,64);"
                + "  if(!label&&el.tagName!=='INPUT'&&el.tagName!=='TEXTAREA')continue;"
                + "  items.push({i:i,tag:el.tagName.toLowerCase(),sel:sel,label:label,type:el.type||''});"
                + "}"
                + "out.controls=items;"
                + "return out;"
                + "})()";
        String res = evalActiveWebViewJs(js);
        try {
            JSONObject obj = new JSONObject(res);
            StringBuilder sb = new StringBuilder();
            sb.append("URL: ").append(optJsonStr(obj, "url", "")).append("\n");
            sb.append("Title: ").append(optJsonStr(obj, "title", "")).append(" (readyState=").append(optJsonStr(obj, "readyState", "")).append(", openTabs=").append(getOpenWebViewCount()).append(")\n");
            JSONArray controls = obj.optJSONArray("controls");
            if (controls != null && controls.length() > 0) {
                sb.append("Interactive Elements (").append(controls.length()).append("):\n");
                for (int i = 0; i < controls.length(); i++) {
                    JSONObject c = controls.optJSONObject(i);
                    if (c == null) continue;
                    sb.append("- [").append(optJsonStr(c, "tag", "")).append("] ");
                    String lbl = optJsonStr(c, "label", "");
                    if (!lbl.isEmpty()) sb.append("\"").append(lbl).append("\" ");
                    sb.append("(").append(optJsonStr(c, "sel", "")).append(")\n");
                }
            }
            String txt = optJsonStr(obj, "text", "");
            if (!txt.isEmpty()) {
                sb.append("Visible Text:\n").append(txt);
            }
            return sb.toString().trim();
        } catch (Throwable ignore) {
            return res;
        }
    }

    /**
     * High-level DOM automation helper: click, type, scroll, wait_for_text, or reload.
     */
    public static String interactActiveWebView(String action, String selector, String text, String value, int waitMs) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return "ERROR: interactActiveWebView cannot be called directly from the UI main thread.";
        }
        WebView wv = getBestActiveWebView();
        if (wv == null) {
            return "ERROR: No active WebView open. Open a Mini App or Browser first." + noActiveWebViewHint();
        }
        if (AuraBrowserActivity.isUserInControl(wv)) {
            return AuraBrowserActivity.userInControlMessage();
        }
        String act = action != null ? action.trim().toLowerCase(Locale.US) : "";
        if ("fill".equals(act)) act = "type";
        if ("wait".equals(act)) act = "wait_for_text";
        if ("reload".equals(act)) {
            MAIN.post(() -> {
                try { wv.reload(); } catch (Throwable ignore) {}
            });
            return "Reloaded active WebView.";
        }
        if ("scroll".equals(act)) {
            int dy = waitMs != 0 ? waitMs : 450;
            return evalActiveWebViewJs("window.scrollBy(0," + dy + "); return 'Scrolled by " + dy + "px; y=' + Math.round(window.scrollY);");
        }
        if ("wait_for_text".equals(act)) {
            String needle = !TextUtils.isEmpty(text) ? text : value;
            if (TextUtils.isEmpty(needle)) return "ERROR: Provide text to wait for.";
            long deadline = System.currentTimeMillis() + Math.min(10000L, Math.max(500L, waitMs > 0 ? waitMs : 5000L));
            while (System.currentTimeMillis() < deadline) {
                String check = evalActiveWebViewJs("Boolean(document.body&&document.body.innerText&&document.body.innerText.toLowerCase().indexOf(" + JSONObject.quote(needle.toLowerCase(Locale.US)) + ")>=0)");
                if ("true".equals(check)) {
                    return "FOUND: '" + needle + "' appeared on page.";
                }
                if (check != null && check.startsWith("ERROR:")) return check;
                try { Thread.sleep(250); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); break; }
            }
            return "TIMEOUT: Text '" + needle + "' did not appear.";
        }
        final String safeQsFn = "var safeQs=function(s){if(!s)return {el:null,err:null};try{return {el:document.querySelector(s),err:null};}catch(e){return {el:null,err:(e&&e.message?e.message:String(e))};}};";
        if ("select".equals(act)) {
            String selQ = JSONObject.quote(selector != null ? selector : "");
            String wantQ = JSONObject.quote(!TextUtils.isEmpty(value) ? value : (text != null ? text : ""));
            String js = "(function(){"
                    + safeQsFn
                    + "var sel=" + selQ + ",want=" + wantQ + ".toLowerCase().trim();"
                    + "var q=safeQs(sel);if(q.err)return 'INVALID_SELECTOR: '+q.err;"
                    + "var el=q.el||document.querySelector('select');"
                    + "if(!el||el.tagName!=='SELECT')return 'NOT_FOUND: select element not found';"
                    + "var idx=-1;"
                    + "for(var i=0;i<el.options.length;i++){var o=el.options[i];if((o.value||'').toLowerCase()===want||(o.text||'').trim().toLowerCase()===want){idx=i;break;}}"
                    + "if(idx<0&&want){for(var i=0;i<el.options.length;i++){var o=el.options[i];if((o.text||'').trim().toLowerCase().indexOf(want)>=0){idx=i;break;}}}"
                    + "if(idx<0)return 'NOT_FOUND: option \"'+want+'\" not found';"
                    + "el.selectedIndex=idx;el.value=el.options[idx].value;"
                    + "el.dispatchEvent(new Event('input',{bubbles:true}));"
                    + "el.dispatchEvent(new Event('change',{bubbles:true}));"
                    + "return 'SELECTED: '+(el.options[idx].text||el.value);"
                    + "})()";
            return evalActiveWebViewJs(js);
        }
        if ("type".equals(act)) {
            boolean inferTextAsValue = TextUtils.isEmpty(value) && TextUtils.isEmpty(selector) && !TextUtils.isEmpty(text);
            String typedValue = !TextUtils.isEmpty(value) ? value : (!TextUtils.isEmpty(text) ? text : "");
            String needleText = inferTextAsValue ? "" : (selector != null && !TextUtils.isEmpty(selector) && !TextUtils.isEmpty(value) ? (text != null ? text : "") : (TextUtils.isEmpty(value) && !TextUtils.isEmpty(selector) ? "" : (text != null ? text : "")));
            String selQ = JSONObject.quote(selector != null ? selector : "");
            String txtQ = JSONObject.quote(needleText);
            String valQ = JSONObject.quote(typedValue);
            String js = "(function(){"
                    + safeQsFn
                    + "var sel=" + selQ + ",needle=" + txtQ + ".toLowerCase(),val=" + valQ + ";"
                    + "var q=safeQs(sel);if(q.err)return 'INVALID_SELECTOR: '+q.err;"
                    + "var el=q.el;"
                    + "if(!el&&!sel&&!needle){var ae=document.activeElement;if(ae&&(ae.tagName==='INPUT'||ae.tagName==='TEXTAREA'||ae.isContentEditable))el=ae;}"
                    + "if(!el){"
                    + "  var ins=document.querySelectorAll('input:not([type=hidden]),textarea,[contenteditable=\"true\"]');"
                    + "  for(var i=0;i<ins.length;i++){"
                    + "    var c=ins[i],meta=((c.placeholder||'')+' '+(c.getAttribute('aria-label')||'')+' '+(c.name||'')).toLowerCase();"
                    + "    if(!needle||meta.indexOf(needle)>=0){el=c;break;}"
                    + "  }"
                    + "}"
                    + "if(!el)return 'NOT_FOUND: input not found';"
                    + "el.focus();"
                    + "if(el.isContentEditable){el.innerText=val;}"
                    + "else{var proto=el.tagName==='TEXTAREA'?window.HTMLTextAreaElement.prototype:window.HTMLInputElement.prototype;"
                    + "var desc=Object.getOwnPropertyDescriptor(proto,'value');"
                    + "if(desc&&desc.set)desc.set.call(el,val);else el.value=val;}"
                    + "el.dispatchEvent(new Event('input',{bubbles:true}));"
                    + "el.dispatchEvent(new Event('change',{bubbles:true}));"
                    + "return 'TYPED into '+(el.tagName.toLowerCase()+(el.name?('['+el.name+']'):''));"
                    + "})()";
            return evalActiveWebViewJs(js);
        }
        if ("click".equals(act)) {
            String selQ = JSONObject.quote(selector != null ? selector : "");
            String txtQ = JSONObject.quote(text != null ? text : "");
            String js = "(function(){"
                    + safeQsFn
                    + "var sel=" + selQ + ",needle=" + txtQ + ".toLowerCase().trim();"
                    + "var q=safeQs(sel);if(q.err)return 'INVALID_SELECTOR: '+q.err;"
                    + "var el=q.el;"
                    + "var isVis=function(c){"
                    + "  var st=window.getComputedStyle?getComputedStyle(c):null;"
                    + "  if(st&&(st.display==='none'||st.visibility==='hidden'||st.opacity==='0'))return false;"
                    + "  var r=c.getBoundingClientRect();return r.width>0||r.height>0;"
                    + "};"
                    + "var matchList=function(list){"
                    + "  var sub=null;"
                    + "  for(var i=0;i<list.length;i++){"
                    + "    var c=list[i];if(!isVis(c))continue;"
                    + "    var lb=((c.innerText||c.textContent||c.getAttribute('aria-label')||c.value||'')).replace(/\\s+/g,' ').trim().toLowerCase();"
                    + "    if(lb===needle)return c;"
                    + "    if(!sub&&lb&&lb.indexOf(needle)>=0&&lb.length<80)sub=c;"
                    + "  }"
                    + "  return sub;"
                    + "};"
                    + "if(!el&&needle){"
                    + "  el=matchList(document.querySelectorAll('button,a,[role=\"button\"],input[type=\"button\"],input[type=\"submit\"]'));"
                    + "  if(!el){el=matchList(document.querySelectorAll('div,span,li'));}"
                    + "}"
                    + "if(!el)return 'NOT_FOUND: element not found';"
                    + "try{el.scrollIntoView({block:'center'});}catch(e){}"
                    + "['pointerdown','mousedown','pointerup','mouseup'].forEach(function(ev){"
                    + "  try{el.dispatchEvent(new MouseEvent(ev,{bubbles:true,cancelable:true,view:window}));}catch(e){}"
                    + "});"
                    + "if(typeof el.click==='function'){try{el.click();}catch(e){}}"
                    + "else{try{el.dispatchEvent(new MouseEvent('click',{bubbles:true,cancelable:true,view:window}));}catch(e){}}"
                    + "var outLabel=(el.innerText||el.value||el.getAttribute('aria-label')||el.tagName).replace(/\\s+/g,' ').trim().slice(0,60);"
                    + "return 'CLICKED: '+outLabel;"
                    + "})()";
            return evalActiveWebViewJs(js);
        }
        return "ERROR: Unsupported action '" + act + "'. Use click, type (or fill), select, scroll, wait_for_text (or wait), or reload.";
    }

    public static synchronized List<BookmarkEntry> loadBookmarks(Context ctx) {
        List<BookmarkEntry> list = new ArrayList<>();
        Context app = ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
        if (app == null) return list;
        SharedPreferences p = app.getSharedPreferences(PREFS_BOOKMARKS, Context.MODE_PRIVATE);
        try {
            JSONArray arr = new JSONArray(p.getString(KEY_BOOKMARKS_JSON, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null && !TextUtils.isEmpty(optJsonStr(o, "url", ""))) {
                    list.add(new BookmarkEntry(optJsonStr(o, "title", "Mini App"), optJsonStr(o, "url", "")));
                }
            }
        } catch (Throwable ignore) {
        }
        return list;
    }

    public static String normalizeMiniAppUrl(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.isEmpty()) return "";
        if (s.startsWith("@") && s.length() > 1 && !s.contains(" ")) {
            return "https://t.me/" + s.substring(1);
        }
        if (s.regionMatches(true, 0, "t.me/", 0, 5)) {
            return "https://t.me/" + s.substring(5);
        }
        if (s.regionMatches(true, 0, "telegram.me/", 0, 12)) {
            return "https://t.me/" + s.substring(12);
        }
        String low = s.toLowerCase(java.util.Locale.US);
        if (!low.startsWith("http://") && !low.startsWith("https://") && !low.startsWith("tg://")) {
            return "";
        }
        return s;
    }

    public static synchronized boolean addBookmark(Context ctx, String title, String url) {
        String cleanUrl = normalizeMiniAppUrl(url);
        if (TextUtils.isEmpty(cleanUrl)) return false;
        Context app = ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
        if (app == null) return false;
        List<BookmarkEntry> list = loadBookmarks(app);
        for (int i = list.size() - 1; i >= 0; i--) {
            if (cleanUrl.equals(list.get(i).url)) list.remove(i);
        }
        list.add(0, new BookmarkEntry(title, cleanUrl));
        while (list.size() > 30) list.remove(list.size() - 1);
        saveBookmarks(app, list);
        return true;
    }

    public static synchronized void removeBookmark(Context ctx, String url) {
        String cleanUrl = normalizeMiniAppUrl(url);
        if (TextUtils.isEmpty(cleanUrl)) return;
        Context app = ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
        if (app == null) return;
        List<BookmarkEntry> list = loadBookmarks(app);
        for (int i = list.size() - 1; i >= 0; i--) {
            if (cleanUrl.equals(list.get(i).url) || url.equals(list.get(i).url)) list.remove(i);
        }
        saveBookmarks(app, list);
    }

    private static void saveBookmarks(Context app, List<BookmarkEntry> list) {
        try {
            JSONArray arr = new JSONArray();
            for (BookmarkEntry b : list) {
                arr.put(new JSONObject().put("title", b.title).put("url", b.url));
            }
            app.getSharedPreferences(PREFS_BOOKMARKS, Context.MODE_PRIVATE)
                    .edit().putString(KEY_BOOKMARKS_JSON, arr.toString()).apply();
        } catch (Throwable ignore) {
        }
    }

    // ---- Daily Multi-Account Bot Routine Runner ----
    public static synchronized List<RoutineBot> loadRoutineBots(Context ctx) {
        List<RoutineBot> list = new ArrayList<>();
        Context app = ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
        if (app == null) return list;
        SharedPreferences p = app.getSharedPreferences(PREFS_BOOKMARKS, Context.MODE_PRIVATE);
        try {
            JSONArray arr = new JSONArray(p.getString(KEY_ROUTINE_BOTS_JSON, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null && !TextUtils.isEmpty(optJsonStr(o, "url", ""))) {
                    list.add(new RoutineBot(optJsonStr(o, "title", "Mini App Bot"), optJsonStr(o, "url", "")));
                }
            }
        } catch (Throwable ignore) {
        }
        return list;
    }

    public static synchronized void saveRoutineBots(Context ctx, List<RoutineBot> list) {
        Context app = ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
        if (app == null) return;
        try {
            JSONArray arr = new JSONArray();
            if (list != null) {
                for (RoutineBot b : list) {
                    arr.put(new JSONObject().put("title", b.title).put("url", b.url));
                }
            }
            app.getSharedPreferences(PREFS_BOOKMARKS, Context.MODE_PRIVATE)
                    .edit().putString(KEY_ROUTINE_BOTS_JSON, arr.toString()).apply();
        } catch (Throwable ignore) {
        }
    }

    public static synchronized boolean addRoutineBot(Context ctx, String title, String url) {
        String cleanUrl = normalizeMiniAppUrl(url);
        if (TextUtils.isEmpty(cleanUrl)) return false;
        Context app = ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
        if (app == null) return false;
        List<RoutineBot> list = loadRoutineBots(app);
        for (int i = list.size() - 1; i >= 0; i--) {
            if (cleanUrl.equals(list.get(i).url)) list.remove(i);
        }
        list.add(new RoutineBot(title, cleanUrl));
        while (list.size() > 25) list.remove(list.size() - 1);
        saveRoutineBots(app, list);
        return true;
    }

    public static synchronized boolean removeRoutineBot(Context ctx, String url) {
        String cleanUrl = normalizeMiniAppUrl(url);
        if (TextUtils.isEmpty(cleanUrl)) return false;
        Context app = ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
        if (app == null) return false;
        List<RoutineBot> list = loadRoutineBots(app);
        boolean removed = false;
        for (int i = list.size() - 1; i >= 0; i--) {
            if (cleanUrl.equals(list.get(i).url) || url.trim().equals(list.get(i).url)) {
                list.remove(i);
                removed = true;
            }
        }
        if (removed) saveRoutineBots(app, list);
        return removed;
    }

    private static List<String> loadDoneUrlsForDay(Context app, String accountId, String dayKey) {
        List<String> urls = new ArrayList<>();
        SharedPreferences p = app.getSharedPreferences(PREFS_ROUTINE_DAILY, Context.MODE_PRIVATE);
        try {
            JSONArray arr = new JSONArray(p.getString("r_" + accountId + "_" + dayKey, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                if (arr.isNull(i)) continue;
                String u = arr.optString(i, "");
                if (!TextUtils.isEmpty(u)) urls.add(u);
            }
        } catch (Throwable ignore) {
        }
        return urls;
    }

    public static synchronized boolean isRoutineBotDoneToday(Context ctx, String accountId, String url) {
        if (ctx == null || TextUtils.isEmpty(accountId) || TextUtils.isEmpty(url)) return false;
        Context app = ctx.getApplicationContext();
        String day = AuraVaultManager.getCurrentDayKey(app);
        String cleanUrl = normalizeMiniAppUrl(url);
        List<String> done = loadDoneUrlsForDay(app, accountId, day);
        return (!TextUtils.isEmpty(cleanUrl) && done.contains(cleanUrl)) || done.contains(url);
    }

    public static synchronized void setRoutineBotDoneToday(Context ctx, String accountId, String url, boolean done) {
        if (ctx == null || TextUtils.isEmpty(accountId) || TextUtils.isEmpty(url)) return;
        Context app = ctx.getApplicationContext();
        String day = AuraVaultManager.getCurrentDayKey(app);
        String cleanUrl = normalizeMiniAppUrl(url);
        String storeUrl = !TextUtils.isEmpty(cleanUrl) ? cleanUrl : url.trim();
        List<String> urls = loadDoneUrlsForDay(app, accountId, day);
        urls.remove(url);
        urls.remove(storeUrl);
        if (done) urls.add(storeUrl);
        JSONArray arr = new JSONArray();
        for (String u : urls) arr.put(u);
        SharedPreferences sp = app.getSharedPreferences(PREFS_ROUTINE_DAILY, Context.MODE_PRIVATE);
        SharedPreferences.Editor ed = sp.edit().putString("r_" + accountId + "_" + day, arr.toString());
        pruneOldRoutineDays(sp, ed, day);
        ed.apply();
    }

    private static void pruneOldRoutineDays(SharedPreferences sp, SharedPreferences.Editor ed, String todayKey) {
        try {
            Map<String, ?> all = sp.getAll();
            if (all == null || all.size() <= 40) return;
            String suffix = "_" + todayKey;
            for (String k : all.keySet()) {
                if (k != null && !k.endsWith(suffix)) {
                    ed.remove(k);
                }
            }
        } catch (Throwable ignore) {
        }
    }

    public static synchronized int countRoutineDoneToday(Context ctx, String accountId) {
        if (ctx == null || TextUtils.isEmpty(accountId)) return 0;
        Context app = ctx.getApplicationContext();
        String day = AuraVaultManager.getCurrentDayKey(app);
        List<String> done = loadDoneUrlsForDay(app, accountId, day);
        int cnt = 0;
        for (RoutineBot rb : loadRoutineBots(app)) {
            if (done.contains(rb.url)) cnt++;
        }
        return cnt;
    }

    public static synchronized void resetRoutineTodayForAccount(Context ctx, String accountId) {
        if (ctx == null || TextUtils.isEmpty(accountId)) return;
        Context app = ctx.getApplicationContext();
        String day = AuraVaultManager.getCurrentDayKey(app);
        app.getSharedPreferences(PREFS_ROUTINE_DAILY, Context.MODE_PRIVATE)
                .edit().remove("r_" + accountId + "_" + day).apply();
    }

    public static synchronized void recordWebAppUrl(String botTitle, String url) {
        recordWebAppUrl(null, botTitle, url);
    }

    public static synchronized void recordWebAppUrl(WebView wv, String botTitle, String url) {
        if (TextUtils.isEmpty(url)) return;
        if (wv != null) {
            URL_BY_WEBVIEW.put(wv, url);
            OPEN_WEBVIEWS.put(wv, Boolean.TRUE);
        }
        lastCapturedUrl = url;
        RECENT.add(0, new WebAppEntry(botTitle, url, System.currentTimeMillis()));
        while (RECENT.size() > 10) {
            RECENT.remove(RECENT.size() - 1);
        }
    }

    public static synchronized String getCapturedUrlForWebView(WebView wv) {
        if (wv != null) {
            String mapped = URL_BY_WEBVIEW.get(wv);
            if (!TextUtils.isEmpty(mapped)) return mapped;
            if (Looper.myLooper() == Looper.getMainLooper()) {
                try {
                    String live = wv.getUrl();
                    if (!TextUtils.isEmpty(live)) return live;
                } catch (Throwable ignore) {
                }
            }
        }
        return lastCapturedUrl != null ? lastCapturedUrl : "";
    }

    public static String getLastCapturedUrl() {
        return lastCapturedUrl != null ? lastCapturedUrl : "";
    }

    public static synchronized List<WebAppEntry> getRecentUrls() {
        return new ArrayList<>(RECENT);
    }

    public static synchronized void clearRecentUrls() {
        RECENT.clear();
        URL_BY_WEBVIEW.clear();
        lastCapturedUrl = "";
    }

    /**
     * Extracts and URL-decodes the exact tgWebAppData (initData) string from a Mini App launch URL.
     */
    public static String extractTgWebAppData(String url) {
        if (TextUtils.isEmpty(url)) return "";
        try {
            int hashIdx = url.indexOf('#');
            if (hashIdx >= 0) {
                String frag = url.substring(hashIdx + 1);
                String[] pairs = frag.split("&");
                for (String p : pairs) {
                    if (p.startsWith("tgWebAppData=")) {
                        String raw = p.substring("tgWebAppData=".length());
                        return Uri.decode(raw);
                    }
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
        if (includeCookies) {
            AuraCloudBrowserEngine.clearActiveProfileSnapshot(ctx);
            Runnable clearTask = () -> {
                try {
                    CookieManager cm = CookieManager.getInstance();
                    if (cm != null) {
                        cm.removeAllCookies(ignored -> {
                            try { cm.flush(); } catch (Throwable ignore) {}
                        });
                    }
                } catch (Throwable ignore) {
                }
                try {
                    WebStorage ws = WebStorage.getInstance();
                    if (ws != null) {
                        ws.deleteAllData();
                    }
                } catch (Throwable ignore) {
                }
            };
            if (Looper.myLooper() == Looper.getMainLooper()) {
                clearTask.run();
            } else {
                CountDownLatch latch = new CountDownLatch(1);
                AtomicBoolean counted = new AtomicBoolean(false);
                Runnable countDownOnce = () -> {
                    if (counted.compareAndSet(false, true)) latch.countDown();
                };
                MAIN.post(() -> {
                    try {
                        WebStorage ws = WebStorage.getInstance();
                        if (ws != null) ws.deleteAllData();
                    } catch (Throwable ignore) {
                    }
                    try {
                        CookieManager cm = CookieManager.getInstance();
                        if (cm != null) {
                            cm.removeAllCookies(ignored -> {
                                try { cm.flush(); } catch (Throwable ignore) {}
                                countDownOnce.run();
                            });
                            return;
                        }
                    } catch (Throwable ignore) {
                    }
                    countDownOnce.run();
                });
                try {
                    latch.await(2, TimeUnit.SECONDS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
            }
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
                    "Network/Cookies", "Network/Cookies-journal", "Network/Cookies-wal", "Network/Cookies-shm",
                    "Cookies", "Cookies-journal", "Cookies-wal", "Cookies-shm",
                    "Local Storage", "Session Storage", "IndexedDB"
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
