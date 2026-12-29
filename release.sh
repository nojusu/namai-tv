#!/bin/bash
# Builds the app, puts it inside the integration and makes dist/namai_tv.zip for HACS.
# Usage: KEYSTORE=key.jks KEYSTORE_PASS=... ./release.sh
set -euo pipefail
cd "$(dirname "$0")"
KEYSTORE="$(realpath "$KEYSTORE")"; export KEYSTORE
rm -rf dist && mkdir -p dist custom_components/namai_tv/app
./android/build.sh "$PWD/dist/namai-tv.apk"
cp dist/namai-tv.apk custom_components/namai_tv/app/
(cd custom_components/namai_tv && zip -qr ../../dist/namai_tv.zip . -x '*__pycache__*')
