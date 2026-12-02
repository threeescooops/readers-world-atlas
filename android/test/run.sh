#!/usr/bin/env bash
set -euo pipefail
root=$(cd "$(dirname "$0")/../.." && pwd)
out="$root/android/out"
bt="$ANDROID_HOME/build-tools/35.0.0"
# This throwaway key signs only the two test packages on the ephemeral emulator.
keytool -genkeypair -keystore "$RUNNER_TEMP/atlas-test.p12" -storetype PKCS12 -alias test -storepass android-test-only -keypass android-test-only -dname CN=AtlasTest -keyalg RSA -keysize 2048 -validity 5
for unit in main test; do
    "$bt/apksigner" sign --ks "$RUNNER_TEMP/atlas-test.p12" --ks-pass pass:android-test-only --out "$out/$unit/test-signed.apk" "$out/$unit/aligned.apk"
    adb install -r "$out/$unit/test-signed.apk"
done
adb shell appwidget grantbind --package io.github.threeescooops.readersatlas
adb shell am instrument -w io.github.threeescooops.readersatlas.test/.AtlasChecks | tee "$out/device-check.txt"
grep -q 'PASS: widget registration' "$out/device-check.txt"
adb pull /sdcard/Android/data/io.github.threeescooops.readersatlas/files/reading-totals.png "$out/reading-totals.png"
