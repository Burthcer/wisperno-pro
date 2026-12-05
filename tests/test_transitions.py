"""Page switches animate (fade + glide) and clean up after themselves.

Run: python tests/test_transitions.py
"""
import os
import sys
from pathlib import Path

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from PySide6.QtTest import QTest  # noqa: E402
from PySide6.QtWidgets import QApplication, QLabel, QTabWidget  # noqa: E402

APP = QApplication.instance() or QApplication([])

from src.ui.transitions import AnimatedStack, animate_tabs  # noqa: E402


def main() -> None:
    stack = AnimatedStack()
    a, b = QLabel("a"), QLabel("b")
    stack.addWidget(a)
    stack.addWidget(b)
    stack.resize(300, 200)
    stack.show()
    QTest.qWait(30)
    stack.setCurrentIndex(1)
    assert b.graphicsEffect() is not None and getattr(b, "_page_anim", None) is not None, "the new page is animating"
    stack.setCurrentIndex(0)  # an interrupted animation must not leave an effect behind
    QTest.qWait(600)
    for page in (a, b):
        assert page.graphicsEffect() is None and getattr(page, "_page_anim", None) is None, "effect removed after the animation"
    tabs = QTabWidget()
    tabs.addTab(QLabel("1"), "one")
    tabs.addTab(QLabel("2"), "two")
    animate_tabs(tabs)
    tabs.show()
    QTest.qWait(30)
    tabs.setCurrentIndex(1)
    QTest.qWait(600)
    assert tabs.widget(1).graphicsEffect() is None
    print("PASS: pages fade and glide in, and no effect is left behind.")


if __name__ == "__main__":
    main()
