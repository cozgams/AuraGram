package org.auragram;

import android.content.Context;
import android.content.SharedPreferences;

import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.BuildVars;

public final class AuraConfig {

    public static final int BUILD_NUMBER = 0; // Replaced at CI build time by apply_and_build.sh

    public static String getVersionSummary() {
        return BUILD_NUMBER > 0
                ? (BuildVars.BUILD_VERSION_STRING + " · Build #" + BUILD_NUMBER)
                : (BuildVars.BUILD_VERSION_STRING + " (7421)");
    }

    public static String formatHardwareModel() {
        String mfg = android.os.Build.MANUFACTURER != null ? android.os.Build.MANUFACTURER.trim() : "";
        String mdl = android.os.Build.MODEL != null ? android.os.Build.MODEL.trim() : "";
        if (mfg.isEmpty() && mdl.isEmpty()) return "AuraGram Phone";
        if (mdl.isEmpty()) return mfg;
        if (mfg.isEmpty()) return mdl;
        if (mdl.toLowerCase(java.util.Locale.US).startsWith(mfg.toLowerCase(java.util.Locale.US))) {
            return mdl;
        }
        return mfg + " " + mdl;
    }

    private static final String PREFS_NAME = "auragram_config";

    public static final String KEY_MAX_ACTIVE_SLOTS = "max_active_slots";
    public static final String KEY_AUTO_CLEAN_ON_SWITCH = "auto_clean_on_switch";
    public static final String KEY_PER_ACCOUNT_CACHE_MB = "per_account_cache_mb";
    public static final String KEY_GLOBAL_CACHE_MB = "global_cache_mb";
    public static final String KEY_AUTO_CLEAN_MAX_AGE_DAYS = "auto_clean_max_age_days";
    public static final String KEY_LOW_RAM_MODE = "low_ram_mode";
    public static final String KEY_BLOCK_SPONSORED_ADS = "block_sponsored_ads";
    public static final String KEY_HIDE_PREMIUM_UPSELLS = "hide_premium_upsells";
    public static final String KEY_GHOST_READ_MODE = "ghost_read_mode";
    public static final String KEY_HIDE_TYPING_STATUS = "hide_typing_status";
    public static final String KEY_ANONYMOUS_STORIES = "anonymous_stories";
    public static final String KEY_KEEP_DELETED_MESSAGES = "keep_deleted_messages";
    public static final String KEY_DOWNLOAD_SPEED_BOOST = "download_speed_boost";
    public static final String KEY_FREE_TRANSLATION = "free_translation";
    public static final String KEY_FORCE_LIGHT_THEME = "force_light_theme";
    public static final String KEY_CONFIRM_BEFORE_CALLS = "confirm_before_calls";
    public static final String KEY_HIDE_PHONE_NUMBER = "hide_phone_number";
    public static final String KEY_SHOW_ID_AND_DC = "show_id_and_dc";
    public static final String KEY_HIDE_STORIES_BAR = "hide_stories_bar";
    public static final String KEY_DISABLE_ATTACH_CAMERA = "disable_attach_camera";
    public static final String KEY_DISABLE_NEXT_CHANNEL = "disable_next_channel";
    public static final String KEY_EXACT_TIMESTAMPS = "exact_timestamps";
    public static final String KEY_DISABLE_TRENDING_STICKERS = "disable_trending_stickers";
    public static final String KEY_SKIP_UNDO_DELAY = "skip_undo_delay";
    public static final String KEY_TRANSLATOR_TYPE = "translator_type";
    public static final String KEY_TRANSLATOR_WITH_ORIGINAL = "translator_with_original";
    public static final String KEY_TRANSLATOR_PROVIDER = "translator_provider";
    public static final String KEY_TRANSLATOR_TARGET_LANG = "translator_target_lang";
    public static final String KEY_TRANSLATOR_DO_NOT_TRANSLATE = "translator_do_not_translate";
    public static final String KEY_TRANSLATOR_AUTO = "translator_auto";
    public static final String KEY_PREFER_IPV6 = "prefer_ipv6";
    public static final String KEY_SILENCE_NON_CONTACTS = "silence_non_contacts";
    public static final String KEY_NAME_ORDER = "name_order";
    public static final String KEY_CHAT_ID_MODE = "chat_id_mode";
    public static final String KEY_KEEP_EDIT_HISTORY = "keep_edit_history";
    public static final String KEY_FORWARD_NO_QUOTE = "forward_no_quote";
    public static final String KEY_DOUBLE_TAP_ACTION = "double_tap_action";
    public static final String KEY_HIDE_JOIN_LEAVE = "hide_join_leave";
    public static final String KEY_HIDE_BLOCKED_MSGS = "hide_blocked_msgs";
    public static final String KEY_OPEN_ARCHIVE_PULLDOWN = "open_archive_pulldown";
    public static final String KEY_DISABLE_AUTOPLAY_MEDIA = "disable_autoplay_media";
    public static final String KEY_SHOW_AI_BOTTOM_TAB = "show_ai_bottom_tab";
    public static final String KEY_UNLOCK_LOCAL_STT = "unlock_local_stt";
    public static final String KEY_ALLOW_SAVE_RESTRICTED = "allow_save_restricted";
    public static final String KEY_TRIM_SLEEPING_DB = "trim_sleeping_db";
    public static final String KEY_AUTO_CLEAN_WEBVIEW = "auto_clean_webview";
    public static final String KEY_SKIP_MINIAPP_CLOSE_CONFIRM = "skip_miniapp_close_confirm";
    public static final String KEY_MINIAPP_PLATFORM_MODE = "miniapp_platform_mode";
    public static final String KEY_MINIAPP_BG_KEEP_ALIVE = "miniapp_bg_keep_alive";
    public static final String KEY_MINIAPP_MUTE_AUDIO = "miniapp_mute_audio";
    public static final String KEY_LAST_AUTO_CLEAN_MS = "last_auto_clean_ms";
    public static final String KEY_TOTAL_CLEANED_BYTES = "total_cleaned_bytes";
    public static final String KEY_CUSTOM_API_ID = "custom_api_id";
    public static final String KEY_CUSTOM_API_HASH = "custom_api_hash";
    public static final String KEY_CUSTOM_DC_ID = "custom_dc_id";
    public static final String KEY_CUSTOM_DC_IP = "custom_dc_ip";
    public static final String KEY_CUSTOM_DC_PORT = "custom_dc_port";
    public static final String KEY_DISABLE_HEAVY_ANIMATIONS = "disable_heavy_animations";
    public static final String KEY_CHAT_SPAM_KEYWORDS = "chat_spam_keywords";
    public static final String KEY_DISABLE_AUTO_CONTACT_SYNC = "disable_auto_contact_sync";
    public static final String KEY_HIDE_KEYBOARD_ON_SCROLL = "hide_keyboard_on_scroll";
    public static final String KEY_CONFIRM_SEND_STICKER = "confirm_send_sticker";
    public static final String KEY_OUTGOING_TRANSLATE_LANG = "outgoing_translate_lang";

    private static volatile SharedPreferences prefs;

    // Cached fast-path flags (defaults tuned for 4GB RAM / 64GB storage)
    public static volatile int maxActiveSlots = 2;
    public static volatile boolean autoCleanOnSwitch = true;
    public static volatile int perAccountCacheLimitMb = 100;
    public static volatile int globalCacheLimitMb = 500;
    public static volatile int autoCleanMaxAgeDays = 3;
    public static volatile boolean lowRamMode = true;
    public static volatile boolean blockSponsoredAds = true;
    public static volatile boolean hidePremiumUpsells = false;
    public static volatile boolean ghostReadMode = false;
    public static volatile boolean hideTypingStatus = false;
    public static volatile boolean anonymousStories = false;
    public static volatile boolean keepDeletedMessages = true;
    public static volatile boolean downloadSpeedBoost = true;
    public static volatile boolean freeTranslation = true;
    public static volatile boolean forceLightTheme = true;
    public static volatile boolean confirmBeforeCalls = true;
    public static volatile boolean hidePhoneNumber = false;
    public static volatile boolean showIdAndDc = true;
    public static volatile boolean hideStoriesBar = false;
    public static volatile boolean disableAttachCamera = false;
    public static volatile boolean disableNextChannelSwipe = true;
    public static volatile boolean exactTimestampsSeconds = false;
    public static volatile boolean disableTrendingStickers = false;
    public static volatile boolean skipUndoDelay = false;
    public static volatile int translatorType = 0; // 0 = In message, 1 = Popup
    public static volatile boolean translatorWithOriginal = true;
    public static volatile int translatorProvider = 0; // 0 = Google, 1 = Yandex, 2 = Aura AI (Free), 3 = MyMemory, 4 = Aura AI Smart, 5 = Telegram
    public static volatile String translatorTargetLang = "app";
    public static volatile String translatorDoNotTranslate = "en";
    public static volatile boolean translatorAutoTranslate = true;
    public static volatile boolean preferIpv6 = false;
    public static volatile boolean silenceNonContacts = false;
    public static volatile int nameOrder = 1; // 1 = First Last, 2 = Last First
    public static volatile int chatIdDisplayMode = 1; // 0 = Off, 1 = Telegram API, 2 = Bot API (-100...)
    public static volatile boolean keepEditHistory = true;
    public static volatile boolean forwardNoQuote = false;
    public static volatile int doubleTapAction = 0; // 0=Reaction, 1=Reply, 2=Copy, 3=Translate, 4=Save, 5=Forward, 6=Off, 7=Ask Aura AI
    public static volatile boolean hideJoinLeaveMessages = false;
    public static volatile boolean hideBlockedMessages = false;
    public static volatile boolean openArchiveOnPulldown = false;
    public static volatile boolean disableAutoPlayMedia = true;
    public static volatile boolean showAiBottomTab = true;
    public static volatile boolean unlockLocalStt = true;
    public static volatile boolean allowSaveRestrictedMedia = true;
    public static volatile boolean trimSleepingDb = false;
    public static volatile boolean autoCleanWebView = true;
    public static volatile boolean skipMiniAppCloseConfirm = false;
    public static volatile int miniAppPlatformMode = 0; // 0=Android, 1=iOS, 2=Desktop, 3=Web
    public static volatile boolean miniAppBackgroundKeepAlive = true;
    public static volatile boolean miniAppMuteAudio = false;
    public static volatile int customApiId = 0;
    public static volatile String customApiHash = "";
    public static volatile int customDcId = 0;
    public static volatile String customDcIp = "";
    public static volatile int customDcPort = 443;
    public static volatile boolean disableHeavyAnimations = false;
    public static volatile String chatSpamKeywords = "";
    public static volatile boolean disableAutoContactSync = true;
    public static volatile boolean hideKeyboardOnScroll = true;
    public static volatile boolean confirmSendSticker = false;
    public static volatile String outgoingTranslateLang = "en";

    private static volatile String cachedSpamSource = null;
    private static volatile java.util.List<String> cachedSpamLiterals = java.util.Collections.emptyList();
    private static volatile java.util.List<java.util.regex.Pattern> cachedSpamPatterns = java.util.Collections.emptyList();

    private static volatile boolean loaded = false;
    private static volatile boolean suppressAutoSync = false;
    public static volatile boolean bypassGhostReadOnce = false;

    public static void setSuppressAutoSync(boolean on) {
        suppressAutoSync = on;
    }

    private AuraConfig() {
    }

    public static SharedPreferences getPrefs(Context ctx) {
        if (prefs == null) {
            Context app = ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
            if (app != null) {
                prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            }
        }
        return prefs;
    }

    public static synchronized void load(Context ctx) {
        if (loaded) {
            return;
        }
        SharedPreferences p = getPrefs(ctx);
        if (p == null) {
            return;
        }
        maxActiveSlots = Math.max(1, Math.min(2, p.getInt(KEY_MAX_ACTIVE_SLOTS, 2)));
        autoCleanOnSwitch = p.getBoolean(KEY_AUTO_CLEAN_ON_SWITCH, true);
        perAccountCacheLimitMb = p.getInt(KEY_PER_ACCOUNT_CACHE_MB, 100);
        globalCacheLimitMb = p.getInt(KEY_GLOBAL_CACHE_MB, 500);
        autoCleanMaxAgeDays = p.getInt(KEY_AUTO_CLEAN_MAX_AGE_DAYS, 3);
        lowRamMode = p.getBoolean(KEY_LOW_RAM_MODE, true);
        blockSponsoredAds = p.getBoolean(KEY_BLOCK_SPONSORED_ADS, true);
        hidePremiumUpsells = p.getBoolean(KEY_HIDE_PREMIUM_UPSELLS, false);
        ghostReadMode = p.getBoolean(KEY_GHOST_READ_MODE, false);
        hideTypingStatus = p.getBoolean(KEY_HIDE_TYPING_STATUS, false);
        anonymousStories = p.getBoolean(KEY_ANONYMOUS_STORIES, false);
        keepDeletedMessages = p.getBoolean(KEY_KEEP_DELETED_MESSAGES, true);
        downloadSpeedBoost = p.getBoolean(KEY_DOWNLOAD_SPEED_BOOST, true);
        freeTranslation = p.getBoolean(KEY_FREE_TRANSLATION, true);
        forceLightTheme = p.getBoolean(KEY_FORCE_LIGHT_THEME, true);
        confirmBeforeCalls = p.getBoolean(KEY_CONFIRM_BEFORE_CALLS, true);
        hidePhoneNumber = p.getBoolean(KEY_HIDE_PHONE_NUMBER, false);
        showIdAndDc = p.getBoolean(KEY_SHOW_ID_AND_DC, true);
        hideStoriesBar = p.getBoolean(KEY_HIDE_STORIES_BAR, false);
        disableAttachCamera = p.getBoolean(KEY_DISABLE_ATTACH_CAMERA, false);
        disableNextChannelSwipe = p.getBoolean(KEY_DISABLE_NEXT_CHANNEL, true);
        exactTimestampsSeconds = p.getBoolean(KEY_EXACT_TIMESTAMPS, false);
        disableTrendingStickers = p.getBoolean(KEY_DISABLE_TRENDING_STICKERS, false);
        skipUndoDelay = p.getBoolean(KEY_SKIP_UNDO_DELAY, false);
        translatorType = p.getInt(KEY_TRANSLATOR_TYPE, 0);
        translatorWithOriginal = p.getBoolean(KEY_TRANSLATOR_WITH_ORIGINAL, true);
        translatorProvider = p.getInt(KEY_TRANSLATOR_PROVIDER, 0);
        translatorTargetLang = p.getString(KEY_TRANSLATOR_TARGET_LANG, "app");
        translatorDoNotTranslate = p.getString(KEY_TRANSLATOR_DO_NOT_TRANSLATE, "en");
        translatorAutoTranslate = p.getBoolean(KEY_TRANSLATOR_AUTO, true);
        preferIpv6 = p.getBoolean(KEY_PREFER_IPV6, false);
        silenceNonContacts = p.getBoolean(KEY_SILENCE_NON_CONTACTS, false);
        nameOrder = p.getInt(KEY_NAME_ORDER, 1);
        org.telegram.messenger.LocaleController.nameDisplayOrder = nameOrder;
        chatIdDisplayMode = p.getInt(KEY_CHAT_ID_MODE, 1);
        showIdAndDc = chatIdDisplayMode > 0;
        keepEditHistory = p.getBoolean(KEY_KEEP_EDIT_HISTORY, true);
        forwardNoQuote = p.getBoolean(KEY_FORWARD_NO_QUOTE, false);
        doubleTapAction = p.getInt(KEY_DOUBLE_TAP_ACTION, 0);
        hideJoinLeaveMessages = p.getBoolean(KEY_HIDE_JOIN_LEAVE, false);
        hideBlockedMessages = p.getBoolean(KEY_HIDE_BLOCKED_MSGS, false);
        openArchiveOnPulldown = p.getBoolean(KEY_OPEN_ARCHIVE_PULLDOWN, false);
        disableAutoPlayMedia = p.getBoolean(KEY_DISABLE_AUTOPLAY_MEDIA, true);
        showAiBottomTab = p.getBoolean(KEY_SHOW_AI_BOTTOM_TAB, true);
        unlockLocalStt = p.getBoolean(KEY_UNLOCK_LOCAL_STT, true);
        allowSaveRestrictedMedia = p.getBoolean(KEY_ALLOW_SAVE_RESTRICTED, true);
        trimSleepingDb = p.getBoolean(KEY_TRIM_SLEEPING_DB, false);
        autoCleanWebView = p.getBoolean(KEY_AUTO_CLEAN_WEBVIEW, true);
        skipMiniAppCloseConfirm = p.getBoolean(KEY_SKIP_MINIAPP_CLOSE_CONFIRM, false);
        miniAppPlatformMode = Math.max(0, Math.min(3, p.getInt(KEY_MINIAPP_PLATFORM_MODE, 0)));
        miniAppBackgroundKeepAlive = p.getBoolean(KEY_MINIAPP_BG_KEEP_ALIVE, true);
        miniAppMuteAudio = p.getBoolean(KEY_MINIAPP_MUTE_AUDIO, false);
        customApiId = p.getInt(KEY_CUSTOM_API_ID, 0);
        customApiHash = p.getString(KEY_CUSTOM_API_HASH, "");
        customDcId = p.getInt(KEY_CUSTOM_DC_ID, 0);
        customDcIp = p.getString(KEY_CUSTOM_DC_IP, "");
        customDcPort = p.getInt(KEY_CUSTOM_DC_PORT, 443);
        disableHeavyAnimations = p.getBoolean(KEY_DISABLE_HEAVY_ANIMATIONS, false);
        chatSpamKeywords = p.getString(KEY_CHAT_SPAM_KEYWORDS, "");
        disableAutoContactSync = p.getBoolean(KEY_DISABLE_AUTO_CONTACT_SYNC, true);
        hideKeyboardOnScroll = p.getBoolean(KEY_HIDE_KEYBOARD_ON_SCROLL, true);
        confirmSendSticker = p.getBoolean(KEY_CONFIRM_SEND_STICKER, false);
        outgoingTranslateLang = p.getString(KEY_OUTGOING_TRANSLATE_LANG, "en");
        if (outgoingTranslateLang == null || outgoingTranslateLang.trim().isEmpty()) {
            outgoingTranslateLang = "en";
        }
        rebuildSpamFilterCache();
        applyCustomApiToBuildVars();
        if (!p.getBoolean("v42_unhide_features_v1", false)) {
            hidePremiumUpsells = false;
            disableAttachCamera = false;
            disableTrendingStickers = false;
            p.edit()
                .putBoolean(KEY_HIDE_PREMIUM_UPSELLS, false)
                .putBoolean(KEY_DISABLE_ATTACH_CAMERA, false)
                .putBoolean(KEY_DISABLE_TRENDING_STICKERS, false)
                .putBoolean("v42_unhide_features_v1", true)
                .apply();
        }
        loaded = true;
    }

    public static void applyCustomApiToBuildVars() {
        try {
            if (customApiId > 0 && customApiHash != null && customApiHash.trim().length() == 32) {
                org.telegram.messenger.BuildVars.APP_ID = customApiId;
                org.telegram.messenger.BuildVars.APP_HASH = customApiHash.trim();
            } else {
                org.telegram.messenger.BuildVars.APP_ID = org.telegram.messenger.BuildConfig.AURAGRAM_API_ID;
                org.telegram.messenger.BuildVars.APP_HASH = org.telegram.messenger.BuildConfig.AURAGRAM_API_HASH;
            }
        } catch (Throwable ignore) {
        }
    }

    public static synchronized void setCustomApi(Context ctx, int apiId, String apiHash) {
        ensureLoaded();
        customApiId = Math.max(0, apiId);
        customApiHash = apiHash != null ? apiHash.trim() : "";
        SharedPreferences p = getPrefs(ctx);
        if (p != null) {
            p.edit()
                    .putInt(KEY_CUSTOM_API_ID, customApiId)
                    .putString(KEY_CUSTOM_API_HASH, customApiHash)
                    .apply();
        }
        applyCustomApiToBuildVars();
    }

    public static synchronized void setCustomBackendDc(Context ctx, int dcId, String ip, int port) {
        ensureLoaded();
        customDcId = Math.max(0, dcId);
        customDcIp = ip != null ? ip.trim() : "";
        customDcPort = port > 0 ? port : 443;
        SharedPreferences p = getPrefs(ctx);
        if (p != null) {
            p.edit()
                    .putInt(KEY_CUSTOM_DC_ID, customDcId)
                    .putString(KEY_CUSTOM_DC_IP, customDcIp)
                    .putInt(KEY_CUSTOM_DC_PORT, customDcPort)
                    .apply();
        }
    }

    public static void applyCustomBackendDcTo(org.telegram.tgnet.ConnectionsManager cm) {
        try {
            ensureLoaded();
            if (cm != null && customDcId > 0 && !android.text.TextUtils.isEmpty(customDcIp)) {
                cm.applyDatacenterAddress(customDcId, customDcIp, customDcPort > 0 ? customDcPort : 443);
            }
        } catch (Throwable ignore) {
        }
    }

    public static void ensureLoaded() {
        if (!loaded) {
            load(ApplicationLoader.applicationContext);
        }
    }

    public static void applyNameOrder() {
        ensureLoaded();
        org.telegram.messenger.LocaleController.nameDisplayOrder = nameOrder;
    }

    public static synchronized void setInt(String key, int value) {
        ensureLoaded();
        int clamped = value;
        if (KEY_MAX_ACTIVE_SLOTS.equals(key)) {
            clamped = Math.max(1, Math.min(2, value));
        } else if (KEY_MINIAPP_PLATFORM_MODE.equals(key)) {
            clamped = Math.max(0, Math.min(3, value));
        } else if (KEY_DOUBLE_TAP_ACTION.equals(key)) {
            clamped = Math.max(0, Math.min(7, value));
        } else if (KEY_CHAT_ID_MODE.equals(key)) {
            clamped = Math.max(0, Math.min(2, value));
        } else if (KEY_TRANSLATOR_PROVIDER.equals(key)) {
            clamped = Math.max(0, Math.min(AuraTranslator.PROVIDER_NAMES.length - 1, value));
        } else if (KEY_TRANSLATOR_TYPE.equals(key)) {
            clamped = Math.max(0, Math.min(1, value));
        } else if (KEY_NAME_ORDER.equals(key)) {
            clamped = Math.max(1, Math.min(2, value));
        }
        SharedPreferences p = getPrefs(null);
        if (p != null) {
            p.edit().putInt(key, clamped).apply();
        }
        switch (key) {
            case KEY_MAX_ACTIVE_SLOTS:
                maxActiveSlots = clamped;
                break;
            case KEY_PER_ACCOUNT_CACHE_MB:
                perAccountCacheLimitMb = clamped;
                break;
            case KEY_GLOBAL_CACHE_MB:
                globalCacheLimitMb = clamped;
                break;
            case KEY_AUTO_CLEAN_MAX_AGE_DAYS:
                autoCleanMaxAgeDays = clamped;
                break;
            case KEY_TRANSLATOR_TYPE:
                translatorType = clamped;
                break;
            case KEY_TRANSLATOR_PROVIDER:
                translatorProvider = clamped;
                break;
            case KEY_NAME_ORDER:
                nameOrder = clamped;
                org.telegram.messenger.LocaleController.nameDisplayOrder = clamped;
                break;
            case KEY_CHAT_ID_MODE:
                chatIdDisplayMode = clamped;
                showIdAndDc = clamped > 0;
                if (p != null) p.edit().putBoolean(KEY_SHOW_ID_AND_DC, showIdAndDc).apply();
                break;
            case KEY_DOUBLE_TAP_ACTION:
                doubleTapAction = clamped;
                break;
            case KEY_MINIAPP_PLATFORM_MODE:
                miniAppPlatformMode = clamped;
                break;
        }
        if (!suppressAutoSync) {
            AuraFirebaseCloud.scheduleAutoSyncSettings(ApplicationLoader.applicationContext);
        }
    }

    public static synchronized void setString(String key, String value) {
        ensureLoaded();
        SharedPreferences p = getPrefs(null);
        if (p != null) {
            p.edit().putString(key, value).apply();
        }
        if (KEY_TRANSLATOR_TARGET_LANG.equals(key)) {
            translatorTargetLang = value;
        } else if (KEY_TRANSLATOR_DO_NOT_TRANSLATE.equals(key)) {
            translatorDoNotTranslate = value;
        } else if (KEY_CHAT_SPAM_KEYWORDS.equals(key)) {
            chatSpamKeywords = value != null ? value : "";
            rebuildSpamFilterCache();
        } else if (KEY_OUTGOING_TRANSLATE_LANG.equals(key)) {
            outgoingTranslateLang = (value != null && !value.trim().isEmpty()) ? value.trim() : "en";
        }
        if (!suppressAutoSync) {
            AuraFirebaseCloud.scheduleAutoSyncSettings(ApplicationLoader.applicationContext);
        }
    }

    public static synchronized void setBoolean(String key, boolean value) {
        ensureLoaded();
        SharedPreferences p = getPrefs(null);
        if (p != null) {
            p.edit().putBoolean(key, value).apply();
        }
        switch (key) {
            case KEY_AUTO_CLEAN_ON_SWITCH:
                autoCleanOnSwitch = value;
                break;
            case KEY_LOW_RAM_MODE:
                lowRamMode = value;
                break;
            case KEY_BLOCK_SPONSORED_ADS:
                blockSponsoredAds = value;
                break;
            case KEY_HIDE_PREMIUM_UPSELLS:
                hidePremiumUpsells = value;
                break;
            case KEY_GHOST_READ_MODE:
                ghostReadMode = value;
                break;
            case KEY_HIDE_TYPING_STATUS:
                hideTypingStatus = value;
                break;
            case KEY_ANONYMOUS_STORIES:
                anonymousStories = value;
                break;
            case KEY_KEEP_DELETED_MESSAGES:
                keepDeletedMessages = value;
                break;
            case KEY_DOWNLOAD_SPEED_BOOST:
                downloadSpeedBoost = value;
                break;
            case KEY_FREE_TRANSLATION:
                freeTranslation = value;
                break;
            case KEY_FORCE_LIGHT_THEME:
                forceLightTheme = value;
                break;
            case KEY_CONFIRM_BEFORE_CALLS:
                confirmBeforeCalls = value;
                break;
            case KEY_HIDE_PHONE_NUMBER:
                hidePhoneNumber = value;
                break;
            case KEY_SHOW_ID_AND_DC:
                showIdAndDc = value;
                chatIdDisplayMode = value ? Math.max(1, chatIdDisplayMode) : 0;
                if (p != null) p.edit().putInt(KEY_CHAT_ID_MODE, chatIdDisplayMode).apply();
                break;
            case KEY_HIDE_STORIES_BAR:
                hideStoriesBar = value;
                break;
            case KEY_DISABLE_ATTACH_CAMERA:
                disableAttachCamera = value;
                break;
            case KEY_DISABLE_NEXT_CHANNEL:
                disableNextChannelSwipe = value;
                break;
            case KEY_EXACT_TIMESTAMPS:
                exactTimestampsSeconds = value;
                break;
            case KEY_DISABLE_TRENDING_STICKERS:
                disableTrendingStickers = value;
                break;
            case KEY_SKIP_UNDO_DELAY:
                skipUndoDelay = value;
                break;
            case KEY_TRANSLATOR_WITH_ORIGINAL:
                translatorWithOriginal = value;
                break;
            case KEY_TRANSLATOR_AUTO:
                translatorAutoTranslate = value;
                break;
            case KEY_PREFER_IPV6:
                preferIpv6 = value;
                break;
            case KEY_SILENCE_NON_CONTACTS:
                silenceNonContacts = value;
                break;
            case KEY_KEEP_EDIT_HISTORY:
                keepEditHistory = value;
                break;
            case KEY_FORWARD_NO_QUOTE:
                forwardNoQuote = value;
                break;
            case KEY_HIDE_JOIN_LEAVE:
                hideJoinLeaveMessages = value;
                break;
            case KEY_HIDE_BLOCKED_MSGS:
                hideBlockedMessages = value;
                break;
            case KEY_OPEN_ARCHIVE_PULLDOWN:
                openArchiveOnPulldown = value;
                break;
            case KEY_DISABLE_AUTOPLAY_MEDIA:
                disableAutoPlayMedia = value;
                break;
            case KEY_SHOW_AI_BOTTOM_TAB:
                showAiBottomTab = value;
                break;
            case KEY_UNLOCK_LOCAL_STT:
                unlockLocalStt = value;
                break;
            case KEY_ALLOW_SAVE_RESTRICTED:
                allowSaveRestrictedMedia = value;
                break;
            case KEY_TRIM_SLEEPING_DB:
                trimSleepingDb = value;
                break;
            case KEY_AUTO_CLEAN_WEBVIEW:
                autoCleanWebView = value;
                break;
            case KEY_SKIP_MINIAPP_CLOSE_CONFIRM:
                skipMiniAppCloseConfirm = value;
                break;
            case KEY_MINIAPP_BG_KEEP_ALIVE:
                miniAppBackgroundKeepAlive = value;
                if (!value) {
                    AuraBackgroundService.clearAllMiniApps(ApplicationLoader.applicationContext);
                }
                break;
            case KEY_MINIAPP_MUTE_AUDIO:
                miniAppMuteAudio = value;
                break;
            case KEY_DISABLE_HEAVY_ANIMATIONS:
                disableHeavyAnimations = value;
                break;
            case KEY_DISABLE_AUTO_CONTACT_SYNC:
                disableAutoContactSync = value;
                if (value) {
                    try {
                        for (int s = 0; s < Math.min(2, org.telegram.messenger.UserConfig.MAX_ACCOUNT_COUNT); s++) {
                            org.telegram.messenger.UserConfig uc = org.telegram.messenger.UserConfig.getInstance(s);
                            if (uc != null && uc.syncContacts) {
                                uc.syncContacts = false;
                                uc.saveConfig(false);
                            }
                        }
                    } catch (Throwable ignore) {
                    }
                }
                break;
            case KEY_HIDE_KEYBOARD_ON_SCROLL:
                hideKeyboardOnScroll = value;
                break;
            case KEY_CONFIRM_SEND_STICKER:
                confirmSendSticker = value;
                break;
        }
        if (!suppressAutoSync) {
            AuraFirebaseCloud.scheduleAutoSyncSettings(ApplicationLoader.applicationContext);
        }
    }

    public static long getLastAutoCleanMs(Context ctx) {
        SharedPreferences p = getPrefs(ctx);
        return p != null ? p.getLong(KEY_LAST_AUTO_CLEAN_MS, 0L) : 0L;
    }

    public static synchronized void recordCleanup(Context ctx, long freedBytes) {
        SharedPreferences p = getPrefs(ctx);
        if (p != null) {
            long prev = p.getLong(KEY_TOTAL_CLEANED_BYTES, 0L);
            p.edit()
                .putLong(KEY_TOTAL_CLEANED_BYTES, prev + Math.max(0L, freedBytes))
                .apply();
        }
    }

    public static synchronized void recordAutoCleanup(Context ctx, long freedBytes) {
        SharedPreferences p = getPrefs(ctx);
        if (p != null) {
            long prev = p.getLong(KEY_TOTAL_CLEANED_BYTES, 0L);
            p.edit()
                .putLong(KEY_LAST_AUTO_CLEAN_MS, System.currentTimeMillis())
                .putLong(KEY_TOTAL_CLEANED_BYTES, prev + Math.max(0L, freedBytes))
                .apply();
        }
    }

    public static long getTotalCleanedBytes(Context ctx) {
        SharedPreferences p = getPrefs(ctx);
        return p != null ? p.getLong(KEY_TOTAL_CLEANED_BYTES, 0L) : 0L;
    }

    private static synchronized void rebuildSpamFilterCache() {
        String raw = chatSpamKeywords != null ? chatSpamKeywords : "";
        if (raw.equals(cachedSpamSource)) return;
        java.util.List<String> lits = new java.util.ArrayList<>();
        java.util.List<java.util.regex.Pattern> pats = new java.util.ArrayList<>();
        for (String token : raw.split("[\\r\\n,]+")) {
            String t = token != null ? token.trim() : "";
            if (t.isEmpty()) continue;
            if (t.length() >= 3 && t.startsWith("/") && t.endsWith("/")) {
                String body = t.substring(1, t.length() - 1);
                try {
                    pats.add(java.util.regex.Pattern.compile(body, java.util.regex.Pattern.CASE_INSENSITIVE | java.util.regex.Pattern.UNICODE_CASE));
                } catch (Throwable ignore) {
                    lits.add(t.toLowerCase(java.util.Locale.US));
                }
            } else {
                lits.add(t.toLowerCase(java.util.Locale.US));
            }
        }
        cachedSpamLiterals = lits;
        cachedSpamPatterns = pats;
        cachedSpamSource = raw;
    }

    public static int getSpamFilterRuleCount() {
        ensureLoaded();
        if (cachedSpamSource == null || !cachedSpamSource.equals(chatSpamKeywords)) {
            rebuildSpamFilterCache();
        }
        return cachedSpamLiterals.size() + cachedSpamPatterns.size();
    }

    public static boolean shouldFilterMessage(org.telegram.messenger.MessageObject obj) {
        if (obj == null || obj.isOut()) return false;
        String raw = chatSpamKeywords;
        if (raw == null || raw.trim().isEmpty()) return false;
        if (cachedSpamSource == null || !cachedSpamSource.equals(raw)) {
            rebuildSpamFilterCache();
        }
        if (cachedSpamLiterals.isEmpty() && cachedSpamPatterns.isEmpty()) return false;
        StringBuilder haystack = new StringBuilder();
        if (obj.messageOwner != null && obj.messageOwner.message != null) {
            haystack.append(obj.messageOwner.message);
        }
        if (obj.caption != null) {
            if (haystack.length() > 0) haystack.append('\n');
            haystack.append(obj.caption);
        }
        if (haystack.length() == 0) return false;
        String text = haystack.toString();
        String lower = text.toLowerCase(java.util.Locale.US);
        for (String lit : cachedSpamLiterals) {
            if (lower.contains(lit)) return true;
        }
        for (java.util.regex.Pattern pat : cachedSpamPatterns) {
            try {
                if (pat.matcher(text).find()) return true;
            } catch (Throwable ignore) {
            }
        }
        return false;
    }
}
