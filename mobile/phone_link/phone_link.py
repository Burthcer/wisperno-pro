"""
Wisperno Phone Link - lets the Wisperno Android app dictate through this laptop.

    python phone_link.py            start Phone Link (shows a QR code if no phone is paired yet)
    python phone_link.py --pair     pair another phone
    python phone_link.py --devices  list paired phones
    python phone_link.py --forget ID
    python phone_link.py --test-local   TEST ONLY: also answer on 127.0.0.1, so an Android emulator
                                        on this laptop can reach it at 10.0.2.2. Off unless you type it.

Double-clicking "Start Phone Link.bat" does the first one for you.
"""

import argparse
import asyncio
import os
import sys
import threading
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
if (HERE / ".deps").is_dir():  # Phone Link's own two extra packages, kept out of Wisperno Pro's .venv
    sys.path.insert(0, str(HERE / ".deps"))

from loguru import logger  # noqa: E402

logger.remove()
logger.add(sys.stderr, level="WARNING")  # the engine's info logs include the words you said; keep them off screen

from store import DeviceStore, Settings, laptop_name  # noqa: E402

BANNER = "Wisperno Phone Link"


def cmd_devices(store: DeviceStore) -> None:
    devices = [d for d in store.all() if d.paired]
    if not devices:
        print("No phones paired yet.")
    for d in devices:
        print(f"{d.device_id}  {d.name}")


async def run(pair: bool, test_local: bool) -> None:
    from dictation_engine import DictationEngine
    from link_server import PhoneLinkServer
    from net import tailscale_ipv4
    from pairing import run_pairing
    import phone_history

    settings = Settings.load()
    if test_local:
        settings.allow_loopback = True
        print("\n  *** TEST MODE (--test-local): also answering on 127.0.0.1 / emulator 10.0.2.2. "
              "Don't use this for everyday dictation. ***")
    store = DeviceStore()
    print(f"\n  {BANNER}\n  {'-' * len(BANNER)}")

    host = tailscale_ipv4()
    while host is None:
        print("  Waiting for Tailscale to connect on this laptop (checking every 10 seconds)...")
        await asyncio.sleep(10)
        host = tailscale_ipv4()
    hosts = [host] + (["127.0.0.1"] if settings.allow_loopback else [])
    # What a new pairing code tells the phone to try. An emulator sees this laptop as 10.0.2.2.
    pair_hosts = ["10.0.2.2"] if test_local else None

    engine = DictationEngine(ai_polish=settings.ai_polish)
    server = PhoneLinkServer(engine, store=store, settings=settings, history_writer=phone_history.add)
    try:
        bound = await server.start(hosts)
    except OSError as e:
        if pair:  # Phone Link is already running in another window: it will accept the new phone too
            await asyncio.get_running_loop().run_in_executor(None, lambda: run_pairing(hosts=pair_hosts))
            return
        print(f"\n  Couldn't start on {host}:{settings.port} ({e}). Is Phone Link already open in another window?\n")
        return
    print(f"  Laptop: {laptop_name()}  |  listening only on Tailscale: {', '.join(f'{h}:{p}' for h, p in bound)}")
    print("  Loading the speech engine in the background...")
    paired = [d for d in store.all() if d.paired]
    print(f"  Paired phones: {len(paired)}. Keep this window open while you dictate from your phone.\n")
    if pair or not paired:
        threading.Thread(target=run_pairing, kwargs={"hosts": pair_hosts}, daemon=True).start()
    while True:
        await asyncio.sleep(3600)


def main() -> None:
    if sys.platform == "win32":
        os.system(f"title {BANNER}")
    p = argparse.ArgumentParser(description=BANNER)
    p.add_argument("--pair", action="store_true", help="pair another phone")
    p.add_argument("--devices", action="store_true", help="list paired phones")
    p.add_argument("--forget", metavar="ID", help="unpair a phone")
    p.add_argument("--test-local", action="store_true",
                   help="TEST ONLY: also answer on 127.0.0.1 / emulator 10.0.2.2")
    args = p.parse_args()
    store = DeviceStore()
    if args.devices:
        return cmd_devices(store)
    if args.forget:
        print("Forgotten." if store.forget(args.forget) else "No phone with that ID.")
        return
    try:
        asyncio.run(run(args.pair, args.test_local))
    except KeyboardInterrupt:
        print("\n  Phone Link stopped.")


if __name__ == "__main__":
    main()
