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

echo "==> 4. Applying AuraGram official-source patches and overlay..."
(cd "$SRC_DIR" && git apply --whitespace=nowarn "$ROOT_DIR/patches/telegram-13.4.6-auragram.patch")
if [ -f "$ROOT_DIR/patches/telegram-13.4.6-auragram-v2.patch" ]; then
  (cd "$SRC_DIR" && git apply --whitespace=nowarn "$ROOT_DIR/patches/telegram-13.4.6-auragram-v2.patch")
fi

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
