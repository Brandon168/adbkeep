#!/bin/bash
# Build ADB Keep without Gradle: aapt2 + javac + d8 + apksigner (SDK pieces in /scratch/oc/android-sdk).
set -euo pipefail
cd "$(dirname "$0")"
KS=${ADBKEEP_KEYSTORE:-$HOME/.config/adbkeep/keystore.jks}
SDK=${ANDROID_SDK:-/scratch/oc/android-sdk}; BT=$SDK/android-14; JAR=$SDK/android-34/android.jar
rm -rf out && mkdir -p out/classes
$BT/aapt2 link -o out/base.apk --manifest AndroidManifest.xml -I $JAR --min-sdk-version 26 --target-sdk-version 34
javac --release 8 -classpath $JAR -d out/classes $(find src -name '*.java')
$BT/d8 --min-api 26 --lib $JAR --output out $(find out/classes -name '*.class')
(cd out && cp base.apk unsigned.apk && zip -q unsigned.apk classes.dex)
$BT/zipalign -f 4 out/unsigned.apk out/aligned.apk
[ -f "$KS" ] || keytool -genkeypair -keystore "$KS" -storepass adbkeep -keypass adbkeep -alias adbkeep \
  -keyalg RSA -keysize 2048 -validity 36500 -dname "CN=ADB Keep" >/dev/null 2>&1
$BT/apksigner sign --ks "$KS" --ks-pass pass:adbkeep --key-pass pass:adbkeep --out adbkeep.apk out/aligned.apk
$BT/apksigner verify adbkeep.apk && ls -la adbkeep.apk
