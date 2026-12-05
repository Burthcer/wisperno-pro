"""
Generates Wisperno Pro's app icon: a hand-authored SVG source (assets/icon.svg)
rasterized via Qt's own QtSvg renderer (already a PySide6 dependency - no new
package needed) at each target resolution, then packed into a real
multi-resolution .ico container.

Writes to both the paths the running app/build actually wire up
(assets/icons/wisperno.ico, assets/icons/wisperno.png) and the paths named in
the mission brief (assets/icon.ico, assets/icon.png) - identical content,
just two locations.

Usage: python scripts/generate_icons.py
"""

import os
import struct
import sys
from pathlib import Path

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")

BASE_DIR = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(BASE_DIR))

ICON_SIZES = [16, 32, 48, 64, 128, 256]

# Wisperno Pro, v1.8: a comic-panel look. Slanted comic panels in ink, cobalt and icy periwinkle with
# halftone dots, a paper-white voice waveform with an ink keyline and a hard ink offset shadow, the lime speech-bubble
# "period", and a slanted lime PRO tag. Drawn in a 108-unit box (the Android adaptive-icon grid it comes from) and
# clipped to a rounded tile.
SVG_SOURCE = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 256 256">
  <defs><clipPath id="tile"><rect x="0" y="0" width="108" height="108" rx="25"/></clipPath></defs>
  <g transform="translate(12 12) scale(2.148)">
    <g clip-path="url(#tile)">
      <path fill="#17191D" d="M0,0h108v108h-108z"/>
      <path fill="#285296" d="M0,0 L68,0 L58,74 L0,81 Z"/>
      <path fill="#1F427A" d="M0,56 L61,49 L58,74 L0,81 Z"/>
      <path fill="#3464B2" d="M0,0 L28,0 L0,22 Z"/>
      <path fill="#315FA8" d="M40,0 L56,0 L0,43 L0,33 Z"/>
      <path fill="#A9C6FF" d="M73.5,0 L108,0 L108,45 L66.5,50.5 Z"/>
      <path fill="#285296" d="M82,0 L87.5,0 L71,49.9 L66.5,50.5 Z"/>
      <path fill="#285296" d="M94,0 L97.2,0 L83.5,48.2 L80.5,48.6 Z"/>
      <path fill="#222731" d="M65.8,56 L108,50.5 L108,108 L58.8,108 Z"/>
      <g fill="#313A4B"><circle cx="74" cy="84" r="1.8"/><circle cx="83" cy="83" r="1.8"/><circle cx="92" cy="82" r="1.8"/><circle cx="70" cy="92" r="1.8"/><circle cx="79" cy="91" r="1.8"/><circle cx="88" cy="90" r="1.8"/><circle cx="97" cy="89" r="1.8"/></g>
      <path fill="#1E2532" d="M0,86.5 L57.2,79.5 L53.4,108 L0,108 Z"/>
      <rect x="20.5" y="48.5" width="6.0" height="16" rx="3" fill="#0B0C0E"/>
      <rect x="29.9" y="41.5" width="6.0" height="30" rx="3" fill="#0B0C0E"/>
      <rect x="39.3" y="35.5" width="6.0" height="42" rx="3" fill="#0B0C0E"/>
      <rect x="48.7" y="43.5" width="6.0" height="26" rx="3" fill="#0B0C0E"/>
      <rect x="58.1" y="49.5" width="6.0" height="14" rx="3" fill="#0B0C0E"/>
      <rect x="17.0" y="45.0" width="6.0" height="16" rx="3" fill="#FCFAF5" stroke="#17191D" stroke-width="1.6"/>
      <rect x="26.4" y="38.0" width="6.0" height="30" rx="3" fill="#FCFAF5" stroke="#17191D" stroke-width="1.6"/>
      <rect x="35.8" y="32.0" width="6.0" height="42" rx="3" fill="#FCFAF5" stroke="#17191D" stroke-width="1.6"/>
      <rect x="45.2" y="40.0" width="6.0" height="26" rx="3" fill="#FCFAF5" stroke="#17191D" stroke-width="1.6"/>
      <rect x="54.6" y="46.0" width="6.0" height="14" rx="3" fill="#FCFAF5" stroke="#17191D" stroke-width="1.6"/>
      <path fill="#0B0C0E" d="M80.5,59.5 C85.8,59.5 89.8,63.3 89.8,68.3 C89.8,73.3 85.8,77.1 80.5,77.1 C78.6,77.1 76.9,76.6 75.5,75.8 L69.8,78.8 L72.2,72.9 C71.5,71.5 71.2,70 71.2,68.3 C71.2,63.3 75.2,59.5 80.5,59.5 Z"/>
      <path fill="#DDEB79" stroke="#17191D" stroke-width="2.4" stroke-linejoin="round" d="M77.5,56.5 C82.8,56.5 86.8,60.3 86.8,65.3 C86.8,70.3 82.8,74.1 77.5,74.1 C75.6,74.1 73.9,73.6 72.5,72.8 L66.8,75.8 L69.2,69.9 C68.5,68.5 68.2,67 68.2,65.3 C68.2,60.3 72.2,56.5 77.5,56.5 Z"/>
      <text x="34" y="100" transform="skewX(-10)" font-family="Inter Tight" font-size="10" font-weight="bold" letter-spacing="1.2" fill="#DDEB79">PRO</text>
    </g>
  </g>
</svg>
"""


def render_svg_to_pngs(svg_path: Path) -> dict:
    """Returns {size: png_bytes} for each of ICON_SIZES, rendered from the SVG
    via Qt's own rasterizer for pixel-accurate parity with the source file."""
    from PySide6.QtCore import QByteArray, QBuffer, QIODevice
    from PySide6.QtGui import QImage, QPainter
    from PySide6.QtSvg import QSvgRenderer
    from PySide6.QtWidgets import QApplication

    from PySide6.QtCore import QRectF
    from PySide6.QtGui import QFontDatabase, QPainterPath

    QApplication.instance() or QApplication([])
    QFontDatabase.addApplicationFont(str(BASE_DIR / "assets" / "fonts" / "InterTight-Variable.ttf"))  # the PRO tag
    renderer = QSvgRenderer(str(svg_path))

    from PySide6.QtCore import Qt

    pngs = {}
    for size in ICON_SIZES + [512]:
        big = QImage(size * 4, size * 4, QImage.Format.Format_ARGB32)  # draw big, shrink smoothly: crisper small sizes
        big.fill(0)
        painter = QPainter(big)
        painter.setRenderHint(QPainter.RenderHint.Antialiasing, True)
        tile = QPainterPath()  # Qt's SVG renderer ignores clipPath, so the rounded tile is clipped here
        k = size * 4 / 256
        tile.addRoundedRect(QRectF(12 * k, 12 * k, 232 * k, 232 * k), 54 * k, 54 * k)
        painter.setClipPath(tile)
        renderer.render(painter)
        painter.end()
        img = big.scaled(size, size, Qt.AspectRatioMode.IgnoreAspectRatio, Qt.TransformationMode.SmoothTransformation)

        buf = QByteArray()
        qbuf = QBuffer(buf)
        qbuf.open(QIODevice.OpenModeFlag.WriteOnly)
        img.save(qbuf, "PNG")
        pngs[size] = bytes(buf)
    return pngs


def write_ico(pngs: dict, dest: Path) -> None:
    """Hand-assembled ICO container (PNG-compressed frames, supported since
    Vista) - no new dependency needed for a ~20-line, well-defined format."""
    sizes = sorted(pngs.keys())
    count = len(sizes)
    header = struct.pack("<HHH", 0, 1, count)  # reserved, type=icon, count

    entries = b""
    offset = 6 + 16 * count
    for size in sizes:
        data = pngs[size]
        wh = size if size < 256 else 0  # 0 means 256 per the ICO spec
        entries += struct.pack("<BBBBHHII", wh, wh, 0, 0, 1, 32, len(data), offset)
        offset += len(data)

    with open(dest, "wb") as f:
        f.write(header)
        f.write(entries)
        for size in sizes:
            f.write(pngs[size])


def main() -> None:
    svg_path = BASE_DIR / "assets" / "icon.svg"
    svg_path.write_text(SVG_SOURCE, encoding="utf-8")
    print(f"Wrote {svg_path}")

    pngs = render_svg_to_pngs(svg_path)

    for dest_dir, name in [
        (BASE_DIR / "assets" / "icons", "wisperno"),  # wired into theme.py / wisperno.spec
        (BASE_DIR / "assets", "icon"),  # mission-named path
    ]:
        dest_dir.mkdir(parents=True, exist_ok=True)
        write_ico({k: v for k, v in pngs.items() if k in ICON_SIZES}, dest_dir / f"{name}.ico")
        (dest_dir / f"{name}.png").write_bytes(pngs[512])
        print(f"Wrote {dest_dir / f'{name}.ico'} ({sorted(pngs.keys())}) and {dest_dir / f'{name}.png'}")


if __name__ == "__main__":
    main()
