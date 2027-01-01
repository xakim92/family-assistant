#!/bin/bash
# Builds the APK without Gradle. SDK must hold android.jar (API 34), r8.jar and stubs/ (see README).
# KEYSTORE / PASSFILE: your signing key; a new one is created when KEYSTORE does not exist.
set -euo pipefail
APP=$(cd "$(dirname "$0")" && pwd)
SDK=${SDK:?set SDK}; KEYSTORE=${KEYSTORE:?set KEYSTORE}; PASSFILE=${PASSFILE:?set PASSFILE}
OUT=${OUT:-/tmp/family-assistant-build}
JAR=$SDK/android.jar
rm -rf "$OUT"; mkdir -p "$OUT"/{gen,classes,dex}
aapt2 compile --dir "$APP/res" -o "$OUT/res.zip"
aapt2 link -I "$JAR" --manifest "$APP/AndroidManifest.xml" -A "$APP/assets" --java "$OUT/gen" -o "$OUT/unsigned.apk" "$OUT/res.zip"
javac -nowarn -Xlint:-options -source 8 -target 8 -encoding UTF-8 -bootclasspath "$JAR:$SDK/stubs" -d "$OUT/classes" $(find "$APP/src" "$OUT/gen" -name '*.java')
java -cp "$SDK/r8.jar" com.android.tools.r8.D8 --release --min-api 29 --lib "$JAR" --output "$OUT/dex" $(find "$OUT/classes" -name '*.class')
(cd "$OUT/dex" && zip -q -j ../unsigned.apk classes.dex)
zipalign -f -p 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
[ -f "$KEYSTORE" ] || keytool -genkeypair -keystore "$KEYSTORE" -storepass:file "$PASSFILE" -keypass:file "$PASSFILE" -alias app -keyalg RSA -keysize 3072 -validity 10000 -dname "CN=semper_foderis"
apksigner sign --ks "$KEYSTORE" --ks-pass "file:$PASSFILE" --ks-key-alias app --out "$OUT/family-assistant.apk" "$OUT/aligned.apk"
apksigner verify "$OUT/family-assistant.apk"
PERMS=$(aapt2 dump permissions "$OUT/family-assistant.apk")
case "$PERMS" in *android.permission.INTERNET*) echo "INTERNET permission present!"; exit 1;; esac
echo "OK: $OUT/family-assistant.apk"
