#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WORK_DIR="${WORK_DIR:-$ROOT_DIR/.build_work}"
SRC_DIR="$WORK_DIR/src"
OUT_DIR="${OUT_DIR:-$ROOT_DIR/dist}"

mkdir -p "$WORK_DIR" "$OUT_DIR"

echo "==> 1. Downloading official Telegram Android APK for native engine libraries..."
curl -sL -o "$WORK_DIR/official-telegram.apk" "https://telegram.org/dl/android/apk"

echo "==> 2. Cloning official Telegram Android source code..."
if [ ! -d "$SRC_DIR/.git" ]; then
  git clone --depth 1 https://github.com/TelegramMessenger/Telegram-Android.git "$SRC_DIR"
  (cd "$SRC_DIR" && git submodule update --init --depth 1 TMessagesProj_Modules/jlatexmath TMessagesProj_Modules/media)
fi

echo "==> 3. Extracting official native libraries (arm64-v8a & armeabi-v7a)..."
mkdir -p "$SRC_DIR/TMessagesProj/src/main/jniLibs/arm64-v8a" "$SRC_DIR/TMessagesProj/src/main/jniLibs/armeabi-v7a"
unzip -j -o "$WORK_DIR/official-telegram.apk" "lib/arm64-v8a/libtmessages.49.so" "lib/arm64-v8a/libtwidget.so" -d "$SRC_DIR/TMessagesProj/src/main/jniLibs/arm64-v8a/"
unzip -j -o "$WORK_DIR/official-telegram.apk" "lib/armeabi-v7a/libtmessages.49.so" "lib/armeabi-v7a/libtwidget.so" -d "$SRC_DIR/TMessagesProj/src/main/jniLibs/armeabi-v7a/"

echo "==> 4. Applying AuraGram official-source patch and overlay..."
(cd "$SRC_DIR" && git apply --whitespace=nowarn "$ROOT_DIR/patches/telegram-13.4.6-auragram.patch")

python3 - "$SRC_DIR" << 'PY'
import os, sys
src = sys.argv[1]

# 1. Remove ALL Premium/Stars subscribe upsells app-wide via official Telegram flags
mc = os.path.join(src, "TMessagesProj/src/main/java/org/telegram/messenger/MessagesController.java")
with open(mc, "r", encoding="utf-8") as f:
    s = f.read()
old_mc = """    public boolean starsPurchaseAvailable() {
        return !config.starsLocked.get();
    }
    public boolean premiumFeaturesBlocked() {
        return config.premiumLocked.get() && !getUserConfig().isPremium();
    }
    public boolean premiumPurchaseBlocked() {
        return config.premiumLocked.get();
    }"""
new_mc = """    public boolean starsPurchaseAvailable() {
        return !org.auragram.AuraConfig.hidePremiumUpsells && !config.starsLocked.get();
    }
    public boolean premiumFeaturesBlocked() {
        return (org.auragram.AuraConfig.hidePremiumUpsells || config.premiumLocked.get()) && !getUserConfig().isPremium();
    }
    public boolean premiumPurchaseBlocked() {
        return org.auragram.AuraConfig.hidePremiumUpsells || config.premiumLocked.get();
    }"""
assert old_mc in s, "MessagesController hook not found"
with open(mc, "w", encoding="utf-8") as f:
    f.write(s.replace(old_mc, new_mc, 1))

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
        }
        startMessagingButton.setOnLongClickListener(v -> {
            org.telegram.ui.ActionBar.AlertDialog.Builder b = new org.telegram.ui.ActionBar.AlertDialog.Builder(v.getContext());
            b.setTitle("Telegram Test Server");
            b.setMessage("Switch to Telegram Test Backend for demo account login (+999662XXXX)?");
            b.setPositiveButton("Switch", (d, w) -> {
                ConnectionsManager.getInstance(currentAccount).switchBackend(true);
            });
            b.setNegativeButton("Cancel", null);
            showDialog(b.create());
            return true;
        });"""
assert old_theme in s, "IntroActivity theme hook not found"
s = s.replace(old_theme, new_theme, 1)

with open(ia, "w", encoding="utf-8") as f:
    f.write(s)

# 3. Wire AuraTranslator (Google / Yandex / Microsoft / With Original Text) into TranslateAlert2
ta = os.path.join(src, "TMessagesProj/src/main/java/org/telegram/ui/Components/TranslateAlert2.java")
with open(ta, "r", encoding="utf-8") as f:
    s = f.read()
old_ta = """    public static void alternativeTranslate(String text, String fromLng, String toLng, Utilities.Callback2<String, Boolean> done) {
        if (done == null) return;"""
new_ta = """    public static void alternativeTranslate(String text, String fromLng, String toLng, Utilities.Callback2<String, Boolean> done) {
        if (done == null) return;
        if (org.auragram.AuraConfig.freeTranslation && org.auragram.AuraConfig.translatorProvider != org.auragram.AuraTranslator.PROVIDER_TELEGRAM) {
            org.auragram.AuraTranslator.translate(text, fromLng, toLng, done);
            return;
        }"""
assert old_ta in s, "TranslateAlert2 hook not found"
with open(ta, "w", encoding="utf-8") as f:
    f.write(s.replace(old_ta, new_ta, 1))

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

# 5. Wire Prefer IPv6 in ConnectionsManager
cm = os.path.join(src, "TMessagesProj/src/main/java/org/telegram/tgnet/ConnectionsManager.java")
with open(cm, "r", encoding="utf-8") as f:
    s = f.read()
old_cm = '        forceTryIpV6 = mainPreferences.getBoolean("forceTryIpV6", false);'
new_cm = '        forceTryIpV6 = org.auragram.AuraConfig.preferIpv6 || mainPreferences.getBoolean("forceTryIpV6", false);'
assert old_cm in s, "ConnectionsManager IPv6 hook not found"
with open(cm, "w", encoding="utf-8") as f:
    f.write(s.replace(old_cm, new_cm, 1))

# 6. Integrate AuraGram Settings cleanly in SettingsActivity (exact Nekogram 13.4.6 slot below Language) + clean Shortcuts card
sa = os.path.join(src, "TMessagesProj/src/main/java/org/telegram/ui/SettingsActivity.java")
with open(sa, "r", encoding="utf-8") as f:
    s = f.read()

# Remove the earlier top-of-Settings AuraGram block so official Telegram's main Settings card stays 100% clean at the top!
old_top_block = '''        // AuraGram Personal Hub (native Telegram cells, zero emojis)
        items.add(UItem.asHeader("AuraGram"));
        int vaultTotal = org.auragram.AuraVaultManager.loadAccounts(getParentActivity() != null ? getParentActivity() : ApplicationLoader.applicationContext).size();
        items.add(SettingCell.Factory.of(901, IconBackgroundColors.BLUE.top, IconBackgroundColors.BLUE.bottom, R.drawable.settings_account, "Account Vault", vaultTotal + " accounts · max " + org.auragram.AuraConfig.maxActiveSlots + " active in RAM"));
        items.add(SettingCell.Factory.of(902, IconBackgroundColors.CYAN.top, IconBackgroundColors.CYAN.bottom, R.drawable.settings_data, "Cache & Auto-Clean", "Separate per-account cache · Auto-cleanup active"));
        items.add(SettingCell.Factory.of(903, IconBackgroundColors.GREEN.top, IconBackgroundColors.GREEN.bottom, R.drawable.settings_power, "AuraGram Settings", "Low-RAM 4/64 mode, Ad-Free, Privacy & Free Tools"));
        items.add(UItem.asShadow(null));'''
assert old_top_block in s, "SettingsActivity old top AuraGram block not found"
s = s.replace(old_top_block, "", 1)

# Insert clean standalone AuraGram Settings + Account Vault card right below Language (exact Neko Settings position!)
anchor_lang = '''        items.add(SettingCell.Factory.of(10, IconBackgroundColors.PURPLE.top, IconBackgroundColors.PURPLE.bottom, R.drawable.settings_language, getString(R.string.SettingsLanguage), LocaleController.getCurrentLanguageName()));

        items.add(UItem.asShadow(null));'''
new_after_lang = '''        items.add(SettingCell.Factory.of(10, IconBackgroundColors.PURPLE.top, IconBackgroundColors.PURPLE.bottom, R.drawable.settings_language, getString(R.string.SettingsLanguage), LocaleController.getCurrentLanguageName()));

        items.add(UItem.asShadow(null));

        int vaultTotal = org.auragram.AuraVaultManager.loadAccounts(getParentActivity() != null ? getParentActivity() : ApplicationLoader.applicationContext).size();
        items.add(SettingCell.Factory.of(903, 0xFF65CAFF, 0xFF1569CF, R.drawable.aura_ic_general, "AuraGram Settings"));
        items.add(SettingCell.Factory.of(901, IconBackgroundColors.CYAN.top, IconBackgroundColors.CYAN.bottom, R.drawable.aura_ic_vault, "Account Vault", null, vaultTotal > 0 ? String.valueOf(vaultTotal) : null));
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader("Shortcuts"));
        items.add(SettingCell.Factory.of(910, IconBackgroundColors.RED.top, IconBackgroundColors.RED.bottom, R.drawable.settings_account, "My Profile"));
        items.add(SettingCell.Factory.of(911, IconBackgroundColors.BLUE.top, IconBackgroundColors.BLUE.bottom, R.drawable.msg_saved, "Saved Messages"));
        items.add(SettingCell.Factory.of(912, IconBackgroundColors.ORANGE.top, IconBackgroundColors.ORANGE.bottom, R.drawable.msg_archive, "Archived Chats"));
        items.add(SettingCell.Factory.of(913, IconBackgroundColors.ORANGE_DEEP.top, IconBackgroundColors.ORANGE_DEEP.bottom, R.drawable.msg_contacts, "Contacts"));
        items.add(SettingCell.Factory.of(914, IconBackgroundColors.GREEN.top, IconBackgroundColors.GREEN.bottom, R.drawable.msg_calls, "Calls"));
        items.add(UItem.asShadow(null));'''
assert anchor_lang in s, "SettingsActivity Language anchor not found"
s = s.replace(anchor_lang, new_after_lang, 1)

old_sa_click = '''            case 903:
                presentSettingFragment(new org.auragram.AuraSettingsActivity());
                break;'''
new_sa_click = '''            case 903:
                presentSettingFragment(new org.auragram.AuraSettingsActivity());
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
                break;'''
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

old_la_spacer = '''            if (bottomMargin > 0 && !AndroidUtilities.isSmallScreen()) {
                Space bottomSpacer = new Space(context);'''
new_la_spacer = '''            if (activityMode == MODE_LOGIN) {
                TextView cloudRestoreBtn = new TextView(context);
                cloudRestoreBtn.setText("Restore via Email / Google (AuraGram Cloud)");
                cloudRestoreBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
                cloudRestoreBtn.setTypeface(AndroidUtilities.bold());
                cloudRestoreBtn.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText4));
                cloudRestoreBtn.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
                cloudRestoreBtn.setPadding(AndroidUtilities.dp(4), AndroidUtilities.dp(10), AndroidUtilities.dp(8), AndroidUtilities.dp(10));
                cloudRestoreBtn.setBackground(Theme.createRadSelectorDrawable(Theme.getColor(Theme.key_listSelector), AndroidUtilities.dp(8), AndroidUtilities.dp(8)));
                cloudRestoreBtn.setOnClickListener(v -> presentFragment(new org.auragram.AuraCloudActivity()));
                addView(cloudRestoreBtn, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.LEFT | Gravity.TOP, 20, 12, 92, 0));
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

# 11. Local Edit History in MessagesStorage.java
ms = os.path.join(src, "TMessagesProj/src/main/java/org/telegram/messenger/MessagesStorage.java")
with open(ms, "r", encoding="utf-8") as f:
    s = f.read()
old_ms = '''                    cursor = database.queryFinalized(String.format(Locale.US, "SELECT uid, read_state, custom_params FROM messages_v2 WHERE mid = %d AND uid = %d LIMIT 1", message.id, MessageObject.getDialogId(message)));
                    if (!cursor.next()) {
                        cursor.dispose();
                        return;
                    }
                    readState = cursor.intValue(1);
                    customParams = cursor.byteBufferValue(2);'''
new_ms = '''                    cursor = database.queryFinalized(String.format(Locale.US, "SELECT uid, read_state, custom_params, data FROM messages_v2 WHERE mid = %d AND uid = %d LIMIT 1", message.id, MessageObject.getDialogId(message)));
                    if (!cursor.next()) {
                        cursor.dispose();
                        return;
                    }
                    readState = cursor.intValue(1);
                    customParams = cursor.byteBufferValue(2);
                    NativeByteBuffer auraOldData = cursor.byteBufferValue(3);
                    if (auraOldData != null) {
                        try {
                            if (org.auragram.AuraConfig.keepEditHistory && message.message != null) {
                                TLRPC.Message auraOldMsg = TLRPC.Message.TLdeserialize(auraOldData, auraOldData.readInt32(false), false);
                                if (auraOldMsg != null && auraOldMsg.message != null && !auraOldMsg.message.isEmpty()
                                        && !auraOldMsg.message.equals(message.message) && !message.message.contains("[Previous]")) {
                                    message.message = message.message + "\\n\\n[Previous]\\n" + auraOldMsg.message;
                                }
                            }
                        } catch (Throwable ignore) {
                        } finally {
                            auraOldData.reuse();
                        }
                    }'''
assert old_ms in s, "MessagesStorage edit history hook not found"
with open(ms, "w", encoding="utf-8") as f:
    f.write(s.replace(old_ms, new_ms, 1))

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

old_dt_can = "            return messageObject != null && !messageObject.isDateObject && !messageObject.isSending() && messageObject.canSetReaction() && !messageObject.isEditing() && !actionBar.isActionModeShowed() && !isSecretChat() && !isInScheduleMode() && !messageObject.isSponsored();"
new_dt_can = "            if (org.auragram.AuraConfig.doubleTapAction == 6) return false;\n            return messageObject != null && !messageObject.isDateObject && !messageObject.isSending() && (org.auragram.AuraConfig.doubleTapAction > 0 || messageObject.canSetReaction()) && !messageObject.isEditing() && !actionBar.isActionModeShowed() && !isSecretChat() && !isInScheduleMode() && !messageObject.isSponsored();"
assert old_dt_can in s, "ChatActivity canDoubleTap hook not found"
s = s.replace(old_dt_can, new_dt_can, 1)

old_dt_run = '''            if (messageObject.isSecret() || !messageObject.canSetReaction() || messageObject.isExpiredStory() || messageObject.type == MessageObject.TYPE_JOINED_CHANNEL) {
                return;
            }'''
new_dt_run = '''            int auraDt = org.auragram.AuraConfig.doubleTapAction;
            if (auraDt == 6) {
                return;
            }
            if (auraDt > 0) {
                selectedObject = messageObject;
                if (auraDt == 1) {
                    processSelectedOption(OPTION_REPLY);
                } else if (auraDt == 2) {
                    processSelectedOption(OPTION_COPY);
                } else if (auraDt == 3) {
                    processSelectedOption(OPTION_TRANSLATE);
                } else if (auraDt == 4) {
                    ArrayList<MessageObject> auraSave = new ArrayList<>();
                    auraSave.add(messageObject);
                    getSendMessagesHelper().sendMessage(auraSave, getUserConfig().getClientUserId(), false, false, true, 0, 0, null, -1, 0, 0, null);
                    BulletinFactory.of(ChatActivity.this).createSimpleBulletin(R.raw.contact_check, "Saved to Saved Messages").show();
                } else if (auraDt == 5) {
                    processSelectedOption(OPTION_FORWARD);
                }
                return;
            }
            if (messageObject.isSecret() || !messageObject.canSetReaction() || messageObject.isExpiredStory() || messageObject.type == MessageObject.TYPE_JOINED_CHANNEL) {
                return;
            }'''
assert old_dt_run in s, "ChatActivity onDoubleTap hook not found"
s = s.replace(old_dt_run, new_dt_run, 1)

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
                }'''
assert old_filter in s, "ChatActivity message filter hook not found"
s = s.replace(old_filter, new_filter, 1)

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

# 15. Upgrade MainTabsActivity long-press Profile account switcher icon to custom aura_ic_vault
mta = os.path.join(src, "TMessagesProj/src/main/java/org/telegram/ui/MainTabsActivity.java")
with open(mta, "r", encoding="utf-8") as f:
    s = f.read()
old_mta = 'o.add(R.drawable.msg_groups, "Account Vault (100+)", () -> presentFragment(new org.auragram.AuraAccountVaultActivity()));'
new_mta = 'o.add(R.drawable.aura_ic_vault, "Account Vault", () -> presentFragment(new org.auragram.AuraAccountVaultActivity()));'
assert old_mta in s, "MainTabsActivity vault switcher hook not found"
with open(mta, "w", encoding="utf-8") as f:
    f.write(s.replace(old_mta, new_mta, 1))

print("Applied AuraGram Firebase + v13 zero-lag 100+ vault + all verified bug fixes cleanly!")
PY

if [ -n "${GOOGLE_SERVICES_JSON_BASE64:-}" ]; then
  echo "$GOOGLE_SERVICES_JSON_BASE64" | base64 -d > "$SRC_DIR/TMessagesProj/google-services.json"
  echo "$GOOGLE_SERVICES_JSON_BASE64" | base64 -d > "$SRC_DIR/TMessagesProj_AppStandalone/google-services.json"
  echo "Injected real Firebase google-services.json (com.auragram.messenger / aaa-aura)"
elif [ -f "$ROOT_DIR/../google-services.json" ]; then
  cp "$ROOT_DIR/../google-services.json" "$SRC_DIR/TMessagesProj/google-services.json"
  cp "$ROOT_DIR/../google-services.json" "$SRC_DIR/TMessagesProj_AppStandalone/google-services.json"
  echo "Copied local Firebase google-services.json"
fi

mkdir -p "$SRC_DIR/TMessagesProj/src/main/java/org/auragram"
cp "$ROOT_DIR/overlay/java/org/auragram/"*.java "$SRC_DIR/TMessagesProj/src/main/java/org/auragram/"
cp "$ROOT_DIR/overlay/res/drawable/"*.xml "$SRC_DIR/TMessagesProj/src/main/res/drawable/"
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

APK_PATH="$(find "$SRC_DIR/TMessagesProj_AppStandalone/build/outputs/apk" -name "*.apk" | head -n 1)"
cp "$APK_PATH" "$OUT_DIR/AuraGram-v13.4.6-personal.apk"
ls -lh "$OUT_DIR/AuraGram-v13.4.6-personal.apk"
