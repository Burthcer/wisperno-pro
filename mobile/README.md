# Wisperno on Android

Dictate on your phone; your laptop's Wisperno (Whisper) writes it; the text appears in any app.

```
Phone (Wisperno app)  ──Tailscale + AES-256-GCM──►  Laptop (Phone Link)  ──►  Whisper + clean-up
   keyboard / bubble   ◄────────── text ──────────   reuses Wisperno Pro's engine, read-only
```

| Folder | What |
|---|---|
| `SETUP.md` | Step-by-step setup for a non-programmer. Start here. |
| `phone_link/` | The laptop companion. Reuses `src/` (transcriber, clean-up rules, AI polish, your dictionary and snippets, read-only). Doesn't change the PC app. |
| `android/` | The phone app (Kotlin, Android 8+, built for Android 15). See `android/BUILDING.md`. |
| `pc_provision/` | Ready-but-unwired code and a design for an optional "Phone" filter in the PC app's History. |

## Security in one paragraph

Pairing makes a random 32-byte key on the laptop and shows it as a QR code; it never crosses a
network. Every connection does a fresh handshake (HKDF-SHA256 over both sides' random nonces), then
every frame is AES-256-GCM with strict counters, so frames can't be read, changed, replayed or
reordered. The laptop listens only on its Tailscale address and drops callers that aren't on the
tailnet, unknown phones, wrong keys and unused pairing codes older than 10 minutes. On the phone the
key is wrapped by the Android hardware keystore. Dictation text is never written to logs.

## Speed

Audio streams to the laptop while you talk, and the connection is made the moment you tap, so
after you stop only the last ~0.1 s of audio and Whisper's own work remain. Expect the text about
**1 to 2.5 seconds after you stop** for a sentence or two (Whisper large-v3-turbo on the RTX 4070 is
well under a second for ~10 s of speech; the rest is the mobile-hotspot round trip). AI polish adds
roughly 1 to 3 s.

## Tests

```
python -m unittest discover -s mobile/phone_link/tests      # laptop side (16)
python -m unittest discover -s mobile/pc_provision/tests    # PC provision (3)
cd mobile/android && gradle test -Ppython=<python with phone_link deps>   # phone protocol vs real laptop server (7)
cd mobile/android && gradle shots                           # renders the screens to PNGs (Robolectric)
```
