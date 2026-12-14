"""The Phone tab: switch the phone link on, scan the QR code with the Wisperno app, manage paired phones."""

import time

from PySide6.QtCore import Qt, QTimer
from PySide6.QtGui import QColor, QImage, QPainter, QPixmap
from PySide6.QtWidgets import (
    QApplication, QCheckBox, QFrame, QHBoxLayout, QLabel, QPushButton, QScrollArea, QVBoxLayout, QWidget,
)

from src.ui import theme

SHOW_PHONE_SETTING = "show_phone_dictations"
CODE_LIFETIME_SEC = 10 * 60


def qr_pixmap(text: str, size: int) -> QPixmap:
    import qrcode

    qr = qrcode.QRCode(border=3)
    qr.add_data(text)
    rows = qr.get_matrix()
    img = QImage(len(rows), len(rows), QImage.Format.Format_RGB32)
    img.fill(QColor("white"))
    for y, row in enumerate(rows):
        for x, dark in enumerate(row):
            if dark:
                img.setPixelColor(x, y, QColor("black"))
    return QPixmap.fromImage(img).scaled(size, size, Qt.AspectRatioMode.KeepAspectRatio, Qt.TransformationMode.FastTransformation)


def _card():
    frame = QFrame()
    frame.setObjectName("card")
    layout = QVBoxLayout(frame)
    layout.setContentsMargins(20, 18, 20, 18)
    layout.setSpacing(10)
    return frame, layout


def _text(text: str, muted: bool = False) -> QLabel:
    label = QLabel(text)
    label.setWordWrap(True)
    label.setStyleSheet(f"background: transparent; color: {theme.TEXT_SECONDARY if muted else theme.TEXT_PRIMARY};")
    return label


class PhoneTab(QWidget):
    def __init__(self, engine):
        super().__init__()
        self.engine = engine
        self.phone = engine.phone
        self._code = ""
        self._code_device = ""
        self._code_made = 0.0

        outer = QVBoxLayout(self)
        outer.setContentsMargins(0, 0, 0, 0)
        scroll = QScrollArea()
        scroll.setWidgetResizable(True)
        scroll.setFrameShape(QFrame.Shape.NoFrame)
        outer.addWidget(scroll)
        page = QWidget()
        scroll.setWidget(page)
        layout = QVBoxLayout(page)
        layout.setContentsMargins(28, 22, 28, 22)
        layout.setSpacing(14)
        title = QLabel("Phone")
        title.setObjectName("sectionTitle")
        layout.addWidget(title)
        layout.addWidget(_text("Dictate on your Android phone; this PC writes it. Keep Wisperno Pro running.", muted=True))

        card, v = _card()
        self.enable_cb = QCheckBox("Let my phone dictate through this PC")
        self.enable_cb.setChecked(self.phone.enabled)
        self.enable_cb.toggled.connect(self._on_enable)
        v.addWidget(self.enable_cb)
        self.status_label = _text("", muted=True)
        v.addWidget(self.status_label)
        layout.addWidget(card)

        self.pair_card, v = _card()
        row = QHBoxLayout()
        row.setSpacing(20)
        self.qr_label = QLabel()
        self.qr_label.setFixedSize(260, 260)
        self.qr_label.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.qr_label.setStyleSheet(f"background: {theme.PAPER}; border-radius: 12px; color: {theme.INK_BLACK};")
        row.addWidget(self.qr_label)
        side = QVBoxLayout()
        side.setSpacing(10)
        self.pair_hint = _text("")
        side.addWidget(self.pair_hint)
        self.code_btn = QPushButton("Show QR code")
        self.code_btn.clicked.connect(self.show_code)
        side.addWidget(self.code_btn, alignment=Qt.AlignmentFlag.AlignLeft)
        self.copy_btn = QPushButton("Copy code (if the camera won't scan)")
        self.copy_btn.clicked.connect(self._copy_code)
        side.addWidget(self.copy_btn, alignment=Qt.AlignmentFlag.AlignLeft)
        side.addStretch()
        row.addLayout(side, 1)
        v.addLayout(row)
        layout.addWidget(self.pair_card)

        card, v = _card()
        v.addWidget(_text("Paired phones"))
        self.phones_box = QVBoxLayout()
        v.addLayout(self.phones_box)
        layout.addWidget(card)

        card, v = _card()
        self.show_phone_cb = QCheckBox("Show phone dictations in History")
        self.show_phone_cb.setChecked(engine.db.get_setting(SHOW_PHONE_SETTING) == "1")
        self.show_phone_cb.toggled.connect(self._on_show_phone)
        v.addWidget(self.show_phone_cb)
        v.addWidget(_text("Adds a Phone filter to History. Also switch on “Keep a copy on the laptop” in the phone app.", muted=True))
        layout.addWidget(card)
        layout.addStretch()

        self.phone.changed.connect(self.refresh)
        self._tick = QTimer(self, interval=1500)
        self._tick.timeout.connect(self._poll)
        self.refresh()

    # --- showing the tab ---------------------------------------------------------------------------------------

    def showEvent(self, event) -> None:
        super().showEvent(event)
        self.enable_cb.setChecked(self.phone.enabled)
        self.refresh()
        if self.phone.listening and not self.phone.paired_phones() and not self._code:
            self.show_code()  # nothing paired yet: the code is what you came for
        self._tick.start()

    def hideEvent(self, event) -> None:
        super().hideEvent(event)
        self._tick.stop()

    def refresh(self) -> None:
        on = self.phone.listening
        self.status_label.setText(self.phone.status)
        self.pair_card.setVisible(on)
        if not on:
            self._code = ""
        self.code_btn.setText("Show a new code" if self._code else "Show QR code")
        self.copy_btn.setVisible(bool(self._code))
        if not self._code:
            self.qr_label.clear()
            self.qr_label.setText("QR code")
            self.pair_hint.setText("To add a phone, show the code and scan it with the Wisperno app (Pair with laptop).")

        while self.phones_box.count():
            item = self.phones_box.takeAt(0)
            if item.widget():
                item.widget().deleteLater()
        phones = self.phone.paired_phones()
        if not phones:
            self.phones_box.addWidget(_text("None yet.", muted=True))
        for device in phones:
            line = QWidget()
            line.setStyleSheet("background: transparent;")
            h = QHBoxLayout(line)
            h.setContentsMargins(0, 0, 0, 0)
            seen = time.strftime("%b %d, %H:%M", time.localtime(device.last_seen)) if device.last_seen else "never"
            h.addWidget(_text(f"{device.name}  ·  last used {seen}"), 1)
            remove = QPushButton("Remove")
            remove.clicked.connect(lambda _c=False, i=device.device_id: self.phone.forget(i))
            h.addWidget(remove)
            self.phones_box.addWidget(line)

    # --- actions -----------------------------------------------------------------------------------------------

    def _on_enable(self, on: bool) -> None:
        if on == self.phone.enabled and on == self.phone.listening:
            return
        self.phone.set_enabled(on)
        if on and self.isVisible() and self.phone.listening and not self.phone.paired_phones():
            self.show_code()

    def show_code(self) -> None:
        self._code_device, self._code = self.phone.new_pairing_code()
        self._code_made = time.time()
        self.qr_label.setPixmap(qr_pixmap(self._code, 244))
        self.pair_hint.setText(
            "On your phone, open Wisperno, tap <b>Pair with laptop</b> and point the camera here.<br><br>"
            "The code works once and lasts 10 minutes. Don't share a photo of it."
        )
        self.code_btn.setText("Show a new code")
        self.copy_btn.setVisible(True)

    def _copy_code(self) -> None:
        QApplication.clipboard().setText(self._code)
        self.copy_btn.setText("Copied. Send it to your phone, then use “Paste code instead”.")

    def _poll(self) -> None:
        if not self._code:
            self.status_label.setText(self.phone.status)
            return
        paired = next((d for d in self.phone.paired_phones() if d.device_id == self._code_device), None)
        if paired:
            self._code = ""
            self.refresh()
            self.pair_hint.setText(f"Paired with <b>{paired.name}</b>. You're done.")
        elif time.time() - self._code_made > CODE_LIFETIME_SEC:
            self.show_code()  # still on screen: replace the expired code

    def _on_show_phone(self, on: bool) -> None:
        self.engine.db.set_setting(SHOW_PHONE_SETTING, "1" if on else "0")
        history = getattr(self.window(), "history_tab", None)
        if history is not None:
            history.refresh()
