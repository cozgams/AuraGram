package org.auragram;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.Switch;

import java.util.List;
import java.util.Locale;

/**
 * Per-account isolated cache & automatic cleanup control center.
 */
public class AuraCacheManagerActivity extends BaseFragment {

    private LinearLayout contentContainer;

    @Override
    public View createView(Context context) {
        AuraConfig.load(context);
        AuraVaultManager.syncActiveSlotsFromLive(context);

        actionBar.setBackButtonImage(org.telegram.messenger.R.drawable.ic_ab_back);
        actionBar.setAllowOverlayTitle(true);
        actionBar.setBackgroundColor(Theme.getColor(Theme.key_actionBarDefault));
        actionBar.setTitleColor(Theme.getColor(Theme.key_actionBarDefaultTitle));
        actionBar.setItemsColor(Theme.getColor(Theme.key_actionBarDefaultIcon), false);
        actionBar.setItemsBackgroundColor(Theme.getColor(Theme.key_actionBarDefaultSelector), false);
        actionBar.setTitle("Cache & Auto-Clean");
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                }
            }
        });

        ScrollView scrollView = new ScrollView(context);
        scrollView.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundGray));

        contentContainer = new LinearLayout(context);
        contentContainer.setOrientation(LinearLayout.VERTICAL);
        contentContainer.setPadding(dp(12), dp(12), dp(12), dp(32) + AndroidUtilities.navigationBarHeight);
        scrollView.addView(contentContainer, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        fragmentView = scrollView;
        rebuildUI();
        return fragmentView;
    }

    private void rebuildUI() {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        contentContainer.removeAllViews();

        List<AuraVaultManager.AccountRecord> accounts = AuraVaultManager.loadAccounts(ctx);
        long activeBytes = 0L;
        long sleepingBytes = 0L;
        for (AuraVaultManager.AccountRecord rec : accounts) {
            long b = AuraCacheManager.getAccountCacheBytes(ctx, rec);
            if (rec.activeSlot >= 0) activeBytes += b;
            else sleepingBytes += b;
        }
        long totalBytes = activeBytes + sleepingBytes;

        // 1. Storage Summary Card
        LinearLayout summaryCard = createCard(ctx);
        TextView h1 = createSectionTitle(ctx, "Isolated Storage Overview");
        summaryCard.addView(h1);

        TextView bigMetric = new TextView(ctx);
        bigMetric.setText(AuraCacheManager.formatBytes(totalBytes));
        bigMetric.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 26);
        bigMetric.setTypeface(AndroidUtilities.bold());
        bigMetric.setTextColor(0xFF1E72CE);
        bigMetric.setPadding(0, dp(4), 0, dp(2));
        summaryCard.addView(bigMetric);

        TextView breakdown = new TextView(ctx);
        breakdown.setText(String.format(Locale.US,
                "Active Slots: %s  ·  Sleeping Vault: %s\nLifetime auto-cleaned: %s (every account cache stays 100%% separate)",
                AuraCacheManager.formatBytes(activeBytes),
                AuraCacheManager.formatBytes(sleepingBytes),
                AuraCacheManager.formatBytes(AuraConfig.getTotalCleanedBytes(ctx))));
        breakdown.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        breakdown.setTextColor(0xFF475467);
        breakdown.setPadding(0, 0, 0, dp(12));
        summaryCard.addView(breakdown);

        LinearLayout btnRow = new LinearLayout(ctx);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);

        TextView cleanSleepingBtn = createPillButton(ctx, "Clean Sleeping Accounts", 0xFF2684E8, Color.WHITE);
        cleanSleepingBtn.setOnClickListener(v -> {
            long freed = AuraCacheManager.cleanAllSleepingCaches(ctx);
            Toast.makeText(ctx, "Cleaned " + AuraCacheManager.formatBytes(freed) + " from sleeping accounts", Toast.LENGTH_SHORT).show();
            rebuildUI();
        });
        btnRow.addView(cleanSleepingBtn, new LinearLayout.LayoutParams(0, dp(40), 1f));

        View gap = new View(ctx);
        btnRow.addView(gap, new LinearLayout.LayoutParams(dp(10), 1));

        TextView runAutoBtn = createPillButton(ctx, "Run Auto-Clean Now", 0xFFEFF6FF, 0xFF1E72CE);
        runAutoBtn.setOnClickListener(v -> {
            long freed = AuraCacheManager.runAutoCleanupSync(ctx, true);
            Toast.makeText(ctx, "Auto-Clean freed " + AuraCacheManager.formatBytes(freed), Toast.LENGTH_SHORT).show();
            rebuildUI();
        });
        btnRow.addView(runAutoBtn, new LinearLayout.LayoutParams(0, dp(40), 1f));
        summaryCard.addView(btnRow);

        TextView cleanAllBtn = createPillButton(ctx, "Clean All Temporary Media Cache (Keep All Logins)", Color.WHITE, 0xFFB42318);
        LinearLayout.LayoutParams allLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(38));
        allLp.topMargin = dp(8);
        cleanAllBtn.setOnClickListener(v -> {
            long freed = AuraCacheManager.cleanAllCaches(ctx);
            Toast.makeText(ctx, "Freed " + AuraCacheManager.formatBytes(freed) + " across all accounts", Toast.LENGTH_SHORT).show();
            rebuildUI();
        });
        summaryCard.addView(cleanAllBtn, allLp);
        contentContainer.addView(summaryCard);

        // 2. Automatic Cleanup Rules Card
        LinearLayout rulesCard = createCard(ctx);
        rulesCard.addView(createSectionTitle(ctx, "Automatic Cleanup Rules"));

        rulesCard.addView(createSwitchRow(ctx,
                "Auto-Clean When Switching Accounts",
                "Clear temporary photos and videos of an account when it moves into the sleeping Vault",
                AuraConfig.autoCleanOnSwitch,
                checked -> AuraConfig.setBoolean(AuraConfig.KEY_AUTO_CLEAN_ON_SWITCH, checked)));

        rulesCard.addView(createDivider(ctx));

        rulesCard.addView(createValueRow(ctx,
                "Per-Account Cache Limit",
                AuraConfig.perAccountCacheLimitMb == 0 ? "Unlimited" : AuraConfig.perAccountCacheLimitMb + " MB",
                "Maximum cache allowed per individual account",
                v -> pickIntOption("Per-Account Cache Limit",
                        new String[]{"50 MB (Strict)", "100 MB (Recommended for 4/64)", "250 MB", "500 MB", "Unlimited"},
                        new int[]{50, 100, 250, 500, 0},
                        AuraConfig.KEY_PER_ACCOUNT_CACHE_MB)));

        rulesCard.addView(createDivider(ctx));

        rulesCard.addView(createValueRow(ctx,
                "Global Storage Guard",
                AuraConfig.globalCacheLimitMb == 0 ? "Unlimited" : AuraConfig.globalCacheLimitMb + " MB",
                "When total AuraGram cache exceeds this limit, oldest sleeping accounts clean automatically",
                v -> pickIntOption("Global Storage Guard",
                        new String[]{"250 MB (Ultra Compact)", "500 MB (Recommended for 64 GB)", "1024 MB (1 GB)", "2048 MB (2 GB)", "Unlimited"},
                        new int[]{250, 500, 1024, 2048, 0},
                        AuraConfig.KEY_GLOBAL_CACHE_MB)));

        rulesCard.addView(createDivider(ctx));

        rulesCard.addView(createValueRow(ctx,
                "Auto-Delete Media Older Than",
                AuraConfig.autoCleanMaxAgeDays == 0 ? "Disabled" : AuraConfig.autoCleanMaxAgeDays + " Days",
                "Automatically removes stale media while keeping all logins and messages intact",
                v -> pickIntOption("Auto-Delete Media Older Than",
                        new String[]{"1 Day", "3 Days (Recommended)", "7 Days", "14 Days", "Off"},
                        new int[]{1, 3, 7, 14, 0},
                        AuraConfig.KEY_AUTO_CLEAN_MAX_AGE_DAYS)));

        contentContainer.addView(rulesCard);

        // 3. Per-Account Separate Cache Breakdown Card
        LinearLayout perAccCard = createCard(ctx);
        perAccCard.addView(createSectionTitle(ctx, "Separate Cache by Account (" + accounts.size() + ")"));

        if (accounts.isEmpty()) {
            TextView empty = new TextView(ctx);
            empty.setText("No accounts registered yet.");
            empty.setTextColor(0xFF667085);
            empty.setPadding(0, dp(8), 0, dp(4));
            perAccCard.addView(empty);
        } else {
            for (int i = 0; i < accounts.size(); i++) {
                AuraVaultManager.AccountRecord rec = accounts.get(i);
                if (i > 0) perAccCard.addView(createDivider(ctx));
                long bytes = AuraCacheManager.getAccountCacheBytes(ctx, rec);
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(0, dp(10), 0, dp(10));

                LinearLayout left = new LinearLayout(ctx);
                left.setOrientation(LinearLayout.VERTICAL);

                TextView t = new TextView(ctx);
                t.setText(rec.getEffectiveTitle());
                t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
                t.setTypeface(AndroidUtilities.bold());
                t.setTextColor(0xFF101828);
                t.setSingleLine(true);
                t.setEllipsize(TextUtils.TruncateAt.END);
                left.addView(t);

                TextView s = new TextView(ctx);
                String state = rec.activeSlot >= 0 ? "Active Slot " + (rec.activeSlot + 1) : "Sleeping Vault";
                s.setText(state + " · Isolated Cache: " + AuraCacheManager.formatBytes(bytes));
                s.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
                s.setTextColor(0xFF667085);
                left.addView(s);

                row.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                TextView cleanBtn = new TextView(ctx);
                cleanBtn.setText("Clean");
                cleanBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
                cleanBtn.setTypeface(AndroidUtilities.bold());
                cleanBtn.setTextColor(0xFF1E72CE);
                cleanBtn.setPadding(dp(12), dp(6), dp(12), dp(6));
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(0xFFEFF6FF);
                bg.setCornerRadius(dp(8));
                cleanBtn.setBackground(bg);
                cleanBtn.setOnClickListener(v -> {
                    long freed = AuraCacheManager.cleanAccountCache(ctx, rec);
                    Toast.makeText(ctx, "Cleaned " + AuraCacheManager.formatBytes(freed) + " from " + rec.getEffectiveTitle(), Toast.LENGTH_SHORT).show();
                    rebuildUI();
                });
                row.addView(cleanBtn);
                perAccCard.addView(row);
            }
        }
        contentContainer.addView(perAccCard);
    }

    private void pickIntOption(String title, String[] labels, int[] values, String configKey) {
        if (getParentActivity() == null) return;
        AlertDialog.Builder b = new AlertDialog.Builder(getParentActivity());
        b.setTitle(title);
        b.setItems(labels, (d, which) -> {
            if (which >= 0 && which < values.length) {
                AuraConfig.setInt(configKey, values[which]);
                rebuildUI();
            }
        });
        showDialog(b.create());
    }

    private LinearLayout createCard(Context ctx) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.WHITE);
        bg.setCornerRadius(dp(12));
        bg.setStroke(dp(1), 0xFFE8EEF5);
        card.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        card.setLayoutParams(lp);
        return card;
    }

    private TextView createSectionTitle(Context ctx, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        tv.setTypeface(AndroidUtilities.bold());
        tv.setTextColor(0xFF1E72CE);
        tv.setPadding(0, 0, 0, dp(6));
        return tv;
    }

    private View createSwitchRow(Context ctx, String title, String subtitle, boolean checked, java.util.function.Consumer<Boolean> onToggle) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(10), 0, dp(10));

        LinearLayout left = new LinearLayout(ctx);
        left.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(ctx);
        t.setText(title);
        t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
        t.setTextColor(0xFF101828);
        left.addView(t);

        TextView s = new TextView(ctx);
        s.setText(subtitle);
        s.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        s.setTextColor(0xFF667085);
        left.addView(s);
        row.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Switch sw = new Switch(ctx, getResourceProvider());
        sw.setColors(Theme.key_switchTrack, Theme.key_switchTrackChecked, Theme.key_windowBackgroundWhite, Theme.key_windowBackgroundWhite);
        sw.setChecked(checked, false);
        sw.setOnCheckedChangeListener((buttonView, isChecked) -> onToggle.accept(isChecked));
        LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(dp(44), dp(28));
        swLp.leftMargin = dp(12);
        row.addView(sw, swLp);
        row.setOnClickListener(v -> sw.setChecked(!sw.isChecked(), true));
        return row;
    }

    private View createValueRow(Context ctx, String title, String value, String subtitle, View.OnClickListener click) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(10), 0, dp(10));
        row.setOnClickListener(click);

        LinearLayout left = new LinearLayout(ctx);
        left.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(ctx);
        t.setText(title);
        t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
        t.setTextColor(0xFF101828);
        left.addView(t);

        TextView s = new TextView(ctx);
        s.setText(subtitle);
        s.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        s.setTextColor(0xFF667085);
        left.addView(s);
        row.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView val = new TextView(ctx);
        val.setText(value);
        val.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        val.setTypeface(AndroidUtilities.bold());
        val.setTextColor(0xFF1E72CE);
        val.setPadding(dp(8), 0, 0, 0);
        row.addView(val);
        return row;
    }

    private View createDivider(Context ctx) {
        View d = new View(ctx);
        d.setBackgroundColor(0xFFEDF2F7);
        d.setLayoutParams(LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 1));
        return d;
    }

    private TextView createPillButton(Context ctx, String label, int bgColor, int textColor) {
        TextView btn = new TextView(ctx);
        btn.setText(label);
        btn.setGravity(Gravity.CENTER);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        btn.setTypeface(AndroidUtilities.bold());
        btn.setTextColor(textColor);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(dp(10));
        if (bgColor == Color.WHITE) {
            bg.setStroke(dp(1), 0xFFE2E8F0);
        }
        btn.setBackground(bg);
        return btn;
    }

    private static int dp(float v) {
        return AndroidUtilities.dp(v);
    }
}
