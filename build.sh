#!/bin/bash
# Build ADB Keep without Gradle: aapt2 + javac + d8 + apksigner from an Android SDK.
# SDK: ANDROID_SDK, else ANDROID_HOME / ANDROID_SDK_ROOT. Overrides: BUILD_TOOLS (a build-tools dir,
# default the newest under $SDK/build-tools), PLATFORM_JAR (default $SDK/platforms/android-34/android.jar),
# ADBKEEP_KEYSTORE (default ~/.config/adbkeep/keystore.jks, created on first build), ADBKEEP_KS_PASS
# (keystore and key password, default adbkeep).
set -euo pipefail
cd "$(dirname "$0")"
die() { echo "build.sh: $*" >&2; exit 1; }
KS=${ADBKEEP_KEYSTORE:-$HOME/.config/adbkeep/keystore.jks}
export ADBKEEP_KS_PASS=${ADBKEEP_KS_PASS:-adbkeep}
SDK=${ANDROID_SDK:-${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}}
if [ -z "${BUILD_TOOLS:-}" ] || [ -z "${PLATFORM_JAR:-}" ]; then
  [ -n "$SDK" ] && [ -d "$SDK" ] || die "no Android SDK: set ANDROID_SDK (or ANDROID_HOME), or BUILD_TOOLS and PLATFORM_JAR"
fi
BT=${BUILD_TOOLS:-$(ls -d "$SDK"/build-tools/*/ 2>/dev/null | sort -V | tail -n 1 || true)}
BT=${BT%/}
JAR=${PLATFORM_JAR:-$SDK/platforms/android-34/android.jar}
[ -n "$BT" ] && [ -x "$BT/aapt2" ] || die "no build-tools with aapt2 (looked in ${BT:-$SDK/build-tools}); set BUILD_TOOLS or install build-tools"
[ -f "$JAR" ] || die "no android.jar at $JAR; install platforms;android-34 or set PLATFORM_JAR"
for t in d8 zipalign apksigner; do [ -x "$BT/$t" ] || die "$BT/$t missing"; done
for t in javac keytool zip; do command -v "$t" >/dev/null || die "$t not found on PATH"; done
mkdir -p "$(dirname "$KS")"
rm -rf out && mkdir -p out/classes
"$BT/aapt2" link -o out/base.apk --manifest AndroidManifest.xml -I "$JAR" --min-sdk-version 26 --target-sdk-version 34
javac --release 8 -classpath "$JAR" -d out/classes $(find src -name '*.java')
"$BT/d8" --min-api 26 --lib "$JAR" --output out $(find out/classes -name '*.class')
(cd out && cp base.apk unsigned.apk && zip -q unsigned.apk classes.dex)
"$BT/zipalign" -f 4 out/unsigned.apk out/aligned.apk
[ -f "$KS" ] || keytool -genkeypair -keystore "$KS" -storepass:env ADBKEEP_KS_PASS -keypass:env ADBKEEP_KS_PASS -alias adbkeep \
  -keyalg RSA -keysize 2048 -validity 36500 -dname "CN=ADB Keep" >/dev/null 2>&1
"$BT/apksigner" sign --ks "$KS" --ks-pass env:ADBKEEP_KS_PASS --key-pass env:ADBKEEP_KS_PASS --out adbkeep.apk out/aligned.apk
"$BT/apksigner" verify adbkeep.apk && ls -la adbkeep.apk
