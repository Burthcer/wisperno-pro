# Testing on an emulator

The end-to-end tests dictate for real: the app on an emulator, Phone Link and Whisper on this computer.
A recording (`src/androidTest/assets/speech.pcm`, Windows text-to-speech) stands in for the microphone,
which only debug builds allow.

## Once

In Android Studio's Device Manager (or `avdmanager`) make a device with **API 35, Google APIs, x86_64**.

## Each time

1. Start the emulator, then Phone Link in **test mode**, with a throwaway folder so your real pairings
   are untouched. Test mode also answers on 127.0.0.1, which the emulator reaches as `10.0.2.2`.
   It is off unless you ask for it, and Phone Link prints a warning while it's on.

```powershell
$env:WISPERNO_PHONE_LINK_HOME = "$env:TEMP\phone-link-test"
```

```powershell
..\..\.venv\Scripts\python.exe ..\phone_link\phone_link.py --test-local
```

2. In a second window, from this folder, make a pairing code and run the tests:

```powershell
$env:WISPERNO_PHONE_LINK_HOME = "$env:TEMP\phone-link-test"
```

```powershell
$code = ..\..\.venv\Scripts\python.exe ..\phone_link\tests\emulator_pairing.py
```

```powershell
.\gradlew.bat connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.pairing=$code"
```

Without the `pairing` argument the tests are skipped, not passed. They cover: a full round trip, pairing
by pasted code, laptop off then Retry, the connection cut mid-sentence, the app screen, the voice
keyboard, the bubble (cancel, then typing through accessibility), re-transcribe, and the on/off switch
with the panel and snooze. With a real phone plugged in too, set `ANDROID_SERIAL` to the emulator
first, or the tests run on the phone as well and wipe its history.

## Things that bite

- **"Network is unreachable" right after booting:** the emulator's Wi-Fi came up without a route. Run
  `adb shell svc wifi disable`, then `adb shell svc wifi enable`.
- **Trying the app by hand:** `adb shell am start -n com.wisperno.phone/.TextBoxActivity` opens a plain
  text box (debug builds only; add `--ez bubble true` for the bubble). To "speak" the test recording,
  copy it to the app's `files/test-audio.pcm` with `adb shell run-as com.wisperno.phone`.
- **QR scanning:** the emulator's virtual camera can show a picture on its wall
  (`-virtualscene-poster wall=qr.png`; `emulator_pairing.py qr.png` makes the picture), but the default
  camera position doesn't face that wall, so move the camera in the emulator window (hold Alt + WASD).
  It needs the GPU (`-gpu host`); with software rendering the preview is black.
