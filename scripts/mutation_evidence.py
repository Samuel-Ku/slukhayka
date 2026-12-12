#!/usr/bin/env python3
"""Мутаційне свідчення на рев'юваному коміті для сторожів (#slk-20261130-ec648c).

Дзеркало `guard_witnesses.py` для авторської сторони: сторож («пін»-тест),
який приходить без верифікованого мутаційного запису на коміті, що
рев'юється, — це «зелений тест, який нічого не доводить». Механізм тут
читає `scripts/mutate.sh status` для кожного названого свідка і вимагає
відповіді: outcome `killed`, verdict `mutational` (артефакт байт-у-байт
запису мутації), `headMatches: true` — і, якщо названо рев'юваний коміт,
щоб записаний head збігався з ним.

Коди виходу: 0 — усі свідки мають свідчення; 1 — відмова (немає свідчення,
виживша мутація, чужий свідок, застарілий head, нечитаний запис); 2 —
перевірити не вдалося (інструмент не запускається, запис не розібрати,
джерело недоступне). Відмова — це вердикт; невідомість ніколи не PASS.

Env: MUTATION_EVIDENCE_MUTATE — шлях до `mutate.sh` (типово `scripts/mutate.sh`
відносно кореня).
"""

from __future__ import annotations

import argparse
import json
import os
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


def mutate_path(root: Path) -> Path:
    raw = os.environ.get("MUTATION_EVIDENCE_MUTATE")
    if raw:
        candidate = Path(raw)
        if not candidate.is_absolute():
            candidate = root / candidate
        return candidate
    return root / "scripts" / "mutate.sh"


class CannotVerify(Exception):
    """Перевірити не вдалося — ніколи не PASS, ніколи не відмова."""


def _run_status(mutate: Path, witness: str, root: Path) -> dict:
    try:
        completed = subprocess.run(
            [str(mutate), "status", "--class", witness],
            check=False,
            capture_output=True,
            text=True,
            cwd=str(root),
        )
    except OSError as error:
        raise CannotVerify(f"не вдалося запустити {mutate}: {error}") from error
    if completed.returncode != 0:
        detail = (completed.stderr or completed.stdout).strip().splitlines()
        reason = detail[-1] if detail else f"exit {completed.returncode}"
        raise CannotVerify(f"mutate.sh status {witness} → {reason}")
    try:
        parsed = json.loads(completed.stdout)
    except (ValueError, TypeError) as error:
        raise CannotVerify(f"mutate.sh status {witness}: відповідь не JSON") from error
    if not isinstance(parsed, dict):
        raise CannotVerify(f"mutate.sh status {witness}: неочікувана відповідь")
    return parsed


def _recorded_head(data: dict) -> str | None:
    newest = data.get("newestRun")
    if isinstance(newest, dict):
        value = newest.get("head")
        if value:
            return str(value)
    value = data.get("runHead")
    return str(value) if value else None


def _outcome(data: dict) -> str | None:
    newest = data.get("newestRun")
    if isinstance(newest, dict):
        value = newest.get("outcome")
        if value:
            return str(value)
    return None


def check_one(data: dict, witness: str, reviewed_head: str | None) -> str | None:
    """Повертає текст відмови або None, якщо свідок має свідчення.

    Порядок: verdict (mutational) → outcome (killed) → headMatches → reviewed head.
    """
    recorded_class = data.get("class")
    newest = data.get("newestRun")
    if not recorded_class and isinstance(newest, dict):
        recorded_class = newest.get("class")
    if recorded_class and recorded_class != witness:
        return (
            f"FAIL  свідок {witness}: свідчення для іншого свідка "
            f"({recorded_class}), а не для {witness}"
        )
    verdict = data.get("verdict")
    if verdict != "mutational":
        return (
            f"FAIL  свідок {witness}: немає мутаційного свідчення "
            f"(verdict={verdict!r}, а мусить бути 'mutational')"
        )
    outcome = _outcome(data)
    if outcome != "killed":
        return (
            f"FAIL  свідок {witness}: мутація не вбита "
            f"(outcome={outcome!r}, а мусить бути 'killed')"
        )
    if data.get("headMatches") is not True:
        recorded = _recorded_head(data)
        worktree = data.get("worktreeHead")
        return (
            f"FAIL  свідок {witness}: записаний head {str(recorded)[:12]} не збігається "
            f"з робочим деревом {str(worktree)[:12]} — свідчення застаріле"
        )
    if reviewed_head is not None:
        recorded = _recorded_head(data)
        if recorded != reviewed_head:
            return (
                f"FAIL  свідок {witness}: записаний head {str(recorded)[:12]} ≠ "
                f"рев'юваний {reviewed_head[:12]}"
            )
    return None


def check(root: Path, witnesses: list[str], mutate: Path,
         reviewed_head: str | None = None) -> tuple[int, list[str]]:
    if not witnesses:
        return 2, ["FAIL  жодного свідка не названо — перевіряти нічого"]
    if not mutate.is_file():
        return 2, [f"FAIL  mutate.sh не знайдено: {mutate}"]
    refusals: list[str] = []
    blocked: list[str] = []
    admitted: list[str] = []
    for witness in witnesses:
        try:
            data = _run_status(mutate, witness, root)
        except CannotVerify as error:
            blocked.append(f"FAIL  перевірити свідка {witness} не вдалося: {error}")
            continue
        reason = check_one(data, witness, reviewed_head)
        if reason is None:
            admitted.append(witness)
        else:
            refusals.append(reason)
    lines: list[str] = []
    for witness in admitted:
        lines.append(f"PASS  свідок {witness}: killed/mutational/headMatches")
    for reason in refusals:
        lines.append(reason)
    for reason in blocked:
        lines.append(reason)
    if blocked:
        return 2, lines
    if refusals:
        return 1, lines
    return 0, lines


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--root", type=Path, default=ROOT)
    parser.add_argument("--mutate", type=Path, default=None)
    parser.add_argument("--reviewed-head", default=None)
    parser.add_argument("--witness", action="append", default=[])
    arguments = parser.parse_args(argv)
    root = arguments.root.resolve()
    mutate = arguments.mutate.resolve() if arguments.mutate else mutate_path(root)
    code, lines = check(root, arguments.witness, mutate, arguments.reviewed_head)
    stream = sys.stderr if code else sys.stdout
    for line in lines:
        print(line, file=(sys.stderr if line.startswith("FAIL") else sys.stdout))
    return code


if __name__ == "__main__":
    raise SystemExit(main())
