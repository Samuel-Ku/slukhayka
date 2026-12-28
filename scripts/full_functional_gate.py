#!/usr/bin/env python3
"""Full-functional device gate: no release without confirmed user functionality.

A smoke pass ("it opens, tabs switch") never proved what the app claims:
books playable from *every* source, search working across *every* source.
This validator is the mechanical half of that promise. The human half is a
manual run on a dedicated physical device (docs/runbooks/full-functional-
device-gate.md) whose report is committed to the release lane.

    python3 scripts/full_functional_gate.py            # validate the committed report
    python3 scripts/full_functional_gate.py --apk app/build/outputs/renamed_apks/release/slukhayka-vX.apk
    python3 scripts/full_functional_gate.py --scaffold # print a fresh report skeleton

Exit codes: 0 = gate passes; 1 = gate does not pass (missing/stale/incomplete
report); 2 = cannot judge (checklist/sources unreadable or inconsistent).
"""

import argparse
import hashlib
import json
import re
import subprocess
import sys
from datetime import datetime
from pathlib import Path

REPO = Path(__file__).resolve().parents[1]
DEFAULT_CHECKLIST = REPO / "scripts" / "device_gate_checklist.json"
DEFAULT_SOURCES = REPO / "sources.json"
DEFAULT_REPORT = REPO / "docs" / "releases" / "full-functional-gate.json"

UNTESTED = "не прогнано"
VERDICTS = ("pass", "fail", "blocked")
SHA256 = re.compile(r"^[0-9a-f]{64}$")
COMMIT = re.compile(r"^[0-9a-f]{40}$")


class GateToolError(Exception):
    """Checklist/sources cannot be judged against (exit 2)."""


def load_json(path: Path, what: str):
    try:
        return json.loads(path.read_text("utf-8"))
    except (OSError, ValueError) as error:
        raise GateToolError(f"cannot read {what} ({path}): {error}") from error


def source_rows(document) -> list:
    rows = document.get("sources") if isinstance(document, dict) else None
    if not isinstance(rows, list) or not rows:
        raise GateToolError("sources.json has no sources list")
    return rows


def expected_item_ids(checklist, sources) -> list:
    """Item ids the checklist must declare, derived from sources.json.

    Every non-scam source needs a play item; every scam source needs a refusal
    item. A new source in sources.json without a checklist item (or a stale
    item for a removed source) is a repo inconsistency, not a pass.
    """
    items = checklist.get("items") if isinstance(checklist, dict) else None
    if not isinstance(items, list) or not items:
        raise GateToolError("checklist has no items list")
    declared = []
    for item in items:
        if not isinstance(item, dict) or not isinstance(item.get("id"), str):
            raise GateToolError("checklist item without a string id")
        declared.append(item["id"])
    if len(set(declared)) != len(declared):
        raise GateToolError("checklist declares an item id twice")
    expected = [item_id for item_id in declared if not item_id.startswith(("play-", "source-refused-"))]
    problems = []
    for row in source_rows(sources):
        source_id = row.get("id")
        if not isinstance(source_id, str) or not source_id:
            raise GateToolError("sources.json row without a string id")
        wanted = f"source-refused-{source_id}" if row.get("scam") is True else f"play-{source_id}"
        if wanted not in declared:
            problems.append(f"source {source_id} has no checklist item {wanted}")
        expected.append(wanted)
    for item_id in declared:
        if item_id.startswith(("play-", "source-refused-")) and item_id not in expected:
            problems.append(f"checklist item {item_id} has no matching source in sources.json")
    if problems:
        raise GateToolError("checklist does not cover sources.json: " + "; ".join(problems))
    return expected


def validate_report(report, expected_ids, commit, apk_sha256=None) -> list:
    """Return the list of gate failures; empty means the gate passes."""
    failures = []
    if not isinstance(report, dict):
        return ["report is not a JSON object"]
    if report.get("schemaVersion") != 2:
        failures.append("schemaVersion must be 2")
    if not isinstance(report.get("versionName"), str) or not report["versionName"].strip():
        failures.append("versionName is missing")
    report_commit = report.get("commit")
    if not isinstance(report_commit, str) or not COMMIT.match(report_commit):
        failures.append("commit must be a 40-hex SHA")
    elif report_commit != commit:
        failures.append(f"report is bound to commit {report_commit[:12]}, not {commit[:12]} — rerun the gate on this commit")
    device = report.get("device") if isinstance(report.get("device"), dict) else {}
    for field in ("serial", "model", "android"):
        if not isinstance(device.get(field), str) or not device[field].strip():
            failures.append(f"device.{field} is missing")
    apk = report.get("apkSha256")
    if apk is None:
        failures.append("apkSha256 is null — record the tested APK digest")
    elif not isinstance(apk, str) or not SHA256.fullmatch(apk):
        failures.append("apkSha256 must be a 64-hex SHA-256")
    elif apk_sha256 is not None and apk != apk_sha256:
        failures.append("report apkSha256 does not match the APK being released")
    previous = report.get("upgradeFrom")
    if not isinstance(previous, dict) or not filled(previous.get("versionName")):
        failures.append("upgradeFrom.versionName is missing")
    if not isinstance(previous, dict) or not isinstance(previous.get("apkSha256"), str) or not (
            SHA256.fullmatch(previous["apkSha256"]) and previous["apkSha256"] != apk):
        failures.append("upgradeFrom.apkSha256 must identify a different APK")
    baseline = report.get("controlSet")
    for field in ("versionName", "books", "expected", "observed", "evidence"):
        if not isinstance(baseline, dict) or not filled(baseline.get(field)):
            failures.append(f"controlSet.{field} is missing")
    try:
        clean = datetime.fromisoformat(report["testedAt"])
        upgrade = datetime.fromisoformat(report["upgradeTestedAt"])
        if clean.tzinfo is None or upgrade.tzinfo is None:
            failures.append("both timestamps require a timezone")
        elif clean == upgrade:
            failures.append("clean and upgrade runs must have separate timestamps")
    except (KeyError, TypeError, ValueError):
        failures.append("testedAt and upgradeTestedAt must be ISO dates with times")
    for field in ("results", "upgradeResults"):
        failures.extend(f"{field}: {problem}" for problem in validate_results(report.get(field), expected_ids))
    if not failures:
        def observations(rows):
            return {row["id"]: row["evidence"].strip() for row in rows}
        if observations(report["results"]) == observations(report["upgradeResults"]):
            failures.append("upgradeResults copies every clean-install observation")
    return failures


def filled(text):
    return isinstance(text, str) and bool(text.strip()) and not text.strip().casefold().startswith(
        (UNTESTED, "не перевірено", "todo"))


def validate_results(results, expected_ids) -> list:
    """Check each installation independently, including sources and refusals."""
    failures = []
    if not isinstance(results, list):
        failures.append("results must be a list")
        return failures
    by_id = {}
    for entry in results:
        if not isinstance(entry, dict) or not isinstance(entry.get("id"), str):
            failures.append("result entry without a string id")
            continue
        if entry["id"] in by_id:
            failures.append(f"result {entry['id']} appears twice")
        by_id[entry["id"]] = entry
    for item_id in expected_ids:
        entry = by_id.get(item_id)
        if entry is None:
            failures.append(f"missing result for {item_id}")
            continue
        verdict = entry.get("verdict")
        evidence = entry.get("evidence")
        if verdict not in VERDICTS:
            failures.append(f"{item_id}: verdict must be one of {VERDICTS}, got {verdict!r}")
            continue
        if not isinstance(evidence, str) or not evidence.strip():
            failures.append(f"{item_id}: evidence is missing — a verdict without observation proves nothing")
            continue
        if verdict == "pass" and evidence.strip().casefold().startswith(UNTESTED):
            failures.append(f"{item_id}: placeholder evidence is not an observation")
            continue
        if verdict == "pass" and len(evidence.strip()) < 20:
            failures.append(f"{item_id}: pass evidence is too thin ({len(evidence.strip())} chars, need a concrete observation)")
            continue
        if verdict == "pass" and item_id.startswith("play-"):
            search = entry.get("searchEvidence")
            if not isinstance(search, dict) or not all(filled(search.get(k)) for k in ("query", "source")):
                failures.append(f"{item_id}: searchEvidence requires query and source")
        if verdict != "pass":
            failures.append(f"{item_id}: {verdict} — {evidence.strip()[:160]}")
    for item_id in by_id:
        if item_id not in expected_ids:
            failures.append(f"unknown result id {item_id} (not in the checklist)")
    return failures


def head_commit(repo: Path) -> str:
    try:
        output = subprocess.run(
            ["git", "-C", str(repo), "rev-parse", "HEAD"],
            capture_output=True, text=True, timeout=30, check=False,
        )
    except (OSError, subprocess.TimeoutExpired) as error:
        raise GateToolError(f"cannot resolve HEAD: {error}") from error
    commit = output.stdout.strip()
    if output.returncode or not COMMIT.match(commit):
        raise GateToolError(f"cannot resolve HEAD in {repo}: {output.stderr.strip()[:200]}")
    return commit


def candidate_commit(repo: Path, head: str) -> str:
    """Only a single-parent commit changing just the report may follow testing."""
    try:
        output = subprocess.run(
            ["git", "-C", str(repo), "show", "--format=%P", "--name-only",
             "--no-renames", "--no-ext-diff", head],
            capture_output=True, text=True, timeout=30, check=True,
        )
    except (OSError, subprocess.SubprocessError) as error:
        raise GateToolError(f"cannot inspect report commit: {error}") from error
    lines = output.stdout.splitlines()
    if (len(lines) == 3 and COMMIT.fullmatch(lines[0])
            and lines[1:] == ["", DEFAULT_REPORT.relative_to(REPO).as_posix()]):
        return lines[0]
    return head


def scaffold(checklist, expected_ids, commit) -> dict:
    titles = {item["id"]: item.get("title", "") for item in checklist["items"]}

    def blocked_items():
        rows = []
        for item_id in expected_ids:
            row = {"id": item_id, "verdict": "blocked", "evidence": f"{UNTESTED}: {titles.get(item_id, item_id)}"}
            if item_id.startswith("play-"):
                row["searchEvidence"] = {"query": "", "source": ""}
            rows.append(row)
        return rows

    return {
        "schemaVersion": 2,
        "versionName": "",
        "commit": commit,
        "apkSha256": None,
        "device": {"serial": "", "model": "", "android": ""},
        "testedAt": "",
        "upgradeTestedAt": "",
        "controlSet": {"versionName": "", "books": "", "expected": "", "observed": "", "evidence": ""},
        "upgradeFrom": {"versionName": "", "apkSha256": ""},
        "results": blocked_items(),
        "upgradeResults": blocked_items(),
    }


def file_sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1 << 20), b""):
            digest.update(chunk)
    return digest.hexdigest()


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--report", default=str(DEFAULT_REPORT), help="gate report JSON")
    parser.add_argument("--checklist", default=str(DEFAULT_CHECKLIST), help="checklist JSON")
    parser.add_argument("--sources", default=str(DEFAULT_SOURCES), help="sources.json")
    parser.add_argument("--commit", default=None, help="expected candidate commit")
    parser.add_argument("--apk", default=None, help="APK whose SHA-256 the report must match")
    parser.add_argument("--scaffold", action="store_true", help="print a fresh report skeleton and exit")
    args = parser.parse_args(argv)

    try:
        checklist = load_json(Path(args.checklist), "checklist")
        sources = load_json(Path(args.sources), "sources")
        expected_ids = expected_item_ids(checklist, sources)
        commit = args.commit or head_commit(REPO)
        if not args.commit and not args.scaffold:
            commit = candidate_commit(REPO, commit)
    except GateToolError as error:
        print(f"UNKNOWN: {error}", file=sys.stderr)
        return 2

    if args.scaffold:
        print(json.dumps(scaffold(checklist, expected_ids, commit), ensure_ascii=False, indent=2))
        return 0

    report_path = Path(args.report)
    if not report_path.exists():
        print(f"FAIL no functional gate report at {report_path} — run the full device gate "
              "and commit its report (docs/runbooks/full-functional-device-gate.md)", file=sys.stderr)
        return 1
    try:
        report = json.loads(report_path.read_text("utf-8"))
    except (OSError, ValueError) as error:
        print(f"FAIL report is not readable JSON: {error}", file=sys.stderr)
        return 1

    apk_sha256 = None
    if args.apk:
        apk_path = Path(args.apk)
        if not apk_path.exists():
            print(f"UNKNOWN apk not found: {apk_path}", file=sys.stderr)
            return 2
        apk_sha256 = file_sha256(apk_path)

    failures = validate_report(report, expected_ids, commit, apk_sha256)
    if failures:
        print("FAIL full-functional device gate:", file=sys.stderr)
        for failure in failures:
            print(f"  - {failure}", file=sys.stderr)
        return 1
    print(f"OK    full-functional device gate: {len(expected_ids)} items pass on both clean install and upgrade on commit {commit[:12]}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
