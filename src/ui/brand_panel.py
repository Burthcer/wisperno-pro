"""
The sidebar's brand header: slanted comic panels (the app icon's cobalt / periwinkle / ink, the comic-panel
look) with the wordmark set in the editorial serif over a hard ink offset shadow, and a slanted lime PRO tag.
Painted, so it scales cleanly and needs no image file. Colours: theme tokens only.
"""

from PySide6.QtCore import QPointF, QRectF, Qt
from PySide6.QtGui import QColor, QFont, QPainter, QPainterPath, QPolygonF, QTransform
from PySide6.QtWidgets import QWidget

from src.branding import APP_NAME
from src.ui import theme

HEIGHT = 118


def _poly(*points) -> QPainterPath:
    path = QPainterPath()
    path.addPolygon(QPolygonF([QPointF(x, y) for x, y in points]))
    path.closeSubpath()
    return path


class BrandPanel(QWidget):
    def __init__(self, parent=None):
        super().__init__(parent)
        self.setFixedHeight(HEIGHT)
        self.setToolTip(APP_NAME)

    def paintEvent(self, event) -> None:
        w, h = float(self.width()), float(HEIGHT)
        p = QPainter(self)
        p.setRenderHint(QPainter.RenderHint.Antialiasing, True)
        p.fillRect(self.rect(), QColor(theme.BG_SIDEBAR))
        p.setPen(Qt.PenStyle.NoPen)
        gutter = 5.0
        # panel 1: the big cobalt one, top left
        p.fillPath(_poly((0, 0), (w * 0.66, 0), (w * 0.60, h * 0.70), (0, h * 0.76)), QColor(theme.COBALT))
        p.fillPath(_poly((0, 0), (w * 0.22, 0), (0, h * 0.26)), QColor(theme.PANEL_RAY))
        # panel 2: icy periwinkle, top right, with two cobalt speed slashes
        x2 = w * 0.66 + gutter
        p.fillPath(_poly((x2 + 6, 0), (w, 0), (w, h * 0.46), (x2 - 3, h * 0.54)), QColor(theme.PERIWINKLE))
        for a, b in ((0.12, 0.17), (0.24, 0.27)):
            left = x2 + 6 + (w - x2) * a
            p.fillPath(_poly((left, 0), (left + (w - x2) * (b - a), 0), (left - 16, h * 0.53), (left - 19, h * 0.53)),
                       QColor(theme.COBALT))
        # panel 3: charcoal with halftone dots, bottom right
        p.fillPath(_poly((x2 - 4, h * 0.54 + gutter), (w, h * 0.46 + gutter), (w, h), (x2 - 10, h)), QColor(theme.BG_CARD))
        dot = QColor(theme.BORDER_SUBTLE)
        p.setBrush(dot)
        for row in range(2):
            for col in range(4):
                p.drawEllipse(QPointF(x2 + 10 + col * 11 - row * 4, h * 0.70 + row * 10 - col * 1.2), 1.6, 1.6)

        # wordmark: serif, paper, with a hard ink offset shadow
        font = QFont([f.strip() for f in theme.FONT_FAMILY_SERIF.split(",")][0])
        font.setFamilies([f.strip() for f in theme.FONT_FAMILY_SERIF.split(",")])
        font.setPixelSize(27)
        font.setItalic(True)
        p.setFont(font)
        text_rect = QRectF(16, h * 0.18, w - 24, 40)
        name = APP_NAME.replace(" Pro", "")
        p.setPen(QColor(theme.INK_DEEP))
        p.drawText(text_rect.translated(2.5, 2.5), Qt.AlignmentFlag.AlignLeft | Qt.AlignmentFlag.AlignVCenter, name)
        p.setPen(QColor(theme.PAPER))
        p.drawText(text_rect, Qt.AlignmentFlag.AlignLeft | Qt.AlignmentFlag.AlignVCenter, name)

        # slanted lime PRO tag, bottom left
        tag = QRectF(16, h * 0.62, 46, 20)
        p.save()
        p.setTransform(QTransform().translate(tag.center().x(), tag.center().y()).shear(-0.18, 0)
                       .translate(-tag.center().x(), -tag.center().y()), True)
        p.setBrush(QColor(theme.INK_DEEP))
        p.drawRoundedRect(tag.translated(2.5, 2.5), 3, 3)
        p.setBrush(QColor(theme.LIME))
        p.drawRoundedRect(tag, 3, 3)
        tag_font = QFont([f.strip() for f in theme.FONT_FAMILY.split(",")][0])
        tag_font.setPixelSize(12)
        tag_font.setWeight(QFont.Weight.Black)
        tag_font.setLetterSpacing(QFont.SpacingType.AbsoluteSpacing, 1.5)
        p.setFont(tag_font)
        p.setPen(QColor(theme.NAVY))
        p.drawText(tag, Qt.AlignmentFlag.AlignCenter, "PRO")
        p.restore()
        p.end()
