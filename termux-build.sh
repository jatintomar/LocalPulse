#!/data/data/com.termux/files/usr/bin/bash
set -euo pipefail

# Self-install as the global `localpulse` command in Termux if not already installed
if [ -n "${PREFIX:-}" ] && [ -d "$PREFIX/bin" ]; then
  if [ "$(realpath "$0" 2>/dev/null || echo "")" != "$PREFIX/bin/localpulse" ]; then
    cp -f "$0" "$PREFIX/bin/localpulse" 2>/dev/null || true
    chmod +x "$PREFIX/bin/localpulse" 2>/dev/null || true
  fi
fi

REPO_URL="https://github.com/jatintomar/LocalPulse.git"
OUTPUT_DIR="/sdcard/LocalPulse"
SDK_DIR="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/android-sdk}}"

echo "=== [1/7] Ensuring Termux storage permission ==="
if ! mkdir -p "$OUTPUT_DIR" 2>/dev/null; then
  if [ ! -d "$HOME/storage/shared" ]; then
    echo "Requesting Termux storage permission (tap Allow on prompt)..."
    termux-setup-storage
    sleep 4
  fi
fi

echo "=== [2/7] Deleting previous LocalPulse & stale Gradle data ==="
gradle --stop >/dev/null 2>&1 || true
rm -rf "$HOME/LocalPulse"
rm -rf "$HOME/.gradle/daemon"
rm -rf "$HOME/.gradle/configuration-cache"

echo "=== [3/7] Installing required Termux packages ==="
pkg update -y
pkg install -y git openjdk-21 gradle aapt2 wget unzip

export JAVA_HOME="$PREFIX/lib/jvm/java-21-openjdk"
export PATH="$JAVA_HOME/bin:$PREFIX/bin:$PATH"

echo "=== [4/7] Checking Android SDK (auto-installs on a new phone) ==="
mkdir -p "$SDK_DIR/cmdline-tools"
if [ ! -x "$SDK_DIR/cmdline-tools/latest/bin/sdkmanager" ]; then
  echo "Downloading Android Command Line Tools..."
  cd "$SDK_DIR"
  wget -q --show-progress -O cmdline-tools.zip \
    "https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip"
  unzip -q cmdline-tools.zip -d "$SDK_DIR/cmdline-tools"
  mv "$SDK_DIR/cmdline-tools/cmdline-tools" "$SDK_DIR/cmdline-tools/latest"
  rm -f cmdline-tools.zip
fi

export ANDROID_HOME="$SDK_DIR"
export ANDROID_SDK_ROOT="$SDK_DIR"

if [ ! -d "$SDK_DIR/platforms/android-36.1" ]; then
  yes | "$SDK_DIR/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$SDK_DIR" --licenses >/dev/null 2>&1 || true
  "$SDK_DIR/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$SDK_DIR" \
    "platform-tools" \
    "platforms;android-36" \
    "platforms;android-36.1" \
    "build-tools;36.0.0"
fi

echo "=== [5/7] Cloning fresh LocalPulse repository ==="
cd "$HOME"
git clone "$REPO_URL" "$HOME/LocalPulse"
cd "$HOME/LocalPulse"

# Keep global `localpulse` command updated with repo version
if [ -n "${PREFIX:-}" ] && [ -f "$HOME/LocalPulse/termux-build.sh" ]; then
  cp -f "$HOME/LocalPulse/termux-build.sh" "$PREFIX/bin/localpulse"
  chmod +x "$PREFIX/bin/localpulse"
fi

echo "=== [6/7] Creating release keystore with persistent certificate ==="
rm -f debug.keystore my-upload-key.jks
if [ ! -f debug.keystore.base64 ]; then
  cat << 'KS_EOF' > debug.keystore.base64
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
KS_EOF
fi

base64 -d debug.keystore.base64 > debug.keystore

keytool -importkeystore \
  -srckeystore debug.keystore \
  -srcstorepass android \
  -srckeypass android \
  -srcalias androiddebugkey \
  -destkeystore my-upload-key.jks \
  -deststorepass android \
  -destkeypass android \
  -destalias upload \
  -noprompt

export KEYSTORE_PATH="$PWD/my-upload-key.jks"
export STORE_PASSWORD="android"
export KEY_PASSWORD="android"

echo "=== [7/7] Building signed Release APK ==="
rm -rf .gradle/configuration-cache
gradle :app:assembleRelease \
  -Pandroid.aapt2FromMavenOverride="$PREFIX/bin/aapt2" \
  --no-configuration-cache \
  --stacktrace

APK_SRC="$HOME/LocalPulse/app/build/outputs/apk/release/app-release.apk"
SAVED_PATH=""

if mkdir -p "$OUTPUT_DIR" 2>/dev/null && cp -f "$APK_SRC" "$OUTPUT_DIR/LocalPulse-release.apk" 2>/dev/null; then
  SAVED_PATH="$OUTPUT_DIR/LocalPulse-release.apk"
elif [ -d "$HOME/storage/shared" ] && mkdir -p "$HOME/storage/shared/LocalPulse" 2>/dev/null && cp -f "$APK_SRC" "$HOME/storage/shared/LocalPulse/LocalPulse-release.apk" 2>/dev/null; then
  SAVED_PATH="/sdcard/LocalPulse/LocalPulse-release.apk"
elif command -v su >/dev/null 2>&1 && su -c "mkdir -p '$OUTPUT_DIR' && cp -f '$APK_SRC' '$OUTPUT_DIR/LocalPulse-release.apk'" 2>/dev/null; then
  SAVED_PATH="$OUTPUT_DIR/LocalPulse-release.apk"
elif mkdir -p "/sdcard/Download/LocalPulse" 2>/dev/null && cp -f "$APK_SRC" "/sdcard/Download/LocalPulse/LocalPulse-release.apk" 2>/dev/null; then
  SAVED_PATH="/sdcard/Download/LocalPulse/LocalPulse-release.apk"
fi

echo "============================================================"
if [ -n "$SAVED_PATH" ]; then
  echo "SUCCESS! Signed Release APK saved to:"
  echo "$SAVED_PATH"
else
  echo "APK built at: $APK_SRC"
  echo "Run: termux-setup-storage && cp -f $APK_SRC ~/storage/shared/LocalPulse/LocalPulse-release.apk"
fi
echo "============================================================"
