package org.auragram;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.webkit.ConsoleMessage;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.LayoutHelper;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Full-screen Mini App & Website Preview Studio inside AuraGram (Light & Dark adaptive):
 * - Renders AI-built HTML/CSS/JS/SVG projects in a sandboxed WebView
 * - Injects theme-synced Telegram Mini App SDK shim (window.Telegram.WebApp)
 * - 2dp live load progress bar + Full / Mobile 390dp / Tablet 600dp Viewport Switcher
 * - Captures console.log / warn / error & uncaught JS errors with Clear + "Send Error to AI to Fix"
 * - Monospace Source Viewer, Export HTML to Downloads, and Share HTML via FileProvider
 */
public class AuraPreviewActivity extends BaseFragment {

    private static final int MENU_RELOAD = 1;
    private static final int MENU_CONSOLE = 2;
    private static final int MENU_VIEWPORT = 3;
    private static final int MENU_SOURCE = 4;
    private static final int MENU_EXPORT = 5;
    private static final int MENU_SHARE = 6;
    private static final int MENU_PUBLISH = 7;

    private static final int VIEWPORT_FULL = 0;
    private static final int VIEWPORT_MOBILE = 1;
    private static final int VIEWPORT_TABLET = 2;

    private final String relPath;
    private final FixErrorCallback fixCallback;

    private FrameLayout webWrap;
    private FrameLayout webFrame;
    private WebView webView;
    private ProgressBar loadProgress;
    private LinearLayout consolePanel;
    private TextView consoleText;
    private TextView consoleBadge;
    private final List<String> logs = new ArrayList<>();
    private final List<String> errors = new ArrayList<>();
    private boolean consoleVisible = false;
    private int viewportMode = VIEWPORT_FULL;
    private boolean publishing = false;
    private volatile File previewProjectDir = null;

    public interface FixErrorCallback {
        void onSendErrorToAi(String prompt);
    }

    public AuraPreviewActivity(String relPath) {
        this(relPath, null);
    }

    public AuraPreviewActivity(String relPath, FixErrorCallback fixCallback) {
        this.relPath = relPath != null ? relPath : "";
        this.fixCallback = fixCallback;
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    public View createView(Context context) {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setAllowOverlayTitle(false);
        actionBar.setTitle("Live Preview");
        actionBar.setSubtitle(relPath);
        actionBar.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));
        actionBar.setTitleColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        actionBar.setSubtitleColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        actionBar.setItemsColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText), false);

        org.telegram.ui.ActionBar.ActionBarMenu menu = actionBar.createMenu();
        menu.addItem(MENU_PUBLISH, R.drawable.aura_ic_cloud_upload);
        menu.addItem(MENU_CONSOLE, R.drawable.aura_ic_terminal);
        org.telegram.ui.ActionBar.ActionBarMenuItem more = menu.addItem(0, R.drawable.ic_ab_other);
        more.addSubItem(MENU_RELOAD, R.drawable.msg_retry, "Reload Preview");
        more.addSubItem(MENU_VIEWPORT, R.drawable.aura_ic_density, "Switch Viewport (Full / Mobile / Tablet)");
        more.addSubItem(MENU_SOURCE, R.drawable.msg_edit, "View Source Code");
        more.addSubItem(MENU_SHARE, R.drawable.msg_openin, "Share HTML File");
        more.addSubItem(MENU_EXPORT, R.drawable.msg_download, "Export HTML to Downloads");

        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                } else if (id == MENU_PUBLISH) {
                    promptPublishLive(context);
                } else if (id == MENU_RELOAD) {
                    loadProject();
                } else if (id == MENU_CONSOLE) {
                    toggleConsole();
                } else if (id == MENU_VIEWPORT) {
                    cycleViewport(context);
                } else if (id == MENU_SOURCE) {
                    showSourceDialog(context);
                } else if (id == MENU_EXPORT) {
                    exportHtml(context);
                } else if (id == MENU_SHARE) {
                    shareHtml(context);
                }
            }
        });

        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(AuraUiHelper.pageBg());

        loadProgress = new ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal);
        loadProgress.setMax(100);
        loadProgress.setVisibility(View.GONE);
        root.addView(loadProgress, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 3));

        webWrap = new FrameLayout(context);
        webWrap.setBackgroundColor(AuraUiHelper.pageBg());

        webFrame = new FrameLayout(context);
        webFrame.setBackgroundColor(AuraUiHelper.cardBg());

        webView = new WebView(context) {
            @Override
            public void onPause() {
                if (AuraConfig.miniAppBackgroundKeepAlive) return;
                super.onPause();
            }

            @Override
            public void pauseTimers() {
                if (AuraConfig.miniAppBackgroundKeepAlive) return;
                super.pauseTimers();
            }

            @Override
            protected void onWindowVisibilityChanged(int visibility) {
                if (AuraConfig.miniAppBackgroundKeepAlive && visibility != View.VISIBLE) {
                    super.onWindowVisibilityChanged(View.VISIBLE);
                    return;
                }
                super.onWindowVisibilityChanged(visibility);
            }

            @Override
            public void onWindowFocusChanged(boolean hasWindowFocus) {
                if (AuraConfig.miniAppBackgroundKeepAlive && !hasWindowFocus) {
                    super.onWindowFocusChanged(true);
                    return;
                }
                super.onWindowFocusChanged(hasWindowFocus);
            }
        };
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setAllowFileAccess(true);
        ws.setAllowFileAccessFromFileURLs(false);
        ws.setAllowUniversalAccessFromFileURLs(false);
        ws.setAllowContentAccess(false);
        ws.setDatabaseEnabled(true);
        ws.setMediaPlaybackRequiresUserGesture(false);
        ws.setCacheMode(WebSettings.LOAD_NO_CACHE);
        if (AuraConfig.miniAppBackgroundKeepAlive) {
            AuraBackgroundService.setMiniAppActive(context, this, true);
        }

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (request != null && !isAllowedFileUri(request.getUrl())) {
                    Context c = getParentActivity();
                    if (c != null) Toast.makeText(c, "Blocked file access outside preview folder", Toast.LENGTH_SHORT).show();
                    return true;
                }
                return super.shouldOverrideUrlLoading(view, request);
            }

            @SuppressWarnings("deprecation")
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                if (!TextUtils.isEmpty(url) && !isAllowedFileUri(Uri.parse(url))) {
                    Context c = getParentActivity();
                    if (c != null) Toast.makeText(c, "Blocked file access outside preview folder", Toast.LENGTH_SHORT).show();
                    return true;
                }
                return super.shouldOverrideUrlLoading(view, url);
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                if (request != null && !isAllowedFileUri(request.getUrl())) {
                    return new WebResourceResponse(
                            "text/plain", "UTF-8", 403, "Forbidden",
                            Collections.emptyMap(),
                            new ByteArrayInputStream("Forbidden".getBytes(StandardCharsets.UTF_8)));
                }
                return super.shouldInterceptRequest(view, request);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                injectTelegramWebAppShim(view);
                if (AuraConfig.miniAppBackgroundKeepAlive) {
                    view.evaluateJavascript(AuraWebAppHelper.ANTI_PAUSE_JS, null);
                }
                if (AuraConfig.miniAppMuteAudio) {
                    view.evaluateJavascript(AuraWebAppHelper.MUTE_AUDIO_JS, null);
                }
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                if (loadProgress == null) return;
                if (newProgress >= 100) {
                    loadProgress.setVisibility(View.GONE);
                } else {
                    loadProgress.setVisibility(View.VISIBLE);
                    loadProgress.setProgress(newProgress);
                }
            }

            @Override
            public boolean onConsoleMessage(ConsoleMessage cm) {
                String tag = cm.messageLevel() != null ? cm.messageLevel().name() : "LOG";
                String line = "[" + tag + ":" + cm.lineNumber() + "] " + cm.message();
                while (logs.size() >= 200) logs.remove(0);
                logs.add(line);
                if (cm.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                    while (errors.size() >= 200) errors.remove(0);
                    errors.add(line);
                }
                refreshConsoleUi();
                return true;
            }
        });
        webFrame.addView(webView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        webWrap.addView(webFrame, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT, Gravity.CENTER_HORIZONTAL));

        // Floating error badge when JS errors occur
        consoleBadge = new TextView(context);
        consoleBadge.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        consoleBadge.setTypeface(AndroidUtilities.bold());
        consoleBadge.setTextColor(0xFFFFFFFF);
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setColor(0xFFD93025);
        badgeBg.setCornerRadius(AndroidUtilities.dp(14));
        consoleBadge.setBackground(badgeBg);
        consoleBadge.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(6), AndroidUtilities.dp(12), AndroidUtilities.dp(6));
        consoleBadge.setVisibility(View.GONE);
        consoleBadge.setOnClickListener(v -> toggleConsole());
        webWrap.addView(consoleBadge, LayoutHelper.createFrame(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.BOTTOM | Gravity.RIGHT, 0, 0, 14, 14));

        root.addView(webWrap, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        // Collapsible JS Console & Self-Healing Error Drawer
        consolePanel = new LinearLayout(context);
        consolePanel.setOrientation(LinearLayout.VERTICAL);
        consolePanel.setBackgroundColor(AuraUiHelper.surfaceAltBg());
        consolePanel.setVisibility(View.GONE);

        View topDiv = new View(context);
        topDiv.setBackgroundColor(AuraUiHelper.dividerCol());
        consolePanel.addView(topDiv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 1));

        LinearLayout consoleHeader = new LinearLayout(context);
        consoleHeader.setOrientation(LinearLayout.HORIZONTAL);
        consoleHeader.setGravity(Gravity.CENTER_VERTICAL);
        consoleHeader.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(8), AndroidUtilities.dp(12), AndroidUtilities.dp(8));
        consoleHeader.setBackgroundColor(AuraUiHelper.cardBg());

        TextView cTitle = new TextView(context);
        cTitle.setText("Console & Error Inspector");
        cTitle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        cTitle.setTypeface(AndroidUtilities.bold());
        cTitle.setTextColor(AuraUiHelper.textPrimary());
        cTitle.setSingleLine(true);
        cTitle.setEllipsize(TextUtils.TruncateAt.END);
        consoleHeader.addView(cTitle, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView clearBtn = new TextView(context);
        clearBtn.setText("Clear");
        clearBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        clearBtn.setTypeface(AndroidUtilities.bold());
        clearBtn.setTextColor(AuraUiHelper.softGrayText());
        clearBtn.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.softGrayBg(), 0, 10));
        clearBtn.setPadding(AndroidUtilities.dp(9), AndroidUtilities.dp(5), AndroidUtilities.dp(9), AndroidUtilities.dp(5));
        clearBtn.setOnClickListener(v -> {
            logs.clear();
            errors.clear();
            refreshConsoleUi();
        });
        consoleHeader.addView(clearBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 6, 0));

        TextView fixBtn = new TextView(context);
        fixBtn.setText("Send Error to AI");
        fixBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        fixBtn.setTypeface(AndroidUtilities.bold());
        fixBtn.setTextColor(0xFFFFFFFF);
        GradientDrawable fixBg = new GradientDrawable();
        fixBg.setColor(AuraUiHelper.accentBlue());
        fixBg.setCornerRadius(AndroidUtilities.dp(10));
        fixBtn.setBackground(fixBg);
        fixBtn.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(5), AndroidUtilities.dp(10), AndroidUtilities.dp(5));
        fixBtn.setOnClickListener(v -> sendErrorsToAi(context));
        consoleHeader.addView(fixBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));

        consolePanel.addView(consoleHeader, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        View hdrDiv = new View(context);
        hdrDiv.setBackgroundColor(AuraUiHelper.dividerCol());
        consolePanel.addView(hdrDiv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 1));

        ScrollView scroll = new ScrollView(context);
        consoleText = new TextView(context);
        consoleText.setTypeface(Typeface.MONOSPACE);
        consoleText.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        consoleText.setTextColor(AuraUiHelper.textPrimary());
        consoleText.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(8), AndroidUtilities.dp(12), AndroidUtilities.dp(12));
        consoleText.setText("Console ready. No errors.");
        scroll.addView(consoleText);
        consolePanel.addView(scroll, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 175));

        root.addView(consolePanel, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        fragmentView = root;
        loadProject();
        return fragmentView;
    }

    private void cycleViewport(Context ctx) {
        viewportMode = (viewportMode + 1) % 3;
        if (webFrame == null || webWrap == null) return;
        int screenW = ctx.getResources().getDisplayMetrics().widthPixels;
        if (viewportMode == VIEWPORT_FULL) {
            webFrame.setBackgroundColor(AuraUiHelper.cardBg());
            webFrame.setPadding(0, 0, 0, 0);
            webFrame.setLayoutParams(LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT, Gravity.CENTER_HORIZONTAL));
            Toast.makeText(ctx, "Viewport: Full Screen", Toast.LENGTH_SHORT).show();
        } else {
            int targetDp = viewportMode == VIEWPORT_MOBILE ? 390 : 600;
            int targetPx = Math.min(screenW - AndroidUtilities.dp(16), AndroidUtilities.dp(targetDp));
            webFrame.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.cardBg(), AuraUiHelper.cardBorder(), 12));
            webFrame.setPadding(AndroidUtilities.dp(2), AndroidUtilities.dp(2), AndroidUtilities.dp(2), AndroidUtilities.dp(2));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(targetPx, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER_HORIZONTAL);
            lp.topMargin = AndroidUtilities.dp(8);
            lp.bottomMargin = AndroidUtilities.dp(8);
            webFrame.setLayoutParams(lp);
            Toast.makeText(ctx, viewportMode == VIEWPORT_MOBILE ? "Viewport: Mobile (390dp)" : "Viewport: Tablet (600dp)", Toast.LENGTH_SHORT).show();
        }
    }

    private boolean isAllowedFileUri(Uri uri) {
        if (uri == null || !"file".equalsIgnoreCase(uri.getScheme())) return true;
        File dir = previewProjectDir;
        String path = uri.getPath();
        if (dir == null || TextUtils.isEmpty(path)) return false;
        try {
            String cand = new File(path).getCanonicalPath();
            String base = dir.getCanonicalPath();
            return cand.equals(base) || cand.startsWith(base.endsWith(File.separator) ? base : (base + File.separator));
        } catch (Throwable e) {
            return false;
        }
    }

    private File resolvePreviewFile(Context ctx) throws Exception {
        File f = AuraAiWorkspace.resolveSafe(ctx, relPath);
        if (f.isDirectory()) f = new File(f, "index.html");
        File parent = f.getParentFile();
        previewProjectDir = parent != null ? parent.getCanonicalFile() : f.getCanonicalFile();
        return f;
    }

    private static boolean isRasterImageName(String name) {
        if (TextUtils.isEmpty(name)) return false;
        String low = name.toLowerCase(Locale.US);
        return low.endsWith(".png") || low.endsWith(".jpg") || low.endsWith(".jpeg")
                || low.endsWith(".webp") || low.endsWith(".gif");
    }

    private static String guessImageMime(String name) {
        if (TextUtils.isEmpty(name)) return "image/png";
        String low = name.toLowerCase(Locale.US);
        if (low.endsWith(".jpg") || low.endsWith(".jpeg")) return "image/jpeg";
        if (low.endsWith(".webp")) return "image/webp";
        if (low.endsWith(".gif")) return "image/gif";
        return "image/png";
    }

    private static String escHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }

    private void loadProject() {
        Context ctx = getParentActivity();
        if (ctx == null || webView == null) return;
        logs.clear();
        errors.clear();
        refreshConsoleUi();
        try {
            File f = resolvePreviewFile(ctx);
            if (!f.exists()) {
                webView.loadDataWithBaseURL(null, "<html><body style='font-family:sans-serif;padding:24px'><h3>File not found</h3><p>" + escHtml(relPath) + "</p></body></html>", "text/html", "UTF-8", null);
                return;
            }
            WebSettings ws = webView.getSettings();
            if (isRasterImageName(f.getName())) {
                ws.setSupportZoom(true);
                ws.setBuiltInZoomControls(true);
                ws.setDisplayZoomControls(false);

                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(f.getAbsolutePath(), opts);
                String dims = (opts.outWidth > 0 && opts.outHeight > 0) ? (opts.outWidth + "\u00D7" + opts.outHeight + " \u00B7 ") : "";
                String sizeTxt = AuraCacheManager.formatBytes(f.length());

                boolean dark = AuraUiHelper.isDarkSurface();
                String bg = dark ? "#12161d" : "#f4f7fb";
                String cardBg = dark ? "#19202b" : "#ffffff";
                String border = dark ? "#2b3544" : "#e2e8f0";
                String textCol = dark ? "#e2e8f0" : "#334155";
                String imgUrl = "file://" + f.getAbsolutePath();
                String baseUrl = "file://" + f.getParentFile().getAbsolutePath() + "/";

                String imgHtml = "<!doctype html><html><head><meta name='viewport' content='width=device-width,initial-scale=1,maximum-scale=5,user-scalable=yes'>"
                        + "<style>body{margin:0;min-height:100vh;display:flex;flex-direction:column;align-items:center;justify-content:center;"
                        + "background:" + bg + ";font-family:system-ui,sans-serif;padding:16px;box-sizing:border-box;gap:12px}"
                        + "img{max-width:100%;max-height:78vh;height:auto;border-radius:14px;border:1px solid " + border + ";"
                        + "background:" + cardBg + ";box-shadow:0 8px 24px rgba(15,23,42,.12)}"
                        + ".cap{background:" + cardBg + ";color:" + textCol + ";border:1px solid " + border + ";padding:7px 14px;"
                        + "border-radius:999px;font-size:12.5px;font-weight:600;max-width:100%;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}</style></head>"
                        + "<body><img src=\"" + escHtml(imgUrl) + "\" alt=\"" + escHtml(f.getName()) + "\"/>"
                        + "<div class='cap'>" + escHtml(f.getName()) + " \u00B7 " + escHtml(dims + sizeTxt) + "</div></body></html>";
                webView.loadDataWithBaseURL(baseUrl, imgHtml, "text/html", "UTF-8", null);
                return;
            }
            ws.setSupportZoom(false);
            ws.setBuiltInZoomControls(false);

            String html = AuraAiWorkspace.readTextRaw(f, 524_288);
            if (f.getName().toLowerCase(Locale.US).endsWith(".svg") && !html.toLowerCase(Locale.US).contains("<html")) {
                String bgHex = AuraUiHelper.isDarkSurface() ? "#12161d" : "#f8fafc";
                html = "<!doctype html><html><head><meta name='viewport' content='width=device-width,initial-scale=1'></head>"
                        + "<body style='margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;background:" + bgHex + ";'>"
                        + html + "</body></html>";
            }
            String shimHead = "<script>" + getTelegramShimJs() + "</script>";
            java.util.regex.Matcher hm = java.util.regex.Pattern.compile("(?i)<head[^>]*>").matcher(html);
            if (hm.find()) {
                html = hm.replaceFirst(java.util.regex.Matcher.quoteReplacement(hm.group(0) + shimHead));
            } else {
                html = shimHead + html;
            }
            String baseUrl = "file://" + f.getParentFile().getAbsolutePath() + "/";
            webView.loadDataWithBaseURL(baseUrl, html, "text/html", "UTF-8", null);
        } catch (Throwable e) {
            Toast.makeText(ctx, "Preview failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private static String getTelegramShimJs() {
        boolean dark = AuraUiHelper.isDarkSurface();
        String themeParams = dark
                ? "{ bg_color:'#18202c', secondary_bg_color:'#12161d', text_color:'#f1f5f9', hint_color:'#94a3b8', link_color:'#4ca8ff', button_color:'#229af0', button_text_color:'#ffffff' }"
                : "{ bg_color:'#ffffff', secondary_bg_color:'#f1f1f3', text_color:'#1a1d21', hint_color:'#82868a', link_color:'#1c93e3', button_color:'#229af0', button_text_color:'#ffffff' }";
        return "window.Telegram = window.Telegram || {};"
                + "window.Telegram.WebApp = window.Telegram.WebApp || {"
                + "  initData: '', initDataUnsafe: { user: { id: 1, first_name: 'AuraGram', username: 'auragram_preview' } },"
                + "  version: '9.6', platform: 'android', colorScheme: '" + (dark ? "dark" : "light") + "', isExpanded: true,"
                + "  themeParams: " + themeParams + ","
                + "  MainButton: { text:'CONTINUE', isVisible:false, setText:function(t){this.text=t;}, show:function(){this.isVisible=true;}, hide:function(){this.isVisible=false;}, onClick:function(fn){this._cb=fn;} },"
                + "  BackButton: { isVisible:false, show:function(){this.isVisible=true;}, hide:function(){this.isVisible=false;}, onClick:function(fn){this._cb=fn;} },"
                + "  HapticFeedback: { impactOccurred:function(){}, notificationOccurred:function(){}, selectionChanged:function(){} },"
                + "  ready: function(){ console.log('[Telegram.WebApp] ready()'); },"
                + "  expand: function(){ this.isExpanded = true; },"
                + "  close: function(){ console.log('[Telegram.WebApp] close()'); },"
                + "  showAlert: function(msg){ alert(msg); },"
                + "  showConfirm: function(msg, cb){ var ok = confirm(msg); if (cb) cb(ok); }"
                + "};"
                + "if(!window.__auraShimErrBound){"
                + "  window.__auraShimErrBound=true;"
                + "  window.addEventListener('error', function(e){ console.error('Uncaught: ' + e.message + ' @ line ' + e.lineno); });"
                + "  window.addEventListener('unhandledrejection', function(e){ console.error('Promise rejection: ' + (e.reason && e.reason.message ? e.reason.message : e.reason)); });"
                + "}";
    }

    private void injectTelegramWebAppShim(WebView view) {
        view.evaluateJavascript(getTelegramShimJs(), null);
    }

    private void toggleConsole() {
        consoleVisible = !consoleVisible;
        if (consolePanel != null) {
            consolePanel.setVisibility(consoleVisible ? View.VISIBLE : View.GONE);
        }
    }

    private void refreshConsoleUi() {
        AndroidUtilities.runOnUIThread(() -> {
            if (consoleBadge != null) {
                if (errors.isEmpty()) {
                    consoleBadge.setVisibility(View.GONE);
                } else {
                    consoleBadge.setText(errors.size() + " JS Error" + (errors.size() == 1 ? "" : "s"));
                    consoleBadge.setVisibility(View.VISIBLE);
                }
            }
            if (consoleText != null) {
                if (logs.isEmpty()) {
                    consoleText.setText("Console ready. No logs or errors.");
                } else {
                    StringBuilder sb = new StringBuilder();
                    int start = Math.max(0, logs.size() - 40);
                    for (int i = start; i < logs.size(); i++) {
                        sb.append(logs.get(i)).append("\n");
                    }
                    consoleText.setText(sb.toString().trim());
                }
            }
        });
    }

    private void sendErrorsToAi(Context ctx) {
        String errBody = errors.isEmpty()
                ? (logs.isEmpty() ? "Inspect and improve " + relPath : TextUtils.join("\n", logs))
                : TextUtils.join("\n", errors);
        String prompt = "Fix the errors in `" + relPath + "` and verify the file:\n\n" + errBody;
        if (fixCallback != null) {
            finishFragment();
            fixCallback.onSendErrorToAi(prompt);
        } else {
            AuraAiChatFragment.openWithContext(this, prompt);
        }
    }

    private String readResolvedPreviewText(Context ctx) {
        try {
            File f = resolvePreviewFile(ctx);
            if (f.exists() && f.isFile()) {
                return AuraAiWorkspace.readTextRaw(f, 524_288);
            }
        } catch (Throwable ignore) {
        }
        return AuraAiWorkspace.readFile(ctx, relPath);
    }

    private void showSourceDialog(Context ctx) {
        try {
            File resolved = resolvePreviewFile(ctx);
            if (resolved.exists() && resolved.isFile() && isRasterImageName(resolved.getName())) {
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(resolved.getAbsolutePath(), opts);
                String dims = (opts.outWidth > 0 && opts.outHeight > 0) ? (opts.outWidth + " \u00D7 " + opts.outHeight) : "Unknown";
                String info = "File: " + resolved.getName() + "\n"
                        + "Path: " + relPath + "\n"
                        + "Type: " + guessImageMime(resolved.getName()) + "\n"
                        + "Dimensions: " + dims + "\n"
                        + "Size: " + AuraCacheManager.formatBytes(resolved.length());
                AlertDialog.Builder ib = new AlertDialog.Builder(ctx);
                ib.setTitle("Image Details");
                ib.setMessage(info);
                ib.setPositiveButton("Copy Path", (d, w) -> {
                    AuraWebAppHelper.copyToClipboard(ctx, "Image Path", relPath);
                    Toast.makeText(ctx, "Copied " + relPath, Toast.LENGTH_SHORT).show();
                });
                ib.setNeutralButton("Workspace", (d, w) -> presentFragment(new AuraWorkspaceBrowserActivity()));
                ib.setNegativeButton("Close", null);
                showDialog(ib.create());
                return;
            }
        } catch (Throwable ignore) {
        }
        final String fullSrc = readResolvedPreviewText(ctx);
        String display = fullSrc.length() > 16000 ? (fullSrc.substring(0, 16000) + "\n... [truncated]") : fullSrc;

        ScrollView sv = new ScrollView(ctx);
        HorizontalScrollView hsv = new HorizontalScrollView(ctx);
        TextView tv = new TextView(ctx);
        tv.setText(display);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        tv.setTextColor(AuraUiHelper.textPrimary());
        tv.setTextIsSelectable(true);
        tv.setPadding(AndroidUtilities.dp(16), AndroidUtilities.dp(10), AndroidUtilities.dp(16), AndroidUtilities.dp(10));
        hsv.addView(tv);
        sv.addView(hsv);

        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle(relPath);
        b.setView(sv);
        b.setPositiveButton("Copy", (d, w) -> {
            AuraWebAppHelper.copyToClipboard(ctx, relPath, fullSrc);
            Toast.makeText(ctx, "Source copied", Toast.LENGTH_SHORT).show();
        });
        b.setNeutralButton("Workspace", (d, w) -> presentFragment(new AuraWorkspaceBrowserActivity()));
        b.setNegativeButton("Close", null);
        showDialog(b.create());
    }

    private File writeExportFile(Context ctx) throws Exception {
        File resolved = resolvePreviewFile(ctx);
        File dl = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (dl == null) dl = new File(ctx.getFilesDir(), "cache");
        if (!dl.exists()) dl.mkdirs();
        if (resolved.exists() && resolved.isFile() && isRasterImageName(resolved.getName())) {
            String safeImg = resolved.getName().replaceAll("[^a-zA-Z0-9._-]", "_");
            File out = new File(dl, safeImg);
            byte[] buf = new byte[8192];
            try (FileInputStream fis = new FileInputStream(resolved);
                 FileOutputStream fos = new FileOutputStream(out)) {
                int n;
                while ((n = fis.read(buf)) > 0) {
                    fos.write(buf, 0, n);
                }
            }
            return out;
        }
        String src = (resolved.exists() && resolved.isFile())
                ? AuraAiWorkspace.readTextRaw(resolved, 524_288)
                : AuraAiWorkspace.readFile(ctx, relPath);
        String safeName = resolved.getName();
        if (TextUtils.isEmpty(safeName) || "index.html".equals(safeName)) {
            safeName = relPath.replace('/', '_');
        }
        if (!safeName.endsWith(".html") && !safeName.endsWith(".htm") && !safeName.endsWith(".svg")) {
            safeName += ".html";
        }
        File out = new File(dl, safeName);
        AuraAiWorkspace.writeTextRaw(out, src);
        return out;
    }

    private void exportHtml(Context ctx) {
        try {
            File out = writeExportFile(ctx);
            Toast.makeText(ctx, "Exported to " + out.getAbsolutePath(), Toast.LENGTH_LONG).show();
        } catch (Throwable e) {
            Toast.makeText(ctx, "Export failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void shareHtml(Context ctx) {
        try {
            File out = writeExportFile(ctx);
            Uri uri = FileProvider.getUriForFile(ctx, ApplicationLoader.getApplicationId() + ".provider", out);
            Intent i = new Intent(Intent.ACTION_SEND);
            String shareMime = isRasterImageName(out.getName())
                    ? guessImageMime(out.getName())
                    : (out.getName().toLowerCase(Locale.US).endsWith(".svg") ? "image/svg+xml" : "text/html");
            i.setType(shareMime);
            i.putExtra(Intent.EXTRA_STREAM, uri);
            i.putExtra(Intent.EXTRA_SUBJECT, out.getName());
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            ctx.startActivity(Intent.createChooser(i, "Share " + out.getName()));
        } catch (Throwable e) {
            Toast.makeText(ctx, "Share failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void promptPublishLive(final Context ctx) {
        if (publishing) {
            Toast.makeText(ctx, "Publish already in progress...", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            File f = resolvePreviewFile(ctx);
            if (!f.exists() || !f.isFile()) {
                Toast.makeText(ctx, "No HTML project file found to publish", Toast.LENGTH_SHORT).show();
                return;
            }
            if (isRasterImageName(f.getName())) {
                Toast.makeText(ctx, "Publish Live is for HTML Mini Apps — use Export or Share for images", Toast.LENGTH_LONG).show();
                return;
            }
            if (f.length() > 524_288L) {
                Toast.makeText(ctx, "HTML file exceeds 512 KB publish limit", Toast.LENGTH_LONG).show();
                return;
            }
        } catch (Throwable err) {
            Toast.makeText(ctx, "Cannot read project file: " + err.getMessage(), Toast.LENGTH_SHORT).show();
            return;
        }
        final String html = readResolvedPreviewText(ctx);
        if (TextUtils.isEmpty(html) || html.startsWith("File not found") || html.startsWith("Error: ")) {
            Toast.makeText(ctx, "No valid HTML project content to publish", Toast.LENGTH_SHORT).show();
            return;
        }
        String baseSlug = relPath.replaceFirst("^projects/", "")
                .replaceFirst("/index\\.html$", "")
                .replaceAll("[^a-zA-Z0-9-]+", "-")
                .toLowerCase(java.util.Locale.US)
                .replaceAll("^-+|-+$", "");
        if (baseSlug.length() > 36) baseSlug = baseSlug.substring(0, 36).replaceAll("-+$", "");
        if (baseSlug.length() < 3) baseSlug = "auragram-app";
        final EditText titleEt = AuraUiHelper.createStyledInput(ctx, "App / Site Title", baseSlug, false);
        final EditText slugEt = AuraUiHelper.createStyledInput(ctx, "URL slug (3-48 lowercase letters/digits/hyphens)", baseSlug, false);

        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Publish Live (Free HTTPS)");
        b.setMessage("Hosts this Mini App / website on a public HTTPS URL via AuraGram Cloud Hub.");
        b.setView(AuraUiHelper.wrapDialogField(ctx, titleEt, slugEt));
        b.setPositiveButton("Publish Now", (d, w) -> {
            if (publishing) return;
            final String title = titleEt.getText() != null ? titleEt.getText().toString().trim() : "";
            final String slug = slugEt.getText() != null ? slugEt.getText().toString().trim().toLowerCase(java.util.Locale.US) : "";
            if (!slug.matches("^[a-z0-9][a-z0-9-]{1,46}[a-z0-9]$")) {
                Toast.makeText(ctx, "Enter a valid slug (3-48 chars: a-z, 0-9, hyphens; cannot start/end with '-')", Toast.LENGTH_LONG).show();
                return;
            }
            publishing = true;
            final Context app = ctx.getApplicationContext();
            Toast.makeText(ctx, "Publishing to Cloudflare Hub...", Toast.LENGTH_SHORT).show();
            new Thread(() -> {
                String res;
                try {
                    res = AuraAiKeyRouter.publishSiteSync(app, html, title, slug);
                } catch (Throwable err) {
                    res = "ERROR: " + err.getMessage();
                }
                final String finalRes = res;
                AndroidUtilities.runOnUIThread(() -> {
                    publishing = false;
                    android.app.Activity act = getParentActivity();
                    if (act == null || act.isFinishing() || (Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) return;
                    if (finalRes.startsWith("ERROR:")) {
                        Toast.makeText(act, finalRes, Toast.LENGTH_LONG).show();
                        return;
                    }
                    String liveUrl = "";
                    for (String line : finalRes.split("\\n")) {
                        if (line.startsWith("Published live site: ")) {
                            liveUrl = line.substring("Published live site: ".length()).trim();
                            break;
                        }
                    }
                    final String fUrl = liveUrl;
                    AlertDialog.Builder okDlg = new AlertDialog.Builder(act);
                    okDlg.setTitle("Site Live on HTTPS!");
                    okDlg.setMessage(finalRes);
                    if (!TextUtils.isEmpty(fUrl)) {
                        okDlg.setPositiveButton("Open in Browser", (d2, w2) -> {
                            try {
                                act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(fUrl)));
                            } catch (Throwable ignore) {
                                Toast.makeText(act, "No browser available to open URL", Toast.LENGTH_SHORT).show();
                            }
                        });
                        okDlg.setNeutralButton("Copy URL", (d2, w2) -> {
                            AuraWebAppHelper.copyToClipboard(act, "Published Site URL", fUrl);
                            Toast.makeText(act, "Copied: " + fUrl, Toast.LENGTH_SHORT).show();
                        });
                    } else {
                        okDlg.setPositiveButton("OK", null);
                    }
                    okDlg.setNegativeButton("Close", null);
                    showDialog(okDlg.create());
                });
            }, "AuraSitePublish").start();
        });
        b.setNegativeButton("Cancel", null);
        showDialog(b.create());
    }

    @Override
    public void onPause() {
        super.onPause();
        if (webView != null && !AuraConfig.miniAppBackgroundKeepAlive) {
            try { webView.onPause(); } catch (Throwable ignore) {}
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        if (webView != null) {
            try { webView.onResume(); } catch (Throwable ignore) {}
        }
    }

    @Override
    public void onFragmentDestroy() {
        super.onFragmentDestroy();
        AuraBackgroundService.setMiniAppActive(ApplicationLoader.applicationContext, this, false);
        if (webView != null) {
            try {
                if (webFrame != null) {
                    webFrame.removeView(webView);
                } else if (webView.getParent() instanceof android.view.ViewGroup) {
                    ((android.view.ViewGroup) webView.getParent()).removeView(webView);
                }
                webView.setWebChromeClient(null);
                webView.setWebViewClient(new WebViewClient());
                webView.stopLoading();
                webView.loadUrl("about:blank");
                webView.clearHistory();
                webView.removeAllViews();
                webView.destroy();
            } catch (Throwable ignore) {
            }
            webView = null;
        }
    }
}
