package org.auragram;

import android.content.Context;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.messenger.browser.Browser;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.Components.IconBackgroundColors;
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
    private static final int ID_ADD_ROUTINE = 8;
    private static final int ID_RUN_ROUTINE = 9;

    private static final int ID_BOOKMARK_BASE = 200;
    private static final int ID_RECENT_BASE = 600;
    private static final int ID_ROUTINE_BASE = 900;

    private static final ExecutorService IO_EXEC = Executors.newSingleThreadExecutor(AuraUiHelper.daemonFactory("AuraMiniAppsIo"));

    private List<AuraWebAppHelper.BookmarkEntry> bookmarks = new ArrayList<>();
    private List<AuraWebAppHelper.WebAppEntry> recents = new ArrayList<>();
    private List<AuraWebAppHelper.RoutineBot> routineBots = new ArrayList<>();
    private volatile long webViewBytes = 0L;
    private volatile boolean clearing = false;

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
                if (!isFinished && listView != null && listView.adapter != null && getParentActivity() != null) {
                    safeUpdateList(false);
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
        routineBots = AuraWebAppHelper.loadRoutineBots(ctx);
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
        items.add(AuraUiHelper.colorRow(ID_PLATFORM, IconBackgroundColors.CYAN, R.drawable.aura_ic_globe, "Device Mode", AuraWebAppHelper.PLATFORM_LABELS[pIdx]));
        items.add(AuraUiHelper.colorRow(ID_CLEAR_WEBVIEW, IconBackgroundColors.ORANGE, R.drawable.msg_clear, "Clear WebView Cache", AuraCacheManager.formatBytes(webViewBytes)));
        items.add(UItem.asShadow("Bookmarks stay synced across all accounts in your Vault and can be opened anytime."));

        items.add(UItem.asHeader("Daily Bot Routine (" + routineBots.size() + ")"));
        items.add(AuraUiHelper.colorRow(ID_ADD_ROUTINE, IconBackgroundColors.GREEN, R.drawable.msg_add, "Add Routine Bot", "Daily checklist").accent());
        if (!routineBots.isEmpty()) {
            String activeAccId = getActiveAccountRecordId(ctx);
            int doneCnt = !TextUtils.isEmpty(activeAccId) ? AuraWebAppHelper.countRoutineDoneToday(ctx, activeAccId) : 0;
            items.add(AuraUiHelper.colorRow(ID_RUN_ROUTINE, IconBackgroundColors.BLUE, R.drawable.aura_ic_skill, "Run Routine for Active Account", doneCnt + "/" + routineBots.size() + " done"));
            for (int i = 0; i < routineBots.size(); i++) {
                AuraWebAppHelper.RoutineBot rb = routineBots.get(i);
                boolean d = !TextUtils.isEmpty(activeAccId) && AuraWebAppHelper.isRoutineBotDoneToday(ctx, activeAccId, rb.url);
                items.add(AuraUiHelper.colorRow(ID_ROUTINE_BASE + i,
                        d ? IconBackgroundColors.GREEN : IconBackgroundColors.GRAY,
                        R.drawable.aura_ic_preview, rb.title, (d ? "Done · " : "") + compactUrl(rb.url)));
            }
            items.add(UItem.asShadow("Daily Bot Routine syncs cleanly with Account Vault so every account checks off Bot 1 -> Bot 2 -> Bot 3."));
        } else {
            items.add(UItem.asShadow("Pin daily Mini App bots here, or tap any Bookmark/Recent item -> Add to Daily Routine."));
        }

        items.add(UItem.asHeader("Pinned Bookmarks (" + bookmarks.size() + ")"));
        items.add(AuraUiHelper.colorRow(ID_ADD_BOOKMARK, IconBackgroundColors.BLUE, R.drawable.msg_add, "Add Bookmark", "Title & URL").accent());
        if (bookmarks.isEmpty()) {
            items.add(UItem.asShadow("No pinned Mini Apps yet. Tap 'Add Bookmark' above or pin from any Mini App's 3-dot menu."));
        } else {
            for (int i = 0; i < bookmarks.size(); i++) {
                AuraWebAppHelper.BookmarkEntry b = bookmarks.get(i);
                items.add(AuraUiHelper.colorRow(ID_BOOKMARK_BASE + i, IconBackgroundColors.PURPLE, R.drawable.msg_pin, b.title, compactUrl(b.url)));
            }
            items.add(UItem.asShadow("Tap any bookmark to open, copy WebApp URL or tgWebAppData, send to Aura AI, or remove."));
        }

        items.add(UItem.asHeader("Recent Mini Apps (" + recents.size() + ")"));
        if (recents.isEmpty()) {
            items.add(UItem.asShadow("Open any Telegram bot Mini App and it will appear here automatically with its launch URL."));
        } else {
            for (int i = 0; i < recents.size(); i++) {
                AuraWebAppHelper.WebAppEntry r = recents.get(i);
                items.add(AuraUiHelper.colorRow(ID_RECENT_BASE + i, IconBackgroundColors.BLUE_LIGHT, R.drawable.aura_ic_preview, r.botTitle, compactUrl(r.fullUrl)));
            }
            items.add(AuraUiHelper.colorRow(ID_CLEAR_RECENT, IconBackgroundColors.RED, R.drawable.msg_delete, "Clear Recent History").red());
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

        if (item.id >= ID_ROUTINE_BASE && item.id < ID_ROUTINE_BASE + routineBots.size()) {
            int idx = item.id - ID_ROUTINE_BASE;
            showRoutineBotActions(ctx, view, idx);
            return;
        }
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
                if (AuraConfig.miniAppBackgroundKeepAlive) {
                    AuraBackgroundService.syncOpenWebViewsKeepAlive(ctx);
                } else {
                    AuraBackgroundService.syncServiceState(ctx);
                }
                AuraWebAppHelper.applyAntiPauseToActiveWebViews();
                safeUpdateList(true);
                break;
            case ID_MUTE_AUDIO:
                AuraConfig.setBoolean(AuraConfig.KEY_MINIAPP_MUTE_AUDIO, !AuraConfig.miniAppMuteAudio);
                AuraWebAppHelper.applyMuteToActiveWebView(AuraConfig.miniAppMuteAudio);
                safeUpdateList(true);
                break;
            case ID_SKIP_CLOSE:
                AuraConfig.setBoolean(AuraConfig.KEY_SKIP_MINIAPP_CLOSE_CONFIRM, !AuraConfig.skipMiniAppCloseConfirm);
                safeUpdateList(true);
                break;
            case ID_PLATFORM: {
                ItemOptions o = ItemOptions.makeOptions(this, view);
                for (int i = 0; i < AuraWebAppHelper.PLATFORM_LABELS.length; i++) {
                    final int idx = i;
                    o.addChecked(AuraConfig.miniAppPlatformMode == idx, AuraWebAppHelper.PLATFORM_LABELS[idx], () -> {
                        AuraConfig.setInt(AuraConfig.KEY_MINIAPP_PLATFORM_MODE, idx);
                        safeUpdateList(true);
                    });
                }
                o.setGravity(Gravity.RIGHT).show();
                break;
            }
            case ID_CLEAR_WEBVIEW: {
                if (clearing) return;
                final Context appCtx = ctx.getApplicationContext();
                ItemOptions o = ItemOptions.makeOptions(this, view);
                o.add(R.drawable.msg_clear, "Clear Cache Only", "Keeps Mini App & Cloud Browser logins", () -> {
                    if (clearing) return;
                    clearing = true;
                    AuraUiHelper.showInfoBulletin(this, "Clearing WebView disk cache...");
                    IO_EXEC.execute(() -> {
                        long freed = 0L;
                        try {
                            freed = AuraWebAppHelper.clearWebViewCacheAndCookies(appCtx, false);
                            if (freed > 0) AuraConfig.recordCleanup(appCtx, freed);
                        } finally {
                            clearing = false;
                        }
                        final long fFreed = freed;
                        AndroidUtilities.runOnUIThread(() -> {
                            Context act = getParentActivity();
                            if (!isFinished && act != null) {
                                AuraUiHelper.showSuccessBulletin(this, "Cleared WebView disk cache (" + AuraCacheManager.formatBytes(fFreed) + ")");
                                refreshWebViewSize(act);
                            }
                        });
                    });
                });
                o.add(R.drawable.msg_delete, "Clear Cache & Cookies", true, () -> {
                    if (clearing) return;
                    clearing = true;
                    AuraUiHelper.showInfoBulletin(this, "Clearing WebView cache & cookies...");
                    IO_EXEC.execute(() -> {
                        long freed = 0L;
                        try {
                            freed = AuraWebAppHelper.clearWebViewCacheAndCookies(appCtx, true);
                            if (freed > 0) AuraConfig.recordCleanup(appCtx, freed);
                        } finally {
                            clearing = false;
                        }
                        final long fFreed = freed;
                        AndroidUtilities.runOnUIThread(() -> {
                            Context act = getParentActivity();
                            if (!isFinished && act != null) {
                                AuraUiHelper.showSuccessBulletin(this, "Cleared WebView cache & cookies (" + AuraCacheManager.formatBytes(fFreed) + ")");
                                refreshWebViewSize(act);
                            }
                        });
                    });
                });
                o.addText("Clear Cache & Cookies signs out Mini Apps and Cloud Browser.", 12);
                o.setGravity(Gravity.RIGHT).show();
                break;
            }
            case ID_ADD_BOOKMARK:
                promptAddBookmark(ctx);
                break;
            case ID_ADD_ROUTINE:
                promptAddRoutineBot(ctx);
                break;
            case ID_RUN_ROUTINE:
                runNextRoutineBotForActive(ctx);
                break;
            case ID_CLEAR_RECENT:
                AuraWebAppHelper.clearRecentUrls();
                safeUpdateList(true);
                AuraUiHelper.showDeleteBulletin(this, "Cleared recent Mini App history");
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
                safeUpdateList(true);
                AuraUiHelper.showSuccessBulletin(this, "Pinned " + title);
            });
        }
        o.add(R.drawable.msg_copy, "Copy Full WebApp URL", () -> {
            AuraWebAppHelper.copyToClipboard(ctx, "WebApp URL", url);
            AuraUiHelper.showCopyBulletin(this, "Copied WebApp URL");
        });
        String initData = AuraWebAppHelper.extractTgWebAppData(url);
        if (!TextUtils.isEmpty(initData)) {
            o.add(R.drawable.aura_ic_key, "Copy tgWebAppData", () -> {
                AuraWebAppHelper.copyToClipboard(ctx, "tgWebAppData", initData);
                AuraUiHelper.showCopyBulletin(this, "Copied tgWebAppData");
            });
        }
        o.add(R.drawable.aura_ic_ai, "Send to Aura AI", () ->
                AuraAiChatFragment.openWithContext(this, "Inspect this Telegram Mini App launch URL:\n" + url));
        o.add(R.drawable.aura_ic_skill, "Add to Daily Routine", () -> {
            if (AuraWebAppHelper.addRoutineBot(ctx, title, url)) {
                safeUpdateList(true);
                AuraUiHelper.showSuccessBulletin(this, "Added " + title + " to Daily Bot Routine");
            }
        });
        if (isBookmark) {
            o.add(R.drawable.msg_delete, "Remove Bookmark", true, () -> {
                AuraWebAppHelper.removeBookmark(ctx, url);
                safeUpdateList(true);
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
        b.setPositiveButton("Save", null);
        b.setNegativeButton("Cancel", null);
        AlertDialog bmDlg = b.create();
        showDialog(bmDlg);
        View bmPos = bmDlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
        if (bmPos != null) {
            bmPos.setOnClickListener(pv -> {
                String t = titleEt.getText().toString().trim();
                String u = urlEt.getText().toString().trim();
                if (TextUtils.isEmpty(u)) {
                    AuraUiHelper.showErrorBulletin(this, "URL is required");
                    return;
                }
                if (TextUtils.isEmpty(t)) t = "Mini App";
                if (!AuraWebAppHelper.addBookmark(ctx, t, u)) {
                    AuraUiHelper.showErrorBulletin(this, "Enter a valid @bot, t.me/..., http(s)://, or tg:// link");
                    return;
                }
                bmDlg.dismiss();
                safeUpdateList(true);
            });
        }
    }

    private String getActiveAccountRecordId(Context ctx) {
        int slot = org.telegram.messenger.UserConfig.selectedAccount;
        AuraVaultManager.AccountRecord rec = AuraVaultManager.findByUserIdOrSlot(AuraVaultManager.loadAccounts(ctx), 0L, slot);
        if (rec == null) {
            List<AuraVaultManager.AccountRecord> all = AuraVaultManager.loadAccounts(ctx);
            for (AuraVaultManager.AccountRecord r : all) {
                if (r.activeSlot == slot) return r.id;
            }
        }
        return rec != null ? rec.id : "";
    }

    private void runNextRoutineBotForActive(Context ctx) {
        if (routineBots.isEmpty()) {
            AuraUiHelper.showInfoBulletin(this, "Add at least one Routine Bot first");
            return;
        }
        String accId = getActiveAccountRecordId(ctx);
        AuraWebAppHelper.RoutineBot next = null;
        for (AuraWebAppHelper.RoutineBot rb : routineBots) {
            if (TextUtils.isEmpty(accId) || !AuraWebAppHelper.isRoutineBotDoneToday(ctx, accId, rb.url)) {
                next = rb;
                break;
            }
        }
        if (next == null) {
            AuraUiHelper.showSuccessBulletin(this, "All Daily Routine bots are already done today");
            return;
        }
        Context host = LaunchActivity.instance != null ? LaunchActivity.instance : ctx;
        Browser.openUrl(host, next.url);
        if (!TextUtils.isEmpty(accId)) {
            AuraWebAppHelper.setRoutineBotDoneToday(ctx, accId, next.url, true);
            if (AuraWebAppHelper.countRoutineDoneToday(ctx, accId) >= routineBots.size()) {
                AuraVaultManager.setDoneToday(ctx, accId, true);
            }
        }
        safeUpdateList(true);
    }

    private void showRoutineBotActions(Context ctx, View anchor, final int idx) {
        if (idx < 0 || idx >= routineBots.size()) return;
        final AuraWebAppHelper.RoutineBot rb = routineBots.get(idx);
        final String accId = getActiveAccountRecordId(ctx);
        final boolean done = !TextUtils.isEmpty(accId) && AuraWebAppHelper.isRoutineBotDoneToday(ctx, accId, rb.url);
        ItemOptions o = ItemOptions.makeOptions(this, anchor);
        o.add(R.drawable.msg_openin, "Run & Mark Done", () -> {
            if (!TextUtils.isEmpty(accId)) {
                AuraWebAppHelper.setRoutineBotDoneToday(ctx, accId, rb.url, true);
                if (AuraWebAppHelper.countRoutineDoneToday(ctx, accId) >= routineBots.size()) {
                    AuraVaultManager.setDoneToday(ctx, accId, true);
                }
                safeUpdateList(true);
            }
            Context host = LaunchActivity.instance != null ? LaunchActivity.instance : ctx;
            Browser.openUrl(host, rb.url);
        });
        if (!TextUtils.isEmpty(accId)) {
            o.add(R.drawable.aura_ic_skill, done ? "Mark Undone Today" : "Mark Done Today \u2713", () -> {
                AuraWebAppHelper.setRoutineBotDoneToday(ctx, accId, rb.url, !done);
                if (!routineBots.isEmpty()) {
                    AuraVaultManager.setDoneToday(ctx, accId, AuraWebAppHelper.countRoutineDoneToday(ctx, accId) >= routineBots.size());
                }
                safeUpdateList(true);
            });
            o.add(R.drawable.msg_retry, "Reset Today's Routine", () -> {
                AuraWebAppHelper.resetRoutineTodayForAccount(ctx, accId);
                AuraVaultManager.setDoneToday(ctx, accId, false);
                AuraUiHelper.showInfoBulletin(this, "Reset today's routine checks");
                safeUpdateList(true);
            });
        }
        if (idx > 0) {
            o.add(R.drawable.aura_ic_general, "Move Up", () -> {
                List<AuraWebAppHelper.RoutineBot> copy = new ArrayList<>(routineBots);
                AuraWebAppHelper.RoutineBot moved = copy.remove(idx);
                copy.add(idx - 1, moved);
                AuraWebAppHelper.saveRoutineBots(ctx, copy);
                safeUpdateList(true);
            });
        }
        if (idx < routineBots.size() - 1) {
            o.add(R.drawable.aura_ic_general, "Move Down", () -> {
                List<AuraWebAppHelper.RoutineBot> copy = new ArrayList<>(routineBots);
                AuraWebAppHelper.RoutineBot moved = copy.remove(idx);
                copy.add(idx + 1, moved);
                AuraWebAppHelper.saveRoutineBots(ctx, copy);
                safeUpdateList(true);
            });
        }
        o.add(R.drawable.msg_edit, "Edit Routine Bot", () -> {
            EditText tEt = AuraUiHelper.createStyledInput(ctx, "Bot Name", rb.title, false);
            EditText uEt = AuraUiHelper.createStyledInput(ctx, "https://t.me/bot/app", rb.url, false);
            AlertDialog.Builder eb = new AlertDialog.Builder(ctx);
            eb.setTitle("Edit Routine Bot");
            eb.setView(AuraUiHelper.wrapDialogField(ctx, tEt, uEt));
            eb.setPositiveButton("Save", null);
            eb.setNegativeButton("Cancel", null);
            AlertDialog edDlg = eb.create();
            showDialog(edDlg);
            View edPos = edDlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
            if (edPos != null) {
                edPos.setOnClickListener(pv -> {
                    String nt = tEt.getText().toString().trim();
                    String nu = AuraWebAppHelper.normalizeMiniAppUrl(uEt.getText().toString().trim());
                    if (TextUtils.isEmpty(nu)) {
                        AuraUiHelper.showErrorBulletin(this, "Enter a valid @bot, t.me/..., http(s)://, or tg:// link");
                        return;
                    }
                    List<AuraWebAppHelper.RoutineBot> copy = new ArrayList<>(routineBots);
                    int matchIdx = -1;
                    for (int i = 0; i < copy.size(); i++) {
                        if (rb.url != null && rb.url.equals(copy.get(i).url)) { matchIdx = i; break; }
                    }
                    if (matchIdx < 0 && idx >= 0 && idx < copy.size()) matchIdx = idx;
                    if (matchIdx >= 0 && matchIdx < copy.size()) {
                        copy.set(matchIdx, new AuraWebAppHelper.RoutineBot(nt.isEmpty() ? rb.title : nt, nu));
                    } else {
                        copy.add(new AuraWebAppHelper.RoutineBot(nt.isEmpty() ? rb.title : nt, nu));
                    }
                    AuraWebAppHelper.saveRoutineBots(ctx, copy);
                    edDlg.dismiss();
                    safeUpdateList(true);
                });
            }
        });
        o.add(R.drawable.msg_delete, "Remove from Routine", true, () -> {
            AuraWebAppHelper.removeRoutineBot(ctx, rb.url);
            safeUpdateList(true);
        });
        o.setGravity(Gravity.RIGHT).show();
    }

    private void promptAddRoutineBot(Context ctx) {
        EditText titleEt = AuraUiHelper.createStyledInput(ctx, "Bot Name (e.g. Blum / Notcoin)", "", false);
        EditText urlEt = AuraUiHelper.createStyledInput(ctx, "https://t.me/bot/app", "", false);
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Add Daily Routine Bot");
        b.setView(AuraUiHelper.wrapDialogField(ctx, titleEt, urlEt));
        b.setPositiveButton("Add", null);
        b.setNegativeButton("Cancel", null);
        AlertDialog rbDlg = b.create();
        showDialog(rbDlg);
        View rbPos = rbDlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
        if (rbPos != null) {
            rbPos.setOnClickListener(pv -> {
                String t = titleEt.getText().toString().trim();
                String u = urlEt.getText().toString().trim();
                if (TextUtils.isEmpty(u)) {
                    AuraUiHelper.showErrorBulletin(this, "Bot URL is required");
                    return;
                }
                if (TextUtils.isEmpty(t)) t = "Routine Bot";
                if (!AuraWebAppHelper.addRoutineBot(ctx, t, u)) {
                    AuraUiHelper.showErrorBulletin(this, "Enter a valid @bot, t.me/..., http(s)://, or tg:// link");
                    return;
                }
                rbDlg.dismiss();
                safeUpdateList(true);
            });
        }
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        return false;
    }
}
