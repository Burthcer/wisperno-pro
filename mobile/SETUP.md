# Wisperno on your phone: setup (about 10 minutes, one time)

You talk into your phone, your laptop writes it up with Wisperno's Whisper, and the text appears
on your phone in whatever app you're typing in. Your voice goes only to your own laptop, over
Tailscale, encrypted with a key that only your phone and your laptop have.

**You need:** the laptop on with **Wisperno Pro** running (version 1.13.0 or newer), and Tailscale on both
devices (same account).

---

## Part 1: on the laptop

1. Open **Wisperno Pro** and click **Phone** in the left bar.
2. Tick **Let my phone dictate through this PC**. A **QR code** appears.
3. If Windows asks about the firewall, tick **Private networks** and click **Allow**. (It only listens
   on your Tailscale address, never on your home Wi-Fi or the internet.)

That's all. It stays on every time Wisperno Pro runs.

## Part 2: on the phone

1. **Tailscale:** install Tailscale from the Play Store, sign in with the same account as the
   laptop, and switch it on.
2. **Install the app:** copy `Wisperno-Phone-0.7.0.apk` to the phone (Google Drive, Quick Share
   or a USB cable) and tap it.
   - If asked, allow **Install unknown apps** for the app you opened it from (Files, Drive...).
   - If Play Protect warns about an unknown app, tap **More details → Install anyway**. It's
     unknown only because it's your own app and isn't on the Play Store.
   - **Updating an older version:** just install on top; your pairing and settings stay. If the phone says
     **App not installed**, uninstall the old Wisperno first, install again, and pair again.
3. Open **Wisperno**, tap **Pair with laptop**, allow the camera, and point it at the QR code in
   Wisperno Pro's **Phone** tab. You'll see **Paired with <your laptop> ✓**.
   - Camera trouble? On the laptop click **Copy code**, send it to your phone (for example in a message
     to yourself), and use **Paste code instead**.
   - The code works once and lasts 10 minutes. On the laptop, **Add a phone** / **New code** makes another.
4. Under **Finish setting up**, tap **Allow** next to **Microphone**.
5. Tap the big mic on **Home**, say something, tap again. The text appears below.

## Part 3: dictate in any app (pick one or both)

**The voice keyboard (simplest):**
1. In the app, open **Settings**, tap **Turn on** next to **Voice keyboard**, and switch on **Wisperno voice keyboard**.
2. In any app, tap a text box, then switch keyboards (the keyboard icon at the bottom of the
   screen, or long-press the space bar on Samsung's keyboard) and pick Wisperno.
3. Tap the big mic, talk, tap again. The 🌐 key takes you back to your normal keyboard.

**The floating bubble:**
1. Tap **Allow** next to **Floating bubble** and switch on **Wisperno** under
   *Display over other apps*. Come back and flip the switch at the top of the app to **ON**.
2. So the bubble can type for you: tap **Turn on** next to **Bubble types for you**, then
   **Installed apps → Wisperno typing → On**.
   - If it's greyed out and says **Restricted setting**: go to **Settings → Apps → Wisperno**,
     tap **⋮** (top right) → **Allow restricted settings**, then try again. Android does this for
     apps installed outside the Play Store.
   - Without this, the bubble still works: the text is copied, and you paste it yourself.
3. Leave the Wisperno app (the bubble stays out of its way), **tap a text box**, then tap the bubble.

| On the bubble | What it means |
|---|---|
| Five small bars | Ready. Tap to start. |
| Dot: green / amber / grey | Laptop reachable / can't reach it / not checked yet |
| Lime outline with a waveform | Listening. Tap the right side to finish, the **✕** to cancel. |
| Three dots | Your laptop is writing it |
| Lime tick | Typed |
| Drag | Move it; it tucks against the nearest edge |
| Hold, then let go | A panel: on/off, how to write your speech, **rewrite what's in the box**, snooze, History, Settings. Drag it by its top. |

**Turning it off or snoozing it**
- **Off:** the switch at the top of the app, the switch in the bubble's panel, **Turn off** in the
  notification, or the quick panel tile (swipe down twice, tap the pencil or +, drag **Wisperno** in; or **Settings → Setup checklist → Quick panel tile → Add**).
- **Snooze** (15 minutes, 1 hour, until tomorrow 7:00): on **Home** or in the bubble's panel. It comes
  back by itself, or tap **Wake now**.

---

## Transforms

Everything on the laptop's **Transforms** page is on your phone too (Polish, Prompt Engineer, Detailed Code
Fix Prompt, Grammar Correct, AI Relay, Polite, Professional, Casual, Concise, your own ones, and Emojify).
They use the laptop's AI.

- **Write what you say with one:** tap it under **Write it as** on Home, on the keyboard's chip, in the
  bubble's panel, or on the **Transforms** tab. Tap it again to go back to Clean.
- **Rewrite text that's already typed:** select it in any app, open the menu that appears (on some phones
  it's behind **⋮**) and choose **Wisperno**, then pick one. Or hold the bubble and pick one under
  **Rewrite what's in the box** (needs **Wisperno typing** on; with nothing selected it rewrites the whole box).
- **From History:** the sparkle button rewrites an old dictation. What you said stays under **As heard**.
- **Star your favourites:** the ☆ on a transform's card. Starred ones come first in every picker, marked ★.
- **Undo a rewrite:** hold the bubble and tap **Undo last rewrite** (it's there for 15 minutes). If the box
  can't be reached, the old text is copied for you to paste.
- **Add your own:** **Transforms** tab → **+ New transform**, give it a name and say what it should do.
  It appears on the laptop too, and the other way round. **Edit** changes one; your own ones can be deleted.
  (The built-in ones can be edited; **Reset to defaults** on the laptop puts them back.)

The first time, open Wisperno with the laptop on so the list can arrive. If you turned on **Wisperno
typing** before this version, it stays on.

## The bubble's panel, widgets, swearing and the clipboard

- **Hold the bubble** and let go: switch it off, pick what your speech is written as (or flip to **Rewrite the
  box**), snooze, and see your three newest dictations plus anything pinned. Tap one to copy it.
- **Widgets** (long-press the home screen, then **Widgets → Wisperno**): an on/off switch (1×1), a **Write it as**
  picker that steps Clean → AI polish → your starred transforms (2×1), and your latest three dictations, tap one
  to copy it (2×2). A widget can't start the microphone itself (Android doesn't allow it), so you still talk to
  the bubble, the keyboard or the app.
- **Auto / Laptop / Phone only** (on Home and in the bubble's panel): where your words are worked out.
  **Auto** uses the laptop, but if it has just failed to answer, goes straight to the phone for a couple of minutes
  instead of waiting. **Laptop** always tries the laptop first. **Phone only** never looks for the laptop, so there
  is no waiting; use it when the connection is bad. It needs Android 13+ with offline speech recognition, is less
  accurate than the laptop, and does Clean, the swearing setting and the simple styles. AI polish, the laptop's
  transforms and rewriting typed text need the laptop.
- **Simple styles** (Bullets, lowercase, Short forms, Full forms, Trim): plain rules with no AI, applied on the
  phone in every mode.
- **Edge panel:** Samsung's **Tasks** list only offers Samsung's own apps, so Wisperno can't appear there. Instead
  there is a second icon in your app list, **Wisperno on/off**. Open the edge panel's **Apps** panel, tap the edit
  pencil and add **Wisperno on/off** like any app; one tap turns Wisperno on or off. It shows for a blink, because
  Android only lets the microphone service start from something on screen.
- **App shortcuts** (long-press the Wisperno icon): **On / off**, **Turn on**, **Turn off** and **Next style**.
- **Clean or AI polish?** Clean is instant and rules-only: it removes ums and repeats and fixes punctuation. AI
  polish also lets the laptop's AI smooth the wording and grammar. Home explains it too.
- **Swearing** (Settings → Dictation): Keep, Soften (“what the actual fuck do you not get” → “what on earth do you not get”: angry wording is toned down and the sentence stays whole) or f***. Needs
  Wisperno Pro 1.13.1; an older laptop ignores it.
- **Clipboard:** dictated text is typed straight into the box and your clipboard is left alone. Turn on **Also
  copy dictation to the clipboard** to have both. A few apps refuse typed-in text; then it is pasted instead, and
  your old clipboard is put back.

## When the laptop can't be reached

The app says why, in plain words: your phone has no internet, Tailscale is off on the phone, the laptop is
off or asleep, or the laptop is on but Wisperno Pro isn't running. Tap **Try again** on Home when you've
fixed it. **Settings → Speed and battery** sets how often the bubble checks (every minute, every 5
minutes, or only when you use it) and shows how fast your last dictation came back. **Settings → Setup
checklist** shows what's still off, with a **Fix next** button.

## Everyday use

- Laptop on with Wisperno Pro running, Tailscale on (both). That's it.
- **Clean / AI polish / Raw** (next to the transforms, under **Write it as**): Clean
  removes ums and repeats and fixes punctuation, like the PC app. Raw is exactly what Whisper heard.
- **AI polish** uses the same AI as your PC dictation.
- **If the connection drops while you're talking**, your words are kept: it reconnects and sends them
  again. If the laptop can't be reached at all, the phone's offline speech recogniser is used (lower
  quality, audio stays on the phone). If the phone has none, or you switched that off, you get a
  **↻ Retry** button. The held recording is lost if Android closes the app.
- **History** (the middle tab): search, copy, **re-transcribe** (the laptop listens again, more
  carefully), pin, favourite, delete. Tap a dictation to see it in full, and what was heard before clean-up.
  Recordings are kept for the newest 5 and for everything pinned or favourited (**Settings** changes
  the number).
- **On the laptop**, your phone dictations are listed under **Phone → From your phone**, with the same
  actions. They are never mixed into the laptop's History. Switch off **Save a copy on the laptop** in the
  phone's Settings if you don't want that.
- To have it ready after a restart: PC app **Settings → Startup → Start Wisperno Pro with Windows**.

## If something doesn't work

| What you see | What to do |
|---|---|
| "Can't reach it" | Laptop awake, Wisperno Pro running, Phone tab ticked? Tailscale on, on both? |
| "didn't recognise this phone. Pair again." | The code expired or the phone was removed: on the laptop, **Phone → Add a phone**, scan again. |
| First dictation is slow | The speech engine was still loading; the next ones are fast. |
| "Copied" instead of typed | Tap the text box before the bubble. Check **Wisperno typing** is on (Part 3, step 2). |
| Bubble gone after a restart | Open the Wisperno app once, or tap the Quick Settings tile. |
| Remove a phone from the laptop | **Phone** tab → **Remove** next to it. |

---

## Without the PC app

`mobile\phone_link\Start Phone Link.bat` does the same job on its own (it opens a browser page with the
QR code). Use one or the other, not both at once. With the PC app also open, that window has no room for
AI polish or transforms. Adding or changing transforms from the phone needs the PC app.
