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
import android.widget.TextView;
import android.widget.Toast;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.Switch;

/**
 * AuraGram Settings — Nekogram-grade clean rounded light cards with native Telegram switches.
 * Includes Multi-Provider Free Translator, Sandbox & 4/64 Low-RAM tuning, Profile ID/DC modes,
 * Ad-Free & Subscribe removal, and Privacy controls.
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
        scroll.setBackgroundColor(0xFFF2F4F7);

        container = new LinearLayout(context);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(dp(12), dp(12), dp(12), dp(36) + AndroidUtilities.navigationBarHeight);
        scroll.addView(container, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        fragmentView = scroll;
        rebuild();
        return fragmentView;
    }

    private void rebuild() {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        container.removeAllViews();

        // 1. Sandbox & Connection Card
        LinearLayout connCard = createCard(ctx);
        connCard.addView(createHeader(ctx, "Sandbox & Connection"));

        connCard.addView(createValueRow(ctx,
                "Active Account Slots",
                AuraConfig.maxActiveSlots == 1 ? "1 Slot" : "2 Slots",
                "Remaining 100+ accounts sleep in Vault using 0 MB RAM",
                v -> {
                    AlertDialog.Builder b = new AlertDialog.Builder(ctx);
                    b.setTitle("Active Account Slots");
                    b.setItems(new String[]{"1 Active Slot (Lowest RAM)", "2 Active Slots (Recommended for 4/64)"}, (d, which) -> {
                        AuraConfig.setInt(AuraConfig.KEY_MAX_ACTIVE_SLOTS, which == 0 ? 1 : 2);
                        rebuild();
                    });
                    showDialog(b.create());
                }));

        connCard.addView(createDivider(ctx));
        connCard.addView(createSwitchRow(ctx,
                "Prefer connecting through IPv6",
                null,
                AuraConfig.preferIpv6,
                v -> AuraConfig.setBoolean(AuraConfig.KEY_PREFER_IPV6, v)));

        connCard.addView(createDivider(ctx));
        connCard.addView(createSwitchRow(ctx,
                "Low-RAM 4/64 Turbo Mode",
                "Tightens bitmap cache, skips background prewarming, and clears memory when minimized",
                AuraConfig.lowRamMode,
                v -> {
                    AuraConfig.setBoolean(AuraConfig.KEY_LOW_RAM_MODE, v);
                    Toast.makeText(ctx, "Restart AuraGram for full RAM profile update", Toast.LENGTH_SHORT).show();
                }));

        connCard.addView(createDivider(ctx));
        connCard.addView(createSwitchRow(ctx,
                "Download Speed Boost",
                "Uses larger parallel chunks and 8 connections for faster media downloads",
                AuraConfig.downloadSpeedBoost,
                v -> AuraConfig.setBoolean(AuraConfig.KEY_DOWNLOAD_SPEED_BOOST, v)));

        container.addView(connCard);

        // 2. Nekogram-style Multi-Provider Free Translator Card
        LinearLayout trCard = createCard(ctx);
        trCard.addView(createHeader(ctx, "Translator"));

        trCard.addView(createValueRow(ctx,
                "Type",
                AuraConfig.translatorType == 0 ? "In message" : "Popup",
                null,
                v -> {
                    AlertDialog.Builder b = new AlertDialog.Builder(ctx);
                    b.setTitle("Translator Type");
                    b.setItems(new String[]{"In message", "Popup"}, (d, which) -> {
                        AuraConfig.setInt(AuraConfig.KEY_TRANSLATOR_TYPE, which);
                        rebuild();
                    });
                    showDialog(b.create());
                }));

        trCard.addView(createDivider(ctx));
        trCard.addView(createSwitchRow(ctx,
                "With original text",
                null,
                AuraConfig.translatorWithOriginal,
                v -> AuraConfig.setBoolean(AuraConfig.KEY_TRANSLATOR_WITH_ORIGINAL, v)));

        trCard.addView(createDivider(ctx));
        trCard.addView(createValueRow(ctx,
                "Provider",
                AuraTranslator.getProviderName(AuraConfig.translatorProvider),
                null,
                v -> {
                    AlertDialog.Builder b = new AlertDialog.Builder(ctx);
                    b.setTitle("Translation Provider");
                    b.setItems(AuraTranslator.PROVIDER_NAMES, (d, which) -> {
                        AuraConfig.setInt(AuraConfig.KEY_TRANSLATOR_PROVIDER, which);
                        rebuild();
                    });
                    showDialog(b.create());
                }));

        trCard.addView(createDivider(ctx));
        trCard.addView(createValueRow(ctx,
                "Target language",
                AuraTranslator.getLanguageDisplayName(AuraConfig.translatorTargetLang),
                null,
                v -> {
                    AlertDialog.Builder b = new AlertDialog.Builder(ctx);
                    b.setTitle("Target language");
                    b.setItems(AuraTranslator.LANG_NAMES, (d, which) -> {
                        AuraConfig.setString(AuraConfig.KEY_TRANSLATOR_TARGET_LANG, AuraTranslator.LANG_CODES[which]);
                        rebuild();
                    });
                    showDialog(b.create());
                }));

        trCard.addView(createDivider(ctx));
        trCard.addView(createValueRow(ctx,
                "Do Not Translate",
                AuraTranslator.getLanguageDisplayName(AuraConfig.translatorDoNotTranslate),
                null,
                v -> {
                    AlertDialog.Builder b = new AlertDialog.Builder(ctx);
                    b.setTitle("Do Not Translate");
                    b.setItems(AuraTranslator.LANG_NAMES, (d, which) -> {
                        AuraConfig.setString(AuraConfig.KEY_TRANSLATOR_DO_NOT_TRANSLATE, AuraTranslator.LANG_CODES[which]);
                        rebuild();
                    });
                    showDialog(b.create());
                }));

        trCard.addView(createDivider(ctx));
        trCard.addView(createSwitchRow(ctx,
                "Auto translate",
                "Automatically translate messages that are in another language for free.",
                AuraConfig.translatorAutoTranslate,
                v -> AuraConfig.setBoolean(AuraConfig.KEY_TRANSLATOR_AUTO, v)));

        container.addView(trCard);
        container.addView(createFooterNote(ctx, "The Translate button works for free across all 100+ accounts using your selected provider with automatic Google Translate fallback."));

        // 3. Notifications & Profile Card (exact Nekogram style)
        LinearLayout notifCard = createCard(ctx);
        notifCard.addView(createHeader(ctx, "Notifications & Profile"));

        notifCard.addView(createSwitchRow(ctx,
                "Silence Non-Contacts",
                "Notifications from people not in your contacts appear without sound",
                AuraConfig.silenceNonContacts,
                v -> AuraConfig.setBoolean(AuraConfig.KEY_SILENCE_NON_CONTACTS, v)));

        notifCard.addView(createDivider(ctx));
        notifCard.addView(createValueRow(ctx,
                "Name order",
                AuraConfig.nameOrder == 2 ? "Last First" : "First Last",
                null,
                v -> {
                    AlertDialog.Builder b = new AlertDialog.Builder(ctx);
                    b.setTitle("Name order");
                    b.setItems(new String[]{"First Last", "Last First"}, (d, which) -> {
                        AuraConfig.setInt(AuraConfig.KEY_NAME_ORDER, which == 1 ? 2 : 1);
                        LocaleController.nameDisplayOrder = AuraConfig.nameOrder;
                        rebuild();
                    });
                    showDialog(b.create());
                }));

        notifCard.addView(createDivider(ctx));
        String idModeLabel = AuraConfig.chatIdDisplayMode == 0 ? "Off" : (AuraConfig.chatIdDisplayMode == 2 ? "Bot API (-100)" : "Telegram API");
        notifCard.addView(createValueRow(ctx,
                "Chat ID & DC in profile",
                idModeLabel,
                null,
                v -> {
                    AlertDialog.Builder b = new AlertDialog.Builder(ctx);
                    b.setTitle("Chat ID in profile");
                    b.setItems(new String[]{"Off", "Telegram API", "Bot API (-100 prefix)"}, (d, which) -> {
                        AuraConfig.setInt(AuraConfig.KEY_CHAT_ID_MODE, which);
                        rebuild();
                    });
                    showDialog(b.create());
                }));

        notifCard.addView(createDivider(ctx));
        notifCard.addView(createSwitchRow(ctx,
                "Hide Phone Number on Screen",
                "Masks phone numbers in Settings when managing 100+ accounts",
                AuraConfig.hidePhoneNumber,
                v -> AuraConfig.setBoolean(AuraConfig.KEY_HIDE_PHONE_NUMBER, v)));

        container.addView(notifCard);
        container.addView(createFooterNote(ctx, "Telegram API uses IDs as-is, while Bot API adds minus for groups and -100 for channels and supergroups."));

        // 4. General & Clean Ad-Free Card
        LinearLayout genCard = createCard(ctx);
        genCard.addView(createHeader(ctx, "General & Clean Experience"));

        genCard.addView(createSwitchRow(ctx,
                "Disable instant camera",
                "Stops camera preview in Attach menu (saves RAM & battery)",
                AuraConfig.disableAttachCamera,
                v -> AuraConfig.setBoolean(AuraConfig.KEY_DISABLE_ATTACH_CAMERA, v)));

        genCard.addView(createDivider(ctx));
        genCard.addView(createSwitchRow(ctx,
                "Ask before calling",
                "Shows a confirmation dialog before voice or video calls",
                AuraConfig.confirmBeforeCalls,
                v -> AuraConfig.setBoolean(AuraConfig.KEY_CONFIRM_BEFORE_CALLS, v)));

        genCard.addView(createDivider(ctx));
        genCard.addView(createSwitchRow(ctx,
                "Hide Stories Bar",
                "Removes the top Stories row on the main chat screen",
                AuraConfig.hideStoriesBar,
                v -> AuraConfig.setBoolean(AuraConfig.KEY_HIDE_STORIES_BAR, v)));

        genCard.addView(createDivider(ctx));
        genCard.addView(createSwitchRow(ctx,
                "Block Sponsored Ads",
                "Removes sponsored ad messages in Telegram channels",
                AuraConfig.blockSponsoredAds,
                v -> AuraConfig.setBoolean(AuraConfig.KEY_BLOCK_SPONSORED_ADS, v)));

        genCard.addView(createDivider(ctx));
        genCard.addView(createSwitchRow(ctx,
                "Remove All Subscribe & Premium Upsells",
                "Hides Telegram Premium, Stars, Business, and Gift promotions app-wide",
                AuraConfig.hidePremiumUpsells,
                v -> AuraConfig.setBoolean(AuraConfig.KEY_HIDE_PREMIUM_UPSELLS, v)));

        genCard.addView(createDivider(ctx));
        genCard.addView(createSwitchRow(ctx,
                "Always Use Light Theme",
                "Keeps AuraGram bright and crisp with dark auto-switch disabled",
                AuraConfig.forceLightTheme,
                v -> {
                    AuraConfig.setBoolean(AuraConfig.KEY_FORCE_LIGHT_THEME, v);
                    if (v) {
                        Theme.selectedAutoNightType = Theme.AUTO_NIGHT_TYPE_NONE;
                        Theme.saveAutoNightThemeConfig();
                    }
                }));

        genCard.addView(createDivider(ctx));
        genCard.addView(createSwitchRow(ctx,
                "Disable Swipe to Next Channel",
                "Prevents accidentally jumping to the next unread channel",
                AuraConfig.disableNextChannelSwipe,
                v -> AuraConfig.setBoolean(AuraConfig.KEY_DISABLE_NEXT_CHANNEL, v)));

        genCard.addView(createDivider(ctx));
        genCard.addView(createSwitchRow(ctx,
                "Disable Trending Stickers",
                "Stops background trending sticker loading to save RAM and data",
                AuraConfig.disableTrendingStickers,
                v -> AuraConfig.setBoolean(AuraConfig.KEY_DISABLE_TRENDING_STICKERS, v)));

        genCard.addView(createDivider(ctx));
        genCard.addView(createSwitchRow(ctx,
                "Exact Timestamps with Seconds",
                "Shows HH:mm:ss precision on chat messages",
                AuraConfig.exactTimestampsSeconds,
                v -> AuraConfig.setBoolean(AuraConfig.KEY_EXACT_TIMESTAMPS, v)));

        genCard.addView(createDivider(ctx));
        genCard.addView(createSwitchRow(ctx,
                "Skip 5-Second Undo Delay",
                "Applies delete and archive actions immediately",
                AuraConfig.skipUndoDelay,
                v -> AuraConfig.setBoolean(AuraConfig.KEY_SKIP_UNDO_DELAY, v)));

        container.addView(genCard);

        // 5. Privacy & Local Archive Card
        LinearLayout privCard = createCard(ctx);
        privCard.addView(createHeader(ctx, "Privacy & Anti-Delete"));

        privCard.addView(createSwitchRow(ctx,
                "Keep Deleted Messages Locally",
                "Preserves locally received messages in your database if deleted remotely",
                AuraConfig.keepDeletedMessages,
                v -> AuraConfig.setBoolean(AuraConfig.KEY_KEEP_DELETED_MESSAGES, v)));

        privCard.addView(createDivider(ctx));
        privCard.addView(createSwitchRow(ctx,
                "Ghost Read Mode",
                "Read chats without sending read receipts",
                AuraConfig.ghostReadMode,
                v -> AuraConfig.setBoolean(AuraConfig.KEY_GHOST_READ_MODE, v)));

        privCard.addView(createDivider(ctx));
        privCard.addView(createSwitchRow(ctx,
                "Hide Typing & Recording Status",
                "Does not send typing or recording indicators",
                AuraConfig.hideTypingStatus,
                v -> AuraConfig.setBoolean(AuraConfig.KEY_HIDE_TYPING_STATUS, v)));

        privCard.addView(createDivider(ctx));
        privCard.addView(createSwitchRow(ctx,
                "Anonymous Story Viewing",
                "View stories without sending view receipts",
                AuraConfig.anonymousStories,
                v -> AuraConfig.setBoolean(AuraConfig.KEY_ANONYMOUS_STORIES, v)));

        container.addView(privCard);

        TextView footer = new TextView(ctx);
        footer.setText("AuraGram v13.4.6 · Based on Official Telegram\nTuned for 100+ accounts on 4 GB RAM / 64 GB storage");
        footer.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        footer.setTextColor(0xFF7B8794);
        footer.setGravity(Gravity.CENTER);
        footer.setPadding(dp(12), dp(6), dp(12), dp(8));
        container.addView(footer);
    }

    private LinearLayout createCard(Context ctx) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(12), dp(16), dp(6));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.WHITE);
        bg.setCornerRadius(dp(16));
        bg.setStroke(dp(1), 0xFFEAEFF5);
        card.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        card.setLayoutParams(lp);
        return card;
    }

    private TextView createHeader(Context ctx, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        tv.setTypeface(AndroidUtilities.bold());
        tv.setTextColor(0xFF2481CC);
        tv.setPadding(0, dp(2), 0, dp(6));
        return tv;
    }

    private TextView createFooterNote(Context ctx, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        tv.setTextColor(0xFF7A8699);
        tv.setPadding(dp(14), 0, dp(14), dp(12));
        return tv;
    }

    private View createSwitchRow(Context ctx, String title, String subtitle, boolean checked, java.util.function.Consumer<Boolean> onToggle) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(11), 0, dp(11));

        LinearLayout left = new LinearLayout(ctx);
        left.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(ctx);
        t.setText(title);
        t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        t.setTextColor(0xFF1A1F26);
        left.addView(t);

        if (subtitle != null && !subtitle.isEmpty()) {
            TextView s = new TextView(ctx);
            s.setText(subtitle);
            s.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
            s.setTextColor(0xFF7A8699);
            s.setPadding(0, dp(2), 0, 0);
            left.addView(s);
        }
        row.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Switch sw = new Switch(ctx, getResourceProvider());
        sw.setColors(Theme.key_switchTrack, Theme.key_switchTrackChecked, Theme.key_windowBackgroundWhite, Theme.key_windowBackgroundWhite);
        sw.setChecked(checked, false);
        sw.setOnCheckedChangeListener((view, isChecked) -> onToggle.accept(isChecked));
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
        row.setPadding(0, dp(11), 0, dp(11));
        row.setOnClickListener(click);

        LinearLayout left = new LinearLayout(ctx);
        left.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(ctx);
        t.setText(title);
        t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        t.setTextColor(0xFF1A1F26);
        left.addView(t);

        if (subtitle != null && !subtitle.isEmpty()) {
            TextView s = new TextView(ctx);
            s.setText(subtitle);
            s.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
            s.setTextColor(0xFF7A8699);
            s.setPadding(0, dp(2), 0, 0);
            left.addView(s);
        }
        row.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView val = new TextView(ctx);
        val.setText(value);
        val.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
        val.setTextColor(0xFF2481CC);
        val.setPadding(dp(10), 0, 0, 0);
        row.addView(val);
        return row;
    }

    private View createDivider(Context ctx) {
        View d = new View(ctx);
        d.setBackgroundColor(0xFFF0F2F5);
        d.setLayoutParams(LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 1));
        return d;
    }

    private static int dp(float v) {
        return AndroidUtilities.dp(v);
    }
}
