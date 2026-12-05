"""
Page-switch motion for the dashboard: when you change tab, the new page fades in and glides up a few pixels, so
switching feels alive instead of snapping.

    AnimatedStack      a QStackedWidget that animates whichever page becomes current
    animate_in(widget) the same motion for any widget (used for Settings' sub-tabs)

The fade uses a temporary QGraphicsOpacityEffect that is removed when the animation ends (an effect left on a big page
makes every later repaint slower). Honours "reduce motion": set `ENABLED = False` to switch it off.
"""

from PySide6.QtCore import QEasingCurve, QParallelAnimationGroup, QPoint, QPropertyAnimation, Qt
from PySide6.QtWidgets import QGraphicsOpacityEffect, QStackedWidget, QTabWidget, QWidget

ENABLED = True
DURATION_MS = 260
SLIDE_PX = 14


def animate_in(widget: QWidget, duration: int = DURATION_MS, slide: int = SLIDE_PX) -> None:
    """Fade `widget` in from transparent while it glides up by `slide` pixels."""
    if not ENABLED or widget is None or not widget.isVisible():
        return
    previous = getattr(widget, "_page_anim", None)
    if previous is not None:
        previous.stop()
        previous.finished.emit()  # runs the cleanup below for the interrupted animation

    effect = QGraphicsOpacityEffect(widget)
    effect.setOpacity(0.0)
    widget.setGraphicsEffect(effect)

    fade = QPropertyAnimation(effect, b"opacity", widget)
    fade.setStartValue(0.0)
    fade.setEndValue(1.0)
    fade.setDuration(duration)
    fade.setEasingCurve(QEasingCurve.Type.OutCubic)

    end = widget.pos()
    glide = QPropertyAnimation(widget, b"pos", widget)
    glide.setStartValue(QPoint(end.x(), end.y() + slide))
    glide.setEndValue(end)
    glide.setDuration(duration)
    glide.setEasingCurve(QEasingCurve.Type.OutCubic)

    group = QParallelAnimationGroup(widget)
    group.addAnimation(fade)
    group.addAnimation(glide)

    def done() -> None:
        if getattr(widget, "_page_anim", None) is group:
            widget._page_anim = None
            widget.move(end)
            widget.setGraphicsEffect(None)

    group.finished.connect(done)
    widget._page_anim = group
    group.start(QParallelAnimationGroup.DeletionPolicy.DeleteWhenStopped)


class AnimatedStack(QStackedWidget):
    def setCurrentIndex(self, index: int) -> None:
        changed = index != self.currentIndex()
        super().setCurrentIndex(index)
        if changed and self.isVisible():
            animate_in(self.currentWidget())


def animate_tabs(tabs: QTabWidget) -> None:
    """Give a QTabWidget the same motion when its tab changes."""
    tabs.currentChanged.connect(lambda i: animate_in(tabs.widget(i)) if tabs.isVisible() else None)
