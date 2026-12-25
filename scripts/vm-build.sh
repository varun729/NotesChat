#!/usr/bin/env bash
# Builds and tests Notes Chat on a fresh Ubuntu or Debian x86-64 VM (for example on exe.dev).
#   scripts/vm-build.sh          unit tests, lint and release APK
#   scripts/vm-build.sh --ui     also installs and starts the app in an emulator (needs /dev/kvm)
# The emulator has no Adreno GPU, so model speed and quality can only be tested on the phone.
set -euo pipefail
cd "$(dirname "$0")/.."
export ANDROID_HOME="${ANDROID_HOME:-$HOME/android-sdk}"
SUDO=""; [ "$(id -u)" = 0 ] || SUDO=sudo
# The command-line tools package. Google lists the current one at developer.android.com/studio.
TOOLS_URL="${TOOLS_URL:-https://dl.google.com/android/repository/commandlinetools-linux-13114758_latest.zip}"

$SUDO apt-get update -q
$SUDO env DEBIAN_FRONTEND=noninteractive apt-get install -yq openjdk-21-jdk-headless curl unzip
JAVA_HOME="$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")"; export JAVA_HOME

MANAGER="$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager"
if [ ! -x "$MANAGER" ]; then
  tmp="$(mktemp -d)"
  curl -fL "$TOOLS_URL" -o "$tmp/tools.zip"
  unzip -q "$tmp/tools.zip" -d "$tmp"
  mkdir -p "$ANDROID_HOME/cmdline-tools"
  mv "$tmp/cmdline-tools" "$ANDROID_HOME/cmdline-tools/latest"
fi
# "yes" is stopped by a closed pipe once the licenses are accepted, which is expected.
(yes || true) | "$MANAGER" --licenses >/dev/null

mkdir -p out
./gradlew --no-daemon testDebugUnitTest lintRelease assembleRelease 2>&1 | tee out/build.log
rm -f out/*.apk
APK="$(ls -t app/build/outputs/apk/release/NotesChat-*-release.apk | head -1)"
cp "$APK" out/
APK="out/$(basename "$APK")"
sha256sum "$APK"

[ "${1:-}" = "--ui" ] || exit 0
[ -e /dev/kvm ] || { echo "No /dev/kvm here, so the emulator test was skipped."; exit 1; }
IMAGE="system-images;android-34;google_apis;x86_64"
$SUDO env DEBIAN_FRONTEND=noninteractive apt-get install -yq libpulse0 libgl1 libnss3 libxkbfile1
$SUDO chmod a+rw /dev/kvm
"$MANAGER" "platform-tools" "emulator" "$IMAGE"
echo no | "$ANDROID_HOME/cmdline-tools/latest/bin/avdmanager" create avd -f -n noteschat -k "$IMAGE" -d pixel_6
ADB="$ANDROID_HOME/platform-tools/adb"
"$ANDROID_HOME/emulator/emulator" -avd noteschat -no-window -no-audio -no-boot-anim -no-snapshot \
  -gpu swiftshader_indirect >out/emulator.log 2>&1 &
trap '"$ADB" emu kill >/dev/null 2>&1 || true' EXIT
timeout 300 "$ADB" wait-for-device
timeout 300 bash -c "until [ \"\$('$ADB' shell getprop sys.boot_completed | tr -d '\r')\" = 1 ]; do sleep 3; done"
"$ADB" install -r "$APK"
"$ADB" logcat -c
"$ADB" shell am start -W -n dev.noteschat/.MainActivity
sleep 8
"$ADB" exec-out screencap -p > out/first-screen.png
"$ADB" logcat -d > out/logcat.txt
if ! "$ADB" shell pidof dev.noteschat >/dev/null || grep -q "FATAL EXCEPTION" out/logcat.txt; then
  echo "The app crashed. See out/logcat.txt"; exit 1
fi
echo "The app started. See out/first-screen.png"
