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
        TextView vaultQuickBtn = new TextView(context);
        vaultQuickBtn.setText("Account Vault");
        vaultQuickBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        vaultQuickBtn.setTypeface(AndroidUtilities.bold());
        vaultQuickBtn.setTextColor(0xFF1E72CE);
        vaultQuickBtn.setGravity(Gravity.CENTER);
        vaultQuickBtn.setPadding(dp(14), dp(8), dp(14), dp(8));
        GradientDrawable vaultBtnBg = new GradientDrawable();
        vaultBtnBg.setColor(0xFFEFF6FF);
        vaultBtnBg.setCornerRadius(dp(18));
        vaultBtnBg.setStroke(dp(1), 0xFFBFDBFE);
        vaultQuickBtn.setBackground(vaultBtnBg);
        vaultQuickBtn.setOnClickListener(v -> presentFragment(new org.auragram.AuraAccountVaultActivity()));
        frameContainerView.addView(vaultQuickBtn, LayoutHelper.createFrame(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.TOP | Gravity.RIGHT, 0, themeMargin + dp(12), dp(16), 0));"""
assert old_theme in s, "IntroActivity theme hook not found"
s = s.replace(old_theme, new_theme, 1)

with open(ia, "w", encoding="utf-8") as f:
    f.write(s)
print("Applied AuraGram v2 hooks cleanly!")
PY

mkdir -p "$SRC_DIR/TMessagesProj/src/main/java/org/auragram"
cp "$ROOT_DIR/overlay/java/org/auragram/"*.java "$SRC_DIR/TMessagesProj/src/main/java/org/auragram/"
cp "$ROOT_DIR/overlay/res/drawable/auragram_icon_foreground.xml" "$SRC_DIR/TMessagesProj/src/main/res/drawable/"
cp "$ROOT_DIR/overlay/res/drawable/icon_background_sa.xml" "$SRC_DIR/TMessagesProj/src/main/res/drawable/"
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
