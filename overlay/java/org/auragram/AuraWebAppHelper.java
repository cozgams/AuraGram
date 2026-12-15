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
            + "if(window.__auraKeepAliveInstalled)return;"
            + "window.__auraKeepAliveInstalled=true;"
            + "try{"
            + "  var def=function(obj,prop,val){try{Object.defineProperty(obj,prop,{get:function(){return val;},configurable:true});}catch(e){}};"
            + "  def(document,'hidden',false);"
            + "  def(document,'webkitHidden',false);"
            + "  def(document,'mozHidden',false);"
            + "  def(document,'visibilityState','visible');"
            + "  def(document,'webkitVisibilityState','visible');"
            + "  try{document.hasFocus=function(){return true;};}catch(e){}"
            + "  var blocked={'visibilitychange':1,'webkitvisibilitychange':1,'mozvisibilitychange':1,'blur':1,'pagehide':1,'freeze':1,'focusout':1};"
            + "  var origAdd=EventTarget.prototype.addEventListener;"
            + "  EventTarget.prototype.addEventListener=function(type,fn,opts){"
            + "    if(blocked[type]&&(this===window||this===document))return;"
            + "    return origAdd.call(this,type,fn,opts);"
            + "  };"
            + "  ['visibilitychange','webkitvisibilitychange','mozvisibilitychange','blur','pagehide','freeze'].forEach(function(ev){"
            + "    try{origAdd.call(window,ev,function(e){e.stopImmediatePropagation();},true);}catch(e){}"
            + "    try{origAdd.call(document,ev,function(e){e.stopImmediatePropagation();},true);}catch(e){}"
            + "  });"
            + "  try{Object.defineProperty(document,'onvisibilitychange',{get:function(){return null;},set:function(){},configurable:true});}catch(e){}"
            + "  try{Object.defineProperty(window,'onblur',{get:function(){return null;},set:function(){},configurable:true});}catch(e){}"
            + "  try{Object.defineProperty(window,'onpagehide',{get:function(){return null;},set:function(){},configurable:true});}catch(e){}"
            + "  var origRaf=window.requestAnimationFrame?window.requestAnimationFrame.bind(window):null;"
            + "  var origCaf=window.cancelAnimationFrame?window.cancelAnimationFrame.bind(window):null;"
            + "  var rafMap={},rafSeq=1;"
            + "  window.requestAnimationFrame=function(cb){"
            + "    var id=rafSeq++,done=false;"
            + "    var run=function(ts){if(done)return;done=true;delete rafMap[id];try{cb(ts||performance.now());}catch(e){}};"
            + "    var t=setTimeout(function(){run(performance.now());},42);"
            + "    var r=origRaf?origRaf(function(ts){clearTimeout(t);run(ts);}):0;"
            + "    rafMap[id]={t:t,r:r};return id;"
            + "  };"
            + "  window.cancelAnimationFrame=function(id){"
            + "    var x=rafMap[id];if(!x)return;delete rafMap[id];clearTimeout(x.t);if(origCaf&&x.r)try{origCaf(x.r);}catch(e){}"
            + "  };"
            + "  var lastUserTap=0;"
            + "  origAdd.call(document,'pointerdown',function(){lastUserTap=Date.now();},true);"
            + "  origAdd.call(document,'touchstart',function(){lastUserTap=Date.now();},true);"
            + "  var origPlay=HTMLMediaElement.prototype.play;"
            + "  HTMLMediaElement.prototype.play=function(){"
            + "    try{this.playsInline=true;this.setAttribute('playsinline','');this.__auraShouldPlay=true;}catch(e){}"
            + "    return origPlay.apply(this,arguments);"
            + "  };"
            + "  var origPause=HTMLMediaElement.prototype.pause;"
            + "  HTMLMediaElement.prototype.pause=function(){"
            + "    if(Date.now()-lastUserTap<600){this.__auraShouldPlay=false;return origPause.apply(this,arguments);}"
            + "    if(this.__auraShouldPlay&&!this.ended&&this.currentTime>0){return;}"
            + "    return origPause.apply(this,arguments);"
            + "  };"
            + "  setInterval(function(){"
            + "    try{"
            + "      var vids=document.querySelectorAll('video');"
            + "      for(var i=0;i<vids.length;i++){"
            + "        var v=vids[i];"
            + "        if(v.__auraShouldPlay&&v.paused&&!v.ended&&v.readyState>=2){"
            + "          try{origPlay.call(v).catch(function(){});}catch(e){}"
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
            + "          if(ev==='deactivated')return;"
            + "          if(ev==='visibility_changed'&&data&&data.is_visible===false)return;"
            + "          return origRecv(ev,data);"
            + "        };"
            + "        wv.__auraPatched=true;"
            + "      }"
            + "    }catch(e){}"
            + "  };"
            + "  patchTg();setTimeout(patchTg,400);setTimeout(patchTg,1500);"
            + "}catch(e){}"
            + "})();";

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
