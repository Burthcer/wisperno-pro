# Provision: showing phone dictations in the PC app (not wired in yet)

**Status:** ready to wire in later. Nothing in `src/` was changed. The PC app keeps showing only
laptop dictations, exactly as before.

## What exists today

- Phone dictations stay on the phone by default (the app's own history, on the phone only).
- If you turn on **Keep a copy on the laptop** in the phone app, Phone Link also saves each phone
  dictation to a **separate** database:
  `%APPDATA%\WispernoPro\PhoneLink\phone_dictations.db` (table `phone_dictations`).
  It never writes to the PC app's `wisperno.db`, so PC history stays laptop-only.

## The feature, when we want it

A setting in the PC app, **Show phone dictations in History** (off by default), and when it is on:

1. History gets a fourth filter pill, **Phone**, next to All / Dictations / Live Transcripts / Pinned.
2. **Phone** lists phone dictations only. **All** stays laptop-only unless the setting is on, in
   which case phone items are merged in by time, each with a small "Phone · WhatsApp" tag.
3. Phone items can be copied and deleted, but not re-transcribed (the phone audio isn't kept).

## The pieces, in this folder

| File | What it is |
|---|---|
| `phone_source.py` | Reads `phone_dictations.db` **read-only** and returns rows in the same shape `db.list_history()` returns, with `entry_type="phone"`, so the existing History cards can draw them. Also `delete()`. |
| `phone_filter_patch.md` | The exact, small edits to `src/ui/history_tab.py` and the settings tab to wire it in. |
| `tests/test_phone_source.py` | Tests for `phone_source.py` (run with the Phone Link tests). |

## Wiring it in (about 30 lines, when you decide to)

See `phone_filter_patch.md`. In short: add the setting, add `("phone", "Phone")` to
`FILTER_SEGMENTS` only when the setting is on, and in `HistoryTab.refresh()` fetch from
`phone_source.list_rows()` when the filter is `phone` (or merge when it's `all`).

## Why separate files

- A broken or missing phone database can never break PC history.
- Turning the feature off, or deleting `PhoneLink\`, removes every trace of phone dictations.
- The PC app's database schema stays unchanged, so no migration is needed.
