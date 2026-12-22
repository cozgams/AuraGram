package org.auragram;

import android.annotation.SuppressLint;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.BottomSheet;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.LayoutHelper;

import java.util.List;

/**
 * AuraGram v40 Flagship Full-Screen Cloud Browser.
 *
 * Mirrors the clean floating-pill Take-Over / Hand-Back experience:
 *  - Top floating glass pills: [X] | [Cloud browser · live status] | [...]
 *  - Full-screen live WebView (Built-In Agent Browser w/ Desktop Mode + Multi-Tab OR Cloud Chrome Live View)
 *  - Bottom floating control bar: "Aura AI is using the browser [Take over]" <-> "You're in control [Hand back]"
 *  - Bottom 3-icon utility pill when user is in control: [Touch] [Tabs & URL] [Clipboard Paste]
 */
public class AuraCloudBrowserActivity extends BaseFragment implements AuraCloudBrowserEngine.StateListener {

    private String initialUrl;
    private WebView webView;
    private View progressBar;
    private View touchShield;

    private TextView topTitleTv;
    private TextView topSubTv;
    private ImageView controlIconIv;
    private FrameLayout controlIconWrap;
    private TextView controlStatusTv;
    private TextView controlBtnTv;
    private LinearLayout userToolsPill;

    public AuraCloudBrowserActivity() {
        this(null);
    }

    public AuraCloudBrowserActivity(String url) {
        this.initialUrl = url;
    }

    @Override
    public boolean onFragmentCreate() {
        return super.onFragmentCreate();
    }

    @Override
    public void onFragmentDestroy() {
        AuraCloudBrowserEngine.removeListener(this);
        AuraCloudBrowserEngine.detachUi(this);
        if (webView != null) {
            try {
                webView.stopLoading();
                webView.destroy();
            } catch (Throwable ignore) {
            }
            webView = null;
        }
        super.onFragmentDestroy();
    }

    @Override
    public void onPause() {
        super.onPause();
        if (webView != null) {
            try {
                webView.onPause();
            } catch (Throwable ignore) {
            }
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        if (webView != null) {
            try {
                webView.onResume();
            } catch (Throwable ignore) {
            }
        }
        applyState(AuraCloudBrowserEngine.getState());
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    public View createView(Context context) {
        actionBar.setAddToContainer(false);

        FrameLayout root = new FrameLayout(context);
        root.setBackgroundColor(AuraUiHelper.pageBg());

        // 1. Full-screen WebView
        webView = new WebView(context);
        webView.setBackgroundColor(Color.WHITE);
        configureWebView(context, webView);
        root.addView(webView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        // 2. Thin 2dp load progress indicator below status bar
        progressBar = new View(context);
        progressBar.setBackgroundColor(AuraUiHelper.accentBlue());
        progressBar.setVisibility(View.GONE);
        int topInset = Math.max(AndroidUtilities.statusBarHeight, AndroidUtilities.dp(24));
        root.addView(progressBar, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 2, Gravity.TOP, 0, topInset / AndroidUtilities.density, 0, 0));

        // 3. Transparent touch shield while AI is actively driving (prevents accidental clicks)
        touchShield = new View(context);
        touchShield.setClickable(true);
        touchShield.setFocusable(false);
        touchShield.setBackgroundColor(Color.TRANSPARENT);
        touchShield.setVisibility(View.GONE);
        touchShield.setOnClickListener(v -> AuraUiHelper.showInfoBulletin(this, "Tap 'Take over' below to control the browser."));
        root.addView(touchShield, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        // 4. Floating Top Glass Bar: [X]   [Cloud browser / subtitle]   [...]
        LinearLayout topBar = new LinearLayout(context);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(AndroidUtilities.dp(14), topInset + AndroidUtilities.dp(8), AndroidUtilities.dp(14), AndroidUtilities.dp(8));

        FrameLayout closeBtn = makeCircleGlassBtn(context, R.drawable.msg_close);
        closeBtn.setContentDescription("Close browser");
        closeBtn.setOnClickListener(v -> finishFragment());
        topBar.addView(closeBtn, LayoutHelper.createLinear(44, 44));

        LinearLayout centerPill = new LinearLayout(context);
        centerPill.setOrientation(LinearLayout.VERTICAL);
        centerPill.setGravity(Gravity.CENTER);
        centerPill.setPadding(AndroidUtilities.dp(16), AndroidUtilities.dp(7), AndroidUtilities.dp(16), AndroidUtilities.dp(7));
        centerPill.setBackground(makeGlassPillDrawable(24));
        if (Build.VERSION.SDK_INT >= 21) centerPill.setElevation(AndroidUtilities.dp(4));

        topTitleTv = new TextView(context);
        topTitleTv.setText("Cloud browser");
        topTitleTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
        topTitleTv.setTypeface(AndroidUtilities.bold());
        topTitleTv.setTextColor(AuraUiHelper.textPrimary());
        topTitleTv.setSingleLine(true);
        topTitleTv.setEllipsize(TextUtils.TruncateAt.END);
        topTitleTv.setGravity(Gravity.CENTER);
        centerPill.addView(topTitleTv, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));

        topSubTv = new TextView(context);
        topSubTv.setText("Ready · Built-In");
        topSubTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        topSubTv.setTextColor(AuraUiHelper.textSecondary());
        topSubTv.setSingleLine(true);
        topSubTv.setEllipsize(TextUtils.TruncateAt.END);
        topSubTv.setGravity(Gravity.CENTER);
        centerPill.addView(topSubTv, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));

        centerPill.setOnClickListener(v -> showUrlAndTabsSheet(context));
        LinearLayout.LayoutParams centerLp = new LinearLayout.LayoutParams(0, LayoutHelper.WRAP_CONTENT, 1f);
        centerLp.setMargins(AndroidUtilities.dp(10), 0, AndroidUtilities.dp(10), 0);
        topBar.addView(centerPill, centerLp);

        FrameLayout moreBtn = makeCircleGlassBtn(context, R.drawable.ic_ab_other);
        moreBtn.setContentDescription("Browser options");
        moreBtn.setOnClickListener(v -> showOverflowMenu(context, v));
        topBar.addView(moreBtn, LayoutHelper.createLinear(44, 44));

        root.addView(topBar, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.TOP));

        // 5. Floating Bottom Dock (Control Pill + 3-Icon User Toolbar Pill)
        LinearLayout bottomDock = new LinearLayout(context);
        bottomDock.setOrientation(LinearLayout.VERTICAL);
        bottomDock.setGravity(Gravity.CENTER_HORIZONTAL);
        int navInset = Math.max(AndroidUtilities.navigationBarHeight, AndroidUtilities.dp(12));
        bottomDock.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(6), AndroidUtilities.dp(14), navInset + AndroidUtilities.dp(10));

        LinearLayout controlBar = new LinearLayout(context);
        controlBar.setOrientation(LinearLayout.HORIZONTAL);
        controlBar.setGravity(Gravity.CENTER_VERTICAL);
        controlBar.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(10), AndroidUtilities.dp(10), AndroidUtilities.dp(10));
        controlBar.setBackground(makeGlassPillDrawable(28));
        if (Build.VERSION.SDK_INT >= 21) controlBar.setElevation(AndroidUtilities.dp(6));

        controlIconWrap = new FrameLayout(context);
        controlIconIv = new ImageView(context);
        controlIconIv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        controlIconWrap.addView(controlIconIv, LayoutHelper.createFrame(18, 18, Gravity.CENTER));
        controlBar.addView(controlIconWrap, LayoutHelper.createLinear(32, 32, Gravity.CENTER_VERTICAL, 0, 0, 10, 0));

        controlStatusTv = new TextView(context);
        controlStatusTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
        controlStatusTv.setTypeface(AndroidUtilities.bold());
        controlStatusTv.setTextColor(AuraUiHelper.textPrimary());
        controlStatusTv.setSingleLine(true);
        controlStatusTv.setEllipsize(TextUtils.TruncateAt.END);
        controlBar.addView(controlStatusTv, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, Gravity.CENTER_VERTICAL, 0, 0, 10, 0));

        controlBtnTv = new TextView(context);
        controlBtnTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f);
        controlBtnTv.setTypeface(AndroidUtilities.bold());
        controlBtnTv.setTextColor(Color.WHITE);
        controlBtnTv.setGravity(Gravity.CENTER);
        controlBtnTv.setPadding(AndroidUtilities.dp(18), AndroidUtilities.dp(10), AndroidUtilities.dp(18), AndroidUtilities.dp(10));
        controlBtnTv.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.accentBlue(), 0, 22));
        controlBtnTv.setOnClickListener(v -> {
            AuraCloudBrowserEngine.SessionState st = AuraCloudBrowserEngine.getState();
            if (st.userTookOver) {
                AuraCloudBrowserEngine.handBack(context);
                AuraUiHelper.showSuccessBulletin(this, "Handed control back to Aura AI");
            } else {
                AuraCloudBrowserEngine.takeOver();
            }
        });
        controlBar.addView(controlBtnTv, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));
        bottomDock.addView(controlBar, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        // Compact 3-Icon Floating Pill shown when user is in control (Touch · Tabs/URL · Paste)
        userToolsPill = new LinearLayout(context);
        userToolsPill.setOrientation(LinearLayout.HORIZONTAL);
        userToolsPill.setGravity(Gravity.CENTER);
        userToolsPill.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(6), AndroidUtilities.dp(8), AndroidUtilities.dp(6));
        userToolsPill.setBackground(makeGlassPillDrawable(22));
        if (Build.VERSION.SDK_INT >= 21) userToolsPill.setElevation(AndroidUtilities.dp(4));

        View touchBtn = makeToolIconBtn(context, R.drawable.msg_select, "Touch mode", true);
        touchBtn.setOnClickListener(v -> {
            AndroidUtilities.hideKeyboard(webView);
            AuraUiHelper.showInfoBulletin(this, "Touch control active — tap, scroll, or type directly");
        });
        userToolsPill.addView(touchBtn, LayoutHelper.createLinear(44, 34, 0, 0, 4, 0));

        View tabsBtn = makeToolIconBtn(context, R.drawable.msg_folders, "Tabs & URL", false);
        tabsBtn.setOnClickListener(v -> showUrlAndTabsSheet(context));
        userToolsPill.addView(tabsBtn, LayoutHelper.createLinear(44, 34, 4, 0, 4, 0));

        View pasteBtn = makeToolIconBtn(context, R.drawable.msg_copy, "Paste clipboard", false);
        pasteBtn.setOnClickListener(v -> pasteClipboardIntoBrowser(context));
        userToolsPill.addView(pasteBtn, LayoutHelper.createLinear(44, 34, 4, 0, 0, 0));

        bottomDock.addView(userToolsPill, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL, 0, 10, 0, 0));
        root.addView(bottomDock, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.BOTTOM));

        // Attach to engine & load initial target
        AuraCloudBrowserEngine.attachUi(this, webView);
        AuraCloudBrowserEngine.addListener(this);

        AuraCloudBrowserEngine.SessionState st = AuraCloudBrowserEngine.getState();
        String targetUrl;
        if (!TextUtils.isEmpty(st.remoteLiveUrl)) {
            targetUrl = st.remoteLiveUrl;
        } else if (!TextUtils.isEmpty(initialUrl)) {
            targetUrl = AuraCloudBrowserEngine.normalizeUrl(initialUrl);
            AuraCloudBrowserEngine.updatePageMeta(targetUrl, "Loading...");
        } else if (!TextUtils.isEmpty(st.currentUrl)) {
            targetUrl = st.currentUrl;
        } else {
            targetUrl = "https://www.google.com";
            AuraCloudBrowserEngine.takeOver();
            AuraCloudBrowserEngine.updatePageMeta(targetUrl, "Google");
        }
        webView.loadUrl(targetUrl);
        applyState(AuraCloudBrowserEngine.getState());

        fragmentView = root;
        return fragmentView;
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void configureWebView(Context ctx, WebView wv) {
        WebSettings ws = wv.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setDatabaseEnabled(true);
        ws.setUseWideViewPort(true);
        ws.setLoadWithOverviewMode(true);
        ws.setBuiltInZoomControls(true);
        ws.setDisplayZoomControls(false);
        ws.setSupportMultipleWindows(false);
        ws.setMediaPlaybackRequiresUserGesture(false);
        if (AuraCloudBrowserEngine.isDesktopMode(ctx)) {
            ws.setUserAgentString(AuraCloudBrowserEngine.DESKTOP_UA);
        }
        try {
            CookieManager cm = CookieManager.getInstance();
            cm.setAcceptCookie(true);
            if (Build.VERSION.SDK_INT >= 21) cm.setAcceptThirdPartyCookies(wv, true);
        } catch (Throwable ignore) {
        }
        wv.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri u = request != null ? request.getUrl() : null;
                if (u == null) return false;
                String scheme = u.getScheme();
                if ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) {
                    return false;
                }
                return true;
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                super.onPageStarted(view, url, favicon);
                if (progressBar != null) progressBar.setVisibility(View.VISIBLE);
                AuraCloudBrowserEngine.updatePageMeta(url, view.getTitle());
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if (progressBar != null) progressBar.setVisibility(View.GONE);
                AuraCloudBrowserEngine.updatePageMeta(url, view.getTitle());
                Context app = view.getContext();
                if (app != null) AuraCloudBrowserEngine.captureActiveWebViewThumbnailAsync(app);
            }
        });
        wv.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onReceivedTitle(WebView view, String title) {
                super.onReceivedTitle(view, title);
                AuraCloudBrowserEngine.updatePageMeta(view.getUrl(), title);
            }
        });
    }

    @Override
    public void onBrowserStateChanged(AuraCloudBrowserEngine.SessionState state) {
        applyState(state);
    }

    private void applyState(AuraCloudBrowserEngine.SessionState st) {
        if (st == null || topTitleTv == null) return;
        Context ctx = getParentActivity();
        boolean remote = !TextUtils.isEmpty(st.remoteLiveUrl);

        if ("Taking control...".equals(st.statusText)) {
            topTitleTv.setText("Taking control...");
            topSubTv.setVisibility(View.GONE);
        } else {
            topTitleTv.setText(remote ? (st.remoteProvider + " browser") : "Cloud browser");
            topSubTv.setVisibility(View.VISIBLE);
            String sub = !TextUtils.isEmpty(st.statusText) ? st.statusText : (!TextUtils.isEmpty(st.pageTitle) ? st.pageTitle : st.currentUrl);
            if (TextUtils.isEmpty(sub)) sub = ctx != null ? AuraCloudBrowserEngine.getEngineShortLabel(ctx) : "Ready";
            topSubTv.setText(sub);
        }

        if (st.userTookOver) {
            touchShield.setVisibility(View.GONE);
            controlStatusTv.setText("You're in control");
            controlBtnTv.setText("Hand back");
            controlIconWrap.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.softGrayBg(), AuraUiHelper.cardBorder(), 16));
            controlIconIv.setImageResource(R.drawable.msg_contact);
            controlIconIv.setColorFilter(AuraUiHelper.textPrimary());
            userToolsPill.setVisibility(View.VISIBLE);
        } else {
            touchShield.setVisibility(st.aiDriving ? View.VISIBLE : View.GONE);
            controlStatusTv.setText(st.aiDriving ? "Aura AI is using the browser" : "Aura AI browser ready");
            controlBtnTv.setText("Take over");
            GradientDrawable aiGrad = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0xFF38A5FF, 0xFF2481CC});
            aiGrad.setCornerRadius(AndroidUtilities.dp(10));
            controlIconWrap.setBackground(aiGrad);
            controlIconIv.setImageResource(R.drawable.aura_ic_ai);
            controlIconIv.setColorFilter(Color.WHITE);
            userToolsPill.setVisibility(View.GONE);
        }
    }

    private void pasteClipboardIntoBrowser(Context ctx) {
        try {
            ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            ClipData clip = cm != null ? cm.getPrimaryClip() : null;
            if (clip == null || clip.getItemCount() == 0) {
                AuraUiHelper.showInfoBulletin(this, "Clipboard is empty");
                return;
            }
            CharSequence cs = clip.getItemAt(0).coerceToText(ctx);
            String txt = cs != null ? cs.toString() : "";
            if (TextUtils.isEmpty(txt)) {
                AuraUiHelper.showInfoBulletin(this, "Clipboard is empty");
                return;
            }
            new Thread(() -> {
                String res = AuraCloudBrowserEngine.runBuiltInAction(ctx, "paste", "", txt, "", "", false);
                AndroidUtilities.runOnUIThread(() -> {
                    if ("PASTED".equals(res)) {
                        AuraUiHelper.showSuccessBulletin(this, "Pasted clipboard into browser");
                    } else {
                        AuraUiHelper.showInfoBulletin(this, "Tap an input box first, then press Paste");
                    }
                });
            }, "AuraCbPaste").start();
        } catch (Throwable t) {
            AuraUiHelper.showErrorBulletin(this, "Paste failed");
        }
    }

    private void showOverflowMenu(Context ctx, View anchor) {
        ItemOptions o = ItemOptions.makeOptions(this, anchor);
        o.add(R.drawable.msg_reset, "Reload Page", () -> {
            if (webView != null) webView.reload();
        });
        boolean desk = AuraCloudBrowserEngine.isDesktopMode(ctx);
        o.add(R.drawable.aura_ic_globe, desk ? "Switch to Mobile View" : "Switch to Desktop View", () -> {
            boolean next = !desk;
            AuraCloudBrowserEngine.setDesktopMode(ctx, next);
            if (webView != null) {
                webView.getSettings().setUserAgentString(next ? AuraCloudBrowserEngine.DESKTOP_UA : null);
                webView.reload();
            }
            AuraUiHelper.showInfoBulletin(this, next ? "Desktop view enabled" : "Mobile view enabled");
        });
        o.add(R.drawable.aura_ic_preview, "Screenshot -> Image Studio", () -> {
            new Thread(() -> {
                String saved = AuraCloudBrowserEngine.captureActiveWebViewScreenshotSync(ctx);
                AndroidUtilities.runOnUIThread(() -> {
                    if (!TextUtils.isEmpty(saved)) {
                        presentFragment(new AuraPreviewActivity(saved));
                    } else {
                        AuraUiHelper.showErrorBulletin(this, "Could not capture screenshot");
                    }
                });
            }, "AuraCbShot").start();
        });
        o.add(R.drawable.aura_ic_cloud_download, "Export Page as PDF (Cloud)", () -> {
            String url = webView != null ? webView.getUrl() : AuraCloudBrowserEngine.getState().currentUrl;
            AuraUiHelper.showInfoBulletin(this, "Rendering PDF via Cloudflare Cloud Browser...");
            new Thread(() -> {
                String res = AuraCloudBrowserEngine.cloudPdf(ctx, url, null, false);
                AndroidUtilities.runOnUIThread(() -> {
                    if (res.startsWith("ERROR:")) {
                        AuraUiHelper.showErrorBulletin(this, res);
                    } else {
                        AuraUiHelper.showSuccessBulletin(this, res);
                    }
                });
            }, "AuraCbPdf").start();
        });
        o.add(R.drawable.aura_ic_key, "Cloud Browser Providers", () -> showProvidersSheet(ctx));
        o.add(R.drawable.msg_copy, "Copy Current URL", () -> {
            String u = webView != null ? webView.getUrl() : AuraCloudBrowserEngine.getState().currentUrl;
            if (!TextUtils.isEmpty(u)) {
                AndroidUtilities.addToClipboard(u);
                AuraUiHelper.showCopyBulletin(this, "URL copied");
            }
        });
        o.add(R.drawable.msg_delete, "Clear Browser Cookies & Data", () -> {
            AuraCloudBrowserEngine.clearBrowserData(ctx);
            AuraUiHelper.showSuccessBulletin(this, "Browser cookies & cache cleared");
        }).makeRed();
        if (!TextUtils.isEmpty(AuraCloudBrowserEngine.getState().remoteSessionId)) {
            o.add(R.drawable.msg_close, "End Remote Cloud Session", () -> {
                new Thread(() -> {
                    String res = AuraCloudBrowserEngine.stopRemoteSession(ctx);
                    AndroidUtilities.runOnUIThread(() -> AuraUiHelper.showInfoBulletin(this, res));
                }, "AuraCbStop").start();
            }).makeRed();
        }
        o.setGravity(Gravity.RIGHT).show();
    }

    private void showUrlAndTabsSheet(Context ctx) {
        BottomSheet.Builder b = new BottomSheet.Builder(ctx, true);
        AuraUiHelper.SheetRootLayout root = AuraUiHelper.createBottomSheetRoot(
                ctx, "Tabs & Address Bar", AuraCloudBrowserEngine.getEngineShortLabel(ctx) + " · " + (AuraCloudBrowserEngine.isDesktopMode(ctx) ? "Desktop" : "Mobile"));

        LinearLayout urlRow = new LinearLayout(ctx);
        urlRow.setOrientation(LinearLayout.HORIZONTAL);
        urlRow.setGravity(Gravity.CENTER_VERTICAL);
        EditText urlEt = AuraUiHelper.createStyledInput(ctx, "https:// or search...", webView != null ? webView.getUrl() : "", false);
        urlRow.addView(urlEt, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 0, 0, 8, 0));

        TextView goBtn = new TextView(ctx);
        goBtn.setText("Go");
        goBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f);
        goBtn.setTypeface(AndroidUtilities.bold());
        goBtn.setTextColor(Color.WHITE);
        goBtn.setPadding(AndroidUtilities.dp(18), AndroidUtilities.dp(12), AndroidUtilities.dp(18), AndroidUtilities.dp(12));
        goBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.accentBlue(), 0, 14));
        urlRow.addView(goBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));
        root.addView(urlRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 8, 0, 12));

        ScrollView sv = new ScrollView(ctx);
        LinearLayout tabsBox = new LinearLayout(ctx);
        tabsBox.setOrientation(LinearLayout.VERTICAL);
        sv.addView(tabsBox, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        root.addView(sv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 10));
        root.setFlexChild(sv, AndroidUtilities.dp(240));

        TextView newTabBtn = new TextView(ctx);
        newTabBtn.setText("+ New Tab");
        newTabBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f);
        newTabBtn.setTypeface(AndroidUtilities.bold());
        newTabBtn.setTextColor(AuraUiHelper.accentBlue());
        newTabBtn.setGravity(Gravity.CENTER);
        newTabBtn.setPadding(AndroidUtilities.dp(16), AndroidUtilities.dp(12), AndroidUtilities.dp(16), AndroidUtilities.dp(12));
        newTabBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 14));
        root.addView(newTabBtn, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        b.setCustomView(root);
        BottomSheet sheet = b.create();
        AuraUiHelper.configureScrollableSheet(sheet, sv, false);

        List<AuraCloudBrowserEngine.TabInfo> tabs = AuraCloudBrowserEngine.getTabsSnapshot();
        int activeIdx = AuraCloudBrowserEngine.getActiveTabIndex();
        for (int i = 0; i < tabs.size(); i++) {
            final int idx = i;
            AuraCloudBrowserEngine.TabInfo t = tabs.get(i);
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(10), AndroidUtilities.dp(10), AndroidUtilities.dp(10));
            row.setBackground(AuraUiHelper.makeRippleRoundedDrawable(
                    idx == activeIdx ? AuraUiHelper.softBlueBg() : AuraUiHelper.surfaceAltBg(),
                    idx == activeIdx ? AuraUiHelper.accentBlue() : AuraUiHelper.cardBorder(), 14));

            LinearLayout col = new LinearLayout(ctx);
            col.setOrientation(LinearLayout.VERTICAL);
            TextView tt = new TextView(ctx);
            tt.setText(TextUtils.isEmpty(t.title) ? "Tab " + (idx + 1) : t.title);
            tt.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f);
            tt.setTypeface(AndroidUtilities.bold());
            tt.setTextColor(idx == activeIdx ? AuraUiHelper.softBlueText() : AuraUiHelper.textPrimary());
            tt.setSingleLine(true);
            tt.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(tt);

            TextView tu = new TextView(ctx);
            tu.setText(t.url);
            tu.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
            tu.setTextColor(AuraUiHelper.textSecondary());
            tu.setSingleLine(true);
            tu.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(tu);

            row.addView(col, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));
            if (tabs.size() > 1) {
                TextView xBtn = new TextView(ctx);
                xBtn.setText("✕");
                xBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f);
                xBtn.setTextColor(AuraUiHelper.textSecondary());
                xBtn.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(6), AndroidUtilities.dp(10), AndroidUtilities.dp(6));
                xBtn.setOnClickListener(v -> {
                    AuraCloudBrowserEngine.closeTab(idx);
                    sheet.dismiss();
                });
                row.addView(xBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));
            }
            row.setOnClickListener(v -> {
                AuraCloudBrowserEngine.setActiveTab(idx);
                sheet.dismiss();
            });
            tabsBox.addView(row, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));
        }

        goBtn.setOnClickListener(v -> {
            String raw = urlEt.getText() != null ? urlEt.getText().toString().trim() : "";
            if (!TextUtils.isEmpty(raw) && webView != null) {
                String target = AuraCloudBrowserEngine.normalizeUrl(raw);
                AuraCloudBrowserEngine.updatePageMeta(target, "Loading...");
                webView.loadUrl(target);
            }
            sheet.dismiss();
        });
        newTabBtn.setOnClickListener(v -> {
            AuraCloudBrowserEngine.addNewTab("https://www.google.com");
            sheet.dismiss();
        });

        showDialog(sheet);
    }

    public static void showProvidersSheet(BaseFragment host, Context ctx) {
        BottomSheet.Builder b = new BottomSheet.Builder(ctx, true);
        AuraUiHelper.SheetRootLayout root = AuraUiHelper.createBottomSheetRoot(
                ctx, "Cloud Browser Providers", "Zero-key Cloudflare + Built-In work out of the box. Add optional free Cloud Chrome keys below.");

        ScrollView sv = new ScrollView(ctx);
        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        sv.addView(body, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        root.addView(sv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 6, 0, 12));
        root.setFlexChild(sv, AndroidUtilities.dp(340));

        int[] selectedEngine = new int[]{AuraCloudBrowserEngine.getEngineMode(ctx)};
        TextView[] radioViews = new TextView[AuraCloudBrowserEngine.ENGINE_NAMES.length];
        for (int i = 0; i < AuraCloudBrowserEngine.ENGINE_NAMES.length; i++) {
            final int idx = i;
            TextView pill = new TextView(ctx);
            pill.setText(AuraCloudBrowserEngine.ENGINE_NAMES[i]);
            pill.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
            pill.setTypeface(AndroidUtilities.bold());
            pill.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(11), AndroidUtilities.dp(14), AndroidUtilities.dp(11));
            radioViews[i] = pill;
            pill.setOnClickListener(v -> {
                selectedEngine[0] = idx;
                for (int j = 0; j < radioViews.length; j++) {
                    boolean on = (j == selectedEngine[0]);
                    radioViews[j].setTextColor(on ? Color.WHITE : AuraUiHelper.textPrimary());
                    radioViews[j].setBackground(AuraUiHelper.makeRippleRoundedDrawable(
                            on ? AuraUiHelper.accentBlue() : AuraUiHelper.surfaceAltBg(),
                            on ? 0 : AuraUiHelper.cardBorder(), 12));
                }
            });
            body.addView(pill, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));
        }
        radioViews[selectedEngine[0]].performClick();

        EditText kernelEt = AuraUiHelper.createStyledInput(ctx, "Kernel API Key (~$5/mo free, optional)", AuraCloudBrowserEngine.getProviderKey(ctx, AuraCloudBrowserEngine.ENGINE_KERNEL), false);
        EditText steelEt = AuraUiHelper.createStyledInput(ctx, "Steel.dev API Key ($30 free credit, optional)", AuraCloudBrowserEngine.getProviderKey(ctx, AuraCloudBrowserEngine.ENGINE_STEEL), false);
        EditText hyperEt = AuraUiHelper.createStyledInput(ctx, "Hyperbrowser API Key (5k free, optional)", AuraCloudBrowserEngine.getProviderKey(ctx, AuraCloudBrowserEngine.ENGINE_HYPERBROWSER), false);
        EditText selfSteelEt = AuraUiHelper.createStyledInput(ctx, "Self-Hosted Steel URL (e.g. https://vm:3000)", AuraCloudBrowserEngine.getSelfHostedSteelUrl(ctx), false);

        body.addView(kernelEt, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 6, 0, 8));
        body.addView(steelEt, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));
        body.addView(hyperEt, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));
        body.addView(selfSteelEt, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 4));

        TextView saveBtn = new TextView(ctx);
        saveBtn.setText("Save Cloud Browser Config");
        saveBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
        saveBtn.setTypeface(AndroidUtilities.bold());
        saveBtn.setTextColor(Color.WHITE);
        saveBtn.setGravity(Gravity.CENTER);
        saveBtn.setPadding(AndroidUtilities.dp(18), AndroidUtilities.dp(13), AndroidUtilities.dp(18), AndroidUtilities.dp(13));
        saveBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.accentBlue(), 0, 14));
        root.addView(saveBtn, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        b.setCustomView(root);
        BottomSheet sheet = b.create();
        AuraUiHelper.configureScrollableSheet(sheet, sv, false);

        saveBtn.setOnClickListener(v -> {
            AuraCloudBrowserEngine.setEngineMode(ctx, selectedEngine[0]);
            AuraCloudBrowserEngine.setProviderKey(ctx, AuraCloudBrowserEngine.ENGINE_KERNEL, kernelEt.getText().toString());
            AuraCloudBrowserEngine.setProviderKey(ctx, AuraCloudBrowserEngine.ENGINE_STEEL, steelEt.getText().toString());
            AuraCloudBrowserEngine.setProviderKey(ctx, AuraCloudBrowserEngine.ENGINE_HYPERBROWSER, hyperEt.getText().toString());
            AuraCloudBrowserEngine.setSelfHostedSteelUrl(ctx, selfSteelEt.getText().toString());
            sheet.dismiss();
            AuraUiHelper.showSuccessBulletin(host, "Cloud Browser settings saved (" + AuraCloudBrowserEngine.getEngineShortLabel(ctx) + ")");
        });
        host.showDialog(sheet);
    }

    private void showProvidersSheet(Context ctx) {
        showProvidersSheet(this, ctx);
    }

    private FrameLayout makeCircleGlassBtn(Context ctx, int iconRes) {
        FrameLayout f = new FrameLayout(ctx);
        f.setBackground(makeGlassPillDrawable(22));
        if (Build.VERSION.SDK_INT >= 21) f.setElevation(AndroidUtilities.dp(4));
        ImageView iv = new ImageView(ctx);
        iv.setImageResource(iconRes);
        iv.setColorFilter(AuraUiHelper.textPrimary());
        iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        f.addView(iv, LayoutHelper.createFrame(20, 20, Gravity.CENTER));
        return f;
    }

    private View makeToolIconBtn(Context ctx, int iconRes, String desc, boolean active) {
        FrameLayout f = new FrameLayout(ctx);
        f.setContentDescription(desc);
        f.setBackground(AuraUiHelper.makeRippleRoundedDrawable(active ? AuraUiHelper.softBlueBg() : Color.TRANSPARENT, 0, 14));
        ImageView iv = new ImageView(ctx);
        iv.setImageResource(iconRes);
        iv.setColorFilter(active ? AuraUiHelper.accentBlue() : AuraUiHelper.textSecondary());
        iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        f.addView(iv, LayoutHelper.createFrame(20, 20, Gravity.CENTER));
        return f;
    }

    private GradientDrawable makeGlassPillDrawable(int radiusDp) {
        int bg = AuraUiHelper.isDarkSurface() ? 0xEE1E293B : 0xF5FFFFFF;
        int stroke = AuraUiHelper.isDarkSurface() ? 0x33FFFFFF : 0x1F000000;
        return AuraUiHelper.makeRoundedDrawable(bg, stroke, radiusDp);
    }
}
