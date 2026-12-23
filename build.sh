#!/usr/bin/env bash
# 纯命令行构建 BandHR APK（aapt2 + javac + d8 + uber-apk-signer）
set -euo pipefail

cd "$(dirname "$0")"
TOOLS="${BANDHR_TOOLS:-/root/opt/tools}"
AAPT2="${AAPT2:-$TOOLS/sdk-tools-aarch64/build-tools/aapt2}"
ANDROID_JAR="${ANDROID_JAR:-$TOOLS/android-35/android.jar}"
OUT=build
APK_OUT="${APK_OUT:-/sdcard/Download/DSH-Go/BandHR.apk}"

rm -rf "$OUT"
mkdir -p "$OUT/res" "$OUT/gen" "$OUT/classes" "$OUT/dex" "$OUT/signed"

echo "[1/6] aapt2 compile"
$AAPT2 compile --dir res -o "$OUT/res.zip"

echo "[2/6] aapt2 link"
$AAPT2 link -o "$OUT/base.apk" \
  -I "$ANDROID_JAR" \
  --manifest AndroidManifest.xml \
  "$OUT/res.zip" \
  --java "$OUT/gen" \
  --min-sdk-version 26 --target-sdk-version 34

echo "[3/6] javac"
find src "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
javac --release 11 -encoding UTF-8 -cp "$ANDROID_JAR" \
  -d "$OUT/classes" @"$OUT/sources.txt" 2>&1 | grep -v '^Note:' || true

echo "[4/6] d8"
find "$OUT/classes" -name '*.class' > "$OUT/classes.txt"
java -cp "$TOOLS/r8.jar" com.android.tools.r8.D8 \
  --min-api 26 --lib "$ANDROID_JAR" --output "$OUT/dex" @"$OUT/classes.txt"

echo "[5/6] package"
cp "$OUT/base.apk" "$OUT/unsigned.apk"
(cd "$OUT/dex" && zip -q ../unsigned.apk classes.dex)

echo "[6/6] sign"
java -jar "$TOOLS/uber-apk-signer.jar" -a "$OUT/unsigned.apk" -o "$OUT/signed" --zipAlignPath "$TOOLS/sdk-tools-aarch64/build-tools/zipalign"
SIGNED=$(ls "$OUT"/signed/*.apk | head -1)
mkdir -p "$(dirname "$APK_OUT")"
cp "$SIGNED" "$APK_OUT"
echo "OK -> $APK_OUT"
