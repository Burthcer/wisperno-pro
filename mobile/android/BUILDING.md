# Building the APK

The app uses only the Android framework (no AndroidX/Compose), so it builds without the Android
Gradle Plugin or Google's SDK manager, from tools in Ubuntu/Debian and Maven Central.

```
sudo apt install openjdk-21-jdk gradle aapt apksigner zipalign dalvik-exchange
export ANDROID_JAR=/path/to/android-35/android.jar       # compile against API 35
# aapt2 from Debian (Android 14) can't read API 35's resource table, so resources link
# against API 34's framework resources: put an API 34 android.jar (or just its
# resources.arsc + AndroidManifest.xml zipped) next to it as framework-res-34.jar
./build-apk.sh /path/to/your.keystore
```

With the normal Android SDK installed, `ANDROID_JAR=$ANDROID_HOME/platforms/android-35/android.jar`
and `AAPT_JAR=$ANDROID_HOME/platforms/android-34/android.jar BUILD_TOOLS=$ANDROID_HOME/build-tools/35.0.0`
work too.

- Kotlin is compiled with `-Xlambdas=class -Xsam-conversions=class -Xstring-concat=inline` and
  JVM target 1.8, so the old `dx` dexer needs no desugaring.
- Keep the keystore: an update installs over the old app only if it's signed with the same key.
- `gradle test` runs the phone's protocol code against the real Python Phone Link server.
- `gradle shots -PandroidAllJar=<robolectric android-all 15 jar>` renders the screens to
  `build/shots/`. `src/shots/java/androidx/test` holds small stand-ins for the androidx.test
  classes Robolectric calls (the real ones are only on Google's Maven).
