#!/usr/bin/env bash
# Build with the Android SDK and JDK 17+. All generated files go under out/.
set -euo pipefail
repo=$(cd "$(dirname "$0")/.." && pwd)
out="$repo/android/out"
sdk=${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK}
bt="$sdk/build-tools/35.0.0"
api="$sdk/platforms/android-35/android.jar"
mkdir -p "$out"/{main,test}
python3 "$repo/android/prepare.py" "$repo" "$out/main"
"$bt/aapt2" compile --dir "$out/main/res" -o "$out/main/resources.zip"
"$bt/aapt2" link -I "$api" --manifest "$repo/android/AndroidManifest.xml" --java "$out/main/gen" -A "$out/main/assets" -o "$out/main/resources.apk" "$out/main/resources.zip"

compile_dex() {
    local unit=$1 src=$2 classpath=$3
    shift 3
    mkdir -p "$out/$unit/classes" "$out/$unit/dex"
    find "$src" "$@" -name '*.java' > "$out/$unit/sources"
    javac -encoding UTF-8 -source 8 -target 8 -bootclasspath "$api" -classpath "$classpath" -d "$out/$unit/classes" @"$out/$unit/sources"
    jar cf "$out/$unit/classes.jar" -C "$out/$unit/classes" .
    "$bt/d8" --min-api 26 --lib "$api" --classpath "$classpath" --output "$out/$unit/dex" "$out/$unit/classes.jar"
    cp "$out/$unit/resources.apk" "$out/$unit/package.apk"
    (cd "$out/$unit/dex" && zip -q -0 "$out/$unit/package.apk" classes.dex)
    "$bt/zipalign" -f 4 "$out/$unit/package.apk" "$out/$unit/aligned.apk"
}
mkdir -p "$out/empty"
jar cf "$out/empty.jar" -C "$out/empty" .
compile_dex main "$repo/android/src" "$out/empty.jar" "$out/main/gen"
cp "$out/main/aligned.apk" "$out/ReadersWorldAtlas-unsigned.apk"
"$bt/aapt" dump badging "$out/ReadersWorldAtlas-unsigned.apk" | head -c 6000
if [[ "${1:-}" == --tests ]]; then
    "$bt/aapt2" link -I "$api" --manifest "$repo/android/test/AndroidManifest.xml" -o "$out/test/resources.apk"
    compile_dex test "$repo/android/test" "$out/main/classes.jar"
fi
