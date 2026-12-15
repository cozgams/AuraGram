package org.auragram;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Environment;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.webkit.ConsoleMessage;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.LayoutHelper;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Full-screen Mini App & Website Preview Studio inside AuraGram:
 * - Renders AI-built HTML/CSS/JS projects in a sandboxed WebView (0 MB APK bloat)
 * - Pre-injects a Telegram Mini App SDK shim (window.Telegram.WebApp) for live testing
 * - Captures console.log / warn / error & uncaught JS errors with 1-tap "Send Error to AI to Fix"
 * - Reload, View Source, and Export HTML controls
 */
public class AuraPreviewActivity extends BaseFragment {

    private static final int MENU_RELOAD = 1;
    private static final int MENU_CONSOLE = 2;
    private static final int MENU_SOURCE = 3;
    private static final int MENU_EXPORT = 4;

    private final String relPath;
    private final FixErrorCallback fixCallback;

    private WebView webView;
    private LinearLayout consolePanel;
    private TextView consoleText;
    private TextView consoleBadge;
    private final List<String> logs = new ArrayList<>();
    private final List<String> errors = new ArrayList<>();
    private boolean consoleVisible = false;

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
        menu.addItem(MENU_RELOAD, R.drawable.msg_retry);
        menu.addItem(MENU_CONSOLE, R.drawable.aura_ic_terminal);
        org.telegram.ui.ActionBar.ActionBarMenuItem more = menu.addItem(0, R.drawable.ic_ab_other);
        more.addSubItem(MENU_SOURCE, R.drawable.msg_edit, "View Source Code");
        more.addSubItem(MENU_EXPORT, R.drawable.msg_download, "Export HTML to Downloads");

        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                } else if (id == MENU_RELOAD) {
                    loadProject();
                } else if (id == MENU_CONSOLE) {
                    toggleConsole();
                } else if (id == MENU_SOURCE) {
                    showSourceDialog(context);
                } else if (id == MENU_EXPORT) {
                    exportHtml(context);
                }
            }
        });

        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFFFFFFFF);

        FrameLayout webWrap = new FrameLayout(context);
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
        ws.setAllowFileAccessFromFileURLs(true);
        ws.setDatabaseEnabled(true);
        ws.setMediaPlaybackRequiresUserGesture(false);
        ws.setCacheMode(WebSettings.LOAD_NO_CACHE);
        if (AuraConfig.miniAppBackgroundKeepAlive) {
            AuraBackgroundService.setMiniAppActive(context, this, true);
        }

        webView.setWebViewClient(new WebViewClient() {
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
            public boolean onConsoleMessage(ConsoleMessage cm) {
                String tag = cm.messageLevel() != null ? cm.messageLevel().name() : "LOG";
                String line = "[" + tag + ":" + cm.lineNumber() + "] " + cm.message();
                logs.add(line);
                if (cm.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                    errors.add(line);
                }
                refreshConsoleUi();
                return true;
            }
        });
        webWrap.addView(webView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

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
        consolePanel.setBackgroundColor(0xFFF6F8FA);
        consolePanel.setVisibility(View.GONE);

        LinearLayout consoleHeader = new LinearLayout(context);
        consoleHeader.setOrientation(LinearLayout.HORIZONTAL);
        consoleHeader.setGravity(Gravity.CENTER_VERTICAL);
        consoleHeader.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(8), AndroidUtilities.dp(12), AndroidUtilities.dp(8));
        consoleHeader.setBackgroundColor(0xFFE9EEF5);

        TextView cTitle = new TextView(context);
        cTitle.setText("Console & Error Inspector");
        cTitle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        cTitle.setTypeface(AndroidUtilities.bold());
        cTitle.setTextColor(0xFF1A1D21);
        consoleHeader.addView(cTitle, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView fixBtn = new TextView(context);
        fixBtn.setText("Send Error to AI to Fix");
        fixBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        fixBtn.setTypeface(AndroidUtilities.bold());
        fixBtn.setTextColor(0xFFFFFFFF);
        GradientDrawable fixBg = new GradientDrawable();
        fixBg.setColor(0xFF1E88E5);
        fixBg.setCornerRadius(AndroidUtilities.dp(12));
        fixBtn.setBackground(fixBg);
        fixBtn.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(5), AndroidUtilities.dp(10), AndroidUtilities.dp(5));
        fixBtn.setOnClickListener(v -> sendErrorsToAi(context));
        consoleHeader.addView(fixBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));

        consolePanel.addView(consoleHeader, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        ScrollView scroll = new ScrollView(context);
        consoleText = new TextView(context);
        consoleText.setTypeface(Typeface.MONOSPACE);
        consoleText.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        consoleText.setTextColor(0xFF22262A);
        consoleText.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(8), AndroidUtilities.dp(12), AndroidUtilities.dp(12));
        consoleText.setText("Console ready. No errors.");
        scroll.addView(consoleText);
        consolePanel.addView(scroll, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 175));

        root.addView(consolePanel, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        fragmentView = root;
        loadProject();
        return fragmentView;
    }

    private void loadProject() {
        Context ctx = getParentActivity();
        if (ctx == null || webView == null) return;
        logs.clear();
        errors.clear();
        refreshConsoleUi();
        try {
            File f = AuraAiWorkspace.resolveSafe(ctx, relPath);
            if (f.isDirectory()) f = new File(f, "index.html");
            if (!f.exists()) {
                webView.loadDataWithBaseURL(null, "<html><body style='font-family:sans-serif;padding:24px'><h3>File not found</h3><p>" + relPath + "</p></body></html>", "text/html", "UTF-8", null);
                return;
            }
            String html = AuraAiWorkspace.readTextRaw(f, 524_288);
            String shimHead = "<script>" + getTelegramShimJs() + "</script>";
            if (html.contains("<head>")) {
                html = html.replace("<head>", "<head>" + shimHead);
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
        return "window.Telegram = window.Telegram || {};"
                + "window.Telegram.WebApp = window.Telegram.WebApp || {"
                + "  initData: '', initDataUnsafe: { user: { id: 1, first_name: 'AuraGram', username: 'auragram_preview' } },"
                + "  version: '9.6', platform: 'android', colorScheme: 'light', isExpanded: true,"
                + "  themeParams: { bg_color:'#ffffff', secondary_bg_color:'#f1f1f3', text_color:'#1a1d21', hint_color:'#82868a', link_color:'#1c93e3', button_color:'#229af0', button_text_color:'#ffffff' },"
                + "  MainButton: { text:'CONTINUE', isVisible:false, setText:function(t){this.text=t;}, show:function(){this.isVisible=true;}, hide:function(){this.isVisible=false;}, onClick:function(fn){this._cb=fn;} },"
                + "  BackButton: { isVisible:false, show:function(){this.isVisible=true;}, hide:function(){this.isVisible=false;}, onClick:function(fn){this._cb=fn;} },"
                + "  HapticFeedback: { impactOccurred:function(){}, notificationOccurred:function(){}, selectionChanged:function(){} },"
                + "  ready: function(){ console.log('[Telegram.WebApp] ready()'); },"
                + "  expand: function(){ this.isExpanded = true; },"
                + "  close: function(){ console.log('[Telegram.WebApp] close()'); },"
                + "  showAlert: function(msg){ alert(msg); },"
                + "  showConfirm: function(msg, cb){ var ok = confirm(msg); if (cb) cb(ok); }"
                + "};"
                + "window.addEventListener('error', function(e){ console.error('Uncaught: ' + e.message + ' @ line ' + e.lineno); });"
                + "window.addEventListener('unhandledrejection', function(e){ console.error('Promise rejection: ' + (e.reason && e.reason.message ? e.reason.message : e.reason)); });";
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

    private void showSourceDialog(Context ctx) {
        String src = AuraAiWorkspace.readFile(ctx, relPath);
        if (src.length() > 12000) src = src.substring(0, 12000) + "\n... [truncated]";
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle(relPath);
        b.setMessage(src);
        b.setPositiveButton("Copy", (d, w) -> {
            AuraWebAppHelper.copyToClipboard(ctx, relPath, AuraAiWorkspace.readFile(ctx, relPath));
            Toast.makeText(ctx, "Source copied", Toast.LENGTH_SHORT).show();
        });
        b.setNegativeButton("Close", null);
        showDialog(b.create());
    }

    private void exportHtml(Context ctx) {
        try {
            String src = AuraAiWorkspace.readFile(ctx, relPath);
            File dl = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            if (dl == null) dl = ctx.getFilesDir();
            String safeName = relPath.replace('/', '_');
            if (!safeName.endsWith(".html")) safeName += ".html";
            File out = new File(dl, safeName);
            AuraAiWorkspace.writeTextRaw(out, src);
            Toast.makeText(ctx, "Exported to " + out.getAbsolutePath(), Toast.LENGTH_LONG).show();
        } catch (Throwable e) {
            Toast.makeText(ctx, "Export failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    @Override
    public void onFragmentDestroy() {
        super.onFragmentDestroy();
        AuraBackgroundService.setMiniAppActive(ApplicationLoader.applicationContext, this, false);
        if (webView != null) {
            try {
                webView.loadUrl("about:blank");
                webView.clearHistory();
                webView.destroy();
            } catch (Throwable ignore) {
            }
            webView = null;
        }
    }
}
