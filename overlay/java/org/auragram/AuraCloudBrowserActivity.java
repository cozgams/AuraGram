package org.auragram;

import android.app.Activity;
import org.telegram.ui.ActionBar.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.inputmethod.EditorInfo;
import android.webkit.ValueCallback;
import android.webkit.WebView;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.core.content.FileProvider;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.BottomSheet;
import org.telegram.ui.Components.Bulletin;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.LayoutHelper;

import java.io.File;
import java.util.List;

/**
 * AuraGram v40.1 Flagship Full-Screen Cloud Browser.
 *
 * Uses AuraCloudBrowserEngine's persistent WebView so closing [X] back to chat
 * keeps AI browsing alive seamlessly; supports Take over / Hand back, IME lifting,
 * Back-button web history, and zero-occlusion page viewport padding.
 */
public class AuraCloudBrowserActivity extends BaseFragment implements AuraCloudBrowserEngine.StateListener {

    private static final int RC_FILE_CHOOSER = 9642;
    private final String initialUrl;
    private final boolean skipInitialLoad;
    private FrameLayout rootView;
    private FrameLayout webViewSlot;
    private WebView webView;
    private ProgressBar progressBar;
    private ValueCallback<Uri[]> pendingFileCallback;
    private AuraCloudBrowserEngine.FileChooserBridge fileChooserBridge;
    private View touchShield;
    private LinearLayout bottomDock;
    private ViewTreeObserver.OnGlobalLayoutListener kbListener;
    private boolean keyboardOpen = false;

    private FrameLayout closeBtn;
    private ImageView closeIconIv;
    private LinearLayout centerPill;
    private FrameLayout moreBtn;
    private ImageView moreIconIv;
    private LinearLayout controlBar;
    private TextView topTitleTv;
    private TextView topSubTv;
    private ImageView controlIconIv;
    private FrameLayout controlIconWrap;
    private TextView controlStatusTv;
    private TextView controlBtnTv;
    private LinearLayout userToolsPill;
    private final java.util.List<ImageView> toolIconViews = new java.util.ArrayList<>();
    private View backBtn;
    private View fwdBtn;

    public AuraCloudBrowserActivity() {
        this(null, false);
    }

    public AuraCloudBrowserActivity(String url) {
        this(url, false);
    }

    AuraCloudBrowserActivity(String url, boolean skipInitialLoad) {
        this.initialUrl = url;
        this.skipInitialLoad = skipInitialLoad;
    }

    public boolean isUiFinishing() {
        return isFinishing();
    }

    private boolean isLiveWebView() {
        return webView != null && webView == AuraCloudBrowserEngine.getPersistentWebView();
    }

    @Override
    public boolean onBackPressed(boolean invoked) {
        AuraCloudBrowserEngine.SessionState st = AuraCloudBrowserEngine.getState();
        if (st.aiDriving) {
            if (invoked) {
                AuraCloudBrowserEngine.takeOver();
            }
            return false;
        }
        if (!TextUtils.isEmpty(st.remoteBaseUrl) && !TextUtils.isEmpty(st.remoteLiveUrl)) {
            if (invoked) {
                Thread bt = new Thread(() -> AuraCloudBrowserEngine.runBuiltInAction(
                        ApplicationLoader.applicationContext, "back", "", "", "", "", false, true), "AuraCbBack");
                bt.setDaemon(true);
                bt.start();
            }
            return super.onBackPressed(invoked);
        }
        if (isLiveWebView() && webView.canGoBack()) {
            if (invoked) webView.goBack();
            return false;
        }
        return super.onBackPressed(invoked);
    }

    @Override
    public void onFragmentDestroy() {
        if (webView != null) {
            try { AndroidUtilities.hideKeyboard(webView); } catch (Throwable ignore) {}
        }
        if (rootView != null && kbListener != null) {
            try {
                rootView.getViewTreeObserver().removeOnGlobalLayoutListener(kbListener);
            } catch (Throwable ignore) {
            }
            kbListener = null;
        }
        if (pendingFileCallback != null) {
            try { pendingFileCallback.onReceiveValue(null); } catch (Throwable ignore) {}
            pendingFileCallback = null;
        }
        AuraCloudBrowserEngine.clearFileChooserBridge(fileChooserBridge);
        fileChooserBridge = null;
        AuraCloudBrowserEngine.removeListener(this);
        Bulletin.removeDelegate(this);
        // Detach without destroying so AI keeps browsing seamlessly in background!
        AuraCloudBrowserEngine.detachHostContainer(this);
        webView = null;
        super.onFragmentDestroy();
    }

    @Override
    public void onActivityResultFragment(int requestCode, int resultCode, Intent data) {
        super.onActivityResultFragment(requestCode, resultCode, data);
        if (requestCode == RC_FILE_CHOOSER && pendingFileCallback != null) {
            Uri[] result = null;
            if (resultCode == android.app.Activity.RESULT_OK && data != null) {
                if (data.getClipData() != null && data.getClipData().getItemCount() > 0) {
                    int n = data.getClipData().getItemCount();
                    result = new Uri[n];
                    for (int i = 0; i < n; i++) result[i] = data.getClipData().getItemAt(i).getUri();
                } else if (data.getData() != null) {
                    result = new Uri[]{data.getData()};
                }
            }
            try { pendingFileCallback.onReceiveValue(result); } catch (Throwable ignore) {}
            pendingFileCallback = null;
        }
    }

    private void refreshThemeSurface() {
        if (rootView != null) rootView.setBackgroundColor(AuraUiHelper.pageBg());
        if (webViewSlot != null) webViewSlot.setBackgroundColor(AuraUiHelper.cardBg());
        if (closeBtn != null) closeBtn.setBackground(makeGlassPillDrawable(22));
        if (closeIconIv != null) closeIconIv.setColorFilter(AuraUiHelper.textPrimary());
        if (centerPill != null) centerPill.setBackground(makeGlassPillDrawable(24));
        if (moreBtn != null) moreBtn.setBackground(makeGlassPillDrawable(22));
        if (moreIconIv != null) moreIconIv.setColorFilter(AuraUiHelper.textPrimary());
        if (controlBar != null) controlBar.setBackground(makeGlassPillDrawable(28));
        if (userToolsPill != null) userToolsPill.setBackground(makeGlassPillDrawable(22));
        for (ImageView iv : toolIconViews) {
            if (iv != null) iv.setColorFilter(AuraUiHelper.textSecondary());
        }
        if (progressBar != null && Build.VERSION.SDK_INT >= 21) {
            progressBar.setProgressTintList(android.content.res.ColorStateList.valueOf(AuraUiHelper.accentBlue()));
        }
        if (controlBtnTv != null) {
            controlBtnTv.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.accentBlue(), 0, 22));
        }
        if (topTitleTv != null) topTitleTv.setTextColor(AuraUiHelper.textPrimary());
        if (topSubTv != null) topSubTv.setTextColor(AuraUiHelper.textSecondary());
        if (controlStatusTv != null) controlStatusTv.setTextColor(AuraUiHelper.textPrimary());
        applyState(AuraCloudBrowserEngine.getState());
    }

    @Override
    public java.util.ArrayList<org.telegram.ui.ActionBar.ThemeDescription> getThemeDescriptions() {
        java.util.ArrayList<org.telegram.ui.ActionBar.ThemeDescription> list = super.getThemeDescriptions();
        if (list == null) list = new java.util.ArrayList<>();
        list.add(new org.telegram.ui.ActionBar.ThemeDescription(null, 0, null, null, null,
                this::refreshThemeSurface, org.telegram.ui.ActionBar.Theme.key_windowBackgroundGray));
        list.add(new org.telegram.ui.ActionBar.ThemeDescription(null, 0, null, null, null,
                this::refreshThemeSurface, org.telegram.ui.ActionBar.Theme.key_featuredStickers_addButton));
        return list;
    }

    @Override
    public void onResume() {
        super.onResume();
        if (webViewSlot != null && (webView == null || webViewSlot.getChildCount() == 0)) {
            webView = AuraCloudBrowserEngine.attachHostContainer(this, getParentActivity(), webViewSlot);
        }
        if (isLiveWebView()) {
            try {
                webView.onResume();
            } catch (Throwable ignore) {
            }
        }
        applyState(AuraCloudBrowserEngine.getState());
    }

    @Override
    public View createView(Context context) {
        actionBar.setAddToContainer(false);

        rootView = new FrameLayout(context);
        rootView.setBackgroundColor(AuraUiHelper.pageBg());

        int topInset = Math.max(AndroidUtilities.statusBarHeight, AndroidUtilities.dp(24));
        int navInset = Math.max(AndroidUtilities.navigationBarHeight, AndroidUtilities.dp(12));
        int topClearancePx = topInset + AndroidUtilities.dp(62);
        int bottomClearancePx = navInset + AndroidUtilities.dp(74);

        // 1. WebView host slot with clean top/bottom clearance so site headers & login footers are never blocked!
        webViewSlot = new FrameLayout(context);
        webViewSlot.setBackgroundColor(AuraUiHelper.cardBg());
        FrameLayout.LayoutParams slotLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT);
        slotLp.topMargin = topClearancePx;
        slotLp.bottomMargin = bottomClearancePx;
        rootView.addView(webViewSlot, slotLp);

        webView = AuraCloudBrowserEngine.attachHostContainer(this, getParentActivity(), webViewSlot);
        fileChooserBridge = (cb, params) -> {
            if (pendingFileCallback != null) {
                try { pendingFileCallback.onReceiveValue(null); } catch (Throwable ignore) {}
                pendingFileCallback = null;
            }
            android.app.Activity act = getParentActivity();
            if (act == null || isFinishing()) {
                if (cb != null) cb.onReceiveValue(null);
                return false;
            }
            pendingFileCallback = cb;
            try {
                Intent intent = params != null ? params.createIntent() : new Intent(Intent.ACTION_GET_CONTENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE);
                startActivityForResult(intent, RC_FILE_CHOOSER);
                return true;
            } catch (Throwable e) {
                pendingFileCallback = null;
                if (cb != null) cb.onReceiveValue(null);
                return false;
            }
        };
        AuraCloudBrowserEngine.setFileChooserBridge(fileChooserBridge);

        // 2. Thin 2dp real load progress indicator right above WebView
        progressBar = new ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        if (Build.VERSION.SDK_INT >= 21) {
            progressBar.setProgressTintList(android.content.res.ColorStateList.valueOf(AuraUiHelper.accentBlue()));
        }
        progressBar.setVisibility(View.GONE);
        FrameLayout.LayoutParams pbLp = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, AndroidUtilities.dp(3), Gravity.TOP);
        pbLp.topMargin = topClearancePx;
        rootView.addView(progressBar, pbLp);

        // 3. Transparent touch shield over WebView while AI is actively driving
        touchShield = new View(context);
        touchShield.setClickable(true);
        touchShield.setFocusable(false);
        touchShield.setBackgroundColor(Color.TRANSPARENT);
        touchShield.setVisibility(View.GONE);
        touchShield.setOnClickListener(v -> AuraUiHelper.showInfoBulletin(this, "Tap 'Take over' below to control the browser."));
        FrameLayout.LayoutParams shieldLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT);
        shieldLp.topMargin = topClearancePx;
        shieldLp.bottomMargin = bottomClearancePx;
        rootView.addView(touchShield, shieldLp);

        // 4. Floating Top Glass Bar: [X]   [Cloud browser / subtitle]   [...]
        LinearLayout topBar = new LinearLayout(context);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(AndroidUtilities.dp(14), topInset + AndroidUtilities.dp(8), AndroidUtilities.dp(14), AndroidUtilities.dp(8));

        closeBtn = makeCircleGlassBtn(context, R.drawable.msg_close);
        if (closeBtn.getChildCount() > 0 && closeBtn.getChildAt(0) instanceof ImageView) {
            closeIconIv = (ImageView) closeBtn.getChildAt(0);
        }
        closeBtn.setContentDescription("Return to chat");
        closeBtn.setOnClickListener(v -> finishFragment());
        topBar.addView(closeBtn, LayoutHelper.createLinear(44, 44));

        centerPill = new LinearLayout(context);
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

        moreBtn = makeCircleGlassBtn(context, R.drawable.ic_ab_other);
        if (moreBtn.getChildCount() > 0 && moreBtn.getChildAt(0) instanceof ImageView) {
            moreIconIv = (ImageView) moreBtn.getChildAt(0);
        }
        moreBtn.setContentDescription("Browser options");
        moreBtn.setOnClickListener(v -> showOverflowMenu(context, v));
        topBar.addView(moreBtn, LayoutHelper.createLinear(44, 44));

        rootView.addView(topBar, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.TOP));

        // 5. Floating Bottom Dock (Control Pill + 3-Icon User Toolbar Pill)
        bottomDock = new LinearLayout(context);
        bottomDock.setOrientation(LinearLayout.VERTICAL);
        bottomDock.setGravity(Gravity.CENTER_HORIZONTAL);
        bottomDock.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(6), AndroidUtilities.dp(14), navInset + AndroidUtilities.dp(8));

        controlBar = new LinearLayout(context);
        controlBar.setOrientation(LinearLayout.HORIZONTAL);
        controlBar.setGravity(Gravity.CENTER_VERTICAL);
        controlBar.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(9), AndroidUtilities.dp(10), AndroidUtilities.dp(9));
        controlBar.setBackground(makeGlassPillDrawable(28));
        if (Build.VERSION.SDK_INT >= 21) controlBar.setElevation(AndroidUtilities.dp(6));

        controlIconWrap = new FrameLayout(context);
        controlIconIv = new ImageView(context);
        controlIconIv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        controlIconWrap.addView(controlIconIv, LayoutHelper.createFrame(18, 18, Gravity.CENTER));
        controlBar.addView(controlIconWrap, LayoutHelper.createLinear(32, 32, Gravity.CENTER_VERTICAL, 0, 0, 10, 0));

        controlStatusTv = new TextView(context);
        controlStatusTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f);
        controlStatusTv.setTypeface(AndroidUtilities.bold());
        controlStatusTv.setTextColor(AuraUiHelper.textPrimary());
        controlStatusTv.setSingleLine(true);
        controlStatusTv.setEllipsize(TextUtils.TruncateAt.END);
        controlBar.addView(controlStatusTv, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, Gravity.CENTER_VERTICAL, 0, 0, 8, 0));

        controlBtnTv = new TextView(context);
        controlBtnTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        controlBtnTv.setTypeface(AndroidUtilities.bold());
        controlBtnTv.setTextColor(Color.WHITE);
        controlBtnTv.setGravity(Gravity.CENTER);
        controlBtnTv.setPadding(AndroidUtilities.dp(18), AndroidUtilities.dp(9), AndroidUtilities.dp(18), AndroidUtilities.dp(9));
        controlBtnTv.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.accentBlue(), 0, 22));
        controlBtnTv.setOnClickListener(v -> {
            AuraUiHelper.hapticTap(v);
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

        userToolsPill = new LinearLayout(context);
        userToolsPill.setOrientation(LinearLayout.HORIZONTAL);
        userToolsPill.setGravity(Gravity.CENTER);
        userToolsPill.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(5), AndroidUtilities.dp(8), AndroidUtilities.dp(5));
        userToolsPill.setBackground(makeGlassPillDrawable(22));
        if (Build.VERSION.SDK_INT >= 21) userToolsPill.setElevation(AndroidUtilities.dp(4));

        backBtn = makeToolIconBtn(context, R.drawable.ic_ab_back, "Back", false);
        backBtn.setOnClickListener(v -> {
            if (!TextUtils.isEmpty(AuraCloudBrowserEngine.getState().remoteBaseUrl)) {
                Thread bt = new Thread(() -> AuraCloudBrowserEngine.runBuiltInAction(
                        context.getApplicationContext(), "back", "", "", "", "", false, true), "AuraCbBackBtn");
                bt.setDaemon(true);
                bt.start();
            } else if (isLiveWebView() && webView.canGoBack()) {
                webView.goBack();
            }
        });
        userToolsPill.addView(backBtn, LayoutHelper.createLinear(40, 34, 0, 0, 2, 0));

        fwdBtn = makeToolIconBtn(context, R.drawable.msg_arrow_forward, "Forward", false);
        fwdBtn.setOnClickListener(v -> {
            if (isLiveWebView() && webView.canGoForward()) webView.goForward();
        });
        userToolsPill.addView(fwdBtn, LayoutHelper.createLinear(40, 34, 2, 0, 2, 0));

        View findBtn = makeToolIconBtn(context, R.drawable.msg_search, "Find in page", false);
        findBtn.setOnClickListener(v -> showFindInPageDialog(context));
        userToolsPill.addView(findBtn, LayoutHelper.createLinear(40, 34, 2, 0, 2, 0));

        View tabsBtn = makeToolIconBtn(context, R.drawable.msg_folders, "Tabs & URL", false);
        tabsBtn.setOnClickListener(v -> showUrlAndTabsSheet(context));
        userToolsPill.addView(tabsBtn, LayoutHelper.createLinear(40, 34, 2, 0, 2, 0));

        View pasteBtn = makeToolIconBtn(context, R.drawable.msg_copy, "Paste clipboard", false);
        pasteBtn.setOnClickListener(v -> pasteClipboardIntoBrowser(context));
        userToolsPill.addView(pasteBtn, LayoutHelper.createLinear(40, 34, 2, 0, 0, 0));

        bottomDock.addView(userToolsPill, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL, 0, 8, 0, 0));
        rootView.addView(bottomDock, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.BOTTOM));

        // 6. Keyboard-aware dock & WebView inset adjustment (throttled to avoid layout churn)
        final int[] lastKbState = new int[]{-1, -1};
        kbListener = () -> {
            if (rootView == null || bottomDock == null) return;
            Rect r = new Rect();
            rootView.getWindowVisibleDisplayFrame(r);
            int screenH = rootView.getRootView().getHeight();
            int keypadH = Math.max(0, screenH - r.bottom);
            boolean kb = keypadH > screenH * 0.15f;
            int dockInset = AuraUiHelper.computeDockBottomInsetPx(rootView, kb, navInset);
            int kbFlag = kb ? 1 : 0;
            if (lastKbState[0] == kbFlag && lastKbState[1] == dockInset) return;
            lastKbState[0] = kbFlag;
            lastKbState[1] = dockInset;
            keyboardOpen = kb;
            int padBottom = Math.max(0, dockInset + AndroidUtilities.dp(kb ? 6 : 8));
            bottomDock.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(6), AndroidUtilities.dp(14), padBottom);
            AuraCloudBrowserEngine.SessionState st = AuraCloudBrowserEngine.getState();
            userToolsPill.setVisibility((st.userTookOver && !kb) ? View.VISIBLE : View.GONE);
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) webViewSlot.getLayoutParams();
            int targetBot = kb ? (dockInset + AndroidUtilities.dp(66)) : (st.userTookOver ? (dockInset + AndroidUtilities.dp(116)) : (dockInset + AndroidUtilities.dp(76)));
            if (lp.bottomMargin != targetBot) {
                lp.bottomMargin = targetBot;
                webViewSlot.setLayoutParams(lp);
            }
        };
        rootView.getViewTreeObserver().addOnGlobalLayoutListener(kbListener);

        AuraCloudBrowserEngine.addListener(this);

        // Load initial URL only if WebView doesn't already have it loaded (preserves session when re-opening from chat!)
        AuraCloudBrowserEngine.SessionState st = AuraCloudBrowserEngine.getState();
        String existingUrl = webView != null ? webView.getUrl() : "";
        if (skipInitialLoad) {
            // Already triggered by openOrReuseBrowserOnMain(); skip duplicate loadUrl() and spurious takeOver()
        } else if (!TextUtils.isEmpty(st.remoteLiveUrl)) {
            if (!AuraCloudBrowserEngine.sameRemoteUiEndpoint(existingUrl, st.remoteLiveUrl)) AuraCloudBrowserEngine.loadUrlSafeOnMain(webView, st.remoteLiveUrl);
        } else if (!TextUtils.isEmpty(initialUrl)) {
            String target = AuraCloudBrowserEngine.normalizeUrl(initialUrl);
            if (!target.equals(existingUrl) && AuraCloudBrowserEngine.loadUrlSafeOnMain(webView, target)) {
                AuraCloudBrowserEngine.updatePageMeta(target, "Loading...");
            }
        } else if (TextUtils.isEmpty(existingUrl)) {
            String target = !TextUtils.isEmpty(st.currentUrl) ? st.currentUrl : "https://www.google.com";
            if (!st.aiDriving) AuraCloudBrowserEngine.takeOver();
            if (AuraCloudBrowserEngine.loadUrlSafeOnMain(webView, target)) {
                AuraCloudBrowserEngine.updatePageMeta(target, "Loading...");
            }
        }

        applyState(AuraCloudBrowserEngine.getState());
        Bulletin.addDelegate(this, new Bulletin.Delegate() {
            @Override
            public int getBottomOffset(int tag) {
                if (bottomDock != null && bottomDock.getHeight() > 0) {
                    return bottomDock.getHeight() + AndroidUtilities.dp(4);
                }
                return AndroidUtilities.navigationBarHeight + AndroidUtilities.dp(130);
            }
        });
        fragmentView = rootView;
        return fragmentView;
    }

    @Override
    public void onBrowserStateChanged(AuraCloudBrowserEngine.SessionState state) {
        applyState(state);
    }

    private void applyState(AuraCloudBrowserEngine.SessionState st) {
        if (isFinishing() || st == null || topTitleTv == null) return;
        Context ctx = getParentActivity();
        boolean remote = !TextUtils.isEmpty(st.remoteLiveUrl);

        if (progressBar != null) {
            progressBar.setProgress(st.loadProgress);
            progressBar.setVisibility(st.pageLoading && st.loadProgress < 100 ? View.VISIBLE : View.GONE);
        }
        boolean liveWv = isLiveWebView();
        if (backBtn != null) {
            boolean canBack = !TextUtils.isEmpty(st.remoteBaseUrl) || (liveWv && webView.canGoBack());
            backBtn.setAlpha(canBack ? 1f : 0.38f);
        }
        if (fwdBtn != null) {
            boolean canFwd = liveWv && webView.canGoForward();
            fwdBtn.setAlpha(canFwd ? 1f : 0.38f);
        }

        if ("Taking control...".equals(st.statusText)) {
            topTitleTv.setText("Taking control...");
            topSubTv.setVisibility(View.GONE);
        } else {
            topTitleTv.setText(remote ? (st.remoteProvider + " browser") : "Cloud browser");
            topSubTv.setVisibility(View.VISIBLE);
            String sub = !TextUtils.isEmpty(st.statusText) ? st.statusText : (!TextUtils.isEmpty(st.pageTitle) ? st.pageTitle : st.currentUrl);
            if (TextUtils.isEmpty(sub)) sub = ctx != null ? AuraCloudBrowserEngine.getEngineShortLabel(ctx) : "Ready";
            String prof = ctx != null ? AuraCloudBrowserEngine.getActiveProfileName(ctx) : AuraCloudBrowserEngine.DEFAULT_PROFILE;
            if (!TextUtils.isEmpty(prof) && !AuraCloudBrowserEngine.DEFAULT_PROFILE.equals(prof)) {
                sub = sub + " · " + prof;
            }
            topSubTv.setText(sub);
        }

        int navInset = Math.max(AndroidUtilities.navigationBarHeight, AndroidUtilities.dp(12));
        int dockInset = AuraUiHelper.computeDockBottomInsetPx(rootView, false, navInset);
        if (st.userTookOver) {
            touchShield.setVisibility(View.GONE);
            controlStatusTv.setText("You're in control");
            controlBtnTv.setText("Hand back");
            controlIconWrap.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.softGrayBg(), AuraUiHelper.cardBorder(), 16));
            controlIconIv.setImageResource(R.drawable.msg_contact);
            controlIconIv.setColorFilter(AuraUiHelper.textPrimary());
            userToolsPill.setVisibility(keyboardOpen ? View.GONE : View.VISIBLE);
            if (!keyboardOpen && webViewSlot != null) {
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) webViewSlot.getLayoutParams();
                int wanted = dockInset + AndroidUtilities.dp(116);
                if (lp.bottomMargin != wanted) { lp.bottomMargin = wanted; webViewSlot.setLayoutParams(lp); }
            }
        } else {
            touchShield.setVisibility(st.aiDriving ? View.VISIBLE : View.GONE);
            controlStatusTv.setText(st.aiDriving ? "Aura AI is browsing" : "Aura AI browser ready");
            controlBtnTv.setText("Take over");
            GradientDrawable aiGrad = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0xFF38A5FF, 0xFF2481CC});
            aiGrad.setCornerRadius(AndroidUtilities.dp(10));
            controlIconWrap.setBackground(aiGrad);
            controlIconIv.setImageResource(R.drawable.aura_ic_ai);
            controlIconIv.setColorFilter(Color.WHITE);
            userToolsPill.setVisibility(View.GONE);
            if (!keyboardOpen && webViewSlot != null) {
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) webViewSlot.getLayoutParams();
                int wanted = dockInset + AndroidUtilities.dp(76);
                if (lp.bottomMargin != wanted) { lp.bottomMargin = wanted; webViewSlot.setLayoutParams(lp); }
            }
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
            Thread pasteThread = new Thread(() -> {
                String res = AuraCloudBrowserEngine.runBuiltInAction(ctx.getApplicationContext(), "paste", "", txt, "", "", false);
                AndroidUtilities.runOnUIThread(() -> {
                    if (isFinishing() || getParentActivity() == null) return;
                    if ("PASTED".equals(res)) AuraUiHelper.showSuccessBulletin(this, "Pasted clipboard into browser");
                    else AuraUiHelper.showInfoBulletin(this, "Tap an input box first, then press Paste");
                });
            }, "AuraCbPaste");
            pasteThread.setDaemon(true);
            pasteThread.start();
        } catch (Throwable t) {
            AuraUiHelper.showErrorBulletin(this, "Paste failed");
        }
    }

    private void showFindInPageDialog(Context ctx) {
        if (!isLiveWebView()) return;
        EditText qEt = AuraUiHelper.createStyledInput(ctx, "Find text on page...", "", false);
        qEt.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Find in Page");
        b.setView(AuraUiHelper.wrapDialogField(ctx, qEt));
        b.setPositiveButton("Next", null);
        b.setNeutralButton("Prev", null);
        b.setNegativeButton("Done", (d, w) -> {
            if (isLiveWebView()) webView.clearMatches();
        });
        AlertDialog dlg = b.create();
        showDialog(dlg, false, d -> {
            if (isLiveWebView()) {
                webView.clearMatches();
            }
        });
        final String[] lastQ = new String[]{""};
        Runnable runSearchNext = () -> {
            String q = qEt.getText() != null ? qEt.getText().toString().trim() : "";
            if (TextUtils.isEmpty(q) || !isLiveWebView()) return;
            if (!q.equals(lastQ[0])) {
                lastQ[0] = q;
                webView.findAllAsync(q);
            } else {
                webView.findNext(true);
            }
        };
        qEt.setOnEditorActionListener((v, actionId, ev) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                runSearchNext.run();
                return true;
            }
            return false;
        });
        View pos = dlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
        if (pos != null) pos.setOnClickListener(v -> runSearchNext.run());
        View neu = dlg.getButton(android.content.DialogInterface.BUTTON_NEUTRAL);
        if (neu != null) neu.setOnClickListener(v -> {
            String q = qEt.getText() != null ? qEt.getText().toString().trim() : "";
            if (TextUtils.isEmpty(q) || !isLiveWebView()) return;
            if (!q.equals(lastQ[0])) {
                lastQ[0] = q;
                webView.findAllAsync(q);
            } else {
                webView.findNext(false);
            }
        });
    }

    private void showOverflowMenu(Context ctx, View anchor) {
        ItemOptions o = ItemOptions.makeOptions(this, anchor);
        String curUrl = AuraCloudBrowserEngine.getEffectiveCurrentUrl(isLiveWebView() ? webView : null);
        boolean hasValidPage = !TextUtils.isEmpty(curUrl) && !"about:blank".equalsIgnoreCase(curUrl);
        boolean bookmarked = hasValidPage && AuraCloudBrowserEngine.isBookmarked(ctx, curUrl);
        o.add(R.drawable.aura_ic_sparkle, "Ask Aura AI About Page", () -> askAuraAiAboutCurrentPage(ctx));
        if (!TextUtils.isEmpty(AuraCloudBrowserEngine.getState().remoteLiveUrl)) {
            o.add(R.drawable.msg_reset, "Switch to Phone Browser", () -> {
                String lastRemotePage = AuraCloudBrowserEngine.getEffectiveCurrentUrl(null);
                AuraCloudBrowserEngine.stopRemoteSession(ctx);
                if (isLiveWebView()) {
                    String fallback = !TextUtils.isEmpty(lastRemotePage) ? lastRemotePage : "https://www.google.com";
                    AuraCloudBrowserEngine.loadUrlSafeOnMain(webView, fallback);
                    try { webView.clearHistory(); } catch (Throwable ignore) {}
                }
                applyState(AuraCloudBrowserEngine.getState());
                AuraUiHelper.showSuccessBulletin(this, "Switched to Built-In Phone Browser");
            });
        }
        o.add(R.drawable.msg_saved, bookmarked ? "Remove Bookmark" : "Bookmark Page", () -> {
            String u = AuraCloudBrowserEngine.getEffectiveCurrentUrl(isLiveWebView() ? webView : null);
            if (TextUtils.isEmpty(u) || "about:blank".equalsIgnoreCase(u)) {
                AuraUiHelper.showInfoBulletin(this, "Open a webpage before bookmarking");
                return;
            }
            String title = AuraCloudBrowserEngine.getEffectivePageTitle(isLiveWebView() ? webView : null);
            boolean added = AuraCloudBrowserEngine.toggleBookmark(ctx, title, u);
            if (added) {
                AuraUiHelper.showSuccessBulletin(this, "Page bookmarked");
            } else if (!AuraCloudBrowserEngine.isBookmarked(ctx, u)) {
                if (bookmarked) AuraUiHelper.showDeleteBulletin(this, "Bookmark removed");
                else AuraUiHelper.showErrorBulletin(this, "Cannot bookmark this URL");
            }
        });
        String activeProf = AuraCloudBrowserEngine.getActiveProfileName(ctx);
        o.add(R.drawable.msg_contact, "Browser Profiles (" + activeProf + ")", () -> showProfilesSheet(ctx));
        o.add(R.drawable.msg_reset, "Reload Page", () -> {
            if (!TextUtils.isEmpty(AuraCloudBrowserEngine.getState().remoteBaseUrl)) {
                Thread rt = new Thread(() -> AuraCloudBrowserEngine.runBuiltInAction(
                        ctx.getApplicationContext(), "reload", "", "", "", "", false, true), "AuraCbReload");
                rt.setDaemon(true);
                rt.start();
            } else if (isLiveWebView()) {
                webView.reload();
            }
        });
        boolean desk = AuraCloudBrowserEngine.isDesktopMode(ctx);
        o.add(R.drawable.aura_ic_globe, desk ? "Switch to Mobile View" : "Switch to Desktop View", () -> {
            boolean next = !desk;
            AuraCloudBrowserEngine.setDesktopMode(ctx, next);
            if (isLiveWebView()) webView.reload();
            AuraUiHelper.showInfoBulletin(this, next ? "Desktop view enabled" : "Mobile view enabled");
        });
        o.add(R.drawable.aura_ic_preview, "Screenshot -> Image Studio", () -> {
            Thread shotThread = new Thread(() -> {
                String saved;
                if (!TextUtils.isEmpty(AuraCloudBrowserEngine.getState().remoteBaseUrl)) {
                    String raw = AuraCloudBrowserEngine.cloudScreenshot(ctx.getApplicationContext(), "", false, 0, 0);
                    saved = "";
                    if (raw != null && !raw.startsWith("ERROR:")) {
                        java.util.regex.Matcher m = java.util.regex.Pattern.compile("saved to\\s+`?([^`\\n]+\\.(?:png|jpe?g|webp))", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(raw);
                        if (m.find()) saved = m.group(1).trim();
                        else {
                            for (String ln : raw.split("\n")) {
                                String t = ln.trim();
                                if (t.contains("projects/browser/") && (t.endsWith(".png") || t.endsWith(".jpg") || t.endsWith(".jpeg"))) {
                                    int idx = t.indexOf("projects/browser/");
                                    saved = t.substring(idx).trim();
                                    break;
                                }
                            }
                        }
                    }
                } else {
                    saved = AuraCloudBrowserEngine.captureActiveWebViewScreenshotSync(ctx.getApplicationContext());
                }
                final String fSaved = saved;
                AndroidUtilities.runOnUIThread(() -> {
                    if (isFinishing() || getParentActivity() == null) return;
                    if (!TextUtils.isEmpty(fSaved)) presentFragment(new AuraPreviewActivity(fSaved));
                    else AuraUiHelper.showErrorBulletin(this, "Could not capture screenshot");
                });
            }, "AuraCbShot");
            shotThread.setDaemon(true);
            shotThread.start();
        });
        o.add(R.drawable.aura_ic_cloud_download, "Export Page as PDF", () -> {
            String url = AuraCloudBrowserEngine.getEffectiveCurrentUrl(isLiveWebView() ? webView : null);
            if (TextUtils.isEmpty(url) || "about:blank".equalsIgnoreCase(url)) {
                AuraUiHelper.showErrorBulletin(this, "Open a webpage before exporting PDF");
                return;
            }
            AuraUiHelper.showInfoBulletin(this, "Exporting page as PDF...");
            Thread pdfThread = new Thread(() -> {
                String res = AuraCloudBrowserEngine.cloudPdf(ctx.getApplicationContext(), url, null, false);
                AndroidUtilities.runOnUIThread(() -> {
                    Activity act = getParentActivity();
                    if (isFinishing() || act == null || act.isFinishing() || (Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) return;
                    if (res.startsWith("ERROR:")) {
                        AuraUiHelper.showErrorBulletin(this, res);
                        return;
                    }
                    AuraUiHelper.showSuccessBulletin(this, res);
                    int arrow = res.indexOf("-> ");
                    String rel = "";
                    if (arrow >= 0) {
                        int sp = res.indexOf(' ', arrow + 3);
                        rel = (sp > arrow + 3 ? res.substring(arrow + 3, sp) : res.substring(arrow + 3)).trim();
                    }
                    if (!TextUtils.isEmpty(rel) && rel.endsWith(".pdf")) {
                        try {
                            File pdfFile = AuraAiWorkspace.resolveSafe(act, rel);
                            if (pdfFile != null && pdfFile.isFile()) {
                                final File shareFile = pdfFile;
                                AlertDialog.Builder pdfDlg = new AlertDialog.Builder(act)
                                        .setTitle("PDF Saved")
                                        .setMessage(shareFile.getName() + " (" + AuraCacheManager.formatBytes(shareFile.length()) + ")")
                                        .setPositiveButton("Share PDF", (d, w) -> {
                                            try {
                                                Uri uri = FileProvider.getUriForFile(act, ApplicationLoader.getApplicationId() + ".provider", shareFile);
                                                Intent send = new Intent(Intent.ACTION_SEND);
                                                send.setType("application/pdf");
                                                send.putExtra(Intent.EXTRA_STREAM, uri);
                                                send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                                                act.startActivity(Intent.createChooser(send, "Share PDF"));
                                            } catch (Throwable shareErr) {
                                                AuraUiHelper.showErrorBulletin(this, "Could not share PDF");
                                            }
                                        })
                                        .setNegativeButton("Done", null);
                                showDialog(pdfDlg.create());
                            }
                        } catch (Throwable ignore) {
                        }
                    }
                });
            }, "AuraCbPdf");
            pdfThread.setDaemon(true);
            pdfThread.start();
        });
        o.add(R.drawable.aura_ic_key, "Cloud Browser Providers", () -> showProvidersSheet(this, ctx));
        o.add(R.drawable.msg_copy, "Copy Current URL", () -> {
            String u = AuraCloudBrowserEngine.getEffectiveCurrentUrl(isLiveWebView() ? webView : null);
            if (!TextUtils.isEmpty(u)) {
                AndroidUtilities.addToClipboard(u);
                AuraUiHelper.showCopyBulletin(this, "URL copied");
            } else {
                AuraUiHelper.showInfoBulletin(this, "No public webpage URL to copy");
            }
        });
        o.add(R.drawable.msg_share, "Share Page Link", () -> {
            String u = AuraCloudBrowserEngine.getEffectiveCurrentUrl(isLiveWebView() ? webView : null);
            if (TextUtils.isEmpty(u) || "about:blank".equalsIgnoreCase(u)) {
                AuraUiHelper.showInfoBulletin(this, "Open a webpage before sharing");
                return;
            }
            String title = AuraCloudBrowserEngine.getEffectivePageTitle(isLiveWebView() ? webView : null);
            String shareText = !TextUtils.isEmpty(title) ? (title.trim() + "\n" + u) : u;
            try {
                Intent send = new Intent(Intent.ACTION_SEND);
                send.setType("text/plain");
                send.putExtra(Intent.EXTRA_TEXT, shareText);
                ctx.startActivity(Intent.createChooser(send, "Share Page Link"));
            } catch (Throwable se) {
                AuraUiHelper.showErrorBulletin(this, "Could not share link");
            }
        });
        o.add(R.drawable.msg_delete, "Clear Cookies & Data", true, () -> {
            AuraCloudBrowserEngine.clearBrowserData(ctx);
            AuraUiHelper.showSuccessBulletin(this, "Browser cookies & cache cleared");
        });
        o.add(R.drawable.msg_close, "End Session & Free RAM", true, () -> AuraCloudBrowserEngine.destroySession(ctx));
        o.setGravity(Gravity.RIGHT).show();
    }

    private void showProfilesSheet(Context ctx) {
        AuraUiHelper.SheetRootLayout root = AuraUiHelper.createBottomSheetRoot(
                ctx, "Browser Login Profiles", "Keep separate Google, Drive, and site logins without signing out.");

        ScrollView sv = new ScrollView(ctx);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, AndroidUtilities.dp(6), 0, AndroidUtilities.dp(4));
        sv.addView(box, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        int maxH = Math.min(AndroidUtilities.dp(320), (int) (ctx.getResources().getDisplayMetrics().heightPixels * 0.44f));
        root.addView(sv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, maxH));
        root.setFlexChild(sv, maxH);

        final BottomSheet[] sheetRef = new BottomSheet[1];
        LinearLayout presetsRow = new LinearLayout(ctx);
        presetsRow.setOrientation(LinearLayout.HORIZONTAL);
        for (String preset : new String[]{"Google #1", "Google #2", "Work"}) {
            TextView chip = new TextView(ctx);
            chip.setText("+ " + preset);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f);
            chip.setTypeface(AndroidUtilities.bold());
            chip.setTextColor(AuraUiHelper.softBlueText());
            chip.setGravity(Gravity.CENTER);
            chip.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 12));
            chip.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(7), AndroidUtilities.dp(10), AndroidUtilities.dp(7));
            presetsRow.addView(chip, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 0, 0, 6, 0));
            chip.setOnClickListener(v -> {
                AuraCloudBrowserEngine.createProfile(ctx, preset);
                if (sheetRef[0] != null) sheetRef[0].dismiss();
                AuraCloudBrowserEngine.switchProfile(ctx, preset, () -> {
                    if (getParentActivity() != null && !isFinishing()) {
                        applyState(AuraCloudBrowserEngine.getState());
                        AuraUiHelper.showSuccessBulletin(this, "Switched to profile: " + preset);
                    }
                });
            });
        }
        root.addView(presetsRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 8, 0, 8));

        TextView addBtn = new TextView(ctx);
        addBtn.setText("+ New Custom Profile");
        addBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f);
        addBtn.setTypeface(AndroidUtilities.bold());
        addBtn.setTextColor(Color.WHITE);
        addBtn.setGravity(Gravity.CENTER);
        addBtn.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(12), AndroidUtilities.dp(14), AndroidUtilities.dp(12));
        addBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.accentBlue(), 0, 14));
        root.addView(addBtn, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        BottomSheet sheet = new BottomSheet.Builder(ctx, true)
                .setApplyTopPadding(false)
                .setApplyBottomPadding(false)
                .setCustomView(root)
                .create();
        sheetRef[0] = sheet;
        AuraUiHelper.configureScrollableSheet(sheet, sv, true);

        Runnable[] render = new Runnable[1];
        render[0] = () -> {
            box.removeAllViews();
            String active = AuraCloudBrowserEngine.getActiveProfileName(ctx);
            for (final String name : AuraCloudBrowserEngine.listProfileNames(ctx)) {
                boolean isCur = name.equals(active);
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(10), AndroidUtilities.dp(10), AndroidUtilities.dp(10));
                row.setBackground(AuraUiHelper.makeRippleRoundedDrawable(
                        isCur ? AuraUiHelper.softBlueBg() : AuraUiHelper.surfaceAltBg(),
                        isCur ? AuraUiHelper.accentBlue() : AuraUiHelper.cardBorder(), 14));

                LinearLayout col = new LinearLayout(ctx);
                col.setOrientation(LinearLayout.VERTICAL);
                TextView nt = new TextView(ctx);
                nt.setText(name + (isCur ? " · Active" : ""));
                nt.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f);
                nt.setTypeface(AndroidUtilities.bold());
                nt.setTextColor(isCur ? AuraUiHelper.softBlueText() : AuraUiHelper.textPrimary());
                col.addView(nt);

                TextView sub = new TextView(ctx);
                sub.setText(AuraCloudBrowserEngine.getProfileSummary(ctx, name));
                sub.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f);
                sub.setTextColor(AuraUiHelper.textSecondary());
                col.addView(sub);
                row.addView(col, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));

                if (!AuraCloudBrowserEngine.DEFAULT_PROFILE.equals(name)) {
                    TextView del = new TextView(ctx);
                    del.setText("Delete");
                    del.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f);
                    del.setTypeface(AndroidUtilities.bold());
                    del.setTextColor(0xFFDC2626);
                    del.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(6), AndroidUtilities.dp(6), AndroidUtilities.dp(6));
                    del.setOnClickListener(v -> {
                        AuraCloudBrowserEngine.deleteProfile(ctx, name);
                        render[0].run();
                        applyState(AuraCloudBrowserEngine.getState());
                    });
                    row.addView(del);
                }
                row.setOnClickListener(v -> {
                    sheet.dismiss();
                    AuraCloudBrowserEngine.switchProfile(ctx, name, () -> {
                        if (getParentActivity() != null && !isFinishing()) {
                            applyState(AuraCloudBrowserEngine.getState());
                            AuraUiHelper.showSuccessBulletin(this, "Browser profile: " + name);
                        }
                    });
                });
                box.addView(row, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));
            }
        };
        final AlertDialog[] childDlgRef = new AlertDialog[1];
        sheet.setOnDismissListener(d -> {
            AlertDialog cd = childDlgRef[0];
            childDlgRef[0] = null;
            if (cd != null) {
                try { if (cd.isShowing()) cd.dismiss(); } catch (Throwable ignore) {}
            }
        });
        addBtn.setOnClickListener(v -> {
            Activity act = getParentActivity();
            if (act == null || act.isFinishing() || (Build.VERSION.SDK_INT >= 17 && act.isDestroyed()) || isFinishing()) return;
            EditText et = AuraUiHelper.createStyledInput(ctx, "e.g. Google #3 or Personal", "", false);
            AlertDialog.Builder db = new AlertDialog.Builder(act);
            db.setTitle("New Browser Profile");
            db.setView(AuraUiHelper.wrapDialogField(ctx, et));
            db.setPositiveButton("Create & Switch", null);
            db.setNegativeButton("Cancel", null);
            if (childDlgRef[0] != null) {
                try { if (childDlgRef[0].isShowing()) childDlgRef[0].dismiss(); } catch (Throwable ignore) {}
            }
            AlertDialog addDlg = db.create();
            childDlgRef[0] = addDlg;
            addDlg.setOnDismissListener(d -> {
                if (childDlgRef[0] == addDlg) childDlgRef[0] = null;
            });
            addDlg.show();
            View posBtn = addDlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
            if (posBtn != null) {
                posBtn.setOnClickListener(pv -> {
                    String pName = et.getText().toString().trim();
                    if (TextUtils.isEmpty(pName)) {
                        AuraUiHelper.showErrorBulletin(this, "Enter a profile name");
                        return;
                    }
                    addDlg.dismiss();
                    AuraCloudBrowserEngine.createProfile(ctx, pName);
                    sheet.dismiss();
                    AuraCloudBrowserEngine.switchProfile(ctx, pName, () -> {
                        if (getParentActivity() != null && !isFinishing()) {
                            applyState(AuraCloudBrowserEngine.getState());
                            AuraUiHelper.showSuccessBulletin(this, "Switched to profile: " + pName);
                        }
                    });
                });
            }
        });
        render[0].run();
        showDialog(sheet);
    }

    private void showUrlAndTabsSheet(Context ctx) {
        BottomSheet.Builder b = new BottomSheet.Builder(ctx, true);
        b.setApplyTopPadding(false).setApplyBottomPadding(false);
        AuraUiHelper.SheetRootLayout root = AuraUiHelper.createBottomSheetRoot(
                ctx, "Tabs & Address Bar", AuraCloudBrowserEngine.getEngineShortLabel(ctx) + " · " + (AuraCloudBrowserEngine.isDesktopMode(ctx) ? "Desktop" : "Mobile"));

        LinearLayout urlRow = new LinearLayout(ctx);
        urlRow.setOrientation(LinearLayout.HORIZONTAL);
        urlRow.setGravity(Gravity.CENTER_VERTICAL);
        EditText urlEt = AuraUiHelper.createStyledInput(ctx, "https:// or search...", AuraCloudBrowserEngine.getEffectiveCurrentUrl(isLiveWebView() ? webView : null), false);
        urlEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        urlEt.setImeOptions(EditorInfo.IME_ACTION_GO);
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
        AuraUiHelper.configureScrollableSheet(sheet, sv, true);

        Runnable[] renderTabsRef = new Runnable[1];
        renderTabsRef[0] = () -> {
            tabsBox.removeAllViews();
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
                        renderTabsRef[0].run();
                    });
                    row.addView(xBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));
                }
                row.setOnClickListener(v -> {
                    AuraCloudBrowserEngine.setActiveTab(idx);
                    sheet.dismiss();
                });
                tabsBox.addView(row, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));
            }
            List<AuraCloudBrowserEngine.BookmarkInfo> bms = AuraCloudBrowserEngine.listBookmarks(ctx);
            if (!bms.isEmpty()) {
                TextView bmHdr = new TextView(ctx);
                bmHdr.setText("Bookmarks (" + bms.size() + ")");
                bmHdr.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f);
                bmHdr.setTypeface(AndroidUtilities.bold());
                bmHdr.setTextColor(AuraUiHelper.textSecondary());
                bmHdr.setPadding(AndroidUtilities.dp(4), AndroidUtilities.dp(8), AndroidUtilities.dp(4), AndroidUtilities.dp(6));
                tabsBox.addView(bmHdr, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
                for (AuraCloudBrowserEngine.BookmarkInfo bm : bms) {
                    LinearLayout row = new LinearLayout(ctx);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(9), AndroidUtilities.dp(10), AndroidUtilities.dp(9));
                    row.setBackground(AuraUiHelper.makeRippleRoundedDrawable(
                            AuraUiHelper.surfaceAltBg(), AuraUiHelper.cardBorder(), 14));

                    LinearLayout col = new LinearLayout(ctx);
                    col.setOrientation(LinearLayout.VERTICAL);
                    TextView tt = new TextView(ctx);
                    tt.setText(bm.title);
                    tt.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
                    tt.setTypeface(AndroidUtilities.bold());
                    tt.setTextColor(AuraUiHelper.textPrimary());
                    tt.setSingleLine(true);
                    tt.setEllipsize(TextUtils.TruncateAt.END);
                    col.addView(tt);

                    TextView tu = new TextView(ctx);
                    tu.setText(bm.url);
                    tu.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
                    tu.setTextColor(AuraUiHelper.textSecondary());
                    tu.setSingleLine(true);
                    tu.setEllipsize(TextUtils.TruncateAt.END);
                    col.addView(tu);

                    row.addView(col, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));
                    TextView delBtn = new TextView(ctx);
                    delBtn.setText("✕");
                    delBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f);
                    delBtn.setTextColor(AuraUiHelper.textSecondary());
                    delBtn.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(6), AndroidUtilities.dp(10), AndroidUtilities.dp(6));
                    delBtn.setOnClickListener(v -> {
                        AuraCloudBrowserEngine.removeBookmark(ctx, bm.url);
                        renderTabsRef[0].run();
                    });
                    row.addView(delBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));
                    row.setOnClickListener(v -> {
                        if (!TextUtils.isEmpty(AuraCloudBrowserEngine.getState().remoteBaseUrl)) {
                            final String bmUrl = bm.url;
                            Thread nt = new Thread(() -> AuraCloudBrowserEngine.navigateRemoteLiveChromeSync(ctx.getApplicationContext(), bmUrl), "AuraCbNavBm");
                            nt.setDaemon(true);
                            nt.start();
                        } else if (isLiveWebView() && AuraCloudBrowserEngine.loadUrlSafeOnMain(webView, bm.url)) {
                            AuraCloudBrowserEngine.updatePageMeta(bm.url, bm.title);
                        } else {
                            AuraUiHelper.showErrorBulletin(this, "Blocked local or unsupported URL");
                        }
                        sheet.dismiss();
                    });
                    tabsBox.addView(row, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));
                }
            }
        };
        renderTabsRef[0].run();

        Runnable doNavigate = () -> {
            String raw = urlEt.getText() != null ? urlEt.getText().toString().trim() : "";
            if (!TextUtils.isEmpty(raw)) {
                String target = AuraCloudBrowserEngine.normalizeUrl(raw);
                if (!AuraCloudBrowserEngine.isSafePublicUrl(target) || AuraMcpClient.isBlockedSelfMcpUrl(target)) {
                    AuraUiHelper.showErrorBulletin(this, "Blocked local or unsupported URL");
                } else if (!TextUtils.isEmpty(AuraCloudBrowserEngine.getState().remoteBaseUrl)) {
                    Thread nt = new Thread(() -> AuraCloudBrowserEngine.navigateRemoteLiveChromeSync(ctx.getApplicationContext(), target), "AuraCbNavGo");
                    nt.setDaemon(true);
                    nt.start();
                } else if (isLiveWebView() && AuraCloudBrowserEngine.loadUrlSafeOnMain(webView, target)) {
                    AuraCloudBrowserEngine.updatePageMeta(target, "Loading...");
                } else {
                    AuraUiHelper.showErrorBulletin(this, "Blocked local or unsupported URL");
                }
            }
            sheet.dismiss();
        };
        goBtn.setOnClickListener(v -> doNavigate.run());
        urlEt.setOnEditorActionListener((v, actionId, ev) -> {
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                doNavigate.run();
                return true;
            }
            return false;
        });
        newTabBtn.setOnClickListener(v -> {
            AuraCloudBrowserEngine.addNewTab("https://www.google.com");
            sheet.dismiss();
        });

        showDialog(sheet);
    }

    public static void showProvidersSheet(BaseFragment host, Context ctx) {
        showProvidersSheet(host, ctx, null);
    }

    public static void showProvidersSheet(BaseFragment host, Context ctx, Runnable onSaved) {
        BottomSheet.Builder b = new BottomSheet.Builder(ctx, true);
        b.setApplyTopPadding(false);
        b.setApplyBottomPadding(false);
        AuraUiHelper.SheetRootLayout root = AuraUiHelper.createBottomSheetRoot(
                ctx, "Cloud Browser Providers", "On-device Chromium & Compute Nodes run unlimited ($0). Add optional Cloud Chrome keys below.");

        ScrollView sv = new ScrollView(ctx);
        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        sv.addView(body, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        root.addView(sv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 4, 0, 10));
        root.setFlexChild(sv, AndroidUtilities.dp(400));

        int[] selectedEngine = new int[]{AuraCloudBrowserEngine.getEngineMode(ctx)};
        TextView[] radioViews = new TextView[AuraCloudBrowserEngine.ENGINE_NAMES.length];
        for (int i = 0; i < AuraCloudBrowserEngine.ENGINE_NAMES.length; i++) {
            final int idx = i;
            TextView pill = new TextView(ctx);
            pill.setText(AuraCloudBrowserEngine.ENGINE_NAMES[i]);
            pill.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f);
            pill.setTypeface(AndroidUtilities.bold());
            pill.setPadding(AndroidUtilities.dp(13), AndroidUtilities.dp(9), AndroidUtilities.dp(13), AndroidUtilities.dp(9));
            radioViews[i] = pill;
            pill.setOnClickListener(v -> {
                selectedEngine[0] = idx;
                for (int j = 0; j < radioViews.length; j++) {
                    boolean on = (j == selectedEngine[0]);
                    radioViews[j].setTextColor(on ? Color.WHITE : AuraUiHelper.textPrimary());
                    radioViews[j].setBackground(AuraUiHelper.makeRippleRoundedDrawable(
                            on ? AuraUiHelper.accentBlue() : AuraUiHelper.surfaceAltBg(),
                            on ? 0 : AuraUiHelper.cardBorder(), 11));
                }
            });
            body.addView(pill, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 6));
        }
        radioViews[selectedEngine[0]].performClick();

        LinearLayout nodeCard = new LinearLayout(ctx);
        nodeCard.setOrientation(LinearLayout.VERTICAL);
        nodeCard.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(9), AndroidUtilities.dp(12), AndroidUtilities.dp(9));
        nodeCard.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 12));
        TextView ncTitle = new TextView(ctx);
        ncTitle.setText("Free Cloud Chrome (Colab · Shell · VPS)");
        ncTitle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f);
        ncTitle.setTypeface(AndroidUtilities.bold());
        ncTitle.setTextColor(AuraUiHelper.softBlueText());
        nodeCard.addView(ncTitle, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 3));
        TextView ncSub = new TextView(ctx);
        ncSub.setText("Stream real Chrome from Colab, Cloud Shell, Kaggle, or any VPS — zero Docker, $0.");
        ncSub.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        ncSub.setTextColor(AuraUiHelper.textSecondary());
        nodeCard.addView(ncSub, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));
        LinearLayout ncBtns = new LinearLayout(ctx);
        ncBtns.setOrientation(LinearLayout.HORIZONTAL);
        TextView launchNodeBtn = new TextView(ctx);
        launchNodeBtn.setText("Launch Node");
        launchNodeBtn.setSingleLine(true);
        launchNodeBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        launchNodeBtn.setTypeface(AndroidUtilities.bold());
        launchNodeBtn.setTextColor(Color.WHITE);
        launchNodeBtn.setGravity(Gravity.CENTER);
        launchNodeBtn.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(9), AndroidUtilities.dp(10), AndroidUtilities.dp(9));
        launchNodeBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.accentBlue(), 0, 10));
        ncBtns.addView(launchNodeBtn, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 0, 0, 5, 0));
        TextView connectNodeBtn = new TextView(ctx);
        connectNodeBtn.setText("Connect Node");
        connectNodeBtn.setSingleLine(true);
        connectNodeBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        connectNodeBtn.setTypeface(AndroidUtilities.bold());
        connectNodeBtn.setTextColor(AuraUiHelper.softBlueText());
        connectNodeBtn.setGravity(Gravity.CENTER);
        connectNodeBtn.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(9), AndroidUtilities.dp(10), AndroidUtilities.dp(9));
        connectNodeBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.cardBg(), AuraUiHelper.cardBorder(), 10));
        ncBtns.addView(connectNodeBtn, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 5, 0, 0, 0));
        nodeCard.addView(ncBtns, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        body.addView(nodeCard, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 2, 0, 8));

        int keyInputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD;
        String kVal = AuraCloudBrowserEngine.getProviderKeyOrNull(ctx, AuraCloudBrowserEngine.ENGINE_KERNEL);
        String sVal = AuraCloudBrowserEngine.getProviderKeyOrNull(ctx, AuraCloudBrowserEngine.ENGINE_STEEL);
        String hVal = AuraCloudBrowserEngine.getProviderKeyOrNull(ctx, AuraCloudBrowserEngine.ENGINE_HYPERBROWSER);
        boolean ksLocked = (kVal == null || sVal == null || hVal == null);
        if (ksLocked) {
            TextView lockTv = new TextView(ctx);
            lockTv.setText("Secure KeyStore temporarily locked — unlock device or retry shortly to edit API keys.");
            lockTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f);
            lockTv.setTextColor(AuraUiHelper.softAmberText());
            lockTv.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(8), AndroidUtilities.dp(10), AndroidUtilities.dp(8));
            lockTv.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.softAmberBg(), 0, 10));
            body.addView(lockTv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 4, 0, 4));
        }
        EditText kernelEt = AuraUiHelper.createStyledInput(ctx, kVal == null ? "Locked — retry shortly" : "Kernel API key (optional)", kVal != null ? kVal : "", false);
        kernelEt.setInputType(keyInputType);
        kernelEt.setEnabled(kVal != null);
        EditText steelEt = AuraUiHelper.createStyledInput(ctx, sVal == null ? "Locked — retry shortly" : "Steel.dev API key (optional)", sVal != null ? sVal : "", false);
        steelEt.setInputType(keyInputType);
        steelEt.setEnabled(sVal != null);
        EditText hyperEt = AuraUiHelper.createStyledInput(ctx, hVal == null ? "Locked — retry shortly" : "Hyperbrowser API key (optional)", hVal != null ? hVal : "", false);
        hyperEt.setInputType(keyInputType);
        hyperEt.setEnabled(hVal != null);
        EditText selfSteelEt = AuraUiHelper.createStyledInput(ctx, "Self-hosted Steel URL (optional)", AuraCloudBrowserEngine.getSelfHostedSteelUrl(ctx), false);
        selfSteelEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);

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
        AuraUiHelper.configureScrollableSheet(sheet, sv, true);

        saveBtn.setOnClickListener(v -> {
            String rawSteel = selfSteelEt.getText() != null ? selfSteelEt.getText().toString().trim() : "";
            if (!AuraCloudBrowserEngine.isValidSelfHostedSteelUrl(rawSteel)) {
                AuraUiHelper.showErrorBulletin(host, "Enter a valid public http(s):// Steel URL (or leave blank)");
                return;
            }
            AuraCloudBrowserEngine.setEngineMode(ctx, selectedEngine[0]);
            if (kVal != null) AuraCloudBrowserEngine.setProviderKey(ctx, AuraCloudBrowserEngine.ENGINE_KERNEL, kernelEt.getText().toString());
            if (sVal != null) AuraCloudBrowserEngine.setProviderKey(ctx, AuraCloudBrowserEngine.ENGINE_STEEL, steelEt.getText().toString());
            if (hVal != null) AuraCloudBrowserEngine.setProviderKey(ctx, AuraCloudBrowserEngine.ENGINE_HYPERBROWSER, hyperEt.getText().toString());
            AuraCloudBrowserEngine.setSelfHostedSteelUrl(ctx, rawSteel);
            sheet.dismiss();
            if (onSaved != null) onSaved.run();
            AuraUiHelper.showSuccessBulletin(host, "Cloud Browser settings saved (" + AuraCloudBrowserEngine.getEngineShortLabel(ctx) + ")");
        });
        connectNodeBtn.setOnClickListener(v -> {
            sheet.dismiss();
            host.presentFragment(new AuraVpsManagerActivity());
        });
        launchNodeBtn.setOnClickListener(v -> {
            sheet.dismiss();
            final Context app = ctx.getApplicationContext();
            AuraUiHelper.showInfoBulletin(host, "Starting Free Cloud Chrome on connected node...");
            Thread t = new Thread(() -> {
                String res = AuraCloudBrowserEngine.startRemoteSession(app, "node");
                AndroidUtilities.runOnUIThread(() -> {
                    if (host.getParentActivity() == null) return;
                    if (host instanceof AuraCloudBrowserActivity && ((AuraCloudBrowserActivity) host).isUiFinishing()) return;
                    if (!res.startsWith("CLOUD_CHROME_STARTED")) {
                        AuraUiHelper.showErrorBulletin(host, res);
                        return;
                    }
                    AuraUiHelper.showSuccessBulletin(host, "Cloud Chrome connected!");
                    if (host instanceof AuraCloudBrowserActivity) {
                        AuraCloudBrowserActivity cba = (AuraCloudBrowserActivity) host;
                        String live = AuraCloudBrowserEngine.getState().remoteLiveUrl;
                        if (cba.isLiveWebView() && !TextUtils.isEmpty(live)) {
                            AuraCloudBrowserEngine.loadUrlSafeOnMain(cba.webView, live);
                        }
                        cba.applyState(AuraCloudBrowserEngine.getState());
                    } else {
                        AuraCloudBrowserEngine.openOrReuseBrowserOnMain(app, org.telegram.ui.LaunchActivity.instance, "", true);
                    }
                });
            }, "AuraNodeLiveStart");
            t.setDaemon(true);
            t.start();
        });
        host.showDialog(sheet);
    }

    private void askAuraAiAboutCurrentPage(Context ctx) {
        final boolean isRemote = !TextUtils.isEmpty(AuraCloudBrowserEngine.getState().remoteBaseUrl);
        final String cachedUrl = AuraCloudBrowserEngine.getEffectiveCurrentUrl(isLiveWebView() ? webView : null);
        if (!isRemote && (TextUtils.isEmpty(cachedUrl) || "about:blank".equalsIgnoreCase(cachedUrl))) {
            AuraUiHelper.showInfoBulletin(this, "Open a webpage first");
            return;
        }
        final String cachedTitle = AuraCloudBrowserEngine.getEffectivePageTitle(isLiveWebView() ? webView : null);
        final String prof = AuraCloudBrowserEngine.getActiveProfileName(ctx);
        final Context app = ctx.getApplicationContext();
        Thread t = new Thread(() -> {
            String url = cachedUrl;
            String title = cachedTitle;
            String excerpt = "";
            if (isRemote) {
                org.json.JSONObject meta = AuraCloudBrowserEngine.fetchRemotePageMetaSync();
                if (meta != null) {
                    String mu = meta.optString("url", "");
                    String mt = meta.optString("title", "");
                    if (!TextUtils.isEmpty(mu) && !AuraCloudBrowserEngine.isRemoteLiveViewUrl(mu)) url = mu;
                    if (!TextUtils.isEmpty(mt) && !"AuraGram Cloud Chrome".equals(mt)) title = mt;
                }
                if (TextUtils.isEmpty(url) || "about:blank".equalsIgnoreCase(url)) {
                    AndroidUtilities.runOnUIThread(() -> {
                        if (!isFinishing() && getParentActivity() != null) {
                            AuraUiHelper.showInfoBulletin(this, "Open a webpage in Cloud Chrome first");
                        }
                    });
                    return;
                }
                String raw = AuraCloudBrowserEngine.runBuiltInAction(
                        app, "eval_js", "", "", "",
                        "(document.body&&document.body.innerText?document.body.innerText:'').replace(/\\s+/g,' ').trim().slice(0,2200)",
                        false, true);
                if (raw != null && !raw.startsWith("ERROR:") && !raw.startsWith("PAUSED_")) excerpt = raw.trim();
            } else {
                String raw = AuraCloudBrowserEngine.evalInActiveBrowserSync(
                        app,
                        "(function(){try{return (document.body&&document.body.innerText?document.body.innerText:'').replace(/\\s+/g,' ').trim().slice(0,2200);}catch(e){return '';}})()",
                        2);
                excerpt = (raw != null && !raw.startsWith("ERROR:")) ? raw.trim() : "";
            }
            final String fUrl = url;
            final String fTitle = title;
            final String fExcerpt = excerpt;
            AndroidUtilities.runOnUIThread(() -> {
                if (isFinishing() || getParentActivity() == null) return;
                StringBuilder prompt = new StringBuilder();
                prompt.append("Help me with the webpage currently open in Cloud Browser (profile: ")
                        .append(prof).append("):\n");
                if (!TextUtils.isEmpty(fTitle)) prompt.append("Title: ").append(fTitle).append("\n");
                prompt.append("URL: ").append(fUrl);
                if (!TextUtils.isEmpty(fExcerpt)) {
                    prompt.append("\n\nPage excerpt:\n").append(fExcerpt);
                }
                prompt.append("\n\nSummarize the key points and tell me what I can do next on this page.");
                AuraAiChatFragment.openWithContext(this, prompt.toString(), true);
            });
        }, "AuraCbAskAi");
        t.setDaemon(true);
        t.start();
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
        if (!active) toolIconViews.add(iv);
        f.addView(iv, LayoutHelper.createFrame(20, 20, Gravity.CENTER));
        return f;
    }

    private GradientDrawable makeGlassPillDrawable(int radiusDp) {
        int bg = AuraUiHelper.isDarkSurface() ? 0xEE1E293B : 0xF5FFFFFF;
        int stroke = AuraUiHelper.isDarkSurface() ? 0x33FFFFFF : 0x1F000000;
        return AuraUiHelper.makeRoundedDrawable(bg, stroke, radiusDp);
    }
}
