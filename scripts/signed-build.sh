#!/bin/bash
# Builds the app and signs it with the owner's key, for the release job on GitHub.
# Needs SIGNING_KEY (the keystore as base64) and SIGNING_PASSWORD. The APK goes to out/.
set -euo pipefail
cd "$(dirname "$0")/.."

# Android refuses an update that is signed with another key, so a build with a wrong one must never get out.
CERTIFICATE=3b41312d192313dee028ac0e2f79076e4444f138d2d9cbab4ceb5cde29904819

if [ -e keystore.properties ]; then echo "keystore.properties exists already, so ./gradlew assembleRelease is enough." >&2; exit 1; fi
folder=$(mktemp -d)
trap 'rm -rf "$folder" keystore.properties' EXIT
umask 077
if ! printf '%s' "$SIGNING_KEY" | tr -d '[:space:]' | base64 -d > "$folder/key.keystore" 2> /dev/null; then
  echo "SIGNING_KEY is not complete base64 text. Copy it again, from the first to the last character." >&2; exit 1
fi
password=$(printf '%s' "$SIGNING_PASSWORD" | tr -d '[:space:]')
if ! PASS="$password" keytool -list -keystore "$folder/key.keystore" -storepass:env PASS > /dev/null 2>&1; then
  echo "The key does not open. SIGNING_KEY or SIGNING_PASSWORD is not right." >&2; exit 1
fi
printf 'file=%s\nalias=noteschat\npassword=%s\n' "$folder/key.keystore" "$password" > keystore.properties

build() { ./gradlew --no-daemon assembleRelease; }
build || { sleep 120; build; }

apk=$(ls app/build/outputs/apk/release/NotesChat-*-release.apk)
signer=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)/apksigner
"$signer" verify --print-certs "$apk" | grep -qi "certificate SHA-256 digest: $CERTIFICATE" || { echo "This is not the key of the earlier versions." >&2; exit 1; }
umask 022
mkdir -p out
name=$(basename "$apk" -release.apk)
cp "$apk" "out/$name.apk"
echo "Built out/$name.apk"
