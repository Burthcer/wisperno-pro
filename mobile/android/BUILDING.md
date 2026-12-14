# Building the APK

You need the Android SDK (Android Studio installs it) with the **API 35** platform, and JDK 17 or newer.

1. Make `local.properties` in this folder with one line, your SDK's path:
   `sdk.dir=C:/Users/YOU/AppData/Local/Android/Sdk`
2. Tell the build where your signing key is (PowerShell, this window only):

```powershell
$env:WISPERNO_KEYSTORE = "C:\path\to\your-key.p12"
```

```powershell
$env:WISPERNO_KEYSTORE_PASS = "your keystore password"
```

3. Build:

```powershell
.\gradlew.bat assembleRelease
```

The APK is `build\outputs\apk\release\WispernoPhone-release.apk`. Without the two variables you get an
unsigned APK that can't be installed.

**Keep your keystore.** An update only installs over the old app if it is signed with the same key.
Never commit the keystore, its password or an APK. The key's alias is `wisperno`
(`WISPERNO_KEY_ALIAS` overrides it).

No key yet? Make one (it asks for the password):

```powershell
keytool -genkeypair -keystore wisperno.p12 -alias wisperno -keyalg RSA -keysize 3072 -validity 10000 -dname "CN=Wisperno Phone"
```

To change a key's password without changing the key (updates still install):

```powershell
keytool -storepasswd -keystore your-key.p12
```

## Tests

```powershell
.\gradlew.bat testDebugUnitTest "-Ppython=C:\path\to\python.exe"
```

```powershell
.\gradlew.bat lintDebug
```

The first runs the phone's protocol code against the real Python Phone Link server (the Python needs
Phone Link's packages; running `Start Phone Link.bat` once installs them). Tests on an emulator or
phone are described in [`EMULATOR.md`](EMULATOR.md).
