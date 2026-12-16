"""Finding this laptop's Tailscale address, and checking that a caller came in through Tailscale."""

import ipaddress
import json
import os
import shutil
import subprocess
import sys
from typing import List, Optional

TAILSCALE_V4 = ipaddress.ip_network("100.64.0.0/10")
TAILSCALE_V6 = ipaddress.ip_network("fd7a:115c:a1e0::/48")


def _tailscale_exe() -> Optional[str]:
    found = shutil.which("tailscale")
    if found:
        return found
    if sys.platform == "win32":
        for base in (os.environ.get("ProgramFiles", r"C:\Program Files"), os.environ.get("ProgramFiles(x86)", "")):
            candidate = os.path.join(base, "Tailscale", "tailscale.exe")
            if base and os.path.exists(candidate):
                return candidate
    return None


def _run(args: List[str]) -> Optional[str]:
    exe = _tailscale_exe()
    if not exe:
        return None
    try:
        flags = 0x08000000 if sys.platform == "win32" else 0  # CREATE_NO_WINDOW
        out = subprocess.run([exe, *args], capture_output=True, text=True, timeout=8, creationflags=flags)
        return out.stdout if out.returncode == 0 else None
    except Exception:
        return None


def is_tailscale_ip(ip: str) -> bool:
    try:
        addr = ipaddress.ip_address(ip.split("%")[0])
    except ValueError:
        return False
    if isinstance(addr, ipaddress.IPv6Address) and addr.ipv4_mapped:
        addr = addr.ipv4_mapped
    return addr in TAILSCALE_V4 or addr in TAILSCALE_V6


def tailscale_ipv4() -> Optional[str]:
    out = _run(["ip", "-4"])
    if out:
        for line in out.split():
            if is_tailscale_ip(line.strip()):
                return line.strip()
    try:  # Tailscale's CLI missing from PATH: look for its network adapter's address instead
        import psutil

        for addrs in psutil.net_if_addrs().values():
            for a in addrs:
                if getattr(a, "family", None) == 2 and is_tailscale_ip(a.address):
                    return a.address
    except Exception:
        pass
    return None


def tailscale_dns_name() -> Optional[str]:
    out = _run(["status", "--json"])
    if not out:
        return None
    try:
        name = json.loads(out).get("Self", {}).get("DNSName", "")
        return name.rstrip(".") or None
    except Exception:
        return None
