"""Install the owner-side daily job after initial publication."""

from pathlib import Path
import os
import plistlib
import subprocess
import sys

home = Path.home()
root = home / ".local/share/slukhayka-catalog"
job = root / "scripts/catalog/update.py"
label = "com.slukhayka.catalog"
target = home / "Library/LaunchAgents" / (label + ".plist")
for item in (
    job,
    root / "signing.pem",
    root / "catalog.sqlite",
    root / "catalog-v1.tsv",
):
    if not item.is_file() or item.stat().st_mode & 0o077:
        raise RuntimeError(f"missing or non-private file {item.name}")
os.umask(0o077)
target.parent.mkdir(exist_ok=True)
with target.open("xb") as file:
    plistlib.dump(
        dict(
            Label=label,
            ProgramArguments=[sys.executable, "-Es", str(job)],
            StartCalendarInterval=dict(Hour=10, Minute=15),
            StandardOutPath=str(root / "schedule.log"),
            StandardErrorPath=str(root / "harvest.log"),
            ProcessType="Background",
        ),
        file,
    )
subprocess.run(
    ["/bin/launchctl", "bootstrap", f"gui/{os.getuid()}", str(target)], check=True
)
