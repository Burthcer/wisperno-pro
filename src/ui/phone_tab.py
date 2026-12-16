"""The Phone tab: switch the phone link on, add phones, and read back what you dictated on them."""

import datetime
import time

from PySide6.QtCore import Qt, QTimer
from PySide6.QtGui import QColor, QImage, QPixmap
from PySide6.QtWidgets import (
    QApplication, QCheckBox, QFrame, QHBoxLayout, QLabel, QLineEdit, QMessageBox, QPushButton, QScrollArea,
    QVBoxLayout, QWidget,
)

from src import phone_source
from src.branding import APP_NAME
from src.ui import theme
from src.ui.action_buttons import IconButton
from src.ui.history_tab import _LIST_QSS, PAGE_SIZE, _badge, _format_duration

CODE_LIFETIME_SEC = 10 * 60
FILTERS = [("", "All"), ("pinned", "Pinned"), ("favorites", "Favourites")]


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
        self._filter = ""
        self._rows: list = []
        self._shown = 0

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

        card, v = _card()
        head = QHBoxLayout()
        head.addWidget(_text("Paired phones"), 1)
        self.code_btn = QPushButton("Add a phone")
        self.code_btn.clicked.connect(self.show_code)
        head.addWidget(self.code_btn)
        v.addLayout(head)
        self.phones_box = QVBoxLayout()
        v.addLayout(self.phones_box)
        self.note = _text("")
        v.addWidget(self.note)

        self.pair_area = QWidget()
        self.pair_area.setStyleSheet("background: transparent;")
        row = QHBoxLayout(self.pair_area)
        row.setContentsMargins(0, 8, 0, 0)
        row.setSpacing(20)
        self.qr_label = QLabel()
        self.qr_label.setFixedSize(260, 260)
        self.qr_label.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.qr_label.setStyleSheet(f"background: {theme.PAPER}; border-radius: 12px;")
        row.addWidget(self.qr_label)
        side = QVBoxLayout()
        side.setSpacing(10)
        side.addWidget(_text("On your phone, open Wisperno, tap <b>Pair with laptop</b> and point the camera here.<br><br>"
                             "The code works once and lasts 10 minutes. Don't share a photo of it."))
        self.copy_btn = QPushButton("Copy code (if the camera won't scan)")
        self.copy_btn.clicked.connect(self._copy_code)
        side.addWidget(self.copy_btn, alignment=Qt.AlignmentFlag.AlignLeft)
        close = QPushButton("Hide code")
        close.clicked.connect(self._hide_code)
        side.addWidget(close, alignment=Qt.AlignmentFlag.AlignLeft)
        side.addStretch()
        row.addLayout(side, 1)
        v.addWidget(self.pair_area)
        layout.addWidget(card)

        heading = QLabel("From your phone")
        heading.setObjectName("sectionTitle")
        layout.addSpacing(6)
        layout.addWidget(heading)
        search_row = QHBoxLayout()
        self.search_box = QLineEdit(placeholderText="Search what you said on your phone...")
        self._search_timer = QTimer(self, singleShot=True, interval=200)
        self._search_timer.timeout.connect(self.refresh_list)
        self.search_box.textChanged.connect(lambda _t: self._search_timer.start())
        search_row.addWidget(self.search_box, 1)
        self._filter_buttons = {}
        for key, label in FILTERS:
            btn = QPushButton(label)
            btn.setObjectName("filterPill")
            btn.setCursor(Qt.CursorShape.PointingHandCursor)
            btn.clicked.connect(lambda _checked=False, k=key: self._set_filter(k))
            self._filter_buttons[key] = btn
            search_row.addWidget(btn)
        layout.addLayout(search_row)

        self.list_container = QWidget()
        self.list_container.setStyleSheet(_LIST_QSS)
        self.list_layout = QVBoxLayout(self.list_container)
        self.list_layout.setContentsMargins(0, 4, 0, 4)
        self.list_layout.setSpacing(12)
        layout.addWidget(self.list_container)
        self.empty_label = _text("", muted=True)
        layout.addWidget(self.empty_label)
        self.more_btn = QPushButton("Show more")
        self.more_btn.clicked.connect(self._show_more)
        layout.addWidget(self.more_btn, alignment=Qt.AlignmentFlag.AlignLeft)
        layout.addStretch()

        self.phone.changed.connect(self.refresh)
        for name in ("history_added", "retranscribed", "retranscribe_failed"):
            signal = getattr(engine, name, None)
            if signal is not None:
                signal.connect(self._on_engine_news)
        self._tick = QTimer(self, interval=1500)
        self._tick.timeout.connect(self._poll)
        self.refresh()
        self._set_filter("")

    # --- showing the tab ---------------------------------------------------------------------------------------

    def showEvent(self, event) -> None:
        super().showEvent(event)
        self.enable_cb.setChecked(self.phone.enabled)
        self.refresh()
        self.refresh_list()
        if self.phone.listening and not self.phone.paired_phones() and not self._code:
            self.show_code()  # nothing paired yet: the code is what you came for
        self._tick.start()

    def hideEvent(self, event) -> None:
        super().hideEvent(event)
        self._tick.stop()

    def refresh(self) -> None:
        on = self.phone.listening
        self.status_label.setText(self.phone.status)
        if not on:
            self._code = ""
        self.pair_area.setVisible(bool(self._code))
        self.code_btn.setVisible(on)
        self.code_btn.setText("New code" if self._code else "Add a phone")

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
        self.note.setVisible(bool(self.note.text()))

    # --- pairing -----------------------------------------------------------------------------------------------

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
        self.copy_btn.setText("Copy code (if the camera won't scan)")
        self.note.setText("")
        self.refresh()

    def _hide_code(self) -> None:
        self._code = ""
        self.refresh()

    def _copy_code(self) -> None:
        QApplication.clipboard().setText(self._code)
        self.copy_btn.setText("Copied. Send it to your phone, then use “Paste code instead”.")

    def _poll(self) -> None:
        self.status_label.setText(self.phone.status)
        if not self._code:
            return
        paired = next((d for d in self.phone.paired_phones() if d.device_id == self._code_device), None)
        if paired:
            self._code = ""
            self.note.setText(f"Paired with <b>{paired.name}</b>. You're done.")
            self.refresh()
        elif time.time() - self._code_made > CODE_LIFETIME_SEC:
            self.show_code()  # still on screen: replace the expired code

    # --- what you said on the phone ----------------------------------------------------------------------------

    def _on_engine_news(self, *_args) -> None:
        if self.isVisible():
            self.refresh()
            self.refresh_list()

    def _set_filter(self, key: str) -> None:
        self._filter = key
        for k, btn in self._filter_buttons.items():
            btn.setProperty("active", k == key)
            btn.style().unpolish(btn)
            btn.style().polish(btn)
        self.refresh_list()

    def refresh_list(self) -> None:
        while self.list_layout.count():
            item = self.list_layout.takeAt(0)
            if item.widget():
                item.widget().hide()
                item.widget().deleteLater()
        search = self.search_box.text().strip() or None
        self._rows, self._shown = phone_source.list_rows(search, self._filter), 0
        self._show_more()
        self.empty_label.setVisible(not self._rows)
        self.empty_label.setText(
            "Nothing matches that." if search or self._filter else
            "What you dictate on your phone shows up here. In the phone app, “Save a copy on the laptop” needs to be on.")

    def _show_more(self) -> None:
        end = min(self._shown + PAGE_SIZE, len(self._rows))
        for row in self._rows[self._shown:end]:
            self.list_layout.addWidget(self._item_card(row))
        self._shown = end
        self.more_btn.setVisible(self._shown < len(self._rows))

    def _item_card(self, row: dict) -> QWidget:
        import phone_history

        number = phone_source.number(row["id"])
        card = QWidget(objectName="historyRow")
        v = QVBoxLayout(card)
        v.setContentsMargins(20, 14, 20, 12)
        v.setSpacing(10)
        try:
            when = datetime.datetime.fromisoformat(row["timestamp"]).strftime("%b %d, %I:%M %p")
        except ValueError:
            when = row["timestamp"]
        header = QHBoxLayout()
        stamp = QLabel(f"<b>{when}</b>")
        stamp.setStyleSheet("background: transparent;")
        header.addWidget(stamp)
        app = (row.get("target_app") or "").rsplit(".", 1)[-1]
        for value in (app, _format_duration(row["duration_seconds"]), f"{row['word_count']} words"):
            if value:
                header.addWidget(_badge(value))
        header.addStretch()
        v.addLayout(header)

        said = QLabel(row["polished_transcript"], objectName="historyText")
        said.setWordWrap(True)
        said.setTextInteractionFlags(Qt.TextInteractionFlag.TextSelectableByMouse)
        v.addWidget(said)

        actions = QHBoxLayout()
        actions.setSpacing(8)

        def button(icon: str, tip: str, run, active: bool = False, danger: bool = False) -> IconButton:
            b = IconButton(icon, tip, danger=danger)
            b.set_active(active)
            b.clicked.connect(lambda _c=False: run(b))
            actions.addWidget(b)
            return b

        button("copy", "Copy this text", lambda b: (QApplication.clipboard().setText(row["polished_transcript"]), b.flash("Copied!")))
        if phone_history.audio_path(number).exists():
            button("retry", "Re-transcribe: run the saved audio again with a slower, more careful method",
                   lambda b: self._retranscribe(row["id"], b))
        button("pin", "Unpin" if row["is_pinned"] else "Pin to the top",
               lambda _b: self._toggle(number, "is_pinned"), active=bool(row["is_pinned"]))
        button("star", "Remove from favorites" if row["is_favorite"] else "Add to favorites",
               lambda _b: self._toggle(number, "is_favorite"), active=bool(row["is_favorite"]))
        button("trash", "Delete from this PC", lambda _b: self._delete(number), danger=True)
        actions.addStretch()
        v.addLayout(actions)
        return card

    def _toggle(self, number: int, column: str) -> None:
        import phone_history

        phone_history.toggle(number, column)
        self.refresh_list()

    def _delete(self, number: int) -> None:
        import phone_history

        phone_history.delete(number)
        self.refresh_list()

    def _retranscribe(self, row_id: str, button: IconButton) -> None:
        if self.engine.retranscribe_history(row_id):
            button.flash("Working...")
            button.setEnabled(False)
        else:
            QMessageBox.information(self, APP_NAME, "Can't re-transcribe right now - wait for the current dictation to finish.")
