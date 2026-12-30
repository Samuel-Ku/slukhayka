#!/usr/bin/env python3
"""Версія QA-збірки: штамп і читання — один формат, два адаптери.

Навіщо. Версію QA-збірки пише ОДИН адаптер і читає ДРУГИЙ: `qa-apk.sh`
штампує `app/build.gradle.kts` у копії дерева (номер над найвищим
`origin/release*`, назва `<версія main>+main.<sha>`), а `manual-qa.py` читає її
з телефона (`dumpsys package`) і ставить у звіт і кожен баг. До цього формат
жив у here-doc однієї оболонки й у регексах іншого скрипта, а збігалися вони
лише тому, що людина порівняла два рядки очима: звіт міг назвати збірку, якої
на телефоні немає.

Що тут: `stamp` (текст Gradle → `Version` і переписаний текст), `read`
(текст `dumpsys` → `Version` або `None`), `format` (`Version` → один рядок).
Формат — один, і саме він є інтерфейсом: `"<name> (<code>)"`; `stamp` і `read`
стоять обабіч нього, і жоден не знає регексу іншого.

Межа названа: `read` вірить тому, що надрукував телефон, і не питає, чи
збірка справді з `main` — для цього є `head_sha` у звіті, а не версія. Коли
`code` у тексті немає, `Version.text()` називає тільки назву: «код невідомий» —
це відсутність, а не нуль.
"""

from __future__ import annotations

import argparse
import dataclasses
import os
import re
import shutil
import subprocess
import sys
from pathlib import Path

# Gradle: рядок мусить початися з відступу й `versionCode`, як у
# `app/build.gradle.kts`; дужки навколо — щоб `versionCodeName` не збігся.
CODE = re.compile(r"^[ \t]*versionCode = (\d+)", re.MULTILINE)
NAME = re.compile(r'^[ \t]*versionName = "([^"]+)"', re.MULTILINE)

# `dumpsys package`: `versionName=…` і `versionCode=…` у тому самому рядку
# пакета; регекс — той самий, що був у `manual-qa.py`, і тепер він тут один.
DUMPSYS_NAME = re.compile(r"versionName=(\S+)")
DUMPSYS_CODE = re.compile(r"versionCode=(\d+)")

STAMP_SUFFIX = "+main.%s"


@dataclasses.dataclass(frozen=True)
class Version:
    """Назва й номер збірки — те, що друкує і штамп, і телефон."""

    name: str
    code: int | None = None

    def text(self) -> str:
        """Один рядок: `1.4.2+main.aecd80c2 (36)`; без номера — тільки назва."""
        if self.code is None:
            return self.name
        return "%s (%s)" % (self.name, self.code)


def format(version: Version | None) -> str:
    """Версія одним рядком; немає версії — `невідома`, а не порожній рядок."""
    return version.text() if version else "невідома"


def read(text: str) -> Version | None:
    """Версія з `dumpsys package`; немає ні назви, ні номера — `None`."""
    name = DUMPSYS_NAME.search(text)
    code = DUMPSYS_CODE.search(text)
    if name is None and code is None:
        return None
    return Version(
        name=name.group(1) if name else "?",
        code=int(code.group(1)) if code else None,
    )


def stamp(text: str, sha: str, floor: int = 0) -> tuple[Version, str]:
    """Штамп QA: номер над найвищим release, назва `<main>+main.<sha>`.

    `floor` — найвищий `versionCode` у `origin/release*`: `install -r` відмовляє
    збірці, чий номер нижчий за встановлену релізну. Це штамп QA, не версія
    релізу, тому назва несе `+main.<sha>`.
    """
    code = CODE.search(text)
    name = NAME.search(text)
    if code is None or name is None:
        raise ValueError("немає versionCode/versionName у тексті")
    stamp_code = max(int(code.group(1)), floor + 1)
    stamp_name = name.group(1) + STAMP_SUFFIX % sha
    text = CODE.sub("versionCode = %d" % stamp_code, text, count=1)
    text = NAME.sub('versionName = "%s"' % stamp_name, text, count=1)
    return Version(stamp_name, stamp_code), text


def stamp_file(path: Path, sha: str, floor: int = 0) -> Version:
    """Той самий штамп для файлу: читає, переписує, повертає версію."""
    version, text = stamp(path.read_text(encoding="utf-8"), sha, floor)
    path.write_text(text, encoding="utf-8")
    return version


RELEASE_PACKAGE = "com.slukhayka.audiobooks"


def apk_version(path: Path) -> Version:
    """Read the embedded manifest before trusting a filename or build stamp."""
    tool = shutil.which("aapt2") or shutil.which("aapt")
    if not tool:
        sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
        candidates = sorted((Path(sdk) / "build-tools").glob("*/aapt2")) if sdk else []
        if not candidates:
            raise ValueError("немає aapt2 або aapt")
        tool = str(candidates[-1])
    result = subprocess.run([tool, "dump", "badging", str(path)], capture_output=True, text=True)
    package = next((line for line in result.stdout.splitlines() if line.startswith("package: ")), "")
    fields = dict(re.findall(r"(\w+)='([^']*)'", package))
    if result.returncode or fields.get("name") != RELEASE_PACKAGE:
        raise ValueError("APK не належить пакету " + RELEASE_PACKAGE)
    if not fields.get("versionName") or not fields.get("versionCode", "").isdigit():
        raise ValueError("немає versionName/versionCode в APK")
    return Version(fields["versionName"], int(fields["versionCode"]))


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter,
    )
    commands = parser.add_subparsers(dest="command", required=True)

    stamping = commands.add_parser("stamp", help="штампувати копію дерева")
    stamping.add_argument("--checkout", type=Path, required=True,
                          help="корінь копії (типово — робоче дерево QA)")
    stamping.add_argument("--sha", required=True, help="короткий sha збірки")
    stamping.add_argument("--floor", type=int, default=0,
                          help="найвищий versionCode у origin/release*")

    checking = commands.add_parser("verify-apk", help="звірити пакет і штамп APK")
    checking.add_argument("--path", type=Path, required=True)
    checking.add_argument("--name", required=True)
    checking.add_argument("--code", type=int, required=True)

    reading = commands.add_parser("read", help="прочитати версію з dumpsys")
    reading.add_argument("--path", type=Path, required=True,
                         help="файл із `dumpsys package`")

    printing = commands.add_parser("format", help="версію одним рядком")
    printing.add_argument("--name", required=True)
    printing.add_argument("--code", type=int, default=None)

    args = parser.parse_args(argv)
    if args.command == "verify-apk":
        try:
            actual = apk_version(args.path)
            if actual != Version(args.name, args.code):
                raise ValueError("інша версія APK — " + actual.text())
        except (OSError, ValueError) as error:
            print("qa_version: %s — %s" % (args.path, error), file=sys.stderr)
            return 2
        return 0
    if args.command == "stamp":
        path = args.checkout / "app" / "build.gradle.kts"
        try:
            version = stamp_file(path, args.sha, args.floor)
        except (OSError, ValueError) as error:
            print("qa_version: %s — %s" % (path, error), file=sys.stderr)
            return 2
        # Той самий порядок, що читав here-doc оболонки: спершу номер, потім назва.
        print("%s %s" % (version.code, version.name))
        return 0
    if args.command == "read":
        try:
            version = read(args.path.read_text(encoding="utf-8"))
        except OSError as error:
            print("qa_version: %s — %s" % (args.path, error), file=sys.stderr)
            return 2
        if version is None:
            print("qa_version: у %s немає versionName/versionCode" % args.path,
                  file=sys.stderr)
            return 2
        print("%s %s" % (version.code if version.code is not None else "?", version.name))
        return 0
    print(format(Version(args.name, args.code)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
