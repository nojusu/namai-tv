#!/bin/bash
# Builds and signs the APK. No Gradle or Android Studio: only Debian/Ubuntu packages
#   apt install openjdk-21-jdk-headless aapt apksigner zipalign dalvik-exchange libandroid-23-java
# Usage: KEYSTORE=key.jks KEYSTORE_PASS=... ./build.sh [out.apk]
set -euo pipefail
cd "$(dirname "$0")"
JAR="${ANDROID_JAR:-/usr/lib/android-sdk/platforms/android-23/android.jar}"
OUT="$(realpath -m "${1:-build/namai-tv.apk}")"
rm -rf build && mkdir -p build/gen build/classes "$(dirname "$OUT")"
# One version for the app and the integration: 1.2.3 becomes code 10203.
VERSION="$(sed -n 's/.*"version": *"\([0-9.]*\)".*/\1/p' ../custom_components/namai_tv/manifest.json)"
CODE="$(echo "$VERSION" | awk -F. '{print $1 * 10000 + $2 * 100 + $3}')"
aapt package -f -m --version-name "$VERSION" --version-code "$CODE" -J build/gen -M AndroidManifest.xml -S res -A assets -I "$JAR" -F build/app.zip
# Lambdas are not used in the sources: dx cannot convert them.
javac -nowarn -Xlint:-options -encoding UTF-8 -source 8 -target 8 -bootclasspath "$JAR" -d build/classes \
  $(find src build/gen -name '*.java')
dalvik-exchange --dex --min-sdk-version=26 --output=build/classes.dex build/classes
(cd build && aapt add app.zip classes.dex >/dev/null)
zipalign -f 4 build/app.zip build/aligned.apk
apksigner sign --ks "$KEYSTORE" --ks-pass env:KEYSTORE_PASS --min-sdk-version 26 --out "$OUT" build/aligned.apk
apksigner verify --min-sdk-version 26 "$OUT"
ls -l "$OUT"
