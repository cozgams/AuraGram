package org.auragram;

import android.annotation.SuppressLint;
import android.Manifest;
import android.app.Activity;
import android.app.DownloadManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.PorterDuff;
import android.net.Uri;
import android.os.Environment;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.GeolocationPermissions;
import android.webkit.PermissionRequest;
import android.webkit.URLUtil;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.ValueCallback;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Components.Bulletin;
import org.telegram.ui.Components.LayoutHelper;

import java.io.ByteArrayInputStream;
import java.lang.ref.WeakReference;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Muse-style in-app browser:
 * - Real WebView with URL bar, back/forward, reload, downloads, share and external open
 * - Registers the active WebView with AuraWebAppHelper so Aura AI can inspect/click/type/scroll
 * - Aura AI opens it with aura_navigate { screen: "browser", path: "https://..." }
 */
public class AuraBrowserActivity extends BaseFragment {

    private static final int MENU_RELOAD = 1;
    private static final int MENU_SHARE = 2;
    private static final int MENU_EXTERNAL = 3;
    private static final int MENU_HOME = 4;
    private static final int MENU_BOOKMARK = 5;
    private static final int MENU_BOOKMARKS = 6;
    private static final int MENU_HISTORY = 7;
    private static final int REQ_FILE_CHOOSER = 4321;
    private static final String HOME_URL = "https://duckduckgo.com/";
    private static final String PREFS = "auragram_browser";
    private static final String KEY_BOOKMARKS = "bookmarks";
    private static final String KEY_HISTORY = "history";

    private static final class Page {
        final String title;
        final String url;
        Page(String title, String url) { this.title = title; this.url = url; }
    }

    private static volatile WeakReference<AuraBrowserActivity> CURRENT = new WeakReference<>(null);

    private final String initialUrl;
    private volatile boolean userInControl;
    private Context hostContext;
    private WebView webView;
    private EditText urlInput;
    private ProgressBar loadProgress;
    private TextView backBtn;
    private TextView forwardBtn;
    private TextView goBtn;
    private TextView controlLabel;
    private TextView controlButton;
    private TextView avatarView;
    private LinearLayout bottomControlBar;
    private ValueCallback<Uri[]> filePathCallback;
    private AuraUiHelper.FrostedHeaderScrim headerScrim;
    private LinearLayout rootCol;
    private LinearLayout navBarRef;
    private View topDividerRef;
    private View barDivRef;

    @Override
    protected boolean useFadeDrawableForActionBar() {
        return false;
    }

    @Override
    protected void onViewCreated(View view) {
        super.onViewCreated(view);
        if (view instanceof FrameLayout && actionBar != null) {
            actionBar.setBackgroundColor(android.graphics.Color.TRANSPARENT);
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
        if (navBarRef != null) navBarRef.setBackgroundColor(AuraUiHelper.pageBg());
        if (urlInput != null) {
            urlInput.setTextColor(AuraUiHelper.textPrimary());
            urlInput.setHintTextColor(AuraUiHelper.textSecondary());
            urlInput.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.cardBg(), 0, 18));
        }
        if (topDividerRef != null) topDividerRef.setBackgroundColor(AuraUiHelper.dividerCol());
        if (barDivRef != null) barDivRef.setBackgroundColor(AuraUiHelper.dividerCol());
        if (backBtn != null) {
            backBtn.setTextColor(AuraUiHelper.textPrimary());
            backBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.surfaceAltBg(), AuraUiHelper.cardBorder(), 10));
        }
        if (forwardBtn != null) {
            forwardBtn.setTextColor(AuraUiHelper.textPrimary());
            forwardBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.surfaceAltBg(), AuraUiHelper.cardBorder(), 10));
        }
        if (goBtn != null) {
            goBtn.setTextColor(AuraUiHelper.softBlueText());
            goBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 14));
        }
        if (avatarView != null) {
            avatarView.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.accentBlue(), 0, 16));
        }
        if (controlButton != null) {
            controlButton.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.accentBlue(), 0, 22));
        }
        if (loadProgress != null && loadProgress.getProgressDrawable() != null) {
            loadProgress.getProgressDrawable().setColorFilter(AuraUiHelper.accentBlue(), PorterDuff.Mode.SRC_IN);
        }
        if (bottomControlBar != null) bottomControlBar.setBackgroundColor(AuraUiHelper.cardBg());
        if (controlLabel != null) controlLabel.setTextColor(AuraUiHelper.textPrimary());
        if (actionBar != null) {
            actionBar.setTitleColor(AuraUiHelper.textPrimary());
            actionBar.setSubtitleColor(AuraUiHelper.textSecondary());
            actionBar.setItemsColor(AuraUiHelper.textPrimary(), false);
        }
        updateControlUi();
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

    public AuraBrowserActivity() {
        this("", false);
    }

    public AuraBrowserActivity(String url) {
        this(url, false);
    }

    public AuraBrowserActivity(String url, boolean aiControl) {
        this.initialUrl = url != null ? url.trim() : "";
        this.userInControl = !aiControl;
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    public View createView(Context context) {
        hostContext = context;
        CURRENT = new WeakReference<>(this);
        actionBar.setAddToContainer(false);
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setAllowOverlayTitle(false);
        actionBar.setCastShadows(false);
        actionBar.setTitle("Browser");
        actionBar.setSubtitle("Aura AI can control this page");
        actionBar.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        actionBar.setTitleColor(AuraUiHelper.textPrimary());
        actionBar.setSubtitleColor(AuraUiHelper.textSecondary());
        actionBar.setItemsColor(AuraUiHelper.textPrimary(), false);

        org.telegram.ui.ActionBar.ActionBarMenu menu = actionBar.createMenu();
        View reloadItem = menu.addItem(MENU_RELOAD, R.drawable.msg_retry);
        if (reloadItem != null) reloadItem.setContentDescription("Reload page");
        View shareItem = menu.addItem(MENU_SHARE, R.drawable.msg_share);
        if (shareItem != null) shareItem.setContentDescription("Share URL");
        org.telegram.ui.ActionBar.ActionBarMenuItem more = menu.addItem(0, R.drawable.ic_ab_other);
        if (more != null) more.setContentDescription("More options");
        more.addSubItem(MENU_HOME, R.drawable.aura_ic_globe, "Home");
        more.addSubItem(MENU_BOOKMARK, R.drawable.msg_saved, "Bookmark Page");
        more.addSubItem(MENU_BOOKMARKS, R.drawable.msg_folders, "Bookmarks");
        more.addSubItem(MENU_HISTORY, R.drawable.msg_retry, "History");
        more.addSubItem(MENU_EXTERNAL, R.drawable.msg_openin, "Open in Browser");

        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                } else if (id == MENU_RELOAD) {
                    if (webView != null) webView.reload();
                } else if (id == MENU_SHARE) {
                    shareCurrentUrl();
                } else if (id == MENU_EXTERNAL) {
                    openCurrentExternal();
                } else if (id == MENU_HOME) {
                    loadUrl(HOME_URL);
                } else if (id == MENU_BOOKMARK) {
                    toggleBookmark();
                } else if (id == MENU_BOOKMARKS) {
                    showBookmarks();
                } else if (id == MENU_HISTORY) {
                    showHistory();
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

        LinearLayout navBar = new LinearLayout(context);
        navBarRef = navBar;
        navBar.setOrientation(LinearLayout.HORIZONTAL);
        navBar.setGravity(Gravity.CENTER_VERTICAL);
        navBar.setBackgroundColor(AuraUiHelper.pageBg());
        navBar.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(4), AndroidUtilities.dp(10), AndroidUtilities.dp(8));

        backBtn = makeNavButton(context, "Back");
        backBtn.setOnClickListener(v -> {
            AuraUiHelper.hapticTap(v);
            if (webView != null && webView.canGoBack()) webView.goBack();
        });
        navBar.addView(backBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, 34));

        forwardBtn = makeNavButton(context, "Fwd");
        forwardBtn.setOnClickListener(v -> {
            AuraUiHelper.hapticTap(v);
            if (webView != null && webView.canGoForward()) webView.goForward();
        });
        navBar.addView(forwardBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, 34, 0, 0, 6, 0));

        urlInput = new EditText(context);
        urlInput.setSingleLine(true);
        urlInput.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        urlInput.setTextColor(AuraUiHelper.textPrimary());
        urlInput.setHintTextColor(AuraUiHelper.textSecondary());
        urlInput.setHint("Search or enter URL");
        urlInput.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.cardBg(), 0, 18));
        urlInput.setElevation(AndroidUtilities.dp(1));
        urlInput.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(5), AndroidUtilities.dp(12), AndroidUtilities.dp(5));
        urlInput.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        urlInput.setImeOptions(EditorInfo.IME_ACTION_GO);
        urlInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_GO) {
                loadUrlFromInput();
                return true;
            }
            return false;
        });
        navBar.addView(urlInput, new LinearLayout.LayoutParams(0, AndroidUtilities.dp(36), 1f));

        goBtn = makeNavButton(context, "Go");
        goBtn.setTextColor(AuraUiHelper.softBlueText());
        goBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 14));
        goBtn.setOnClickListener(v -> {
            AuraUiHelper.hapticTap(v);
            loadUrlFromInput();
        });
        navBar.addView(goBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, 34, 0, 0, 6, 0));

        root.addView(navBar, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        View divider = new View(context);
        topDividerRef = divider;
        divider.setBackgroundColor(AuraUiHelper.dividerCol());
        root.addView(divider, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 1));

        webView = new WebView(context);
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setDatabaseEnabled(true);
        ws.setLoadWithOverviewMode(true);
        ws.setUseWideViewPort(true);
        ws.setAllowFileAccess(false);
        ws.setAllowContentAccess(false);
        ws.setAllowFileAccessFromFileURLs(false);
        ws.setAllowUniversalAccessFromFileURLs(false);
        ws.setJavaScriptCanOpenWindowsAutomatically(false);
        ws.setSupportMultipleWindows(false);
        ws.setMediaPlaybackRequiresUserGesture(true);
        ws.setBuiltInZoomControls(true);
        ws.setDisplayZoomControls(false);
        ws.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        try {
            ws.setSafeBrowsingEnabled(true);
        } catch (Throwable ignore) {
        }

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (request == null || request.getUrl() == null) return false;
                return handleUrl(view, request.getUrl());
            }

            @SuppressWarnings("deprecation")
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                if (TextUtils.isEmpty(url)) return false;
                return handleUrl(view, Uri.parse(url));
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                if (request != null && request.getUrl() != null) {
                    Uri u = request.getUrl();
                    String s = u.getScheme() != null ? u.getScheme().toLowerCase(Locale.US) : "";
                    boolean allowed = "data".equals(s) || "blob".equals(s) || "about".equals(s)
                            || (("http".equals(s) || "https".equals(s)) && u.getPort() != 8765 && AuraCloudBrowserEngine.isSafePublicUrlResolved(u.toString()));
                    if (!allowed) {
                        return new WebResourceResponse(
                                "text/plain",
                                "UTF-8",
                                403,
                                "Forbidden",
                                null,
                                new ByteArrayInputStream("Blocked unsafe request".getBytes(StandardCharsets.UTF_8))
                        );
                    }
                }
                return super.shouldInterceptRequest(view, request);
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                super.onPageStarted(view, url, favicon);
                if (loadProgress != null) loadProgress.setVisibility(View.VISIBLE);
                updateUrlBar(url);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if (loadProgress != null) loadProgress.setVisibility(View.GONE);
                updateUrlBar(url);
                updateNavigationButtons();
                view.postDelayed(AuraBrowserActivity.this::updateNavigationButtons, 350);
                recordHistory(url, view.getTitle());
                AuraWebAppHelper.setActiveWebView(view);
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                super.onReceivedError(view, request, error);
                if (request != null && request.isForMainFrame()) {
                    String msg = error != null && error.getDescription() != null
                            ? error.getDescription().toString() : "Page failed to load";
                    AuraUiHelper.showErrorBulletin(AuraBrowserActivity.this, msg);
                    if (loadProgress != null) loadProgress.setVisibility(View.GONE);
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
            public void onReceivedTitle(WebView view, String title) {
                if (!TextUtils.isEmpty(title)) {
                    if (actionBar != null) actionBar.setSubtitle(title);
                }
            }

            @Override
            public void onPermissionRequest(PermissionRequest request) {
                if (request == null) return;
                Activity act = getParentActivity();
                Uri originUri = request.getOrigin();
                String scheme = originUri != null && originUri.getScheme() != null
                        ? originUri.getScheme().toLowerCase(Locale.US) : "";
                if (!"https".equals(scheme) || act == null || act.isFinishing()
                        || (android.os.Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) {
                    try { request.deny(); } catch (Throwable ignore) {}
                    return;
                }
                final List<String> allowed = new ArrayList<>();
                final List<String> labels = new ArrayList<>();
                for (String resource : request.getResources()) {
                    if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(resource)
                            && act.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                        allowed.add(resource);
                        labels.add("Camera");
                    } else if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(resource)
                            && act.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                        allowed.add(resource);
                        labels.add("Microphone");
                    }
                }
                if (allowed.isEmpty()) {
                    try { request.deny(); } catch (Throwable ignore) {}
                    return;
                }
                final boolean[] answered = new boolean[]{false};
                String hostLabel = originUri.getHost() != null ? originUri.getHost() : originUri.toString();
                AlertDialog.Builder pb = new AlertDialog.Builder(act);
                pb.setTitle("Allow Site Access?");
                pb.setMessage(hostLabel + " wants to use: " + TextUtils.join(", ", labels));
                pb.setPositiveButton("Allow", (d, w) -> {
                    answered[0] = true;
                    try { request.grant(allowed.toArray(new String[0])); } catch (Throwable ignore) {}
                });
                pb.setNegativeButton("Deny", (d, w) -> {
                    answered[0] = true;
                    try { request.deny(); } catch (Throwable ignore) {}
                });
                android.app.Dialog shown = showDialog(pb.create(), false, d -> {
                    if (!answered[0]) {
                        answered[0] = true;
                        try { request.deny(); } catch (Throwable ignore) {}
                    }
                });
                if (shown == null && !answered[0]) {
                    answered[0] = true;
                    try { request.deny(); } catch (Throwable ignore) {}
                }
            }

            @Override
            public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback callback) {
                if (callback == null) return;
                Activity act = getParentActivity();
                Uri originUri = !TextUtils.isEmpty(origin) ? Uri.parse(origin) : null;
                String scheme = originUri != null && originUri.getScheme() != null
                        ? originUri.getScheme().toLowerCase(Locale.US) : "";
                boolean hasPerm = act != null && !act.isFinishing()
                        && (android.os.Build.VERSION.SDK_INT < 17 || !act.isDestroyed())
                        && act.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
                if (!"https".equals(scheme) || !hasPerm) {
                    callback.invoke(origin, false, false);
                    return;
                }
                final boolean[] answered = new boolean[]{false};
                String hostLabel = originUri.getHost() != null ? originUri.getHost() : origin;
                AlertDialog.Builder gb = new AlertDialog.Builder(act);
                gb.setTitle("Share Location?");
                gb.setMessage(hostLabel + " is requesting your location.");
                gb.setPositiveButton("Allow", (d, w) -> {
                    answered[0] = true;
                    callback.invoke(origin, true, false);
                });
                gb.setNegativeButton("Deny", (d, w) -> {
                    answered[0] = true;
                    callback.invoke(origin, false, false);
                });
                android.app.Dialog shown = showDialog(gb.create(), false, d -> {
                    if (!answered[0]) {
                        answered[0] = true;
                        callback.invoke(origin, false, false);
                    }
                });
                if (shown == null && !answered[0]) {
                    answered[0] = true;
                    callback.invoke(origin, false, false);
                }
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (filePathCallback != null) {
                    try { filePathCallback.onReceiveValue(null); } catch (Throwable ignore) {}
                }
                filePathCallback = callback;
                try {
                    Intent pick = new Intent(Intent.ACTION_GET_CONTENT);
                    pick.addCategory(Intent.CATEGORY_OPENABLE);
                    pick.setType("*/*");
                    if (params != null && params.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE) {
                        pick.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                    }
                    startActivityForResult(Intent.createChooser(pick, "Choose file"), REQ_FILE_CHOOSER);
                    return true;
                } catch (Throwable e) {
                    filePathCallback = null;
                    try { callback.onReceiveValue(null); } catch (Throwable ignore) {}
                    AuraUiHelper.showErrorBulletin(AuraBrowserActivity.this, "File picker unavailable");
                    return false;
                }
            }
        });

        webView.setDownloadListener(new DownloadListener() {
            @Override
            public void onDownloadStart(String url, String userAgent, String contentDisposition,
                                        String mimeType, long contentLength) {
                if (TextUtils.isEmpty(url)) return;
                final String cleanUrl = url.trim();
                final String lowUrl = cleanUrl.toLowerCase(Locale.US);
                if ((!lowUrl.startsWith("http://") && !lowUrl.startsWith("https://"))
                        || Uri.parse(cleanUrl).getPort() == 8765) {
                    AuraUiHelper.showErrorBulletin(AuraBrowserActivity.this, "Blocked unsafe download URL");
                    return;
                }
                Thread dlCheck = new Thread(() -> {
                    boolean safe = AuraCloudBrowserEngine.isSafePublicUrlResolved(cleanUrl);
                    AndroidUtilities.runOnUIThread(() -> {
                        if (isFinished || getParentActivity() == null) return;
                        if (!safe) {
                            AuraUiHelper.showErrorBulletin(AuraBrowserActivity.this, "Blocked unsafe download URL");
                            return;
                        }
                        try {
                            DownloadManager.Request req = new DownloadManager.Request(Uri.parse(cleanUrl));
                            req.setMimeType(mimeType);
                            String fileName = URLUtil.guessFileName(cleanUrl, contentDisposition, mimeType);
                            fileName = fileName != null ? fileName.replaceAll("[\\\\/]+", "_").replace("..", "_").trim() : "";
                            if (TextUtils.isEmpty(fileName)) fileName = "download";
                            req.setTitle(fileName);
                            req.setDescription("Downloaded from AuraGram Browser");
                            req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                            try {
                                req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName);
                            } catch (SecurityException se) {
                                req.setDestinationInExternalFilesDir(context.getApplicationContext(), Environment.DIRECTORY_DOWNLOADS, fileName);
                            }
                            if (!TextUtils.isEmpty(userAgent)) req.addRequestHeader("User-Agent", userAgent);
                            String cookies = CookieManager.getInstance().getCookie(cleanUrl);
                            if (!TextUtils.isEmpty(cookies)) req.addRequestHeader("Cookie", cookies);
                            DownloadManager dm = (DownloadManager) context.getSystemService(Context.DOWNLOAD_SERVICE);
                            if (dm != null) {
                                dm.enqueue(req);
                                AuraUiHelper.showInfoBulletin(AuraBrowserActivity.this, "Downloading " + fileName);
                            }
                        } catch (Throwable e) {
                            AuraUiHelper.showErrorBulletin(AuraBrowserActivity.this, AuraUiHelper.friendlyNetworkError(e, "Download failed"));
                        }
                    });
                }, "AuraDlCheck");
                dlCheck.setDaemon(true);
                dlCheck.start();
            }
        });

        FrameLayout webWrap = new FrameLayout(context);
        webWrap.addView(webView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // Bottom takeover / hand-back control bar docked cleanly below WebView (never overlaps page content!)
        LinearLayout controlBar = new LinearLayout(context);
        bottomControlBar = controlBar;
        controlBar.setOrientation(LinearLayout.HORIZONTAL);
        controlBar.setGravity(Gravity.CENTER_VERTICAL);
        controlBar.setBackgroundColor(AuraUiHelper.cardBg());
        controlBar.setElevation(AndroidUtilities.dp(4));
        controlBar.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(8), AndroidUtilities.dp(12),
                AndroidUtilities.dp(8) + AndroidUtilities.navigationBarHeight);

        TextView avatar = new TextView(context);
        avatarView = avatar;
        avatar.setText("A");
        avatar.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        avatar.setTypeface(AndroidUtilities.bold());
        avatar.setTextColor(0xFFFFFFFF);
        avatar.setGravity(Gravity.CENTER);
        avatar.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.accentBlue(), 0, 16));
        controlBar.addView(avatar, new LinearLayout.LayoutParams(AndroidUtilities.dp(32), AndroidUtilities.dp(32)));

        controlLabel = new TextView(context);
        controlLabel.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        controlLabel.setTextColor(AuraUiHelper.textPrimary());
        controlLabel.setSingleLine(true);
        controlLabel.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        labelLp.leftMargin = AndroidUtilities.dp(8);
        labelLp.rightMargin = AndroidUtilities.dp(8);
        controlBar.addView(controlLabel, labelLp);

        controlButton = new TextView(context);
        controlButton.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        controlButton.setTypeface(AndroidUtilities.bold());
        controlButton.setTextColor(0xFFFFFFFF);
        controlButton.setGravity(Gravity.CENTER);
        controlButton.setSingleLine(true);
        controlButton.setPadding(AndroidUtilities.dp(16), AndroidUtilities.dp(9), AndroidUtilities.dp(16), AndroidUtilities.dp(9));
        controlButton.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.accentBlue(), 0, 22));
        controlButton.setOnClickListener(v -> {
            AuraUiHelper.hapticTap(v);
            toggleControl();
        });
        controlBar.addView(controlButton, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));

        root.addView(webWrap, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        View barDiv = new View(context);
        barDivRef = barDiv;
        barDiv.setBackgroundColor(AuraUiHelper.dividerCol());
        root.addView(barDiv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1));
        root.addView(controlBar, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        outerRoot.addView(root, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        updateControlUi();
        AuraWebAppHelper.setActiveWebView(webView);
        loadUrl(TextUtils.isEmpty(initialUrl) ? HOME_URL : initialUrl);
        Bulletin.addDelegate(this, new Bulletin.Delegate() {
            @Override
            public int getBottomOffset(int tag) {
                if (bottomControlBar != null && bottomControlBar.getHeight() > 0) {
                    return bottomControlBar.getHeight() + AndroidUtilities.dp(4);
                }
                return AndroidUtilities.navigationBarHeight + AndroidUtilities.dp(56);
            }
        });
        fragmentView = outerRoot;
        return fragmentView;
    }

    private void toggleControl() {
        userInControl = !userInControl;
        updateControlUi();
        AuraUiHelper.showInfoBulletin(this, userInControl
                ? "You are in control. Aura AI browser actions are paused."
                : "Handed back. Aura AI can use the browser again.");
    }

    private void updateControlUi() {
        String status = userInControl ? "You're in control" : "Aura AI is using the browser";
        if (controlLabel != null) controlLabel.setText(status);
        if (controlButton != null) controlButton.setText(userInControl ? "Hand back" : "Take over");
    }

    public static boolean isUserInControl(WebView wv) {
        AuraBrowserActivity current = CURRENT != null ? CURRENT.get() : null;
        return current != null && current.webView == wv && current.userInControl;
    }

    public static String userInControlMessage() {
        return "USER_IN_CONTROL: The user has taken over the browser. Ask them to tap Hand back before controlling the page.";
    }

    private SharedPreferences browserPrefs() {
        return hostContext != null ? hostContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE) : null;
    }

    private List<Page> loadPages(String key) {
        List<Page> out = new ArrayList<>();
        SharedPreferences p = browserPrefs();
        if (p == null) return out;
        try {
            JSONArray arr = new JSONArray(p.getString(key, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null) {
                    String t = o.isNull("title") ? "" : o.optString("title", "");
                    String u = o.isNull("url") ? "" : o.optString("url", "");
                    out.add(new Page(t, u));
                }
            }
        } catch (Throwable ignore) {
        }
        return out;
    }

    private void savePages(String key, List<Page> pages) {
        SharedPreferences p = browserPrefs();
        if (p == null) return;
        try {
            JSONArray arr = new JSONArray();
            for (Page page : pages) {
                if (TextUtils.isEmpty(page.url)) continue;
                JSONObject o = new JSONObject();
                o.put("title", page.title != null ? page.title : "");
                o.put("url", page.url);
                arr.put(o);
            }
            p.edit().putString(key, arr.toString()).apply();
        } catch (Throwable ignore) {
        }
    }

    private void recordHistory(String url, String title) {
        if (TextUtils.isEmpty(url) || "about:blank".equals(url)) return;
        List<Page> history = loadPages(KEY_HISTORY);
        for (int i = history.size() - 1; i >= 0; i--) {
            if (url.equals(history.get(i).url)) history.remove(i);
        }
        history.add(0, new Page(!TextUtils.isEmpty(title) ? title : url, url));
        while (history.size() > 80) history.remove(history.size() - 1);
        savePages(KEY_HISTORY, history);
    }

    private void toggleBookmark() {
        String url = currentUrl();
        if (TextUtils.isEmpty(url) || "about:blank".equals(url)) return;
        List<Page> bookmarks = loadPages(KEY_BOOKMARKS);
        boolean removed = false;
        for (int i = bookmarks.size() - 1; i >= 0; i--) {
            if (url.equals(bookmarks.get(i).url)) {
                bookmarks.remove(i);
                removed = true;
            }
        }
        if (!removed) {
            String title = webView != null && !TextUtils.isEmpty(webView.getTitle()) ? webView.getTitle() : url;
            bookmarks.add(0, new Page(title, url));
            while (bookmarks.size() > 80) bookmarks.remove(bookmarks.size() - 1);
        }
        savePages(KEY_BOOKMARKS, bookmarks);
        AuraUiHelper.showInfoBulletin(this, removed ? "Bookmark removed" : "Bookmark added");
    }

    private void showPagesDialog(String title, String key) {
        final List<Page> pages = loadPages(key);
        if (pages.isEmpty()) {
            AuraUiHelper.showInfoBulletin(this, "No " + title.toLowerCase(Locale.US) + " yet");
            return;
        }
        String[] labels = new String[pages.size()];
        for (int i = 0; i < pages.size(); i++) {
            Page p = pages.get(i);
            String label = !TextUtils.isEmpty(p.title) && !p.title.equals(p.url) ? p.title : p.url;
            if (label.length() > 70) label = label.substring(0, 67) + "...";
            labels[i] = label;
        }
        Activity act = getParentActivity();
        if (isFinished || act == null || act.isFinishing()
                || (android.os.Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) {
            return;
        }
        AlertDialog.Builder b = new AlertDialog.Builder(act);
        b.setTitle(title);
        b.setItems(labels, (dialog, which) -> {
            if (which >= 0 && which < pages.size()) loadUrl(pages.get(which).url);
        });
        b.setNegativeButton("Close", null);
        showDialog(b.create());
    }

    private void showBookmarks() {
        showPagesDialog("Bookmarks", KEY_BOOKMARKS);
    }

    private void showHistory() {
        showPagesDialog("History", KEY_HISTORY);
    }

    private TextView makeNavButton(Context context, String label) {
        TextView tv = new TextView(context);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        tv.setTypeface(AndroidUtilities.bold());
        tv.setTextColor(AuraUiHelper.textPrimary());
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setPadding(AndroidUtilities.dp(8), 0, AndroidUtilities.dp(8), 0);
        tv.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.surfaceAltBg(), AuraUiHelper.cardBorder(), 10));
        return tv;
    }

    private boolean handleUrl(WebView view, Uri uri) {
        if (uri == null) return true;
        String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase(Locale.US) : "";
        if ("about".equals(scheme)) {
            return false;
        }
        if ("http".equals(scheme) || "https".equals(scheme)) {
            if (!AuraCloudBrowserEngine.isSafePublicUrl(uri.toString())) {
                AuraUiHelper.showErrorBulletin(this, "Blocked private or unsafe URL");
                return true;
            }
            return false;
        }
        if ("tg".equals(scheme) || "mailto".equals(scheme) || "tel".equals(scheme)) {
            try {
                launchExternal(new Intent(Intent.ACTION_VIEW, uri));
            } catch (Throwable ignore) {
                AuraUiHelper.showErrorBulletin(this, "No app can open this link");
            }
            return true;
        }
        AuraUiHelper.showErrorBulletin(this, "Blocked unsupported link scheme: " + scheme);
        return true;
    }

    private void loadUrlFromInput() {
        if (urlInput == null) return;
        String raw = urlInput.getText() != null ? urlInput.getText().toString() : "";
        loadUrl(normalizeUrl(raw));
    }

    private void loadUrl(String url) {
        if (webView == null) return;
        String target = normalizeUrl(url);
        if (!"about:blank".equalsIgnoreCase(target) && !AuraCloudBrowserEngine.isSafePublicUrl(target)) {
            AuraUiHelper.showErrorBulletin(this, "Blocked private or unsafe URL");
            return;
        }
        if (urlInput != null) urlInput.setText(target);
        webView.loadUrl(target);
    }

    private String normalizeUrl(String raw) {
        String s = raw != null ? raw.trim() : "";
        if (s.isEmpty()) return HOME_URL;
        String l = s.toLowerCase(Locale.US);
        if (l.startsWith("http://") || l.startsWith("https://") || "about:blank".equals(l)) return s;
        if (l.startsWith("www.") || l.matches("^[a-zA-Z0-9-]+(\\.[a-zA-Z0-9-]+)+(/.*)?$")) {
            return "https://" + s;
        }
        try {
            return "https://duckduckgo.com/?q=" + URLEncoder.encode(s, StandardCharsets.UTF_8.name());
        } catch (Throwable ignore) {
            return "https://duckduckgo.com/?q=" + s;
        }
    }

    private void updateUrlBar(String url) {
        if (urlInput == null || TextUtils.isEmpty(url)) return;
        if ("about:blank".equals(url)) return;
        urlInput.setText(url);
        if (urlInput.getText() != null) urlInput.setSelection(urlInput.getText().length());
    }

    private void updateNavigationButtons() {
        if (webView == null) return;
        if (backBtn != null) {
            backBtn.setEnabled(true);
            backBtn.setAlpha(webView.canGoBack() ? 1f : 0.4f);
        }
        if (forwardBtn != null) {
            forwardBtn.setEnabled(true);
            forwardBtn.setAlpha(webView.canGoForward() ? 1f : 0.4f);
        }
        if (actionBar != null) {
            String u = webView.getUrl();
            String title = webView.getTitle();
            actionBar.setSubtitle(!TextUtils.isEmpty(title) ? title
                    : (!TextUtils.isEmpty(u) ? u : "Aura AI can control this page"));
        }
    }

    private String currentUrl() {
        if (webView == null) return "";
        String u = webView.getUrl();
        return !TextUtils.isEmpty(u) ? u : (urlInput != null && urlInput.getText() != null ? urlInput.getText().toString() : "");
    }

    private void shareCurrentUrl() {
        String url = currentUrl();
        if (TextUtils.isEmpty(url)) return;
        try {
            Intent share = new Intent(Intent.ACTION_SEND);
            share.setType("text/plain");
            share.putExtra(Intent.EXTRA_TEXT, url);
            launchExternal(Intent.createChooser(share, "Share page"));
        } catch (Throwable ignore) {
        }
    }

    private void openCurrentExternal() {
        String url = currentUrl();
        if (TextUtils.isEmpty(url)) return;
        final String clean = url.trim();
        final String low = clean.toLowerCase(Locale.US);
        if ((!low.startsWith("http://") && !low.startsWith("https://"))
                || Uri.parse(clean).getPort() == 8765) {
            AuraUiHelper.showErrorBulletin(this, "Blocked unsafe external URL");
            return;
        }
        Thread extCheck = new Thread(() -> {
            boolean safe = AuraCloudBrowserEngine.isSafePublicUrlResolved(clean);
            AndroidUtilities.runOnUIThread(() -> {
                if (isFinished || getParentActivity() == null) return;
                if (!safe) {
                    AuraUiHelper.showErrorBulletin(this, "Blocked unsafe external URL");
                    return;
                }
                try {
                    launchExternal(new Intent(Intent.ACTION_VIEW, Uri.parse(clean)));
                } catch (Throwable ignore) {
                    AuraUiHelper.showErrorBulletin(this, "No browser available");
                }
            });
        }, "AuraExtCheck");
        extCheck.setDaemon(true);
        extCheck.start();
    }

    private void launchExternal(Intent intent) {
        Activity act = getParentActivity();
        if (act != null) {
            act.startActivity(intent);
            return;
        }
        if (hostContext != null) hostContext.startActivity(intent);
    }

    @Override
    public void onResume() {
        super.onResume();
        if (headerScrim != null) headerScrim.refresh();
        CURRENT = new WeakReference<>(this);
        if (webView != null) {
            try {
                webView.onResume();
                AuraWebAppHelper.setActiveWebView(webView);
            } catch (Throwable ignore) {
            }
        }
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
    public boolean onBackPressed(boolean invoked) {
        if (webView != null && webView.canGoBack()) {
            if (invoked) webView.goBack();
            return false;
        }
        return super.onBackPressed(invoked);
    }

    @Override
    public void onActivityResultFragment(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_FILE_CHOOSER) {
            ValueCallback<Uri[]> callback = filePathCallback;
            filePathCallback = null;
            if (callback == null) return;
            Uri[] results = null;
            if (resultCode == Activity.RESULT_OK && data != null) {
                if (data.getClipData() != null) {
                    int count = data.getClipData().getItemCount();
                    results = new Uri[count];
                    for (int i = 0; i < count; i++) {
                        results[i] = data.getClipData().getItemAt(i).getUri();
                    }
                } else if (data.getData() != null) {
                    results = new Uri[]{data.getData()};
                }
            }
            callback.onReceiveValue(results);
            return;
        }
        super.onActivityResultFragment(requestCode, resultCode, data);
    }

    @Override
    public void onFragmentDestroy() {
        if (headerScrim != null) {
            headerScrim.detach();
            headerScrim = null;
        }
        Bulletin.removeDelegate(this);
        super.onFragmentDestroy();
        if (filePathCallback != null) {
            try { filePathCallback.onReceiveValue(null); } catch (Throwable ignore) {}
            filePathCallback = null;
        }
        AuraBrowserActivity current = CURRENT != null ? CURRENT.get() : null;
        if (current == this) CURRENT = new WeakReference<>(null);
        if (webView != null) {
            AuraWebAppHelper.clearActiveWebView(webView);
            try {
                if (webView.getParent() instanceof android.view.ViewGroup) {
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
