"""
Real lists when pasting into rich editors: text with a list also goes on the clipboard as HTML ("HTML Format"), so
Gmail, Google Docs, Notion and the Claude / ChatGPT apps paste real bullets and numbering. The plain text stays on the
clipboard too, so every other app pastes exactly what it did before.

Only for the apps in RICH_APPS: Word and Outlook also read HTML but restyle it with their own HTML fonts, and code
editors and terminals must get plain text.
"""

import html
import re
from typing import List, Optional

from loguru import logger

# Browsers and Electron editors whose text boxes accept rich (HTML) paste.
RICH_APPS = frozenset({
    "chrome.exe", "msedge.exe", "firefox.exe", "brave.exe", "opera.exe", "arc.exe", "vivaldi.exe",
    "notion.exe", "claude.exe", "chatgpt.exe", "obsidian.exe",
})

_BULLET_RE = re.compile(r"^\s*(?:•|[-*])\s+(.*)$")
_NUMBER_RE = re.compile(r"^\s*(\d{1,3})[.)]\s+(.*)$")


def has_list(text: str) -> bool:
    lines = text.splitlines()
    return sum(bool(_BULLET_RE.match(l) or _NUMBER_RE.match(l)) for l in lines) >= 2


def to_html(text: str) -> str:
    """Plain cleaned text -> an HTML fragment: blank-line paragraphs become <p>, "• " lines a <ul>, "1. " lines
    an <ol> that starts at the first number. Everything else is escaped."""
    out: List[str] = []
    para: List[str] = []
    kind: Optional[str] = None  # "ul" | "ol" while inside a list

    def close_para() -> None:
        if para:
            out.append("<p>" + "<br>".join(para) + "</p>")
            para.clear()

    def close_list() -> None:
        nonlocal kind
        if kind:
            out.append(f"</{kind}>")
            kind = None

    for line in text.splitlines():
        bullet, number = _BULLET_RE.match(line), _NUMBER_RE.match(line)
        if bullet or number:
            close_para()
            want = "ul" if bullet else "ol"
            if kind != want:
                close_list()
                out.append("<ul>" if bullet else f'<ol start="{number.group(1)}">')
                kind = want
            item = bullet.group(1) if bullet else number.group(2)
            out.append(f"<li>{html.escape(item.strip())}</li>")
        elif not line.strip():
            close_para()
            close_list()
        else:
            close_list()
            para.append(html.escape(line.strip()))
    close_para()
    close_list()
    return "".join(out)


def cf_html(fragment: str) -> bytes:
    """Wrap an HTML fragment in the Windows "HTML Format" clipboard header (byte offsets into the UTF-8 payload)."""
    header = "Version:0.9\r\nStartHTML:{:010d}\r\nEndHTML:{:010d}\r\nStartFragment:{:010d}\r\nEndFragment:{:010d}\r\n"
    pre = "<html><body><!--StartFragment-->"
    post = "<!--EndFragment--></body></html>"
    probe = header.format(0, 0, 0, 0).encode("utf-8")
    start_html = len(probe)
    start_frag = start_html + len(pre.encode("utf-8"))
    end_frag = start_frag + len(fragment.encode("utf-8"))
    end_html = end_frag + len(post.encode("utf-8"))
    return header.format(start_html, end_html, start_frag, end_frag).encode("utf-8") + (pre + fragment + post).encode("utf-8")


def set_clipboard(text: str, html_fragment: str) -> bool:
    """Put plain text AND HTML on the Windows clipboard in one go. False if the clipboard couldn't be opened."""
    import ctypes
    import time

    user32, kernel32 = ctypes.windll.user32, ctypes.windll.kernel32
    kernel32.GlobalAlloc.restype = ctypes.c_void_p
    kernel32.GlobalLock.restype = ctypes.c_void_p
    kernel32.GlobalLock.argtypes = [ctypes.c_void_p]
    kernel32.GlobalUnlock.argtypes = [ctypes.c_void_p]
    user32.SetClipboardData.argtypes = [ctypes.c_uint, ctypes.c_void_p]

    def global_bytes(data: bytes):
        handle = kernel32.GlobalAlloc(0x0002, len(data))  # GMEM_MOVEABLE
        ctypes.memmove(kernel32.GlobalLock(handle), data, len(data))
        kernel32.GlobalUnlock(handle)
        return handle

    for attempt in range(6):  # another app may hold the clipboard open for a moment
        if user32.OpenClipboard(None):
            break
        time.sleep(0.03 * (attempt + 1))
    else:
        return False
    try:
        user32.EmptyClipboard()
        user32.SetClipboardData(13, global_bytes((text + "\0").encode("utf-16-le")))  # CF_UNICODETEXT
        user32.SetClipboardData(user32.RegisterClipboardFormatW("HTML Format"), global_bytes(cf_html(html_fragment) + b"\0"))
        return True
    except Exception as e:
        logger.warning(f"[RICH PASTE] could not write HTML to the clipboard: {e}")
        return False
    finally:
        user32.CloseClipboard()


def _demo() -> None:
    text = "Three things:\n• Milk\n• Eggs & bread\n\nAnswers:\n2. Yes\n3. No"
    assert has_list(text) and not has_list("One line.\nTwo lines.")
    frag = to_html(text)
    assert frag == ("<p>Three things:</p><ul><li>Milk</li><li>Eggs &amp; bread</li></ul>"
                    '<p>Answers:</p><ol start="2"><li>Yes</li><li>No</li></ol>'), frag
    data = cf_html(frag)
    head = data.decode("utf-8")
    start, end = int(re.search(r"StartFragment:(\d+)", head).group(1)), int(re.search(r"EndFragment:(\d+)", head).group(1))
    assert data[start:end].decode("utf-8") == frag, "offsets must point at the fragment"
    print("rich_paste OK")


if __name__ == "__main__":
    _demo()
