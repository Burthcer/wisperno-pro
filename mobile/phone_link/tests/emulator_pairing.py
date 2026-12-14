"""
TEST ONLY. Makes a pairing code an Android emulator on this laptop can use (host 10.0.2.2), for a
Phone Link started with --test-local and the same WISPERNO_PHONE_LINK_HOME.

    python emulator_pairing.py             prints the WPL1: code
    python emulator_pairing.py qr.png      also writes it as a QR picture
"""

import os
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
if (HERE.parent / ".deps").is_dir():
    sys.path.insert(0, str(HERE.parent / ".deps"))

if not os.environ.get("WISPERNO_PHONE_LINK_HOME"):
    sys.exit("Set WISPERNO_PHONE_LINK_HOME to a throwaway folder first, so your real pairings aren't touched.")

from pairing import pairing_payload  # noqa: E402
from store import DeviceStore, Settings, laptop_name  # noqa: E402

payload = pairing_payload(DeviceStore().create_pending(), ["10.0.2.2"], Settings.load().port, laptop_name())
print(payload)
if len(sys.argv) > 1:
    import qrcode
    from PySide6.QtGui import QColor, QImage, QPainter  # already in Wisperno Pro's .venv

    qr = qrcode.QRCode(border=4)
    qr.add_data(payload)
    rows = qr.get_matrix()
    img = QImage(len(rows) * 12, len(rows) * 12, QImage.Format.Format_RGB32)
    img.fill(QColor("white"))
    painter = QPainter(img)
    for y, row in enumerate(rows):
        for x, dark in enumerate(row):
            if dark:
                painter.fillRect(x * 12, y * 12, 12, 12, QColor("black"))
    painter.end()
    img.save(sys.argv[1])
