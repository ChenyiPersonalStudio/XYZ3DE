#!/usr/bin/env bash
# XYZ 3D ENGINE — APK build script (no Gradle, no third-party dependencies)
#
# Pipeline: javac -> d8 -> aapt -> zip (add classes.dex) -> zipalign -> apksigner
#
# Toolchains (auto-detected):
#   1) Android SDK (desktop): set ANDROID_HOME (or ANDROID_SDK_ROOT) to an SDK containing
#      platforms/android-34/android.jar and a build-tools directory (aapt, zipalign,
#      lib/d8.jar, lib/apksigner.jar). Needs JDK 17+ and zip on PATH.
#   2) On-phone (the setup this project was originally developed on): a prepared toolchain
#      tree at /data/data/com.dsharnessmobile.shell/files/apkbuild.
#
# Env overrides: OUT_DIR, KEYSTORE, KS_PASS, KEY_PASS, ANDROID_HOME,
#                ANDROID_JAR, FRAMEWORK_RES, JAVA_BIN, JAVAC_BIN, KEYTOOL_BIN,
#                AAPT, ZIPALIGN, ZIP, D8_JAR, APKSIGNER_JAR, GEN_ICONS=0
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
cd "$ROOT"

VERSION="$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' app/AndroidManifest.xml | head -1)"
[ -n "$VERSION" ] || { echo "ERROR: cannot read android:versionName from app/AndroidManifest.xml"; exit 1; }
APK_NAME="xyz3d-$VERSION.apk"
OUT="${OUT_DIR:-$ROOT/out}"
mkdir -p "$OUT"

LEGACY_DST=/data/data/com.dsharnessmobile.shell/files/apkbuild
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "$SDK" ] && [ -f "$ROOT/local.properties" ]; then
  SDK="$(sed -n 's/^sdk\.dir=//p' "$ROOT/local.properties" | head -1)"
fi

MODE=""
if [ -n "$SDK" ]; then
  MODE="sdk"
  # Pick the newest build-tools that actually ships aapt + d8 + apksigner.
  # (Recent SDKs can install a newer build-tools that no longer contains aapt.)
  BT=""
  for d in $(ls -d "$SDK"/build-tools/* 2>/dev/null | sort -V); do
    if [ -x "$d/aapt" ] && [ -x "$d/zipalign" ] && [ -f "$d/lib/d8.jar" ] && [ -f "$d/lib/apksigner.jar" ]; then
      BT="$d"
    fi
  done
  PLATFORM_JAR="$(ls -d "$SDK"/platforms/android-*/android.jar 2>/dev/null | sort -V | tail -1 || true)"
  [ -n "$BT" ] && [ -d "$BT" ] || { echo "ERROR: no usable build-tools under $SDK/build-tools/ (need aapt, zipalign, lib/d8.jar, lib/apksigner.jar)"; exit 1; }
  [ -n "$PLATFORM_JAR" ] && [ -f "$PLATFORM_JAR" ] || { echo "ERROR: no platforms/android-*/android.jar under $SDK"; exit 1; }
  BUILD="${BUILD_DIR:-$ROOT/build/apk}"
  ANDROID_JAR="${ANDROID_JAR:-$PLATFORM_JAR}"
  FRAMEWORK_RES="${FRAMEWORK_RES:-$PLATFORM_JAR}"
  AAPT="${AAPT:-$BT/aapt}"
  ZIPALIGN="${ZIPALIGN:-$BT/zipalign}"
  D8_JAR="${D8_JAR:-$BT/lib/d8.jar}"
  APKSIGNER_JAR="${APKSIGNER_JAR:-$BT/lib/apksigner.jar}"
  ZIP="${ZIP:-zip}"
  JAVA_BIN="${JAVA_BIN:-java}"
  JAVAC_BIN="${JAVAC_BIN:-javac}"
  KEYTOOL_BIN="${KEYTOOL_BIN:-keytool}"
  run_java()   { "$JAVA_BIN" "$@"; }
  run_javac()  { "$JAVAC_BIN" "$@"; }
  run_keytool(){ "$KEYTOOL_BIN" "$@"; }
elif [ -d "$LEGACY_DST" ]; then
  MODE="legacy"
  DST="$LEGACY_DST"
  SR="$DST/root/data/data/com.termux/files/usr"
  J="$SR/lib/jvm/java-21-openjdk"
  export LD_LIBRARY_PATH="$SR/lib:$J/lib:$J/lib/server:/data/data/com.dsharnessmobile.shell/files/usr/lib${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
  BUILD="${BUILD_DIR:-$DST/build-xyz3d}"
  ANDROID_JAR="${ANDROID_JAR:-$DST/android-all.jar}"
  FRAMEWORK_RES="${FRAMEWORK_RES:-/system/framework/framework-res.apk}"
  AAPT="${AAPT:-$SR/bin/aapt}"
  ZIPALIGN="${ZIPALIGN:-$SR/bin/zipalign}"
  D8_JAR="${D8_JAR:-$SR/share/java/d8.jar}"
  APKSIGNER_JAR="${APKSIGNER_JAR:-$SR/share/java/apksigner.jar}"
  ZIP="${ZIP:-$SR/bin/zip}"
  JAVA_BIN="${JAVA_BIN:-$J/bin/java}"
  JAVAC_BIN="${JAVAC_BIN:-$J/bin/javac}"
  KEYTOOL_BIN="${KEYTOOL_BIN:-$J/bin/keytool}"
  # The on-phone JDK wrappers expect their own path as the first argument.
  run_java()   { "$JAVA_BIN" "$JAVA_BIN" "$@"; }
  run_javac()  { "$JAVAC_BIN" "$JAVAC_BIN" "$@"; }
  run_keytool(){ "$KEYTOOL_BIN" "$KEYTOOL_BIN" "$@"; }
else
  echo "ERROR: no Android toolchain found."
  echo "  Desktop: install the Android SDK (platforms;android-34, build-tools;34.0.0+) and set ANDROID_HOME."
  echo "  On-phone: prepare the Termux toolchain at $LEGACY_DST."
  exit 1
fi

# ---- sanity checks ----
for f in "$ANDROID_JAR" "$FRAMEWORK_RES" "$D8_JAR" "$APKSIGNER_JAR"; do
  [ -f "$f" ] || { echo "ERROR: missing required file: $f"; exit 1; }
done
for bin in "$AAPT" "$ZIPALIGN"; do
  [ -x "$bin" ] || { echo "ERROR: not executable: $bin"; exit 1; }
done
command -v "$ZIP" >/dev/null 2>&1 || { echo "ERROR: zip not found ($ZIP)"; exit 1; }
command -v "$JAVA_BIN" >/dev/null 2>&1 || { echo "ERROR: java not found ($JAVA_BIN)"; exit 1; }
command -v "$JAVAC_BIN" >/dev/null 2>&1 || { echo "ERROR: javac not found ($JAVAC_BIN)"; exit 1; }
echo "==> toolchain: $MODE ($AAPT)"

echo "==> clean"
rm -rf "$BUILD"
mkdir -p "$BUILD/classes" "$BUILD/dex" "$BUILD/apk" "$OUT" app/assets

echo "==> icons (optional; needs python3 + Pillow)"
if [ "${GEN_ICONS:-1}" != "0" ] && command -v python3 >/dev/null 2>&1; then
  python3 "$ROOT/gen_icon.py" >/dev/null 2>&1 && echo "  regenerated" || echo "  skipped (python3/Pillow unavailable or failed; using committed icons)"
else
  echo "  skipped (GEN_ICONS=0 or python3 unavailable; using committed icons)"
fi

echo "==> keystore"
KS="${KEYSTORE:-$ROOT/keystore.jks}"
KS_PASS="${KS_PASS:-android}"
KEY_PASS="${KEY_PASS:-$KS_PASS}"
if [ ! -f "$KS" ]; then
  echo "  $KS not found -> generating a new signing key (store password: $KS_PASS)."
  echo "  Keep it safe and out of git; set KEYSTORE=... to sign with your own release key."
  run_keytool -genkeypair -keystore "$KS" -alias xyz3d -keyalg RSA -keysize 2048 \
    -validity 36500 -storepass "$KS_PASS" -keypass "$KEY_PASS" \
    -dname "CN=XYZ 3D ENGINE, OU=Dev, O=DSH, L=CN, ST=CN, C=CN" >/dev/null 2>&1
fi

echo "==> javac"
run_javac -encoding UTF-8 -source 8 -target 8 -nowarn \
  -classpath "$ANDROID_JAR" -d "$BUILD/classes" \
  $(find app/java -name '*.java')

echo "==> d8"
CLASSES=$(find "$BUILD/classes" -name '*.class')
run_java -cp "$D8_JAR" com.android.tools.r8.D8 --release --min-api 24 --no-desugaring \
  --output "$BUILD/dex" $CLASSES

echo "==> aapt"
"$AAPT" package -f \
  -M app/AndroidManifest.xml \
  -S app/res \
  -A app/assets \
  -I "$FRAMEWORK_RES" \
  -F "$BUILD/apk/unsigned.apk"

echo "==> add classes.dex"
( cd "$BUILD/dex" && "$ZIP" -q -j "$BUILD/apk/unsigned.apk" classes.dex )

echo "==> zipalign"
"$ZIPALIGN" -f -p 4 "$BUILD/apk/unsigned.apk" "$BUILD/apk/aligned.apk"

echo "==> sign"
run_java -jar "$APKSIGNER_JAR" sign \
  --ks "$KS" --ks-pass "pass:$KS_PASS" --key-pass "pass:$KEY_PASS" \
  --v1-signing-enabled true --v2-signing-enabled true \
  --out "$OUT/$APK_NAME" "$BUILD/apk/aligned.apk"

echo "==> verify"
run_java -jar "$APKSIGNER_JAR" verify --print-certs "$OUT/$APK_NAME" 2>&1 | head -4
"$AAPT" dump badging "$OUT/$APK_NAME" 2>/dev/null | head -4 || true
ls -l "$OUT/$APK_NAME"
echo "BUILD OK: $OUT/$APK_NAME"
