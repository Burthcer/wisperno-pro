# Testing on an emulator

The end-to-end tests dictate for real: the app on an emulator, Phone Link and Whisper on this computer.
A recording (`src/androidTest/assets/speech.pcm`, Windows text-to-speech) stands in for the microphone,
which only debug builds allow.

## Once

In Android Studio's Device Manager (or `avdmanager`) make a device with **API 35, Google APIs, x86_64**.

## Each time

1. Start the emulator, then the test laptop from this folder. It is the PC app's phone link with real
   Whisper, a throwaway database and pairing folder (your own are untouched), and a stand-in AI that
   shouts whatever it rewrites, so the transform tests can tell it ran. The emulator reaches it as `10.0.2.2`.

```powershell
..\..\.venv\Scripts\python.exe ..\phone_link\tests\emulator_server.py "$env:TEMP\pairing.txt"
```

2. In a second window, from this folder, run the tests:

```powershell
.\gradlew.bat connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.pairing=$(Get-Content $env:TEMP\pairing.txt)"
```

Without the `pairing` argument the tests are skipped, not passed. They cover: a full round trip, pairing
by pasted code, laptop off then Retry, the connection cut mid-sentence, the app screen, the voice
keyboard, the bubble (cancel, typing through accessibility, rewriting the box), re-transcribe, the on/off
switch with the panel and snooze, and transforms (dictate with one, add/edit/delete, the text-selection
menu, History). With a real phone plugged in too, set `ANDROID_SERIAL` to the emulator
first, or the tests run on the phone as well and wipe its history.

## Things that bite

- **"Network is unreachable" right after booting:** the emulator's Wi-Fi came up without a route. Run
  `adb shell svc wifi disable`, then `adb shell svc wifi enable`.
- **Pairing only (no transforms editing):** `phone_link.py --test-local` with `emulator_pairing.py` still
  works for trying the standalone Phone Link.
- **Trying the app by hand:** `adb shell am start -n com.wisperno.phone/.TextBoxActivity` opens a plain
  text box (debug builds only; add `--ez bubble true` for the bubble). To "speak" the test recording,
  copy it to the app's `files/test-audio.pcm` with `adb shell run-as com.wisperno.phone`.
- **QR scanning:** the emulator's virtual camera can show a picture on its wall
  (`-virtualscene-poster wall=qr.png`; `emulator_pairing.py qr.png` makes the picture), but the default
  camera position doesn't face that wall, so move the camera in the emulator window (hold Alt + WASD).
  It needs the GPU (`-gpu host`); with software rendering the preview is black.
