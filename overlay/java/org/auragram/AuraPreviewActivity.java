package org.auragram;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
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
import org.telegram.ui.ActionBar.BottomSheet;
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

    private static final int MENU_CONSOLE = 2;
    private static final int MENU_EXPORT = 5;
    private static final int MENU_SHARE = 6;
    private static final int MENU_PUBLISH = 7;
    private static final int MENU_WORKSPACE = 8;

    private static final int VIEWPORT_FULL = 0;
    private static final int VIEWPORT_MOBILE = 1;
    private static final int VIEWPORT_TABLET = 2;

    private final String relPath;
    private final FixErrorCallback fixCallback;

    private FrameLayout webWrap;
    private FrameLayout webFrame;
    private WebView webView;
    private ProgressBar loadProgress;
    private LinearLayout sourcePanel;
    private TextView sourceStatsTv;
    private TextView sourceCodeTv;
    private TextView tabPreviewBtn;
    private TextView tabSourceBtn;
    private TextView viewportBtn;
    private TextView wsSrcBtnRef;
    private TextView fixBtnRef;
    private LinearLayout consolePanel;
    private TextView consoleText;
    private TextView consoleBadge;
    private final List<String> logs = new ArrayList<>();
    private final List<String> errors = new ArrayList<>();
    private boolean consoleVisible = false;
    private boolean sourceMode = false;
    private int viewportMode = VIEWPORT_FULL;
    private int imageCanvasMode = 0;
    private boolean publishing = false;
    private long lastLoadedModifiedMs = 0L;
    private volatile File previewProjectDir = null;
    private volatile File previewTargetFile = null;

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

    private AuraUiHelper.FrostedHeaderScrim headerScrim;
    private LinearLayout rootCol;
    private LinearLayout studioBarRef;
    private LinearLayout segWrapRef;
    private TextView reloadBtnRef;
    private LinearLayout imgPillRef;
    private final List<TextView> imgPillSecondaryBtns = new ArrayList<>();
    private TextView imgPillAccentBtn;

    @Override
    protected boolean useFadeDrawableForActionBar() {
        return false;
    }

    @Override
    protected void onViewCreated(View view) {
        super.onViewCreated(view);
        if (view instanceof FrameLayout && actionBar != null) {
            actionBar.setBackgroundColor(Color.TRANSPARENT);
            getBaseSimpleGlass().setViews((FrameLayout) view, actionBar, getResourceProvider());
            actionBar.setCenterTitleAndGlass(false);
            if (headerScrim != null) headerScrim.detach();
            headerScrim = AuraUiHelper.attachFrostedHeaderScrim((FrameLayout) view, actionBar);
        }
    }

    private void refreshThemeSurface() {
        if (headerScrim != null) headerScrim.refresh();
        if (fragmentView != null) fragmentView.setBackgroundColor(AuraUiHelper.pageBg());
        if (rootCol != null) rootCol.setBackgroundColor(AuraUiHelper.pageBg());
        if (webWrap != null) webWrap.setBackgroundColor(AuraUiHelper.pageBg());
        if (studioBarRef != null) studioBarRef.setBackgroundColor(AuraUiHelper.pageBg());
        if (segWrapRef != null) segWrapRef.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.cardBg(), 0, 14));
        if (tabPreviewBtn != null) {
            tabPreviewBtn.setTextColor(!sourceMode ? Color.WHITE : AuraUiHelper.textSecondary());
            tabPreviewBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(
                    !sourceMode ? AuraUiHelper.accentBlue() : Color.TRANSPARENT, 0, 11));
        }
        if (tabSourceBtn != null) {
            tabSourceBtn.setTextColor(sourceMode ? Color.WHITE : AuraUiHelper.textSecondary());
            tabSourceBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(
                    sourceMode ? AuraUiHelper.accentBlue() : Color.TRANSPARENT, 0, 11));
        }
        if (reloadBtnRef != null) {
            reloadBtnRef.setTextColor(AuraUiHelper.textPrimary());
            reloadBtnRef.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.cardBg(), 0, 14));
        }
        if (viewportBtn != null) {
            viewportBtn.setTextColor(AuraUiHelper.softBlueText());
            viewportBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 14));
        }
        if (webFrame != null) {
            if (viewportMode == VIEWPORT_FULL) {
                webFrame.setBackgroundColor(AuraUiHelper.cardBg());
            } else {
                webFrame.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.cardBg(), AuraUiHelper.cardBorder(), 14));
            }
        }
        if (imgPillRef != null) {
            imgPillRef.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.cardBg(), AuraUiHelper.cardBorder(), 24));
        }
        for (TextView btn : imgPillSecondaryBtns) {
            if (btn != null) {
                btn.setTextColor(AuraUiHelper.textPrimary());
                btn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.surfaceAltBg(), 0, 18));
            }
        }
        if (imgPillAccentBtn != null) {
            imgPillAccentBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.accentBlue(), 0, 18));
        }
        if (loadProgress != null && loadProgress.getProgressDrawable() != null) {
            loadProgress.getProgressDrawable().setColorFilter(AuraUiHelper.accentBlue(), PorterDuff.Mode.SRC_IN);
        }
        if (wsSrcBtnRef != null) {
            wsSrcBtnRef.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.accentBlue(), 0, 9));
        }
        if (fixBtnRef != null) {
            fixBtnRef.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.accentBlue(), 0, 9));
        }
        if (actionBar != null) {
            actionBar.setTitleColor(AuraUiHelper.textPrimary());
            actionBar.setSubtitleColor(AuraUiHelper.textSecondary());
            actionBar.setItemsColor(AuraUiHelper.textPrimary(), false);
        }
        if (webView != null && getParentActivity() != null) {
            boolean isRasterOrSvg = isRasterImageName(relPath)
                    || (relPath != null && relPath.toLowerCase(Locale.US).endsWith(".svg"));
            if (isRasterOrSvg && imageCanvasMode == 0) {
                loadProject();
            } else if (!isRasterOrSvg) {
                boolean dark = AuraUiHelper.isDarkSurface();
                String tp = dark
                        ? "{ bg_color:'#18202c', secondary_bg_color:'#12161d', text_color:'#f1f5f9', hint_color:'#94a3b8', link_color:'#4ca8ff', button_color:'#229af0', button_text_color:'#ffffff' }"
                        : "{ bg_color:'#ffffff', secondary_bg_color:'#f1f1f3', text_color:'#1a1d21', hint_color:'#82868a', link_color:'#1c93e3', button_color:'#229af0', button_text_color:'#ffffff' }";
                String js = "(function(){if(window.Telegram&&window.Telegram.WebApp){"
                        + "var wa=window.Telegram.WebApp;wa.colorScheme='" + (dark ? "dark" : "light") + "';"
                        + "wa.themeParams=" + tp + ";"
                        + "if(wa._events&&wa._events.themeChanged){wa._events.themeChanged.forEach(function(fn){try{fn();}catch(e){}});}}})()";
                try { webView.evaluateJavascript(js, null); } catch (Throwable ignore) {}
            }
        }
    }

    @Override
    public ArrayList<org.telegram.ui.ActionBar.ThemeDescription> getThemeDescriptions() {
        ArrayList<org.telegram.ui.ActionBar.ThemeDescription> list = super.getThemeDescriptions();
        if (list == null) list = new ArrayList<>();
        list.add(new org.telegram.ui.ActionBar.ThemeDescription(null, 0, null, null, null,
                this::refreshThemeSurface, org.telegram.ui.ActionBar.Theme.key_windowBackgroundGray));
        list.add(new org.telegram.ui.ActionBar.ThemeDescription(null, 0, null, null, null,
                this::refreshThemeSurface, org.telegram.ui.ActionBar.Theme.key_featuredStickers_addButton));
        return list;
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    public View createView(Context context) {
        boolean resolvedRaster = isRasterImageName(relPath);
        try {
            File fInit = resolvePreviewFile(context);
            if (fInit != null && fInit.exists()) {
                resolvedRaster = isRasterImageName(fInit.getName());
            }
        } catch (Throwable ignore) {
        }
        final boolean isRasterMode = resolvedRaster;
        studioBarRef = null;
        segWrapRef = null;
        reloadBtnRef = null;
        imgPillRef = null;
        imgPillSecondaryBtns.clear();
        imgPillAccentBtn = null;
        actionBar.setAddToContainer(false);
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setAllowOverlayTitle(false);
        actionBar.setCastShadows(false);
        actionBar.setTitle(isRasterMode ? "Image Studio" : "Live Preview");
        actionBar.setSubtitle(relPath);
        actionBar.setBackgroundColor(Color.TRANSPARENT);
        actionBar.setTitleColor(AuraUiHelper.textPrimary());
        actionBar.setSubtitleColor(AuraUiHelper.textSecondary());
        actionBar.setItemsColor(AuraUiHelper.textPrimary(), false);

        org.telegram.ui.ActionBar.ActionBarMenu menu = actionBar.createMenu();
        if (isRasterMode) {
            View shareItem = menu.addItem(MENU_SHARE, R.drawable.msg_openin);
            if (shareItem != null) shareItem.setContentDescription("Share image");
            View expItem = menu.addItem(MENU_EXPORT, R.drawable.msg_download);
            if (expItem != null) expItem.setContentDescription("Save image");
        } else {
            View pubItem = menu.addItem(MENU_PUBLISH, R.drawable.aura_ic_cloud_upload);
            if (pubItem != null) pubItem.setContentDescription("Publish live HTTPS site");
            View conItem = menu.addItem(MENU_CONSOLE, R.drawable.aura_ic_terminal);
            if (conItem != null) conItem.setContentDescription("Toggle console");
            org.telegram.ui.ActionBar.ActionBarMenuItem more = menu.addItem(0, R.drawable.ic_ab_other);
            if (more != null) more.setContentDescription("More options");
            more.addSubItem(MENU_SHARE, R.drawable.msg_openin, "Share HTML File");
            more.addSubItem(MENU_EXPORT, R.drawable.msg_download, "Export to Downloads");
            more.addSubItem(MENU_WORKSPACE, R.drawable.msg_folders, "Open Workspace Browser");
        }

        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                } else if (id == MENU_PUBLISH) {
                    promptPublishLive(context);
                } else if (id == MENU_CONSOLE) {
                    toggleConsole();
                } else if (id == MENU_EXPORT) {
                    exportHtml(context);
                } else if (id == MENU_SHARE) {
                    shareHtml(context);
                } else if (id == MENU_WORKSPACE) {
                    presentFragment(new AuraWorkspaceBrowserActivity());
                }
            }
        });

        FrameLayout outerRoot = new FrameLayout(context);
        outerRoot.setBackgroundColor(AuraUiHelper.pageBg());
        final int headerTopInset = AndroidUtilities.statusBarHeight + ActionBar.getCurrentActionBarHeight() + AndroidUtilities.dp(6);

        LinearLayout root = new LinearLayout(context);
        rootCol = root;
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(AuraUiHelper.pageBg());
        root.setPadding(0, headerTopInset, 0, 0);

        loadProgress = new ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal);
        loadProgress.setMax(100);
        if (loadProgress.getProgressDrawable() != null) {
            loadProgress.getProgressDrawable().setColorFilter(AuraUiHelper.accentBlue(), PorterDuff.Mode.SRC_IN);
        }
        loadProgress.setVisibility(View.GONE);
        root.addView(loadProgress, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 2));

        // Contextual 44dp Floating Studio Toolbar for HTML / Mini App / SVG mode
        if (!isRasterMode) {
            LinearLayout studioBar = new LinearLayout(context);
            studioBarRef = studioBar;
            studioBar.setOrientation(LinearLayout.HORIZONTAL);
            studioBar.setGravity(Gravity.CENTER_VERTICAL);
            studioBar.setBackgroundColor(AuraUiHelper.pageBg());
            studioBar.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(2), AndroidUtilities.dp(12), AndroidUtilities.dp(8));

            LinearLayout segWrap = new LinearLayout(context);
            segWrapRef = segWrap;
            segWrap.setOrientation(LinearLayout.HORIZONTAL);
            segWrap.setGravity(Gravity.CENTER_VERTICAL);
            segWrap.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.cardBg(), 0, 14));
            segWrap.setElevation(AndroidUtilities.dp(2));
            segWrap.setPadding(AndroidUtilities.dp(3), AndroidUtilities.dp(3), AndroidUtilities.dp(3), AndroidUtilities.dp(3));

            tabPreviewBtn = makeToolbarPill(context, "Preview", true);
            tabSourceBtn = makeToolbarPill(context, "Source", false);
            tabPreviewBtn.setOnClickListener(v -> {
                AuraUiHelper.hapticTap(v);
                setSourceMode(context, false);
            });
            tabSourceBtn.setOnClickListener(v -> {
                AuraUiHelper.hapticTap(v);
                setSourceMode(context, true);
            });
            segWrap.addView(tabPreviewBtn);
            segWrap.addView(tabSourceBtn);
            studioBar.addView(segWrap, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));

            studioBar.addView(new View(context), new LinearLayout.LayoutParams(0, 1, 1f));

            TextView reloadBtn = new TextView(context);
            reloadBtnRef = reloadBtn;
            reloadBtn.setText("Reload");
            reloadBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
            reloadBtn.setTypeface(AndroidUtilities.bold());
            reloadBtn.setTextColor(AuraUiHelper.textPrimary());
            reloadBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.cardBg(), 0, 14));
            reloadBtn.setElevation(AndroidUtilities.dp(2));
            reloadBtn.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(7), AndroidUtilities.dp(12), AndroidUtilities.dp(7));
            reloadBtn.setOnClickListener(v -> {
                AuraUiHelper.hapticTap(v);
                loadProject();
            });
            studioBar.addView(reloadBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 8, 0));

            viewportBtn = new TextView(context);
            viewportBtn.setText("Full");
            viewportBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
            viewportBtn.setTypeface(AndroidUtilities.bold());
            viewportBtn.setTextColor(AuraUiHelper.softBlueText());
            viewportBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 14));
            viewportBtn.setElevation(AndroidUtilities.dp(1));
            viewportBtn.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(7), AndroidUtilities.dp(12), AndroidUtilities.dp(7));
            viewportBtn.setOnClickListener(v -> {
                AuraUiHelper.hapticTap(v);
                cycleViewport(context);
            });
            studioBar.addView(viewportBtn);

            root.addView(studioBar, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        }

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
        if (!isRasterMode && AuraConfig.miniAppBackgroundKeepAlive) {
            AuraBackgroundService.setMiniAppActive(context, this, true);
        }

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (request != null && !isAllowedPreviewUri(request.getUrl(), true)) {
                    AuraUiHelper.showErrorBulletin(AuraPreviewActivity.this, "Blocked unsafe URL in preview");
                    return true;
                }
                return super.shouldOverrideUrlLoading(view, request);
            }

            @SuppressWarnings("deprecation")
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                if (!TextUtils.isEmpty(url) && !isAllowedPreviewUri(Uri.parse(url), true)) {
                    AuraUiHelper.showErrorBulletin(AuraPreviewActivity.this, "Blocked unsafe URL in preview");
                    return true;
                }
                return super.shouldOverrideUrlLoading(view, url);
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                if (request != null && !isAllowedPreviewUri(request.getUrl(), false)) {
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
                if (!isRasterMode) {
                    injectTelegramWebAppShim(view);
                    if (AuraConfig.miniAppBackgroundKeepAlive) {
                        view.evaluateJavascript(AuraWebAppHelper.ANTI_PAUSE_JS, null);
                    }
                    if (AuraConfig.miniAppMuteAudio) {
                        view.evaluateJavascript(AuraWebAppHelper.MUTE_AUDIO_JS, null);
                    }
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
        FrameLayout.LayoutParams cbLp = LayoutHelper.createFrame(
                LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.BOTTOM | Gravity.RIGHT, 0, 0, 14, 14);
        cbLp.bottomMargin += AndroidUtilities.navigationBarHeight;
        webWrap.addView(consoleBadge, cbLp);

        // Contextual Floating Image Studio Pill
        if (isRasterMode) {
            LinearLayout imgPill = new LinearLayout(context);
            imgPillRef = imgPill;
            imgPill.setOrientation(LinearLayout.HORIZONTAL);
            imgPill.setGravity(Gravity.CENTER_VERTICAL);
            imgPill.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.cardBg(), AuraUiHelper.cardBorder(), 24));
            imgPill.setElevation(AndroidUtilities.dp(4));
            imgPill.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(5), AndroidUtilities.dp(8), AndroidUtilities.dp(5));

            TextView detailsBtn = makeImageStudioPillBtn(context, "Details", false, v -> showImageDetailsSheet(context));
            TextView canvasBtn = makeImageStudioPillBtn(context, "Canvas", false, v -> {
                imageCanvasMode = (imageCanvasMode + 1) % 4;
                String[] modeNames = new String[]{"Theme", "Dark", "Light", "Checker"};
                loadProject();
                AuraUiHelper.showInfoBulletin(this, "Canvas: " + modeNames[imageCanvasMode]);
            });
            TextView resetBtn = makeImageStudioPillBtn(context, "Reset", false, v -> {
                loadProject();
                AuraUiHelper.showInfoBulletin(this, "Zoom reset");
            });
            TextView shareBtn = makeImageStudioPillBtn(context, "Share", true, v -> shareHtml(context));
            imgPillSecondaryBtns.add(detailsBtn);
            imgPillSecondaryBtns.add(canvasBtn);
            imgPillSecondaryBtns.add(resetBtn);
            imgPillAccentBtn = shareBtn;
            imgPill.addView(detailsBtn);
            imgPill.addView(canvasBtn);
            imgPill.addView(resetBtn);
            imgPill.addView(shareBtn);

            FrameLayout.LayoutParams ipLp = LayoutHelper.createFrame(
                    LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT,
                    Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, 12, 0, 12, 14);
            ipLp.bottomMargin += AndroidUtilities.navigationBarHeight;
            webWrap.addView(imgPill, ipLp);
        }

        root.addView(webWrap, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        // Inline Dark-Slate Source Viewer for HTML/SVG mode
        sourcePanel = new LinearLayout(context);
        sourcePanel.setOrientation(LinearLayout.VERTICAL);
        sourcePanel.setBackgroundColor(0xFF0F172A);
        sourcePanel.setVisibility(View.GONE);

        LinearLayout srcHeader = new LinearLayout(context);
        srcHeader.setOrientation(LinearLayout.HORIZONTAL);
        srcHeader.setGravity(Gravity.CENTER_VERTICAL);
        srcHeader.setBackgroundColor(0xFF1E293B);
        srcHeader.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(8), AndroidUtilities.dp(12), AndroidUtilities.dp(8));

        sourceStatsTv = new TextView(context);
        sourceStatsTv.setTypeface(Typeface.MONOSPACE);
        sourceStatsTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        sourceStatsTv.setTextColor(0xFF94A3B8);
        sourceStatsTv.setSingleLine(true);
        sourceStatsTv.setEllipsize(TextUtils.TruncateAt.END);
        srcHeader.addView(sourceStatsTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView editSrcBtn = new TextView(context);
        editSrcBtn.setText("Edit");
        editSrcBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        editSrcBtn.setTypeface(AndroidUtilities.bold());
        editSrcBtn.setTextColor(0xFFE2E8F0);
        editSrcBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(0xFF334155, 0, 9));
        editSrcBtn.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(5), AndroidUtilities.dp(10), AndroidUtilities.dp(5));
        editSrcBtn.setOnClickListener(v -> showInlineSourceEditor(context));
        srcHeader.addView(editSrcBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 6, 0));

        TextView copySrcBtn = new TextView(context);
        copySrcBtn.setText("Copy");
        copySrcBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        copySrcBtn.setTypeface(AndroidUtilities.bold());
        copySrcBtn.setTextColor(0xFFE2E8F0);
        copySrcBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(0xFF334155, 0, 9));
        copySrcBtn.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(5), AndroidUtilities.dp(10), AndroidUtilities.dp(5));
        copySrcBtn.setOnClickListener(v -> {
            AuraWebAppHelper.copyToClipboard(context, relPath, readResolvedPreviewText(context));
            AuraUiHelper.showCopyBulletin(this, "Source copied");
        });
        srcHeader.addView(copySrcBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 6, 0));

        wsSrcBtnRef = new TextView(context);
        wsSrcBtnRef.setText("Workspace");
        wsSrcBtnRef.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        wsSrcBtnRef.setTypeface(AndroidUtilities.bold());
        wsSrcBtnRef.setTextColor(Color.WHITE);
        wsSrcBtnRef.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.accentBlue(), 0, 9));
        wsSrcBtnRef.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(5), AndroidUtilities.dp(10), AndroidUtilities.dp(5));
        wsSrcBtnRef.setOnClickListener(v -> presentFragment(new AuraWorkspaceBrowserActivity()));
        srcHeader.addView(wsSrcBtnRef);

        sourcePanel.addView(srcHeader, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        View srcDiv = new View(context);
        srcDiv.setBackgroundColor(0xFF334155);
        sourcePanel.addView(srcDiv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 1));

        ScrollView srcScroll = new ScrollView(context);
        HorizontalScrollView srcHScroll = new HorizontalScrollView(context);
        sourceCodeTv = new TextView(context);
        sourceCodeTv.setTypeface(Typeface.MONOSPACE);
        sourceCodeTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        sourceCodeTv.setTextColor(0xFFE2E8F0);
        sourceCodeTv.setTextIsSelectable(true);
        sourceCodeTv.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(10), AndroidUtilities.dp(14),
                AndroidUtilities.dp(14) + AndroidUtilities.navigationBarHeight);
        srcHScroll.addView(sourceCodeTv);
        srcScroll.addView(srcHScroll);
        sourcePanel.addView(srcScroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        root.addView(sourcePanel, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        // Collapsible Dark-Slate JS Console & Self-Healing Error Drawer
        consolePanel = new LinearLayout(context);
        consolePanel.setOrientation(LinearLayout.VERTICAL);
        consolePanel.setBackgroundColor(0xFF0F172A);
        consolePanel.setVisibility(View.GONE);

        View topDiv = new View(context);
        topDiv.setBackgroundColor(0xFF334155);
        consolePanel.addView(topDiv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 1));

        LinearLayout consoleHeader = new LinearLayout(context);
        consoleHeader.setOrientation(LinearLayout.HORIZONTAL);
        consoleHeader.setGravity(Gravity.CENTER_VERTICAL);
        consoleHeader.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(8), AndroidUtilities.dp(12), AndroidUtilities.dp(8));
        consoleHeader.setBackgroundColor(0xFF1E293B);

        TextView cTitle = new TextView(context);
        cTitle.setText("Console & Error Inspector");
        cTitle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        cTitle.setTypeface(AndroidUtilities.bold());
        cTitle.setTextColor(0xFFF1F5F9);
        cTitle.setSingleLine(true);
        cTitle.setEllipsize(TextUtils.TruncateAt.END);
        consoleHeader.addView(cTitle, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView clearBtn = new TextView(context);
        clearBtn.setText("Clear");
        clearBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        clearBtn.setTypeface(AndroidUtilities.bold());
        clearBtn.setTextColor(0xFFE2E8F0);
        clearBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(0xFF334155, 0, 9));
        clearBtn.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(5), AndroidUtilities.dp(10), AndroidUtilities.dp(5));
        clearBtn.setOnClickListener(v -> {
            logs.clear();
            errors.clear();
            refreshConsoleUi();
        });
        consoleHeader.addView(clearBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 6, 0));

        fixBtnRef = new TextView(context);
        fixBtnRef.setText("Fix with AI");
        fixBtnRef.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        fixBtnRef.setTypeface(AndroidUtilities.bold());
        fixBtnRef.setTextColor(0xFFFFFFFF);
        fixBtnRef.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.accentBlue(), 0, 9));
        fixBtnRef.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(5), AndroidUtilities.dp(10), AndroidUtilities.dp(5));
        fixBtnRef.setOnClickListener(v -> sendErrorsToAi(context));
        consoleHeader.addView(fixBtnRef, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));

        consolePanel.addView(consoleHeader, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        View hdrDiv = new View(context);
        hdrDiv.setBackgroundColor(0xFF334155);
        consolePanel.addView(hdrDiv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 1));

        ScrollView scroll = new ScrollView(context);
        consoleText = new TextView(context);
        consoleText.setTypeface(Typeface.MONOSPACE);
        consoleText.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        consoleText.setTextColor(0xFF94A3B8);
        consoleText.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(8), AndroidUtilities.dp(12),
                AndroidUtilities.dp(12));
        consoleText.setText("Console ready. No errors.");
        scroll.addView(consoleText);
        consolePanel.addView(scroll, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 175));
        consolePanel.setPadding(0, 0, 0, AndroidUtilities.navigationBarHeight);

        root.addView(consolePanel, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        outerRoot.addView(root, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        fragmentView = outerRoot;
        org.telegram.ui.Components.Bulletin.addDelegate(this, new org.telegram.ui.Components.Bulletin.Delegate() {
            @Override
            public int getBottomOffset(int tag) {
                return AndroidUtilities.navigationBarHeight;
            }
        });
        loadProject();
        return fragmentView;
    }

    private TextView makeToolbarPill(Context ctx, String text, boolean active) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        tv.setTypeface(AndroidUtilities.bold());
        tv.setTextColor(active ? Color.WHITE : AuraUiHelper.textSecondary());
        tv.setBackground(AuraUiHelper.makeRippleRoundedDrawable(active ? AuraUiHelper.accentBlue() : Color.TRANSPARENT, 0, 11));
        tv.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(5), AndroidUtilities.dp(12), AndroidUtilities.dp(5));
        return tv;
    }

    private TextView makeImageStudioPillBtn(Context ctx, String label, boolean accent, View.OnClickListener onClick) {
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        tv.setTypeface(AndroidUtilities.bold());
        tv.setTextColor(accent ? Color.WHITE : AuraUiHelper.textPrimary());
        tv.setBackground(AuraUiHelper.makeRippleRoundedDrawable(
                accent ? AuraUiHelper.accentBlue() : AuraUiHelper.surfaceAltBg(), 0, 18));
        tv.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(6), AndroidUtilities.dp(12), AndroidUtilities.dp(6));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = AndroidUtilities.dp(3);
        lp.rightMargin = AndroidUtilities.dp(3);
        tv.setLayoutParams(lp);
        tv.setOnClickListener(onClick);
        return tv;
    }

    private void setSourceMode(Context ctx, boolean showSource) {
        sourceMode = showSource;
        if (tabPreviewBtn != null && tabSourceBtn != null) {
            tabPreviewBtn.setTextColor(!showSource ? Color.WHITE : AuraUiHelper.textSecondary());
            tabPreviewBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(
                    !showSource ? AuraUiHelper.accentBlue() : Color.TRANSPARENT, 0, 11));
            tabSourceBtn.setTextColor(showSource ? Color.WHITE : AuraUiHelper.textSecondary());
            tabSourceBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(
                    showSource ? AuraUiHelper.accentBlue() : Color.TRANSPARENT, 0, 11));
        }
        if (showSource) {
            String fullSrc = readResolvedPreviewText(ctx);
            int lines = fullSrc.isEmpty() ? 0 : fullSrc.split("\n", -1).length;
            String display = fullSrc.length() > 24000 ? (fullSrc.substring(0, 24000) + "\n... [truncated]") : fullSrc;
            if (sourceStatsTv != null) {
                sourceStatsTv.setText(lines + " lines \u00B7 " + AuraCacheManager.formatBytes(fullSrc.length()));
            }
            if (sourceCodeTv != null) {
                sourceCodeTv.setText(display);
            }
            if (webWrap != null) webWrap.setVisibility(View.GONE);
            if (sourcePanel != null) sourcePanel.setVisibility(View.VISIBLE);
        } else {
            if (sourcePanel != null) sourcePanel.setVisibility(View.GONE);
            if (webWrap != null) webWrap.setVisibility(View.VISIBLE);
        }
    }

    private void cycleViewport(Context ctx) {
        int screenW = ctx.getResources().getDisplayMetrics().widthPixels;
        int maxFramedDp = Math.max(240, (int) ((screenW - AndroidUtilities.dp(24)) / AndroidUtilities.density));
        if (maxFramedDp <= 360) {
            viewportMode = (viewportMode == VIEWPORT_FULL) ? VIEWPORT_MOBILE : VIEWPORT_FULL;
        } else {
            viewportMode = (viewportMode + 1) % 3;
        }
        if (webFrame == null || webWrap == null) return;
        if (sourceMode) {
            setSourceMode(ctx, false);
        }
        if (viewportMode == VIEWPORT_FULL) {
            webFrame.setBackgroundColor(AuraUiHelper.cardBg());
            webFrame.setPadding(0, 0, 0, 0);
            webFrame.setLayoutParams(LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT, Gravity.CENTER_HORIZONTAL));
            if (viewportBtn != null) viewportBtn.setText("Full");
        } else {
            int wantDp = viewportMode == VIEWPORT_MOBILE ? 320 : 520;
            int actualDp = Math.min(maxFramedDp, wantDp);
            int targetPx = AndroidUtilities.dp(actualDp);
            webFrame.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.cardBg(), AuraUiHelper.cardBorder(), 14));
            webFrame.setPadding(AndroidUtilities.dp(2), AndroidUtilities.dp(2), AndroidUtilities.dp(2), AndroidUtilities.dp(2));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(targetPx, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER_HORIZONTAL);
            lp.topMargin = AndroidUtilities.dp(10);
            lp.bottomMargin = AndroidUtilities.dp(10);
            webFrame.setLayoutParams(lp);
            if (viewportBtn != null) viewportBtn.setText(actualDp + "dp");
        }
    }

    private boolean isAllowedPreviewUri(Uri uri, boolean isNavigation) {
        if (uri == null) return false;
        String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase(Locale.US) : "";
        if ("about".equals(scheme)) {
            return "about:blank".equalsIgnoreCase(uri.toString());
        }
        if ("data".equals(scheme) || "blob".equals(scheme)) {
            return !isNavigation;
        }
        if ("file".equals(scheme)) {
            File dir = previewProjectDir;
            String path = uri.getPath();
            if (dir == null || TextUtils.isEmpty(path)) return false;
            try {
                File candFile = new File(path).getCanonicalFile();
                String cand = candFile.getPath();
                String normSlash = cand.replace('\\', '/');
                if (normSlash.contains("/.sessions/") || normSlash.contains("/sessions/")
                        || normSlash.contains("/memory/") || normSlash.contains("/.undo/")) {
                    return false;
                }
                File wsRoot = AuraAiWorkspace.getRoot(ApplicationLoader.applicationContext).getCanonicalFile();
                File projRoot = new File(wsRoot, "projects").getCanonicalFile();
                if (dir.equals(wsRoot) || dir.equals(projRoot)) {
                    File tgt = previewTargetFile;
                    if (tgt != null && candFile.equals(tgt)) return true;
                    if (isNavigation && !TextUtils.isEmpty(uri.getFragment()) && candFile.equals(dir)) return true;
                    return false;
                }
                if (isNavigation && !TextUtils.isEmpty(uri.getFragment()) && previewTargetFile != null && candFile.equals(previewTargetFile)) {
                    return true;
                }
                String base = dir.getCanonicalPath();
                return cand.equals(base) || cand.startsWith(base.endsWith(File.separator) ? base : (base + File.separator));
            } catch (Throwable e) {
                return false;
            }
        }
        if ("http".equals(scheme) || "https".equals(scheme)) {
            return uri.getPort() != 8765 && (isNavigation
                    ? AuraCloudBrowserEngine.isSafePublicUrl(uri.toString())
                    : AuraCloudBrowserEngine.isSafePublicUrlResolved(uri.toString()));
        }
        return false;
    }

    private File resolvePreviewFile(Context ctx) throws Exception {
        File f = AuraAiWorkspace.resolveSafe(ctx, relPath);
        if (f.isDirectory()) f = new File(f, "index.html");
        File canonTarget = f.getCanonicalFile();
        previewTargetFile = canonTarget;
        File parent = canonTarget.getParentFile();
        previewProjectDir = parent != null ? parent.getCanonicalFile() : canonTarget;
        return canonTarget;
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
                boolean dark = AuraUiHelper.isDarkSurface();
                String bg = dark ? "#12161d" : "#ffffff";
                String fg = dark ? "#e2e8f0" : "#0f172a";
                webView.loadDataWithBaseURL(null, "<html><body style='background:" + bg + ";color:" + fg + ";font-family:sans-serif;padding:24px'><h3>File not found</h3><p>" + escHtml(relPath) + "</p></body></html>", "text/html", "UTF-8", null);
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
                String textCol = dark ? "#e2e8f0" : "#334155";
                if (imageCanvasMode == 1) {
                    bg = "#0b0f17";
                    textCol = "#e2e8f0";
                } else if (imageCanvasMode == 2) {
                    bg = "#ffffff";
                    textCol = "#334155";
                } else if (imageCanvasMode == 3) {
                    bg = "#f8fafc;background-image:linear-gradient(45deg,#cbd5e1 25%,transparent 25%),linear-gradient(-45deg,#cbd5e1 25%,transparent 25%),linear-gradient(45deg,transparent 75%,#cbd5e1 75%),linear-gradient(-45deg,transparent 75%,#cbd5e1 75%);background-size:18px 18px;background-position:0 0,0 9px,9px -9px,-9px 0";
                    textCol = "#0f172a";
                }
                String cardBg = (imageCanvasMode == 1 || (imageCanvasMode == 0 && dark)) ? "#19202b" : "#ffffff";
                String border = (imageCanvasMode == 1 || (imageCanvasMode == 0 && dark)) ? "#2b3544" : "#e2e8f0";
                String imgUrl = Uri.fromFile(f).toString();
                String baseUrl = Uri.fromFile(f.getParentFile()).toString() + "/";

                String imgHtml = "<!doctype html><html><head><meta name='viewport' content='width=device-width,initial-scale=1,maximum-scale=5,user-scalable=yes'>"
                        + "<style>body{margin:0;min-height:100vh;display:flex;flex-direction:column;align-items:center;justify-content:center;"
                        + "background:" + bg + ";font-family:system-ui,sans-serif;padding:16px 16px 84px;box-sizing:border-box;gap:12px}"
                        + "img{max-width:100%;max-height:70vh;height:auto;border-radius:14px;border:1px solid " + border + ";"
                        + "background:" + cardBg + ";box-shadow:0 8px 24px rgba(15,23,42,.12)}"
                        + ".cap{background:" + cardBg + ";color:" + textCol + ";border:1px solid " + border + ";padding:6px 14px;"
                        + "border-radius:999px;font-size:12px;font-weight:600;max-width:100%;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}</style></head>"
                        + "<body><img src=\"" + escHtml(imgUrl) + "\" alt=\"" + escHtml(f.getName()) + "\"/>"
                        + "<div class='cap'>" + escHtml(f.getName()) + " \u00B7 " + escHtml(dims + sizeTxt) + "</div></body></html>";
                lastLoadedModifiedMs = f.lastModified();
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
            java.util.regex.Matcher hm = java.util.regex.Pattern.compile("(?i)<head(?:\\s[^>]*)?>").matcher(html);
            if (hm.find()) {
                html = hm.replaceFirst(java.util.regex.Matcher.quoteReplacement(hm.group(0) + shimHead));
            } else {
                java.util.regex.Matcher dm = java.util.regex.Pattern.compile("(?is)^\\s*<!doctype[^>]*>").matcher(html);
                if (dm.find()) {
                    html = html.substring(0, dm.end()) + shimHead + html.substring(dm.end());
                } else {
                    html = shimHead + html;
                }
            }
            lastLoadedModifiedMs = f.lastModified();
            String baseUrl = Uri.fromFile(f.getParentFile()).toString() + "/";
            webView.loadDataWithBaseURL(baseUrl, html, "text/html", "UTF-8", null);
            if (sourceMode) {
                setSourceMode(ctx, true);
            }
        } catch (Throwable e) {
            AuraUiHelper.showErrorBulletin(this, "Could not load preview");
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
                + "  MainButton: { text:'CONTINUE', isVisible:false, isActive:true, color:'#229af0', textColor:'#ffffff', setText:function(t){this.text=t;}, setParams:function(p){if(p){if(p.text)this.text=p.text;if(p.color)this.color=p.color;if(p.text_color)this.textColor=p.text_color;if(typeof p.is_visible==='boolean')this.isVisible=p.is_visible;if(typeof p.is_active==='boolean')this.isActive=p.is_active;}}, show:function(){this.isVisible=true;}, hide:function(){this.isVisible=false;}, enable:function(){this.isActive=true;}, disable:function(){this.isActive=false;}, showProgress:function(){}, hideProgress:function(){}, onClick:function(fn){this._cb=fn;}, offClick:function(){this._cb=null;} },"
                + "  BackButton: { isVisible:false, show:function(){this.isVisible=true;}, hide:function(){this.isVisible=false;}, onClick:function(fn){this._cb=fn;}, offClick:function(){this._cb=null;} },"
                + "  CloudStorage: { setItem:function(k,v,cb){try{localStorage.setItem('tg_cs_'+k,String(v));if(cb)cb(null,true);}catch(e){if(cb)cb(e);}}, getItem:function(k,cb){try{if(cb)cb(null,localStorage.getItem('tg_cs_'+k)||'');}catch(e){if(cb)cb(e);}}, removeItem:function(k,cb){try{localStorage.removeItem('tg_cs_'+k);if(cb)cb(null,true);}catch(e){if(cb)cb(e);}}, getKeys:function(cb){try{var ks=[];for(var i=0;i<localStorage.length;i++){var n=localStorage.key(i);if(n&&n.indexOf('tg_cs_')===0)ks.push(n.slice(6));}if(cb)cb(null,ks);}catch(e){if(cb)cb(e);}} },"
                + "  HapticFeedback: { impactOccurred:function(){}, notificationOccurred:function(){}, selectionChanged:function(){} },"
                + "  _events: {}, onEvent:function(ev,fn){(this._events[ev]=this._events[ev]||[]).push(fn);}, offEvent:function(ev,fn){if(!this._events[ev])return;this._events[ev]=this._events[ev].filter(function(f){return f!==fn;});},"
                + "  setHeaderColor:function(c){this.headerColor=c;}, setBackgroundColor:function(c){this.backgroundColor=c;},"
                + "  sendData:function(d){console.log('[Telegram.WebApp] sendData:', d);},"
                + "  openLink:function(u){try{window.open(u,'_blank');}catch(e){console.log('[openLink]',u);}},"
                + "  openTelegramLink:function(u){console.log('[Telegram.WebApp] openTelegramLink:', u);},"
                + "  showPopup:function(params,cb){var m=(params&&params.message)||'';var ok=confirm(m);if(cb)cb(ok?'ok':'cancel');},"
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
            if (isFinished) return;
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
                    consoleText.setTextColor(0xFF94A3B8);
                    consoleText.setText("Console ready. No logs or errors.");
                } else {
                    SpannableStringBuilder ssb = new SpannableStringBuilder();
                    int start = Math.max(0, logs.size() - 40);
                    for (int i = start; i < logs.size(); i++) {
                        String line = logs.get(i);
                        int pos = ssb.length();
                        ssb.append(line);
                        if (i < logs.size() - 1) ssb.append("\n");
                        int col = line.startsWith("[ERROR") ? 0xFFFCA5A5
                                : (line.startsWith("[WARNING") ? 0xFFFCD34D : 0xFFCBD5E1);
                        ssb.setSpan(new ForegroundColorSpan(col), pos, pos + line.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    }
                    consoleText.setText(ssb);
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

    private void showImageDetailsSheet(Context ctx) {
        String name = relPath;
        String mime = guessImageMime(relPath);
        String dims = "Unknown";
        String sizeStr = "-";
        try {
            File resolved = resolvePreviewFile(ctx);
            if (resolved.exists() && resolved.isFile()) {
                name = resolved.getName();
                mime = guessImageMime(name);
                sizeStr = AuraCacheManager.formatBytes(resolved.length());
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(resolved.getAbsolutePath(), opts);
                if (opts.outWidth > 0 && opts.outHeight > 0) {
                    dims = opts.outWidth + " \u00D7 " + opts.outHeight + " px";
                }
            }
        } catch (Throwable ignore) {
        }

        LinearLayout container = AuraUiHelper.createBottomSheetRoot(ctx, name, relPath);
        final BottomSheet sheet = new BottomSheet.Builder(ctx, true)
                .setApplyTopPadding(false)
                .setApplyBottomPadding(false)
                .setCustomView(container)
                .create();

        String[][] kv = new String[][]{
                {"Format", mime},
                {"Dimensions", dims},
                {"File Size", sizeStr}
        };
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.surfaceAltBg(), AuraUiHelper.cardBorder(), 12));
        card.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(8), AndroidUtilities.dp(12), AndroidUtilities.dp(8));
        for (int i = 0; i < kv.length; i++) {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0, AndroidUtilities.dp(5), 0, AndroidUtilities.dp(5));
            TextView kTv = new TextView(ctx);
            kTv.setText(kv[i][0]);
            kTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
            kTv.setTextColor(AuraUiHelper.textSecondary());
            row.addView(kTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            TextView vTv = new TextView(ctx);
            vTv.setText(kv[i][1]);
            vTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
            vTv.setTypeface(AndroidUtilities.bold());
            vTv.setTextColor(AuraUiHelper.textPrimary());
            row.addView(vTv);
            card.addView(row);
        }
        container.addView(card, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 6, 0, 12));

        LinearLayout btnRow = new LinearLayout(ctx);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView copyBtn = new TextView(ctx);
        copyBtn.setText("Copy Path");
        copyBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        copyBtn.setTypeface(AndroidUtilities.bold());
        copyBtn.setTextColor(AuraUiHelper.softGrayText());
        copyBtn.setGravity(Gravity.CENTER);
        copyBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.softGrayBg(), 0, 11));
        copyBtn.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(10), AndroidUtilities.dp(12), AndroidUtilities.dp(10));
        copyBtn.setOnClickListener(v -> {
            AuraWebAppHelper.copyToClipboard(ctx, "Image Path", relPath);
            sheet.dismiss();
            AuraUiHelper.showCopyBulletin(this, "Copied " + relPath);
        });
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        cLp.rightMargin = AndroidUtilities.dp(8);
        btnRow.addView(copyBtn, cLp);

        TextView wsBtn = new TextView(ctx);
        wsBtn.setText("Workspace");
        wsBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        wsBtn.setTypeface(AndroidUtilities.bold());
        wsBtn.setTextColor(Color.WHITE);
        wsBtn.setGravity(Gravity.CENTER);
        wsBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.accentBlue(), 0, 11));
        wsBtn.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(10), AndroidUtilities.dp(12), AndroidUtilities.dp(10));
        wsBtn.setOnClickListener(v -> {
            sheet.dismiss();
            presentFragment(new AuraWorkspaceBrowserActivity());
        });
        btnRow.addView(wsBtn, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        container.addView(btnRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        showDialog(sheet);
    }

    private File writeExportFile(Context ctx) throws Exception {
        File resolved = resolvePreviewFile(ctx);
        if (!resolved.exists() || !resolved.isFile()) {
            throw new Exception("File not found: " + relPath);
        }
        File dl = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (dl == null) dl = new File(ctx.getFilesDir(), "cache");
        if (!dl.exists()) dl.mkdirs();
        if (isRasterImageName(resolved.getName())) {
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
        String src = AuraAiWorkspace.readTextRaw(resolved, 524_288);
        String safeName = resolved.getName();
        if (TextUtils.isEmpty(safeName) || "index.html".equals(safeName)) {
            safeName = relPath.replace('/', '_');
        }
        safeName = safeName.replaceAll("[^a-zA-Z0-9._-]", "_");
        if (TextUtils.isEmpty(safeName)) safeName = "preview.html";
        if (!safeName.endsWith(".html") && !safeName.endsWith(".htm") && !safeName.endsWith(".svg")) {
            safeName += ".html";
        }
        File out = new File(dl, safeName);
        AuraAiWorkspace.writeTextRaw(out, src);
        return out;
    }

    private void showInlineSourceEditor(Context ctx) {
        String writeRel = relPath;
        try {
            if (AuraAiWorkspace.resolveSafe(ctx, relPath).isDirectory()) {
                String clean = relPath.replaceAll("/+$", "");
                writeRel = clean.isEmpty() ? "index.html" : (clean + "/index.html");
            }
        } catch (Throwable ignore) {
        }
        final String targetRel = writeRel;
        String current = readResolvedPreviewText(ctx);
        EditText et = AuraUiHelper.createStyledInput(ctx, "HTML / SVG source", current, true);
        et.setTypeface(Typeface.MONOSPACE);
        et.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        et.setMinLines(10);
        et.setMaxLines(18);
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Edit " + targetRel);
        b.setView(AuraUiHelper.wrapDialogField(ctx, et));
        b.setPositiveButton("Save & Reload", null);
        b.setNegativeButton("Cancel", null);
        AlertDialog edDlg = b.create();
        showDialog(edDlg);
        View edPos = edDlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
        if (edPos != null) {
            edPos.setOnClickListener(v -> {
                AuraAiWorkspace.EditResult er = AuraAiWorkspace.writeFile(ctx, targetRel, et.getText() != null ? et.getText().toString() : "");
                if (!er.ok) {
                    AuraUiHelper.showErrorBulletin(this, er.message);
                    return;
                }
                edDlg.dismiss();
                AuraUiHelper.showSuccessBulletin(this, "Saved " + targetRel);
                loadProject();
            });
        }
    }

    private void exportHtml(Context ctx) {
        final Context app = ctx.getApplicationContext();
        Thread expT = new Thread(() -> {
            try {
                File out = writeExportFile(app);
                AndroidUtilities.runOnUIThread(() -> {
                    if (!isFinished && getParentActivity() != null) {
                        AuraUiHelper.showSuccessBulletin(this, "Exported to " + out.getName());
                    }
                });
            } catch (Throwable e) {
                AndroidUtilities.runOnUIThread(() -> {
                    if (!isFinished && getParentActivity() != null) {
                        AuraUiHelper.showErrorBulletin(this, "Could not export file");
                    }
                });
            }
        }, "AuraPreviewExport");
        expT.setDaemon(true);
        expT.start();
    }

    private void shareHtml(Context ctx) {
        final Context app = ctx.getApplicationContext();
        Thread shareT = new Thread(() -> {
            try {
                File out = writeExportFile(app);
                AndroidUtilities.runOnUIThread(() -> {
                    Context act = getParentActivity();
                    if (isFinished || act == null) return;
                    try {
                        Uri uri = FileProvider.getUriForFile(act, ApplicationLoader.getApplicationId() + ".provider", out);
                        Intent i = new Intent(Intent.ACTION_SEND);
                        String shareMime = isRasterImageName(out.getName())
                                ? guessImageMime(out.getName())
                                : (out.getName().toLowerCase(Locale.US).endsWith(".svg") ? "image/svg+xml" : "text/html");
                        i.setType(shareMime);
                        i.putExtra(Intent.EXTRA_STREAM, uri);
                        i.putExtra(Intent.EXTRA_SUBJECT, out.getName());
                        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        act.startActivity(Intent.createChooser(i, "Share " + out.getName()));
                    } catch (Throwable se) {
                        AuraUiHelper.showErrorBulletin(this, "Could not share file");
                    }
                });
            } catch (Throwable e) {
                AndroidUtilities.runOnUIThread(() -> {
                    if (!isFinished && getParentActivity() != null) {
                        AuraUiHelper.showErrorBulletin(this, "Could not share file");
                    }
                });
            }
        }, "AuraPreviewShare");
        shareT.setDaemon(true);
        shareT.start();
    }

    private void promptPublishLive(final Context ctx) {
        if (publishing) {
            AuraUiHelper.showInfoBulletin(this, "Publish already in progress...");
            return;
        }
        try {
            File f = resolvePreviewFile(ctx);
            if (!f.exists() || !f.isFile()) {
                AuraUiHelper.showErrorBulletin(this, "No HTML project file found to publish");
                return;
            }
            if (isRasterImageName(f.getName())) {
                AuraUiHelper.showInfoBulletin(this, "Publish Live is for HTML Mini Apps — use Export or Share for images");
                return;
            }
            if (f.length() > 524_288L) {
                AuraUiHelper.showErrorBulletin(this, "HTML file exceeds 512 KB publish limit");
                return;
            }
        } catch (Throwable err) {
            AuraUiHelper.showErrorBulletin(this, "Cannot read project file");
            return;
        }
        final String html = readResolvedPreviewText(ctx);
        if (TextUtils.isEmpty(html) || html.startsWith("File not found") || html.startsWith("Error: ")) {
            AuraUiHelper.showErrorBulletin(this, "No valid HTML project content to publish");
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
        final EditText slugEt = AuraUiHelper.createStyledInput(ctx, "URL slug (3-48: a-z, 0-9, -)", baseSlug, false);

        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Publish Live (Free HTTPS)");
        b.setMessage("Hosts this Mini App / website on a public HTTPS URL via AuraGram Cloud Hub.");
        b.setView(AuraUiHelper.wrapDialogField(ctx, titleEt, slugEt));
        b.setPositiveButton("Publish Now", null);
        b.setNegativeButton("Cancel", null);
        final AlertDialog pubDlg = b.create();
        showDialog(pubDlg);
        android.view.View pubPos = pubDlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
        if (pubPos != null) {
            pubPos.setOnClickListener(v -> {
                if (publishing) return;
                final String title = titleEt.getText() != null ? titleEt.getText().toString().trim() : "";
                final String slug = slugEt.getText() != null ? slugEt.getText().toString().trim().toLowerCase(java.util.Locale.US) : "";
                if (!slug.matches("^[a-z0-9][a-z0-9-]{1,46}[a-z0-9]$")) {
                    AuraUiHelper.showErrorBulletin(this, "Enter a valid slug (3-48 chars: a-z, 0-9, hyphens; cannot start/end with '-')");
                    return;
                }
                pubDlg.dismiss();
                publishing = true;
                final Context app = ctx.getApplicationContext();
                AuraUiHelper.showInfoBulletin(this, "Publishing to Cloudflare Hub...");
                Thread pubT = new Thread(() -> {
                    String res;
                    try {
                        res = AuraAiKeyRouter.publishSiteSync(app, html, title, slug);
                    } catch (Throwable err) {
                        res = "ERROR: " + AuraUiHelper.friendlyNetworkError(err, "Could not publish live site");
                    }
                    final String finalRes = res;
                    AndroidUtilities.runOnUIThread(() -> {
                        publishing = false;
                        android.app.Activity act = getParentActivity();
                        if (isFinished || act == null || act.isFinishing() || (Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) return;
                        if (finalRes.startsWith("ERROR:")) {
                            AuraUiHelper.showErrorBulletin(AuraPreviewActivity.this, finalRes);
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
                                    AuraUiHelper.showErrorBulletin(AuraPreviewActivity.this, "No browser available to open URL");
                                }
                            });
                            okDlg.setNeutralButton("Copy URL", (d2, w2) -> {
                                AuraWebAppHelper.copyToClipboard(act, "Published Site URL", fUrl);
                                AuraUiHelper.showCopyBulletin(AuraPreviewActivity.this, "Copied: " + fUrl);
                            });
                        } else {
                            okDlg.setPositiveButton("OK", null);
                        }
                        okDlg.setNegativeButton("Close", null);
                        showDialog(okDlg.create());
                    });
                }, "AuraSitePublish");
                pubT.setDaemon(true);
                pubT.start();
            });
        }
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
        if (headerScrim != null) headerScrim.refresh();
        if (webView != null) {
            try { webView.onResume(); } catch (Throwable ignore) {}
        }
        Context act = getParentActivity();
        if (act != null && lastLoadedModifiedMs > 0L) {
            try {
                File f = resolvePreviewFile(act);
                if (f.exists() && f.lastModified() != lastLoadedModifiedMs) {
                    loadProject();
                }
            } catch (Throwable ignore) {
            }
        }
    }

    @Override
    public void onFragmentDestroy() {
        if (headerScrim != null) {
            headerScrim.detach();
            headerScrim = null;
        }
        org.telegram.ui.Components.Bulletin.removeDelegate(this);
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
