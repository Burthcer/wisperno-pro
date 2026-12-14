"""
Pairing a phone: makes a one-time key, shows it as a QR code, and waits for the phone to use it.

The key never travels over the network: it goes from this screen to the phone's camera. After the
phone's first successful connection the QR code is useless to anyone else (it is tied to that phone's
entry, and an unused one expires after 10 minutes).
"""

import html
import json
import time
import webbrowser
from typing import List, Optional

from link_crypto import PROTOCOL_VERSION, b64e
from store import PAIRING_WINDOW_SEC, Device, DeviceStore, Settings, home_dir, laptop_name

PAYLOAD_PREFIX = "WPL1:"


def pairing_payload(dev: Device, hosts: List[str], port: int, name: str) -> str:
    body = {"v": PROTOCOL_VERSION, "n": name, "h": hosts, "p": port, "d": dev.device_id, "k": dev.key}
    return PAYLOAD_PREFIX + b64e(json.dumps(body, separators=(",", ":")).encode("utf-8"))


def _qr_svg(text: str) -> str:
    import qrcode
    import qrcode.image.svg

    img = qrcode.make(text, image_factory=qrcode.image.svg.SvgPathImage, box_size=12, border=2)
    return img.to_string(encoding="unicode")


def _page(svg: str, payload: str, name: str, hosts: List[str], minutes: int) -> str:
    return f"""<!DOCTYPE html><html><head><meta charset="utf-8"><title>Pair your phone - Wisperno Phone Link</title>
<style>
body{{margin:0;font-family:Segoe UI,system-ui,sans-serif;background:#0f1115;color:#e8eaf0;display:flex;
align-items:center;justify-content:center;min-height:100vh}}
.card{{background:#181b22;border-radius:20px;padding:36px 44px;max-width:520px;text-align:center;
box-shadow:0 10px 40px #0008}}
h1{{font-size:24px;margin:0 0 6px}} p{{color:#a7adbb;line-height:1.5}}
.qr{{background:#fff;border-radius:14px;padding:14px;display:inline-block;margin:18px 0}}
.qr svg{{width:300px;height:300px;display:block}}
details{{margin-top:10px;color:#a7adbb;text-align:left}} code{{word-break:break-all;font-size:11px;color:#c9cfdb}}
.ok{{color:#7ee2a8;font-weight:600}}
</style></head><body><div class="card">
<h1>Pair your phone</h1>
<p>Open <b>Wisperno</b> on your phone, tap <b>Pair with laptop</b>, and point the camera here.</p>
<div class="qr">{svg}</div>
<p>Laptop: <b>{html.escape(name)}</b> &middot; {html.escape(", ".join(hosts))}<br>
This code works once and stops working in {minutes} minutes. Don't share a photo of it.</p>
<details><summary>Camera not working? Use the code instead</summary>
<p>Copy this text to your phone and choose <b>Paste code</b> in the app:</p><code>{html.escape(payload)}</code></details>
</div></body></html>"""


def run_pairing(store: Optional[DeviceStore] = None, open_browser: bool = True, wait: bool = True,
                hosts: Optional[List[str]] = None) -> Optional[Device]:
    from net import tailscale_dns_name, tailscale_ipv4

    store = store or DeviceStore()
    settings = Settings.load()
    if hosts is None:
        hosts = [h for h in (tailscale_ipv4(), tailscale_dns_name()) if h]
    if not hosts:
        print("\n  Tailscale isn't connected on this laptop, so the phone would have nowhere to reach it.")
        print("  Open Tailscale, make sure it says Connected, then run this again.\n")
        return None
    dev = store.create_pending()
    name = laptop_name()
    payload = pairing_payload(dev, hosts, settings.port, name)
    page = home_dir() / "pair-your-phone.html"
    page.write_text(_page(_qr_svg(payload), payload, name, hosts, PAIRING_WINDOW_SEC // 60), encoding="utf-8")
    print("\n  A page with a QR code is opening in your browser.")
    print("  On your phone: open Wisperno, tap 'Pair with laptop', and scan it.\n")
    try:
        import qrcode

        qr = qrcode.QRCode(border=1)
        qr.add_data(payload)
        qr.print_ascii(invert=True)
    except Exception:
        pass
    if open_browser:
        webbrowser.open(page.as_uri())
    if not wait:
        return dev
    deadline = time.time() + PAIRING_WINDOW_SEC
    try:
        while time.time() < deadline:
            current = {d.device_id: d for d in store.all()}.get(dev.device_id)
            if current and current.paired:
                print(f"\n  Paired with {current.name}. You can close the browser tab.\n")
                return current
            time.sleep(1.0)
        print("\n  The QR code expired before a phone used it. Run pairing again when you're ready.\n")
        return None
    finally:
        # The page holds the key: it is removed as soon as pairing ends either way.
        page.write_text("<html><body style='font-family:sans-serif;background:#0f1115;color:#e8eaf0;padding:40px'>"
                        "<h2>Pairing finished. You can close this tab.</h2></body></html>", encoding="utf-8")
