#!/usr/bin/env python3
"""Гілка не має права повторити рядок, який `main` уже змінив (#1885).

Навіщо. PR #1970 ніс `find="«будь-який збіг-дерево» — 144"` у реєстрі
сторожів, тимчасом як `origin/main` (коміт `001c31df`) перемірив той рядок на
`149`. Рядок прийшов із власного коміта гілки (`5fca996b` «шість правок ретро»),
який узяв стару копію файлу. Огляд читає диф гілки проти бази: `−149 +144` там
є, але в дифі на 52 файли його ніхто не шукає, і `Review gate` його не
називає. За 4 хв 57 с це знайшов `Script unit tests` — і сказав «`find`
трапляється 0 раз(и), а мусить рівно раз — код, на який писався запис,
змінився», тобто прочитав це як «код зрушив», а не як «гілка повторила старе».
Питання «який рядок гілки `main` уже змінив» коштує одного читання, і воно тут.

Що це знахідка. У парі `−X +Y` з дифу (різняться лише цифри — форма рядка та
сама) `Y` — рядок, який база МАЛА раніше: його називає історія `git log -S`,
тобто гілка повторює те, що `main` уже змінив. `Y`, якого історія бази не
знає, — власне нове число гілки (нова версія, новий `versionCode`), і це не
знахідка: `main` такого рядка ніколи не мав.

Межа названа: аудит бачить лише рядки, у яких різняться ТІЛЬКИ цифри (рядок,
переписаний разом із текстом, він не бачить), і порівнює рядок за точним
вмістом (`git log -S` шукає підрядок), тож копія, у якій одночасно з числом
зсунулися відступ чи слово, лишається невидимою. Він читає КОМІТ (`HEAD`), а
не робоче дерево: незакомічену правку він не бачить, і це навмисно — питання
«що вже в коміті» ставиться перед `git push`. Він не знає, навмисне гілка
взяла старе число: він називає пару, а не вирок, — тому його вивід читають, а
не глушать.

Коди виходу: 0 — жоден рядок гілки не повторює минулого `main`; 1 — є
знахідки; 2 — базу не прочитати (невідомість, а не «чисто»).
"""

from __future__ import annotations

import argparse
import dataclasses
import json
import re
import subprocess
import sys
from pathlib import Path

BASE = "origin/main"

# Рядок із цифрами, заміненими на `#`: дві такі форми з однаковим текстом —
# це той самий рядок з іншим числом.
DIGITS = re.compile(r"\d+")

# Заголовок хунку: `@@ -a,b +c,d @@`. З `-U0` контексту немає, тож у хунку
# `−`-блок іде перед `+`-блоком, і пари збігаються за порядком.
HUNK = re.compile(r"^@@ -\d+(?:,\d+)? \+(\d+)(?:,\d+)? @@")


class AuditError(Exception):
    """Те, що прочитати не вдалося. Невідомість, а не «чисто»."""


def git(root: Path, *args: str) -> str:
    """Вивід `git` або `AuditError`: порожній вивід замість відмови — не факт."""
    try:
        result = subprocess.run(
            ["git", *args], cwd=str(root), capture_output=True, text=True, check=False,
        )
    except OSError as error:
        raise AuditError("git %s: %s" % (" ".join(args), error)) from error
    if result.returncode != 0:
        lines = result.stderr.strip().splitlines()
        raise AuditError("git %s: %s" % (" ".join(args), lines[-1] if lines else "?"))
    return result.stdout


def shape(line: str) -> str:
    """Рядок із цифрами, заміненими на `#`."""
    return DIGITS.sub("#", line)


def numbers(line: str) -> str:
    """Цифри рядка — те, що в цій парі й різниться."""
    return ",".join(DIGITS.findall(line))


@dataclasses.dataclass(frozen=True)
class Finding:
    """Рядок `main`, який гілка повторила: пара з дифу й місце в гілці."""

    file: str
    line: int
    was: str
    now: str

    def text(self) -> str:
        return ("%s:%d — main каже «%s», гілка — «%s»\n"
                "      − %s\n"
                "      + %s"
                % (self.file, self.line, numbers(self.was), numbers(self.now),
                   self.was.rstrip(), self.now.rstrip()))

    def record(self) -> dict:
        return {"file": self.file, "line": self.line,
                "main": numbers(self.was), "branch": numbers(self.now)}


def parse(diff: str) -> list[tuple[str, int, str, str]]:
    """Пари (файл, рядок у гілці, рядок бази, рядок гілки) із дифу `‑U0`."""
    pairs: list[tuple[str, int, str, str]] = []
    file = ""
    line = 0
    old: list[str] = []
    new: list[str] = []
    for text in diff.splitlines():
        if text.startswith("diff --git ") or text.startswith("+++ "):
            flush(pairs, file, line, old, new)
            old, new = [], []
            name = text[4:].strip() if text.startswith("+++ ") else ""
            file = name[2:] if name.startswith("b/") else ""
            continue
        if text.startswith("--- "):
            continue
        match = HUNK.match(text)
        if match:
            flush(pairs, file, line, old, new)
            old, new = [], []
            line = int(match.group(1))
            continue
        if text.startswith("-"):
            old.append(text[1:])
        elif text.startswith("+"):
            new.append(text[1:])
    flush(pairs, file, line, old, new)
    return pairs


def flush(pairs, file, line, old, new) -> None:
    """Додати пари одного хунку: `−`-блок і `+`-блок по порядку."""
    if not file:
        return
    for index, start in enumerate(new):
        if index >= len(old):
            break
        pairs.append((file, line + index, old[index], start))


def history_keeps(root: Path, base: str, file: str, line: str) -> bool:
    """Чи цей рядок був у ІСТОРІЇ бази: `git log -S` шукає його за вмістом."""
    return bool(git(root, "log", "--format=%H", "-S", line, base, "--", file).strip())


def audit(root: Path, base: str = BASE) -> list[Finding]:
    """Знайти рядки гілки, які повторюють те, що `main` уже змінив."""
    diff = git(root, "diff", "-U0", base, "HEAD")
    findings: list[Finding] = []
    seen: dict[tuple[str, str], bool] = {}
    for file, line, was, now in parse(diff):
        if shape(was) != shape(now):
            continue
        if not numbers(was) or numbers(was) == numbers(now):
            continue
        key = (file, now)
        if key not in seen:
            seen[key] = history_keeps(root, base, file, now)
        if seen[key]:
            findings.append(Finding(file, line, was, now))
    return findings


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter,
    )
    parser.add_argument("--base", default=BASE,
                        help="база, з якою звіряється гілка (типово — origin/main)")
    parser.add_argument("--root", type=Path, default=Path("."),
                        help="корінь дерева (типово — поточний каталог)")
    parser.add_argument("--json", action="store_true", help="знахідки одним JSON")
    parser.add_argument("-q", "--quiet", action="store_true",
                        help="лише код виходу, без виводу")
    args = parser.parse_args(argv)
    try:
        findings = audit(args.root, args.base)
    except AuditError as error:
        print("merge-audit: %s — базу не прочитати, звіряти нічого" % error,
              file=sys.stderr)
        return 2
    if args.json:
        print(json.dumps({"findings": [finding.record() for finding in findings]},
                         ensure_ascii=False, indent=2))
    elif not args.quiet:
        if findings:
            print("%d знахідка(и): гілка повторює рядок, який %s уже змінив"
                  % (len(findings), args.base))
            for finding in findings:
                print(finding.text())
        else:
            print("0 знахідок: жоден рядок гілки не повторює минулого %s"
                  % args.base)
    return 1 if findings else 0


if __name__ == "__main__":
    sys.exit(main())
