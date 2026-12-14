# Phone dictations in the PC app

**Off by default.** The PC app shows only laptop dictations until you switch this on.

## Turning it on

1. In the phone app: **Keep a copy on the laptop** (off by default). Phone Link then saves each phone
   dictation to its own database, `%APPDATA%\\WispernoPro\\PhoneLink\\phone_dictations.db`.
2. In the PC app: **Settings -> Privacy & data -> Show phone dictations in History**.

History then gets a **Phone** filter, and **All** mixes phone items in by time (pinned PC items stay on
top). A phone item is tagged "Phone · <app>" and can be copied or deleted. Pin, favourite,
re-transcribe and add-to-dictionary don't apply to it. The metrics strip stays laptop-only.

## The pieces

| File | What it does |
|---|---|
| `src/phone_source.py` | Reads the phone database **read-only** (only Delete writes to it). |
| `src/ui/history_tab.py` | The Phone filter, merged "All", phone cards. |
| `src/ui/settings_tab.py` | The setting (`show_phone_dictations` in the app's settings table). |
| `tests/` here, and `tests/test_phone_history_view.py` | Tests for the reader and for the on/off behaviour. |

## Why a separate database

- A broken or missing phone database can never break PC history.
- Turning the setting off hides every trace; deleting `PhoneLink\\` removes them.
- The PC app's database schema is unchanged, so there is nothing to migrate.

Note: the installed PC app only gets this when a new version of it is built from this branch.
