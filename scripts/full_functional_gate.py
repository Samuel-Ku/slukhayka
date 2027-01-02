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
    python3 scripts/full_functional_gate.py --release-evidence --commit <sha>

Exit codes: 0 = gate passes; 1 = gate does not pass (missing/stale/incomplete
report or no reusable full Android run); 2 = cannot judge (checklist/sources
unreadable, inconsistent or GitHub API unavailable).
"""

import argparse
import hashlib
import json
import os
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
REPORT_PATH = DEFAULT_REPORT.relative_to(REPO).as_posix()
WORKFLOW_PATH = ".github/workflows/ci.yml"
FULL_RUN_EVENTS = ("push", "workflow_dispatch")

# A "full" Android run must actually execute every verification job and its
# core step; a release push with android=false leaves green jobs whose only
# executed step is the skip message. R8's canary verification is included so
# reusing parent evidence never drops the mandatory APK check.
REQUIRED_ANDROID_STEPS = {
    "Android Lint": ("Run Android Lint",),
    "R8 minified APK": (
        "Build the R8 canary (minifiedDebug)",
        "Verify the canary is a non-debuggable .debug build",
    ),
    "Pure JVM": ("Run Pure JVM",),
    "Room native SDK 35": ("Run Room native SDK 35",),
    "Room native SDK 36": ("Run Room native SDK 36",),
    "Room native SDK 36 (2/2)": ("Run Room native SDK 36 (2/2)",),
    "Room native default SDK": ("Run Room native default SDK",),
    "Room Robolectric-only": ("Run Room Robolectric-only",),
    "Room Robolectric-only (2/4)": ("Run Room Robolectric-only (2/4)",),
    "Room Robolectric-only (3/4)": ("Run Room Robolectric-only (3/4)",),
    "Room Robolectric-only (4/4)": ("Run Room Robolectric-only (4/4)",),
    "Compose + Roborazzi": ("Run Compose + Roborazzi",),
    "Kover aggregate gate": ("Generate merged reports and enforce thresholds",),
    "Recommendation eval": ("Recommendation eval gate (real ONNX model)",),
    "Accessibility journey (API 35)": ("Run the seeded MainActivity accessibility journey",),
}


class GateToolError(Exception):
    """Checklist/sources cannot be judged against (exit 2)."""


class EvidenceError(Exception):
    """No verified full Android run proves a report-only revision (exit 1)."""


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
        if verdict == "pass" and not filled(evidence):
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


def report_only_parent(repo: Path, commit: str):
    """Return the immediate parent when `commit` changes only the report file."""
    try:
        output = subprocess.run(
            ["git", "-C", str(repo), "show", "--format=%P", "--name-only",
             "--no-renames", "--no-ext-diff", commit],
            capture_output=True, text=True, timeout=30, check=True,
        )
    except (OSError, subprocess.SubprocessError) as error:
        raise GateToolError(f"cannot inspect report commit: {error}") from error
    lines = output.stdout.splitlines()
    if (len(lines) == 3 and COMMIT.fullmatch(lines[0])
            and lines[1:] == ["", REPORT_PATH]):
        return lines[0]
    return None


def candidate_commit(repo: Path, head: str) -> str:
    """Only a single-parent commit changing just the report may follow testing."""
    return report_only_parent(repo, head) or head


def _gh_api_json(path: str):
    try:
        completed = subprocess.run(
            ["gh", "api", path],
            capture_output=True, text=True, timeout=30, check=False,
        )
    except (OSError, subprocess.SubprocessError) as error:
        raise GateToolError(f"cannot query GitHub API ({path}): {error}") from error
    if completed.returncode:
        detail = (completed.stderr or completed.stdout).strip().splitlines()
        reason = detail[-1][:200] if detail else f"exit {completed.returncode}"
        raise GateToolError(f"cannot query GitHub API ({path}): {reason}")
    try:
        return json.loads(completed.stdout)
    except ValueError as error:
        raise GateToolError(f"GitHub API returned no JSON for {path}: {error}") from error


def _github_runs(repo_slug: str, sha: str, api) -> list:
    runs = []
    page = 1
    while True:
        payload = api(
            f"repos/{repo_slug}/actions/workflows/ci.yml/runs"
            f"?head_sha={sha}&per_page=100&page={page}"
        )
        chunk = payload.get("workflow_runs") if isinstance(payload, dict) else None
        if not isinstance(chunk, list):
            raise GateToolError(f"GitHub API returned no workflow_runs for {sha[:12]}")
        runs.extend(chunk)
        total = payload.get("total_count")
        if len(chunk) < 100 or (isinstance(total, int) and len(runs) >= total) or page >= 10:
            break
        page += 1
    return runs


def _github_jobs(repo_slug: str, run_id: int, api) -> list:
    jobs = []
    page = 1
    while True:
        payload = api(
            f"repos/{repo_slug}/actions/runs/{run_id}/jobs"
            f"?per_page=100&page={page}"
        )
        chunk = payload.get("jobs") if isinstance(payload, dict) else None
        if not isinstance(chunk, list):
            raise GateToolError(f"GitHub API returned no jobs for run {run_id}")
        jobs.extend(chunk)
        total = payload.get("total_count")
        if len(chunk) < 100 or (isinstance(total, int) and len(jobs) >= total) or page >= 10:
            break
        page += 1
    return jobs


def _eligible_run(run, repo_slug: str, sha: str) -> bool:
    if not isinstance(run, dict):
        return False
    return (
        run.get("head_sha") == sha
        and run.get("status") == "completed"
        and run.get("conclusion") == "success"
        and run.get("event") in FULL_RUN_EVENTS
        and run.get("path") == WORKFLOW_PATH
        and str(run.get("head_branch") or "").startswith("release/")
        and ((run.get("head_repository") or {}).get("full_name") == repo_slug)
        and isinstance(run.get("html_url"), str)
        and run["html_url"].startswith("https://")
        and isinstance(run.get("id"), int)
    )


def _job_executed_steps(job, required_steps) -> bool:
    if not isinstance(job, dict) or job.get("conclusion") != "success":
        return False
    steps = job.get("steps")
    if not isinstance(steps, list):
        return False
    succeeded = {
        step.get("name") for step in steps
        if isinstance(step, dict) and step.get("conclusion") == "success"
    }
    return all(name in succeeded for name in required_steps)


def _run_is_full(jobs) -> bool:
    if not isinstance(jobs, list):
        return False
    by_name = {}
    for job in jobs:
        if isinstance(job, dict) and isinstance(job.get("name"), str):
            by_name.setdefault(job["name"], []).append(job)
    for name, required_steps in REQUIRED_ANDROID_STEPS.items():
        if not any(_job_executed_steps(job, required_steps) for job in by_name.get(name, [])):
            return False
    return True


def _full_run_for(repo_slug: str, sha: str, api):
    for run in _github_runs(repo_slug, sha, api):
        if not _eligible_run(run, repo_slug, sha):
            continue
        if _run_is_full(_github_jobs(repo_slug, run["id"], api)):
            return run
    return None


def release_evidence(repo: Path, head: str, repo_slug: str, *, api=None) -> dict:
    """Find a verified full Android run for this report-only revision or parent."""
    if api is None:
        api = _gh_api_json
    parent = report_only_parent(repo, head)
    if parent is None:
        raise EvidenceError(
            f"{head[:12]} is not a single-parent commit changing only {REPORT_PATH}; "
            "a real verification run is required"
        )
    for source, sha in (("revision", head), ("parent", parent)):
        run = _full_run_for(repo_slug, sha, api)
        if run is not None:
            return {"source": source, "sha": sha, "run_url": run["html_url"]}
    raise EvidenceError(
        f"no successful full Android run for {head[:12]} or its immediate parent "
        f"{parent[:12]} (same code); a real verification run is required"
    )


def format_evidence(evidence: dict) -> str:
    return f"{evidence['source']} sha={evidence['sha']} run={evidence['run_url']}"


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
    parser.add_argument("--release-evidence", action="store_true",
                        help="verify a full Android run for a report-only revision or its immediate parent")
    parser.add_argument("--repo", default=os.environ.get("GITHUB_REPOSITORY", "Samuel-Ku/slukhayka"),
                        help="GitHub repository owner/name for --release-evidence")
    args = parser.parse_args(argv)

    if args.release_evidence:
        try:
            head = args.commit or head_commit(REPO)
            evidence = release_evidence(REPO, head, args.repo)
        except EvidenceError as error:
            print(f"NO EVIDENCE: {error}", file=sys.stderr)
            return 1
        except GateToolError as error:
            print(f"UNKNOWN: {error}", file=sys.stderr)
            return 2
        print(format_evidence(evidence))
        return 0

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
