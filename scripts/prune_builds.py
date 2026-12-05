"""
Keep `Final App` small: only the newest KEEP versions of Wisperno Pro stay on disk (app folder v<ver>, installer
.exe and its .bin volumes); every older one is deleted. Called at the end of scripts/build_installer.py, or run by hand:

    python scripts/prune_builds.py            # delete older versions
    python scripts/prune_builds.py --dry-run  # only list what would go

Only names that look like v<major>.<minor>.<patch> / WispernoPro-Setup-v<...> are ever touched.
"""

import re
import shutil
import sys
from pathlib import Path

KEEP = 2
BASE_DIR = Path(__file__).resolve().parent.parent
_VERSION = re.compile(r"^(?:WispernoPro-Setup-)?v(\d+)\.(\d+)\.(\d+)(?:$|\.exe$|-\d+\.bin$)")


def prune(final_app: Path = BASE_DIR / "Final App", keep: int = KEEP, dry_run: bool = False) -> list:
    found = {}
    for item in final_app.iterdir():
        m = _VERSION.match(item.name)
        if m:
            found.setdefault(tuple(int(g) for g in m.groups()), []).append(item)
    removed = []
    for version in sorted(found, reverse=True)[keep:]:
        for item in found[version]:
            removed.append(item)
            if not dry_run:
                shutil.rmtree(item) if item.is_dir() else item.unlink()
    return removed


def remove_build_intermediates(base: Path = BASE_DIR) -> list:
    """PyInstaller's `dist` and `build` folders are copies of what is already in `Final App/v<version>` (about 1.8 GB):
    nothing reads them after the build, so they are deleted once the installer exists."""
    removed = []
    for name in ("dist", "build"):
        folder = base / name
        if folder.is_dir():
            shutil.rmtree(folder, ignore_errors=True)
            removed.append(folder)
    return removed


if __name__ == "__main__":
    dry = "--dry-run" in sys.argv
    gone = prune(dry_run=dry)
    for p in gone:
        print(("would delete " if dry else "deleted ") + str(p))
    print(f"{len(gone)} old item(s) {'found' if dry else 'removed'}; newest {KEEP} versions kept.")
