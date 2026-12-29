#!/usr/bin/env python3
"""Run argv in a new session and deliver one completion event on the launching host."""

import argparse
import json
from pathlib import Path
import shutil
import signal
import subprocess
import sys
import tempfile


def deliver(callback, event):
    if callback:
        return [callback, str(event)]
    result = json.loads(event.read_text())
    message = f"{event.parent.name} finished (exit {result['exit']})"
    if sys.platform == "darwin":
        return ["osascript", "-e", "on run argv", "-e",
                'display notification (item 1 of argv) with title "Slukhayka"',
                "-e", "end run", message]
    return ["notify-send", "Slukhayka", message]


def run(directory, callback, command):
    # Cancellation targets the session's process group. Keep the supervisor alive
    # to collect the exit status while the command handles TERM and cleans up.
    signal.signal(signal.SIGTERM, lambda *_: None)
    log = directory / "output.log"
    with log.open("wb") as output:
        try:
            code = subprocess.run(command, stdout=output, stderr=subprocess.STDOUT).returncode
        except OSError as error:
            output.write(str(error).encode())
            code = 127 if isinstance(error, FileNotFoundError) else 126

    event = directory / "result.json"
    temporary = directory / "result.tmp"
    temporary.write_text(json.dumps({"exit": code, "log": str(log)}) + "\n")
    temporary.replace(event)
    try:
        subprocess.run(deliver(callback, event), check=True, timeout=30)
    except (OSError, subprocess.SubprocessError) as error:
        print(f"Notification failed: {error}", file=sys.stderr)
        return 1
    return 0


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--callback", help="executable receiving the result JSON path instead of a desktop alert")
    parser.add_argument("--worker-dir", type=Path, help=argparse.SUPPRESS)
    parser.add_argument("command", nargs=argparse.REMAINDER)
    args = parser.parse_args()
    if args.command[:1] != ["--"] or len(args.command) < 2:
        parser.error("expected -- COMMAND [ARG ...]")
    if args.worker_dir:
        return run(args.worker_dir, args.callback, args.command[1:])

    notifier = args.callback or ("osascript" if sys.platform == "darwin" else "notify-send")
    if not shutil.which(notifier):
        parser.error(f"notification executable unavailable: {notifier}")
    root = Path.cwd() / ".remote-runs"
    root.mkdir(exist_ok=True)
    directory = Path(tempfile.mkdtemp(prefix="job-", dir=root))
    with (directory / "notification.log").open("wb") as diagnostics:
        worker = subprocess.Popen(
            [sys.executable, __file__, "--worker-dir", str(directory), *sys.argv[1:]],
            start_new_session=True, stdin=subprocess.DEVNULL,
            stdout=diagnostics, stderr=subprocess.STDOUT,
        )
    print(json.dumps({"pid": worker.pid, "directory": str(directory)}))
    return 0


if __name__ == "__main__":
    sys.exit(main())
