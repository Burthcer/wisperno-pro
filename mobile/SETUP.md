# Wisperno on your phone: setup (about 10 minutes, one time)

You talk into your phone, your laptop writes it up with Wisperno's Whisper, and the text appears
on your phone in whatever app you're typing in. Your voice goes only to your own laptop, over
Tailscale, encrypted with a key that only your phone and your laptop have.

**You need:** the laptop on, Tailscale on both devices (same account), and the Phone Link window
running on the laptop. The PC app itself doesn't need to be open.

---

## Part 1: on the laptop

1. **Get this version of the files.** On GitHub, open the Wisperno Pro repository, switch the
   branch to **android-phone-link**, click **Code → Download ZIP**, and unzip it anywhere
   (for example `Documents\Wisperno-phone`). If you already have the project folder with git,
   switching to the `android-phone-link` branch does the same thing.
2. Open the unzipped folder, then `mobile\phone_link`.
3. Double-click **Start Phone Link.bat**.
   - The first time, it sets itself up (a few minutes; it downloads the speech engine's
     Python parts, about 1 GB). It reuses the Whisper model your PC app already has, so no model
     download.
   - If Windows Firewall asks, tick **Private networks** and click **Allow**. (Phone Link only
     listens on your Tailscale address, never on your home Wi-Fi or the internet.)
   - Because no phone is paired yet, a browser page with a **QR code** opens. Leave it open.
4. Keep the black Phone Link window open whenever you want to dictate from your phone.
   Closing it stops phone dictation (and frees about 1 GB of graphics memory).

## Part 2: on the phone

1. **Tailscale:** install Tailscale from the Play Store, sign in with the same account as the
   laptop, and switch it on.
2. **Install the app:** copy `Wisperno-Phone-0.1.0.apk` to the phone (Google Drive, Quick Share
   or a USB cable) and tap it.
   - If asked, allow **Install unknown apps** for the app you opened it from (Files, Drive...).
   - If Play Protect warns about an unknown app, tap **More details → Install anyway**. It's
     unknown only because it's your own app and isn't on the Play Store.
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
     every app installed outside the Play Store.
   - Without this, the bubble still works: the text is copied, and you long-press the box and paste.
3. Tap the bubble in any app to start, tap again to stop. Drag it anywhere; long-press opens the app.

---

## Everyday use

- Laptop on, Tailscale on (both), **Start Phone Link.bat** running. That's it.
- Optional, start Phone Link with Windows: press **Win+R**, type `shell:startup`, Enter, and put a
  shortcut to `Start Phone Link.bat` in that folder.
- **Clean / AI polish / Raw** (in the app or on the keyboard's chip): Clean removes ums and repeats
  and fixes punctuation, like the PC app. AI polish uses the laptop's AI when there's enough free
  graphics memory (otherwise it does Clean). Raw is exactly what Whisper heard.
- Your phone dictations stay on the phone. They only go into a (separate) list on the laptop if you
  switch on **Keep a copy on the laptop**.
- If the laptop is off, the app uses the phone's own speech recogniser (lower quality) so you don't
  lose what you said. You can switch this off.

## If something doesn't work

| What you see | What to do |
|---|---|
| "Can't reach it" | Laptop awake? Tailscale on, on both? Phone Link window open? |
| "didn't recognise this phone. Pair again." | The code expired or the laptop forgot this phone: run **Pair a New Phone.bat** and scan again. |
| First dictation is slow | The speech engine was still loading; the next ones are fast. |
| Text is copied instead of typed | Turn on **Wisperno typing** (Part 3, bubble, step 2). |
| Remove a phone from the laptop | Run `Start Phone Link.bat --devices` to list, then `--forget <id>`. |
