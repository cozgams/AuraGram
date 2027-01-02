#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WORK_DIR="${WORK_DIR:-$ROOT_DIR/.build_work}"
SRC_DIR="$WORK_DIR/src"
OUT_DIR="${OUT_DIR:-$ROOT_DIR/dist}"

mkdir -p "$WORK_DIR" "$OUT_DIR"

echo "==> 1. Downloading pinned official Telegram 13.4.6 (7421) native engine libraries..."
# telegram.org/dl/android/apk moved to Telegram 13.5.0 (whose libtmessages.49.so breaks JNI_OnLoad
# against pinned 13.4.6 Java source), so pin to the verified 13.4.6 (7421) release archive.
PINNED_TG_13_4_6_URL="https://github.com/cozgams/AuraGram/releases/download/v13.4.6-auragram-ci-165/AuraGram-v13.4.6-personal.apk"
TG_SO_SHA_OK=0
if [ -s "$WORK_DIR/official-telegram.apk" ]; then
  if unzip -t "$WORK_DIR/official-telegram.apk" "lib/arm64-v8a/libtmessages.49.so" "lib/arm64-v8a/libtwidget.so" "lib/armeabi-v7a/libtmessages.49.so" "lib/armeabi-v7a/libtwidget.so" >/dev/null 2>&1; then
    echo "    Reusing cached official-telegram.apk"
    TG_SO_SHA_OK=1
  else
    rm -f "$WORK_DIR/official-telegram.apk"
  fi
fi
if [ "$TG_SO_SHA_OK" -eq 0 ]; then
  curl -fsSL --retry 3 --retry-delay 5 --connect-timeout 20 --max-time 300 -o "$WORK_DIR/official-telegram.apk" "${OFFICIAL_TELEGRAM_APK_URL:-$PINNED_TG_13_4_6_URL}"
fi

echo "==> 2. Checking out pinned official Telegram 13.4.6 source code..."
export GIT_HTTP_LOW_SPEED_LIMIT=1000
export GIT_HTTP_LOW_SPEED_TIME=45
if [ ! -d "$SRC_DIR/.git" ]; then
  mkdir -p "$SRC_DIR"
  (
    cd "$SRC_DIR"
    git init
    git remote add origin https://github.com/TelegramMessenger/Telegram-Android.git
    for attempt in 1 2 3; do
      if git fetch --depth 1 origin 4a0740dc2a41e53bbb563eee9dafdcf3999bb8d7; then
        break
      fi
      echo "git fetch attempt $attempt failed, retrying..." >&2
      [ "$attempt" -eq 3 ] && exit 1
      sleep 5
    done
    git checkout FETCH_HEAD
    for attempt in 1 2 3; do
      if git submodule update --init --depth 1 TMessagesProj_Modules/jlatexmath TMessagesProj_Modules/media; then
        break
      fi
      echo "git submodule attempt $attempt failed, cleaning and retrying..." >&2
      rm -rf TMessagesProj_Modules/jlatexmath TMessagesProj_Modules/media .git/modules/TMessagesProj_Modules
      [ "$attempt" -eq 3 ] && exit 1
      sleep 5
    done
  )
else
  (cd "$SRC_DIR" && git reset --hard FETCH_HEAD && git clean -fd)
fi

echo "==> 3. Extracting official native libraries (arm64-v8a & armeabi-v7a)..."
mkdir -p "$SRC_DIR/TMessagesProj/src/main/jniLibs/arm64-v8a" "$SRC_DIR/TMessagesProj/src/main/jniLibs/armeabi-v7a"
unzip -j -o "$WORK_DIR/official-telegram.apk" "lib/arm64-v8a/libtmessages.49.so" "lib/arm64-v8a/libtwidget.so" -d "$SRC_DIR/TMessagesProj/src/main/jniLibs/arm64-v8a/"
unzip -j -o "$WORK_DIR/official-telegram.apk" "lib/armeabi-v7a/libtmessages.49.so" "lib/armeabi-v7a/libtwidget.so" -d "$SRC_DIR/TMessagesProj/src/main/jniLibs/armeabi-v7a/"
for so_path in \
  "$SRC_DIR/TMessagesProj/src/main/jniLibs/arm64-v8a/libtmessages.49.so" \
  "$SRC_DIR/TMessagesProj/src/main/jniLibs/arm64-v8a/libtwidget.so" \
  "$SRC_DIR/TMessagesProj/src/main/jniLibs/armeabi-v7a/libtmessages.49.so" \
  "$SRC_DIR/TMessagesProj/src/main/jniLibs/armeabi-v7a/libtwidget.so"; do
  test -s "$so_path" || { echo "ERROR: Missing or empty native library: $so_path" >&2; exit 1; }
done
echo "==> 3b. Verifying SHA-256 of pinned official Telegram 13.4.6 (7421) native libraries..."
sha256sum -c << EOF
cd194adb9e4035b41155fe96f6cf44076590b49ef7abaa9b2763bcecde64c58a  $SRC_DIR/TMessagesProj/src/main/jniLibs/arm64-v8a/libtmessages.49.so
5e7ef818d90d1e3210dfb27ec66eaa1141a27991ace395e15265d983b82c9b80  $SRC_DIR/TMessagesProj/src/main/jniLibs/arm64-v8a/libtwidget.so
54e9425264a01d9b2d278502345ee8ac7299cfb1975a5a17f41e7724926a564d  $SRC_DIR/TMessagesProj/src/main/jniLibs/armeabi-v7a/libtmessages.49.so
5fdb6da69ae66ffe9ffd456801efce34dea6e7b25fd5b2459a3396062b70fb98  $SRC_DIR/TMessagesProj/src/main/jniLibs/armeabi-v7a/libtwidget.so
EOF

echo "==> 4. Applying AuraGram official-source patch and overlay..."
(cd "$SRC_DIR" && git apply --whitespace=nowarn "$ROOT_DIR/patches/telegram-13.4.6-auragram.patch")

python3 - "$SRC_DIR" << 'PY'
import os, sys
src = sys.argv[1]

# 1. Respect official Telegram 13.4.6 server flags natively for Stars, Gifts, Business, AI Compose & Premium
mc = os.path.join(src, "TMessagesProj/src/main/java/org/telegram/messenger/MessagesController.java")

# 2. Brand IntroActivity welcome screen as AuraGram, hide dark-mode moon, add Account Vault button
ia = os.path.join(src, "TMessagesProj/src/main/java/org/telegram/ui/IntroActivity.java")
with open(ia, "r", encoding="utf-8") as f:
    s = f.read()
old_logo = """        logoDrawable = context.getResources().getDrawable(R.drawable.telegram_logo).mutate();
        logoDrawable.setBounds(0, dp(8.666f), dp(115), dp(35));
        SpannableStringBuilder ssb = new SpannableStringBuilder(LocaleController.getString(R.string.Page1Title));
        ssb.setSpan(new ImageSpan(logoDrawable), 0, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        titles[0] = ssb;"""
new_logo = """        logoDrawable = context.getResources().getDrawable(R.drawable.telegram_logo).mutate();
        titles[0] = "AuraGram";"""
assert old_logo in s, "IntroActivity logo hook not found"
s = s.replace(old_logo, new_logo, 1)

old_theme = """        frameContainerView.addView(themeFrameLayout, LayoutHelper.createFrame(64, 64, Gravity.TOP | Gravity.RIGHT, 0, themeMargin, themeMargin, 0));"""
new_theme = """        frameContainerView.addView(themeFrameLayout, LayoutHelper.createFrame(64, 64, Gravity.TOP | Gravity.RIGHT, 0, themeMargin, themeMargin, 0));
        if (org.auragram.AuraConfig.forceLightTheme) {
            themeFrameLayout.setVisibility(View.GONE);
        }"""
assert old_theme in s, "IntroActivity theme hook not found"
s = s.replace(old_theme, new_theme, 1)

with open(ia, "w", encoding="utf-8") as f:
    f.write(s)

# 3. Wire AuraTranslator + independent Auto/Context translation flags + Inline translation + Heavy Animations toggle
tc = os.path.join(src, "TMessagesProj/src/main/java/org/telegram/messenger/TranslateController.java")
with open(tc, "r", encoding="utf-8") as f:
    s = f.read()
old_tc_chat = """    public boolean isChatTranslateEnabled() {
        if (!getMessagesController().isTranslationsAutoEnabled()) {"""
new_tc_chat = """    public boolean isChatTranslateEnabled() {
        if (!org.auragram.AuraConfig.translatorAutoTranslate) {
            return false;
        }
        if (!org.auragram.AuraConfig.freeTranslation && !getMessagesController().isTranslationsAutoEnabled()) {"""
assert old_tc_chat in s, "TranslateController isChatTranslateEnabled hook not found"
s = s.replace(old_tc_chat, new_tc_chat, 1)

old_tc_ctx = """    public boolean isContextTranslateEnabled() {
        if (!getMessagesController().isTranslationsManualEnabled()) {"""
new_tc_ctx = """    public boolean isContextTranslateEnabled() {
        if (org.auragram.AuraConfig.freeTranslation) {
            return true;
        }
        if (!getMessagesController().isTranslationsManualEnabled()) {"""
assert old_tc_ctx in s, "TranslateController isContextTranslateEnabled hook not found"
s = s.replace(old_tc_ctx, new_tc_ctx, 1)

# 3a. Unlock FREE whole-chat real-time auto-translation via AuraTranslator (direct route + Saved Messages + target language!)
old_tc_istr = """    public static boolean isTranslatable(MessageObject messageObject) {
        return (
            messageObject != null &&
            messageObject.messageOwner != null &&
            !messageObject.isOutOwner() &&"""
new_tc_istr = """    public static boolean isTranslatable(MessageObject messageObject) {
        return (
            messageObject != null &&
            messageObject.messageOwner != null &&
            (!messageObject.isOutOwner() || (org.auragram.AuraConfig.freeTranslation && messageObject.getDialogId() == UserConfig.getInstance(messageObject.currentAccount).getClientUserId())) &&"""
assert old_tc_istr in s, "TranslateController isTranslatable Saved Messages hook not found"
s = s.replace(old_tc_istr, new_tc_istr, 1)

old_tc_dlg = """        return (
            translatableDialogs.contains(dialogId) &&
            isFeatureAvailable(dialogId) &&
            !DialogObject.isEncryptedDialog(dialogId) &&
            getUserConfig().getClientUserId() != dialogId
            /* DialogObject.isChatDialog(dialogId) &&*/
        );"""
new_tc_dlg = """        return (
            translatableDialogs.contains(dialogId) &&
            isFeatureAvailable(dialogId) &&
            !DialogObject.isEncryptedDialog(dialogId) &&
            (org.auragram.AuraConfig.freeTranslation || getUserConfig().getClientUserId() != dialogId)
            /* DialogObject.isChatDialog(dialogId) &&*/
        );"""
assert old_tc_dlg in s, "TranslateController isDialogTranslatable hook not found"
s = s.replace(old_tc_dlg, new_tc_dlg, 1)

old_tc_to = """        String lang = translateDialogLanguage.get(dialogId);
        if (lang == null) {
            lang = TranslateAlert2.getToLanguage();"""
new_tc_to = """        String lang = translateDialogLanguage.get(dialogId);
        if (lang == null) {
            if (org.auragram.AuraConfig.freeTranslation && org.auragram.AuraConfig.translatorTargetLang != null && !org.auragram.AuraConfig.translatorTargetLang.isEmpty() && !"app".equals(org.auragram.AuraConfig.translatorTargetLang)) {
                lang = org.auragram.AuraConfig.translatorTargetLang;
            } else {
                lang = TranslateAlert2.getToLanguage();
            }"""
assert old_tc_to in s, "TranslateController getDialogTranslateTo hook not found"
s = s.replace(old_tc_to, new_tc_to, 1)

old_tc_route = """                final String method = getMessagesController().config.translationsAutoEnabled.get();
                if ("alternative".equals(method) || "system".equals(method)) {"""
new_tc_route = """                final String method = getMessagesController().config.translationsAutoEnabled.get();
                if ((org.auragram.AuraConfig.freeTranslation && org.auragram.AuraConfig.translatorProvider != org.auragram.AuraTranslator.PROVIDER_TELEGRAM) || "alternative".equals(method) || "system".equals(method)) {"""
assert old_tc_route in s, "TranslateController alternativeTranslate route hook not found"
s = s.replace(old_tc_route, new_tc_route, 1)

old_tc_restr = """    private boolean isLanguageRestricted(String lng) {"""
new_tc_restr = """    private boolean isLanguageRestricted(String lng) {
        if (org.auragram.AuraConfig.freeTranslation) {
            if ("none".equalsIgnoreCase(org.auragram.AuraConfig.translatorDoNotTranslate)) {
                return false;
            }
            return org.auragram.AuraTranslator.isDoNotTranslateLanguage(lng);
        }"""
assert old_tc_restr in s, "TranslateController isLanguageRestricted hook not found"
s = s.replace(old_tc_restr, new_tc_restr, 1)
with open(tc, "w", encoding="utf-8") as f:
    f.write(s)

# 3b. Replace heavy ML Kit TFLite LanguageDetector with zero-RAM pure-Java AuraTranslator.detectLanguageFast()
# (fixes ARM64 ndk_translation SIGABRT crash on message tap & saves ~20 MB RAM on 4 GB phones!)
ld = os.path.join(src, "TMessagesProj/src/main/java/org/telegram/messenger/LanguageDetector.java")
with open(ld, "r", encoding="utf-8") as f:
    s = f.read()
old_ld = """    public static void detectLanguage(String text, StringCallback onSuccess, ExceptionCallback onFail, boolean initializeFirst) {
        try {"""
new_ld = """    public static void detectLanguage(String text, StringCallback onSuccess, ExceptionCallback onFail, boolean initializeFirst) {
        if (org.auragram.AuraTranslator.shouldUseFastDetector()) {
            final String fastLang = org.auragram.AuraTranslator.detectLanguageFast(text);
            AndroidUtilities.runOnUIThread(() -> {
                if (onSuccess != null) {
                    onSuccess.run(fastLang);
                }
            });
            return;
        }
        try {"""
assert old_ld in s, "LanguageDetector detectLanguage hook not found"
with open(ld, "w", encoding="utf-8") as f:
    f.write(s.replace(old_ld, new_ld, 1))

mo = os.path.join(src, "TMessagesProj/src/main/java/org/telegram/messenger/MessageObject.java")
with open(mo, "r", encoding="utf-8") as f:
    s = f.read()
old_mo = """            messageOwner != null &&
            TranslateController.isTranslatable(this) &&
            translateController.isTranslatingDialog(getDialogId()) &&
            !translateController.isTranslateDialogHidden(getDialogId()) &&
            (translatedText != null || messageOwner.translatedPoll != null || messageOwner.translatedRichMessage != null) &&
            TextUtils.equals(translateController.getDialogTranslateTo(getDialogId()), messageOwner.translatedToLanguage)"""
new_mo = """            messageOwner != null && (
            (org.auragram.AuraChatTools.isInlineTranslated(this) && translatedText != null) || (
            TranslateController.isTranslatable(this) &&
            translateController.isTranslatingDialog(getDialogId()) &&
            !translateController.isTranslateDialogHidden(getDialogId()) &&
            (translatedText != null || messageOwner.translatedPoll != null || messageOwner.translatedRichMessage != null) &&
            TextUtils.equals(translateController.getDialogTranslateTo(getDialogId()), messageOwner.translatedToLanguage)))"""
assert old_mo in s, "MessageObject updateTranslation hook not found"
with open(mo, "w", encoding="utf-8") as f:
    f.write(s.replace(old_mo, new_mo, 1))

lm = os.path.join(src, "TMessagesProj/src/main/java/org/telegram/messenger/LiteMode.java")
with open(lm, "r", encoding="utf-8") as f:
    s = f.read()
old_lm = """    public static boolean isEnabled(int flag) {
        if (flag == FLAG_CHAT_FORUM_TWOCOLUMN && AndroidUtilities.isTablet()) {"""
new_lm = """    public static boolean isEnabled(int flag) {
        if (org.auragram.AuraConfig.disableHeavyAnimations && (flag & (FLAGS_ANIMATED_STICKERS | FLAGS_ANIMATED_EMOJI | FLAG_PARTICLES | FLAG_CHAT_THANOS | FLAG_CHAT_BACKGROUND)) != 0) {
            return false;
        }
        if (flag == FLAG_CHAT_FORUM_TWOCOLUMN && AndroidUtilities.isTablet()) {"""
assert old_lm in s, "LiteMode isEnabled hook not found"
with open(lm, "w", encoding="utf-8") as f:
    f.write(s.replace(old_lm, new_lm, 1))

ta = os.path.join(src, "TMessagesProj/src/main/java/org/telegram/ui/Components/TranslateAlert2.java")
with open(ta, "r", encoding="utf-8") as f:
    s = f.read()
old_ta = """    public void translate() {
        if (reqId != null) {
            ConnectionsManager.getInstance(currentAccount).cancelRequest(reqId, true);
            reqId = null;
        }

        final String method = MessagesController.getInstance(currentAccount).config.translationsManualEnabled.get();"""
new_ta = """    public void translate() {
        if (reqId != null) {
            ConnectionsManager.getInstance(currentAccount).cancelRequest(reqId, true);
            reqId = null;
        }
        if (org.auragram.AuraConfig.freeTranslation && org.auragram.AuraConfig.translatorProvider != org.auragram.AuraTranslator.PROVIDER_TELEGRAM) {
            translateAlt();
            return;
        }

        final String method = MessagesController.getInstance(currentAccount).config.translationsManualEnabled.get();"""
assert old_ta in s, "TranslateAlert2 translate hook not found"
s = s.replace(old_ta, new_ta, 1)

old_ta_alt = """    public static void alternativeTranslate(String text, String fromLng, String toLng, Utilities.Callback2<String, Boolean> done) {
        if (done == null) return;"""
new_ta_alt = """    public static void alternativeTranslate(String text, String fromLng, String toLng, Utilities.Callback2<String, Boolean> done) {
        if (done == null) return;
        if (org.auragram.AuraConfig.freeTranslation && org.auragram.AuraConfig.translatorProvider != org.auragram.AuraTranslator.PROVIDER_TELEGRAM) {
            org.auragram.AuraTranslator.translate(text, fromLng, toLng, done);
            return;
        }"""
assert old_ta_alt in s, "TranslateAlert2 alt hook not found"
with open(ta, "w", encoding="utf-8") as f:
    f.write(s.replace(old_ta_alt, new_ta_alt, 1))

# 4. Wire Bot API (-100...) vs Telegram API ID format in ProfileActivity
pa = os.path.join(src, "TMessagesProj/src/main/java/org/telegram/ui/ProfileActivity.java")
with open(pa, "r", encoding="utf-8") as f:
    s = f.read()
old_pa = """                if (org.auragram.AuraConfig.showIdAndDc && chat != null) {
                    StringBuilder idDc = new StringBuilder(profileStatusString != null ? profileStatusString : "");
                    if (idDc.length() > 0) idDc.append(" · ");
                    idDc.append("ID ").append(chat.id);"""
new_pa = """                if (org.auragram.AuraConfig.chatIdDisplayMode > 0 && chat != null) {
                    StringBuilder idDc = new StringBuilder(profileStatusString != null ? profileStatusString : "");
                    if (idDc.length() > 0) idDc.append(" · ");
                    String formattedId = org.auragram.AuraConfig.chatIdDisplayMode == 2
                        ? (ChatObject.isChannel(chat) ? "-100" + chat.id : "-" + chat.id)
                        : String.valueOf(chat.id);
                    idDc.append("ID ").append(formattedId);"""
assert old_pa in s, "ProfileActivity Bot API ID hook not found"
with open(pa, "w", encoding="utf-8") as f:
    f.write(s.replace(old_pa, new_pa, 1))

# 5. Wire Prefer IPv6 and persisted Custom Backend DC in ConnectionsManager (after native_init)
cm = os.path.join(src, "TMessagesProj/src/main/java/org/telegram/tgnet/ConnectionsManager.java")
with open(cm, "r", encoding="utf-8") as f:
    s = f.read()
old_cm = '        forceTryIpV6 = mainPreferences.getBoolean("forceTryIpV6", false);'
new_cm = '        forceTryIpV6 = org.auragram.AuraConfig.preferIpv6 || mainPreferences.getBoolean("forceTryIpV6", false);'
assert old_cm in s, "ConnectionsManager IPv6 hook not found"
s = s.replace(old_cm, new_cm, 1)
old_cm_init = 'SharedConfig.measureDevicePerformanceClass());\n        checkConnection();'
new_cm_init = '''SharedConfig.measureDevicePerformanceClass());
        try { org.auragram.AuraConfig.applyCustomBackendDcTo(this); } catch (Throwable ignore) {}
        checkConnection();'''
assert old_cm_init in s, "ConnectionsManager init Custom DC hook not found"
with open(cm, "w", encoding="utf-8") as f:
    f.write(s.replace(old_cm_init, new_cm_init, 1))

# 6. Integrate AuraGram Settings cleanly in SettingsActivity (exact Nekogram 13.4.6 slot below Language) + clean Shortcuts card
sa = os.path.join(src, "TMessagesProj/src/main/java/org/telegram/ui/SettingsActivity.java")
with open(sa, "r", encoding="utf-8") as f:
    s = f.read()

# Replace top AuraGram hub block in SettingsActivity with sleek iMe/Telegraph-style Quick Accounts card
old_top_block = '''        // AuraGram Personal Hub (native Telegram cells, zero emojis)
        items.add(UItem.asHeader("AuraGram"));
        int vaultTotal = org.auragram.AuraVaultManager.loadAccounts(getParentActivity() != null ? getParentActivity() : ApplicationLoader.applicationContext).size();
        items.add(SettingCell.Factory.of(901, IconBackgroundColors.BLUE.top, IconBackgroundColors.BLUE.bottom, R.drawable.settings_account, "Account Vault", vaultTotal + " accounts · max " + org.auragram.AuraConfig.maxActiveSlots + " active in RAM"));
        items.add(SettingCell.Factory.of(902, IconBackgroundColors.CYAN.top, IconBackgroundColors.CYAN.bottom, R.drawable.settings_data, "Cache & Auto-Clean", "Separate per-account cache · Auto-cleanup active"));
        items.add(SettingCell.Factory.of(903, IconBackgroundColors.GREEN.top, IconBackgroundColors.GREEN.bottom, R.drawable.settings_power, "AuraGram Settings", "Low-RAM 4/64 mode, Ad-Free, Privacy & Free Tools"));
        items.add(UItem.asShadow(null));'''
new_top_block = '''        if (getParentActivity() != null) {
            items.add(UItem.asCustomShadow(org.auragram.AuraUiHelper.createSettingsAccountsCard(
                    getParentActivity(),
                    () -> presentSettingFragment(new org.auragram.AuraAccountVaultActivity()),
                    () -> {
                        int openSlot = -1;
                        for (int sIdx = 0; sIdx < org.auragram.AuraConfig.maxActiveSlots; sIdx++) {
                            if (!org.telegram.messenger.UserConfig.getInstance(sIdx).isClientActivated()) {
                                openSlot = sIdx;
                                break;
                            }
                        }
                        if (openSlot >= 0) {
                            presentSettingFragment(new org.telegram.ui.LoginActivity(openSlot));
                        } else {
                            presentSettingFragment(new org.auragram.AuraAccountVaultActivity(true));
                        }
                    }
            )));
        }'''
assert old_top_block in s, "SettingsActivity old top AuraGram block not found"
s = s.replace(old_top_block, new_top_block, 1)

# Hide duplicate upstream Accounts card when AuraGram Quick Accounts card is shown
old_sa_accts = "        if (accountNumbers.size() > 0) {"
new_sa_accts = "        if (getParentActivity() == null && accountNumbers.size() > 0) {"
assert old_sa_accts in s, "SettingsActivity upstream accountNumbers block not found"
s = s.replace(old_sa_accts, new_sa_accts, 1)

# Insert clean standalone AuraGram Settings + Account Vault card right below Language (exact Neko Settings position!)
anchor_lang = '''        items.add(SettingCell.Factory.of(10, IconBackgroundColors.PURPLE.top, IconBackgroundColors.PURPLE.bottom, R.drawable.settings_language, getString(R.string.SettingsLanguage), LocaleController.getCurrentLanguageName()));

        items.add(UItem.asShadow(null));'''
new_after_lang = '''        items.add(SettingCell.Factory.of(10, IconBackgroundColors.PURPLE.top, IconBackgroundColors.PURPLE.bottom, R.drawable.settings_language, getString(R.string.SettingsLanguage), LocaleController.getCurrentLanguageName()));

        items.add(UItem.asShadow(null));

        int vaultTotal = org.auragram.AuraVaultManager.loadAccounts(getParentActivity() != null ? getParentActivity() : ApplicationLoader.applicationContext).size();
        items.add(SettingCell.Factory.of(903, 0xFF4F85F6, 0xFF1569CF, R.drawable.aura_ic_general, "AuraGram Settings"));
        items.add(SettingCell.Factory.of(904, 0xFF8B5CF6, 0xFF6366F1, R.drawable.aura_ic_ai, "Aura AI Settings"));
        items.add(SettingCell.Factory.of(901, IconBackgroundColors.CYAN.top, IconBackgroundColors.CYAN.bottom, R.drawable.aura_ic_vault, "Account Vault", null, vaultTotal > 0 ? String.valueOf(vaultTotal) : null));
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader("Shortcuts"));
        items.add(SettingCell.Factory.of(910, IconBackgroundColors.RED.top, IconBackgroundColors.RED.bottom, R.drawable.settings_account, "My Profile"));
        items.add(SettingCell.Factory.of(911, IconBackgroundColors.BLUE.top, IconBackgroundColors.BLUE.bottom, R.drawable.msg_saved, "Saved Messages"));
        items.add(SettingCell.Factory.of(912, IconBackgroundColors.PURPLE.top, IconBackgroundColors.PURPLE.bottom, R.drawable.msg_archive, "Archived Chats"));
        items.add(SettingCell.Factory.of(913, IconBackgroundColors.ORANGE_DEEP.top, IconBackgroundColors.ORANGE_DEEP.bottom, R.drawable.msg_contacts, "Contacts"));
        items.add(SettingCell.Factory.of(914, IconBackgroundColors.GREEN.top, IconBackgroundColors.GREEN.bottom, R.drawable.msg_calls, "Calls"));
        if (getMessagesController().newsFeedAllowed()) {
            items.add(SettingCell.Factory.of(916, IconBackgroundColors.BLUE_LIGHT.top, IconBackgroundColors.BLUE_LIGHT.bottom, R.drawable.msg_channel, "News Feed"));
        }
        items.add(UItem.asShadow(null));
        if (!getMessagesController().config.walletAvailable.get()) {
            items.add(SettingCell.Factory.of(915, 0, 0, Theme.isCurrentThemeDark() ? R.drawable.settings_wallet_dark : R.drawable.settings_wallet, "Wallet", null, "@wallet"));
            items.add(UItem.asShadow(null));
        }'''
assert anchor_lang in s, "SettingsActivity Language anchor not found"
s = s.replace(anchor_lang, new_after_lang, 1)

old_sa_click = '''            case 903:
                presentSettingFragment(new org.auragram.AuraSettingsActivity());
                break;'''
new_sa_click = '''            case 903:
                presentSettingFragment(new org.auragram.AuraSettingsActivity());
                break;
            case 904:
                presentSettingFragment(new org.auragram.AuraAiSettingsActivity());
                break;
            case 910: {
                Bundle args = new Bundle();
                args.putLong("user_id", getUserConfig().getClientUserId());
                args.putBoolean("my_profile", true);
                presentSettingFragment(new ProfileActivity(args));
                break;
            }
            case 911: {
                Bundle args = new Bundle();
                args.putLong("user_id", getUserConfig().getClientUserId());
                presentSettingFragment(new ChatActivity(args));
                break;
            }
            case 912: {
                Bundle args = new Bundle();
                args.putInt("folderId", 1);
                presentSettingFragment(new DialogsActivity(args));
                break;
            }
            case 913:
                presentSettingFragment(new ContactsActivity(null));
                break;
            case 914:
                presentSettingFragment(new CallLogActivity(null));
                break;
            case 915:
                Browser.openUrl(getContext(), "https://t.me/wallet?startapp");
                break;
            case 916: {
                NewsActivity na = new NewsActivity();
                na.auraStandalone = true;
                presentSettingFragment(na);
                break;
            }'''
assert old_sa_click in s, "SettingsActivity click hook not found"
s = s.replace(old_sa_click, new_sa_click, 1)
with open(sa, "w", encoding="utf-8") as f:
    f.write(s)

# 7. Allow +99966XYYYY test numbers when user explicitly switches to Telegram Test Backend
#    and add clean "Restore from AuraGram Cloud (Email / Google)" option on Phone login screen
la = os.path.join(src, "TMessagesProj/src/main/java/org/telegram/ui/LoginActivity.java")
with open(la, "r", encoding="utf-8") as f:
    s = f.read()
old_la = '} else if (countryState == COUNTRY_STATE_INVALID && !BuildVars.DEBUG_VERSION && !(TEST_BACKEND_IN_STORE && !BuildConfig.BUNDLE)) {'
new_la = '} else if (countryState == COUNTRY_STATE_INVALID && !BuildVars.DEBUG_VERSION && !getConnectionsManager().isTestBackend() && !(TEST_BACKEND_IN_STORE && !BuildConfig.BUNDLE)) {'
assert old_la in s, "LoginActivity test backend country check not found"
s = s.replace(old_la, new_la, 1)

old_la_fields = '''    private ImageView proxyButtonView;
    private ProxyDrawable proxyDrawable;'''
new_la_fields = '''    private ImageView proxyButtonView;
    private ProxyDrawable proxyDrawable;
    private ImageView auraLoginMenuBtn;'''
assert old_la_fields in s, "LoginActivity proxyButtonView field hook not found"
s = s.replace(old_la_fields, new_la_fields, 1)

old_la_measure = '''                marginLayoutParams = (MarginLayoutParams) proxyButtonView.getLayoutParams();
                marginLayoutParams.topMargin = AndroidUtilities.dp(16) + statusBarHeight;'''
new_la_measure = '''                marginLayoutParams = (MarginLayoutParams) proxyButtonView.getLayoutParams();
                marginLayoutParams.topMargin = AndroidUtilities.dp(16) + statusBarHeight;
                if (auraLoginMenuBtn != null) {
                    marginLayoutParams = (MarginLayoutParams) auraLoginMenuBtn.getLayoutParams();
                    marginLayoutParams.topMargin = AndroidUtilities.dp(12) + statusBarHeight;
                }'''
assert old_la_measure in s, "LoginActivity onMeasure proxy hook not found"
s = s.replace(old_la_measure, new_la_measure, 1)

old_la_menu = '''        sizeNotifierFrameLayout.addView(proxyButtonView, LayoutHelper.createFrame(32, 32, Gravity.RIGHT | Gravity.TOP, 16, 16, 16, 16));
        updateProxyButton(false, true);

        radialProgressView = new RadialProgressView(context);
        radialProgressView.setSize(AndroidUtilities.dp(20));
        radialProgressView.setAlpha(0);
        radialProgressView.setScaleX(0.1f);
        radialProgressView.setScaleY(0.1f);
        sizeNotifierFrameLayout.addView(radialProgressView, LayoutHelper.createFrame(32, 32, Gravity.RIGHT | Gravity.TOP, 0, 16, 16, 0));'''
new_la_menu = '''        sizeNotifierFrameLayout.addView(proxyButtonView, LayoutHelper.createFrame(32, 32, Gravity.RIGHT | Gravity.TOP, 16, 16, 52, 16));
        updateProxyButton(false, true);

        auraLoginMenuBtn = new ImageView(context);
        auraLoginMenuBtn.setScaleType(ImageView.ScaleType.CENTER);
        auraLoginMenuBtn.setImageResource(R.drawable.ic_ab_other);
        auraLoginMenuBtn.setColorFilter(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        auraLoginMenuBtn.setBackground(Theme.createSelectorDrawable(Theme.getColor(Theme.key_listSelector)));
        auraLoginMenuBtn.setContentDescription("Login options");
        auraLoginMenuBtn.setVisibility(activityMode == MODE_LOGIN ? View.VISIBLE : View.GONE);
        auraLoginMenuBtn.setOnClickListener(v -> org.auragram.AuraLoginTools.showLoginOptionsMenu(LoginActivity.this, auraLoginMenuBtn, currentAccount, res -> onAuthSuccess(res)));
        sizeNotifierFrameLayout.addView(auraLoginMenuBtn, LayoutHelper.createFrame(40, 40, Gravity.RIGHT | Gravity.TOP, 0, 12, 10, 0));

        radialProgressView = new RadialProgressView(context);
        radialProgressView.setSize(AndroidUtilities.dp(20));
        radialProgressView.setAlpha(0);
        radialProgressView.setScaleX(0.1f);
        radialProgressView.setScaleY(0.1f);
        sizeNotifierFrameLayout.addView(radialProgressView, LayoutHelper.createFrame(32, 32, Gravity.RIGHT | Gravity.TOP, 0, 16, 52, 0));'''
assert old_la_menu in s, "LoginActivity createView proxy/menu hook not found"
s = s.replace(old_la_menu, new_la_menu, 1)

old_la_spacer = '''            if (bottomMargin > 0 && !AndroidUtilities.isSmallScreen()) {
                Space bottomSpacer = new Space(context);'''
new_la_spacer = '''            if (activityMode == MODE_LOGIN) {
                addView(org.auragram.AuraUiHelper.createLoginShortcutsCard(context,
                        () -> presentFragment(new org.auragram.AuraCloudActivity()),
                        () -> presentFragment(new org.auragram.AuraRemoteControlActivity())),
                        LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.LEFT | Gravity.TOP, 16, 6, 80, 18));
            }

            if (bottomMargin > 0 && !AndroidUtilities.isSmallScreen()) {
                Space bottomSpacer = new Space(context);'''
assert old_la_spacer in s, "LoginActivity bottomSpacer hook not found"
s = s.replace(old_la_spacer, new_la_spacer, 1)
with open(la, "w", encoding="utf-8") as f:
    f.write(s)

# 8. Match Firebase Android package ID (com.auragram.messenger) in gradle.properties
gp = os.path.join(src, "gradle.properties")
with open(gp, "r", encoding="utf-8") as f:
    s = f.read()
s = s.replace("APP_PACKAGE=org.auragram.messenger", "APP_PACKAGE=com.auragram.messenger")
with open(gp, "w", encoding="utf-8") as f:
    f.write(s)

# 9. Disable GIF/Video Autoplay on Low-RAM mode in SharedConfig.java
sc = os.path.join(src, "TMessagesProj/src/main/java/org/telegram/messenger/SharedConfig.java")
with open(sc, "r", encoding="utf-8") as f:
    s = f.read()
old_sc = """    public static boolean isAutoplayVideo() {
        return LiteMode.isEnabled(LiteMode.FLAG_AUTOPLAY_VIDEOS);
    }

    public static boolean isAutoplayGifs() {
        return LiteMode.isEnabled(LiteMode.FLAG_AUTOPLAY_GIFS);
    }"""
new_sc = """    public static boolean isAutoplayVideo() {
        if (org.auragram.AuraConfig.disableAutoPlayMedia) return false;
        return LiteMode.isEnabled(LiteMode.FLAG_AUTOPLAY_VIDEOS);
    }

    public static boolean isAutoplayGifs() {
        if (org.auragram.AuraConfig.disableAutoPlayMedia) return false;
        return LiteMode.isEnabled(LiteMode.FLAG_AUTOPLAY_GIFS);
    }"""
assert old_sc in s, "SharedConfig autoplay hook not found"
with open(sc, "w", encoding="utf-8") as f:
    f.write(s.replace(old_sc, new_sc, 1))

# 10. Forward Without Quote (drop_author) in SendMessagesHelper.java
smh = os.path.join(src, "TMessagesProj/src/main/java/org/telegram/messenger/SendMessagesHelper.java")
with open(smh, "r", encoding="utf-8") as f:
    s = f.read()
old_smh = "                    req.drop_author = forwardFromMyName;"
new_smh = "                    req.drop_author = forwardFromMyName || org.auragram.AuraConfig.forwardNoQuote;"
assert old_smh in s, "SendMessagesHelper drop_author hook not found"
with open(smh, "w", encoding="utf-8") as f:
    f.write(s.replace(old_smh, new_smh, 1))

# 11. Local Edit History & Anti-Delete in MessagesController.processUpdateArray (stageQueue)
with open(mc, "r", encoding="utf-8") as f:
    s = f.read()
old_mc_del1 = '''            } else if (baseUpdate instanceof TL_update.TL_updateDeleteMessages) {
                TL_update.TL_updateDeleteMessages update = (TL_update.TL_updateDeleteMessages) baseUpdate;
                if (deletedMessages == null) {
                    deletedMessages = new LongSparseArray<>();
                }
                ArrayList<Integer> arrayList = deletedMessages.get(0);
                if (arrayList == null) {
                    arrayList = new ArrayList<>();
                    deletedMessages.put(0, arrayList);
                }
                arrayList.addAll(update.messages);'''
new_mc_del1 = '''            } else if (baseUpdate instanceof TL_update.TL_updateDeleteMessages) {
                if (!org.auragram.AuraConfig.keepDeletedMessages) {
                    TL_update.TL_updateDeleteMessages update = (TL_update.TL_updateDeleteMessages) baseUpdate;
                    if (deletedMessages == null) {
                        deletedMessages = new LongSparseArray<>();
                    }
                    ArrayList<Integer> arrayList = deletedMessages.get(0);
                    if (arrayList == null) {
                        arrayList = new ArrayList<>();
                        deletedMessages.put(0, arrayList);
                    }
                    arrayList.addAll(update.messages);
                } else {
                    org.auragram.AuraChatTools.markMessagesDeleted(currentAccount, 0L, ((TL_update.TL_updateDeleteMessages) baseUpdate).messages);
                }'''
assert old_mc_del1 in s, "MessagesController TL_updateDeleteMessages hook not found"
s = s.replace(old_mc_del1, new_mc_del1, 1)

old_mc_del2 = '''            } else if (baseUpdate instanceof TL_update.TL_updateDeleteChannelMessages) {
                TL_update.TL_updateDeleteChannelMessages update = (TL_update.TL_updateDeleteChannelMessages) baseUpdate;
                if (BuildVars.LOGS_ENABLED) {
                    FileLog.d(baseUpdate + " channelId = " + update.channel_id);
                }
                if (deletedMessages == null) {
                    deletedMessages = new LongSparseArray<>();
                }
                long dialogId = -update.channel_id;
                ArrayList<Integer> arrayList = deletedMessages.get(dialogId);
                if (arrayList == null) {
                    arrayList = new ArrayList<>();
                    deletedMessages.put(dialogId, arrayList);
                }
                arrayList.addAll(update.messages);'''
new_mc_del2 = '''            } else if (baseUpdate instanceof TL_update.TL_updateDeleteChannelMessages) {
                if (!org.auragram.AuraConfig.keepDeletedMessages) {
                    TL_update.TL_updateDeleteChannelMessages update = (TL_update.TL_updateDeleteChannelMessages) baseUpdate;
                    if (BuildVars.LOGS_ENABLED) {
                        FileLog.d(baseUpdate + " channelId = " + update.channel_id);
                    }
                    if (deletedMessages == null) {
                        deletedMessages = new LongSparseArray<>();
                    }
                    long dialogId = -update.channel_id;
                    ArrayList<Integer> arrayList = deletedMessages.get(dialogId);
                    if (arrayList == null) {
                        arrayList = new ArrayList<>();
                        deletedMessages.put(dialogId, arrayList);
                    }
                    arrayList.addAll(update.messages);
                } else {
                    TL_update.TL_updateDeleteChannelMessages auraDelCh = (TL_update.TL_updateDeleteChannelMessages) baseUpdate;
                    org.auragram.AuraChatTools.markMessagesDeleted(currentAccount, -auraDelCh.channel_id, auraDelCh.messages);
                }'''
assert old_mc_del2 in s, "MessagesController TL_updateDeleteChannelMessages hook not found"
s = s.replace(old_mc_del2, new_mc_del2, 1)

old_mc_edit = '''                boolean isDialogCreated = createdDialogIds.contains(message.dialog_id);
                MessageObject obj = new MessageObject(currentAccount, message, usersDict, chatsDict, isDialogCreated, isDialogCreated);'''
new_mc_edit = '''                if (org.auragram.AuraConfig.keepEditHistory && !message.out && message.message != null) {
                    try {
                        TLRPC.Message auraPrev = getMessagesStorage().getMessage(message.dialog_id, message.id);
                        if (auraPrev != null && auraPrev.message != null && !auraPrev.message.isEmpty()
                                && !message.message.contains("[Previous]")) {
                            int prevSplit = auraPrev.message.indexOf("\\n\\n[Previous]\\n");
                            String prevTop = prevSplit >= 0 ? auraPrev.message.substring(0, prevSplit) : auraPrev.message;
                            if (prevTop.equals(message.message)) {
                                // Non-text update (e.g. bot inline button/preview refresh): keep existing edit history without duplicating!
                                message.message = auraPrev.message;
                            } else {
                            String auraHist = auraPrev.message;
                            int auraCut = -1, auraCount = 0, auraSearch = 0;
                            while ((auraSearch = auraHist.indexOf("\\n\\n[Previous]\\n", auraSearch)) >= 0) {
                                auraCount++;
                                if (auraCount >= 3) {
                                    auraCut = auraSearch;
                                    break;
                                }
                                auraSearch += 13;
                            }
                            if (auraCut > 0) {
                                auraHist = auraHist.substring(0, auraCut);
                            }
                            if (auraHist.length() > 2800) {
                                auraHist = auraHist.substring(0, 2800) + "...";
                            }
                            int maxHist = 4096 - message.message.length() - 13;
                            if (maxHist > 32) {
                                if (auraHist.length() > maxHist) {
                                    auraHist = auraHist.substring(0, maxHist - 3) + "...";
                                }
                                message.message = message.message + "\\n\\n[Previous]\\n" + auraHist;
                            }
                            }
                        }
                    } catch (Throwable ignore) {
                    }
                }
                boolean isDialogCreated = createdDialogIds.contains(message.dialog_id);
                MessageObject obj = new MessageObject(currentAccount, message, usersDict, chatsDict, isDialogCreated, isDialogCreated);'''
assert old_mc_edit in s, "MessagesController edit history hook not found"
with open(mc, "w", encoding="utf-8") as f:
    f.write(s.replace(old_mc_edit, new_mc_edit, 1))

# 12. Open Archive on Pulldown in DialogsActivity.java
da = os.path.join(src, "TMessagesProj/src/main/java/org/telegram/ui/DialogsActivity.java")
with open(da, "r", encoding="utf-8") as f:
    s = f.read()
old_da = '''                                ((DialogCell) view).startOutAnimation();
                                parentPage.archivePullViewState = ARCHIVE_ITEM_STATE_SHOWED;'''
new_da = '''                                ((DialogCell) view).startOutAnimation();
                                parentPage.archivePullViewState = ARCHIVE_ITEM_STATE_SHOWED;
                                if (org.auragram.AuraConfig.openArchiveOnPulldown && folderId == 0) {
                                    Bundle archiveArgs = new Bundle();
                                    archiveArgs.putInt("folderId", 1);
                                    presentFragment(new DialogsActivity(archiveArgs));
                                }'''
assert old_da in s, "DialogsActivity archive pulldown hook not found"
with open(da, "w", encoding="utf-8") as f:
    f.write(s.replace(old_da, new_da, 1))

# 13. Custom Double-Tap Action + Hide Group Join/Leave & Blocked Users' Messages in ChatActivity.java
ca = os.path.join(src, "TMessagesProj/src/main/java/org/telegram/ui/ChatActivity.java")
with open(ca, "r", encoding="utf-8") as f:
    s = f.read()

old_dt_can = '''            if (view instanceof ChatMessageCell && ((ChatMessageCell) view).isWidgetPress()) return false;
            String reactionStringSetting = getMediaDataController().getDoubleTapReaction();'''
new_dt_can = '''            if (view instanceof ChatMessageCell && ((ChatMessageCell) view).isWidgetPress()) return false;
            if (org.auragram.AuraConfig.doubleTapAction == 6) return false;
            if (org.auragram.AuraConfig.doubleTapAction > 0) {
                MessageObject messageObject;
                if (view instanceof ChatMessageCell) {
                    messageObject = ((ChatMessageCell) view).getPrimaryMessageObject();
                } else if (view instanceof ChatActionCell) {
                    messageObject = ((ChatActionCell) view).getMessageObject();
                } else {
                    return false;
                }
                return messageObject != null && !messageObject.isDateObject && !messageObject.isSending() && !messageObject.isEditing() && !actionBar.isActionModeShowed() && !isSecretChat() && !isInScheduleMode() && !messageObject.isSponsored();
            }
            String reactionStringSetting = getMediaDataController().getDoubleTapReaction();'''
assert old_dt_can in s, "ChatActivity hasDoubleTap hook not found"
s = s.replace(old_dt_can, new_dt_can, 1)

old_dt_run = '''            if (messageObject.isSecret() || !messageObject.canSetReaction() || messageObject.isExpiredStory() || messageObject.type == MessageObject.TYPE_JOINED_CHANNEL) {
                return;
            }'''
new_dt_run = '''            int auraDt = org.auragram.AuraConfig.doubleTapAction;
            if (auraDt == 6) {
                return;
            }
            if (messageObject.isSecret() || messageObject.isExpiredStory() || messageObject.type == MessageObject.TYPE_JOINED_CHANNEL) {
                return;
            }
            if (auraDt > 0) {
                selectedObject = messageObject;
                selectedObjectGroup = getValidGroupedMessage(messageObject);
                if (auraDt == 1) {
                    processSelectedOption(OPTION_REPLY);
                } else if (auraDt == 2) {
                    processSelectedOption(OPTION_COPY);
                } else if (auraDt == 3) {
                    org.auragram.AuraChatTools.translateMessage(ChatActivity.this, currentAccount, selectedObject, selectedObjectGroup, null, TranslateAlert2.getToLanguage(), currentChat != null && currentChat.noforwards, null, null);
                } else if (auraDt == 4) {
                    ArrayList<MessageObject> auraSave = new ArrayList<>();
                    auraSave.add(messageObject);
                    getSendMessagesHelper().sendMessage(auraSave, getUserConfig().getClientUserId(), false, false, true, 0, 0, null, -1, 0, 0, null);
                    BulletinFactory.of(ChatActivity.this).createSimpleBulletin(R.raw.contact_check, "Saved to Saved Messages").show();
                } else if (auraDt == 5) {
                    processSelectedOption(OPTION_FORWARD);
                } else if (auraDt == 7) {
                    processSelectedOption(909);
                }
                return;
            }
            if (!messageObject.canSetReaction()) {
                return;
            }'''
assert old_dt_run in s, "ChatActivity onDoubleTap hook not found"
s = s.replace(old_dt_run, new_dt_run, 1)

old_filter_load = '''            if (obj.messageOwner.action instanceof TLRPC.TL_messageActionChannelMigrateFrom) {
                continue;
            }'''
new_filter_load = '''            if (obj.messageOwner.action instanceof TLRPC.TL_messageActionChannelMigrateFrom) {
                continue;
            }
            if (org.auragram.AuraConfig.hideJoinLeaveMessages && (action instanceof TLRPC.TL_messageActionChatAddUser || action instanceof TLRPC.TL_messageActionChatDeleteUser || action instanceof TLRPC.TL_messageActionChatJoinedByLink || action instanceof TLRPC.TL_messageActionChatJoinedByRequest)) {
                continue;
            }
            if (org.auragram.AuraConfig.hideBlockedMessages && currentChat != null && obj.messageOwner.from_id instanceof TLRPC.TL_peerUser && getMessagesController().blockePeers.indexOfKey(obj.messageOwner.from_id.user_id) >= 0) {
                continue;
            }
            if (currentChat != null && org.auragram.AuraConfig.shouldFilterMessage(obj)) {
                continue;
            }'''
assert old_filter_load in s, "ChatActivity messagesDidLoad filter hook not found"
s = s.replace(old_filter_load, new_filter_load, 1)

old_filter = '''                if (action instanceof TLRPC.TL_messageActionChannelMigrateFrom) {
                    continue;
                }'''
new_filter = '''                if (action instanceof TLRPC.TL_messageActionChannelMigrateFrom) {
                    continue;
                }
                if (org.auragram.AuraConfig.hideJoinLeaveMessages && (action instanceof TLRPC.TL_messageActionChatAddUser || action instanceof TLRPC.TL_messageActionChatDeleteUser || action instanceof TLRPC.TL_messageActionChatJoinedByLink || action instanceof TLRPC.TL_messageActionChatJoinedByRequest)) {
                    continue;
                }
                if (org.auragram.AuraConfig.hideBlockedMessages && currentChat != null && obj.messageOwner.from_id instanceof TLRPC.TL_peerUser && getMessagesController().blockePeers.indexOfKey(obj.messageOwner.from_id.user_id) >= 0) {
                    continue;
                }
                if (currentChat != null && org.auragram.AuraConfig.shouldFilterMessage(obj)) {
                    continue;
                }'''
assert s.count(old_filter) >= 2, "ChatActivity didReceivedNewMessages filter hook not found"
s = s.replace(old_filter, new_filter)

# Wire ChatActivity Translate click handlers (In-message vs Popup)
old_tr1 = '''                                String toLangValue = fromLang != null && fromLang.equals(toLang) ? toLangDefault : toLang;
                                ArrayList<TLRPC.MessageEntity> entities = selectedObject != null && selectedObject.messageOwner != null ? selectedObject.messageOwner.entities : null;
                                TranslateAlert2 alert = TranslateAlert2.showAlert(getParentActivity(), this, currentAccount, inputPeer, messageIdToTranslate[0], selectedObject.summarized, fromLang, toLangValue, finalMessageText, entities, noforwardsOrPaidMedia, onLinkPress, () -> dimBehindView(false));
                                alert.setDimBehind(false);
                                closeMenu(false);'''
new_tr1 = '''                                String toLangValue = fromLang != null && fromLang.equals(toLang) ? toLangDefault : toLang;
                                boolean auraPopup = org.auragram.AuraChatTools.translateMessage(this, currentAccount, selectedObject, groupedMessages, fromLang, toLangValue, noforwardsOrPaidMedia, onLinkPress, () -> dimBehindView(false));
                                closeMenu(!auraPopup);'''
assert old_tr1 in s, "ChatActivity translate hook 1 not found"
s = s.replace(old_tr1, new_tr1, 1)

old_tr2 = '''                                String toLangValue = fromLang[0] != null && fromLang[0].equals(toLang) ? toLangDefault : toLang;
                                ArrayList<TLRPC.MessageEntity> entities = selectedObject != null && selectedObject.messageOwner != null ? selectedObject.messageOwner.entities : null;
                                TranslateAlert2 alert = TranslateAlert2.showAlert(getParentActivity(), this, currentAccount, inputPeer, messageIdToTranslate[0], selectedObject.summarized, fromLang[0], toLangValue, finalMessageText, entities, noforwardsOrPaidMedia, onLinkPress, () -> dimBehindView(false));
                                alert.setDimBehind(false);
                                closeMenu(false);'''
new_tr2 = '''                                String toLangValue = fromLang[0] != null && fromLang[0].equals(toLang) ? toLangDefault : toLang;
                                boolean auraPopup = org.auragram.AuraChatTools.translateMessage(this, currentAccount, selectedObject, groupedMessages, fromLang[0], toLangValue, noforwardsOrPaidMedia, onLinkPress, () -> dimBehindView(false));
                                closeMenu(!auraPopup);'''
assert old_tr2 in s, "ChatActivity translate hook 2 not found"
s = s.replace(old_tr2, new_tr2, 1)

old_tr3 = '''                                TranslateAlert2 alert = TranslateAlert2.showAlert(getParentActivity(), this, currentAccount, inputPeer, messageIdToTranslate[0], selectedObject.summarized, "und", toLang, finalMessageText, null, noforwardsOrPaidMedia, onLinkPress, () -> dimBehindView(false));
                                alert.setDimBehind(false);
                                closeMenu(false);'''
new_tr3 = '''                                boolean auraPopup = org.auragram.AuraChatTools.translateMessage(this, currentAccount, selectedObject, groupedMessages, "und", toLang, noforwardsOrPaidMedia, onLinkPress, () -> dimBehindView(false));
                                closeMenu(!auraPopup);'''
assert old_tr3 in s, "ChatActivity translate hook 3 not found"
s = s.replace(old_tr3, new_tr3, 1)

with open(ca, "w", encoding="utf-8") as f:
    f.write(s)

# 14. Wire Silence Non-Contacts in NotificationsController.java
nc = os.path.join(src, "TMessagesProj/src/main/java/org/telegram/messenger/NotificationsController.java")
with open(nc, "r", encoding="utf-8") as f:
    s = f.read()
old_nc = """    private boolean isSilentMessage(MessageObject messageObject) {
        return messageObject.messageOwner.silent || messageObject.isReactionPush;
    }"""
new_nc = """    private boolean isSilentMessage(MessageObject messageObject) {
        if (org.auragram.AuraConfig.silenceNonContacts && messageObject != null) {
            long did = messageObject.getDialogId();
            if (did > 0 && did != getUserConfig().getClientUserId() && getContactsController().contactsDict.get(did) == null) {
                return true;
            }
        }
        return messageObject.messageOwner.silent || messageObject.isReactionPush;
    }"""
assert old_nc in s, "NotificationsController isSilentMessage hook not found"
with open(nc, "w", encoding="utf-8") as f:
    f.write(s.replace(old_nc, new_nc, 1))

# 15. Upgrade MainTabsActivity: custom aura_ic_vault + Aura AI bottom tab replacing Contacts (zero red ! badge, News-safe)
mta = os.path.join(src, "TMessagesProj/src/main/java/org/telegram/ui/MainTabsActivity.java")
with open(mta, "r", encoding="utf-8") as f:
    s = f.read()
old_mta = 'o.add(R.drawable.msg_groups, "Account Vault (100+)", () -> presentFragment(new org.auragram.AuraAccountVaultActivity()));'
new_mta = '''o.add(R.drawable.aura_ic_vault, "Account Vault", () -> presentFragment(new org.auragram.AuraAccountVaultActivity()));
        o.add(R.drawable.msg_search, "Quick Switcher", () -> org.auragram.AuraUiHelper.showQuickAccountSwitcherSheet(getParentActivity(), () -> presentFragment(new org.auragram.AuraAccountVaultActivity())));'''
assert old_mta in s, "MainTabsActivity vault switcher hook not found"
s = s.replace(old_mta, new_mta, 1)

old_mta_field = "    private boolean newsTabShown, callsTabShown;"
new_mta_field = "    private boolean newsTabShown, callsTabShown;\n    private final boolean auraAiTabEnabled = org.auragram.AuraConfig.showAiBottomTab;"
assert old_mta_field in s, "MainTabsActivity newsTabShown field hook not found"
s = s.replace(old_mta_field, new_mta_field, 1)

old_news_init = "        newsTabShown = getMessagesController().newsFeedAllowed();"
new_news_init = "        newsTabShown = !auraAiTabEnabled && getMessagesController().newsFeedAllowed();"
assert old_news_init in s, "MainTabsActivity newsTabShown init hook not found"
s = s.replace(old_news_init, new_news_init, 1)

old_news_check = "        final boolean news = getMessagesController().newsFeedAllowed();"
new_news_check = "        final boolean news = !auraAiTabEnabled && getMessagesController().newsFeedAllowed();"
assert old_news_check in s, "MainTabsActivity checkOptionalTabs news hook not found"
s = s.replace(old_news_check, new_news_check, 1)

old_contacts_tab = "        tabs[INDEX_CONTACTS] = GlassTabView.createMainTab(context, resourceProvider, GlassTabView.TabAnimation.CONTACTS, R.string.MainTabsContacts);"
new_contacts_tab = """        tabs[INDEX_CONTACTS] = auraAiTabEnabled
            ? GlassTabView.createCustomMainTab(context, resourceProvider, R.drawable.aura_ic_ai, "Aura AI")
            : GlassTabView.createMainTab(context, resourceProvider, GlassTabView.TabAnimation.CONTACTS, R.string.MainTabsContacts);"""
assert old_contacts_tab in s, "MainTabsActivity contacts tab hook not found"
s = s.replace(old_contacts_tab, new_contacts_tab, 1)

old_contacts_badge = """        if (newsTabShown) {
            tabs[INDEX_CONTACTS].setCounter(null, true, false);
            return;
        }"""
new_contacts_badge = """        if (newsTabShown || auraAiTabEnabled) {
            tabs[INDEX_CONTACTS].setCounter(null, true, false);
            return;
        }"""
assert old_contacts_badge in s, "MainTabsActivity contacts badge hook not found"
s = s.replace(old_contacts_badge, new_contacts_badge, 1)

old_contacts_frag = """            Bundle args = new Bundle();
            args.putBoolean("needPhonebook", true);
            args.putBoolean("needFinishFragment", false);
            args.putBoolean("hasMainTabs", true);
            return new ContactsActivity(args);"""
new_contacts_frag = """            if (auraAiTabEnabled) {
                Bundle args = new Bundle();
                args.putBoolean("hasMainTabs", true);
                org.auragram.AuraAiChatFragment aiFrag = new org.auragram.AuraAiChatFragment(args);
                aiFrag.setParentTabsActivity(this);
                return aiFrag;
            }
            Bundle args = new Bundle();
            args.putBoolean("needPhonebook", true);
            args.putBoolean("needFinishFragment", false);
            args.putBoolean("hasMainTabs", true);
            return new ContactsActivity(args);"""
assert old_contacts_frag in s, "MainTabsActivity contacts fragment hook not found"
s = s.replace(old_contacts_frag, new_contacts_frag, 1)

old_mta_end = """    @Override
    public EdgeToEdgeSupportMode getEdgeToEdgeSupportMode() {"""
new_mta_end = """    @Override
    public void onActivityResultFragment(int requestCode, int resultCode, android.content.Intent data) {
        super.onActivityResultFragment(requestCode, resultCode, data);
        BaseFragment cur = getCurrentVisibleFragment();
        if (cur != null && cur != this) {
            cur.onActivityResultFragment(requestCode, resultCode, data);
        }
    }

    @Override
    public void onRequestPermissionsResultFragment(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResultFragment(requestCode, permissions, grantResults);
        BaseFragment cur = getCurrentVisibleFragment();
        if (cur != null && cur != this) {
            cur.onRequestPermissionsResultFragment(requestCode, permissions, grantResults);
        }
    }

    @Override
    public EdgeToEdgeSupportMode getEdgeToEdgeSupportMode() {"""
assert old_mta_end in s, "MainTabsActivity onActivityResultFragment hook not found"
s = s.replace(old_mta_end, new_mta_end, 1)

with open(mta, "w", encoding="utf-8") as f:
    f.write(s)

# 16. Add GlassTabView.createCustomMainTab for crisp monochrome Aura AI icon in floating glass bottom bar
gtv = os.path.join(src, "TMessagesProj/src/main/java/org/telegram/ui/Components/glass/GlassTabView.java")
with open(gtv, "r", encoding="utf-8") as f:
    s = f.read()
old_gtv = """        tab.applyColors();
        return tab;
    }

    public static GlassTabView createAvatar("""
new_gtv = """        tab.applyColors();
        return tab;
    }

    public static GlassTabView createCustomMainTab(Context context, Theme.ResourcesProvider resourcesProvider, int drawableRes, String label) {
        GlassTabView tab = new GlassTabView(context);
        tab.resourcesProvider = resourcesProvider;
        tab.textView.setText(label);
        tab.imageView.setImageResource(drawableRes);
        tab.imageView.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        tab.imageView.setLayoutParams(LayoutHelper.createFrame(26, 26, Gravity.CENTER_HORIZONTAL | Gravity.TOP, 0, 3, 0, 0));
        tab.colorDefault = Theme.getColor(Theme.key_glass_tabUnselected, resourcesProvider);
        tab.colorSelected = Theme.getColor(Theme.key_glass_tabSelected, resourcesProvider);
        tab.colorSelectedText = Theme.getColor(Theme.key_glass_tabSelectedText, resourcesProvider);
        tab.applyColors();
        return tab;
    }

    public static GlassTabView createAvatar("""
assert old_gtv in s, "GlassTabView hook not found"
with open(gtv, "w", encoding="utf-8") as f:
    f.write(s.replace(old_gtv, new_gtv, 1))

# 17. Brand Home Screen top-left header cleanly as "AuraGram" in Telegram blue
with open(da, "r", encoding="utf-8") as f:
    s = f.read()
old_da_logo = """                SpannableStringBuilder ssb = new SpannableStringBuilder(getString(R.string.AppName));
                ssb.setSpan(new ImageSpan(logoDrawable), 0, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                actionBar.setTitle(ssb, statusDrawable);"""
new_da_logo = """                SpannableStringBuilder ssb = new SpannableStringBuilder("AuraGram");
                ssb.setSpan(new android.text.style.ForegroundColorSpan(getThemedColor(Theme.key_telegram_color_dialogsLogo)), 0, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                actionBar.setTitle(ssb, statusDrawable);"""
assert old_da_logo in s, "DialogsActivity AuraGram logo hook not found"
with open(da, "w", encoding="utf-8") as f:
    f.write(s.replace(old_da_logo, new_da_logo, 1))

# 18. Unlock On-Device Speech-to-Text (tinyasr) & Save Restricted Media in MessagesController.java
with open(mc, "r", encoding="utf-8") as f:
    s = f.read()
old_stt = """    public boolean speechToTextAllowed() {
        final String v = config.speechToText.get();"""
new_stt = """    public boolean speechToTextAllowed() {
        if (org.auragram.AuraConfig.unlockLocalStt) return true;
        final String v = config.speechToText.get();"""
assert old_stt in s, "MessagesController speechToTextAllowed hook not found"
s = s.replace(old_stt, new_stt, 1)

old_nf1 = """    public boolean isChatNoForwards(TLRPC.Chat chat) {
        if (chat == null) {
            return false;
        }"""
new_nf1 = """    public boolean isChatNoForwards(TLRPC.Chat chat) {
        if (org.auragram.AuraConfig.allowSaveRestrictedMedia || chat == null) {
            return false;
        }"""
assert old_nf1 in s, "MessagesController isChatNoForwards hook not found"
s = s.replace(old_nf1, new_nf1, 1)

old_nf2 = """    public boolean isPeerNoForwards(long dialogId) {
        return dialogId > 0 ? isUserNoForwards(dialogId) : isChatNoForwards(-dialogId);
    }"""
new_nf2 = """    public boolean isPeerNoForwards(long dialogId) {
        if (org.auragram.AuraConfig.allowSaveRestrictedMedia) return false;
        return dialogId > 0 ? isUserNoForwards(dialogId) : isChatNoForwards(-dialogId);
    }"""
assert old_nf2 in s, "MessagesController isPeerNoForwards hook not found"
s = s.replace(old_nf2, new_nf2, 1)
with open(mc, "w", encoding="utf-8") as f:
    f.write(s)

# 19. Fix FileLoader Bug #1: scope per-account cache strictly to FileLoader.currentAccount (never mix Slot 0 & Slot 1!)
fl = os.path.join(src, "TMessagesProj/src/main/java/org/telegram/messenger/FileLoader.java")
with open(fl, "r", encoding="utf-8") as f:
    s = f.read()
old_fl = """    public static File getDirectory(int type) {"""
new_fl = """    public File getAccountDirectory(int type) {
        File isolated = org.auragram.AuraCacheManager.getIsolatedDirectory(ApplicationLoader.applicationContext, currentAccount, type);
        return isolated != null ? isolated : getDirectory(type);
    }

    public static File getDirectory(int type) {"""
assert old_fl in s, "FileLoader getDirectory hook not found"
s = s.replace(old_fl, new_fl, 1)
# Replace instance-level getDirectory(...) calls inside FileLoader (after static helpers, including getLocalFile & loadFileInternal)
split_idx = s.find("public File getLocalFile(")
assert split_idx > 0, "FileLoader getLocalFile split hook not found"
s = s[:split_idx] + s[split_idx:].replace("getDirectory(", "getAccountDirectory(")
with open(fl, "w", encoding="utf-8") as f:
    f.write(s)

# 20. Mini App Power Tools: capture full #tgWebAppData URL + platform override in BotWebViewContainer & add 1-tap 3-dot menu tools in BotWebViewSheet
bwc = os.path.join(src, "TMessagesProj/src/main/java/org/telegram/ui/web/BotWebViewContainer.java")
with open(bwc, "r", encoding="utf-8") as f:
    s = f.read()
old_bwc = """    public void loadUrl(int currentAccount, String url, boolean sameOrigin) {
        this.currentAccount = currentAccount;"""
new_bwc = """    public void loadUrl(int currentAccount, String url, boolean sameOrigin) {
        this.currentAccount = currentAccount;
        url = org.auragram.AuraWebAppHelper.applyPlatformOverride(url);
        final String auraFinalUrl = url;"""
assert old_bwc in s, "BotWebViewContainer loadUrl hook not found"
s = s.replace(old_bwc, new_bwc, 1)
old_bwc_load = """            mUrl = url;
            checkCreateWebView();
            if (webView != null) {
                webView.onResume();
                webView.loadUrl(url);"""
new_bwc_load = """            mUrl = auraFinalUrl;
            checkCreateWebView();
            if (webView != null) {
                org.auragram.AuraWebAppHelper.setActiveWebView(webView);
                if (bot && org.auragram.AuraConfig.miniAppBackgroundKeepAlive) {
                    org.auragram.AuraBackgroundService.setMiniAppActive(getContext(), webView, true);
                    org.auragram.AuraBackgroundService.setMiniAppActive(getContext(), this, false);
                }
                org.auragram.AuraWebAppHelper.recordWebAppUrl(webView, botUser != null ? botUser.first_name : "Mini App", auraFinalUrl);
                webView.onResume();
                webView.loadUrl(auraFinalUrl);"""
assert old_bwc_load in s, "BotWebViewContainer loadUrl inner hook not found"
s = s.replace(old_bwc_load, new_bwc_load, 1)
# 20a. Register AuraBackgroundService on Mini App attach/detach
old_bwc_att = """    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        d("attached");"""
new_bwc_att = """    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        d("attached");
        if (bot && org.auragram.AuraConfig.miniAppBackgroundKeepAlive) {
            org.auragram.AuraBackgroundService.setMiniAppActive(getContext(), webView != null ? webView : this, true);
        }"""
assert old_bwc_att in s, "BotWebViewContainer onAttachedToWindow hook not found"
s = s.replace(old_bwc_att, new_bwc_att, 1)

old_bwc_det = """    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        d("detached");"""
new_bwc_det = """    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        d("detached");
        if (bot && !preserving) {
            org.auragram.AuraBackgroundService.setMiniAppActive(getContext(), this, false);
            if (webView != null) {
                org.auragram.AuraBackgroundService.setMiniAppActive(getContext(), webView, false);
            }
        }"""
assert old_bwc_det in s, "BotWebViewContainer onDetachedFromWindow hook not found"
s = s.replace(old_bwc_det, new_bwc_det, 1)

# 20b. Suppress visibility_changed(false) when preserving Mini App if Keep-Alive is ON
old_bwc_vis = """        if (bot) {
            notifyEvent("visibility_changed", obj("is_visible", false));
            documentGeneration++;
        }"""
new_bwc_vis = """        if (bot) {
            if (!org.auragram.AuraConfig.miniAppBackgroundKeepAlive) {
                notifyEvent("visibility_changed", obj("is_visible", false));
            } else {
                if (webView != null) {
                    org.auragram.AuraBackgroundService.setMiniAppActive(getContext(), webView, true);
                    org.auragram.AuraBackgroundService.setMiniAppActive(getContext(), this, false);
                } else {
                    org.auragram.AuraBackgroundService.setMiniAppActive(getContext(), this, true);
                }
            }
            documentGeneration++;
        }"""
assert old_bwc_vis in s, "BotWebViewContainer preserveWebView hook not found"
s = s.replace(old_bwc_vis, new_bwc_vis, 1)

# 20b2. Also stop Keep-Alive ref when a minimized Mini App tab is destroyed
old_bwc_dest = """            if (!preserving) {
                webView.destroy();
                onWebViewDestroyed(webView);
            }"""
new_bwc_dest = """            if (!preserving) {
                org.auragram.AuraWebAppHelper.clearActiveWebView(webView);
                if (bot) {
                    org.auragram.AuraBackgroundService.setMiniAppActive(getContext(), this, false);
                    org.auragram.AuraBackgroundService.setMiniAppActive(getContext(), webView, false);
                }
                webView.destroy();
                onWebViewDestroyed(webView);
            }"""
assert old_bwc_dest in s, "BotWebViewContainer destroyWebView hook not found"
s = s.replace(old_bwc_dest, new_bwc_dest, 1)

# 20c. Inject ANTI_PAUSE_JS at DOCUMENT_START across all origins (including ad iframes!)
old_bwc_docstart = """        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
                && webView.botWebMessageShimHandler == null) {
            webView.botWebMessageShimHandler = WebViewCompat.addDocumentStartJavaScript(
                    webView,
                    BOT_WEB_MESSAGE_SHIM,
                    allowedOrigins
            );
        }"""
new_bwc_docstart = """        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
                && webView.botWebMessageShimHandler == null) {
            webView.botWebMessageShimHandler = WebViewCompat.addDocumentStartJavaScript(
                    webView,
                    BOT_WEB_MESSAGE_SHIM,
                    allowedOrigins
            );
            org.auragram.AuraWebAppHelper.setActiveWebView(webView);
            org.auragram.AuraWebAppHelper.syncDocumentStartScripts(webView);
        }"""
assert old_bwc_docstart in s, "BotWebViewContainer DOCUMENT_START_SCRIPT hook not found"
s = s.replace(old_bwc_docstart, new_bwc_docstart, 1)

# 20d. Keep setMediaPlaybackRequiresUserGesture(false) + inject ANTI_PAUSE_JS onPageFinished fallback
old_bwc_gest = """                    if (botWebViewContainer == null || !botWebViewContainer.isVerifyingAge()) {
                        getSettings().setMediaPlaybackRequiresUserGesture(true);
                    }"""
new_bwc_gest = """                    if ((botWebViewContainer == null || !botWebViewContainer.isVerifyingAge()) && !org.auragram.AuraConfig.miniAppBackgroundKeepAlive) {
                        getSettings().setMediaPlaybackRequiresUserGesture(true);
                    } else if (org.auragram.AuraConfig.miniAppBackgroundKeepAlive) {
                        getSettings().setMediaPlaybackRequiresUserGesture(false);
                    }"""
assert old_bwc_gest in s, "BotWebViewContainer media gesture hook not found"
s = s.replace(old_bwc_gest, new_bwc_gest, 1)

old_bwc_fin = """                    } else {
                        injectedJS = true;
                        evaluateJS(readRes(R.raw.webview_app_ext).replace("$DEBUG$", "" + BuildVars.DEBUG_VERSION));
                    }"""
new_bwc_fin = """                    } else {
                        injectedJS = true;
                        org.auragram.AuraWebAppHelper.setActiveWebView(MyWebView.this);
                        evaluateJS(readRes(R.raw.webview_app_ext).replace("$DEBUG$", "" + BuildVars.DEBUG_VERSION));
                        if (org.auragram.AuraConfig.miniAppBackgroundKeepAlive) {
                            evaluateJS(org.auragram.AuraWebAppHelper.ANTI_PAUSE_JS);
                        }
                        if (org.auragram.AuraConfig.miniAppMuteAudio) {
                            evaluateJS(org.auragram.AuraWebAppHelper.MUTE_AUDIO_JS);
                        }
                    }"""
assert old_bwc_fin in s, "BotWebViewContainer onPageFinished hook not found"
s = s.replace(old_bwc_fin, new_bwc_fin, 1)

# 20e. Override MyWebView.onPause / pauseTimers / window visibility & focus so Android never pauses ad timers!
old_bwc_pause = """        @Override
        public void onPause() {
            d("onPause");
            super.onPause();
        }

        @Override
        public void onResume() {
            d("onResume");
            super.onResume();
        }

        @Override
        public void pauseTimers() {
            d("pauseTimers");
            super.pauseTimers();
        }"""
new_bwc_pause = """        @Override
        public void onPause() {
            if (bot && org.auragram.AuraConfig.miniAppBackgroundKeepAlive) {
                d("onPause skipped (AuraGram Mini App Keep-Alive)");
                return;
            }
            d("onPause");
            super.onPause();
        }

        @Override
        public void onResume() {
            d("onResume");
            super.onResume();
        }

        @Override
        public void pauseTimers() {
            if (bot && org.auragram.AuraConfig.miniAppBackgroundKeepAlive) {
                d("pauseTimers skipped (AuraGram Mini App Keep-Alive)");
                return;
            }
            d("pauseTimers");
            super.pauseTimers();
        }

        @Override
        protected void onWindowVisibilityChanged(int visibility) {
            if (bot && org.auragram.AuraConfig.miniAppBackgroundKeepAlive && visibility != View.VISIBLE) {
                super.onWindowVisibilityChanged(View.VISIBLE);
                return;
            }
            super.onWindowVisibilityChanged(visibility);
        }

        @Override
        public void dispatchWindowVisibilityChanged(int visibility) {
            if (bot && org.auragram.AuraConfig.miniAppBackgroundKeepAlive && visibility != View.VISIBLE) {
                super.dispatchWindowVisibilityChanged(View.VISIBLE);
                return;
            }
            super.dispatchWindowVisibilityChanged(visibility);
        }

        @Override
        public void onWindowFocusChanged(boolean hasWindowFocus) {
            if (bot && org.auragram.AuraConfig.miniAppBackgroundKeepAlive && !hasWindowFocus) {
                super.onWindowFocusChanged(true);
                return;
            }
            super.onWindowFocusChanged(hasWindowFocus);
        }"""
assert old_bwc_pause in s, "BotWebViewContainer MyWebView pause hook not found"
s = s.replace(old_bwc_pause, new_bwc_pause, 1)

old_bwc_wv_destroy = """        @Override
        public void destroy() {
            d("destroy");
            super.destroy();
        }"""
new_bwc_wv_destroy = """        @Override
        public void destroy() {
            d("destroy");
            org.auragram.AuraWebAppHelper.clearActiveWebView(this);
            if (botWebViewContainer != null) {
                org.auragram.AuraBackgroundService.setMiniAppActive(getContext(), botWebViewContainer, false);
            }
            org.auragram.AuraBackgroundService.setMiniAppActive(getContext(), this, false);
            super.destroy();
        }"""
assert old_bwc_wv_destroy in s, "BotWebViewContainer MyWebView destroy hook not found"
s = s.replace(old_bwc_wv_destroy, new_bwc_wv_destroy, 1)

with open(bwc, "w", encoding="utf-8") as f:
    f.write(s)

bws = os.path.join(src, "TMessagesProj/src/main/java/org/telegram/ui/bots/BotWebViewSheet.java")
with open(bws, "r", encoding="utf-8") as f:
    s = f.read()
old_bws_menu = """                webViewContainer.reload();
            })"""
new_bws_menu = """                webViewContainer.reload();
            })
            .add(R.drawable.aura_ic_keepalive, org.auragram.AuraConfig.miniAppBackgroundKeepAlive ? "Background Keep-Alive: ON" : "Background Keep-Alive: OFF", () -> {
                boolean next = !org.auragram.AuraConfig.miniAppBackgroundKeepAlive;
                org.auragram.AuraConfig.setBoolean(org.auragram.AuraConfig.KEY_MINIAPP_BG_KEEP_ALIVE, next);
                org.auragram.AuraBackgroundService.setMiniAppActive(getContext(), webViewContainer != null && webViewContainer.getWebView() != null ? webViewContainer.getWebView() : webViewContainer, next);
                if (!next && webViewContainer != null) {
                    org.auragram.AuraBackgroundService.setMiniAppActive(getContext(), webViewContainer, false);
                    if (webViewContainer.getWebView() != null) {
                        org.auragram.AuraBackgroundService.setMiniAppActive(getContext(), webViewContainer.getWebView(), false);
                    }
                }
                if (webViewContainer != null && webViewContainer.getWebView() != null) {
                    org.auragram.AuraWebAppHelper.syncDocumentStartScripts(webViewContainer.getWebView());
                    if (next) {
                        webViewContainer.getWebView().evaluateJavascript(org.auragram.AuraWebAppHelper.ANTI_PAUSE_JS, null);
                    } else {
                        webViewContainer.getWebView().evaluateJavascript("window.__auraKeepAliveOn=false;", null);
                    }
                }
                android.widget.Toast.makeText(getContext(), next ? "Mini App Keep-Alive ON (ads keep counting in other apps)" : "Mini App Keep-Alive OFF", android.widget.Toast.LENGTH_SHORT).show();
            })
            .add(R.drawable.aura_ic_mute, org.auragram.AuraConfig.miniAppMuteAudio ? "Mute Mini App Audio: ON" : "Mute Mini App Audio: OFF", () -> {
                boolean next = !org.auragram.AuraConfig.miniAppMuteAudio;
                org.auragram.AuraConfig.setBoolean(org.auragram.AuraConfig.KEY_MINIAPP_MUTE_AUDIO, next);
                if (webViewContainer != null && webViewContainer.getWebView() != null) {
                    org.auragram.AuraWebAppHelper.syncDocumentStartScripts(webViewContainer.getWebView());
                    webViewContainer.getWebView().evaluateJavascript(next ? org.auragram.AuraWebAppHelper.MUTE_AUDIO_JS : org.auragram.AuraWebAppHelper.UNMUTE_AUDIO_JS, null);
                }
                android.widget.Toast.makeText(getContext(), next ? "Mini App Audio Muted (ads keep running silently)" : "Mini App Audio Unmuted", android.widget.Toast.LENGTH_SHORT).show();
            })
            .add(R.drawable.msg_pin, "Pin to Mini App Bookmarks", () -> {
                android.webkit.WebView auraWv = webViewContainer != null ? webViewContainer.getWebView() : null;
                String u = org.auragram.AuraWebAppHelper.getCapturedUrlForWebView(auraWv);
                if (android.text.TextUtils.isEmpty(u) && auraWv != null) {
                    u = auraWv.getUrl();
                }
                String title = (auraWv != null && !android.text.TextUtils.isEmpty(auraWv.getTitle()))
                        ? auraWv.getTitle() : "Mini App";
                if (org.auragram.AuraWebAppHelper.addBookmark(getContext(), title, u)) {
                    android.widget.Toast.makeText(getContext(), "Pinned to Global Mini App Bookmarks", android.widget.Toast.LENGTH_SHORT).show();
                }
            })
            .add(R.drawable.msg_link2, "Copy WebApp URL", () -> {
                android.webkit.WebView auraWv = webViewContainer != null ? webViewContainer.getWebView() : null;
                String u = org.auragram.AuraWebAppHelper.getCapturedUrlForWebView(auraWv);
                if (android.text.TextUtils.isEmpty(u) && auraWv != null) {
                    u = auraWv.getUrl();
                }
                org.auragram.AuraWebAppHelper.copyToClipboard(getContext(), "WebApp URL", u);
                android.widget.Toast.makeText(getContext(), !android.text.TextUtils.isEmpty(u) ? "Copied full WebApp URL" : "No URL captured yet", android.widget.Toast.LENGTH_SHORT).show();
            })
            .add(R.drawable.msg_copy, "Copy tgWebAppData", () -> {
                android.webkit.WebView auraWv = webViewContainer != null ? webViewContainer.getWebView() : null;
                String u = org.auragram.AuraWebAppHelper.getCapturedUrlForWebView(auraWv);
                if (android.text.TextUtils.isEmpty(u) && auraWv != null) {
                    u = auraWv.getUrl();
                }
                String data = org.auragram.AuraWebAppHelper.extractTgWebAppData(u);
                if (!android.text.TextUtils.isEmpty(data)) {
                    org.auragram.AuraWebAppHelper.copyToClipboard(getContext(), "tgWebAppData", data);
                    android.widget.Toast.makeText(getContext(), "Copied tgWebAppData", android.widget.Toast.LENGTH_SHORT).show();
                } else {
                    android.widget.Toast.makeText(getContext(), "No tgWebAppData in this URL", android.widget.Toast.LENGTH_SHORT).show();
                }
            })
            .add(R.drawable.msg_openin, "Open in Browser", () -> {
                android.webkit.WebView auraWv = webViewContainer != null ? webViewContainer.getWebView() : null;
                String u = org.auragram.AuraWebAppHelper.getCapturedUrlForWebView(auraWv);
                if (android.text.TextUtils.isEmpty(u) && auraWv != null) {
                    u = auraWv.getUrl();
                }
                if (!android.text.TextUtils.isEmpty(u)) {
                    Browser.openUrl(getContext(), u);
                }
            })
            .add(R.drawable.msg_clear, "Clear Mini App Cache", () -> {
                final android.content.Context wvCtx = getContext().getApplicationContext();
                Thread auraWvT = new Thread(() -> {
                    long freed = org.auragram.AuraCacheManager.cleanWebViewCacheDirs(wvCtx);
                    org.telegram.messenger.AndroidUtilities.runOnUIThread(() ->
                        android.widget.Toast.makeText(wvCtx, "Cleared Mini App disk cache (" + org.auragram.AuraCacheManager.formatBytes(freed) + ")", android.widget.Toast.LENGTH_SHORT).show()
                    );
                }, "AuraClearWv");
                auraWvT.setDaemon(true);
                auraWvT.start();
            })
            .add(R.drawable.aura_ic_ai, "Send to Aura AI", () -> {
                android.webkit.WebView auraWv = webViewContainer != null ? webViewContainer.getWebView() : null;
                String u = org.auragram.AuraWebAppHelper.getCapturedUrlForWebView(auraWv);
                if (android.text.TextUtils.isEmpty(u) && auraWv != null) {
                    u = auraWv.getUrl();
                }
                if (parentActivity instanceof LaunchActivity && !android.text.TextUtils.isEmpty(u)) {
                    android.os.Bundle aiArgs = new android.os.Bundle();
                    aiArgs.putString("initialPrompt", "Here is the Telegram Mini App URL I just opened:\\n" + u);
                    ((LaunchActivity) parentActivity).presentFragment(new org.auragram.AuraAiChatFragment(aiArgs));
                    dismiss(true);
                }
            })"""
assert old_bws_menu in s, "BotWebViewSheet 3-dot menu hook not found"
s = s.replace(old_bws_menu, new_bws_menu, 1)

old_bws_close = """    public boolean onCheckDismissByUser() {
        if (needCloseConfirmation) {"""
new_bws_close = """    public boolean onCheckDismissByUser() {
        if (needCloseConfirmation && !org.auragram.AuraConfig.skipMiniAppCloseConfirm) {"""
assert old_bws_close in s, "BotWebViewSheet onCheckDismissByUser hook not found"
s = s.replace(old_bws_close, new_bws_close, 1)
with open(bws, "w", encoding="utf-8") as f:
    f.write(s)

# 21. Add In-Chat "Ask Aura AI", "Message Details", "Repeat (+1)" & "Export Chat" + Double-Tap Translate in ChatActivity.java
with open(ca, "r", encoding="utf-8") as f:
    s = f.read()

old_ca_edit_group = """                if (message.canEditMessage(currentChat) && message.type != MessageObject.TYPE_POLL || chatMode == MODE_WELCOME_MESSAGES) {"""
new_ca_edit_group = """                items.add("Ask Aura AI");
                options.add(909);
                icons.add(R.drawable.aura_ic_ai);
                items.add("Message Details");
                options.add(910);
                icons.add(R.drawable.msg_info);
                if (allowChatActions && !isInsideContainer && chatMode == MODE_DEFAULT && selectedObject != null && !selectedObject.isSending()) {
                    items.add("Repeat (+1)");
                    options.add(911);
                    icons.add(R.drawable.msg_forward);
                }
                items.add("Export Chat");
                options.add(912);
                icons.add(R.drawable.msg_share);
                if (selectedObject != null && (selectedObject.isVoice() || selectedObject.isRoundVideo() || selectedObject.isMusic())) {
                    items.add("Transcribe (Free AI)");
                    options.add(913);
                    icons.add(R.drawable.aura_ic_mic);
                }
                if (selectedObject != null && org.auragram.AuraChatTools.isInlineTranslated(selectedObject) && selectedObject.translated) {
                    items.add("Show Original");
                    options.add(914);
                    icons.add(R.drawable.msg_translate);
                }
                if (selectedObject != null && selectedObject.isPhoto()) {
                    items.add("Copy Photo");
                    options.add(915);
                    icons.add(R.drawable.msg_copy);
                }
                if (message.canEditMessage(currentChat) && message.type != MessageObject.TYPE_POLL || chatMode == MODE_WELCOME_MESSAGES) {"""
assert old_ca_edit_group in s, "ChatActivity group extra tools menu hook not found"
s = s.replace(old_ca_edit_group, new_ca_edit_group, 1)

old_ca_edit_dm = """                if (allowEdit || chatMode == MODE_WELCOME_MESSAGES) {"""
new_ca_edit_dm = """                items.add("Ask Aura AI");
                options.add(909);
                icons.add(R.drawable.aura_ic_ai);
                items.add("Message Details");
                options.add(910);
                icons.add(R.drawable.msg_info);
                if ((allowChatActions || isEphemeralFromBot) && !isInsideContainer && chatMode == MODE_DEFAULT && selectedObject != null && !selectedObject.isSending()) {
                    items.add("Repeat (+1)");
                    options.add(911);
                    icons.add(R.drawable.msg_forward);
                }
                items.add("Export Chat");
                options.add(912);
                icons.add(R.drawable.msg_share);
                if (selectedObject != null && (selectedObject.isVoice() || selectedObject.isRoundVideo() || selectedObject.isMusic())) {
                    items.add("Transcribe (Free AI)");
                    options.add(913);
                    icons.add(R.drawable.aura_ic_mic);
                }
                if (selectedObject != null && org.auragram.AuraChatTools.isInlineTranslated(selectedObject) && selectedObject.translated) {
                    items.add("Show Original");
                    options.add(914);
                    icons.add(R.drawable.msg_translate);
                }
                if (selectedObject != null && selectedObject.isPhoto()) {
                    items.add("Copy Photo");
                    options.add(915);
                    icons.add(R.drawable.msg_copy);
                }
                if (allowEdit || chatMode == MODE_WELCOME_MESSAGES) {"""
assert old_ca_edit_dm in s, "ChatActivity dm extra tools menu hook not found"
s = s.replace(old_ca_edit_dm, new_ca_edit_dm, 1)

old_ca_proc = """        switch (option) {
            case OPTION_RETRY: {"""
new_ca_proc = """        switch (option) {
            case OPTION_TRANSLATE: {
                org.auragram.AuraChatTools.translateMessage(ChatActivity.this, currentAccount, selectedObject, selectedObjectGroup, null, TranslateAlert2.getToLanguage(), currentChat != null && currentChat.noforwards, null, null);
                break;
            }
            case 909: {
                CharSequence auraTxt = selectedObject != null ? selectedObject.getMessageTextToTranslate(selectedObjectGroup, null) : null;
                if (auraTxt == null && selectedObject != null) auraTxt = selectedObject.messageText;
                String prompt = (auraTxt != null && auraTxt.length() > 0)
                    ? ("Help me with this Telegram message (summarize, explain, or draft a reply):\\n\\n" + auraTxt)
                    : "Help me with this chat.";
                org.auragram.AuraAiChatFragment.openWithContext(ChatActivity.this, prompt);
                break;
            }
            case 910: {
                org.auragram.AuraChatTools.showMessageDetailsDialog(ChatActivity.this, currentAccount, selectedObject);
                break;
            }
            case 911: {
                org.auragram.AuraChatTools.repeatMessage(ChatActivity.this, currentAccount, selectedObject);
                break;
            }
            case 912: {
                org.auragram.AuraChatTools.exportVisibleChat(ChatActivity.this, currentAccount);
                break;
            }
            case 913: {
                org.auragram.AuraChatTools.transcribeVoiceMessage(ChatActivity.this, currentAccount, selectedObject);
                break;
            }
            case 914: {
                org.auragram.AuraChatTools.translateMessage(ChatActivity.this, currentAccount, selectedObject, selectedObjectGroup, null, TranslateAlert2.getToLanguage(), currentChat != null && currentChat.noforwards, null, null);
                break;
            }
            case 915: {
                org.auragram.AuraChatTools.copyPhotoToClipboard(ChatActivity.this, currentAccount, selectedObject);
                break;
            }
            case OPTION_RETRY: {"""
assert old_ca_proc in s, "ChatActivity processSelectedOption Ask AI hook not found"
s = s.replace(old_ca_proc, new_ca_proc, 1)
with open(ca, "w", encoding="utf-8") as f:
    f.write(s)

# 22. Register AuraBackgroundService, AuraRemoteTileService, AuraVaultMonitorJobService, AuraAutoBackupJobService, AuraLoopJobService & AuraMcpOAuthActivity
mf = os.path.join(src, "TMessagesProj/src/main/AndroidManifest.xml")
with open(mf, "r", encoding="utf-8") as f:
    s = f.read()
if "org.auragram.AuraBackgroundService" not in s:
    old_mf = """        <service
            android:name=".NotificationsService\""""
    new_mf = """        <service
            android:name="org.auragram.AuraBackgroundService"
            android:enabled="true"
            android:exported="false"
            android:foregroundServiceType="dataSync"
        />
        <service
            android:name="org.auragram.AuraVaultMonitorJobService"
            android:enabled="true"
            android:exported="false"
            android:permission="android.permission.BIND_JOB_SERVICE"
        />
        <service
            android:name="org.auragram.AuraAutoBackupJobService"
            android:enabled="true"
            android:exported="false"
            android:permission="android.permission.BIND_JOB_SERVICE"
        />
        <service
            android:name="org.auragram.AuraLoopJobService"
            android:enabled="true"
            android:exported="false"
            android:permission="android.permission.BIND_JOB_SERVICE"
        />
        <service
            android:name="org.auragram.AuraRemoteTileService"
            android:enabled="true"
            android:exported="true"
            android:icon="@drawable/aura_ic_remote"
            android:label="Aura Remote AI"
            android:permission="android.permission.BIND_QUICK_SETTINGS_TILE">
            <intent-filter>
                <action android:name="android.service.quicksettings.action.QS_TILE" />
            </intent-filter>
        </service>
        <service
            android:name="org.auragram.AuraAccessibilityService"
            android:enabled="true"
            android:exported="false"
            android:label="AuraGram Phone Agent"
            android:permission="android.permission.BIND_ACCESSIBILITY_SERVICE">
            <intent-filter>
                <action android:name="android.accessibilityservice.AccessibilityService" />
            </intent-filter>
            <meta-data
                android:name="android.accessibilityservice"
                android:resource="@xml/aura_accessibility_config" />
        </service>
        <service
            android:name=".NotificationsService\""""
    assert old_mf in s, "AndroidManifest NotificationsService hook not found"
    s = s.replace(old_mf, new_mf, 1)

pp_xml = os.path.join(src, "TMessagesProj/src/main/res/xml/provider_paths.xml")
with open(pp_xml, "r", encoding="utf-8") as f:
    pp_s = f.read()
old_pp = '    <files-path name="cache" path="/cache/"/>'
new_pp = '    <files-path name="cache" path="/cache/"/>\n    <cache-path name="app_cache" path="."/>\n    <external-files-path name="ext_files" path="."/>'
assert old_pp in pp_s, "provider_paths.xml cache-path hook not found"
with open(pp_xml, "w", encoding="utf-8") as f:
    f.write(pp_s.replace(old_pp, new_pp, 1))

old_swap_act = '        <activity\n            android:name="org.auragram.AuraSwapActivity"'
new_swap_act = '        <activity\n            android:name="org.auragram.AuraSwapActivity"\n            android:configChanges="orientation|screenSize|screenLayout|smallestScreenSize|uiMode|keyboardHidden"'
assert old_swap_act in s, "AndroidManifest AuraSwapActivity hook not found"
swap_end_idx = s.find("/>", s.find(old_swap_act))
swap_tag = s[s.find(old_swap_act):swap_end_idx] if swap_end_idx > 0 else ""
if 'android:configChanges=' not in swap_tag:
    s = s.replace(old_swap_act, new_swap_act, 1)

if "org.auragram.AuraMcpOAuthActivity" not in s:
    old_act_end = "    </application>"
    new_act_end = """        <activity
            android:name="org.auragram.AuraMcpOAuthActivity"
            android:exported="true"
            android:launchMode="singleTop"
            android:theme="@android:style/Theme.Translucent.NoTitleBar">
            <intent-filter>
                <action android:name="android.intent.action.VIEW" />
                <category android:name="android.intent.category.DEFAULT" />
                <category android:name="android.intent.category.BROWSABLE" />
                <data android:scheme="auragram" android:host="mcp-oauth" />
            </intent-filter>
        </activity>
        <activity
            android:name="org.auragram.AuraEntryActivity"
            android:exported="true"
            android:label="Ask Aura AI"
            android:launchMode="singleTop"
            android:theme="@android:style/Theme.Translucent.NoTitleBar">
            <intent-filter>
                <action android:name="android.intent.action.SEND" />
                <category android:name="android.intent.category.DEFAULT" />
                <data android:mimeType="text/plain" />
                <data android:mimeType="image/*" />
                <data android:mimeType="application/pdf" />
                <data android:mimeType="*/*" />
            </intent-filter>
            <intent-filter>
                <action android:name="android.intent.action.VIEW" />
                <category android:name="android.intent.category.DEFAULT" />
                <category android:name="android.intent.category.BROWSABLE" />
                <data android:scheme="auragram" android:host="shortcut" />
            </intent-filter>
        </activity>

    </application>"""
    assert old_act_end in s, "AndroidManifest </application> hook not found"
    s = s.replace(old_act_end, new_act_end, 1)

import re as _aura_re
_q_match = _aura_re.search(r"<queries>[\s\S]*?</queries>", s)
_launcher_q = """        <intent>
            <action android:name="android.intent.action.MAIN" />
            <category android:name="android.intent.category.LAUNCHER" />
        </intent>"""
if _q_match:
    if "android.intent.category.LAUNCHER" not in _q_match.group(0):
        _q_new = _q_match.group(0).replace("<queries>", "<queries>\n" + _launcher_q, 1)
        s = s[:_q_match.start()] + _q_new + s[_q_match.end():]
elif "<application" in s:
    s = s.replace("<application", "    <queries>\n" + _launcher_q + "\n    </queries>\n\n    <application", 1)
_q_verify = _aura_re.search(r"<queries>[\s\S]*?</queries>", s)
assert _q_verify and "android.intent.category.LAUNCHER" in _q_verify.group(0), "AndroidManifest <queries> LAUNCHER hook failed"

with open(mf, "w", encoding="utf-8") as f:
    f.write(s)

# 23. Handle Keep-Alive Queue auto-resume after :swap reboot in LaunchActivity.java
laj = os.path.join(src, "TMessagesProj/src/main/java/org/telegram/ui/LaunchActivity.java")
with open(laj, "r", encoding="utf-8") as f:
    s = f.read()
old_laj = """        int auraPendingLoginSlot = -1;
        if (auraBootState != null) {
            int selSlot = auraBootState.optInt("selectSlot", -1);
            auraPendingLoginSlot = auraBootState.optInt("openLoginSlot", -1);"""
new_laj = """        int auraPendingLoginSlot = -1;
        boolean auraOpenKeepAlive = false;
        if (auraBootState != null) {
            int selSlot = auraBootState.optInt("selectSlot", -1);
            auraPendingLoginSlot = auraBootState.optInt("openLoginSlot", -1);
            auraOpenKeepAlive = auraBootState.optBoolean("openVaultKeepAlive", false);"""
assert old_laj in s, "LaunchActivity keep-alive state hook not found"
s = s.replace(old_laj, new_laj, 1)

old_laj_post = """        currentAccount = UserConfig.selectedAccount;
        if (auraPendingLoginSlot >= 0 && auraPendingLoginSlot < UserConfig.MAX_ACCOUNT_COUNT) {"""
new_laj_post = """        currentAccount = UserConfig.selectedAccount;
        org.auragram.AuraRemoteControl.resumeAfterSwapIfNeeded(this);
        org.telegram.messenger.Utilities.globalQueue.postRunnable(() -> {
            org.auragram.AuraAiWorkspace.syncLoopSchedule(this);
            org.auragram.AuraFirebaseCloud.scheduleAutoBackupJob(this);
            org.auragram.AuraEntryActivity.publishAppShortcuts(this);
        });
        org.auragram.AuraEntryActivity.consumePendingAction(this);
        if (auraOpenKeepAlive) {
            AndroidUtilities.runOnUIThread(() -> {
                try {
                    presentFragment(new org.auragram.AuraAccountVaultActivity(false, true));
                } catch (Throwable ignore) {
                }
            }, 650);
        }
        if (auraPendingLoginSlot >= 0 && auraPendingLoginSlot < UserConfig.MAX_ACCOUNT_COUNT) {"""
assert old_laj_post in s, "LaunchActivity keep-alive fragment launch hook not found"
s = s.replace(old_laj_post, new_laj_post, 1)
with open(laj, "w", encoding="utf-8") as f:
    f.write(s)

# 24. Stop annoying Auto Contact Sync + clear stale dialog pagination offsets on fresh cache4.db
uc_p = os.path.join(src, "TMessagesProj/src/main/java/org/telegram/messenger/UserConfig.java")
with open(uc_p, "r", encoding="utf-8") as f:
    s = f.read()
for old_u, new_u, tag in [
    ("    public boolean syncContacts = true;", "    public boolean syncContacts = !org.auragram.AuraConfig.disableAutoContactSync;", "UserConfig field"),
    ('            syncContacts = preferences.getBoolean("syncContacts", true);', '            syncContacts = !org.auragram.AuraConfig.disableAutoContactSync && preferences.getBoolean("syncContacts", false);', "UserConfig load"),
    ("        syncContacts = true;\n        showCallsTab = false;", "        syncContacts = !org.auragram.AuraConfig.disableAutoContactSync;\n        showCallsTab = false;", "UserConfig reset"),
]:
    assert old_u in s, f"{tag} hook not found"
    s = s.replace(old_u, new_u, 1)
with open(uc_p, "w", encoding="utf-8") as f:
    f.write(s)

la_p = os.path.join(src, "TMessagesProj/src/main/java/org/telegram/ui/LoginActivity.java")
with open(la_p, "r", encoding="utf-8") as f:
    s = f.read()
for old_l, new_l, tag in [
    ("    private boolean syncContacts = true;", "    private boolean syncContacts = !org.auragram.AuraConfig.disableAutoContactSync;", "LoginActivity field"),
    ('            syncContacts = savedInstanceState.getInt("syncContacts", 1) == 1;', '            syncContacts = !org.auragram.AuraConfig.disableAutoContactSync && savedInstanceState.getInt("syncContacts", 0) == 1;', "LoginActivity bundle"),
    ("        UserConfig.getInstance(currentAccount).syncContacts = syncContacts;", "        UserConfig.getInstance(currentAccount).syncContacts = !org.auragram.AuraConfig.disableAutoContactSync && syncContacts;", "LoginActivity apply"),
]:
    assert old_l in s, f"{tag} hook not found"
    s = s.replace(old_l, new_l, 1)
with open(la_p, "w", encoding="utf-8") as f:
    f.write(s)

cc_p = os.path.join(src, "TMessagesProj/src/main/java/org/telegram/messenger/ContactsController.java")
with open(cc_p, "r", encoding="utf-8") as f:
    s = f.read()
for old_c, new_c, tag in [
    (
        "                if (systemAccount == null) {\n                    try {\n                        systemAccount = new Account(\"\" + getUserConfig().getClientUserId(), \"org.telegram.messenger\");\n                        am.addAccountExplicitly(systemAccount, \"\", null);",
        "                if (systemAccount == null && !org.auragram.AuraConfig.disableAutoContactSync) {\n                    try {\n                        systemAccount = new Account(\"\" + getUserConfig().getClientUserId(), \"org.telegram.messenger\");\n                        am.addAccountExplicitly(systemAccount, \"\", null);",
        "ContactsController checkAppAccount systemAccount",
    ),
    (
        "    public void checkContacts() {\n        Utilities.globalQueue.postRunnable(() -> {",
        "    public void checkContacts() {\n        if (org.auragram.AuraConfig.disableAutoContactSync) {\n            return;\n        }\n        Utilities.globalQueue.postRunnable(() -> {",
        "ContactsController checkContacts",
    ),
    (
        "    public void forceImportContacts() {\n        Utilities.globalQueue.postRunnable(() -> {",
        "    public void forceImportContacts() {\n        if (org.auragram.AuraConfig.disableAutoContactSync) {\n            return;\n        }\n        Utilities.globalQueue.postRunnable(() -> {",
        "ContactsController forceImportContacts",
    ),
    (
        "    public void syncPhoneBookByAlert(final HashMap<String, Contact> contacts, final boolean first, final boolean schedule, final boolean cancel) {",
        "    public void syncPhoneBookByAlert(final HashMap<String, Contact> contacts, final boolean first, final boolean schedule, final boolean cancel) {\n        if (org.auragram.AuraConfig.disableAutoContactSync) {\n            return;\n        }",
        "ContactsController syncPhoneBookByAlert",
    ),
    (
        "    public HashMap<String, Contact> readContactsFromPhoneBook() {\n        if (!getUserConfig().syncContacts) {",
        "    public HashMap<String, Contact> readContactsFromPhoneBook() {\n        if (org.auragram.AuraConfig.disableAutoContactSync || !getUserConfig().syncContacts) {",
        "ContactsController readContactsFromPhoneBook",
    ),
    (
        "    protected void performSyncPhoneBook(final HashMap<String, Contact> contactHashMap, final boolean request, final boolean first, final boolean schedule, final boolean force, final boolean checkCount, final boolean canceled) {\n        if (!first && !contactsBookLoaded) {",
        "    protected void performSyncPhoneBook(final HashMap<String, Contact> contactHashMap, final boolean request, final boolean first, final boolean schedule, final boolean force, final boolean checkCount, final boolean canceled) {\n        if (org.auragram.AuraConfig.disableAutoContactSync) {\n            Utilities.stageQueue.postRunnable(() -> {\n                contactsBookSPhones = new HashMap<>();\n                contactsBook = new HashMap<>();\n                contactsSyncInProgress = false;\n                contactsBookLoaded = true;\n                if (first) {\n                    contactsLoaded = true;\n                }\n                if (!delayedContactsUpdate.isEmpty() && contactsLoaded) {\n                    applyContactsUpdates(delayedContactsUpdate, null, null, null);\n                    delayedContactsUpdate.clear();\n                }\n                AndroidUtilities.runOnUIThread(() -> {\n                    mergePhonebookAndTelegramContacts(new HashMap<>(), new ArrayList<>(), new HashMap<>());\n                    getNotificationCenter().postNotificationName(NotificationCenter.contactsDidLoad);\n                });\n            });\n            return;\n        }\n        if (!first && !contactsBookLoaded) {",
        "ContactsController performSyncPhoneBook",
    ),
]:
    assert old_c in s, f"{tag} hook not found"
    s = s.replace(old_c, new_c, 1)
old_del_acc = """                    try {
                        systemAccount = new Account("" + getUserConfig().getClientUserId(), "org.telegram.messenger");
                        am.addAccountExplicitly(systemAccount, "", null);
                    } catch (Exception ignore) {

                    }
                    getMessagesStorage().putCachedPhoneBook"""
new_del_acc = """                    if (!org.auragram.AuraConfig.disableAutoContactSync) {
                        try {
                            systemAccount = new Account("" + getUserConfig().getClientUserId(), "org.telegram.messenger");
                            am.addAccountExplicitly(systemAccount, "", null);
                        } catch (Exception ignore) {

                        }
                    }
                    getMessagesStorage().putCachedPhoneBook"""
assert old_del_acc in s, "ContactsController deleteAllContacts systemAccount hook not found"
s = s.replace(old_del_acc, new_del_acc, 1)
with open(cc_p, "w", encoding="utf-8") as f:
    f.write(s)

ca_p = os.path.join(src, "TMessagesProj/src/main/java/org/telegram/ui/ContactsActivity.java")
with open(ca_p, "r", encoding="utf-8") as f:
    s = f.read()
old_ca = "        checkPermission = UserConfig.getInstance(currentAccount).syncContacts;"
new_ca = "        checkPermission = !org.auragram.AuraConfig.disableAutoContactSync && UserConfig.getInstance(currentAccount).syncContacts;"
assert old_ca in s, "ContactsActivity checkPermission hook not found"
with open(ca_p, "w", encoding="utf-8") as f:
    f.write(s.replace(old_ca, new_ca, 1))

da_p = os.path.join(src, "TMessagesProj/src/main/java/org/telegram/ui/DialogsActivity.java")
with open(da_p, "r", encoding="utf-8") as f:
    s = f.read()
for old_d, new_d, tag in [
    (
        "                        } else if (hasNotContactsPermission && askAboutContacts && getUserConfig().syncContacts && activity.shouldShowRequestPermissionRationale(Manifest.permission.READ_CONTACTS)) {",
        "                        } else if (!org.auragram.AuraConfig.disableAutoContactSync && hasNotContactsPermission && askAboutContacts && getUserConfig().syncContacts && activity.shouldShowRequestPermissionRationale(Manifest.permission.READ_CONTACTS)) {",
        "DialogsActivity rationale contact permission",
    ),
    (
        "        if (getUserConfig().syncContacts && askAboutContacts && activity.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {",
        "        if (!org.auragram.AuraConfig.disableAutoContactSync && getUserConfig().syncContacts && askAboutContacts && activity.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {",
        "DialogsActivity askForPermissions contact",
    ),
]:
    assert old_d in s, f"{tag} hook not found"
    s = s.replace(old_d, new_d, 1)
with open(da_p, "w", encoding="utf-8") as f:
    f.write(s)

ms_p = os.path.join(src, "TMessagesProj/src/main/java/org/telegram/messenger/MessagesStorage.java")
with open(ms_p, "r", encoding="utf-8") as f:
    s = f.read()
old_ms = """            if (createTable) {
                if (BuildVars.LOGS_ENABLED) {
                    FileLog.d("create new database");
                }
                createTables(database);"""
new_ms = """            if (createTable) {
                if (BuildVars.LOGS_ENABLED) {
                    FileLog.d("create new database");
                }
                createTables(database);
                org.auragram.AuraVaultManager.resetStaleDialogOffsets(currentAccount);"""
assert old_ms in s, "MessagesStorage fresh DB resetStaleDialogOffsets hook not found"
with open(ms_p, "w", encoding="utf-8") as f:
    f.write(s.replace(old_ms, new_ms, 1))

# 26. Add modern SSH2/SFTP dependency (com.github.mwiede:jsch) for VPS / Instabox SSH Manager
bg_p = os.path.join(src, "TMessagesProj/build.gradle")
with open(bg_p, "r", encoding="utf-8") as f:
    bg_s = f.read()
if "com.github.mwiede:jsch" not in bg_s:
    assert "dependencies {" in bg_s, "TMessagesProj/build.gradle dependencies hook not found"
    bg_s = bg_s.replace("dependencies {", "dependencies {\n    implementation 'com.github.mwiede:jsch:0.2.21'", 1)
    with open(bg_p, "w", encoding="utf-8") as f:
        f.write(bg_s)

# 27. Official Telegram Wallet (@wallet fallback in DialogsActivity menu) + graceful Passkey AssetLinks guidance
with open(da_p, "r", encoding="utf-8") as f:
    da_s = f.read()
old_da_wallet = """        } else {
            TLRPC.TL_attachMenuBots menuBots = MediaDataController.getInstance(UserConfig.selectedAccount).getAttachMenuBots();
            if (launchActivity != null && menuBots != null && menuBots.bots != null && !menuBots.bots.isEmpty()) {
                for (TLRPC.TL_attachMenuBot attachMenuBot : menuBots.bots) {
                    if (attachMenuBot.show_in_side_menu) {
                        io.addBot(attachMenuBot, () -> {"""
new_da_wallet = """        } else {
            boolean auraHasWalletBot = false;
            TLRPC.TL_attachMenuBots menuBots = MediaDataController.getInstance(UserConfig.selectedAccount).getAttachMenuBots();
            if (launchActivity != null && menuBots != null && menuBots.bots != null && !menuBots.bots.isEmpty()) {
                for (TLRPC.TL_attachMenuBot attachMenuBot : menuBots.bots) {
                    if (attachMenuBot.show_in_side_menu) {
                        if (attachMenuBot.bot_id == 1985737506L || "wallet".equalsIgnoreCase(attachMenuBot.short_name) || "walt".equalsIgnoreCase(attachMenuBot.short_name)) {
                            auraHasWalletBot = true;
                        }
                        io.addBot(attachMenuBot, () -> {"""
assert old_da_wallet in da_s, "DialogsActivity wallet menu start hook not found"
da_s = da_s.replace(old_da_wallet, new_da_wallet, 1)

old_da_wallet_end = """                        }, () -> BotWebViewSheet.deleteBot(currentAccount, attachMenuBot.bot_id, null));
                    }
                }
            }
        }
        if (getMessagesController().callsTabShown()) {"""
new_da_wallet_end = """                        }, () -> BotWebViewSheet.deleteBot(currentAccount, attachMenuBot.bot_id, null));
                    }
                }
            }
            if (!auraHasWalletBot) {
                io.add(R.drawable.ic_gram, "Wallet", () -> {
                    Browser.openUrl(getContext(), "https://t.me/wallet?startapp");
                });
            }
        }
        if (getMessagesController().callsTabShown()) {"""
assert old_da_wallet_end in da_s, "DialogsActivity wallet menu end hook not found"
da_s = da_s.replace(old_da_wallet_end, new_da_wallet_end, 1)
with open(da_p, "w", encoding="utf-8") as f:
    f.write(da_s)

pc_p = os.path.join(src, "TMessagesProj/src/main/java/org/telegram/messenger/PasskeysController.java")
with open(pc_p, "r", encoding="utf-8") as f:
    pc_s = f.read()
old_pc_create = """                        } else if (err2 != null) {
                            FileLog.e(err2);
                            AndroidUtilities.runOnUIThread(() -> {
                                done.run(null, err2.getMessage());
                            });
                            return;
                        }"""
new_pc_create = """                        } else if (err2 != null) {
                            FileLog.e(err2);
                            final String rawMsg = err2.getMessage();
                            final String rawType = (err2 instanceof androidx.credentials.exceptions.CreateCredentialException) ? ((androidx.credentials.exceptions.CreateCredentialException) err2).getType() : err2.getClass().getSimpleName();
                            final String low = ((rawType != null ? rawType : "") + " " + (rawMsg != null ? rawMsg : "")).toLowerCase(java.util.Locale.US);
                            final boolean assetErr = low.contains("origin") || low.contains("asset") || low.contains("not allowed") || low.contains("not_allowed") || low.contains("privileged") || low.contains("28436") || low.contains("calling app") || low.contains("relying party") || low.contains("sha");
                            final String friendly = assetErr ? "AURA_PASSKEY_RESTRICTED" : rawMsg;
                            AndroidUtilities.runOnUIThread(() -> {
                                done.run(null, friendly);
                            });
                            return;
                        }"""
assert old_pc_create in pc_s, "PasskeysController create error hook not found"
pc_s = pc_s.replace(old_pc_create, new_pc_create, 1)

old_pc_login = """                        } else if (err2 != null) {
                            done.run(0L, null, err2.getMessage());
                        }"""
new_pc_login = """                        } else if (err2 != null) {
                            final String rawMsg = err2.getMessage();
                            final String rawType = err2.getType();
                            final String low = ((rawType != null ? rawType : "") + " " + (rawMsg != null ? rawMsg : "")).toLowerCase(java.util.Locale.US);
                            final boolean assetErr = low.contains("origin") || low.contains("asset") || low.contains("not allowed") || low.contains("not_allowed") || low.contains("privileged") || low.contains("28436") || low.contains("calling app") || low.contains("relying party") || low.contains("sha");
                            final String friendly = assetErr ? "AURA_PASSKEY_RESTRICTED" : rawMsg;
                            done.run(0L, null, friendly);
                        }"""
assert old_pc_login in pc_s, "PasskeysController login error hook not found"
pc_s = pc_s.replace(old_pc_login, new_pc_login, 1)
with open(pc_p, "w", encoding="utf-8") as f:
    f.write(pc_s)

pka_p = os.path.join(src, "TMessagesProj/src/main/java/org/telegram/ui/PasskeysActivity.java")
with open(pka_p, "r", encoding="utf-8") as f:
    pka_s = f.read()
old_pka_1 = """                    if ("EMPTY".equalsIgnoreCase(error)) {
                        new AlertDialog.Builder(getContext())
                            .setTitle(getString(R.string.PasskeyNoOptionsTitle))
                            .setMessage(getString(R.string.PasskeyNoOptionsText))
                            .setPositiveButton(getString(R.string.OK), null)
                            .show();
                        return;
                    }"""
new_pka_1 = """                    if ("AURA_PASSKEY_RESTRICTED".equalsIgnoreCase(error)) {
                        android.content.Context auraCtx = getContext();
                        if (auraCtx == null) return;
                        new AlertDialog.Builder(auraCtx)
                            .setTitle("Passkey Blocked by Provider")
                            .setMessage("Google Password Manager restricts passkeys to official Telegram. Use a third-party passkey manager (Bitwarden, KeePassDX, Proton Pass, 1Password) to create passkeys here — you can view and delete existing passkeys directly.")
                            .setPositiveButton(getString(R.string.OK), null)
                            .setNeutralButton("Passkey Settings", (di, wi) -> {
                                try {
                                    auraCtx.startActivity(new android.content.Intent(android.provider.Settings.ACTION_SYNC_SETTINGS));
                                } catch (Throwable ex) {
                                    try { auraCtx.startActivity(new android.content.Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS)); } catch (Throwable ignore) {}
                                }
                            })
                            .show();
                        return;
                    }
                    if ("EMPTY".equalsIgnoreCase(error)) {
                        new AlertDialog.Builder(getContext())
                            .setTitle(getString(R.string.PasskeyNoOptionsTitle))
                            .setMessage(getString(R.string.PasskeyNoOptionsText))
                            .setPositiveButton(getString(R.string.OK), null)
                            .show();
                        return;
                    }"""
assert old_pka_1 in pka_s, "PasskeysActivity EMPTY #1 hook not found"
pka_s = pka_s.replace(old_pka_1, new_pka_1, 1)

old_pka_2 = """                if ("EMPTY".equalsIgnoreCase(error)) {
                    new AlertDialog.Builder(context)
                        .setTitle(getString(R.string.PasskeyNoOptionsTitle))
                        .setMessage(getString(R.string.PasskeyNoOptionsText))
                        .setPositiveButton(getString(R.string.OK), null)
                        .setOnDismissListener((di) -> {
                            sheet.dismiss();
                        })
                        .show();
                    return;
                }"""
new_pka_2 = """                if ("AURA_PASSKEY_RESTRICTED".equalsIgnoreCase(error)) {
                    new AlertDialog.Builder(context)
                        .setTitle("Passkey Blocked by Provider")
                        .setMessage("Google Password Manager restricts passkeys to official Telegram. Use a third-party passkey manager (Bitwarden, KeePassDX, Proton Pass, 1Password) to create passkeys here — you can view and delete existing passkeys directly.")
                        .setPositiveButton(getString(R.string.OK), null)
                            .setNeutralButton("Passkey Settings", (di, wi) -> {
                                try {
                                    context.startActivity(new android.content.Intent(android.provider.Settings.ACTION_SYNC_SETTINGS));
                                } catch (Throwable ex) {
                                    try { context.startActivity(new android.content.Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS)); } catch (Throwable ignore) {}
                                }
                            })
                        .setOnDismissListener((di) -> sheet.dismiss())
                        .show();
                    return;
                }
                if ("EMPTY".equalsIgnoreCase(error)) {
                    new AlertDialog.Builder(context)
                        .setTitle(getString(R.string.PasskeyNoOptionsTitle))
                        .setMessage(getString(R.string.PasskeyNoOptionsText))
                        .setPositiveButton(getString(R.string.OK), null)
                        .setOnDismissListener((di) -> {
                            sheet.dismiss();
                        })
                        .show();
                    return;
                }"""
assert old_pka_2 in pka_s, "PasskeysActivity EMPTY #2 hook not found"
pka_s = pka_s.replace(old_pka_2, new_pka_2, 1)
with open(pka_p, "w", encoding="utf-8") as f:
    f.write(pka_s)

with open(la_p, "r", encoding="utf-8") as f:
    la_s = f.read()
old_la_pk = """                } else if (err != null) {
                    if (BuildVars.DEBUG_VERSION)
                        BulletinFactory.of(LoginActivity.this).showForError(err);
                    return;
                }"""
new_la_pk = """                } else if (err != null) {
                    if (clickedButton && "AURA_PASSKEY_RESTRICTED".equals(err) && getParentActivity() != null) {
                        new AlertDialog.Builder(getParentActivity())
                            .setTitle("Passkey Unavailable Here")
                            .setMessage("Google Password Manager restricts passkeys to official Telegram. Use a third-party passkey manager or sign in with QR Login.")
                            .setPositiveButton(getString(R.string.OK), null)
                            .setNeutralButton("QR Login", (di, wi) -> {
                                android.app.Activity auraAct = getParentActivity();
                                if (auraAct != null) {
                                    org.auragram.AuraLoginTools.showQrLoginDialog(LoginActivity.this, auraAct, currentAccount, res -> onAuthSuccess(res));
                                }
                            })
                            .show();
                        return;
                    }
                    if (clickedButton || BuildVars.DEBUG_VERSION)
                        BulletinFactory.of(LoginActivity.this).showForError(err);
                    return;
                }"""
assert old_la_pk in la_s, "LoginActivity passkey error hook not found"
with open(la_p, "w", encoding="utf-8") as f:
    f.write(la_s.replace(old_la_pk, new_la_pk, 1))

na_p = os.path.join(src, "TMessagesProj/src/main/java/org/telegram/ui/NewsActivity.java")
with open(na_p, "r", encoding="utf-8") as f:
    na_s = f.read()
old_na_field = "    private boolean savingCategories, destroyed, categoriesLoading, categoriesError, categoriesSaved;"
new_na_field = "    public boolean auraStandalone;\n    private boolean savingCategories, destroyed, categoriesLoading, categoriesError, categoriesSaved;"
assert old_na_field in na_s, "NewsActivity field hook not found"
na_s = na_s.replace(old_na_field, new_na_field, 1)

old_na_click = """                if (id == MODE_TOGGLE) setExpandedMode(!expandedMode);
                else if (id == -1 && NewsAds.CONSTRUCTOR) showAdsMenu(); // [NEWS-ADS] the trial ads' constructor in the left corner
                else if (id == -1) openNewsSettings(); // [NEWS-SETTINGS] the gear"""
new_na_click = """                if (id == MODE_TOGGLE) setExpandedMode(!expandedMode);
                else if (id == 9901) openNewsSettings();
                else if (id == -1 && auraStandalone) finishFragment();
                else if (id == -1 && NewsAds.CONSTRUCTOR) showAdsMenu(); // [NEWS-ADS] the trial ads' constructor in the left corner
                else if (id == -1) openNewsSettings(); // [NEWS-SETTINGS] the gear"""
assert old_na_click in na_s, "NewsActivity click hook not found"
na_s = na_s.replace(old_na_click, new_na_click, 1)

old_na_back = """        if (NewsAds.CONSTRUCTOR) {
            simpleActionBar.setBackButtonImage(R.drawable.msg_palette);
            simpleActionBar.setBackButtonContentDescription("Ad designs");
        } else {
            // [NEWS-SETTINGS] the left corner island opens News Settings
            simpleActionBar.setBackButtonImage(R.drawable.news_customize);
            simpleActionBar.setBackButtonContentDescription(getString(R.string.NewsSettings));
        }"""
new_na_back = """        if (auraStandalone) {
            menu.addItem(9901, R.drawable.news_customize);
            simpleActionBar.setBackButtonImage(R.drawable.ic_ab_back);
            simpleActionBar.setBackButtonContentDescription("Back");
        } else if (NewsAds.CONSTRUCTOR) {
            simpleActionBar.setBackButtonImage(R.drawable.msg_palette);
            simpleActionBar.setBackButtonContentDescription("Ad designs");
        } else {
            // [NEWS-SETTINGS] the left corner island opens News Settings
            simpleActionBar.setBackButtonImage(R.drawable.news_customize);
            simpleActionBar.setBackButtonContentDescription(getString(R.string.NewsSettings));
        }"""
assert old_na_back in na_s, "NewsActivity back button hook not found"
na_s = na_s.replace(old_na_back, new_na_back, 1)

_na_cnt = na_s.count("DialogsActivity.MAIN_TABS_HEIGHT_WITH_MARGINS")
assert _na_cnt == 5, f"Expected 5 MAIN_TABS_HEIGHT_WITH_MARGINS in NewsActivity, got {_na_cnt}"
na_s = na_s.replace("DialogsActivity.MAIN_TABS_HEIGHT_WITH_MARGINS", "(auraStandalone ? 0 : DialogsActivity.MAIN_TABS_HEIGHT_WITH_MARGINS)")
with open(na_p, "w", encoding="utf-8") as f:
    f.write(na_s)

# 28. Pro 3rd-Party Telegram Suite (v43.0):
# - Free Whole-Chat Translate top bar (zero Premium paywall)
# - Chat 3-dot Pro Tools: Jump to First Message, Copy Chat Link / ID, Delete My Messages
# - Hide Keyboard on Chat Scroll (ExteraGram / Cherrygram)
# - AyuGram / Nagram "deleted" timestamp badge on locally preserved deleted messages
# - Outgoing "Translate Input / Translate & Send" on Send button long-press + Confirm Send Sticker/GIF
with open(ca, "r", encoding="utf-8") as f:
    ca_s = f.read()

old_tr_bar = """                if (getUserConfig().isPremium() || currentChat != null && currentChat.autotranslation) {
                    getMessagesController().getTranslateController().toggleTranslatingDialog(getDialogId());"""
new_tr_bar = """                if (org.auragram.AuraConfig.freeTranslation || getUserConfig().isPremium() || currentChat != null && currentChat.autotranslation) {
                    getMessagesController().getTranslateController().toggleTranslatingDialog(getDialogId());"""
assert old_tr_bar in ca_s, "ChatActivity translateButton free hook not found"
ca_s = ca_s.replace(old_tr_bar, new_tr_bar, 1)

old_hdr_add = """            if (searchItem != null) {
                headerItem.lazilyAddSubItem(search, R.drawable.msg_search, LocaleController.getString(R.string.Search));
            }"""
new_hdr_add = """            if (searchItem != null) {
                headerItem.lazilyAddSubItem(search, R.drawable.msg_search, LocaleController.getString(R.string.Search));
            }
            if (!org.telegram.messenger.DialogObject.isEncryptedDialog(getDialogId())) {
                headerItem.lazilyAddSubItem(916, R.drawable.aura_ic_jump_top, "Jump to First Message");
            }
            headerItem.lazilyAddSubItem(917, R.drawable.msg_link, "Copy Chat Link / ID");
            headerItem.lazilyAddSubItem(919, R.drawable.aura_ic_sparkle, "Summarize Unread");
            if (currentChat != null && currentChat.megagroup && !ChatObject.isNotInChat(currentChat)) {
                headerItem.lazilyAddSubItem(918, R.drawable.msg_delete, "Delete My Messages");
            }"""
assert old_hdr_add in ca_s, "ChatActivity headerItem pro tools hook not found"
ca_s = ca_s.replace(old_hdr_add, new_hdr_add, 1)

old_hdr_click = """                } else if (id == search) {
                    openSearchWithText(isSupportedTags() ? "" : null);"""
new_hdr_click = """                } else if (id == search) {
                    openSearchWithText(isSupportedTags() ? "" : null);
                } else if (id == 916) {
                    org.auragram.AuraChatTools.jumpToFirstMessage(ChatActivity.this, currentAccount, getDialogId());
                } else if (id == 917) {
                    org.auragram.AuraChatTools.copyChatLinkOrId(ChatActivity.this, currentAccount, getDialogId());
                } else if (id == 919) {
                    org.auragram.AuraChatTools.summarizeUnreadChat(ChatActivity.this, currentAccount, getDialogId());
                } else if (id == 918) {
                    org.auragram.AuraChatTools.confirmDeleteMyMessages(ChatActivity.this, currentAccount, currentChat);"""
assert old_hdr_click in ca_s, "ChatActivity headerItem click hook not found"
ca_s = ca_s.replace(old_hdr_click, new_hdr_click, 1)

old_kb_scroll = """                    } else if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                        pollHintCell = null;"""
new_kb_scroll = """                    } else if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                        if (org.auragram.AuraConfig.hideKeyboardOnScroll && isKeyboardVisible() && getParentActivity() != null && getParentActivity().getCurrentFocus() != null) {
                            AndroidUtilities.hideKeyboard(getParentActivity().getCurrentFocus());
                        }
                        pollHintCell = null;"""
assert old_kb_scroll in ca_s, "ChatActivity hideKeyboardOnScroll hook not found"
ca_s = ca_s.replace(old_kb_scroll, new_kb_scroll, 1)

# 28a. Unlock top "Translate to <Language>" bar immediately for all non-Premium accounts
old_show_tr = """        boolean showTranslate = (
            getUserConfig().isPremium() || currentChat != null && currentChat.autotranslation ?
                getMessagesController().getTranslateController().isDialogTranslatable(getDialogId()) && !getMessagesController().getTranslateController().isTranslateDialogHidden(getDialogId()) :"""
new_show_tr = """        boolean showTranslate = (
            org.auragram.AuraConfig.freeTranslation || getUserConfig().isPremium() || currentChat != null && currentChat.autotranslation ?
                getMessagesController().getTranslateController().isDialogTranslatable(getDialogId()) && !getMessagesController().getTranslateController().isTranslateDialogHidden(getDialogId()) :"""
assert old_show_tr in ca_s, "ChatActivity showTranslate hook not found"
ca_s = ca_s.replace(old_show_tr, new_show_tr, 1)

# 28a2. Instant live "deleted <time>" cell refresh in ChatActivity updateInterfaces
old_upd_if = """        } else if (id == NotificationCenter.updateInterfaces) {
            int updateMask = (Integer) args[0];"""
new_upd_if = """        } else if (id == NotificationCenter.updateInterfaces) {
            int updateMask = (Integer) args[0];
            if (args.length > 1 && "aura_deleted".equals(args[1])) {
                updateVisibleRows(msg -> org.auragram.AuraChatTools.isMessageDeleted(msg));
            }"""
assert old_upd_if in ca_s, "ChatActivity updateInterfaces aura_deleted hook not found"
ca_s = ca_s.replace(old_upd_if, new_upd_if, 1)

with open(ca, "w", encoding="utf-8") as f:
    f.write(ca_s)

# 28a3. Unlock all 3 isPremium() gates in TranslateButton.java so non-Premium users get the customize menu & icon
tb_p = os.path.join(src, "TMessagesProj/src/main/java/org/telegram/ui/Components/TranslateButton.java")
with open(tb_p, "r", encoding="utf-8") as f:
    tb_s = f.read()

old_tb1 = "if (UserConfig.getInstance(currentAccount).isPremium() || chat != null && chat.autotranslation) {"
new_tb1 = "if (org.auragram.AuraConfig.freeTranslation || UserConfig.getInstance(currentAccount).isPremium() || chat != null && chat.autotranslation) {"
assert tb_s.count(old_tb1) == 1, f"TranslateButton hook 1 count={tb_s.count(old_tb1)}"
tb_s = tb_s.replace(old_tb1, new_tb1, 1)

old_tb2 = "if (UserConfig.getInstance(currentAccount).isPremium() && detectedLanguageNameAccusative != null) {"
new_tb2 = "if ((org.auragram.AuraConfig.freeTranslation || UserConfig.getInstance(currentAccount).isPremium()) && detectedLanguageNameAccusative != null) {"
assert tb_s.count(old_tb2) == 1, f"TranslateButton hook 2 count={tb_s.count(old_tb2)}"
tb_s = tb_s.replace(old_tb2, new_tb2, 1)

old_tb3 = "menuView.setImageResource(UserConfig.getInstance(currentAccount).isPremium() || chat != null && chat.autotranslation ? R.drawable.msg_mini_customize : R.drawable.msg_close);"
new_tb3 = "menuView.setImageResource(org.auragram.AuraConfig.freeTranslation || UserConfig.getInstance(currentAccount).isPremium() || chat != null && chat.autotranslation ? R.drawable.msg_mini_customize : R.drawable.msg_close);"
assert tb_s.count(old_tb3) == 1, f"TranslateButton hook 3 count={tb_s.count(old_tb3)}"
tb_s = tb_s.replace(old_tb3, new_tb3, 1)

with open(tb_p, "w", encoding="utf-8") as f:
    f.write(tb_s)

# 28b. ChatMessageCell: subtle "deleted" timestamp badge for locally preserved deleted messages
cmc_p = os.path.join(src, "TMessagesProj/src/main/java/org/telegram/ui/Cells/ChatMessageCell.java")
with open(cmc_p, "r", encoding="utf-8") as f:
    cmc_s = f.read()
old_cmc_time = """    public static String timeString(MessageObject current, MessageObject message, boolean edited, int editDate) {"""
new_cmc_time = """    public static String timeString(MessageObject current, MessageObject message, boolean edited, int editDate) {
        return org.auragram.AuraChatTools.formatTimeWithDeletedBadge(current, timeStringAuraBase(current, message, edited, editDate));
    }

    private static String timeStringAuraBase(MessageObject current, MessageObject message, boolean edited, int editDate) {"""
assert old_cmc_time in cmc_s, "ChatMessageCell timeString deleted badge hook not found"
with open(cmc_p, "w", encoding="utf-8") as f:
    f.write(cmc_s.replace(old_cmc_time, new_cmc_time, 1))

# 28c. ChatActivityEnterView: Outgoing "Translate Input / Translate & Send" + Confirm Send Sticker & GIF
caev_p = os.path.join(src, "TMessagesProj/src/main/java/org/telegram/ui/Components/ChatActivityEnterView.java")
with open(caev_p, "r", encoding="utf-8") as f:
    caev_s = f.read()

old_caev_preview = """        options.setupSelectors();
        if (sendWhenOnlineButton != null) {"""
new_caev_preview = """        if (parentFragment != null && getFieldText() != null && getFieldText().toString().trim().length() > 0) {
            options.add(R.drawable.msg_translate, "Translate Input", () -> {
                if (messageSendPreview != null) {
                    messageSendPreview.dismiss(true);
                    messageSendPreview = null;
                }
                org.auragram.AuraChatTools.showOutgoingTranslateSheet(parentFragment, ChatActivityEnterView.this, () -> sendMessageInternal(true, 0, 0, 0, true));
            });
        }
        options.setupSelectors();
        if (sendWhenOnlineButton != null) {"""
assert old_caev_preview in caev_s, "ChatActivityEnterView MessageSendPreview Translate Input hook not found"
caev_s = caev_s.replace(old_caev_preview, new_caev_preview, 1)

old_caev_legacy = """                sendPopupWindow = new ActionBarPopupWindow(sendPopupLayout, LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT) {"""
new_caev_legacy = """                if (parentFragment != null && getFieldText() != null && getFieldText().toString().trim().length() > 0) {
                    ActionBarMenuSubItem auraTrBtn = new ActionBarMenuSubItem(getContext(), false, true, resourcesProvider);
                    auraTrBtn.setTextAndIcon("Translate Input", R.drawable.msg_translate);
                    auraTrBtn.setMinimumWidth(dp(196));
                    auraTrBtn.setOnClickListener(v -> {
                        if (sendPopupWindow != null && sendPopupWindow.isShowing()) {
                            sendPopupWindow.dismiss();
                        }
                        org.auragram.AuraChatTools.showOutgoingTranslateSheet(parentFragment, ChatActivityEnterView.this, () -> sendMessageInternal(true, 0, 0, 0, true));
                    });
                    sendPopupLayout.addView(auraTrBtn, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, DEFAULT_HEIGHT));
                }
                sendPopupWindow = new ActionBarPopupWindow(sendPopupLayout, LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT) {"""
assert old_caev_legacy in caev_s, "ChatActivityEnterView legacy sendPopup Translate Input hook not found"
caev_s = caev_s.replace(old_caev_legacy, new_caev_legacy, 1)

old_caev_sticker = """    public void onStickerSelected(TLRPC.Document sticker, String query, Object parent, MessageObject.SendAnimationData sendAnimationData, boolean clearsInputField, boolean notify, int scheduleDate, int scheduleRepeatPeriod) {
        if (isLiveComment) return;"""
new_caev_sticker = """    public void onStickerSelected(TLRPC.Document sticker, String query, Object parent, MessageObject.SendAnimationData sendAnimationData, boolean clearsInputField, boolean notify, int scheduleDate, int scheduleRepeatPeriod) {
        if (isLiveComment) return;
        if (org.auragram.AuraConfig.confirmSendSticker && !org.auragram.AuraChatTools.confirmSendBypass && parentActivity != null) {
            org.auragram.AuraChatTools.confirmSendMediaIfEnabled(parentActivity, "Sticker", () -> {
                org.auragram.AuraChatTools.confirmSendBypass = true;
                try {
                    onStickerSelected(sticker, query, parent, sendAnimationData, clearsInputField, notify, scheduleDate, scheduleRepeatPeriod);
                } finally {
                    org.auragram.AuraChatTools.confirmSendBypass = false;
                }
            });
            return;
        }"""
assert old_caev_sticker in caev_s, "ChatActivityEnterView confirmSendSticker hook not found"
caev_s = caev_s.replace(old_caev_sticker, new_caev_sticker, 1)

old_caev_gif = """            public void onGifSelected(View view, Object gif, String query, Object parent, boolean notify, int scheduleDate, int scheduleRepeatPeriod, MediaController.PhotoEntry entry, boolean invertMedia) {
                if (replyingQuote != null && parentFragment != null && replyingQuote.outdated) {"""
new_caev_gif = """            public void onGifSelected(View view, Object gif, String query, Object parent, boolean notify, int scheduleDate, int scheduleRepeatPeriod, MediaController.PhotoEntry entry, boolean invertMedia) {
                if (org.auragram.AuraConfig.confirmSendSticker && !org.auragram.AuraChatTools.confirmSendBypass && parentActivity != null) {
                    org.auragram.AuraChatTools.confirmSendMediaIfEnabled(parentActivity, "GIF", () -> {
                        org.auragram.AuraChatTools.confirmSendBypass = true;
                        try {
                            onGifSelected(view, gif, query, parent, notify, scheduleDate, scheduleRepeatPeriod, entry, invertMedia);
                        } finally {
                            org.auragram.AuraChatTools.confirmSendBypass = false;
                        }
                    });
                    return;
                }
                if (replyingQuote != null && parentFragment != null && replyingQuote.outdated) {"""
assert old_caev_gif in caev_s, "ChatActivityEnterView confirmSendGif hook not found"
caev_s = caev_s.replace(old_caev_gif, new_caev_gif, 1)

with open(caev_p, "w", encoding="utf-8") as f:
    f.write(caev_s)

# 29. AuraGram v45.7: LaunchActivity onResume pending share/shortcut hook + MessagesController Trigger Rules hook
with open(laj, "r", encoding="utf-8") as f:
    laj_s = f.read()
old_laj_resume = "        PipCoordinator.getInstance().onActivityResume(this);"
new_laj_resume = "        PipCoordinator.getInstance().onActivityResume(this);\n        org.auragram.AuraConfig.applyNameOrder();\n        org.auragram.AuraEntryActivity.consumePendingAction(this);"
assert old_laj_resume in laj_s, "LaunchActivity onResume hook not found"
with open(laj, "w", encoding="utf-8") as f:
    f.write(laj_s.replace(old_laj_resume, new_laj_resume, 1))

with open(mc, "r", encoding="utf-8") as f:
    mc_s = f.read()
old_mc_trig = "        getNotificationCenter().postNotificationName(NotificationCenter.didReceiveNewMessages, dialogId, messages, scheduled, mode);"
new_mc_trig = """        getNotificationCenter().postNotificationName(NotificationCenter.didReceiveNewMessages, dialogId, messages, scheduled, mode);
        if (!scheduled && mode == 0 && messages != null && !messages.isEmpty()) {
            org.auragram.AuraTriggerEngine.onIncomingMessages(currentAccount, dialogId, messages);
        }"""
assert old_mc_trig in mc_s, "MessagesController AuraTriggerEngine hook not found"
with open(mc, "w", encoding="utf-8") as f:
    f.write(mc_s.replace(old_mc_trig, new_mc_trig, 1))

print("Applied AuraGram v45.7 (Browser Profiles, Voice Talk Mode, Summarize Unread, Share to Aura AI, AI Workflows, Message Triggers, Faster web_fetch & App Shortcuts) cleanly!")
PY

if [ -n "${GOOGLE_SERVICES_JSON_BASE64:-}" ]; then
  echo "$GOOGLE_SERVICES_JSON_BASE64" | base64 -d > "$SRC_DIR/TMessagesProj/google-services.json"
  echo "$GOOGLE_SERVICES_JSON_BASE64" | base64 -d > "$SRC_DIR/TMessagesProj_AppStandalone/google-services.json"
  echo "Injected real Firebase google-services.json (com.auragram.messenger / aaa-aura)"
elif [ -f "$ROOT_DIR/../google-services.json" ]; then
  cp "$ROOT_DIR/../google-services.json" "$SRC_DIR/TMessagesProj/google-services.json"
  cp "$ROOT_DIR/../google-services.json" "$SRC_DIR/TMessagesProj_AppStandalone/google-services.json"
  echo "Copied local Firebase google-services.json"
else
  for gs in "$SRC_DIR/TMessagesProj/google-services.json" "$SRC_DIR/TMessagesProj_AppStandalone/google-services.json"; do
    [ -f "$gs" ] && sed -i 's/"org\.auragram\.messenger"/"com.auragram.messenger"/g' "$gs"
  done
  echo "Normalized fallback google-services.json package name to com.auragram.messenger"
fi

mkdir -p "$SRC_DIR/TMessagesProj/src/main/java/org/auragram"
cp "$ROOT_DIR/overlay/java/org/auragram/"*.java "$SRC_DIR/TMessagesProj/src/main/java/org/auragram/"
python3 - "$SRC_DIR/TMessagesProj/src/main/java/org/auragram/AuraConfig.java" << 'PY'
import os, re, sys
cfg_path = sys.argv[1]
raw_run = os.environ.get("GITHUB_RUN_NUMBER", "0").strip()
run_num = int(raw_run) if raw_run.isdigit() else 0
with open(cfg_path, "r", encoding="utf-8") as f:
    src = f.read()
src, n = re.subn(r"public static final int BUILD_NUMBER = \d+;", f"public static final int BUILD_NUMBER = {run_num};", src, count=1)
assert n == 1, "AuraConfig BUILD_NUMBER hook not found"
with open(cfg_path, "w", encoding="utf-8") as f:
    f.write(src)
print(f"Injected AuraConfig.BUILD_NUMBER = {run_num}")
PY
cp "$ROOT_DIR/overlay/res/drawable/"*.xml "$SRC_DIR/TMessagesProj/src/main/res/drawable/"
mkdir -p "$SRC_DIR/TMessagesProj/src/main/res/xml" "$SRC_DIR/TMessagesProj/src/main/res/values"
cp "$ROOT_DIR/overlay/res/xml/"*.xml "$SRC_DIR/TMessagesProj/src/main/res/xml/"
cp "$ROOT_DIR/overlay/res/values/"*.xml "$SRC_DIR/TMessagesProj/src/main/res/values/"
cp -r "$ROOT_DIR/overlay/res/standalone/"* "$SRC_DIR/TMessagesProj_AppStandalone/src/main/res/"

echo "==> 5. Wiring API credentials and keystore..."
cat << EOF > "$WORK_DIR/.env"
TELEGRAM_API_ID=${TELEGRAM_API_ID:?Missing TELEGRAM_API_ID}
TELEGRAM_API_HASH=${TELEGRAM_API_HASH:?Missing TELEGRAM_API_HASH}
EOF
chmod 600 "$WORK_DIR/.env"

if [ -n "${AURAGRAM_KEYSTORE_PATH:-}" ] && [ -f "$AURAGRAM_KEYSTORE_PATH" ]; then
  cp "$AURAGRAM_KEYSTORE_PATH" "$WORK_DIR/auragram.keystore"
elif [ -n "${AURAGRAM_KEYSTORE_BASE64:-}" ]; then
  echo "$AURAGRAM_KEYSTORE_BASE64" | base64 -d > "$WORK_DIR/auragram.keystore"
else
  if [ -n "${GITHUB_ACTIONS:-}" ]; then
    echo "ERROR: Missing AURAGRAM_KEYSTORE_BASE64 secret in CI — refusing to mint throwaway release keystore!" >&2
    exit 1
  fi
  keytool -genkeypair -v -keystore "$WORK_DIR/auragram.keystore" -alias auragram \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass auragram_release_2026 -keypass auragram_release_2026 \
    -dname "CN=AuraGram, OU=Personal, O=AuraGram, L=Earth, ST=World, C=US"
fi

if [ -n "${ANDROID_HOME:-}" ]; then
  printf "sdk.dir=%s\n" "$ANDROID_HOME" > "$SRC_DIR/local.properties"
fi

echo "==> 6. Compiling and signing AuraGram APK..."
(cd "$SRC_DIR" && chmod +x gradlew && ./gradlew :TMessagesProj_AppStandalone:assembleAfatStandalone --no-daemon --max-workers=3 -Djdk.tls.client.protocols=TLSv1.2)

APK_PATH="$(find "$SRC_DIR/TMessagesProj_AppStandalone/build/outputs/apk/afat/standalone" -maxdepth 2 -name "*.apk" | head -n 1)"
test -n "$APK_PATH" && test -f "$APK_PATH"
cp "$APK_PATH" "$OUT_DIR/AuraGram-v13.4.6-personal.apk"
ls -lh "$OUT_DIR/AuraGram-v13.4.6-personal.apk"
