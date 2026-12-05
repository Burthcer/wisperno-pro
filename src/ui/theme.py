"""
Centralized design tokens for Wisperno's Qt UI (floating pill + main dashboard),
dark theme.
Plain hex strings - usable directly in QSS stylesheets or wrapped in QColor by
callers. Every surface/text colour in the dashboard comes from here; tabs
shouldn't hard-code their own.
"""

from PySide6.QtGui import QIcon

from src.config import get_base_dir


def fallback_icon() -> QIcon:
    """The logo drawn in code (orange tile, near-black waveform) - used if the icon file is ever missing or
    fails to load, so the app never shows a blank or generic icon. A simpler stand-in for scripts/generate_icons.py."""
    from PySide6.QtCore import QRectF, Qt
    from PySide6.QtGui import QColor, QLinearGradient, QPainter, QPainterPath, QPixmap

    icon = QIcon()
    for size in (16, 24, 32, 48, 64, 128, 256):
        pix = QPixmap(size, size)
        pix.fill(Qt.GlobalColor.transparent)
        p = QPainter(pix)
        p.setRenderHint(QPainter.RenderHint.Antialiasing, True)
        p.scale(size / 256.0, size / 256.0)
        grad = QLinearGradient(0, 12, 0, 244)
        grad.setColorAt(0, QColor(PERIWINKLE))
        grad.setColorAt(1, QColor(COBALT))
        tile = QPainterPath()
        tile.addRoundedRect(QRectF(12, 12, 232, 232), 58, 58)
        p.fillPath(tile, grad)
        p.setPen(Qt.PenStyle.NoPen)
        p.setBrush(QColor(BG_APP))
        x = (256 - (5 * 26 + 4 * 12)) / 2.0
        for height in (66, 116, 162, 98, 58):
            p.drawRoundedRect(QRectF(x, 128 - height / 2.0, 26, height), 13, 13)
            x += 38
        p.end()
        icon.addPixmap(pix)
    return icon


def get_app_icon() -> QIcon:
    """Resolve assets/icons/wisperno.ico next to the app root (frozen-safe); if it is missing or
    can't be decoded, draw the logo instead - never a blank icon."""
    icon_path = get_base_dir() / "assets" / "icons" / "wisperno.ico"
    if icon_path.exists():
        icon = QIcon(str(icon_path))
        if not icon.isNull() and not icon.pixmap(32, 32).isNull():
            return icon
    return fallback_icon()

# --- Palette ------------------------------------------------------------
# The project's visual system (the comic-panel app icon): deep ink, warm paper text, cobalt and icy
# periwinkle blues, one acid-lime highlight, and hard ink offset shadows instead of soft glows.
INK_BLACK = "#17191D"
INK_DEEP = "#101215"
PAPER = "#F3F0E8"
COBALT = "#285296"
PERIWINKLE = "#A9C6FF"
NAVY = "#162A48"            # text on periwinkle / lime fills
LIME = "#DDEB79"
PANEL_RAY = "#3464B2"
LIME_WASH = "rgba(221, 235, 121, 0.10)"
LIME_WASH_HOVER = "rgba(221, 235, 121, 0.18)"
LIME_BORDER = "#4A5126"       # the lighter cobalt ray in the brand panels

# --- Floating pill ------------------------------------------------------
PILL_BG = INK_BLACK
PILL_BG_ALPHA = 0.97
PILL_BORDER = "#3C424B"
PILL_BORDER_HOVER = PERIWINKLE
PILL_BORDER_ACTIVE = LIME         # recording
PILL_SHADOW = "#050607"           # the hard offset shadow
PILL_TEXT = "#B3BAC4"
PILL_TEXT_PRIMARY = PAPER
PILL_SURFACE = "#22262C"          # inset areas (paste card preview, Live Transcription's text box)
PILL_BUTTON = "#2A2F37"
PILL_BUTTON_HOVER = "#3C424B"
PILL_BG_RECORDING = INK_BLACK
PILL_BG_PROCESSING = INK_BLACK
PILL_BG_TYPING = INK_BLACK
PILL_BG_SUCCESS = INK_BLACK
PILL_BG_WARNING = "#221F14"
PILL_ACCENT = PERIWINKLE          # filled buttons on the overlays (navy text)
PILL_ACCENT_HOVER = "#C7DAFF"
PILL_ON_ACCENT = NAVY
PILL_HIGHLIGHT = LIME             # the live waveform, the open wand

ACCENT_RECORDING = LIME
ACCENT_RECORDING_DIM = "#4A5126"
ACCENT_PROCESSING = PERIWINKLE
ACCENT_PROCESSING_DIM = "#2C3A55"
ACCENT_SUCCESS = LIME
ACCENT_ERROR = "#F2C14E"

# --- Main dashboard ---------------------------------------------------------
# Contrast of every text/background pair is checked in tests/test_ui_theme.py.
BG_APP = INK_BLACK
BG_SIDEBAR = INK_DEEP
SIDEBAR_BORDER = "#2C3138"
BG_CARD = "#20242A"
BG_CARD_HOVER = "#282D34"
BORDER_SUBTLE = "#323840"
BORDER_STRONG = "#4A515C"
INPUT_BG = "#1C1F24"
INPUT_BORDER = "#3C424B"
TEXT_PRIMARY = PAPER
TEXT_SECONDARY = "#B3BAC4"
TEXT_PLACEHOLDER = "#8E96A1"
INK = PERIWINKLE                   # primary buttons / active filter pill (navy text)
INK_HOVER = "#C7DAFF"
ON_INK = NAVY
ACCENT_PRIMARY = PERIWINKLE
ACCENT_PRIMARY_ACTIVE = "#C7DAFF"
ACCENT_PRIMARY_HOVER = "#C7DAFF"
ACCENT_PRIMARY_WASH = "rgba(169, 198, 255, 0.13)"
ACCENT_SECONDARY = LIME            # jargon/category badges
BADGE_EMERALD = "#9FE0B5"          # History "transform"/"live" badges
DANGER = "#F28B7D"
DANGER_WASH = "rgba(242, 139, 125, 0.10)"
DANGER_WASH_HOVER = "rgba(242, 139, 125, 0.18)"
DANGER_BORDER = "#5E2E28"
SUCCESS = LIME
TOOLTIP_BG = "#22262C"
SCROLLBAR_HANDLE = "#3A4049"
VRAM_GRADIENT = f"qlineargradient(x1:0, y1:0, x2:1, y2:0, stop:0 {COBALT}, stop:1 {PERIWINKLE})"
RAM_GRADIENT = "qlineargradient(x1:0, y1:0, x2:1, y2:0, stop:0 #5B636E, stop:1 #B3BAC4)"

# System Usage: ring gauges (start, end colour) and the disk-space bar segments.
GAUGE_TOTAL = ("#5B636E", "#B3BAC4")
GAUGE_APP = (COBALT, PERIWINKLE)
STORAGE_APP = PERIWINKLE
STORAGE_MODELS = LIME
STORAGE_HISTORY = "#9FE0B5"
STORAGE_RECORDINGS = "#B3BAC4"


def wash(hex_color: str, alpha: float = 0.14) -> str:
    """A soft, see-through tint of a #RRGGBB colour (as a QSS rgba()) - chip backgrounds."""
    h = hex_color.lstrip("#")
    return f"rgba({int(h[0:2], 16)}, {int(h[2:4], 16)}, {int(h[4:6], 16)}, {alpha})"


# The site's own faces (bundled in assets/fonts - see load_fonts()), with the
# Windows system faces as the fallback if a font file is ever missing.
FONT_FAMILY = "Inter Tight, Segoe UI Variable Text, Segoe UI"
FONT_FAMILY_DISPLAY = "Inter Tight, Segoe UI Variable Display, Segoe UI"
FONT_FAMILY_NUMERIC = "Inter Tight, Segoe UI Variable Display, Segoe UI"  # big numbers (metrics)
FONT_FAMILY_MONO = "JetBrains Mono, Cascadia Mono, Consolas, monospace"
FONT_FAMILY_SERIF = "Source Serif 4, Georgia, Cambria, serif"  # the editorial accent (page titles)


def load_fonts() -> None:
    """Register the bundled Inter Tight / JetBrains Mono so QSS font-family
    names resolve on machines that don't have them installed. Call once after
    the QApplication exists; a missing file just means the fallback faces."""
    from PySide6.QtGui import QFontDatabase

    fonts_dir = get_base_dir() / "assets" / "fonts"
    for name in ("InterTight-Variable.ttf", "JetBrainsMono-Variable.ttf"):
        path = fonts_dir / name
        if path.exists():
            QFontDatabase.addApplicationFont(str(path))

# Checkboxes: an unticked box needs an outline you can actually see on the dark
# cards, and a ticked one needs a tick (an orange fill alone reads as "maybe").
CHECKBOX_OFF_BORDER = "#8A877E"
CHECKMARK_ICON = (get_base_dir() / "assets" / "icons" / "check.png").as_posix()

MAIN_WINDOW_QSS = f"""
QMainWindow, QWidget {{
    background-color: {BG_APP};
    color: {TEXT_PRIMARY};
    font-family: {FONT_FAMILY};
    font-size: 10pt;
}}
/* Text sits on whatever surface holds it - with BG_APP from the rule above,
   every label/checkbox inside a white card would show up as a cream block. */
QLabel, QCheckBox, QRadioButton {{
    background-color: transparent;
}}
QToolTip {{
    background-color: {TOOLTIP_BG};
    color: {TEXT_PRIMARY};
    border: 1px solid {BORDER_SUBTLE};
    padding: 6px 8px;
    border-radius: 6px;
}}
QWidget#sidebar {{
    background-color: {BG_SIDEBAR};
    border-right: 1px solid {SIDEBAR_BORDER};
}}
QListWidget#sidebarNav {{
    background-color: transparent;
    border: none;
    padding: 4px 10px;
    outline: none;
}}
QListWidget#sidebarNav::item {{
    color: {TEXT_SECONDARY};
    padding: 8px 12px;
    margin: 1px 0;
    height: 20px;
    border-radius: 8px;
    border: 1px solid transparent;
    border-left: 2px solid transparent;
}}
QListWidget#sidebarNav::item:selected {{
    background-color: {BG_CARD};
    border: 1px solid {BORDER_SUBTLE};
    border-left: 2px solid {ACCENT_PRIMARY};
    color: {TEXT_PRIMARY};
    font-weight: 600;
}}
QListWidget#sidebarNav::item:hover:!selected {{
    background-color: {BG_CARD_HOVER};
    color: {TEXT_PRIMARY};
}}
QLabel#brand {{
    font-family: {FONT_FAMILY_DISPLAY};
    font-size: 16pt;
    font-weight: 700;
    color: {TEXT_PRIMARY};
    padding: 8px 20px 12px 20px;
}}
QPushButton#liveTranscribeBtn {{
    background-color: {LIME_WASH};
    border: 1px solid {LIME_BORDER};
    border-radius: 16px;
    margin: 0 10px 12px 10px;
    padding: 9px 12px;
    color: {LIME};
    font-weight: 600;
    text-align: left;
}}
QPushButton#liveTranscribeBtn:hover {{
    background-color: {LIME_WASH_HOVER};
    border-color: {LIME};
}}
QLabel#versionFooter {{
    color: {TEXT_PLACEHOLDER};
    font-family: {FONT_FAMILY_MONO};
    font-size: 8pt;
    padding: 6px 20px;
}}
QFrame#card, QFrame#metricCard {{
    background-color: {BG_CARD};
    border: 1px solid {BORDER_SUBTLE};
    border-radius: 10px;
}}
QFrame#metricCard {{
    border-right: 4px solid {PILL_SHADOW};
    border-bottom: 4px solid {PILL_SHADOW};
}}
QLineEdit, QTextEdit, QPlainTextEdit, QComboBox, QSpinBox {{
    background-color: {INPUT_BG};
    border: 1px solid {INPUT_BORDER};
    border-radius: 8px;
    padding: 7px 10px;
    color: {TEXT_PRIMARY};
    selection-background-color: {ACCENT_PRIMARY};
    selection-color: {ON_INK};
}}
QLineEdit:hover, QComboBox:hover, QSpinBox:hover {{
    border: 1px solid {BORDER_STRONG};
}}
QLineEdit:focus, QTextEdit:focus, QPlainTextEdit:focus, QComboBox:focus, QSpinBox:focus {{
    border: 1px solid {ACCENT_PRIMARY};
}}
QComboBox::drop-down {{
    border: none;
    width: 24px;
}}
QComboBox QAbstractItemView {{
    background-color: {BG_CARD};
    border: 1px solid {BORDER_SUBTLE};
    border-radius: 8px;
    padding: 4px;
    color: {TEXT_PRIMARY};
    selection-background-color: {ACCENT_PRIMARY_WASH};
    selection-color: {TEXT_PRIMARY};
    outline: none;
}}
QPushButton {{
    background-color: {BG_CARD};
    border: 1px solid {INPUT_BORDER};
    border-radius: 6px;
    padding: 7px 16px;
    color: {TEXT_PRIMARY};
    font-weight: 500;
}}
QPushButton:hover {{
    background-color: {BG_CARD_HOVER};
    border-color: {BORDER_STRONG};
}}
QPushButton:pressed {{
    background-color: {BORDER_SUBTLE};
}}
QPushButton#primary {{
    background-color: {INK};
    border: none;
    color: {ON_INK};
    font-weight: 600;
}}
QPushButton#primary:hover {{
    background-color: {INK_HOVER};
}}
QPushButton#danger {{
    color: {DANGER};
}}
QPushButton#danger:hover {{
    background-color: {DANGER_WASH};
    border-color: {DANGER_BORDER};
}}
QPushButton#filterPill {{
    background-color: transparent;
    border: 1px solid {INPUT_BORDER};
    border-radius: 12px;
    padding: 6px 14px;
    color: {TEXT_SECONDARY};
}}
QPushButton#filterPill:hover {{
    color: {TEXT_PRIMARY};
    background-color: {BG_CARD};
}}
QPushButton#filterPill[active="true"] {{
    background-color: {INK};
    border: 1px solid {INK};
    color: {ON_INK};
    font-weight: 600;
}}
QTableWidget, QListWidget, QTreeWidget {{
    background-color: {BG_CARD};
    border: 1px solid {BORDER_SUBTLE};
    border-radius: 12px;
    gridline-color: {BG_SIDEBAR};
    color: {TEXT_PRIMARY};
    selection-background-color: {ACCENT_PRIMARY_WASH};
    selection-color: {TEXT_PRIMARY};
}}
QHeaderView::section {{
    background-color: {BG_CARD};
    color: {TEXT_SECONDARY};
    font-family: {FONT_FAMILY_MONO};
    font-size: 8pt;
    font-weight: 600;
    border: none;
    border-bottom: 1px solid {BORDER_SUBTLE};
    padding: 8px 6px;
}}
QTabWidget::pane {{
    border: none;
    border-top: 1px solid {BORDER_SUBTLE};
    background-color: {BG_APP};
}}
QTabBar::tab {{
    background-color: transparent;
    color: {TEXT_SECONDARY};
    padding: 8px 2px;
    margin-right: 22px;
    border: none;
    border-bottom: 2px solid transparent;
}}
QTabBar::tab:hover:!selected {{
    color: {TEXT_PRIMARY};
}}
QTabBar::tab:selected {{
    background-color: transparent;
    color: {TEXT_PRIMARY};
    font-weight: 600;
    border-bottom: 2px solid {ACCENT_PRIMARY};
}}
QScrollBar:vertical {{
    background: transparent;
    width: 8px;
    margin: 2px 2px 2px 0px;
}}
QScrollBar::handle:vertical {{
    background: {SCROLLBAR_HANDLE};
    min-height: 28px;
    border-radius: 3px;
}}
QScrollBar::handle:vertical:hover {{
    background: {BORDER_STRONG};
}}
QScrollBar::add-line:vertical, QScrollBar::sub-line:vertical {{
    height: 0px;
}}
QScrollBar::add-page:vertical, QScrollBar::sub-page:vertical {{
    background: transparent;
}}
QCheckBox {{
    color: {TEXT_PRIMARY};
    spacing: 10px;
}}
QCheckBox::indicator {{
    width: 18px;
    height: 18px;
    border: 2px solid {CHECKBOX_OFF_BORDER};
    border-radius: 5px;
    background-color: {BG_APP};
}}
QCheckBox::indicator:hover {{
    border-color: {ACCENT_PRIMARY};
}}
QCheckBox::indicator:checked {{
    background-color: {ACCENT_PRIMARY};
    border-color: {ACCENT_PRIMARY};
    image: url({CHECKMARK_ICON});
}}
QSlider::groove:horizontal {{
    height: 4px;
    background: {BORDER_SUBTLE};
    border-radius: 2px;
}}
QSlider::sub-page:horizontal {{
    height: 4px;
    background: {ACCENT_PRIMARY};
    border-radius: 2px;
}}
QSlider::add-page:horizontal {{
    height: 4px;
    background: {BORDER_SUBTLE};
    border-radius: 2px;
}}
QSlider::handle:horizontal {{
    width: 16px;
    height: 16px;
    margin: -6px 0;
    border-radius: 8px;
    background: {BG_CARD};
    border: 2px solid {ACCENT_PRIMARY};
}}
QSlider::handle:horizontal:hover {{
    background: {ACCENT_PRIMARY_WASH};
}}
QProgressBar {{
    background-color: {BORDER_SUBTLE};
    border: none;
    border-radius: 4px;
    text-align: center;
    color: {TEXT_PRIMARY};
}}
QProgressBar::chunk {{
    background-color: {ACCENT_PRIMARY};
    border-radius: 4px;
}}
QLabel#metric {{ font-family: {FONT_FAMILY_NUMERIC}; font-size: 20pt; font-weight: 600; color: {TEXT_PRIMARY}; }}
QLabel#metricLabel {{ color: {TEXT_SECONDARY}; font-family: {FONT_FAMILY_MONO}; font-size: 8pt; }}
QLabel#sectionTitle {{
    font-family: {FONT_FAMILY_SERIF};
    font-size: 22pt;
    font-weight: 400;
    color: {TEXT_PRIMARY};
    padding: 4px 0 8px 0;
}}
"""
