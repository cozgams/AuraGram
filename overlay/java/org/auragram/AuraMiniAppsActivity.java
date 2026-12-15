package org.auragram;

import android.content.Context;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.Toast;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.messenger.browser.Browser;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.LaunchActivity;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Unified Telegram Mini App Hub & Bookmark Manager (v26):
 * - Control Background Keep-Alive (ads keep running while using other apps), Mute Audio, and Platform Spoof
 * - Pin/Launch/Copy URL/Extract tgWebAppData/Send to Aura AI across any Telegram account
 * - Clear WebView HTTP cache, cookies, and storage in 1 tap
 */
public class AuraMiniAppsActivity extends AuraBaseFragment {

    private static final int ID_KEEP_ALIVE = 1;
    private static final int ID_MUTE_AUDIO = 2;
    private static final int ID_SKIP_CLOSE = 3;
    private static final int ID_PLATFORM = 4;
    private static final int ID_CLEAR_WEBVIEW = 5;
    private static final int ID_ADD_BOOKMARK = 6;
    private static final int ID_CLEAR_RECENT = 7;

    private static final int ID_BOOKMARK_BASE = 200;
    private static final int ID_RECENT_BASE = 600;

    private static final ExecutorService IO_EXEC = Executors.newSingleThreadExecutor();

    private List<AuraWebAppHelper.BookmarkEntry> bookmarks = new ArrayList<>();
    private List<AuraWebAppHelper.WebAppEntry> recents = new ArrayList<>();
    private volatile long webViewBytes = 0L;

    @Override
    protected CharSequence getTitle() {
        return "Mini App Hub";
    }

    @Override
    public View createView(Context context) {
        View v = super.createView(context);
        refreshWebViewSize(context);
        return v;
    }

    @Override
    public void onResume() {
        super.onResume();
        if (getParentActivity() != null) {
            refreshWebViewSize(getParentActivity());
        }
    }

    private void refreshWebViewSize(Context ctx) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext();
        IO_EXEC.execute(() -> {
            long sz = AuraCacheManager.getWebViewCacheBytes(app);
            AndroidUtilities.runOnUIThread(() -> {
                webViewBytes = sz;
                if (listView != null && listView.adapter != null && getParentActivity() != null) {
                    listView.adapter.update(false);
                }
            });
        });
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        Context ctx = getParentActivity();
        if (ctx == null) return;

        bookmarks = AuraWebAppHelper.loadBookmarks(ctx);
        recents = AuraWebAppHelper.getRecentUrls();
        boolean ka = AuraConfig.miniAppBackgroundKeepAlive;
        int pIdx = Math.max(0, Math.min(AuraWebAppHelper.PLATFORM_LABELS.length - 1, AuraConfig.miniAppPlatformMode));

        items.add(UItem.asCustomShadow(AuraUiHelper.createStatusHeroCard(
                ctx,
                R.drawable.aura_ic_preview,
                ka ? 0xFF22C55E : 0xFF42A5F5,
                ka ? 0xFF15803D : 0xFF1569CF,
                ka ? "Mini App Keep-Alive ON" : "Mini App Hub",
                bookmarks.size() + " Pinned",
                ka ? AuraUiHelper.softGreenBg() : AuraUiHelper.softBlueBg(),
                ka ? AuraUiHelper.softGreenText() : AuraUiHelper.softBlueText(),
                AuraWebAppHelper.PLATFORM_LABELS[pIdx] + " · Cache " + AuraCacheManager.formatBytes(webViewBytes)
        )));

        items.add(UItem.asHeader("Mini App Controls"));
        items.add(UItem.asButtonCheck(ID_KEEP_ALIVE, "Mini App keep-alive", "Ads keep running in other apps.").setChecked(AuraConfig.miniAppBackgroundKeepAlive));
        items.add(UItem.asButtonCheck(ID_MUTE_AUDIO, "Mute Mini App audio", "Silent ads while keep-alive runs.").setChecked(AuraConfig.miniAppMuteAudio));
        items.add(UItem.asButtonCheck(ID_SKIP_CLOSE, "Skip Mini App close confirm", "Close bots in 1 tap.").setChecked(AuraConfig.skipMiniAppCloseConfirm));
        items.add(UItem.asButton(ID_PLATFORM, R.drawable.aura_ic_globe, "Platform spoof", AuraWebAppHelper.PLATFORM_LABELS[pIdx]));
        items.add(UItem.asButton(ID_CLEAR_WEBVIEW, R.drawable.msg_clear, "Clear WebView Cache & Cookies", AuraCacheManager.formatBytes(webViewBytes)));
        items.add(UItem.asShadow("Bookmarks stay synced across all accounts in your Vault and can be opened anytime."));

        items.add(UItem.asHeader("Pinned Bookmarks (" + bookmarks.size() + ")"));
        items.add(UItem.asButton(ID_ADD_BOOKMARK, R.drawable.msg_add, "Add Mini App Bookmark", "Title & URL").accent());
        if (bookmarks.isEmpty()) {
            items.add(UItem.asShadow("No pinned Mini Apps yet. Tap '+ Add Mini App Bookmark' or pin from any Mini App 3-dot menu."));
        } else {
            for (int i = 0; i < bookmarks.size(); i++) {
                AuraWebAppHelper.BookmarkEntry b = bookmarks.get(i);
                items.add(UItem.asButton(ID_BOOKMARK_BASE + i, R.drawable.msg_pin, b.title, compactUrl(b.url)));
            }
            items.add(UItem.asShadow("Tap any bookmark to open, copy WebApp URL or tgWebAppData, send to Aura AI, or remove."));
        }

        items.add(UItem.asHeader("Recent Mini Apps (" + recents.size() + ")"));
        if (recents.isEmpty()) {
            items.add(UItem.asShadow("Open any Telegram bot Mini App and it will appear here automatically with its launch URL."));
        } else {
            for (int i = 0; i < recents.size(); i++) {
                AuraWebAppHelper.WebAppEntry r = recents.get(i);
                items.add(UItem.asButton(ID_RECENT_BASE + i, R.drawable.aura_ic_preview, r.botTitle, compactUrl(r.fullUrl)));
            }
            items.add(UItem.asButton(ID_CLEAR_RECENT, R.drawable.msg_delete, "Clear Recent History").red());
            items.add(UItem.asShadow(null));
        }
    }

    private static String compactUrl(String url) {
        if (TextUtils.isEmpty(url)) return "";
        String clean = url.replaceFirst("^https?://", "");
        int hash = clean.indexOf('#');
        if (hash > 0) clean = clean.substring(0, hash);
        return clean.length() > 28 ? (clean.substring(0, 26) + "...") : clean;
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        Context ctx = getParentActivity();
        if (ctx == null) return;

        if (item.id >= ID_BOOKMARK_BASE && item.id < ID_BOOKMARK_BASE + bookmarks.size()) {
            AuraWebAppHelper.BookmarkEntry bm = bookmarks.get(item.id - ID_BOOKMARK_BASE);
            showUrlActions(ctx, view, bm.title, bm.url, true);
            return;
        }
        if (item.id >= ID_RECENT_BASE && item.id < ID_RECENT_BASE + recents.size()) {
            AuraWebAppHelper.WebAppEntry rec = recents.get(item.id - ID_RECENT_BASE);
            showUrlActions(ctx, view, rec.botTitle, rec.fullUrl, false);
            return;
        }

        switch (item.id) {
            case ID_KEEP_ALIVE:
                AuraConfig.setBoolean(AuraConfig.KEY_MINIAPP_BG_KEEP_ALIVE, !AuraConfig.miniAppBackgroundKeepAlive);
                AuraBackgroundService.syncServiceState(ctx);
                listView.adapter.update(true);
                break;
            case ID_MUTE_AUDIO:
                AuraConfig.setBoolean(AuraConfig.KEY_MINIAPP_MUTE_AUDIO, !AuraConfig.miniAppMuteAudio);
                AuraWebAppHelper.applyMuteToActiveWebView(AuraConfig.miniAppMuteAudio);
                listView.adapter.update(true);
                break;
            case ID_SKIP_CLOSE:
                AuraConfig.setBoolean(AuraConfig.KEY_SKIP_MINIAPP_CLOSE_CONFIRM, !AuraConfig.skipMiniAppCloseConfirm);
                listView.adapter.update(true);
                break;
            case ID_PLATFORM: {
                ItemOptions o = ItemOptions.makeOptions(this, view);
                for (int i = 0; i < AuraWebAppHelper.PLATFORM_LABELS.length; i++) {
                    final int idx = i;
                    o.addChecked(AuraConfig.miniAppPlatformMode == idx, AuraWebAppHelper.PLATFORM_LABELS[idx], () -> {
                        AuraConfig.setInt(AuraConfig.KEY_MINIAPP_PLATFORM_MODE, idx);
                        listView.adapter.update(true);
                    });
                }
                o.setGravity(Gravity.RIGHT).show();
                break;
            }
            case ID_CLEAR_WEBVIEW: {
                long freed = AuraWebAppHelper.clearWebViewCacheAndCookies(ctx, true);
                if (freed > 0) AuraConfig.recordCleanup(ctx, freed);
                Toast.makeText(ctx, "Cleared WebView cache & cookies (" + AuraCacheManager.formatBytes(freed) + ")", Toast.LENGTH_LONG).show();
                refreshWebViewSize(ctx);
                break;
            }
            case ID_ADD_BOOKMARK:
                promptAddBookmark(ctx);
                break;
            case ID_CLEAR_RECENT:
                AuraWebAppHelper.clearRecentUrls();
                listView.adapter.update(true);
                Toast.makeText(ctx, "Cleared recent Mini App history", Toast.LENGTH_SHORT).show();
                break;
        }
    }

    private void showUrlActions(Context ctx, View anchor, String title, String url, boolean isBookmark) {
        ItemOptions o = ItemOptions.makeOptions(this, anchor);
        o.add(R.drawable.msg_openin, "Open Mini App", () -> {
            Context host = LaunchActivity.instance != null ? LaunchActivity.instance : ctx;
            Browser.openUrl(host, url);
        });
        if (!isBookmark) {
            o.add(R.drawable.msg_pin, "Pin to Bookmarks", () -> {
                AuraWebAppHelper.addBookmark(ctx, title, url);
                listView.adapter.update(true);
                Toast.makeText(ctx, "Pinned " + title, Toast.LENGTH_SHORT).show();
            });
        }
        o.add(R.drawable.msg_copy, "Copy Full WebApp URL", () -> {
            AuraWebAppHelper.copyToClipboard(ctx, "WebApp URL", url);
            Toast.makeText(ctx, "Copied WebApp URL", Toast.LENGTH_SHORT).show();
        });
        String initData = AuraWebAppHelper.extractTgWebAppData(url);
        if (!TextUtils.isEmpty(initData)) {
            o.add(R.drawable.aura_ic_key, "Copy tgWebAppData", () -> {
                AuraWebAppHelper.copyToClipboard(ctx, "tgWebAppData", initData);
                Toast.makeText(ctx, "Copied tgWebAppData", Toast.LENGTH_SHORT).show();
            });
        }
        o.add(R.drawable.aura_ic_ai, "Send to Aura AI", () ->
                AuraAiChatFragment.openWithContext(this, "Inspect this Telegram Mini App launch URL:\n" + url));
        if (isBookmark) {
            o.add(R.drawable.msg_delete, "Remove Bookmark", true, () -> {
                AuraWebAppHelper.removeBookmark(ctx, url);
                listView.adapter.update(true);
            });
        }
        o.setGravity(Gravity.RIGHT).show();
    }

    private void promptAddBookmark(Context ctx) {
        EditText titleEt = AuraUiHelper.createStyledInput(ctx, "Title (e.g. Wallet Bot)", "", false);
        EditText urlEt = AuraUiHelper.createStyledInput(ctx, "https://t.me/bot/app or https://...", "", false);
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Add Mini App Bookmark");
        b.setView(AuraUiHelper.wrapDialogField(ctx, titleEt, urlEt));
        b.setPositiveButton("Save", (d, w) -> {
            String t = titleEt.getText().toString().trim();
            String u = urlEt.getText().toString().trim();
            if (TextUtils.isEmpty(u)) {
                Toast.makeText(ctx, "URL is required", Toast.LENGTH_SHORT).show();
                return;
            }
            if (TextUtils.isEmpty(t)) t = "Mini App";
            AuraWebAppHelper.addBookmark(ctx, t, u);
            listView.adapter.update(true);
        });
        b.setNegativeButton("Cancel", null);
        showDialog(b.create());
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        return false;
    }
}
