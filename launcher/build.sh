#!/usr/bin/env bash
# Build the launcher APK without Android Studio or Gradle (Mac with Homebrew, or Linux with ANDROID_HOME).
#
#   ./build.sh           # build tv-home-but-chill.apk
#   ./build.sh install   # build, install on the connected TV, and open it
#
# First run installs what it needs through Homebrew (Java 17 and Android command-line tools, ~1 GB).

set -euo pipefail
cd "$(dirname "$0")"

if [[ "${1:-}" == "install" ]]; then
  command -v adb >/dev/null || { echo "adb not found. On a Mac: brew install android-platform-tools"; exit 1; }
  adb get-state >/dev/null 2>&1 || { echo "No single TV connected over adb. Check: adb devices"; exit 1; }
fi

PLATFORM="android-34"
BUILD_TOOLS="34.0.0"

# ---- Java and the Android SDK ----
# With ANDROID_HOME set (CI, Linux, Android Studio users) we use that SDK and the javac on PATH.
# Otherwise everything comes from Homebrew.
if [[ -n "${ANDROID_HOME:-}" ]]; then
  SDK="$ANDROID_HOME"
  SDKMANAGER="$SDK/cmdline-tools/latest/bin/sdkmanager"
else
  # Use Homebrew's Java 17 unless a javac 17 or newer is already on PATH.
  # (|| true: on a Mac without Java, javac is a stub that fails, and set -e would quit silently)
  major="$(javac -version 2>&1 | sed -nE 's/^javac ([0-9]+).*/\1/p' || true)"
  if [[ -z "$major" || "$major" -lt 17 ]]; then
    if ! brew list openjdk@17 >/dev/null 2>&1; then
      echo "Installing Java 17..."
      brew install openjdk@17
    fi
    JAVA_HOME="$(brew --prefix openjdk@17)"
    export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"
  fi
  if ! command -v sdkmanager >/dev/null 2>&1; then
    echo "Installing Android command-line tools..."
    brew install --cask android-commandlinetools
  fi
  SDK="$(brew --prefix)/share/android-commandlinetools"
  SDKMANAGER="sdkmanager"
fi

JAR="$SDK/platforms/$PLATFORM/android.jar"
BT="$SDK/build-tools/$BUILD_TOOLS"
if [[ ! -f "$JAR" || ! -x "$BT/aapt2" ]]; then
  echo "Downloading Android platform and build tools..."
  yes | "$SDKMANAGER" --sdk_root="$SDK" --licenses >/dev/null || true
  "$SDKMANAGER" --sdk_root="$SDK" "platforms;$PLATFORM" "build-tools;$BUILD_TOOLS"
fi

# ---- Build ----
OUT=build
rm -rf "$OUT"
mkdir -p "$OUT/res" "$OUT/gen" "$OUT/classes" "$OUT/dex"

echo "Compiling resources..."
"$BT/aapt2" compile --dir app/src/main/res -o "$OUT/res/"
"$BT/aapt2" link -o "$OUT/unsigned.apk" -I "$JAR" \
  --manifest app/src/main/AndroidManifest.xml \
  -A app/src/main/assets \
  --java "$OUT/gen" \
  --min-sdk-version 26 --target-sdk-version 34 \
  "$OUT"/res/*.flat

echo "Compiling Java..."
find app/src/main/java "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
javac --release 11 -nowarn -classpath "$JAR" -d "$OUT/classes" @"$OUT/sources.txt"

echo "Converting to dex..."
(cd "$OUT/classes" && jar cf ../classes.jar .)
"$BT/d8" --release --min-api 26 --lib "$JAR" --output "$OUT/dex" "$OUT/classes.jar"
(cd "$OUT/dex" && zip -q ../unsigned.apk classes.dex)

echo "Signing..."
"$BT/zipalign" -f -p 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
# Keep this file: updates only install over the old version if they're signed with the same key.
KEYSTORE="tvhome.keystore"
KS_PASS="${TVHOME_KS_PASS:-tvhome}"
if [[ ! -f "$KEYSTORE" ]]; then
  keytool -genkeypair -keystore "$KEYSTORE" -storepass "$KS_PASS" -keypass "$KS_PASS" -alias tvhome \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=tvhome"
fi
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" \
  --out tv-home-but-chill.apk "$OUT/aligned.apk"

echo "Built tv-home-but-chill.apk"

if [[ "${1:-}" == "install" ]]; then
  adb install -r tv-home-but-chill.apk
  # Reminders: allow the small message over other apps, and let it see when the art app is open.
  adb shell appops set dev.tvhome SYSTEM_ALERT_WINDOW allow
  adb shell appops set dev.tvhome GET_USAGE_STATS allow
  # Make the Home button land here. Try the normal way first.
  adb shell cmd package set-home-activity dev.tvhome/.MainActivity >/dev/null 2>&1 || true
  home="$(adb shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME | tr -d '\r' | tail -n 1)"
  # The Home button helper: takes over Home where Google TV won't let go of it, and lets reminders
  # turn the TV off. It does nothing on TVs where the line above already made this the Home app.
  # Never disable the Google launcher: Google TV then loops its setup-recovery screen.
  svc="dev.tvhome/dev.tvhome.HomeWatcher"
  cur="$(adb shell settings get secure enabled_accessibility_services | tr -d '\r')"
  if [[ "$cur" != *"$svc"* && "$cur" != *"dev.tvhome/.HomeWatcher"* ]]; then
    if [[ -z "$cur" || "$cur" == null ]]; then new="$svc"; else new="$cur:$svc"; fi
    # Single quotes on the device side, so a service name with a $ in it survives.
    adb shell "settings put secure enabled_accessibility_services '$new'"
  fi
  adb shell settings put secure accessibility_enabled 1
  if [[ "$home" != dev.tvhome/* ]]; then
    echo "This TV keeps Home for Google TV, so the Home button helper takes over (Settings > Accessibility > Home button)."
  fi
  adb shell input keyevent KEYCODE_HOME
  echo "Installed. The TV just pressed Home, so you should be looking at it."
fi
