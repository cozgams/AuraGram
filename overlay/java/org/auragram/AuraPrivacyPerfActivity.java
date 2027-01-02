package org.auragram;

import android.view.Gravity;
import android.view.View;

import org.telegram.messenger.UserConfig;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;

import java.util.ArrayList;

/**
 * Performance, Ad-Free & Privacy Settings on native Telegram 13.4.6 UniversalFragment.
 */
public class AuraPrivacyPerfActivity extends AuraBaseFragment {

    private static final int ID_ACTIVE_SLOTS = 1;
    private static final int ID_LOW_RAM = 2;
    private static final int ID_DOWNLOAD_BOOST = 3;
    private static final int ID_DISABLE_TRENDING = 4;
    private static final int ID_DISABLE_AUTOPLAY = 12;
    private static final int ID_BLOCK_ADS = 5;
    private static final int ID_HIDE_UPSELLS = 6;
    private static final int ID_LIGHT_THEME = 7;
    private static final int ID_KEEP_DELETED = 8;
    private static final int ID_KEEP_EDIT_HISTORY = 13;
    private static final int ID_GHOST_READ = 9;
    private static final int ID_HIDE_TYPING = 10;
    private static final int ID_ANON_STORIES = 11;
    private static final int ID_UNLOCK_LOCAL_STT = 14;
    private static final int ID_TINYASR_PACKS = 18;
    private static final int ID_ALLOW_RESTRICTED_MEDIA = 15;
    private static final int ID_DISABLE_HEAVY_ANIMATIONS = 16;
    private static final int ID_DISABLE_CONTACT_SYNC = 17;

    @Override
    protected CharSequence getTitle() {
        return "Privacy & Performance";
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        items.add(UItem.asHeader("Sandbox & Performance"));
        items.add(UItem.asButton(ID_ACTIVE_SLOTS, "Active Account Slots", AuraConfig.maxActiveSlots == 1 ? "1 Slot" : "2 Slots"));
        items.add(UItem.asButtonCheck(ID_LOW_RAM, "Low-RAM 4/64 Turbo Mode", "Trim cache & background RAM.").setChecked(AuraConfig.lowRamMode));
        items.add(UItem.asButtonCheck(ID_DOWNLOAD_BOOST, "Download Speed Boost", "Faster multi-stream downloads.").setChecked(AuraConfig.downloadSpeedBoost));
        items.add(UItem.asCheck(ID_DISABLE_AUTOPLAY, "Disable GIF & video autoplay").setChecked(AuraConfig.disableAutoPlayMedia));
        items.add(UItem.asCheck(ID_DISABLE_TRENDING, "Disable trending stickers").setChecked(AuraConfig.disableTrendingStickers));
        items.add(UItem.asButtonCheck(ID_DISABLE_HEAVY_ANIMATIONS, "Disable heavy animations", "Stop sticker & emoji animations.").setChecked(AuraConfig.disableHeavyAnimations));
        items.add(UItem.asShadow("All remaining accounts in your Vault stay frozen on disk using 0 MB RAM."));

        items.add(UItem.asHeader("Clean Experience & Free Unlocks"));
        items.add(UItem.asCheck(ID_BLOCK_ADS, "Block sponsored channel ads").setChecked(AuraConfig.blockSponsoredAds));
        items.add(UItem.asButtonCheck(ID_HIDE_UPSELLS, "Hide Telegram Premium row", "Keeps Stars, Gifts & Wallet.").setChecked(AuraConfig.hidePremiumUpsells));
        items.add(UItem.asButtonCheck(ID_UNLOCK_LOCAL_STT, "On-device voice-to-text", "Offline TinyASR (75 langs, <40 MB).").setChecked(AuraConfig.unlockLocalStt));
        String tinyAsrStatus;
        if (!AuraConfig.unlockLocalStt) {
            tinyAsrStatus = "Off";
        } else if (AuraAiKeyRouter.hasOfflineTinyAsrPack()) {
            tinyAsrStatus = "Ready";
        } else if (UserConfig.getActivatedAccountsCount() > 0) {
            tinyAsrStatus = "75 langs";
        } else {
            tinyAsrStatus = "Sign in";
        }
        items.add(UItem.asButton(ID_TINYASR_PACKS, "Offline Voice Packs", tinyAsrStatus));
        items.add(UItem.asButtonCheck(ID_ALLOW_RESTRICTED_MEDIA, "Save restricted media", "Copy & save protected posts.").setChecked(AuraConfig.allowSaveRestrictedMedia));
        items.add(UItem.asCheck(ID_LIGHT_THEME, "Always use light theme").setChecked(AuraConfig.forceLightTheme));
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader("Privacy & Anti-Delete"));
        items.add(UItem.asButtonCheck(ID_KEEP_DELETED, "Keep deleted messages", "Save remotely deleted chats.").setChecked(AuraConfig.keepDeletedMessages));
        items.add(UItem.asButtonCheck(ID_KEEP_EDIT_HISTORY, "Save message edit history", "Keep text before edits.").setChecked(AuraConfig.keepEditHistory));
        items.add(UItem.asCheck(ID_GHOST_READ, "Ghost Read Mode (no read ticks)").setChecked(AuraConfig.ghostReadMode));
        items.add(UItem.asCheck(ID_HIDE_TYPING, "Hide typing & recording status").setChecked(AuraConfig.hideTypingStatus));
        items.add(UItem.asCheck(ID_ANON_STORIES, "Anonymous story viewing").setChecked(AuraConfig.anonymousStories));
        items.add(UItem.asButtonCheck(ID_DISABLE_CONTACT_SYNC, "Stop auto contact sync", "Block phonebook upload & popups.").setChecked(AuraConfig.disableAutoContactSync));
        items.add(UItem.asShadow(null));
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        switch (item.id) {
            case ID_ACTIVE_SLOTS: {
                ItemOptions o = ItemOptions.makeOptions(this, view);
                o.addChecked(AuraConfig.maxActiveSlots == 1, "1 Slot (Lowest RAM)", () -> {
                    AuraConfig.setInt(AuraConfig.KEY_MAX_ACTIVE_SLOTS, 1);
                    if (UserConfig.getInstance(1).isClientActivated() && getParentActivity() != null) {
                        AuraVaultManager.requestSleepSlot(getParentActivity(), 1);
                    }
                    safeUpdateList(true);
                });
                o.addChecked(AuraConfig.maxActiveSlots == 2, "2 Slots (Recommended)", () -> {
                    AuraConfig.setInt(AuraConfig.KEY_MAX_ACTIVE_SLOTS, 2);
                    safeUpdateList(true);
                });
                o.setGravity(Gravity.RIGHT).show();
                break;
            }
            case ID_LOW_RAM:
                AuraConfig.setBoolean(AuraConfig.KEY_LOW_RAM_MODE, !AuraConfig.lowRamMode);
                safeUpdateList(true);
                AuraUiHelper.showInfoBulletin(this, "Restart AuraGram to apply RAM profile");
                break;
            case ID_DOWNLOAD_BOOST:
                AuraConfig.setBoolean(AuraConfig.KEY_DOWNLOAD_SPEED_BOOST, !AuraConfig.downloadSpeedBoost);
                safeUpdateList(true);
                break;
            case ID_DISABLE_TRENDING:
                AuraConfig.setBoolean(AuraConfig.KEY_DISABLE_TRENDING_STICKERS, !AuraConfig.disableTrendingStickers);
                safeUpdateList(true);
                break;
            case ID_DISABLE_AUTOPLAY:
                AuraConfig.setBoolean(AuraConfig.KEY_DISABLE_AUTOPLAY_MEDIA, !AuraConfig.disableAutoPlayMedia);
                safeUpdateList(true);
                break;
            case ID_BLOCK_ADS:
                AuraConfig.setBoolean(AuraConfig.KEY_BLOCK_SPONSORED_ADS, !AuraConfig.blockSponsoredAds);
                safeUpdateList(true);
                break;
            case ID_HIDE_UPSELLS:
                AuraConfig.setBoolean(AuraConfig.KEY_HIDE_PREMIUM_UPSELLS, !AuraConfig.hidePremiumUpsells);
                safeUpdateList(true);
                break;
            case ID_LIGHT_THEME:
                AuraConfig.setBoolean(AuraConfig.KEY_FORCE_LIGHT_THEME, !AuraConfig.forceLightTheme);
                if (AuraConfig.forceLightTheme) {
                    Theme.selectedAutoNightType = Theme.AUTO_NIGHT_TYPE_NONE;
                    Theme.saveAutoNightThemeConfig();
                    if (Theme.isCurrentThemeDark()) {
                        Theme.ThemeInfo lightTheme = Theme.getTheme("Day");
                        if (lightTheme == null) lightTheme = Theme.getTheme("Blue");
                        if (lightTheme != null) Theme.applyTheme(lightTheme, false);
                    }
                }
                safeUpdateList(true);
                break;
            case ID_KEEP_DELETED:
                AuraConfig.setBoolean(AuraConfig.KEY_KEEP_DELETED_MESSAGES, !AuraConfig.keepDeletedMessages);
                safeUpdateList(true);
                break;
            case ID_KEEP_EDIT_HISTORY:
                AuraConfig.setBoolean(AuraConfig.KEY_KEEP_EDIT_HISTORY, !AuraConfig.keepEditHistory);
                safeUpdateList(true);
                break;
            case ID_GHOST_READ:
                AuraConfig.setBoolean(AuraConfig.KEY_GHOST_READ_MODE, !AuraConfig.ghostReadMode);
                safeUpdateList(true);
                break;
            case ID_HIDE_TYPING:
                AuraConfig.setBoolean(AuraConfig.KEY_HIDE_TYPING_STATUS, !AuraConfig.hideTypingStatus);
                safeUpdateList(true);
                break;
            case ID_ANON_STORIES:
                AuraConfig.setBoolean(AuraConfig.KEY_ANONYMOUS_STORIES, !AuraConfig.anonymousStories);
                safeUpdateList(true);
                break;
            case ID_UNLOCK_LOCAL_STT:
                AuraConfig.setBoolean(AuraConfig.KEY_UNLOCK_LOCAL_STT, !AuraConfig.unlockLocalStt);
                safeUpdateList(true);
                break;
            case ID_TINYASR_PACKS:
                if (UserConfig.getActivatedAccountsCount() <= 0) {
                    AuraUiHelper.showInfoBulletin(this, "Sign in to Telegram to download offline TinyASR voice packs");
                } else {
                    try {
                        org.telegram.ui.Dictation.Dictation.refreshModels();
                        presentFragment(new org.telegram.ui.Dictation.SpeechSettingsActivity());
                    } catch (Throwable e) {
                        AuraUiHelper.showErrorBulletin(this, "Offline Voice Packs unavailable on this device");
                    }
                }
                break;
            case ID_ALLOW_RESTRICTED_MEDIA:
                AuraConfig.setBoolean(AuraConfig.KEY_ALLOW_SAVE_RESTRICTED, !AuraConfig.allowSaveRestrictedMedia);
                safeUpdateList(true);
                break;
            case ID_DISABLE_HEAVY_ANIMATIONS:
                AuraConfig.setBoolean(AuraConfig.KEY_DISABLE_HEAVY_ANIMATIONS, !AuraConfig.disableHeavyAnimations);
                safeUpdateList(true);
                break;
            case ID_DISABLE_CONTACT_SYNC: {
                boolean next = !AuraConfig.disableAutoContactSync;
                AuraConfig.setBoolean(AuraConfig.KEY_DISABLE_AUTO_CONTACT_SYNC, next);
                if (next) {
                    for (int slot = 0; slot < Math.min(2, UserConfig.MAX_ACCOUNT_COUNT); slot++) {
                        try {
                            UserConfig uc = UserConfig.getInstance(slot);
                            if (uc != null) {
                                uc.syncContacts = false;
                                uc.saveConfig(false);
                            }
                        } catch (Throwable ignore) {
                        }
                    }
                }
                safeUpdateList(true);
                break;
            }
        }
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        return false;
    }
}
