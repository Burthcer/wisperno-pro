# Phone dictations in the PC app

They are listed on the app's **Phone** page, under "From your phone": search, copy, re-transcribe, pin,
favourite, delete. They are **never mixed into History** and don't count in its totals.

## What gets saved

- The phone's **Save a copy on the laptop** switch (on by default) decides whether the laptop keeps a
  phone dictation at all.
- Text goes to its own database, `%APPDATA%\WispernoPro\PhoneLink\phone_dictations.db`.
- The voice recording is kept beside it (`PhoneLink\recordings\`) for the newest few dictations (the
  "Recent recordings" number in Settings) and for pinned and favourite ones. "Don't keep any" keeps none.
- Deleting `PhoneLink\` removes all of it. The PC app's own database is untouched.

## The pieces

| File | What it does |
|---|---|
| `mobile/phone_link/phone_history.py` | Writes the database and the recordings. |
| `src/phone_source.py` | Reads the database (read-only) for the page. |
| `src/ui/phone_tab.py` | The Phone page. |
| `tests/` here, and `tests/test_phone_history_view.py` | Tests. |
