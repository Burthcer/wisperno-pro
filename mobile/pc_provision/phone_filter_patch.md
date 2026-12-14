# Wiring the Phone filter into the PC app (apply only when you want the feature)

1. **Setting** (`src/ui/settings_tab.py`, History section): a checkbox
   "Show phone dictations in History" stored as `show_phone_dictations` (default off) through the
   same `db.get_setting` / `db.set_setting` calls the other checkboxes use.

2. **Filter pill** (`src/ui/history_tab.py`): build the pills from

   ```python
   segments = FILTER_SEGMENTS + ([("phone", "Phone")] if self.engine.db.get_setting("show_phone_dictations") == "1" else [])
   ```

3. **Rows** (`HistoryTab.refresh`):

   ```python
   from mobile.pc_provision import phone_source
   show_phone = self.engine.db.get_setting("show_phone_dictations") == "1"
   search = self.search_box.text().strip() or None
   if self._filter_mode == "phone":
       rows = phone_source.list_rows(search)
   else:
       rows = self.engine.db.list_history(search=search, pinned_only=pinned_only, entry_type=entry_type)
       if show_phone and self._filter_mode == "all":
           rows = phone_source.merge_by_time(rows, phone_source.list_rows(search))
   ```

4. **Cards**: for `row["entry_type"] == "phone"`, show a "Phone · <app>" tag, hide the
   re-transcribe, pin and favourite buttons, and route delete to `phone_source.delete(row["id"])`.

5. **Stats**: leave the metrics row laptop-only (phone dictations have their own timing).
