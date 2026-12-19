#!/usr/bin/env bash
# Build Geck.apk (Android, minSdk 21, targetSdk 33) without Gradle:
#   aapt2 compile/link -> ecj -> d8 -> zipalign -> apksigner
# Requires the toolchain cached under .cache/tools and .cache/py (see docs/BUILD.md).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
T="$ROOT/.cache/tools"
JAVA="$ROOT/.cache/py/jdk4py/java-runtime/bin/java"
KEYTOOL="$ROOT/.cache/py/jdk4py/java-runtime/bin/keytool"
ANDROID_JAR="$T/platforms/android-33/android.jar"
AAPT2="$T/repos/Rikysonic_aapt2/out/x86/aapt2"
ECJ="$T/jars/ecj.jar"
R8_JAR="$T/Havoc-OS_android_prebuilts_r8/r8-master.jar"
ZIPALIGN="$T/jars/zipalign"
APKSIGNER="$T/jars/apksigner.jar"
NDK="$ROOT/.cache/py/android-ndk-r25c"

ANDROID="$ROOT/android"
BUILD="$ROOT/.cache/build_apk"
OUT="${1:-$ROOT/release/Geck.apk}"
# Keep the local development signing key outside BUILD because BUILD is recreated.
# The private key is intentionally ignored/not committed; copy it into this cache
# once so consecutive local builds retain the same APK signer.
KS="$ROOT/.cache/geck-signing/geck.jks"
KSPASS="geckremote"

log() { echo "==> $*"; }

rm -rf "$BUILD"
mkdir -p "$BUILD/gen" "$BUILD/classes" "$BUILD/dex" "$BUILD/res_compiled" "$(dirname "$OUT")"

log "aapt2 compile resources"
"$AAPT2" compile --dir "$ANDROID/res" -o "$BUILD/res_compiled/res.zip"

log "aapt2 link"
"$AAPT2" link \
  -I "$ANDROID_JAR" \
  --manifest "$ANDROID/AndroidManifest.xml" \
  --java "$BUILD/gen" \
  --min-sdk-version 21 \
  --target-sdk-version 33 \
  --version-code 4 \
  --version-name 1.0.3 \
  -o "$BUILD/base.apk" \
  "$BUILD/res_compiled/res.zip"

log "ecj compile Java sources"
SRCS=$(find "$ANDROID/src" "$ANDROID/vendor" "$BUILD/gen" -name '*.java')
"$JAVA" -Xmx768m -cp "$ECJ" org.eclipse.jdt.internal.compiler.batch.Main \
  -source 1.7 -target 1.7 -nowarn -encoding UTF-8 \
  -bootclasspath "$ANDROID_JAR" \
  -d "$BUILD/classes" \
  $SRCS

log "d8 -> classes.dex"
CLASSES=$(find "$BUILD/classes" -name '*.class')
"$JAVA" -Xmx1024m -cp "$R8_JAR" com.android.tools.r8.D8 \
  --release --min-api 21 \
  --output "$BUILD/dex" \
  --lib "$ANDROID_JAR" \
  $CLASSES

log "package"
(cd "$BUILD/dex" && zip -q -j "$BUILD/base.apk" classes.dex)

log "zipalign"
LD_LIBRARY_PATH="$T/jars" "$ZIPALIGN" -f -p 4 "$BUILD/base.apk" "$BUILD/aligned.apk"

if [ ! -f "$KS" ]; then
  log "generate signing key (first build only)"
  mkdir -p "$(dirname "$KS")"
  "$KEYTOOL" -genkeypair -keystore "$KS" -storepass "$KSPASS" -keypass "$KSPASS" \
    -alias geck -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Geck Remote, O=Geck, C=RU" >/dev/null 2>&1
fi

log "apksigner sign"
"$JAVA" -Xmx768m -jar "$APKSIGNER" sign \
  --ks "$KS" --ks-pass "pass:$KSPASS" --key-pass "pass:$KSPASS" --ks-key-alias geck \
  --min-sdk-version 21 \
  --out "$OUT" "$BUILD/aligned.apk"

log "apksigner verify"
"$JAVA" -jar "$APKSIGNER" verify --verbose --print-certs "$OUT" | sed -n "1,20p"

log "badging"
"$AAPT2" dump badging "$OUT" | sed -n "1,20p"

echo "Built: $OUT"
ls -la "$OUT"
