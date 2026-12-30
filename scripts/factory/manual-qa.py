#!/usr/bin/env python3
"""Ручний QA на телефоні: очі й руки агента, а не вердикт.

Навіщо. Машинні гейти (партиції, Roborazzi, CI) доводять, що код робить те, що
в ньому написано. Вони не доводять, що оновлення поверх release не знесло дані,
що кожен екран відкривається на живому телефоні й що жодна функція не зламана
без тесту. Це ручний гейт: людина або агент ставить найактуальнішу збірку й
проходить КОЖЕН пункт каталогу (`manual-qa-scenarios.json`). Інструмент дає
йому очі (знімок екрана, дерево UI, logcat), руки (тап по тексту) і звіт, який
projects-manager перетворює на тікети.

Чого він не робить: він не судить. `pass`/`fail` ставить агент, який бачив
екран; інструмент лише збирає доказ. Він не чіпає debug-пакет мейнтейнера
(`com.slukhayka.audiobooks.debug` — інший ключ, інші дані) і не робить `pm
clear`: гейт оновлює поверх release, щоб шлях оновлення був чесним.

Виклик:
    manual-qa.py devices
    manual-qa.py install [--apk PATH]
    manual-qa.py catalogue
    manual-qa.py open [--activity .MainActivity]
    manual-qa.py back
    manual-qa.py swipe --x1 N --y1 N --x2 N --y2 N [--ms N]
    manual-qa.py snapshot --out DIR [--label TEXT]
    manual-qa.py tap --text TEXT
    manual-qa.py type --text TEXT
    manual-qa.py report --results PATH --out DIR

Коди виходу: 0 — усе, що просили, зроблено; 1 — відмова пристрою або вердикт
(немає телефону, збірка не стала, у звіті є `fail`); 2 — перевірити не вдалося
(немає adb, не той аргумент, немає каталогу).

Оточення: MANUAL_QA_ADB (типово `adb`), MANUAL_QA_SERIAL (типово єдиний
пристрій), MANUAL_QA_PACKAGE (типово release-пакет).

Версія. `devices`, `install` і кожен `snapshot` називають версію з пакета
(`versionName` + `versionCode`), а `report` ставить її в шапку й кожному багу:
release-лінія і `main` розходяться номерами (виміряно 2026-12-05: `main` — 30,
`release/1.6.2` — 35), тож баг без версії не знає, проти чого його
відтворювати. Коли `main` має менший `versionCode` за release на телефоні,
`install` повторює `-r -d` і каже `"downgrade": true`.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import subprocess
import sys
from datetime import datetime, timezone
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import qa_version  # noqa: E402


ROOT = Path(__file__).resolve().parents[2]
SCENARIOS = Path(__file__).with_name("manual-qa-scenarios.json")
APK_ROOT = Path("app/build/outputs/apk")
DEFAULT_PACKAGE = qa_version.RELEASE_PACKAGE
DEBUG_PACKAGE = DEFAULT_PACKAGE + ".debug"
ADB = os.environ.get("MANUAL_QA_ADB", "adb")
BOUNDS = re.compile(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"')
NODE = re.compile(r"<node\b[^>]*>")


class Refusal(Exception):
    """Пристрій відмовив — це вердикт, а не невідомість."""


class CannotVerify(Exception):
    """Перевірити не вдалося — це не вердикт."""


def run(arguments: list[str], *, binary: bool = False) -> bytes:
    try:
        result = subprocess.run(
            [ADB, *arguments], check=False, capture_output=True,
            text=not binary,
        )
    except OSError as error:
        raise CannotVerify("adb не запустився: %s" % error)
    if result.returncode != 0:
        detail = (result.stderr or result.stdout or "").strip()
        raise CannotVerify("adb %s: %s" % (" ".join(arguments), detail))
    return result.stdout if binary else result.stdout.strip()


def serial() -> str:
    devices = phones()
    wanted = os.environ.get("MANUAL_QA_SERIAL")
    if wanted:
        if wanted not in devices:
            raise Refusal("пристрою %s немає серед підключених: %s"
                          % (wanted, ", ".join(devices) or "жодного"))
        return wanted
    if not devices:
        raise Refusal("немає підключеного телефону: `adb devices -l` порожній")
    if len(devices) > 1:
        raise Refusal("підключено %d пристроїв (%s): назви один через "
                      "MANUAL_QA_SERIAL" % (len(devices), ", ".join(devices)))
    return devices[0]


def phones() -> list[str]:
    lines = run(["devices", "-l"]).splitlines()
    result = []
    for line in lines[1:]:
        parts = line.split()
        if len(parts) >= 2 and parts[1] == "device":
            result.append(parts[0])
    return result


def device(arguments: list[str], *, binary: bool = False) -> str | bytes:
    return run(["-s", serial(), *arguments], binary=binary)


def package() -> str:
    return os.environ.get("MANUAL_QA_PACKAGE", DEFAULT_PACKAGE)


def stdout(text: str) -> None:
    sys.stdout.write(text + "\n")


def command_devices() -> int:
    found = phones()
    app = None
    if found:
        try:
            app = app_version()
        except (Refusal, CannotVerify):
            app = None
    stdout(json.dumps({"devices": found, "app": app}, ensure_ascii=False))
    if not found:
        raise Refusal("немає підключеного телефону")
    if len(found) > 1:
        raise Refusal("підключено %d пристроїв" % len(found))
    return 0


def newest_apk(root: Path = ROOT) -> Path:
    # Справжня тека — `apk/<variant>/<file>.apk` (виміряно 2026-12-05:
    # `apk/release/app-release.apk` і `apk/debug/app-debug.apk`); три рівні
    # дали б лише `androidTest/debug/*-androidTest.apk`, який відсіюється.
    apks = sorted(
        (path for path in (root / APK_ROOT).glob("release/*.apk")
         if not path.name.endswith("-androidTest.apk")),
        key=lambda path: path.stat().st_mtime,
        reverse=True,
    )
    if not apks:
        raise CannotVerify("немає APK під %s: збери кандидата"
                           % (root / APK_ROOT))
    return apks[0]


def install_apk(apk: Path, *, downgrade: bool = False) -> str:
    """`adb install` не кидає виняток на відмові: відмова — вердикт, не невідомість."""
    arguments = [ADB, "-s", serial(), "install", "-r"]
    if downgrade:
        arguments.append("-d")
    arguments.append(str(apk))
    try:
        result = subprocess.run(arguments, check=False, capture_output=True,
                                text=True)
    except OSError as error:
        raise CannotVerify("adb не запустився: %s" % error)
    return (result.stdout + result.stderr).strip()


def command_install(arguments) -> int:
    apk = Path(arguments.apk).resolve() if arguments.apk else newest_apk()
    if not apk.is_file():
        raise CannotVerify("немає APK: %s" % apk)
    if package() != DEFAULT_PACKAGE:
        raise Refusal("встановлення дозволене лише для " + DEFAULT_PACKAGE)
    try:
        qa_version.apk_version(apk)
    except (OSError, ValueError) as error:
        raise CannotVerify(str(error)) from error
    digest = hashlib.sha256(apk.read_bytes()).hexdigest()
    state = apk.stat()
    result = install_apk(apk)
    # Найновіший main може мати менший versionCode за release на телефоні
    # (виміряно 2026-12-05: origin/main — 30, origin/release/1.6.2 — 35).
    # `install -r` тоді відмовляє `INSTALL_FAILED_VERSION_DOWNGRADE`, і чесний
    # шлях — `-r -d`: новіший код стає поверх, а звіт називає версію з APK.
    downgrade = "INSTALL_FAILED_VERSION_DOWNGRADE" in result
    if downgrade:
        result = install_apk(apk, downgrade=True)
    installed = "Success" in result
    stdout(json.dumps({
        "apk": str(apk),
        "sha256": digest,
        "bytes": state.st_size,
        "mtime": datetime.fromtimestamp(state.st_mtime, timezone.utc).isoformat(),
        "serial": serial(),
        "installed": installed,
        "downgrade": downgrade,
        "version": app_version() if installed else None,
        "adb": result,
    }, ensure_ascii=False))
    if not installed:
        raise Refusal("APK не став: %s" % result)
    return 0


def scenarios() -> list[dict]:
    try:
        return json.loads(SCENARIOS.read_text(encoding="utf-8"))["scenarios"]
    except (OSError, json.JSONDecodeError, KeyError) as error:
        raise CannotVerify("каталог %s не прочитано: %s" % (SCENARIOS, error))


def command_catalogue() -> int:
    stdout(json.dumps({"scenarios": scenarios()}, ensure_ascii=False, indent=2))
    return 0


def app_version() -> dict | None:
    """`versionName` і `versionCode` пакета з `dumpsys package` — без `aapt`.

    Формат версії — `qa_version`: той самий, яким `qa-apk.sh` штампує збірку,
    тож звіт називає ту версію, що на телефоні, а не свою копію регексу.
    """
    try:
        text = str(device(["shell", "dumpsys", "package", package()]))
    except CannotVerify:
        return None
    version = qa_version.read(text)
    if version is None:
        return None
    return {
        "package": package(),
        "versionName": version.name,
        "versionCode": version.code,
    }


def format_version(version: dict | None) -> str:
    """Версія одним рядком: `1.4.2 (30)` — або `невідома`."""
    if not version:
        return qa_version.format(None)
    return qa_version.format(qa_version.Version(
        name=version.get("versionName") or "?",
        code=version.get("versionCode"),
    ))


def network_state() -> dict:
    """Стан мережі телефона: «книжка не грає» без мережі — стан, а не баг.

    Виміряно 2026-12-05: Wi-Fi був вимкнений, VPN Tailscale — без базової
    мережі, `ping` — unreachable; знімок того екрана виглядав як «немає
    обкладинки» і «не грає», і це майже стало тікетом. Тому знімок штампує
    мережу: вердикт бачить її, а не здогадується.
    """
    state = {"activeDefaultNetwork": None, "wifi": None}
    try:
        text = str(device(["shell", "dumpsys", "connectivity"]))
    except CannotVerify:
        return state
    match = re.search(r"Active default network: (\S+)", text)
    if match:
        state["activeDefaultNetwork"] = match.group(1)
    try:
        text = str(device(["shell", "dumpsys", "wifi"]))
    except CannotVerify:
        return state
    match = re.search(r"Wi-Fi is (\w+)", text)
    if match:
        state["wifi"] = match.group(1)
    return state


def format_network(network: dict | None) -> str:
    """Мережа одним рядком: `є (103)` — або `немає`."""
    if not network:
        return "невідома"
    active = network.get("activeDefaultNetwork")
    wifi = network.get("wifi")
    if active and active != "none":
        return "є (%s)" % active
    if wifi == "enabled" and not active:
        return "без базової мережі (Wi-Fi увімкнено)"
    return "немає"


def command_snapshot(arguments) -> int:
    out = Path(arguments.out).resolve()
    out.mkdir(parents=True, exist_ok=True)
    label = arguments.label or "snapshot"
    screen = out / ("%s.png" % label)
    screen.write_bytes(device(["exec-out", "screencap", "-p"], binary=True))

    device(["shell", "uiautomator", "dump", "/sdcard/manual-qa-ui.xml"])
    tree = str(device(["exec-out", "cat", "/sdcard/manual-qa-ui.xml"]))
    (out / ("%s.ui.xml" % label)).write_text(tree, encoding="utf-8")

    log = str(device(["logcat", "-d", "-t", "400"]))
    (out / ("%s.logcat.txt" % label)).write_text(log, encoding="utf-8")
    crashes = [line for line in log.splitlines() if "FATAL EXCEPTION" in line]

    record = {
        "label": label,
        "serial": serial(),
        "package": package(),
        "version": app_version(),
        "network": network_state(),
        "at": datetime.now(timezone.utc).isoformat(),
        "files": {
            "screen": screen.name,
            "ui": "%s.ui.xml" % label,
            "logcat": "%s.logcat.txt" % label,
        },
        "nodes": len(NODE.findall(tree)),
        "crashes": len(crashes),
    }
    (out / ("%s.json" % label)).write_text(
        json.dumps(record, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    stdout(json.dumps(record, ensure_ascii=False))
    if crashes:
        raise Refusal("у logcat є FATAL EXCEPTION — це баг, а не знімок")
    return 0


def command_open(arguments) -> int:
    """Відкрити застосунок начисто: force-stop, потім `am start -W`."""
    device(["shell", "am", "force-stop", package()])
    result = str(device(["shell", "am", "start", "-W", "-n",
                         package() + "/" + arguments.activity]))
    if "Error" in result or "Exception" in result:
        raise Refusal("застосунок не відкрився: %s" % result)
    stdout(result)
    return 0


def command_back() -> int:
    device(["shell", "input", "keyevent", "KEYCODE_BACK"])
    return 0


def command_swipe(arguments) -> int:
    """Свайп по екрану: від (x1, y1) до (x2, y2), за `--ms` мілісекунд."""
    device(["shell", "input", "swipe", str(arguments.x1), str(arguments.y1),
            str(arguments.x2), str(arguments.y2), str(arguments.ms)])
    stdout(json.dumps({"from": [arguments.x1, arguments.y1],
                       "to": [arguments.x2, arguments.y2],
                       "ms": arguments.ms}))
    return 0


def command_type(arguments) -> int:
    """Друкує текст у поле, яке має фокус: `input text` бере лише ASCII."""
    text = arguments.text.strip()
    if not text:
        raise CannotVerify("порожній --text: друкувати нічого")
    if not text.isascii():
        raise CannotVerify("«%s» не ASCII: `input text` не друкує кирилицю"
                           % text)
    device(["shell", "input", "text", text.replace(" ", "%s")])
    stdout(json.dumps({"text": text}, ensure_ascii=False))
    return 0


def command_tap(arguments) -> int:
    wanted = arguments.text.strip().casefold()
    if not wanted:
        raise CannotVerify("порожній --text: тап по нічому — не тап")
    device(["shell", "uiautomator", "dump", "/sdcard/manual-qa-ui.xml"])
    tree = str(device(["exec-out", "cat", "/sdcard/manual-qa-ui.xml"]))
    # Точний збіг — перший; далі початок, далі входження. Рядок полиці має
    # content-desc «Доктор Сон, Стівен Кінг», тож точного «Доктор Сон» немає, і
    # тап по ньому мовчки не робився (виміряно 2026-12-05).
    ranked = []
    for node in NODE.findall(tree):
        fields = dict(re.findall(r'(\S+)="([^"]*)"', node))
        for label in (fields.get("text", "").strip(),
                      fields.get("content-desc", "").strip()):
            folded = label.casefold()
            if not folded:
                continue
            if folded == wanted:
                rank = 0
            elif folded.startswith(wanted):
                rank = 1
            elif wanted in folded:
                rank = 2
            else:
                continue
            ranked.append((rank, node, fields, label))
    ranked.sort(key=lambda entry: entry[0])
    for _, node, fields, label in ranked:
        match = BOUNDS.search(node)
        if match is None:
            continue
        left, top, right, bottom = (int(value) for value in match.groups())
        x, y = (left + right) // 2, (top + bottom) // 2
        device(["shell", "input", "tap", str(x), str(y)])
        stdout(json.dumps({
            "text": fields.get("text", ""), "contentDescription": fields.get("content-desc", ""),
            "matched": label, "x": x, "y": y,
        }, ensure_ascii=False))
        return 0
    raise Refusal("на екрані немає «%s»: тап не зроблено" % arguments.text)


def known_scenarios() -> dict[str, dict]:
    return {scenario["id"]: scenario for scenario in scenarios()}


def command_report(arguments) -> int:
    results = Path(arguments.results).resolve()
    try:
        entries = json.loads(results.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as error:
        raise CannotVerify("результати %s не прочитано: %s" % (results, error))
    if not isinstance(entries, list):
        raise CannotVerify("результати мусять бути списком пунктів")
    catalogue = known_scenarios()
    out = Path(arguments.out).resolve()
    out.mkdir(parents=True, exist_ok=True)

    bugs, unknown = [], []
    live = None
    for entry in entries:
        if not isinstance(entry, dict) or "id" not in entry:
            raise CannotVerify("пункт без id: %r" % (entry,))
        scenario = catalogue.get(entry["id"])
        if scenario is None:
            unknown.append(entry["id"])
            continue
        verdict = entry.get("verdict")
        if verdict not in ("pass", "fail", "blocked"):
            raise CannotVerify("пункт %s: verdict мусить бути pass|fail|blocked, "
                               "а не %r" % (entry["id"], verdict))
        if verdict != "fail":
            continue
        if live is None:
            # Знімок штампує версію; коли пункт її не несе, назви ту, що зараз
            # на телефоні, — баг без версії не знає, проти чого його відтворювати.
            live = app_version() or {}
        bugs.append({
            "id": scenario["id"],
            "title": scenario["title"],
            "screen": scenario["screen"],
            "version": entry.get("version") or live or None,
            "network": entry.get("network"),
            "steps": scenario.get("steps", []),
            "expected": entry.get("expected", scenario.get("expected", "")),
            "actual": entry.get("actual", ""),
            "evidence": entry.get("evidence", []),
        })

    (out / "bugs.json").write_text(
        json.dumps({"bugs": bugs}, ensure_ascii=False, indent=2) + "\n",
        encoding="utf-8")
    versions = sorted({format_version(bug["version"]) for bug in bugs
                       if bug["version"]})
    lines = ["# Ручний QA: звіт", "",
             "Пунктів: %d, багів: %d, невідомих: %d"
             % (len(entries), len(bugs), len(unknown)), ""]
    if versions:
        lines += ["Збірка: %s" % ", ".join(versions), ""]
    for bug in bugs:
        lines += ["## %s — %s" % (bug["id"], bug["title"]),
                  "", "Екран: %s" % bug["screen"],
                  "Версія: %s" % format_version(bug["version"])]
        if bug.get("network"):
            lines += ["Мережа: %s" % format_network(bug["network"])]
        lines += [""]
        if bug["steps"]:
            lines += ["Кроки:"] + ["- %s" % step for step in bug["steps"]] + [""]
        lines += ["Очікувано: %s" % (bug["expected"] or "—"),
                  "", "Фактично: %s" % (bug["actual"] or "—"), ""]
        if bug["evidence"]:
            lines += ["Доказ: %s" % ", ".join(bug["evidence"]), ""]
    (out / "report.md").write_text("\n".join(lines) + "\n", encoding="utf-8")

    stdout(json.dumps({"bugs": len(bugs), "unknown": unknown,
                       "versions": versions,
                       "report": str(out / "report.md"),
                       "file": str(out / "bugs.json")}, ensure_ascii=False))
    if unknown:
        raise CannotVerify("пунктів немає в каталозі: %s" % ", ".join(unknown))
    if bugs:
        raise Refusal("у звіті %d баг(ів): тікети створює projects-manager"
                      % len(bugs))
    return 0


def parser() -> argparse.ArgumentParser:
    result = argparse.ArgumentParser(description=__doc__)
    commands = result.add_subparsers(dest="command", required=True)
    commands.add_parser("devices")
    install = commands.add_parser("install")
    install.add_argument("--apk", help="APK замість найновішого під %s" % APK_ROOT)
    commands.add_parser("catalogue")
    open_parser = commands.add_parser("open")
    open_parser.add_argument("--activity", default=".MainActivity")
    commands.add_parser("back")
    swipe = commands.add_parser("swipe")
    for name in ("x1", "y1", "x2", "y2", "ms"):
        swipe.add_argument("--" + name, type=int,
                           default=300 if name == "ms" else None,
                           required=name != "ms")
    snapshot = commands.add_parser("snapshot")
    snapshot.add_argument("--out", required=True)
    snapshot.add_argument("--label")
    tap = commands.add_parser("tap")
    tap.add_argument("--text", required=True)
    type_parser = commands.add_parser("type")
    type_parser.add_argument("--text", required=True)
    report = commands.add_parser("report")
    report.add_argument("--results", required=True)
    report.add_argument("--out", required=True)
    return result


def main() -> int:
    arguments = parser().parse_args()
    try:
        if arguments.command == "devices":
            return command_devices()
        if arguments.command == "catalogue":
            return command_catalogue()
        if arguments.command == "install":
            return command_install(arguments)
        if arguments.command == "open":
            return command_open(arguments)
        if arguments.command == "back":
            return command_back()
        if arguments.command == "swipe":
            return command_swipe(arguments)
        if arguments.command == "snapshot":
            return command_snapshot(arguments)
        if arguments.command == "tap":
            return command_tap(arguments)
        if arguments.command == "type":
            return command_type(arguments)
        return command_report(arguments)
    except Refusal as error:
        print("FAIL  %s" % error, file=sys.stderr)
        return 1
    except CannotVerify as error:
        print("UNKNOWN  %s" % error, file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
