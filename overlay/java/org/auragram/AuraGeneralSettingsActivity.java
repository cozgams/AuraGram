package org.auragram;

import android.content.Context;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;

import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.Components.IconBackgroundColors;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;

import java.util.ArrayList;

/**
 * General & Translator Settings — built on Telegram 13.4.6 UniversalFragment with floating glass header,
 * native rounded section cards, smooth native switches, and floating ItemOptions dropdown menus.
 */
public class AuraGeneralSettingsActivity extends AuraBaseFragment {

    private static final int ID_IPV6 = 1;
    private static final int ID_TR_TYPE = 2;
    private static final int ID_TR_ORIGINAL = 3;
    private static final int ID_TR_PROVIDER = 4;
    private static final int ID_TR_TARGET = 5;
    private static final int ID_TR_DNT = 6;
    private static final int ID_TR_AUTO = 7;
    private static final int ID_SILENCE_NON_CONTACTS = 8;
    private static final int ID_NAME_ORDER = 9;
    private static final int ID_CHAT_ID_MODE = 10;
    private static final int ID_HIDE_PHONE = 11;
    private static final int ID_DISABLE_CAMERA = 12;
    private static final int ID_ASK_CALL = 13;
    private static final int ID_HIDE_STORIES = 14;
    private static final int ID_DISABLE_NEXT_CHANNEL = 15;
    private static final int ID_EXACT_SECONDS = 16;
    private static final int ID_SKIP_UNDO = 17;
    private static final int ID_OPEN_ARCHIVE_PULLDOWN = 18;
    private static final int ID_DOUBLE_TAP = 19;
    private static final int ID_FORWARD_NO_QUOTE = 20;
    private static final int ID_HIDE_JOIN_LEAVE = 21;
    private static final int ID_HIDE_BLOCKED = 22;
    private static final int ID_SHOW_AI_TAB = 23;
    private static final int ID_SKIP_MINIAPP_CLOSE = 24;
    private static final int ID_MINIAPP_PLATFORM = 25;
    private static final int ID_MARK_ALL_READ = 26;
    private static final int ID_MINIAPP_KEEP_ALIVE = 27;
    private static final int ID_MINIAPP_MUTE_AUDIO = 28;
    private static final int ID_MINIAPP_HUB = 29;
    private static final int ID_SPAM_KEYWORDS = 30;
    private static final int ID_HIDE_KB_SCROLL = 31;
    private static final int ID_CONFIRM_STICKER = 32;

    private static final String[] DOUBLE_TAP_LABELS = new String[]{
            "Default Reaction", "Reply", "Copy", "Translate", "Save to Saved Messages", "Forward", "Off", "Ask Aura AI"
    };

    @Override
    protected CharSequence getTitle() {
        return "General";
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        // 1. Connection
        items.add(UItem.asHeader("Connection"));
        items.add(UItem.asCheck(ID_IPV6, "Prefer connecting through IPv6").setChecked(AuraConfig.preferIpv6));
        items.add(UItem.asShadow(null));

        // 2. Translator
        items.add(UItem.asHeader("Translator"));
        items.add(UItem.asButton(ID_TR_TYPE, "Type", AuraConfig.translatorType == 0 ? "In message" : "Popup"));
        items.add(UItem.asCheck(ID_TR_ORIGINAL, "With original text").setChecked(AuraConfig.translatorWithOriginal));
        items.add(UItem.asButton(ID_TR_PROVIDER, "Provider", AuraTranslator.getProviderName(AuraConfig.translatorProvider)));
        items.add(UItem.asButton(ID_TR_TARGET, "Target language", AuraTranslator.getLanguageDisplayName(AuraConfig.translatorTargetLang)));
        items.add(UItem.asButton(ID_TR_DNT, "Do Not Translate", AuraTranslator.getLanguageDisplayName(AuraConfig.translatorDoNotTranslate)));
        items.add(UItem.asButtonCheck(ID_TR_AUTO, "Auto translate", "Auto-translate foreign chats.").setChecked(AuraConfig.translatorAutoTranslate));
        items.add(UItem.asShadow("Tap a message to translate, tap the top bar to auto-translate entire chats free, or long-press Send to translate before sending."));

        // 3. Notifications
        items.add(UItem.asHeader("Notifications"));
        items.add(UItem.asCheck(ID_SILENCE_NON_CONTACTS, "Silence Non-Contacts").setChecked(AuraConfig.silenceNonContacts));
        items.add(UItem.asShadow("Notifications from people that are not your contacts will appear without sound."));

        // 4. Profile
        items.add(UItem.asHeader("Profile"));
        items.add(UItem.asButton(ID_NAME_ORDER, "Name order", AuraConfig.nameOrder == 2 ? "Last First" : "First Last"));
        String idMode = AuraConfig.chatIdDisplayMode == 0 ? "Off" : (AuraConfig.chatIdDisplayMode == 2 ? "Bot API" : "Telegram API");
        items.add(UItem.asButton(ID_CHAT_ID_MODE, "Chat ID in profile", idMode));
        items.add(UItem.asCheck(ID_HIDE_PHONE, "Hide phone number in Settings").setChecked(AuraConfig.hidePhoneNumber));
        items.add(UItem.asShadow("Telegram API uses IDs as-is, while Bot API adds minus for groups and -100 for channels and supergroups."));

        // 5. General & Chat
        items.add(UItem.asHeader("General & Mini Apps"));
        int bmCount = getParentActivity() != null ? AuraWebAppHelper.loadBookmarks(getParentActivity()).size() : 0;
        items.add(AuraUiHelper.colorRow(ID_MINIAPP_HUB, IconBackgroundColors.CYAN, R.drawable.aura_ic_preview, "Mini App Hub", bmCount + " pinned").accent());
        items.add(UItem.asButtonCheck(ID_SHOW_AI_TAB, "Aura AI tab in bottom bar", "Replaces Contacts tab.").setChecked(AuraConfig.showAiBottomTab));
        items.add(UItem.asButtonCheck(ID_MINIAPP_KEEP_ALIVE, "Mini App keep-alive", "Ads keep running in other apps.").setChecked(AuraConfig.miniAppBackgroundKeepAlive));
        items.add(UItem.asButtonCheck(ID_MINIAPP_MUTE_AUDIO, "Mute Mini App audio", "Silent ads while keep-alive runs.").setChecked(AuraConfig.miniAppMuteAudio));
        items.add(UItem.asCheck(ID_SKIP_MINIAPP_CLOSE, "Skip Mini App close confirm").setChecked(AuraConfig.skipMiniAppCloseConfirm));
        int pIdx = Math.max(0, Math.min(AuraWebAppHelper.PLATFORM_LABELS.length - 1, AuraConfig.miniAppPlatformMode));
        items.add(UItem.asButton(ID_MINIAPP_PLATFORM, "Platform", AuraWebAppHelper.PLATFORM_LABELS[pIdx]));
        items.add(UItem.asCheck(ID_DISABLE_CAMERA, "Disable instant camera").setChecked(AuraConfig.disableAttachCamera));
        items.add(UItem.asCheck(ID_ASK_CALL, "Ask before calling").setChecked(AuraConfig.confirmBeforeCalls));
        items.add(UItem.asCheck(ID_OPEN_ARCHIVE_PULLDOWN, "Open Archive on pulldown").setChecked(AuraConfig.openArchiveOnPulldown));
        items.add(UItem.asCheck(ID_HIDE_STORIES, "Hide Stories bar").setChecked(AuraConfig.hideStoriesBar));
        items.add(UItem.asButton(ID_MARK_ALL_READ, "Mark all chats read", "Active"));
        items.add(UItem.asShadow("Every Mini App 3-dot menu also includes 1-tap Copy WebApp URL, Copy tgWebAppData, Open in Browser, Clear Cache & Send to Aura AI."));

        // 6. Chat Actions & Filters
        items.add(UItem.asHeader("Chat Actions"));
        int dtIdx = Math.max(0, Math.min(DOUBLE_TAP_LABELS.length - 1, AuraConfig.doubleTapAction));
        items.add(UItem.asButton(ID_DOUBLE_TAP, "Double-tap action", DOUBLE_TAP_LABELS[dtIdx]));
        items.add(UItem.asCheck(ID_FORWARD_NO_QUOTE, "Forward without quote").setChecked(AuraConfig.forwardNoQuote));
        items.add(UItem.asCheck(ID_HIDE_JOIN_LEAVE, "Hide group join / leave messages").setChecked(AuraConfig.hideJoinLeaveMessages));
        items.add(UItem.asCheck(ID_HIDE_BLOCKED, "Hide blocked users' messages").setChecked(AuraConfig.hideBlockedMessages));
        int spamRules = AuraConfig.getSpamFilterRuleCount();
        items.add(UItem.asButton(ID_SPAM_KEYWORDS, "Auto-Hide Spam / Keywords", spamRules > 0 ? (spamRules + " rule(s)") : "Off"));
        items.add(UItem.asCheck(ID_DISABLE_NEXT_CHANNEL, "Disable swipe to next channel").setChecked(AuraConfig.disableNextChannelSwipe));
        items.add(UItem.asCheck(ID_HIDE_KB_SCROLL, "Hide keyboard on chat scroll").setChecked(AuraConfig.hideKeyboardOnScroll));
        items.add(UItem.asCheck(ID_CONFIRM_STICKER, "Confirm sending stickers & GIFs").setChecked(AuraConfig.confirmSendSticker));
        items.add(UItem.asCheck(ID_EXACT_SECONDS, "Exact timestamps with seconds").setChecked(AuraConfig.exactTimestampsSeconds));
        items.add(UItem.asCheck(ID_SKIP_UNDO, "Skip 5-second undo delay").setChecked(AuraConfig.skipUndoDelay));
        items.add(UItem.asShadow(null));
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        switch (item.id) {
            case ID_IPV6:
                AuraConfig.setBoolean(AuraConfig.KEY_PREFER_IPV6, !AuraConfig.preferIpv6);
                for (int slot = 0; slot < 2; slot++) {
                    try {
                        ConnectionsManager.getInstance(slot).setForceTryIpV6(AuraConfig.preferIpv6);
                    } catch (Throwable ignore) {
                    }
                }
                safeUpdateList(true);
                break;
            case ID_TR_TYPE: {
                ItemOptions o = ItemOptions.makeOptions(this, view);
                o.addChecked(AuraConfig.translatorType == 0, "In message", () -> {
                    AuraConfig.setInt(AuraConfig.KEY_TRANSLATOR_TYPE, 0);
                    safeUpdateList(true);
                });
                o.addChecked(AuraConfig.translatorType == 1, "Popup", () -> {
                    AuraConfig.setInt(AuraConfig.KEY_TRANSLATOR_TYPE, 1);
                    safeUpdateList(true);
                });
                o.setGravity(Gravity.RIGHT).show();
                break;
            }
            case ID_TR_ORIGINAL:
                AuraConfig.setBoolean(AuraConfig.KEY_TRANSLATOR_WITH_ORIGINAL, !AuraConfig.translatorWithOriginal);
                safeUpdateList(true);
                break;
            case ID_TR_PROVIDER: {
                ItemOptions o = ItemOptions.makeOptions(this, view);
                for (int i = 0; i < AuraTranslator.PROVIDER_NAMES.length; i++) {
                    final int idx = i;
                    o.addChecked(AuraConfig.translatorProvider == idx, AuraTranslator.PROVIDER_NAMES[idx], () -> {
                        AuraConfig.setInt(AuraConfig.KEY_TRANSLATOR_PROVIDER, idx);
                        safeUpdateList(true);
                    });
                }
                o.setGravity(Gravity.RIGHT).show();
                break;
            }
            case ID_TR_TARGET: {
                showLanguageSheet("Target language", 0, AuraConfig.translatorTargetLang, code -> {
                    AuraConfig.setString(AuraConfig.KEY_TRANSLATOR_TARGET_LANG, code);
                    safeUpdateList(true);
                });
                break;
            }
            case ID_TR_DNT: {
                showLanguageSheet("Do Not Translate", 1, AuraConfig.translatorDoNotTranslate, code -> {
                    AuraConfig.setString(AuraConfig.KEY_TRANSLATOR_DO_NOT_TRANSLATE, code);
                    safeUpdateList(true);
                });
                break;
            }
            case ID_TR_AUTO:
                AuraConfig.setBoolean(AuraConfig.KEY_TRANSLATOR_AUTO, !AuraConfig.translatorAutoTranslate);
                safeUpdateList(true);
                break;
            case ID_SILENCE_NON_CONTACTS:
                AuraConfig.setBoolean(AuraConfig.KEY_SILENCE_NON_CONTACTS, !AuraConfig.silenceNonContacts);
                safeUpdateList(true);
                break;
            case ID_NAME_ORDER: {
                ItemOptions o = ItemOptions.makeOptions(this, view);
                o.addChecked(AuraConfig.nameOrder != 2, "First Last", () -> {
                    AuraConfig.setInt(AuraConfig.KEY_NAME_ORDER, 1);
                    LocaleController.nameDisplayOrder = 1;
                    safeUpdateList(true);
                });
                o.addChecked(AuraConfig.nameOrder == 2, "Last First", () -> {
                    AuraConfig.setInt(AuraConfig.KEY_NAME_ORDER, 2);
                    LocaleController.nameDisplayOrder = 2;
                    safeUpdateList(true);
                });
                o.setGravity(Gravity.RIGHT).show();
                break;
            }
            case ID_CHAT_ID_MODE: {
                ItemOptions o = ItemOptions.makeOptions(this, view);
                o.addChecked(AuraConfig.chatIdDisplayMode == 0, "Off", () -> {
                    AuraConfig.setInt(AuraConfig.KEY_CHAT_ID_MODE, 0);
                    safeUpdateList(true);
                });
                o.addChecked(AuraConfig.chatIdDisplayMode == 1, "Telegram API", () -> {
                    AuraConfig.setInt(AuraConfig.KEY_CHAT_ID_MODE, 1);
                    safeUpdateList(true);
                });
                o.addChecked(AuraConfig.chatIdDisplayMode == 2, "Bot API (-100)", () -> {
                    AuraConfig.setInt(AuraConfig.KEY_CHAT_ID_MODE, 2);
                    safeUpdateList(true);
                });
                o.setGravity(Gravity.RIGHT).show();
                break;
            }
            case ID_HIDE_PHONE:
                AuraConfig.setBoolean(AuraConfig.KEY_HIDE_PHONE_NUMBER, !AuraConfig.hidePhoneNumber);
                safeUpdateList(true);
                break;
            case ID_DISABLE_CAMERA:
                AuraConfig.setBoolean(AuraConfig.KEY_DISABLE_ATTACH_CAMERA, !AuraConfig.disableAttachCamera);
                safeUpdateList(true);
                break;
            case ID_ASK_CALL:
                AuraConfig.setBoolean(AuraConfig.KEY_CONFIRM_BEFORE_CALLS, !AuraConfig.confirmBeforeCalls);
                safeUpdateList(true);
                break;
            case ID_HIDE_STORIES:
                AuraConfig.setBoolean(AuraConfig.KEY_HIDE_STORIES_BAR, !AuraConfig.hideStoriesBar);
                safeUpdateList(true);
                break;
            case ID_DISABLE_NEXT_CHANNEL:
                AuraConfig.setBoolean(AuraConfig.KEY_DISABLE_NEXT_CHANNEL, !AuraConfig.disableNextChannelSwipe);
                safeUpdateList(true);
                break;
            case ID_HIDE_KB_SCROLL:
                AuraConfig.setBoolean(AuraConfig.KEY_HIDE_KEYBOARD_ON_SCROLL, !AuraConfig.hideKeyboardOnScroll);
                safeUpdateList(true);
                break;
            case ID_CONFIRM_STICKER:
                AuraConfig.setBoolean(AuraConfig.KEY_CONFIRM_SEND_STICKER, !AuraConfig.confirmSendSticker);
                safeUpdateList(true);
                break;
            case ID_EXACT_SECONDS:
                AuraConfig.setBoolean(AuraConfig.KEY_EXACT_TIMESTAMPS, !AuraConfig.exactTimestampsSeconds);
                safeUpdateList(true);
                break;
            case ID_SKIP_UNDO:
                AuraConfig.setBoolean(AuraConfig.KEY_SKIP_UNDO_DELAY, !AuraConfig.skipUndoDelay);
                safeUpdateList(true);
                break;
            case ID_OPEN_ARCHIVE_PULLDOWN:
                AuraConfig.setBoolean(AuraConfig.KEY_OPEN_ARCHIVE_PULLDOWN, !AuraConfig.openArchiveOnPulldown);
                safeUpdateList(true);
                break;
            case ID_DOUBLE_TAP: {
                ItemOptions o = ItemOptions.makeOptions(this, view);
                for (int i = 0; i < DOUBLE_TAP_LABELS.length; i++) {
                    final int idx = i;
                    o.addChecked(AuraConfig.doubleTapAction == idx, DOUBLE_TAP_LABELS[idx], () -> {
                        AuraConfig.setInt(AuraConfig.KEY_DOUBLE_TAP_ACTION, idx);
                        safeUpdateList(true);
                    });
                }
                o.setGravity(Gravity.RIGHT).show();
                break;
            }
            case ID_FORWARD_NO_QUOTE:
                AuraConfig.setBoolean(AuraConfig.KEY_FORWARD_NO_QUOTE, !AuraConfig.forwardNoQuote);
                safeUpdateList(true);
                break;
            case ID_HIDE_JOIN_LEAVE:
                AuraConfig.setBoolean(AuraConfig.KEY_HIDE_JOIN_LEAVE, !AuraConfig.hideJoinLeaveMessages);
                safeUpdateList(true);
                break;
            case ID_HIDE_BLOCKED:
                AuraConfig.setBoolean(AuraConfig.KEY_HIDE_BLOCKED_MSGS, !AuraConfig.hideBlockedMessages);
                safeUpdateList(true);
                break;
            case ID_SPAM_KEYWORDS: {
                Context ctx = getParentActivity();
                if (ctx == null) break;
                android.widget.EditText kwEdit = AuraUiHelper.createStyledInput(
                        ctx, "Comma or newline separated (e.g. casino, /promo.*/)", AuraConfig.chatSpamKeywords, true);
                AlertDialog.Builder b = new AlertDialog.Builder(ctx);
                b.setTitle("Auto-Hide Spam / Keywords");
                b.setMessage("Hide incoming messages matching any word or /regex/ in groups & channels.");
                b.setView(AuraUiHelper.wrapDialogField(ctx, kwEdit));
                b.setPositiveButton("Save", (d, w) -> {
                    AuraConfig.setString(AuraConfig.KEY_CHAT_SPAM_KEYWORDS, kwEdit.getText().toString());
                    safeUpdateList(true);
                });
                b.setNeutralButton("Clear", (d, w) -> {
                    AuraConfig.setString(AuraConfig.KEY_CHAT_SPAM_KEYWORDS, "");
                    safeUpdateList(true);
                });
                b.setNegativeButton("Cancel", null);
                showDialog(b.create());
                break;
            }
            case ID_SHOW_AI_TAB:
                AuraConfig.setBoolean(AuraConfig.KEY_SHOW_AI_BOTTOM_TAB, !AuraConfig.showAiBottomTab);
                safeUpdateList(true);
                AuraUiHelper.showInfoBulletin(this, "Restart AuraGram to update bottom bar tab");
                break;
            case ID_SKIP_MINIAPP_CLOSE:
                AuraConfig.setBoolean(AuraConfig.KEY_SKIP_MINIAPP_CLOSE_CONFIRM, !AuraConfig.skipMiniAppCloseConfirm);
                safeUpdateList(true);
                break;
            case ID_MINIAPP_KEEP_ALIVE:
                AuraConfig.setBoolean(AuraConfig.KEY_MINIAPP_BG_KEEP_ALIVE, !AuraConfig.miniAppBackgroundKeepAlive);
                if (AuraConfig.miniAppBackgroundKeepAlive) {
                    AuraBackgroundService.syncOpenWebViewsKeepAlive(getParentActivity());
                } else {
                    AuraBackgroundService.syncServiceState(getParentActivity());
                }
                AuraWebAppHelper.applyAntiPauseToActiveWebViews();
                safeUpdateList(true);
                break;
            case ID_MINIAPP_MUTE_AUDIO:
                AuraConfig.setBoolean(AuraConfig.KEY_MINIAPP_MUTE_AUDIO, !AuraConfig.miniAppMuteAudio);
                AuraWebAppHelper.applyMuteToActiveWebView(AuraConfig.miniAppMuteAudio);
                safeUpdateList(true);
                break;
            case ID_MINIAPP_PLATFORM: {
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
            case ID_MINIAPP_HUB:
                presentFragment(new AuraMiniAppsActivity());
                break;
            case ID_MARK_ALL_READ: {
                Context ctx = getParentActivity();
                if (AuraConfig.ghostReadMode && ctx != null) {
                    AlertDialog.Builder b = new AlertDialog.Builder(ctx);
                    b.setTitle("Mark All Chats Read?");
                    b.setMessage("Ghost Read Mode is ON. Mark all unread chats as read anyway?");
                    b.setPositiveButton("Mark Read", (d, w) -> {
                        String res = AuraAiAgent.markAllDialogsRead(org.telegram.messenger.UserConfig.selectedAccount, true);
                        if (res != null && (res.startsWith("Blocked") || res.startsWith("ERROR:"))) AuraUiHelper.showErrorBulletin(this, res);
                        else AuraUiHelper.showSuccessBulletin(this, res);
                    });
                    b.setNegativeButton("Cancel", null);
                    showDialog(b.create());
                } else {
                    String res = AuraAiAgent.markAllDialogsRead(org.telegram.messenger.UserConfig.selectedAccount, true);
                    if (res != null && (res.startsWith("Blocked") || res.startsWith("ERROR:"))) AuraUiHelper.showErrorBulletin(this, res);
                    else AuraUiHelper.showSuccessBulletin(this, res);
                }
                break;
            }
        }
    }

    private void showLanguageSheet(String title, int startIndex, String selectedCode, org.telegram.messenger.Utilities.Callback<String> onPick) {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        AuraUiHelper.SheetRootLayout root = AuraUiHelper.createBottomSheetRoot(ctx, title, null);
        android.widget.ScrollView scroll = new android.widget.ScrollView(ctx);
        android.widget.LinearLayout col = new android.widget.LinearLayout(ctx);
        col.setOrientation(android.widget.LinearLayout.VERTICAL);
        scroll.addView(col);
        int maxH = Math.min(org.telegram.messenger.AndroidUtilities.dp(360),
                (int) (ctx.getResources().getDisplayMetrics().heightPixels * 0.52f));
        root.addView(scroll, new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT, maxH));
        root.setFlexChild(scroll, maxH);

        org.telegram.ui.ActionBar.BottomSheet sheet = new org.telegram.ui.ActionBar.BottomSheet.Builder(ctx, false)
                .setApplyTopPadding(false)
                .setApplyBottomPadding(false)
                .setCustomView(root)
                .create();
        AuraUiHelper.configureScrollableSheet(sheet, scroll, true);

        if (startIndex == 1) {
            boolean noneSel = "none".equalsIgnoreCase(selectedCode) || TextUtils.isEmpty(selectedCode);
            android.widget.LinearLayout noneRow = new android.widget.LinearLayout(ctx);
            noneRow.setOrientation(android.widget.LinearLayout.HORIZONTAL);
            noneRow.setGravity(Gravity.CENTER_VERTICAL);
            noneRow.setPadding(org.telegram.messenger.AndroidUtilities.dp(8), org.telegram.messenger.AndroidUtilities.dp(11),
                    org.telegram.messenger.AndroidUtilities.dp(8), org.telegram.messenger.AndroidUtilities.dp(11));
            noneRow.setBackground(org.telegram.ui.ActionBar.Theme.createSelectorDrawable(
                    org.telegram.ui.ActionBar.Theme.getColor(org.telegram.ui.ActionBar.Theme.key_listSelector), 2));
            android.widget.TextView nTv = new android.widget.TextView(ctx);
            nTv.setText("None (Translate all)");
            nTv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 15);
            nTv.setTypeface(noneSel ? org.telegram.messenger.AndroidUtilities.bold() : android.graphics.Typeface.DEFAULT);
            nTv.setTextColor(noneSel ? AuraUiHelper.accentBlue() : AuraUiHelper.textPrimary());
            noneRow.addView(nTv, new android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            noneRow.setOnClickListener(v -> {
                sheet.dismiss();
                onPick.run("none");
            });
            col.addView(noneRow);
        }

        for (int i = startIndex; i < AuraTranslator.LANG_NAMES.length; i++) {
            final String code = AuraTranslator.LANG_CODES[i];
            boolean sel = code.equalsIgnoreCase(selectedCode);
            android.widget.LinearLayout row = new android.widget.LinearLayout(ctx);
            row.setOrientation(android.widget.LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(org.telegram.messenger.AndroidUtilities.dp(8), org.telegram.messenger.AndroidUtilities.dp(11),
                    org.telegram.messenger.AndroidUtilities.dp(8), org.telegram.messenger.AndroidUtilities.dp(11));
            row.setBackground(org.telegram.ui.ActionBar.Theme.createSelectorDrawable(
                    org.telegram.ui.ActionBar.Theme.getColor(org.telegram.ui.ActionBar.Theme.key_listSelector), 2));

            android.widget.TextView nameTv = new android.widget.TextView(ctx);
            nameTv.setText(AuraTranslator.LANG_NAMES[i]);
            nameTv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 15);
            nameTv.setTypeface(sel ? org.telegram.messenger.AndroidUtilities.bold() : android.graphics.Typeface.DEFAULT);
            nameTv.setTextColor(sel ? AuraUiHelper.accentBlue() : AuraUiHelper.textPrimary());
            row.addView(nameTv, new android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            android.widget.TextView badge = new android.widget.TextView(ctx);
            badge.setText(sel ? (code.toUpperCase(java.util.Locale.US) + " \u2713") : code.toUpperCase(java.util.Locale.US));
            badge.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 11.5f);
            badge.setTypeface(org.telegram.messenger.AndroidUtilities.bold());
            badge.setTextColor(sel ? AuraUiHelper.softBlueText() : AuraUiHelper.textSecondary());
            if (sel) {
                badge.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 8));
                badge.setPadding(org.telegram.messenger.AndroidUtilities.dp(8), org.telegram.messenger.AndroidUtilities.dp(3),
                        org.telegram.messenger.AndroidUtilities.dp(8), org.telegram.messenger.AndroidUtilities.dp(3));
            }
            row.addView(badge);
            row.setOnClickListener(v -> {
                sheet.dismiss();
                onPick.run(code);
            });
            col.addView(row);
        }
        showDialog(sheet);
    }

    @Override
    public void onResume() {
        super.onResume();
        if (listView != null && listView.adapter != null) {
            safeUpdateList(false);
        }
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        return false;
    }
}
