package org.auragram;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.widget.Toast;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.ui.Components.IconBackgroundColors;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Per-account isolated cache & automatic cleanup center on native Telegram 13.4.6 UniversalFragment.
 */
public class AuraCacheManagerActivity extends AuraBaseFragment {

    private static final int ID_CLEAN_SLEEPING = 1;
    private static final int ID_RUN_AUTO = 2;
    private static final int ID_CLEAN_ALL = 3;
    private static final int ID_AUTO_ON_SWITCH = 4;
    private static final int ID_PER_CAP = 5;
    private static final int ID_GLOBAL_CAP = 6;
    private static final int ID_MAX_AGE = 7;
    private static final int ID_TRIM_DB = 8;
    private static final int ID_AUTO_WEBVIEW = 9;
    private static final int ID_ACCOUNT_BASE = 1000;

    private static final ExecutorService SIZE_EXEC = Executors.newSingleThreadExecutor();
    private final ConcurrentHashMap<String, Long> cacheSizeMap = new ConcurrentHashMap<>();
    private volatile long webViewBytes = 0L;
    private volatile long sleepingDbBytes = 0L;
    private volatile boolean cleaning = false;
    private List<AuraVaultManager.AccountRecord> cachedAccounts = new ArrayList<>();

    @Override
    public View createView(Context context) {
        View v = super.createView(context);
        refreshSizesAsync(context);
        return v;
    }

    private void refreshSizesAsync(Context ctx) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext();
        SIZE_EXEC.execute(() -> {
            AuraVaultManager.syncActiveSlotsFromLive(app);
            List<AuraVaultManager.AccountRecord> list = AuraVaultManager.loadAccounts(app);
            for (AuraVaultManager.AccountRecord r : list) {
                cacheSizeMap.put(r.id, AuraCacheManager.getAccountCacheBytes(app, r));
            }
            webViewBytes = AuraCacheManager.getWebViewCacheBytes(app);
            sleepingDbBytes = AuraCacheManager.getSleepingDbBytes(app);
            AndroidUtilities.runOnUIThread(() -> {
                if (!isFinished && listView != null && listView.adapter != null && getParentActivity() != null) {
                    listView.adapter.update(false);
                }
            });
        });
    }

    @Override
    protected CharSequence getTitle() {
        return "Cache & Auto-Clean";
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        cachedAccounts = AuraVaultManager.loadAccounts(ctx);

        long activeBytes = 0L;
        long sleepingBytes = 0L;
        for (AuraVaultManager.AccountRecord rec : cachedAccounts) {
            Long b = cacheSizeMap.get(rec.id);
            long sz = b != null ? b : 0L;
            if (rec.activeSlot >= 0) activeBytes += sz;
            else sleepingBytes += sz;
        }
        long totalBytes = activeBytes + sleepingBytes;

        items.add(UItem.asCustomShadow(AuraUiHelper.createStatusHeroCard(
                ctx,
                R.drawable.msg_clear,
                0xFF42A5F5,
                0xFF1569CF,
                "Storage & Firewall",
                AuraCacheManager.formatBytes(totalBytes + webViewBytes),
                AuraUiHelper.softBlueBg(),
                AuraUiHelper.softBlueText(),
                "Device Free: " + AuraCacheManager.formatDeviceFreeStorage(ctx) + " · AI Protected"
        )));

        items.add(UItem.asHeader("Isolated Storage"));
        items.add(AuraUiHelper.colorRow(9001, IconBackgroundColors.BLUE, R.drawable.aura_ic_general, "Total Cache Used", AuraCacheManager.formatBytes(totalBytes + webViewBytes)));
        items.add(AuraUiHelper.colorRow(9002, IconBackgroundColors.CYAN, R.drawable.aura_ic_vault, "Active / Sleeping", AuraCacheManager.formatBytes(activeBytes) + " / " + AuraCacheManager.formatBytes(sleepingBytes)));
        items.add(AuraUiHelper.colorRow(9003, IconBackgroundColors.PURPLE, R.drawable.aura_ic_compress, "WebView / DBs", AuraCacheManager.formatBytes(webViewBytes) + " / " + AuraCacheManager.formatBytes(sleepingDbBytes)));
        items.add(AuraUiHelper.colorRow(ID_CLEAN_SLEEPING, IconBackgroundColors.BLUE_ALT, R.drawable.msg_clear, "Clean Sleeping Accounts").accent());
        items.add(AuraUiHelper.colorRow(ID_RUN_AUTO, IconBackgroundColors.ORANGE, R.drawable.msg_reset, "Run Auto-Clean Now"));
        items.add(AuraUiHelper.colorRow(ID_CLEAN_ALL, IconBackgroundColors.RED, R.drawable.msg_delete, "Clean All Temporary Media").red());
        items.add(UItem.asShadow("Auto-Clean Firewall: Never deletes Aura AI projects, chats, skills, memory, API keys, or account login sessions. Lifetime cleaned: " + AuraCacheManager.formatBytes(AuraConfig.getTotalCleanedBytes(ctx)) + "."));

        items.add(UItem.asHeader("Automatic Cleanup"));
        items.add(UItem.asButtonCheck(ID_AUTO_ON_SWITCH, "Auto-Clean on Switch", "Clean heavy media, keep avatars.").setChecked(AuraConfig.autoCleanOnSwitch));
        items.add(UItem.asButtonCheck(ID_TRIM_DB, "Trim Bloated Sleeping DBs", "Trim sleeping DBs over 25 MB.").setChecked(AuraConfig.trimSleepingDb));
        items.add(UItem.asButtonCheck(ID_AUTO_WEBVIEW, "Clean Mini App WebView", "Clear HTTP & GPU cache.").setChecked(AuraConfig.autoCleanWebView));
        items.add(AuraUiHelper.colorRow(ID_PER_CAP, IconBackgroundColors.BLUE_DEEP, R.drawable.aura_ic_density, "Per-Account Cache Limit", AuraConfig.perAccountCacheLimitMb == 0 ? "Unlimited" : AuraConfig.perAccountCacheLimitMb + " MB"));
        items.add(AuraUiHelper.colorRow(ID_GLOBAL_CAP, IconBackgroundColors.GREEN, R.drawable.aura_ic_shield, "Global Storage Guard", AuraConfig.globalCacheLimitMb == 0 ? "Unlimited" : AuraConfig.globalCacheLimitMb + " MB"));
        items.add(AuraUiHelper.colorRow(ID_MAX_AGE, IconBackgroundColors.ORANGE_DEEP, R.drawable.aura_ic_timer, "Auto-Delete Older Than", AuraConfig.autoCleanMaxAgeDays == 0 ? "Off" : AuraConfig.autoCleanMaxAgeDays + " Days"));
        items.add(UItem.asShadow("When total storage exceeds the Global Guard, oldest sleeping accounts are trimmed automatically."));

        if (!cachedAccounts.isEmpty()) {
            items.add(UItem.asHeader("Cache by Account (" + cachedAccounts.size() + ")"));
            for (int i = 0; i < cachedAccounts.size(); i++) {
                AuraVaultManager.AccountRecord rec = cachedAccounts.get(i);
                Long b = cacheSizeMap.get(rec.id);
                String tag = rec.activeSlot >= 0 ? "Active" : "Sleeping";
                items.add(AuraUiHelper.colorRow(ID_ACCOUNT_BASE + i, rec.activeSlot >= 0 ? IconBackgroundColors.GREEN : IconBackgroundColors.GRAY, R.drawable.aura_ic_vault, rec.getEffectiveTitle(), tag + " · " + (b != null ? AuraCacheManager.formatBytes(b) : "...")));
            }
            items.add(UItem.asShadow("Tap any account above to clean its isolated cache individually."));
        }
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        if (item.id >= ID_ACCOUNT_BASE && item.id < ID_ACCOUNT_BASE + cachedAccounts.size()) {
            AuraVaultManager.AccountRecord rec = cachedAccounts.get(item.id - ID_ACCOUNT_BASE);
            ItemOptions o = ItemOptions.makeOptions(this, view);
            o.add(R.drawable.msg_clear, "Clean " + rec.getEffectiveTitle() + " Cache", () -> {
                if (cleaning) return;
                cleaning = true;
                final Context app = ctx.getApplicationContext();
                AuraUiHelper.showInfoBulletin(this, "Cleaning cache...");
                SIZE_EXEC.execute(() -> {
                    try {
                        long freed = AuraCacheManager.cleanAccountCache(app, rec);
                        long remaining = AuraCacheManager.getAccountCacheBytes(app, rec);
                        cacheSizeMap.put(rec.id, remaining);
                        AndroidUtilities.runOnUIThread(() -> {
                            Context act = getParentActivity();
                            if (isFinished || act == null) return;
                            AuraUiHelper.showSuccessBulletin(this, "Cleaned " + AuraCacheManager.formatBytes(freed));
                            if (listView != null && listView.adapter != null) listView.adapter.update(true);
                        });
                    } finally {
                        cleaning = false;
                    }
                });
            });
            o.setGravity(Gravity.RIGHT).show();
            return;
        }
        switch (item.id) {
            case 9003: {
                ItemOptions o = ItemOptions.makeOptions(this, view);
                o.add(R.drawable.msg_clear, "Clean WebView Cache", () -> {
                    if (cleaning) return;
                    cleaning = true;
                    final Context app = ctx.getApplicationContext();
                    SIZE_EXEC.execute(() -> {
                        try {
                            long freed = AuraCacheManager.cleanWebViewCacheDirs(app);
                            if (freed > 0) AuraConfig.recordCleanup(app, freed);
                            AndroidUtilities.runOnUIThread(() -> {
                                Context act = getParentActivity();
                                if (!isFinished && act != null) {
                                    Toast.makeText(act, "Cleaned WebView: " + AuraCacheManager.formatBytes(freed), Toast.LENGTH_SHORT).show();
                                    refreshSizesAsync(act);
                                }
                            });
                        } finally {
                            cleaning = false;
                        }
                    });
                });
                o.add(R.drawable.aura_ic_compress, "Trim Sleeping Chat DBs", () -> {
                    if (cleaning) return;
                    cleaning = true;
                    final Context app = ctx.getApplicationContext();
                    SIZE_EXEC.execute(() -> {
                        try {
                            long freed = AuraCacheManager.trimSleepingChatDatabases(app, true);
                            if (freed > 0) AuraConfig.recordCleanup(app, freed);
                            AndroidUtilities.runOnUIThread(() -> {
                                Context act = getParentActivity();
                                if (!isFinished && act != null) {
                                    Toast.makeText(act, "Trimmed DBs: " + AuraCacheManager.formatBytes(freed), Toast.LENGTH_SHORT).show();
                                    refreshSizesAsync(act);
                                }
                            });
                        } finally {
                            cleaning = false;
                        }
                    });
                });
                o.setGravity(Gravity.RIGHT).show();
                break;
            }
            case ID_CLEAN_SLEEPING: {
                if (cleaning) return;
                cleaning = true;
                final Context app = ctx.getApplicationContext();
                AuraUiHelper.showInfoBulletin(this, "Cleaning sleeping accounts...");
                SIZE_EXEC.execute(() -> {
                    try {
                        long freed = AuraCacheManager.cleanAllSleepingCaches(app);
                        AndroidUtilities.runOnUIThread(() -> {
                            Context act = getParentActivity();
                            if (isFinished || act == null) return;
                            AuraUiHelper.showSuccessBulletin(this, "Cleaned " + AuraCacheManager.formatBytes(freed) + " from sleeping accounts");
                            refreshSizesAsync(act);
                        });
                    } finally {
                        cleaning = false;
                    }
                });
                break;
            }
            case ID_RUN_AUTO: {
                if (cleaning) return;
                cleaning = true;
                final Context app = ctx.getApplicationContext();
                AuraUiHelper.showInfoBulletin(this, "Running Auto-Clean...");
                SIZE_EXEC.execute(() -> {
                    try {
                        long freed = AuraCacheManager.runAutoCleanupSync(app, true);
                        AndroidUtilities.runOnUIThread(() -> {
                            Context act = getParentActivity();
                            if (isFinished || act == null) return;
                            AuraUiHelper.showSuccessBulletin(this, "Auto-Clean freed " + AuraCacheManager.formatBytes(freed));
                            refreshSizesAsync(act);
                        });
                    } finally {
                        cleaning = false;
                    }
                });
                break;
            }
            case ID_CLEAN_ALL: {
                if (cleaning) return;
                org.telegram.ui.ActionBar.AlertDialog.Builder b = new org.telegram.ui.ActionBar.AlertDialog.Builder(ctx);
                b.setTitle("Clean All Temporary Media?");
                b.setMessage("Clears cached photos, videos, and files across all accounts. Your logins and AI workspace are always protected.");
                b.setPositiveButton("Clean Now", (d, w) -> {
                    if (cleaning) return;
                    cleaning = true;
                    final Context app = ctx.getApplicationContext();
                    AuraUiHelper.showInfoBulletin(this, "Cleaning temporary media...");
                    SIZE_EXEC.execute(() -> {
                        try {
                            long freed = AuraCacheManager.cleanAllCaches(app);
                            AndroidUtilities.runOnUIThread(() -> {
                                Context act = getParentActivity();
                                if (isFinished || act == null) return;
                                AuraUiHelper.showSuccessBulletin(this, "Cleaned " + AuraCacheManager.formatBytes(freed) + " across all accounts");
                                refreshSizesAsync(act);
                            });
                        } finally {
                            cleaning = false;
                        }
                    });
                });
                b.setNegativeButton("Cancel", null);
                b.makeRed(org.telegram.ui.ActionBar.AlertDialog.BUTTON_POSITIVE);
                showDialog(b.create());
                break;
            }
            case ID_AUTO_ON_SWITCH:
                AuraConfig.setBoolean(AuraConfig.KEY_AUTO_CLEAN_ON_SWITCH, !AuraConfig.autoCleanOnSwitch);
                listView.adapter.update(true);
                break;
            case ID_TRIM_DB:
                AuraConfig.setBoolean(AuraConfig.KEY_TRIM_SLEEPING_DB, !AuraConfig.trimSleepingDb);
                listView.adapter.update(true);
                break;
            case ID_AUTO_WEBVIEW:
                AuraConfig.setBoolean(AuraConfig.KEY_AUTO_CLEAN_WEBVIEW, !AuraConfig.autoCleanWebView);
                listView.adapter.update(true);
                break;
            case ID_PER_CAP:
                showIntOptions(view, new String[]{"50 MB", "100 MB", "250 MB", "500 MB", "Unlimited"}, new int[]{50, 100, 250, 500, 0}, AuraConfig.perAccountCacheLimitMb, AuraConfig.KEY_PER_ACCOUNT_CACHE_MB);
                break;
            case ID_GLOBAL_CAP:
                showIntOptions(view, new String[]{"250 MB", "500 MB", "1024 MB", "2048 MB", "Unlimited"}, new int[]{250, 500, 1024, 2048, 0}, AuraConfig.globalCacheLimitMb, AuraConfig.KEY_GLOBAL_CACHE_MB);
                break;
            case ID_MAX_AGE:
                showIntOptions(view, new String[]{"1 Day", "3 Days", "7 Days", "14 Days", "Off"}, new int[]{1, 3, 7, 14, 0}, AuraConfig.autoCleanMaxAgeDays, AuraConfig.KEY_AUTO_CLEAN_MAX_AGE_DAYS);
                break;
        }
    }

    private void showIntOptions(View anchor, String[] labels, int[] values, int currentVal, String key) {
        ItemOptions o = ItemOptions.makeOptions(this, anchor);
        for (int i = 0; i < labels.length; i++) {
            final int v = values[i];
            o.addChecked(currentVal == v, labels[i], () -> {
                AuraConfig.setInt(key, v);
                listView.adapter.update(true);
            });
        }
        o.setGravity(Gravity.RIGHT).show();
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        return false;
    }
}
