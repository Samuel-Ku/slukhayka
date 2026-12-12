#!/usr/bin/env python3
"""Reject top-level scripts that hardcode a user home path."""

from __future__ import annotations

import argparse
import re
import sys
from dataclasses import dataclass
from pathlib import Path

HOME_PATH_RE = re.compile(r"/home/[A-Za-z_][A-Za-z0-9_.-]*")


@dataclass(frozen=True)
class Violation:
    path: Path
    line_number: int
    line: str

    @property
    def lineno(self) -> int:
        return self.line_number

    @property
    def text(self) -> str:
        return self.line


def _scripts_dir(root: Path) -> Path:
    root = Path(root)
    if (root / "scripts").is_dir():
        return root / "scripts"
    return root


def find_violations(scripts_dir) -> list[Violation]:
    directory = Path(scripts_dir)
    violations: list[Violation] = []
    if not directory.is_dir():
        return violations
    for path in sorted(directory.glob("*.py")):
        if not path.is_file():
            continue
        try:
            text = path.read_text(encoding="utf-8")
        except OSError:
            continue
        for number, line in enumerate(text.splitlines(), 1):
            if HOME_PATH_RE.search(line):
                violations.append(Violation(path=path, line_number=number, line=line))
    return violations


scan = find_violations
check = find_violations
find = find_violations
audit = find_violations


def main(argv=None) -> int:
    default_root = Path(__file__).resolve().parent
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--root",
        type=Path,
        default=default_root,
        help="scripts directory or repository root to scan",
    )
    args = parser.parse_args(argv)
    directory = _scripts_dir(args.root)
    violations = find_violations(directory)
    for violation in violations:
        print(f"{violation.path}:{violation.line_number}: {violation.line.rstrip()}")
    return 1 if violations else 0


if __name__ == "__main__":
    raise SystemExit(main())
