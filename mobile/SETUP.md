# Wisperno on your phone: setup (about 10 minutes, one time)

You talk into your phone, your laptop writes it up with Wisperno's Whisper, and the text appears
on your phone in whatever app you're typing in. Your voice goes only to your own laptop, over
Tailscale, encrypted with a key that only your phone and your laptop have.

**You need:** the laptop on, Tailscale on both devices (same account), and the Phone Link window
running on the laptop. The PC app itself doesn't need to be open.

---

## Part 1: on the laptop

1. **Get the files.** If you already have the project folder with git, switch it to the
   **android-phone-link** branch. Otherwise, on GitHub open the Wisperno Pro repository, switch the
   branch to **android-phone-link**, click **Code → Download ZIP**, and unzip it anywhere you'll keep it.
2. Open the folder, then `mobile\phone_link`.
3. Double-click **Start Phone Link.bat**.
   - The first time, it sets itself up. Inside your project folder this takes under a minute. From a
     ZIP it needs Python 3.12 and downloads about 1 GB (this ZIP route has not been tried yet).
   - If Windows Firewall asks, tick **Private networks** and click **Allow**. (Phone Link only
     listens on your Tailscale address, never on your home Wi-Fi or the internet.)
   - Because no phone is paired yet, a browser page with a **QR code** opens. Leave it open.
4. Keep the black Phone Link window open whenever you want to dictate from your phone.
   Closing it stops phone dictation and frees its graphics memory.
5. Double-click **Make Desktop Shortcut.bat** once. From then on, **Start Phone Link** on your
   Desktop is all you need. (If you move the folder, run it again.)

## Part 2: on the phone

1. **Tailscale:** install Tailscale from the Play Store, sign in with the same account as the
   laptop, and switch it on.
2. **Install the app:** copy `Wisperno-Phone-0.2.0.apk` to the phone (Google Drive, Quick Share
   or a USB cable) and tap it.
   - If asked, allow **Install unknown apps** for the app you opened it from (Files, Drive...).
   - If Play Protect warns about an unknown app, tap **More details → Install anyway**. It's
     unknown only because it's your own app and isn't on the Play Store.
   - **Updating from 0.1.0:** just install on top; your pairing and settings stay. If the phone says
     **App not installed**, uninstall the old Wisperno first, install again, and pair again.
3. Open **Wisperno**, tap **Pair with laptop**, allow the camera, and point it at the QR code on
   the laptop screen. You'll see **Paired with <your laptop> ✓**.
   - Camera trouble? On the laptop page click **Camera not working?**, copy the code to your phone
     (for example through a note or a message to yourself), and use **Paste code instead**.
   - The QR code works once and expires after 10 minutes. To make a new one, double-click
     **Pair a New Phone.bat** on the laptop.
4. Tap **Allow** next to **Microphone**.
5. **Try it:** tap the mic in the app, say something, tap again. The text appears below.

## Part 3: dictate in any app (pick one or both)

**The voice keyboard (simplest):**
1. In the app, tap **Turn on** next to **Voice keyboard**, and switch on **Wisperno voice keyboard**.
2. In any app, tap a text box, then switch keyboards (the keyboard icon at the bottom of the
   screen, or long-press the space bar on Samsung's keyboard) and pick Wisperno.
3. Tap the big mic, talk, tap again. The 🌐 key takes you back to your normal keyboard.

**The floating bubble:**
1. Tap **Allow** next to **Floating bubble** and switch on **Wisperno** under
   *Display over other apps*. Come back and switch on **Show the bubble**.
2. So the bubble can type for you: tap **Turn on** next to **Bubble types for you**, then
   **Installed apps → Wisperno typing → On**.
   - If it's greyed out and says **Restricted setting**: go to **Settings → Apps → Wisperno**,
     tap **⋮** (top right) → **Allow restricted settings**, then try again. Android does this for
     apps installed outside the Play Store.
   - Without this, the bubble still works: the text is copied, and you paste it yourself.
3. **Tap a text box first**, then tap the bubble.

| On the bubble | What it means |
|---|---|
| Five small bars | Ready. Tap to start. |
| Dot: green / amber / grey | Laptop reachable / can't reach it / not checked yet |
| Lime outline with a waveform | Listening. Tap the right side to finish, the **✕** to cancel. |
| Three dots | Your laptop is writing it |
| Lime tick | Typed |
| Long-press | Clean / AI polish / Raw, Retry, open the app, hide the bubble |

---

## Everyday use

- Laptop on, Tailscale on (both), **Start Phone Link** running. That's it.
- **Clean / AI polish / Raw** (in the app, on the keyboard's chip, or long-press the bubble): Clean
  removes ums and repeats and fixes punctuation, like the PC app. Raw is exactly what Whisper heard.
- **AI polish only works while the PC app is closed.** Both want the graphics card, and with the PC
  app open there isn't room. You then get Clean, and the phone says so.
- **If the connection drops while you're talking**, your words are kept: it reconnects and sends them
  again. If the laptop can't be reached at all, the phone's offline speech recogniser is used (lower
  quality, audio stays on the phone). If the phone has none, or you switched that off, you get a
  **↻ Retry** button. The held recording is lost if Android closes the app.
- Your phone dictations stay on the phone. To also see them in the PC app, switch on
  **Keep a copy on the laptop** (phone) **and** **Settings → Privacy & data → Show phone dictations
  in History** (PC app). The second one only exists in a PC app run or built from this branch.
- Optional, start Phone Link with Windows: press **Win+R**, type `shell:startup`, Enter, and copy the
  Desktop shortcut into that folder.

## If something doesn't work

| What you see | What to do |
|---|---|
| "Can't reach it" | Laptop awake? Tailscale on, on both? Phone Link window open? |
| "didn't recognise this phone. Pair again." | The code expired or the laptop forgot this phone: run **Pair a New Phone.bat** and scan again. |
| First dictation is slow | The speech engine was still loading; the next ones are fast. |
| "Copied" instead of typed | Tap the text box before the bubble. Check **Wisperno typing** is on (Part 3, step 2). |
| Bubble gone after a restart | Open the Wisperno app once; it brings the bubble back. |
| Remove a phone from the laptop | Run `Start Phone Link.bat --devices` to list, then `--forget <id>`. |
