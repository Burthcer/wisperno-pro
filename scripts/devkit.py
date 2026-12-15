"""Cheap, quiet helpers for testing the phone app and the PC app: they print only what matters.

  python scripts/devkit.py up               start the test emulator (port 5580) and the test laptop, wait until ready
  python scripts/devkit.py down             stop both, and the Gradle/Kotlin daemons
  python scripts/devkit.py test [Class#method ...]   build + run the emulator tests; prints counts and failure reasons only
  python scripts/devkit.py check            unit tests + lint; prints only what failed
  python scripts/devkit.py install          build the debug app and install it on the emulator
  python scripts/devkit.py ui [tab]         what is on the emulator screen, as a few lines of text (instead of a screenshot)
  python scripts/devkit.py shot NAME        screenshot, shrunk, saved to the scratch folder; prints its path
  python scripts/devkit.py sheet NAME...    screenshots saved by the reviewScreens test, side by side and shrunk
  python scripts/devkit.py py FILE...       run Python test files; prints PASS/FAIL and the last lines of any failure

It only ever talks to the emulator (emulator-5580), never to a phone that happens to be plugged in.
"""
import glob
import os
import re
import subprocess
import sys
import tempfile
import time
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
ANDROID = ROOT / "mobile" / "android"
SDK = Path(os.environ.get("LOCALAPPDATA", "")) / "Android" / "Sdk"
ADB = str(SDK / "platform-tools" / "adb.exe")
EMU = str(SDK / "emulator" / "emulator.exe")
PY = str(ROOT / ".venv" / "Scripts" / "python.exe")
SERIAL = "emulator-5580"
TMP = Path(tempfile.gettempdir())
PAIRING = TMP / "wisperno-pairing.txt"
PKG = "com.wisperno.phone"
NOISE = re.compile(r"vocabulary|Speech engine|Phone dictation|New phone paired|Closed a connection")


def adb(*args: str, timeout: int = 60) -> str:
    env = dict(os.environ, MSYS_NO_PATHCONV="1")
    r = subprocess.run([ADB, "-s", SERIAL, *args], capture_output=True, text=True, timeout=timeout, env=env)
    return r.stdout + r.stderr


def booted() -> bool:
    try:
        return adb("shell", "getprop", "sys.boot_completed", timeout=10).strip() == "1"
    except Exception:
        return False


def up() -> None:
    if not booted():
        subprocess.Popen([EMU, "-avd", "Wisperno_API35", "-port", "5580", "-no-snapshot", "-no-audio", "-no-boot-anim",
                          "-gpu", "swiftshader_indirect"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    if not PAIRING.exists() or not _server_alive():
        PAIRING.unlink(missing_ok=True)
        subprocess.Popen([PY, str(ROOT / "mobile" / "phone_link" / "tests" / "emulator_server.py"), str(PAIRING)],
                         stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    for _ in range(80):
        if booted() and PAIRING.exists():
            break
        time.sleep(4)
    else:
        sys.exit("emulator or test laptop didn't come up")
    adb("shell", "svc", "wifi", "disable"); adb("shell", "svc", "wifi", "enable")
    time.sleep(4)
    print("ready:", SERIAL, "+ test laptop")


def _server_alive() -> bool:
    out = subprocess.run(["powershell", "-NoProfile", "-Command",
                          "(Get-CimInstance Win32_Process | Where-Object { $_.CommandLine -like '*emulator_server.py*' }).Count"],
                         capture_output=True, text=True).stdout.strip()
    return out not in ("", "0")


def down() -> None:
    subprocess.run([ADB, "-s", SERIAL, "emu", "kill"], capture_output=True)
    subprocess.run(["powershell", "-NoProfile", "-Command",
                    "Get-CimInstance Win32_Process | Where-Object { $_.CommandLine -like '*emulator_server.py*' } | "
                    "ForEach-Object { Stop-Process -Id $_.ProcessId -Force }"], capture_output=True)
    subprocess.run([str(ANDROID / "gradlew.bat"), "--stop"], capture_output=True, cwd=ANDROID)
    subprocess.run(["powershell", "-NoProfile", "-Command",
                    "Get-CimInstance Win32_Process -Filter \"Name='java.exe'\" | Where-Object { $_.CommandLine -like '*kotlin-compiler*' } | "
                    "ForEach-Object { Stop-Process -Id $_.ProcessId -Force }"], capture_output=True)
    PAIRING.unlink(missing_ok=True)
    print("stopped emulator, test laptop and build daemons")


def gradle(*args: str, timeout: int = 900) -> subprocess.CompletedProcess:
    env = dict(os.environ, ANDROID_SERIAL=SERIAL)  # without this, a plugged-in phone would be tested too
    return subprocess.run([str(ANDROID / "gradlew.bat"), *args, f"-Ppython={PY}", "--console=plain", "-q"],
                          capture_output=True, text=True, cwd=ANDROID, env=env, timeout=timeout)


def test(selected: list) -> None:
    if not PAIRING.exists():
        sys.exit("run `devkit.py up` first")
    args = ["connectedDebugAndroidTest", f"-Pandroid.testInstrumentationRunnerArguments.pairing={PAIRING.read_text().strip()}"]
    if selected:
        names = ",".join(s if "." in s.split("#")[0] else f"{PKG}.EndToEndTest#{s}" if "#" not in s else f"{PKG}.{s}" for s in selected)
        args.append(f"-Pandroid.testInstrumentationRunnerArguments.class={names}")
    r = gradle(*args)
    if "Unresolved reference" in r.stdout + r.stderr or "e: file:" in r.stdout + r.stderr:  # compile error: show only those
        print("\n".join(l for l in (r.stdout + r.stderr).splitlines() if l.startswith("e: ") or "error:" in l.lower())[:3000])
        sys.exit(1)
    results = glob.glob(str(ANDROID / "build/outputs/androidTest-results/connected/debug/TEST-*.xml"))
    total = failed = 0
    for f in results:
        for case in ET.parse(f).getroot().iter("testcase"):
            total += 1
            bad = case.find("failure")
            if bad is not None:
                failed += 1
                lines = (bad.text or "").strip().splitlines()
                print(f"FAIL {case.get('name')}: {lines[0][:300] if lines else ''}")
                for l in lines[1:6]:
                    if "com.wisperno" in l:
                        print("     ", l.strip()[:160])
    print(f"{total - failed}/{total} passed" if total else "no results (" + (r.stdout + r.stderr)[-400:] + ")")
    sys.exit(1 if failed or not total else 0)


def install() -> None:
    r = gradle("assembleDebug")
    if r.returncode:
        print("\n".join(l for l in (r.stdout + r.stderr).splitlines() if l.startswith("e: ") or "error" in l.lower())[:3000])
        sys.exit(1)
    apk = ANDROID / "build/outputs/apk/debug/WispernoPhone-debug.apk"
    print(adb("install", "-r", str(apk)).strip().splitlines()[-1])
    adb("shell", "pm", "grant", PKG, "android.permission.RECORD_AUDIO")


def check() -> None:
    """Unit tests (which run the phone protocol against the real Python server) and lint; prints only what failed."""
    r = gradle("testDebugUnitTest", "lintDebug")
    out = [l for l in (r.stdout + r.stderr).splitlines() if not NOISE.search(l) and not l.strip().startswith(("Speech engine", "[", "20"))]
    bad = [l for l in out if re.search(r"FAILED|error:|Error:|e: |Lint found|Wrote HTML", l)]
    print("OK: unit tests and lint pass" if r.returncode == 0 else "FAILED\n" + "\n".join((bad or out)[-25:]))
    sys.exit(r.returncode)


def ui(tab: str = "") -> None:
    if tab:
        adb("shell", "am", "start", "-n", f"{PKG}/.MainActivity", "--ei", "tab", tab)
        time.sleep(2)
    adb("shell", "uiautomator", "dump", "/sdcard/ui.xml")
    xml = adb("exec-out", "cat", "/sdcard/ui.xml")
    seen = []
    for node in re.finditer(r'<node [^>]*>', xml):
        n = node.group(0)
        text = re.search(r' text="([^"]*)"', n)
        desc = re.search(r' content-desc="([^"]*)"', n)
        b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n)
        label = (text.group(1) if text and text.group(1) else desc.group(1) if desc else "")
        if label and b:
            seen.append(f"{b.group(2):>5} {b.group(1):>4} {label}")
    print("\n".join(sorted(dict.fromkeys(seen), key=lambda s: (int(s.split()[0]), int(s.split()[1])))))


def shot(name: str) -> None:
    out = TMP / f"wisperno-{name}.png"
    adb("shell", "screencap", "-p", "/sdcard/s.png")
    subprocess.run([ADB, "-s", SERIAL, "pull", "/sdcard/s.png", str(out)], capture_output=True, env=dict(os.environ, MSYS_NO_PATHCONV="1"))
    shrink([out], out, 2)
    print(out)


def shrink(files: list, out: Path, by: int) -> None:
    """Shrinks the pictures and puts them side by side in one file: about as readable, far fewer tokens to look at."""
    from PySide6.QtCore import Qt
    from PySide6.QtGui import QImage, QPainter
    imgs = [QImage(str(f)) for f in files]
    imgs = [i.scaled(i.width() // by, i.height() // by, Qt.KeepAspectRatio, Qt.SmoothTransformation) for i in imgs]
    sheet = QImage(sum(i.width() for i in imgs), max(i.height() for i in imgs), QImage.Format_RGB32)
    sheet.fill(0)
    p, x = QPainter(sheet), 0
    for i in imgs:
        p.drawImage(x, 0, i)
        x += i.width()
    p.end()
    sheet.save(str(out))


def sheet(names: list) -> None:
    """Pulls /sdcard/Download/wp-NAME.png for each name and puts them side by side, shrunk. Prints the file."""
    files = []
    for n in names:
        f = TMP / f"wp-{n}.png"
        subprocess.run([ADB, "-s", SERIAL, "pull", f"/sdcard/Download/wp-{n}.png", str(f)], capture_output=True,
                       env=dict(os.environ, MSYS_NO_PATHCONV="1"))
        files.append(f)
    out = TMP / ("wisperno-sheet-" + "-".join(names) + ".png")
    shrink(files, out, 3)
    print(out)


def py(files: list) -> None:
    bad = 0
    for f in files:
        p = f if os.path.isabs(f) else str(ROOT / f)
        r = subprocess.run([PY, p], capture_output=True, text=True, cwd=ROOT, timeout=900)
        out = [l for l in (r.stdout + r.stderr).splitlines() if not NOISE.search(l)]
        if r.returncode:
            bad += 1
            print(f"FAIL {f}\n  " + "\n  ".join(out[-8:]))
        else:
            print(f"PASS {f}")
    sys.exit(1 if bad else 0)


if __name__ == "__main__":
    cmd, rest = (sys.argv[1] if len(sys.argv) > 1 else ""), sys.argv[2:]
    {"up": lambda: up(), "down": lambda: down(), "test": lambda: test(rest), "install": lambda: install(), "check": lambda: check(),
     "ui": lambda: ui(rest[0] if rest else ""), "sheet": lambda: sheet(rest), "shot": lambda: shot(rest[0] if rest else "screen"),
     "py": lambda: py(rest)}.get(cmd, lambda: print(__doc__))()
