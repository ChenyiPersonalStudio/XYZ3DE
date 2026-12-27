#!/usr/bin/env bash
# XYZ 3D ENGINE — pure-JVM test suite (no device or emulator needed)
#
# Compiles app + tools and runs all 31 test classes (2536 assertions).
# Uses Robolectric's android-all (API 34) jar as the Android classpath. It is
# downloaded into build/ (~131 MiB) on first run if not supplied; on the
# development phone the local apkbuild/android-all.jar is picked up automatically.
#
# Env: ANDROID_ALL_JAR, JAVA_BIN, JAVAC_BIN, TEST_WORK, KEEP_TEST_LOGS=1
set -uo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
cd "$ROOT"

LEGACY_DST=/data/data/com.dsharnessmobile.shell/files/apkbuild
LEGACY_J="$LEGACY_DST/root/data/data/com.termux/files/usr/lib/jvm/java-21-openjdk"
if [ -z "${JAVA_BIN:-}" ] && [ -x "$LEGACY_J/bin/java" ]; then
  J="$LEGACY_J"
  export LD_LIBRARY_PATH="$LEGACY_DST/root/data/data/com.termux/files/usr/lib:$J/lib:$J/lib/server:/data/data/com.dsharnessmobile.shell/files/usr/lib${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
  JAVA_BIN="$J/bin/java"
  JAVAC_BIN="$J/bin/javac"
  # The on-phone JDK wrappers expect their own path as the first argument.
  run_java()  { "$JAVA_BIN" "$JAVA_BIN" "$@"; }
  run_javac() { "$JAVAC_BIN" "$JAVAC_BIN" "$@"; }
else
  JAVA_BIN="${JAVA_BIN:-java}"
  JAVAC_BIN="${JAVAC_BIN:-javac}"
  run_java()  { "$JAVA_BIN" "$@"; }
  run_javac() { "$JAVAC_BIN" "$@"; }
fi
for bin in "$JAVA_BIN" "$JAVAC_BIN"; do
  command -v "$bin" >/dev/null 2>&1 || { echo "ERROR: $bin not found (install JDK 17+)"; exit 1; }
done

ANDROID_ALL_URL="https://repo1.maven.org/maven2/org/robolectric/android-all/14-robolectric-10818077/android-all-14-robolectric-10818077.jar"
ANDROID_ALL_SHA="6be2218c6a53fe3c57bc22ebdc723edcb7270a8a6f187545708aa5c0ed813977"
ANDROID_ALL_JAR="${ANDROID_ALL_JAR:-}"
if [ -z "$ANDROID_ALL_JAR" ] && [ -f "$LEGACY_DST/android-all.jar" ]; then
  ANDROID_ALL_JAR="$LEGACY_DST/android-all.jar"
fi
if [ -z "$ANDROID_ALL_JAR" ]; then
  ANDROID_ALL_JAR="$ROOT/build/android-all-14-robolectric-10818077.jar"
fi
if [ ! -f "$ANDROID_ALL_JAR" ]; then
  mkdir -p "$(dirname "$ANDROID_ALL_JAR")"
  echo "==> downloading test dependency: Robolectric android-all (API 34, ~131 MiB)"
  echo "    $ANDROID_ALL_URL"
  command -v curl >/dev/null 2>&1 || { echo "ERROR: curl not found; set ANDROID_ALL_JAR to a local android-all jar"; exit 1; }
  if ! curl -fL --retry 3 --connect-timeout 20 -o "$ANDROID_ALL_JAR.part" "$ANDROID_ALL_URL"; then
    rm -f "$ANDROID_ALL_JAR.part"
    echo "ERROR: download failed; download the jar manually and set ANDROID_ALL_JAR=..."
    exit 1
  fi
  if command -v sha256sum >/dev/null 2>&1; then
    if ! echo "$ANDROID_ALL_SHA  $ANDROID_ALL_JAR.part" | sha256sum -c - >/dev/null 2>&1; then
      rm -f "$ANDROID_ALL_JAR.part"
      echo "ERROR: sha256 mismatch for downloaded android-all jar"
      exit 1
    fi
  fi
  mv "$ANDROID_ALL_JAR.part" "$ANDROID_ALL_JAR"
fi

WORK="${TEST_WORK:-$(mktemp -d "${TMPDIR:-/tmp}/xyz3d-tests.XXXXXX")}"
mkdir -p "$WORK/classes" "$WORK/tests"
cleanup() { if [ "${KEEP_TEST_LOGS:-0}" != "1" ]; then rm -rf "$WORK"; else echo "logs kept in $WORK"; fi; }
trap cleanup EXIT

echo "==> javac app"
if ! run_javac -encoding UTF-8 -source 8 -target 8 -nowarn -cp "$ANDROID_ALL_JAR" -d "$WORK/classes" $(find app/java -name '*.java') > "$WORK/javac-app.log" 2>&1; then
  tail -30 "$WORK/javac-app.log"; echo "APP COMPILE FAILED"; exit 1
fi
echo "==> javac tools"
if ! run_javac -encoding UTF-8 -source 8 -target 8 -nowarn -cp "$WORK/classes:$ANDROID_ALL_JAR" -d "$WORK/tests" tools/*.java > "$WORK/javac-tools.log" 2>&1; then
  tail -30 "$WORK/javac-tools.log"; echo "TOOLS COMPILE FAILED"; exit 1
fi
[ -f "$WORK/tests/StringsTest.class" ] || { echo "TOOLS COMPILE FAILED"; exit 1; }

TESTS="AnimationTest AnimExamplesTest AnimHistoryTest BooleanTest CameraTrackTest CascadeTest DeviceLimitsTest EdgeLoopTest EdgeTest ExamplesTest ExportOptionsTest ExportSkinnedTest ExporterTest FrustumTest GlbRigImportTest ImporterTest MeshTest Mp4LogicTest ProjectStoreTest RigAnimTest RigEditTest SceneAnimTest SceneUvTest RigSceneTest SceneUndoTest ShadowMathTest ShapeTest SkeletonTest StringsTest TexturePlaceholderTest TimelineMathTest"
total_pass=0
total_fail=0
failed_tests=""
for t in $TESTS; do
  log="$WORK/$t.log"
  run_java -cp "$WORK/tests:$WORK/classes:$ANDROID_ALL_JAR" "$t" > "$log" 2>&1
  code=$?
  p=$(grep -cE '^[[:space:]]*PASS' "$log" || true)
  f=$(grep -cE '^[[:space:]]*FAIL' "$log" || true)
  total_pass=$((total_pass + p))
  total_fail=$((total_fail + f))
  if [ "$code" -ne 0 ] || [ "$f" -ne 0 ]; then
    failed_tests="$failed_tests $t(exit=$code,fail=$f)"
    echo "  $t: PASS=$p FAIL=$f exit=$code"
    grep -E '^[[:space:]]*FAIL|Exception|Error' "$log" | head -5
  else
    echo "  $t: PASS=$p"
  fi
done
echo "TOTAL: PASS=$total_pass FAIL=$total_fail"
if [ "$total_fail" -ne 0 ] || [ -n "$failed_tests" ]; then
  echo "FAILED:$failed_tests"
  exit 1
fi
echo "ALL TESTS GREEN"
