"""
Qt Floating Pill widget.

A small capsule that floats over every app, drawn with per-pixel alpha in a window of FIXED size. Only the capsule
inside the window animates; the window itself never resizes. (It used to resize every frame while it grew or shrank,
which made it flicker, jump and show clipped square edges, worst over remote desktop.) The window's input mask is
kept to the capsule plus a small margin, so the clear area around it never blocks clicks on the app underneath.

  idle         a slim line; under the mouse it opens into [mic] [wand v]
  mic_starting [x]  waiting dots              [check]
  recording    [x]  live waveform from the mic [check]
  processing   animated dots (+ the name of a Transforms run, if any)
  toasts       one short line (mode change, warnings, errors)

Interaction: drag it anywhere (the spot is remembered), click it to start a dictation (or open the dashboard / do
nothing - Settings -> General). While recording the x cancels (nothing is typed) and the check finishes. A click is
judged where the button went DOWN, and a little wobble (remote desktop, touchpads) still counts as a click.
"""

import math
from collections import deque
from typing import Optional, Sequence

from loguru import logger
from PySide6.QtCore import QPoint, QPointF, QRect, QRectF, Qt, QTimer, Signal
from PySide6.QtGui import QColor, QFont, QFontMetrics, QGuiApplication, QPainter, QPainterPath, QPen, QRegion
from PySide6.QtWidgets import QMenu, QWidget

from src.branding import APP_NAME, OVERLAY_WINDOW_TITLE
from src.ui import theme

STATE_LOADING = "loading"
STATE_IDLE = "idle"
STATE_RECORDING = "recording"
STATE_PROCESSING = "processing"
STATE_TYPING = "typing"
STATE_SUCCESS = "success"
STATE_MODE_CHANGED = "mode_changed"
STATE_ERROR = "error"
STATE_SELECTION_PROCESSING = "selection_processing"
STATE_SELECTION_SUCCESS = "selection_success"
STATE_FALLBACK_WARNING = "fallback_warning"
STATE_CPU_MODE = "cpu_mode"
STATE_NO_SELECTION = "no_selection"
STATE_NO_CHANGE = "no_change"
STATE_ENGINE_FALLBACK = "engine_fallback"
# Key pressed (or pill clicked), mic still opening - "wait". Becomes STATE_RECORDING ("speak now") only once real
# audio arrives from the device.
STATE_MIC_STARTING = "mic_starting"
STATE_MIC_ERROR = "mic_error"

CLICK_DICTATE = "dictate"
CLICK_DASHBOARD = "dashboard"
CLICK_NONE = "none"

SHAPE_PILL = "pill"
SHAPE_BOX = "box"
BOX_RADIUS = 6.0             # corner radius of the "box" shape

# Settings -> "Pill position" presets: id -> (label, horizontal edge, vertical edge).
POSITION_PRESETS = {
    "bottom_center": ("Bottom center (default)", "center", "bottom"),
    "bottom_left": ("Bottom left", "left", "bottom"),
    "bottom_right": ("Bottom right", "right", "bottom"),
    "top_center": ("Top center", "center", "top"),
    "top_left": ("Top left", "left", "top"),
    "top_right": ("Top right", "right", "top"),
}
PRESET_MARGIN = 24

WIN_W, WIN_H = 460, 80       # the fixed window; the capsule is drawn centred in it
PILL_H = 36                  # capsule height while something is happening
IDLE_W, IDLE_H = 46, 10      # at rest: a slim line
HOVER_W, HOVER_H = 112, 38   # under the cursor: [mic] [wand]
MIC_W = 50
WAND_EXTRA = 24              # the wand slides open this much to show its arrow while the mouse is on it
ACTIVE_W = 176               # [x] waveform [check]
BUSY_W = 80
SUCCESS_W = 58
TOAST_MIN_W, TOAST_MAX_W = 140, 440
BOTTOM_OFFSET = 96           # default spot: bottom centre, this far up from the bottom of the screen
DRAG_THRESHOLD_PX = 9        # a wobble smaller than this is still a click
HIT_MARGIN = 12              # the mouse counts as "on the pill" this far outside the capsule
SHADOW = QPointF(2.5, 3.0)   # hard ink offset shadow (the comic-panel look)
WAVE_BARS = 24
EDGE_PAD = 5                 # gap between the capsule edge and the x / check buttons

_TOASTS = {
    STATE_MIC_ERROR: "Microphone didn't start. Check Settings",
    STATE_ERROR: f"{APP_NAME} is still starting. See logs/wisperno.log",
    STATE_FALLBACK_WARNING: "Used quick formatting this time",
    STATE_CPU_MODE: "CPU mode: no dedicated GPU found",
    STATE_NO_SELECTION: "Select some text first",
    STATE_NO_CHANGE: "Already looks good, nothing to change",
    STATE_ENGINE_FALLBACK: "Old engine retired, switched to a supported one",
}
# Safety net: a busy pill that has not been told it's finished after this long goes back to idle by itself.
BUSY_TIMEOUT_SECONDS = 90.0

_TOAST_SECONDS = {
    STATE_MIC_ERROR: 3.0, STATE_FALLBACK_WARNING: 2.5, STATE_CPU_MODE: 4.0,
    STATE_NO_SELECTION: 2.2, STATE_NO_CHANGE: 2.2, STATE_ENGINE_FALLBACK: 4.0, STATE_MODE_CHANGED: 1.2,
    STATE_PROCESSING: BUSY_TIMEOUT_SECONDS, STATE_TYPING: BUSY_TIMEOUT_SECONDS,
    STATE_SELECTION_PROCESSING: BUSY_TIMEOUT_SECONDS,
    # STATE_ERROR never auto-collapses: an init failure stays visible until fixed.
}
_BUSY = (STATE_PROCESSING, STATE_TYPING, STATE_SELECTION_PROCESSING)


def _font(point_size: float, weight: QFont.Weight = QFont.Weight.Normal, mono: bool = False) -> QFont:
    families = [f.strip() for f in (theme.FONT_FAMILY_MONO if mono else theme.FONT_FAMILY).split(",")]
    font = QFont(families[0])
    font.setFamilies(families)
    font.setPointSizeF(point_size)
    font.setWeight(weight)
    return font


class FloatingPill(QWidget):
    """The always-visible dictation pill."""

    dashboard_requested = Signal()
    cycle_mode_requested = Signal()
    hide_pill_requested = Signal()
    snooze_requested = Signal(int)  # minutes
    quit_requested = Signal()
    toggle_dictation_requested = Signal()   # click on the idle pill (when set to "dictate")
    finish_dictation_requested = Signal()   # the check while recording
    cancel_dictation_requested = Signal()   # the x while recording
    position_changed = Signal(int, int)     # capsule centre (x, y) after the user drags it
    position_reset_requested = Signal()
    transform_menu_requested = Signal()     # the little arrow on the wand: choose which transform
    transform_apply_requested = Signal()    # the wand itself: run the chosen transform on the selected text

    def __init__(
        self,
        initial_mode: str = "POLISH",
        hotkey_label: str = "Ctrl+Alt",
        always_on_top: bool = True,
        click_action: str = CLICK_DICTATE,
        position: Optional[Sequence[int]] = None,
        shape: str = SHAPE_PILL,
    ):
        # WindowDoesNotAcceptFocus (WS_EX_NOACTIVATE): clicking/dragging the pill must never take the keyboard focus
        # from the app being dictated into.
        flags = Qt.WindowType.FramelessWindowHint | Qt.WindowType.Tool | Qt.WindowType.WindowDoesNotAcceptFocus
        if always_on_top:
            flags |= Qt.WindowType.WindowStaysOnTopHint
        super().__init__(None, flags)
        self.setAttribute(Qt.WidgetAttribute.WA_TranslucentBackground, True)
        self.setAttribute(Qt.WidgetAttribute.WA_ShowWithoutActivating, True)
        self.setAttribute(Qt.WidgetAttribute.WA_NoSystemBackground, True)
        self.setFixedSize(WIN_W, WIN_H)
        self.setWindowTitle(OVERLAY_WINDOW_TITLE)  # matched by src.single_instance to focus a running instance
        self.setWindowIcon(theme.get_app_icon())
        self.setMouseTracking(True)
        self.setFocusPolicy(Qt.FocusPolicy.NoFocus)

        self.current_mode = initial_mode.upper()
        self.hotkey_label = hotkey_label
        self.click_action = click_action
        self.shape = shape if shape in (SHAPE_PILL, SHAPE_BOX) else SHAPE_PILL
        self.state = STATE_LOADING
        self._status_label = ""

        self._smoothed_level = 0.0
        self._levels = deque([0.0] * WAVE_BARS, maxlen=WAVE_BARS)
        self._pulse_phase = 0.0
        self._tick_count = 0
        self._hover = False
        self._cancel_rect = QRectF()   # all hit rects are in WINDOW coordinates
        self._finish_rect = QRectF()
        self._mic_rect = QRectF()
        self._wand_rect = QRectF()
        self._chevron_rect = QRectF()
        self._hover_cancel = self._hover_finish = False
        self._hover_mic = self._hover_wand = False
        self._menu_open = False
        self._press_pos: Optional[QPointF] = None
        self._press_global: Optional[QPoint] = None
        self._press_anchor: Optional[QPointF] = None
        self._dragging = False
        self._mask_rect = QRect()
        self._painted_rect = QRectF()  # the capsule as last drawn

        self._anchor: Optional[QPointF] = None  # capsule centre on screen; None = default spot
        if position is not None and len(position) == 2:
            self.set_position(position[0], position[1])

        self._width_current = self._width_target = float(IDLE_W)
        self._height_current = self._height_target = float(IDLE_H)

        self._anim_timer = QTimer(self)
        self._anim_timer.setInterval(16)  # ~60fps, only while something moves
        self._anim_timer.timeout.connect(self._tick)

        self._collapse_timer = QTimer(self)
        self._collapse_timer.setSingleShot(True)
        self._collapse_timer.timeout.connect(self._on_collapse_timeout)

        self._apply_size_targets()
        self._width_current, self._height_current = self._width_target, self._height_target
        self._update_tooltip()
        self._reposition()
        self._update_mask()
        self.show()
        self._anim_timer.start()

    # --- Geometry ------------------------------------------------------------

    def capsule_rect(self) -> QRectF:
        """Where the capsule is drawn right now, in window coordinates."""
        w, h = self._width_current, self._height_current
        return QRectF((WIN_W - w) / 2.0, (WIN_H - h) / 2.0, w, h)

    def _target_rect(self) -> QRectF:
        w, h = self._width_target, self._height_target
        return QRectF((WIN_W - w) / 2.0, (WIN_H - h) / 2.0, w, h)

    def _default_anchor(self) -> QPointF:
        screen = QGuiApplication.primaryScreen().availableGeometry()
        return QPointF(screen.x() + screen.width() / 2.0, screen.y() + screen.height() - BOTTOM_OFFSET + PILL_H / 2.0)

    def _screen_geometry_at(self, point: QPointF):
        screen = QGuiApplication.screenAt(point.toPoint()) or QGuiApplication.primaryScreen()
        return screen.availableGeometry()

    def anchor(self) -> QPointF:
        return self._anchor if self._anchor is not None else self._default_anchor()

    def _reposition(self) -> None:
        """Put the window so the capsule's centre sits on its anchor, keeping the widest capsule on screen."""
        anchor = self.anchor()
        geo = self._screen_geometry_at(anchor)
        half_w, half_h = ACTIVE_W / 2.0, PILL_H / 2.0
        cx = min(max(anchor.x(), geo.left() + half_w), geo.right() - half_w)
        cy = min(max(anchor.y(), geo.top() + half_h), geo.bottom() - half_h)
        if self._anchor is not None:
            self._anchor = QPointF(cx, cy)
        self.move(int(round(cx - WIN_W / 2.0)), int(round(cy - WIN_H / 2.0)))

    def _update_mask(self) -> None:
        """Only the capsule (current and target size, plus a margin) takes mouse input; the clear rest of the fixed
        window lets clicks through to the app underneath."""
        # Also the frame still on screen: shrinking the mask before the smaller frame is painted cut the old, wider
        # capsule with a hard square edge (visible for as long as the GUI thread was busy). paintEvent re-tightens it.
        rect = self.capsule_rect().united(self._target_rect()).united(self._painted_rect)
        rect = rect.adjusted(-HIT_MARGIN, -HIT_MARGIN, HIT_MARGIN + SHADOW.x(), HIT_MARGIN + SHADOW.y())
        if self._menu_open:
            rect = rect.united(QRectF(0, 0, WIN_W, WIN_H))
        mask = rect.toAlignedRect().intersected(QRect(0, 0, WIN_W, WIN_H))
        if mask != self._mask_rect:
            self._mask_rect = mask
            self.setMask(QRegion(mask))

    def set_position(self, cx: int, cy: int) -> None:
        """Restore a remembered spot - ignored if it is no longer on any screen (a monitor was unplugged)."""
        point = QPointF(float(cx), float(cy))
        self._anchor = None if QGuiApplication.screenAt(point.toPoint()) is None else point
        if hasattr(self, "_width_current"):
            self._reposition()

    def reset_position(self) -> None:
        self._anchor = None
        self._reposition()

    def has_custom_position(self) -> bool:
        return self._anchor is not None

    def apply_position_preset(self, preset: str) -> None:
        """Snap to a named corner/edge of the screen the pill is on, and remember it. 'bottom_center' is the
        default spot, so it clears the saved position instead."""
        if preset not in POSITION_PRESETS:
            return
        if preset == "bottom_center":
            self.reset_position()
            self.position_reset_requested.emit()
            return
        _, horizontal, vertical = POSITION_PRESETS[preset]
        geo = self._screen_geometry_at(self.anchor())
        half_w, half_h = ACTIVE_W / 2.0, PILL_H / 2.0
        x = {"left": geo.left() + PRESET_MARGIN + half_w, "right": geo.right() - PRESET_MARGIN - half_w,
             "center": geo.center().x()}[horizontal]
        y = geo.top() + PRESET_MARGIN + half_h if vertical == "top" else geo.bottom() - BOTTOM_OFFSET + PILL_H / 2.0
        self._anchor = QPointF(float(x), float(y))
        self._reposition()
        self.position_changed.emit(int(self._anchor.x()), int(self._anchor.y()))

    def set_shape(self, shape: str) -> None:
        self.shape = shape if shape in (SHAPE_PILL, SHAPE_BOX) else SHAPE_PILL
        self.update()

    def _corner_radius(self, h: float) -> float:
        half = h / 2.0
        return half if self.shape == SHAPE_PILL else min(BOX_RADIUS, half)

    def _apply_size_targets(self) -> None:
        state = self.state
        if state in (STATE_IDLE, STATE_LOADING):
            expanded = state == STATE_IDLE and (self._hover or self._menu_open)
            wand_open = expanded and (self._hover_wand or self._menu_open)
            self._width_target, self._height_target = (
                (HOVER_W + (WAND_EXTRA if wand_open else 0), HOVER_H) if expanded else (IDLE_W, IDLE_H))
        elif state in (STATE_RECORDING, STATE_MIC_STARTING):
            self._width_target, self._height_target = ACTIVE_W, PILL_H
        elif state in (STATE_PROCESSING, STATE_SELECTION_PROCESSING):
            label = self._processing_label()
            extra = QFontMetrics(_font(8.5, QFont.Weight.DemiBold)).horizontalAdvance(label) + 14 if label else 0
            self._width_target, self._height_target = min(BUSY_W + extra, TOAST_MAX_W), PILL_H
        elif state == STATE_TYPING:
            self._width_target, self._height_target = BUSY_W, PILL_H
        elif state in (STATE_SUCCESS, STATE_SELECTION_SUCCESS):
            self._width_target, self._height_target = SUCCESS_W, PILL_H
        else:
            text_w = QFontMetrics(_font(8.5, QFont.Weight.DemiBold)).horizontalAdvance(self._toast_text())
            self._width_target = float(min(max(text_w + 40, TOAST_MIN_W), TOAST_MAX_W))
            self._height_target = PILL_H
        self._update_mask()
        self._wake()

    def _wake(self) -> None:
        if not self._anim_timer.isActive():
            self._anim_timer.start()

    def _animating_state(self) -> bool:
        return self.state in (STATE_LOADING, STATE_RECORDING, STATE_MIC_STARTING) + _BUSY

    def _tick(self) -> None:
        moved = False
        for cur, tgt in (("_width_current", "_width_target"), ("_height_current", "_height_target")):
            c, t = getattr(self, cur), getattr(self, tgt)
            if abs(c - t) > 0.4:
                setattr(self, cur, c + (t - c) * 0.3)
                moved = True
            elif c != t:
                setattr(self, cur, t)
                moved = True
        if moved:
            self._update_mask()

        self._tick_count += 1
        self._pulse_phase += 0.12
        if self.state == STATE_RECORDING:
            # ~20 samples/s of the real mic level scroll the waveform left. Fast attack, slow release.
            if self._tick_count % 3 == 0:
                self._levels.append(self._smoothed_level)
            self._smoothed_level *= 0.9
        if moved or self._animating_state():
            self.update()
        else:
            self._anim_timer.stop()  # nothing moves: no repaints at all while idle
            self.update()

    # --- Public API (Qt slots; call via signals from workers) ------------------

    def set_state(self, state: str) -> None:
        """`state` is a bare state name, or "processing:<Label>" (a Transforms run's name) / "recording:<Label>"."""
        self._set_state(state)

    def _set_state(self, state: str) -> None:
        self._collapse_timer.stop()
        if ":" in state:
            state, self._status_label = state.split(":", 1)
        else:
            self._status_label = ""
        previous = self.state
        self.state = state
        if state == STATE_RECORDING and previous != STATE_RECORDING:
            self._smoothed_level = 0.0
            self._levels = deque([0.0] * WAVE_BARS, maxlen=WAVE_BARS)
        if state not in (STATE_RECORDING, STATE_MIC_STARTING):
            self._cancel_rect = self._finish_rect = QRectF()
            self._hover_cancel = self._hover_finish = False
        if state != STATE_IDLE:
            self._mic_rect = self._wand_rect = self._chevron_rect = QRectF()
        else:
            # Back to idle under a still mouse: the pill should open again, so trust where the cursor actually is.
            self._hover = self.isVisible() and self._mask_rect.contains(self.mapFromGlobal(self.cursor().pos()))

        seconds = _TOAST_SECONDS.get(state)
        if state in (STATE_SUCCESS, STATE_SELECTION_SUCCESS):
            seconds = 0.8
        if seconds:
            self._collapse_timer.start(int(seconds * 1000))

        self._apply_size_targets()
        self._update_tooltip()
        self.update()

    def set_mode(self, mode: str) -> None:
        self.current_mode = mode.upper()
        self._set_state(STATE_MODE_CHANGED)

    def set_level(self, rms: float) -> None:
        """Live mic level (RMS per audio block) while recording."""
        if self.state != STATE_RECORDING:
            return
        level = min((rms * 40.0) ** 0.7, 1.0)
        if level > self._smoothed_level:
            self._smoothed_level = 0.5 * self._smoothed_level + 0.5 * level
        else:
            self._smoothed_level = 0.85 * self._smoothed_level + 0.15 * level

    def set_hotkey_label(self, label: str) -> None:
        self.hotkey_label = label
        self._update_tooltip()
        self.update()

    def set_click_action(self, action: str) -> None:
        self.click_action = action if action in (CLICK_DICTATE, CLICK_DASHBOARD, CLICK_NONE) else CLICK_DICTATE
        self._update_tooltip()

    def _update_tooltip(self) -> None:
        if self.state == STATE_LOADING:
            tip = f"{APP_NAME} is starting..."
        elif self.state == STATE_IDLE:
            action = {CLICK_DICTATE: "Click to dictate", CLICK_DASHBOARD: "Click to open the dashboard",
                      CLICK_NONE: "Drag to move"}[self.click_action]
            tip = f"{action}, or press {self.hotkey_label}"
        elif self.state in (STATE_RECORDING, STATE_MIC_STARTING):
            tip = f"Mode: {self._status_label or self.current_mode}"
        else:
            tip = ""
        self.setToolTip(tip)

    # --- Painting --------------------------------------------------------------

    def _processing_label(self) -> str:
        if self.state == STATE_SELECTION_PROCESSING:
            return self._status_label or "Rewriting selection"
        return self._status_label

    def _toast_text(self) -> str:
        if self.state == STATE_MODE_CHANGED:
            return f"Mode: {self.current_mode.title()}"
        return _TOASTS.get(self.state, "")

    def _colors_for_state(self):
        """(background, border) of the capsule."""
        s = self.state
        if s == STATE_RECORDING:
            return theme.PILL_BG_RECORDING, theme.PILL_BORDER_ACTIVE
        if s in (STATE_SUCCESS, STATE_SELECTION_SUCCESS):
            return theme.PILL_BG, theme.ACCENT_SUCCESS
        if s in (STATE_MIC_ERROR, STATE_ERROR, STATE_FALLBACK_WARNING, STATE_CPU_MODE, STATE_ENGINE_FALLBACK):
            return theme.PILL_BG_WARNING, theme.ACCENT_ERROR
        if s in (STATE_IDLE, STATE_LOADING) and self._hover:
            return theme.PILL_BG, theme.PILL_BORDER_HOVER
        return theme.PILL_BG, theme.PILL_BORDER

    def paintEvent(self, event) -> None:
        painter = QPainter(self)
        painter.setRenderHint(QPainter.RenderHint.Antialiasing, True)
        painter.setRenderHint(QPainter.RenderHint.TextAntialiasing, True)
        painter.setCompositionMode(QPainter.CompositionMode.CompositionMode_Source)
        painter.fillRect(self.rect(), Qt.GlobalColor.transparent)  # nothing from the previous frame survives
        painter.setCompositionMode(QPainter.CompositionMode.CompositionMode_SourceOver)

        cap = self.capsule_rect()
        if cap != self._painted_rect:
            self._painted_rect = cap
            QTimer.singleShot(0, self._update_mask)  # the smaller frame is on screen now: the mask may shrink
        bg, border = self._colors_for_state()
        radius = self._corner_radius(cap.height())
        shadow = QPainterPath()
        shadow.addRoundedRect(cap.translated(SHADOW), radius, radius)
        shade = QColor(theme.PILL_SHADOW)
        shade.setAlphaF(0.85)
        painter.fillPath(shadow, shade)
        path = QPainterPath()
        path.addRoundedRect(cap.adjusted(0.5, 0.5, -0.5, -0.5), radius, radius)
        fill = QColor(bg)
        fill.setAlphaF(theme.PILL_BG_ALPHA)
        painter.fillPath(path, fill)
        painter.setPen(QPen(QColor(border), 1.2))
        painter.drawPath(path)

        painter.save()
        painter.translate(cap.topLeft())
        painter.setClipPath(path.translated(-cap.topLeft()))
        self._paint_content(painter, cap.width(), cap.height())
        painter.restore()
        painter.end()

    def _paint_content(self, painter: QPainter, w: float, h: float) -> None:
        s = self.state
        if s in (STATE_IDLE, STATE_LOADING):
            self._paint_idle(painter, w, h)
        elif s in (STATE_RECORDING, STATE_MIC_STARTING):
            self._paint_recording(painter, w, h)
        elif s in (STATE_PROCESSING, STATE_SELECTION_PROCESSING):
            label = self._processing_label()
            if label:
                self._paint_dots(painter, QRectF(14, 0, 32, h), theme.ACCENT_PROCESSING)
                painter.setPen(QColor(theme.PILL_TEXT_PRIMARY))
                painter.setFont(_font(8.5, QFont.Weight.DemiBold))
                painter.drawText(QRectF(54, 0, w - 54 - 14, h), Qt.AlignmentFlag.AlignVCenter | Qt.AlignmentFlag.AlignLeft, label)
            else:
                self._paint_dots(painter, QRectF(0, 0, w, h), theme.ACCENT_PROCESSING)
        elif s == STATE_TYPING:
            self._paint_dots(painter, QRectF(0, 0, w, h), theme.ACCENT_PROCESSING)
        elif s in (STATE_SUCCESS, STATE_SELECTION_SUCCESS):
            d = h - 12.0
            self._paint_circle_button(painter, QRectF((w - d) / 2.0, (h - d) / 2.0, d, d), theme.ACCENT_SUCCESS,
                                      "check", theme.PILL_ON_ACCENT)
        else:
            color = theme.PILL_TEXT_PRIMARY if s in (STATE_MODE_CHANGED, STATE_NO_SELECTION, STATE_NO_CHANGE) else theme.ACCENT_ERROR
            painter.setPen(QColor(color))
            font = _font(8.5, QFont.Weight.DemiBold)
            painter.setFont(font)
            rect = QRectF(16, 0, w - 32, h)
            elided = QFontMetrics(font).elidedText(self._toast_text(), Qt.TextElideMode.ElideRight, int(rect.width()))
            painter.drawText(rect, Qt.AlignmentFlag.AlignCenter, elided)

    def _hover_buttons_visible(self) -> bool:
        return self.state == STATE_IDLE and (self._hover or self._menu_open) and self._width_current >= HOVER_W - 8

    def _paint_hover_buttons(self, painter: QPainter, w: float, h: float) -> None:
        """[mic] [wand v]: start dictating, and transform the selected text."""
        d = h - 2.0 * EDGE_PAD
        cy = h / 2.0
        mic = QRectF(EDGE_PAD, cy - d / 2.0, MIC_W, d)
        gap = 6.0
        wand = QRectF(mic.right() + gap, cy - d / 2.0, w - EDGE_PAD * 2 - MIC_W - gap, d)
        origin = self.capsule_rect().topLeft()
        self._mic_rect, self._wand_rect = mic.translated(origin), wand.translated(origin)

        painter.setPen(Qt.PenStyle.NoPen)
        painter.setBrush(QColor(theme.PILL_ACCENT_HOVER if self._hover_mic else theme.PILL_ACCENT))
        painter.drawRoundedRect(mic, d / 2.0, d / 2.0)
        glyph = QRectF(0, 0, d, d)
        glyph.moveCenter(mic.center())
        self._paint_mic_glyph(painter, glyph, theme.PILL_ON_ACCENT)

        wand_hot = self._hover_wand or self._menu_open
        painter.setPen(Qt.PenStyle.NoPen)
        painter.setBrush(QColor(theme.PILL_BUTTON_HOVER if wand_hot else theme.PILL_BUTTON))
        painter.drawRoundedRect(wand, d / 2.0, d / 2.0)
        color = theme.PILL_HIGHLIGHT if wand_hot else theme.PILL_TEXT_PRIMARY
        show_chevron = wand_hot and wand.width() > d + 10.0
        icon_left = wand.left() + 3.0 if show_chevron else wand.center().x() - d / 2.0
        self._paint_wand_glyph(painter, QRectF(icon_left, wand.top(), d, d), color)
        if show_chevron:
            self._paint_chevron(painter, QPointF(wand.right() - 12.0, cy), color)
            self._chevron_rect = QRectF(wand.right() - 30.0, wand.top(), 30.0, d).translated(origin)
        else:
            self._chevron_rect = QRectF()

    @staticmethod
    def _paint_mic_glyph(painter: QPainter, rect: QRectF, color: str) -> None:
        cx, cy, u = rect.center().x(), rect.center().y(), rect.width()
        pen = QPen(QColor(color), max(1.4, u * 0.08))
        pen.setCapStyle(Qt.PenCapStyle.RoundCap)
        painter.setPen(pen)
        painter.setBrush(QColor(color))
        painter.drawRoundedRect(QRectF(cx - u * 0.11, cy - u * 0.30, u * 0.22, u * 0.36), u * 0.11, u * 0.11)
        painter.setBrush(Qt.BrushStyle.NoBrush)
        painter.drawArc(QRectF(cx - u * 0.21, cy - u * 0.20, u * 0.42, u * 0.40), 200 * 16, 140 * 16)
        painter.drawLine(QPointF(cx, cy + u * 0.20), QPointF(cx, cy + u * 0.30))
        painter.drawLine(QPointF(cx - u * 0.10, cy + u * 0.30), QPointF(cx + u * 0.10, cy + u * 0.30))

    @staticmethod
    def _paint_wand_glyph(painter: QPainter, rect: QRectF, color: str) -> None:
        cx, cy, u = rect.center().x(), rect.center().y(), rect.width()
        pen = QPen(QColor(color), max(1.4, u * 0.08))
        pen.setCapStyle(Qt.PenCapStyle.RoundCap)
        painter.setPen(pen)
        painter.setBrush(Qt.BrushStyle.NoBrush)
        painter.drawLine(QPointF(cx - u * 0.28, cy + u * 0.28), QPointF(cx + u * 0.06, cy - u * 0.06))
        for sx, sy, r in ((cx + u * 0.20, cy - u * 0.22, u * 0.15), (cx + u * 0.28, cy + u * 0.10, u * 0.08)):
            painter.drawLine(QPointF(sx - r, sy), QPointF(sx + r, sy))
            painter.drawLine(QPointF(sx, sy - r), QPointF(sx, sy + r))

    @staticmethod
    def _paint_chevron(painter: QPainter, c: QPointF, color: str) -> None:
        pen = QPen(QColor(color), 1.6)
        pen.setCapStyle(Qt.PenCapStyle.RoundCap)
        pen.setJoinStyle(Qt.PenJoinStyle.RoundJoin)
        painter.setPen(pen)
        painter.setBrush(Qt.BrushStyle.NoBrush)
        chevron = QPainterPath(QPointF(c.x() - 3.2, c.y() + 1.6))
        chevron.lineTo(c.x(), c.y() - 1.6)
        chevron.lineTo(c.x() + 3.2, c.y() + 1.6)
        painter.drawPath(chevron)

    def _paint_idle(self, painter: QPainter, w: float, h: float) -> None:
        if self._hover_buttons_visible():
            self._paint_hover_buttons(painter, w, h)
            return
        self._mic_rect = self._wand_rect = self._chevron_rect = QRectF()
        loading = self.state == STATE_LOADING
        n, bar_w, gap = 5, 2.0, 3.0
        x0 = (w - (n * bar_w + (n - 1) * gap)) / 2.0
        cy = h / 2.0
        painter.setPen(Qt.PenStyle.NoPen)
        for i in range(n):
            if loading:
                phase = (self._pulse_phase * 0.6 - i * 0.5) % (2 * math.pi)
                glow = max(0.0, 1.0 - abs(phase - 1.5) / 1.5)
                color = QColor(theme.PILL_ACCENT)
                color.setAlphaF(0.3 + 0.7 * glow)
                bar_h = min(h - 3.0, 2.5 + 3.0 * glow)
            else:
                color = QColor(theme.PILL_TEXT)
                color.setAlphaF(0.7)
                bar_h = min(h - 4.0, 2.5 + (1.5 if i == n // 2 else 0.0))
            painter.setBrush(color)
            painter.drawRoundedRect(QRectF(x0 + i * (bar_w + gap), cy - bar_h / 2.0, bar_w, bar_h), 1.0, 1.0)

    def _paint_recording(self, painter: QPainter, w: float, h: float) -> None:
        live = self.state == STATE_RECORDING
        d = h - 2.0 * EDGE_PAD
        cy = h / 2.0
        cancel = QRectF(EDGE_PAD, cy - d / 2.0, d, d)
        finish = QRectF(w - EDGE_PAD - d, cy - d / 2.0, d, d)
        origin = self.capsule_rect().topLeft()
        self._cancel_rect, self._finish_rect = cancel.translated(origin), finish.translated(origin)

        self._paint_circle_button(painter, cancel, theme.PILL_BUTTON_HOVER if self._hover_cancel else theme.PILL_BUTTON,
                                  "x", theme.PILL_TEXT_PRIMARY)
        if live:
            bg = theme.PILL_ACCENT_HOVER if self._hover_finish else theme.PILL_ACCENT
            self._paint_circle_button(painter, finish, bg, "check", theme.PILL_ON_ACCENT)
        else:
            self._paint_circle_button(painter, finish, theme.PILL_BUTTON, "check", theme.PILL_TEXT)

        wave = QRectF(cancel.right() + 10, 0, finish.left() - cancel.right() - 20, h)
        if live:
            self._paint_wave(painter, wave)
        else:
            self._paint_waiting_dots(painter, wave)

    def _paint_wave(self, painter: QPainter, rect: QRectF) -> None:
        n = len(self._levels)
        step = rect.width() / n
        bar_w = max(1.6, step * 0.55)
        max_h = rect.height() - 10.0
        cy = rect.height() / 2.0
        painter.setPen(Qt.PenStyle.NoPen)
        for i, level in enumerate(self._levels):
            bar_h = 3.0 + (max_h - 3.0) * level
            color = QColor(theme.PILL_HIGHLIGHT if level > 0.08 else theme.PILL_TEXT)
            color.setAlphaF(1.0 if level > 0.08 else 0.45)
            painter.setBrush(color)
            bx = rect.left() + i * step + (step - bar_w) / 2.0
            painter.drawRoundedRect(QRectF(bx, cy - bar_h / 2.0, bar_w, bar_h), bar_w / 2.0, bar_w / 2.0)

    def _paint_waiting_dots(self, painter: QPainter, rect: QRectF) -> None:
        """Mic opening: a row of faint dots pulsing in turn - 'wait', not 'speak'."""
        n = 9
        step = rect.width() / n
        painter.setPen(Qt.PenStyle.NoPen)
        for i in range(n):
            pulse = 0.5 + 0.5 * math.sin(self._pulse_phase * 1.5 - i * 0.6)
            color = QColor(theme.PILL_TEXT)
            color.setAlphaF(0.25 + 0.5 * pulse)
            painter.setBrush(color)
            painter.drawEllipse(QPointF(rect.left() + step * (i + 0.5), rect.height() / 2.0), 1.6, 1.6)

    def _paint_dots(self, painter: QPainter, rect: QRectF, color: str) -> None:
        """Three dots that swell in turn (processing / pasting)."""
        painter.setPen(Qt.PenStyle.NoPen)
        cx, cy = rect.center().x(), rect.height() / 2.0
        for i in range(3):
            swell = 0.5 + 0.5 * math.sin(self._pulse_phase * 1.4 - i * 0.9)
            c = QColor(color)
            c.setAlphaF(0.35 + 0.65 * swell)
            painter.setBrush(c)
            painter.drawEllipse(QPointF(cx + (i - 1) * 9.0, cy), 2.0 + 1.2 * swell, 2.0 + 1.2 * swell)

    def _paint_circle_button(self, painter: QPainter, rect: QRectF, bg: str, glyph: str, fg: str) -> None:
        painter.setPen(Qt.PenStyle.NoPen)
        painter.setBrush(QColor(bg))
        painter.drawEllipse(rect)
        pen = QPen(QColor(fg), max(1.5, rect.width() * 0.09))
        pen.setCapStyle(Qt.PenCapStyle.RoundCap)
        pen.setJoinStyle(Qt.PenJoinStyle.RoundJoin)
        painter.setPen(pen)
        painter.setBrush(Qt.BrushStyle.NoBrush)
        cx, cy, u = rect.center().x(), rect.center().y(), rect.width()
        if glyph == "x":
            r = u * 0.18
            painter.drawLine(QPointF(cx - r, cy - r), QPointF(cx + r, cy + r))
            painter.drawLine(QPointF(cx - r, cy + r), QPointF(cx + r, cy - r))
        else:
            check = QPainterPath(QPointF(cx - u * 0.2, cy + u * 0.01))
            check.lineTo(cx - u * 0.05, cy + u * 0.16)
            check.lineTo(cx + u * 0.22, cy - u * 0.14)
            painter.drawPath(check)

    # --- Mouse interaction -----------------------------------------------------
    # Press + move past DRAG_THRESHOLD_PX drags the pill; anything less is a click, judged where the button went
    # down: the x / check while recording, the mic / wand / arrow when open, otherwise Settings' "click action".

    def _over_pill(self, pos: QPointF) -> bool:
        return self.capsule_rect().adjusted(-HIT_MARGIN, -HIT_MARGIN, HIT_MARGIN, HIT_MARGIN).contains(pos)

    def _set_hover(self, hover: bool) -> None:
        if hover != self._hover:
            self._hover = hover
            if not hover:
                self._hover_cancel = self._hover_finish = self._hover_mic = self._hover_wand = False
                self.setCursor(Qt.CursorShape.ArrowCursor)
            self._apply_size_targets()
            self.update()

    def mouseMoveEvent(self, event) -> None:
        if event.buttons() & Qt.MouseButton.LeftButton and self._press_global is not None:
            delta = event.globalPosition().toPoint() - self._press_global
            if self._dragging or abs(delta.x()) + abs(delta.y()) > DRAG_THRESHOLD_PX:
                self._dragging = True
                self.setCursor(Qt.CursorShape.SizeAllCursor)
                self._anchor = QPointF(self._press_anchor.x() + delta.x(), self._press_anchor.y() + delta.y())
                self._reposition()
            return
        pos = event.position()
        self._set_hover(self._over_pill(pos))
        hover = (self._cancel_rect.contains(pos), self.state == STATE_RECORDING and self._finish_rect.contains(pos),
                 self._mic_rect.contains(pos), self._wand_rect.contains(pos))
        if hover != (self._hover_cancel, self._hover_finish, self._hover_mic, self._hover_wand):
            self._hover_cancel, self._hover_finish, self._hover_mic, self._hover_wand = hover
            self._apply_size_targets()  # the wand opens (and closes) as the mouse moves on/off it
            self.update()
        if self._hover_mic or self._hover_wand:
            self.setToolTip(f"Start dictating ({self.hotkey_label})" if self._hover_mic
                            else "Choose a transform" if self._chevron_rect.contains(pos)
                            else "Rewrite the selected text")
        elif self.state == STATE_IDLE:
            self._update_tooltip()
        clickable = any(hover) or (self.state == STATE_IDLE and self.click_action != CLICK_NONE and self._hover)
        self.setCursor(Qt.CursorShape.PointingHandCursor if clickable else Qt.CursorShape.ArrowCursor)

    def enterEvent(self, event) -> None:
        self._set_hover(self._over_pill(self.mapFromGlobal(self.cursor().pos()).toPointF()))

    def leaveEvent(self, event) -> None:
        if not self._menu_open:
            self._set_hover(False)

    def mousePressEvent(self, event) -> None:
        if event.button() != Qt.MouseButton.LeftButton:
            return
        if not self._over_pill(event.position()):
            event.ignore()
            return
        self._press_pos = event.position()
        self._press_global = event.globalPosition().toPoint()
        self._press_anchor = self.anchor()
        self._dragging = False

    def mouseReleaseEvent(self, event) -> None:
        if event.button() != Qt.MouseButton.LeftButton or self._press_global is None:
            return
        was_dragging, press_pos = self._dragging, self._press_pos
        self._press_global = self._press_anchor = self._press_pos = None
        self._dragging = False
        if was_dragging:
            self.setCursor(Qt.CursorShape.ArrowCursor)
            self.position_changed.emit(int(self._anchor.x()), int(self._anchor.y()))
            return
        self._on_clicked(press_pos)

    def _on_collapse_timeout(self) -> None:
        if self.state in _BUSY:
            logger.warning(f"Pill was still '{self.state}' after {BUSY_TIMEOUT_SECONDS:.0f}s - resetting it to idle.")
        self._set_state(STATE_IDLE)

    def _on_clicked(self, pos: QPointF) -> None:
        if self.state in (STATE_RECORDING, STATE_MIC_STARTING):
            if self._cancel_rect.adjusted(-4, -6, 4, 6).contains(pos):
                self._set_state(STATE_IDLE)  # instant feedback; the engine confirms it right after
                self.cancel_dictation_requested.emit()
            elif self._finish_rect.adjusted(-4, -6, 4, 6).contains(pos):
                if self.state == STATE_RECORDING:
                    self._set_state(STATE_PROCESSING)  # instant feedback; the worker drives the real states
                self.finish_dictation_requested.emit()  # still opening: the engine stops it cleanly
            return
        if self.state in (STATE_MODE_CHANGED, STATE_NO_SELECTION, STATE_NO_CHANGE, STATE_SUCCESS,
                          STATE_SELECTION_SUCCESS, STATE_FALLBACK_WARNING, STATE_MIC_ERROR, STATE_CPU_MODE,
                          STATE_ENGINE_FALLBACK):
            self._set_state(STATE_IDLE)  # a click dismisses a toast, so the pill is never "stuck" on one
            return
        if self.state != STATE_IDLE:
            return
        if self._chevron_rect.contains(pos):
            self.transform_menu_requested.emit()   # the arrow: pick which transform the wand uses
            return
        if self._wand_rect.contains(pos):
            self.transform_apply_requested.emit()  # the wand: transform the selected text now
            return
        if self._mic_rect.contains(pos):
            self.toggle_dictation_requested.emit()  # the mic always dictates, whatever "click the pill" is set to
            return
        if self.click_action == CLICK_DICTATE:
            self.toggle_dictation_requested.emit()
        elif self.click_action == CLICK_DASHBOARD:
            self.dashboard_requested.emit()

    def contextMenuEvent(self, event) -> None:
        if not self._over_pill(QPointF(event.pos())):
            return
        menu = QMenu(self)
        menu.addAction("Open Dashboard", self.dashboard_requested.emit)
        menu.addAction("Cycle Mode", self.cycle_mode_requested.emit)
        move_menu = menu.addMenu("Move Pill To")
        for key, (label, _h, _v) in POSITION_PRESETS.items():
            move_menu.addAction(label.replace(" (default)", ""), lambda k=key: self.apply_position_preset(k))
        if self.has_custom_position():
            menu.addAction("Reset Pill Position", self.position_reset_requested.emit)
        menu.addSeparator()
        snooze = menu.addMenu("Snooze Pill")
        for label, minutes in (("15 minutes", 15), ("1 hour", 60), ("4 hours", 240)):
            snooze.addAction(label, lambda m=minutes: self.snooze_requested.emit(m))
        menu.addAction("Hide Pill", self.hide_pill_requested.emit)
        menu.addAction(f"Quit {APP_NAME} Completely", self.quit_requested.emit)
        menu.exec(event.globalPos())

    # --- Transform menu --------------------------------------------------------

    def popup_transform_menu(self, items, active_id, on_select, on_configure) -> None:
        """Open the wand's menu above the pill (below it if there's no room), keeping the pill open meanwhile."""
        from src.ui.pill_menu import MENU_W, build_transform_menu

        menu = build_transform_menu(self, items, active_id, on_select, on_configure)
        self._menu_open = True
        self._apply_size_targets()
        menu.aboutToHide.connect(self._on_menu_closed)
        menu.ensurePolished()
        size = menu.sizeHint()
        anchor = self.anchor()
        geo = self._screen_geometry_at(anchor)
        top = anchor.y() - self._height_target / 2.0
        x = int(anchor.x() - max(size.width(), MENU_W) / 2.0)
        x = max(geo.left() + 6, min(x, geo.right() - size.width() - 6))
        y = int(top - size.height() - 10)
        if y < geo.top() + 6:
            y = int(anchor.y() + self._height_target / 2.0 + 10)
        menu.popup(QPoint(x, y))

    def _on_menu_closed(self) -> None:
        self._menu_open = False
        self._hover_wand = False
        self._hover = self._mask_rect.contains(self.mapFromGlobal(self.cursor().pos()))
        self._apply_size_targets()
        self.update()

    # --- Visibility toggle (tray) --------------------------------------------

    def set_pill_visible(self, visible: bool) -> None:
        if visible:
            self.show()
            self._wake()
        else:
            self.hide()

    def set_always_on_top(self, enabled: bool) -> None:
        """Qt only picks up a changed WindowStaysOnTopHint flag on the next show()."""
        was_visible = self.isVisible()
        self.setWindowFlag(Qt.WindowType.WindowStaysOnTopHint, enabled)
        if was_visible:
            self.show()
