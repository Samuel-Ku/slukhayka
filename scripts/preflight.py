#!/usr/bin/env python3
"""Session preflight: name a broken worktree and the tmp budget before work starts.

The retro found two silent traps: a repo root with `core.bare=true` made every
git command fail only at merge time, and a full `/tmp` made `opencode` write a
zero-byte export without an error. `scripts/new-lane.sh` already has the bare
check, but it runs only when a lane is created; the merge gate and a resumed
session never call it. This script gives both paths one preflight.

It also prints the queue in one read: `scripts/pr-snapshot.py --factory` merges
open PRs with the Codex/Factory tasks that live outside this repo. Read-only.
"""

import argparse
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

REPO_ROOT = Path(__file__).resolve().parents[1]
DEFAULT_TMP_FLOOR_MB = 512


def run_git(cwd, *arguments):
    return subprocess.run(
        ["git", "--no-optional-locks", *arguments],
        cwd=cwd,
        capture_output=True,
        text=True,
    )


def check_worktree(cwd):
    """Returns (ok, message). A bare tree cannot answer any later git question."""
    if not cwd.is_dir():
        return False, f"cwd does not exist: {cwd}"
    inside = run_git(cwd, "rev-parse", "--is-inside-work-tree")
    if inside.returncode != 0 or inside.stdout.strip() != "true":
        return False, (
            "not inside a git worktree (core.bare=true?). "
            "Fix: git config --local core.bare false"
        )
    bare = run_git(cwd, "config", "--get", "core.bare")
    if bare.returncode == 0 and bare.stdout.strip() == "true":
        return False, (
            "core.bare=true — every git command will fail; "
            "fix: git config --local core.bare false"
        )
    return True, f"worktree OK: {cwd}"


def check_tmp(path, floor_mb):
    """Checks free space AND a real write; a quota can bite while df looks fine."""
    try:
        usage = shutil.disk_usage(path)
    except OSError as error:
        return False, f"cannot measure tmp budget at {path}: {error}"
    free_mb = usage.free // (1024 * 1024)
    if free_mb < floor_mb:
        return False, (
            f"tmp free {free_mb} MB < {floor_mb} MB at {path}; "
            "set TMPDIR to a disk-backed directory"
        )
    probe = Path(path) / f".preflight-{os.getpid()}.probe"
    try:
        probe.write_bytes(b"x" * (1024 * 1024))
    except OSError as error:
        return False, (
            f"tmp write probe failed at {path}: {error}; "
            "set TMPDIR to a disk-backed directory"
        )
    finally:
        try:
            probe.unlink()
        except OSError:
            pass
    return True, f"tmp OK: {free_mb} MB free, write probe passed at {path}"


def print_queue():
    """One read of PRs + Factory tasks; a queue failure is a warning, not a gate."""
    command = [sys.executable, str(REPO_ROOT / "scripts" / "pr-snapshot.py"), "--factory"]
    completed = subprocess.run(command, cwd=REPO_ROOT, capture_output=True, text=True)
    if completed.stdout.strip():
        print(completed.stdout.rstrip())
    else:
        print("queue: unavailable (run scripts/pr-snapshot.py --factory directly)")
    if completed.returncode not in (0, 3):
        print(
            f"queue warning: pr-snapshot exited {completed.returncode}: "
            f"{completed.stderr.strip()[:300]}"
        )


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cwd", default=os.getcwd(), help="worktree to check")
    parser.add_argument(
        "--tmp",
        default=os.environ.get("TMPDIR") or tempfile.gettempdir(),
        help="directory where temporary review/build files are written",
    )
    parser.add_argument(
        "--tmp-floor-mb",
        type=int,
        default=int(os.environ.get("PREFLIGHT_TMP_FLOOR_MB", DEFAULT_TMP_FLOOR_MB)),
    )
    parser.add_argument("--queue", action="store_true", help="print PR + Factory queue")
    args = parser.parse_args(argv)

    failures = []
    worktree_ok, worktree_message = check_worktree(Path(args.cwd))
    (print if worktree_ok else lambda text: failures.append(text))(
        f"{'OK' if worktree_ok else 'FAIL'} {worktree_message}"
    )
    tmp_ok, tmp_message = check_tmp(Path(args.tmp), args.tmp_floor_mb)
    (print if tmp_ok else lambda text: failures.append(text))(
        f"{'OK' if tmp_ok else 'FAIL'} {tmp_message}"
    )
    if shutil.which("gh"):
        print("OK gh found")
    else:
        print("WARN gh not found — PR/queue reads will fail")

    if args.queue:
        print_queue()
    if failures:
        for failure in failures:
            print(failure, file=sys.stderr)
        print("preflight FAILED — fix the named path before starting work", file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
