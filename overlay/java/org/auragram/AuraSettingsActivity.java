package org.auragram;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.LayoutHelper;

/**
 * AuraGram Performance, Ad-Free & Free Features Settings Screen.
 * Clean bright light design matching native Telegram UI.
 */
public class AuraSettingsActivity extends BaseFragment {

    private LinearLayout container;

    @Override
    public View createView(Context context) {
        AuraConfig.load(context);

        actionBar.setBackButtonImage(org.telegram.messenger.R.drawable.ic_ab_back);
        actionBar.setAllowOverlayTitle(true);
        actionBar.setBackgroundColor(Theme.getColor(Theme.key_actionBarDefault));
        actionBar.setTitleColor(Theme.getColor(Theme.key_actionBarDefaultTitle));
        actionBar.setItemsColor(Theme.getColor(Theme.key_actionBarDefaultIcon), false);
        actionBar.setItemsBackgroundColor(Theme.getColor(Theme.key_actionBarDefaultSelector), false);
        actionBar.setTitle("AuraGram Settings");
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                }
            }
        });

        ScrollView scroll = new ScrollView(context);
        scroll.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundGray));

        container = new LinearLayout(context);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(dp(12), dp(12), dp(12), dp(32) + AndroidUtilities.navigationBarHeight);
        scroll.addView(container, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        fragmentView = scroll;
        rebuild();
        return fragmentView;
    }

    private void rebuild() {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        container.removeAllViews();

        // 1. Sandbox & Performance (4/64 Tuned)
        LinearLayout perfCard = createCard(ctx);
        perfCard.addView(createHeader(ctx, "Sandbox & Low-RAM Performance"));

        perfCard.addView(createValueRow(ctx,
                "Active Account Slots",
                AuraConfig.maxActiveSlots == 1 ? "1 Slot (Ultra Low RAM)" : "2 Slots (Balanced)",
                "All other 100+ accounts sleep in the Vault using 0 MB RAM",
                v -> {
                    AlertDialog.Builder b = new AlertDialog.Builder(ctx);
                    b.setTitle("Active Account Slots");
                    b.setItems(new String[]{"1 Active Slot (Lowest RAM)", "2 Active Slots (Recommended for 4/64)"}, (d, which) -> {
                        AuraConfig.setInt(AuraConfig.KEY_MAX_ACTIVE_SLOTS, which == 0 ? 1 : 2);
                        rebuild();
                    });
                    showDialog(b.create());
                }));

        perfCard.addView(createDivider(ctx));
        perfCard.addView(createSwitchRow(ctx,
                "Low-RAM Turbo Mode",
                "Caps bitmap RAM cache, reduces heavy blur/animations, and trims memory in background",
                AuraConfig.lowRamMode,
                v -> {
                    AuraConfig.setBoolean(AuraConfig.KEY_LOW_RAM_MODE, v);
                    Toast.makeText(ctx, "Restart AuraGram for full RAM profile change", Toast.LENGTH_SHORT).show();
                }));

        perfCard.addView(createDivider(ctx));
        perfCard.addView(createSwitchRow(ctx,
                "Download Speed Boost",
                "Uses larger parallel chunks and more download connections for faster media",
                AuraConfig.downloadSpeedBoost,
                v -> AuraConfig.setBoolean(AuraConfig.KEY_DOWNLOAD_SPEED_BOOST, v)));

        container.addView(perfCard);

        // 2. Clean Ad-Free & Appearance
        LinearLayout cleanCard = createCard(ctx);
        cleanCard.addView(createHeader(ctx, "Clean Experience & Light Design"));

        cleanCard.addView(createSwitchRow(ctx,
                "Block Sponsored Ads",
                "Removes sponsored ad messages in Telegram channels",
                AuraConfig.blockSponsoredAds,
                v -> AuraConfig.setBoolean(AuraConfig.KEY_BLOCK_SPONSORED_ADS, v)));

        cleanCard.addView(createDivider(ctx));
        cleanCard.addView(createSwitchRow(ctx,
                "Hide Premium Upsell Prompts",
                "Removes Buy Premium, Business, and Gift promotional rows in menus",
                AuraConfig.hidePremiumUpsells,
                v -> AuraConfig.setBoolean(AuraConfig.KEY_HIDE_PREMIUM_UPSELLS, v)));

        cleanCard.addView(createDivider(ctx));
        cleanCard.addView(createSwitchRow(ctx,
                "Always Use Light Theme",
                "Keeps AuraGram in bright light colors and disables automatic dark switching",
                AuraConfig.forceLightTheme,
                v -> {
                    AuraConfig.setBoolean(AuraConfig.KEY_FORCE_LIGHT_THEME, v);
                    if (v) {
                        Theme.selectedAutoNightType = Theme.AUTO_NIGHT_TYPE_NONE;
                        Theme.saveAutoNightThemeConfig();
                    }
                }));

        container.addView(cleanCard);

        // 3. Privacy & Free Extra Features
        LinearLayout privCard = createCard(ctx);
        privCard.addView(createHeader(ctx, "Privacy & Free Features"));

        privCard.addView(createSwitchRow(ctx,
                "Keep Deleted Messages Locally",
                "Preserves locally received messages in your database even if deleted remotely",
                AuraConfig.keepDeletedMessages,
                v -> AuraConfig.setBoolean(AuraConfig.KEY_KEEP_DELETED_MESSAGES, v)));

        privCard.addView(createDivider(ctx));
        privCard.addView(createSwitchRow(ctx,
                "Ghost Read Mode",
                "Read incoming chats without sending read receipts (blue ticks)",
                AuraConfig.ghostReadMode,
                v -> AuraConfig.setBoolean(AuraConfig.KEY_GHOST_READ_MODE, v)));

        privCard.addView(createDivider(ctx));
        privCard.addView(createSwitchRow(ctx,
                "Hide Typing & Recording Status",
                "Prevents sending typing, recording voice, or uploading indicators",
                AuraConfig.hideTypingStatus,
                v -> AuraConfig.setBoolean(AuraConfig.KEY_HIDE_TYPING_STATUS, v)));

        privCard.addView(createDivider(ctx));
        privCard.addView(createSwitchRow(ctx,
                "Anonymous Story Viewing",
                "View stories without sending view receipts",
                AuraConfig.anonymousStories,
                v -> AuraConfig.setBoolean(AuraConfig.KEY_ANONYMOUS_STORIES, v)));

        privCard.addView(createDivider(ctx));
        privCard.addView(createSwitchRow(ctx,
                "Free Translator (Google Fallback)",
                "Translates individual messages and full chats for free on all accounts",
                AuraConfig.freeTranslation,
                v -> AuraConfig.setBoolean(AuraConfig.KEY_FREE_TRANSLATION, v)));

        privCard.addView(createDivider(ctx));
        privCard.addView(createSwitchRow(ctx,
                "Show User / Chat ID & Datacenter (DC)",
                "Displays exact numeric Telegram ID and DC on user, group, and channel profiles",
                AuraConfig.showIdAndDc,
                v -> AuraConfig.setBoolean(AuraConfig.KEY_SHOW_ID_AND_DC, v)));

        privCard.addView(createDivider(ctx));
        privCard.addView(createSwitchRow(ctx,
                "Hide Phone Number on Screen",
                "Masks your phone number in Settings for privacy when using 100+ accounts",
                AuraConfig.hidePhoneNumber,
                v -> AuraConfig.setBoolean(AuraConfig.KEY_HIDE_PHONE_NUMBER, v)));

        privCard.addView(createDivider(ctx));
        privCard.addView(createSwitchRow(ctx,
                "Hide Stories Bar",
                "Hides the top Stories row on the main chat list to save RAM and reduce clutter",
                AuraConfig.hideStoriesBar,
                v -> AuraConfig.setBoolean(AuraConfig.KEY_HIDE_STORIES_BAR, v)));

        privCard.addView(createDivider(ctx));
        privCard.addView(createSwitchRow(ctx,
                "Disable Camera Preview in Attach Menu",
                "Stops camera hardware from waking when tapping Attach (saves RAM & battery)",
                AuraConfig.disableAttachCamera,
                v -> AuraConfig.setBoolean(AuraConfig.KEY_DISABLE_ATTACH_CAMERA, v)));

        privCard.addView(createDivider(ctx));
        privCard.addView(createSwitchRow(ctx,
                "Disable Swipe to Next Channel",
                "Prevents accidentally jumping to the next unread channel at the bottom",
                AuraConfig.disableNextChannelSwipe,
                v -> AuraConfig.setBoolean(AuraConfig.KEY_DISABLE_NEXT_CHANNEL, v)));

        privCard.addView(createDivider(ctx));
        privCard.addView(createSwitchRow(ctx,
                "Exact Timestamps with Seconds",
                "Shows HH:mm:ss seconds precision on chat message times",
                AuraConfig.exactTimestampsSeconds,
                v -> AuraConfig.setBoolean(AuraConfig.KEY_EXACT_TIMESTAMPS, v)));

        privCard.addView(createDivider(ctx));
        privCard.addView(createSwitchRow(ctx,
                "Disable Trending Stickers",
                "Stops downloading trending sticker packs in background to save memory and data",
                AuraConfig.disableTrendingStickers,
                v -> AuraConfig.setBoolean(AuraConfig.KEY_DISABLE_TRENDING_STICKERS, v)));

        privCard.addView(createDivider(ctx));
        privCard.addView(createSwitchRow(ctx,
                "Skip 5-Second Undo Delay",
                "Applies delete and archive actions immediately without waiting 5 seconds",
                AuraConfig.skipUndoDelay,
                v -> AuraConfig.setBoolean(AuraConfig.KEY_SKIP_UNDO_DELAY, v)));

        privCard.addView(createDivider(ctx));
        privCard.addView(createSwitchRow(ctx,
                "Confirm Before Voice/Video Calls",
                "Shows a confirmation dialog to prevent accidental calls",
                AuraConfig.confirmBeforeCalls,
                v -> AuraConfig.setBoolean(AuraConfig.KEY_CONFIRM_BEFORE_CALLS, v)));

        container.addView(privCard);

        // Footer version card
        TextView footer = new TextView(ctx);
        footer.setText("AuraGram Personal Edition · Based on Official Telegram 13.4.6\nOptimized for 100+ accounts on 4 GB RAM / 64 GB storage devices.");
        footer.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        footer.setTextColor(0xFF667085);
        footer.setGravity(Gravity.CENTER);
        footer.setPadding(dp(12), dp(4), dp(12), dp(8));
        container.addView(footer);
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

    private TextView createHeader(Context ctx, String text) {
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

        Switch sw = new Switch(ctx);
        sw.setChecked(checked);
        sw.setOnCheckedChangeListener((buttonView, isChecked) -> onToggle.accept(isChecked));
        row.addView(sw);
        row.setOnClickListener(v -> sw.toggle());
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

    private static int dp(float v) {
        return AndroidUtilities.dp(v);
    }
}
