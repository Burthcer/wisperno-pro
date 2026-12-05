"""Real lists in rich editors: a list pasted into a browser / Notion / Claude also carries HTML; anything else, and any
text without a list, stays plain.

Run: python tests/test_rich_paste.py
"""
import sys
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from src import rich_paste  # noqa: E402
from src.injector import TextInjector  # noqa: E402


def main() -> None:
    rich_paste._demo()
    listy, plain = "Pack:\n• Charger\n• Passport", "Just one sentence."
    for app, text, want_html in (("chrome.exe", listy, True), ("claude.exe", listy, True),
                                 ("winword.exe", listy, False), ("code.exe", listy, False), ("chrome.exe", plain, False)):
        inj = TextInjector()
        with mock.patch("src.app_context.foreground_app", return_value=app), \
                mock.patch.object(rich_paste, "set_clipboard", return_value=True) as rich, \
                mock.patch.object(inj, "_clip_copy_with_retry", return_value=True) as flat:
            assert inj._write_clipboard(text)
        assert rich.called == want_html and flat.called == (not want_html), (app, text)
    print("PASS: HTML lists only for rich apps; Word, editors and list-free text stay plain.")


if __name__ == "__main__":
    main()
