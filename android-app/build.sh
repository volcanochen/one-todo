#!/bin/bash
set -e

P="C:/Users/volcano/WorkBuddy/2026-12-17-00-22-34/jdread-phone"
SDK="/c/Users/volcano/AppData/Local/Android/Sdk"
BT="$SDK/build-tools/30.0.3"
JAR="$SDK/platforms/android-30/android.jar"
JH="/c/Program Files/Android/jdk/jdk-8.0.302.8-hotspot/jdk8u302-b08/bin"
export JAVA_HOME="C:/Program Files/Android/jdk/jdk-8.0.302.8-hotspot/jdk8u302-b08"
export PATH="$JH:$PATH"

cd "$P"
rm -rf obj gen && mkdir -p obj gen
rm -f bin/classes.dex bin/unsigned.apk bin/aligned.apk bin/phone.apk bin/resources.apk

echo "[1/5] aapt package resources + assets"
"$BT/aapt.exe" package -f -m -J gen -M AndroidManifest.xml -I "$JAR" \
  -S res -A assets -F "$P/bin/resources.apk"

echo "[2/5] javac compile"
"$JH/javac.exe" -encoding UTF-8 -source 8 -target 8 -cp "$JAR" -d "$P/obj" \
  src/com/onyx/einkphone/*.java

echo "[3/5] dx -> classes.dex"
"$JH/java.exe" -cp "$BT/lib/dx.jar" com.android.dx.command.Main --dex --output="$P/bin/classes.dex" "$P/obj"

echo "[4/5] package dex into apk"
cp "$P/bin/resources.apk" "$P/bin/unsigned.apk"
cd "$P/bin"
"$BT/aapt.exe" add unsigned.apk classes.dex

echo "[5/5] zipalign + sign"
cd "$P"
"$BT/zipalign.exe" -f 4 "$P/bin/unsigned.apk" "$P/bin/aligned.apk"
if [ ! -f "$P/bin/debug.keystore" ]; then
  "$JH/keytool.exe" -genkeypair -validity 10000 -dname "CN=EinkPhone,O=Dev,C=CN" \
    -keystore "$P/bin/debug.keystore" -storepass android -keypass android \
    -alias androiddebugkey -keyalg RSA 2>/dev/null
fi
"$BT/apksigner.bat" sign --ks "$P/bin/debug.keystore" \
  --ks-key-alias androiddebugkey --ks-pass pass:android --key-pass pass:android \
  --out "$P/bin/phone.apk" "$P/bin/aligned.apk"

echo "=== DONE ==="
ls -la "$P/bin/phone.apk"
