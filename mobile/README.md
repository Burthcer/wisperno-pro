# Wisperno on Android

Dictate on your phone; your laptop's Wisperno (Whisper) writes it; the text appears in any app.

```
Phone (Wisperno app)  ──Tailscale + AES-256-GCM──►  Wisperno Pro (Phone tab)  ──►  Whisper + clean-up
   keyboard / bubble   ◄────────── text ──────────   the models it already has loaded
```

| Folder | What |
|---|---|
| `SETUP.md` | Step-by-step setup for a non-programmer. Start here. |
| `phone_link/` | The server (pairing, encryption, clean-up). The PC app runs it (`src/phone_service.py`); it also runs on its own. |
| `android/` | The phone app (Kotlin, Android 8+, targets Android 15). `android/BUILDING.md` builds it, `android/EMULATOR.md` tests it. |
| `pc_provision/` | How phone dictations show in the PC app's History (off by default), and the reader's tests. |
| `screenshots/` | Every screen, from an Android 15 emulator. |

## Security in one paragraph

Pairing makes a random 32-byte key on the laptop and shows it as a QR code; it never crosses a
network. Every connection does a fresh handshake (HKDF-SHA256 over both sides' random nonces), then
every frame is AES-256-GCM with strict counters, so frames can't be read, changed, replayed or
reordered. The laptop listens only on its Tailscale address and drops callers that aren't on the
tailnet, unknown phones, wrong keys and unused pairing codes older than 10 minutes. On the phone the
key is wrapped by the Android hardware keystore. Dictation text is never written to logs.

## Speed

Measured on an RTX 4070 Laptop (Whisper large-v3-turbo), from the last audio sent to the text coming back,
over the laptop's Tailscale address. Spoken by Windows text-to-speech, 3 to 19 s clips, median of 3-4 runs.

| | 3 s | 4 s | 19 s |
|---|---|---|---|
| Clean | 0.6 s | 0.6 s | 0.8 s |
| Raw | 0.5 s | 0.5 s | 0.7 s |
| AI polish (standalone, PC app closed) | 0.7 s (first one 1.9 s) | 0.8 s | 2.0 s |
| Standalone beside the PC app (AI polish falls back) | - | 0.5 s | 0.7-0.8 s |

A real phone adds its network round trip: a ping from this laptop to the phone took 10-110 ms.

## Tests

```
python -m unittest discover -s mobile/phone_link/tests      # laptop side (16; one needs a real model and is skipped)
python -m unittest discover -s mobile/pc_provision/tests    # phone-dictation reader (3)
python tests/run_all.py                                     # the PC app, including the History view
cd mobile/android && gradlew testDebugUnitTest              # phone protocol vs the real laptop server (7)
cd mobile/android && gradlew connectedDebugAndroidTest      # 7 end-to-end tests on an emulator (EMULATOR.md)
```

The Python tests use Phone Link's extra packages from `phone_link/.deps`, which
`Start Phone Link.bat` installs.
