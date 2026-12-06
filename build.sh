#!/bin/bash
# ButtonRemap manual build: aapt2 -> javac -> d8 -> zipalign -> apksigner
set -euo pipefail

export JAVA_HOME="$HOME/workspace/tools/jdk17"
export PATH="$JAVA_HOME/bin:$PATH"
SDK="$HOME/workspace/tools/android-sdk"
BT="$SDK/build-tools/34.0.0"
ANDROID_JAR="$SDK/platforms/android-31/android.jar"
PROJ="$HOME/workspace/tv-button-remapper"
BUILD="$PROJ/build"
rm -rf "$BUILD"
mkdir -p "$BUILD/classes" "$BUILD/dex"

echo "== aapt2 compile =="
"$BT/aapt2" compile --dir "$PROJ/res" -o "$BUILD/compiled.zip"

echo "== aapt2 link =="
"$BT/aapt2" link -o "$BUILD/unsigned.apk" \
    -I "$ANDROID_JAR" \
    --manifest "$PROJ/AndroidManifest.xml" \
    --min-sdk-version 23 --target-sdk-version 31 \
    "$BUILD/compiled.zip"

echo "== gen BuildInfo =="
GEN_DIR="$BUILD/gen/net/sharkpp/android/tvbuttonremapper"
mkdir -p "$GEN_DIR"
BUILD_TIME="$(TZ=Asia/Tokyo date '+%Y-%m-%d %H:%M')"
cat > "$GEN_DIR/BuildInfo.java" <<EOF
package net.sharkpp.android.tvbuttonremapper;

/** ビルド時に build.sh が生成する情報（バージョン情報画面で表示）。 */
public final class BuildInfo {
    public static final String BUILD_TIME = "$BUILD_TIME";
    private BuildInfo() {}
}
EOF

echo "== javac =="
javac -source 8 -target 8 -encoding UTF-8 \
    -cp "$ANDROID_JAR" -d "$BUILD/classes" \
    $(find "$PROJ/src" -name '*.java') "$GEN_DIR/BuildInfo.java"

echo "== d8 =="
"$BT/d8" --release --lib "$ANDROID_JAR" \
    --output "$BUILD/dex" $(find "$BUILD/classes" -name '*.class')

echo "== add classes.dex =="
cd "$BUILD/dex"
zip -q "$BUILD/unsigned.apk" classes.dex
cd "$PROJ"

echo "== zipalign =="
"$BT/zipalign" -p -f 4 "$BUILD/unsigned.apk" "$BUILD/aligned.apk"

echo "== keystore (debug) =="
if [ ! -f "$PROJ/debug.keystore" ]; then
  keytool -genkeypair -keystore "$PROJ/debug.keystore" \
    -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass android -keypass android \
    -dname "CN=Android Debug,O=Android,C=US"
fi

echo "== apksigner sign =="
"$BT/apksigner" sign \
    --ks "$PROJ/debug.keystore" --ks-pass pass:android \
    --key-pass pass:android --ks-key-alias androiddebugkey \
    --out "$PROJ/tv-button-remapper.apk" "$BUILD/aligned.apk"

echo "== verify =="
"$BT/apksigner" verify --print-certs "$PROJ/tv-button-remapper.apk"
"$BT/aapt2" dump badging "$PROJ/tv-button-remapper.apk" | head -8
ls -la "$PROJ/tv-button-remapper.apk"
echo "BUILD OK"
