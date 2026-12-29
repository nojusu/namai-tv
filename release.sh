#!/bin/bash
# Builds the app, puts it inside the integration and makes dist/namai_tv.zip for HACS.
# Usage: KEYSTORE=key.jks KEYSTORE_PASS=... ./release.sh
set -euo pipefail
cd "$(dirname "$0")"
KEYSTORE="$(realpath "$KEYSTORE")"; export KEYSTORE
rm -rf dist && mkdir -p dist custom_components/namai_tv/app
./android/build.sh "$PWD/dist/namai-tv.apk"
cp dist/namai-tv.apk custom_components/namai_tv/app/
cp android/version.txt custom_components/namai_tv/app/
rm -f dist/*.idsig
# Home Assistant reads from the name which app it is and which integration it needs.
cp dist/namai-tv.apk "dist/namai-tv-$(tr -d '[:space:]' < android/version.txt)-needs-$(tr -d '[:space:]' < android/needs.txt).apk"
(cd custom_components/namai_tv && zip -qr ../../dist/namai_tv.zip . -x '*__pycache__*')
