"""
Comic-panel touches applied to the whole dashboard in one place (MainWindow calls decorate() once):

- every page title (QLabel#sectionTitle) gets a slanted cobalt marker stroke behind its lower half, with an ink offset,
  like the slanted tags in the logo (cobalt, so the paper-white title stays readable);
- the stat cards' hard ink "shadow" is plain stylesheet (a thick near-black right and bottom border, theme.py); a
  QGraphicsDropShadowEffect blanked the card's contents and makes Qt redraws glitchy.

Colours: theme tokens only.
"""

from PySide6.QtCore import QEvent, QObject, QPointF, Qt
from PySide6.QtGui import QColor, QFontMetricsF, QPainter, QPainterPath, QPolygonF
from PySide6.QtWidgets import QLabel, QWidget

from src.ui import theme


class _TitleMarker(QObject):
    """Paints the marker stroke under a title's text before the label paints the text on top."""

    def eventFilter(self, label, event) -> bool:
        if event.type() == QEvent.Type.Paint and isinstance(label, QLabel):
            fm = QFontMetricsF(label.font())
            rect = label.contentsRect()
            text_w = min(fm.horizontalAdvance(label.text()), rect.width())
            left = rect.left() + label.indent() if label.indent() > 0 else rect.left()
            base = rect.top() + (rect.height() + fm.ascent() - fm.descent()) / 2.0  # text baseline (vertically centred)
            top, bottom = base - fm.ascent() * 0.42, base + fm.descent() * 0.6
            skew = 6.0
            shape = QPolygonF([QPointF(left - 4 + skew, top), QPointF(left + text_w + 10 + skew, top),
                               QPointF(left + text_w + 10, bottom), QPointF(left - 4, bottom)])
            p = QPainter(label)
            p.setRenderHint(QPainter.RenderHint.Antialiasing, True)
            p.setPen(Qt.PenStyle.NoPen)
            shadow = QPainterPath()
            shadow.addPolygon(shape.translated(3, 3))
            p.fillPath(shadow, QColor(theme.INK_DEEP))
            band = QPainterPath()
            band.addPolygon(shape)
            fill = QColor(theme.COBALT)
            p.fillPath(band, fill)
            p.end()
        return False  # the label still paints its own text, over the stroke



def decorate(root: QWidget) -> None:
    marker = _TitleMarker(root)
    for label in root.findChildren(QLabel, "sectionTitle"):
        label.installEventFilter(marker)
