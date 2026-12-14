#!/usr/bin/env bash
# Builds Wisperno-Phone.apk without the Android Gradle Plugin or Google's SDK downloads.
#
# Needs: JDK 17+, Gradle 8, and Ubuntu/Debian's Android tools:
#   sudo apt install aapt apksigner zipalign dalvik-exchange
# plus an android.jar for API 35 (ANDROID_JAR=..., see BUILDING.md).
#
# Usage: ./build-apk.sh [keystore-path]     (a signing key is made on first run if missing)
set -euo pipefail
cd "$(dirname "$0")"

ANDROID_JAR="${ANDROID_JAR:-$HOME/android-sdk/platforms/android-35/android.jar}"
# Debian's aapt2 (Android 14) can't read API 35's resource table, so resources link against API 34's
# framework resources (resource ids never change between versions). Any API 34 android.jar works.
AAPT_JAR="${AAPT_JAR:-$(dirname "$ANDROID_JAR")/framework-res-34.jar}"
BT="${BUILD_TOOLS:-/usr/lib/android-sdk/build-tools/debian}"
KEYSTORE="${1:-${WISPERNO_KEYSTORE:-$PWD/release.keystore}}"
STOREPASS="${WISPERNO_KEYSTORE_PASS:?set WISPERNO_KEYSTORE_PASS to your keystore password}"
VERSION_NAME="0.1.0"
VERSION_CODE=1
OUT=build/apk
mkdir -p "$OUT" build/generated/r build/res

echo "== 1/5 resources (aapt2)"
rm -f build/res/compiled.zip
"$BT/aapt2" compile --dir src/main/res -o build/res/compiled.zip
"$BT/aapt2" link -I "$AAPT_JAR" --manifest src/main/AndroidManifest.xml \
  --java build/generated/r --min-sdk-version 26 --target-sdk-version 35 \
  --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" \
  -o build/res/base.apk build/res/compiled.zip

echo "== 2/5 Kotlin (gradle)"
gradle -q --console=plain -PandroidJar="$ANDROID_JAR" classes runtimeJars

echo "== 3/5 dex (dx)"
rm -rf build/dexin && mkdir -p build/dexin
for j in build/runtime-jars/*.jar; do
  name=$(basename "$j")
  # drop Java 9+ module descriptors and metadata the old dexer can't read
  mkdir -p "build/dexin/x_$name" && (cd "build/dexin/x_$name" && unzip -qo "../../../$j" -x 'META-INF/*' 'module-info.class')
done
dalvik-exchange --dex --min-sdk-version=26 --output=build/apk/classes.dex \
  build/classes/kotlin/main $( [ -d build/classes/java/main ] && echo build/classes/java/main ) build/dexin/x_*

echo "== 4/5 package"
cp build/res/base.apk "$OUT/unaligned.apk"
(cd "$OUT" && zip -qj unaligned.apk classes.dex)
zipalign -f -p 4 "$OUT/unaligned.apk" "$OUT/aligned.apk"

echo "== 5/5 sign"
if [ ! -f "$KEYSTORE" ]; then
  keytool -genkeypair -keystore "$KEYSTORE" -storepass "$STOREPASS" -keypass "$STOREPASS" -alias wisperno \
    -keyalg RSA -keysize 3072 -validity 10000 -dname "CN=Wisperno Phone" >/dev/null
  echo "   made a new signing key: $KEYSTORE (keep it: updates must be signed with the same key)"
fi
apksigner sign --ks "$KEYSTORE" --ks-pass "pass:$STOREPASS" --key-pass "pass:$STOREPASS" \
  --min-sdk-version 26 --out "$OUT/Wisperno-Phone-$VERSION_NAME.apk" "$OUT/aligned.apk"
apksigner verify --min-sdk-version 26 "$OUT/Wisperno-Phone-$VERSION_NAME.apk"
echo "APK: $PWD/$OUT/Wisperno-Phone-$VERSION_NAME.apk ($(du -h "$OUT/Wisperno-Phone-$VERSION_NAME.apk" | cut -f1))"
