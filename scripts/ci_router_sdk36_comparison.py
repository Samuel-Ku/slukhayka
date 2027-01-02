#!/usr/bin/env python3
"""Read-only порівняння штатного й пілотного Room native SDK 36.

Інструмент читає наявні GitHub Actions прогони через `gh api` і нічого не
записує в GitHub, не запускає нових прогонів і не змінює merge verdict.

`compare` бере два run ID (штатний повний і пілотний), відновлює exact
base/head/merge SHA з job log штатного Pure JVM, перевіряє однаковість ревізій,
першої спроби, групи й набору класів, а потім звіряє:

  * JUnit XML обох прогонів: перелік класів, `tests`/`skipped`/`failures`/
    `errors` на клас і відсутність падіння;
  * worker identities: один SDK 35 і один SDK 36 рядок `sqlite=framework` з
    різними JVM та мітками (чинна вимога coverage gate);
  * Kover: shard-zero `native-sdk36.ic` проходить публічний контракт
    `ci_router_coverage.sanitize_kover`, shard-one артефакт присутній, а
    агрегований XML проходить `verify_partition_coverage.py --ci-thresholds`
    і всі три `PartitionCoverageProbe`;
  * квитанцію пілота: owner status `router-v5/<run>/1/room-native-sdk36` на
    точному merge SHA, створений до старту джоби, публікатор з main, outer
    артефакт і опис квитанції, перерахований із класів JUnit і трьох
    артефактів; пілот має справді прийняти звіти (`Preflight` success,
    hosted `Run Room native SDK 36` skipped), а штатний прогін — виконати
    hosted SDK 36 і не мати успішного preflight.

Відсутній артефакт, неповний XML, змінений merge SHA, застаріла квитанція,
пілотний fallback або розбіжність ревізій дають `blocked` (код 2), не
зелений результат. Повні докази на одних ревізіях з розбіжними вердиктами,
worker identities, Kover або покриттям дають `mismatch` (код 1). Лише повна
збіжність дає `comparable` (код 0).

Це не заміна чинному CI Router v5 і не дозвіл розширювати пілот: інструмент
лише відтворювано перевіряє вже наявні докази.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import re
import stat
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
import zlib
from dataclasses import dataclass, field
from datetime import datetime
from io import BytesIO
from pathlib import Path
from zipfile import BadZipFile, ZIP_DEFLATED, ZIP_STORED, ZipFile

from ci_router_coverage import sanitize_kover
from ci_router_evidence import read_report_zip, sdk36_classes, validate_sdk36_fixture
from ci_router_jvm_receiver import (
    ARCHIVE_LIMIT,
    GROUP,
    JOB_NAME,
    evidence_artifact,
    publisher_receipt,
    timestamp,
)
from ci_router_receipt import REPOSITORY, JvmReceiptScope, jvm_receipt_description
from verify_partition_coverage import verify as verify_coverage


SECOND_SHARD_JOB = f"{JOB_NAME} (2/2)"
COVERAGE_JOB = "Kover aggregate gate"
PURE_JVM_JOB = "Pure JVM"
TEST_RESULTS = f"test-results-{GROUP}"
WORKER35 = "worker-ids-room-native-sdk35"
WORKER36 = f"worker-ids-{GROUP}"
KOVER36 = f"kover-{GROUP}"
KOVER36_2 = f"kover-{GROUP}-2"
KOVER_XML = "kover-xml-report"
PARTITION_COVERAGE_ARTIFACTS = (
    "kover-pure-jvm",
    "kover-room-native-sdk35",
    KOVER36,
    KOVER36_2,
    "kover-room-native-default",
    "kover-room-robolectric-only",
    "kover-room-robolectric-only-2",
    "kover-room-robolectric-only-3",
    "kover-room-robolectric-only-4",
    "kover-compose-roborazzi",
)
REQUIRED_ARTIFACTS = tuple(sorted({
    *PARTITION_COVERAGE_ARTIFACTS,
    TEST_RESULTS,
    WORKER35,
    WORKER36,
    KOVER_XML,
}))
REQUIRED_JOBS = (
    "Classify changed paths",
    "Release branch lineage guard",
    "Migration slot guard",
    "Base sync guard",
    "ADR number guard",
    "Test count guard",
    "Script unit tests",
    PURE_JVM_JOB,
    "Room native SDK 35",
    JOB_NAME,
    SECOND_SHARD_JOB,
    "Room native default SDK",
    "Room Robolectric-only",
    "Room Robolectric-only (2/4)",
    "Room Robolectric-only (3/4)",
    "Room Robolectric-only (4/4)",
    "Compose + Roborazzi",
    "Android Lint",
    "R8 minified APK",
    "Recommendation eval",
    COVERAGE_JOB,
    "Accessibility journey (API 35)",
)
INSPECTED_STEPS = (
    "Receive SDK 36 evidence",
    "Preflight SDK 36 candidate with Kover",
    "Run Room native SDK 36",
    "Upload worker-identity fragment",
    "Upload partition coverage",
    "Upload test results",
)
UPLOAD_STEPS = (
    "Upload worker-identity fragment",
    "Upload partition coverage",
    "Upload test results",
)

SHA = re.compile(r"^[0-9a-f]{40}$")
FQCN = re.compile(r"^(?:[\w$]+\.)+[\w$]+$")
DIGEST = re.compile(r"^sha256:[0-9a-f]{64}$")
ANSI = re.compile(r"\x1b\[[0-9;]*[A-Za-z]")
MAX_XML_BYTES = 16 * 1024 * 1024
MAX_XML_TOTAL = 64 * 1024 * 1024
MAX_ARTIFACT_BYTES = 64 * 1024 * 1024


class ComparisonError(Exception):
    """Відмова читати або зіставляти докази."""


def require(condition, message):
    if not condition:
        raise ComparisonError(message)


def _gh(endpoint: str, *, allow_escape: bool = False) -> bytes:
    command = ["gh", "api"]
    if allow_escape:
        command.append("--allow-escape-sequences")
    command.append(endpoint)
    try:
        result = subprocess.run(command, capture_output=True, timeout=90)
    except (OSError, subprocess.SubprocessError) as error:
        raise ComparisonError(f"cannot run gh: {error}")
    if result.returncode != 0:
        detail = result.stderr.decode("utf-8", "replace").strip().splitlines()
        last = detail[-1] if detail else "no stderr"
        raise ComparisonError(f"gh api {endpoint} failed: {last}")
    return result.stdout


def _json(fetch, endpoint: str):
    try:
        return json.loads(fetch(endpoint).decode("utf-8"))
    except (UnicodeDecodeError, json.JSONDecodeError) as error:
        raise ComparisonError(f"{endpoint} returned invalid JSON: {error}")


def _time(value, label: str) -> datetime:
    try:
        return timestamp(value)
    except (TypeError, ValueError):
        raise ComparisonError(f"{label} is missing or invalid: {value!r}")


def _duration_seconds(job: dict, label: str) -> int:
    started = _time(job.get("started_at"), f"{label} started_at")
    completed = _time(job.get("completed_at"), f"{label} completed_at")
    if completed < started:
        raise ComparisonError(f"{label} finished before it started")
    return int((completed - started).total_seconds())


def parse_merge_log(text: str) -> dict:
    """Витягає exact base/head/merge SHA з job log штатного checkout."""
    clean = ANSI.sub("", text)
    fetch_lines = [
        (match.group(1), int(match.group(2)))
        for match in re.finditer(
            r"\+([0-9a-f]{40}):refs/(?:remotes/)?pull/(\d+)/merge\b", clean
        )
    ]
    checkout_lines = [
        (match.group(1), match.group(2), match.group(3))
        for match in re.finditer(
            r"HEAD is now at ([0-9a-f]{7,40}) Merge ([0-9a-f]{40}) into ([0-9a-f]{40})",
            clean,
        )
    ]
    if len(fetch_lines) != 1 or len(checkout_lines) != 1:
        raise ComparisonError(
            "job log does not name exactly one tested merge revision "
            f"(fetch={len(fetch_lines)}, checkout={len(checkout_lines)})"
        )
    merge_sha, pr_number = fetch_lines[0]
    short_merge, head_sha, base_sha = checkout_lines[0]
    if not merge_sha.startswith(short_merge) or len(short_merge) < 7:
        raise ComparisonError("job log merge SHA does not match its checkout prefix")
    if len({base_sha, head_sha, merge_sha}) != 3:
        raise ComparisonError("job log merge revision is not distinct from base/head")
    if not all(SHA.fullmatch(value) for value in (base_sha, head_sha, merge_sha)):
        raise ComparisonError("job log contains a non-canonical SHA")
    return {
        "baseSha": base_sha,
        "headSha": head_sha,
        "mergeSha": merge_sha,
        "prNumber": pr_number,
    }


def _artifact_map(fetch, repo: str, run: dict) -> dict[str, dict]:
    payload = _json(fetch, f"repos/{repo}/actions/runs/{run['id']}/artifacts?per_page=100")
    require(isinstance(payload, dict), "artifact listing is not an object")
    rows = payload.get("artifacts")
    total = payload.get("total_count")
    require(
        isinstance(rows, list) and type(total) is int and total == len(rows),
        "artifact listing is incomplete or malformed",
    )
    require(len(rows) <= 100, "artifact listing exceeds one page")
    mapping: dict[str, dict] = {}
    for row in rows:
        require(isinstance(row, dict) and isinstance(row.get("name"), str),
                "artifact listing contains a malformed row")
        name = row["name"]
        require(name not in mapping, f"duplicate artifact name {name!r}")
        mapping[name] = row
    return mapping


def _artifact_entry(mapping: dict[str, dict], run: dict, name: str) -> dict:
    require(name in mapping, f"missing artifact {name}")
    row = mapping[name]
    require(row.get("expired") is False, f"artifact {name} is expired")
    ident = row.get("id")
    size = row.get("size_in_bytes")
    digest = row.get("digest")
    require(type(ident) is int and 0 < ident < 10**19, f"artifact {name} has invalid id")
    require(type(size) is int and 0 < size <= MAX_ARTIFACT_BYTES,
            f"artifact {name} has invalid size")
    require(isinstance(digest, str) and DIGEST.fullmatch(digest),
            f"artifact {name} has invalid digest")
    source = row.get("workflow_run")
    repository = run.get("repository") or {}
    head_repository = run.get("head_repository") or {}
    require(isinstance(source, dict), f"artifact {name} has no workflow_run provenance")
    require(
        source.get("id") == run["id"]
        and source.get("head_sha") == run.get("head_sha")
        and source.get("head_branch") == run.get("head_branch")
        and type(repository.get("id")) is int
        and source.get("repository_id") == repository["id"]
        and source.get("head_repository_id") == head_repository.get("id"),
        f"artifact {name} belongs to another run or revision",
    )
    return row


def _download_artifact(fetch, repo: str, row: dict) -> bytes:
    data = fetch(f"repos/{repo}/actions/artifacts/{row['id']}/zip")
    require(len(data) == row["size_in_bytes"],
            f"artifact {row['name']} size differs from metadata")
    require("sha256:" + hashlib.sha256(data).hexdigest() == row["digest"],
            f"artifact {row['name']} digest differs from metadata")
    return data


def _report_members(data: bytes, expected: set[str], name: str,
                    limit: int = ARCHIVE_LIMIT) -> dict[str, bytes]:
    try:
        return read_report_zip(data, expected, limit)
    except ValueError as error:
        raise ComparisonError(f"{name}: {error}")


def read_junit_archive(data: bytes, name: str) -> dict[str, bytes]:
    """Читає лише безпечні XML-члени JUnit-архіву, не розпаковуючи на диск."""
    files: dict[str, bytes] = {}
    expanded = 0
    try:
        with ZipFile(BytesIO(data)) as archive:
            for member in archive.infolist():
                if member.is_dir() or not member.filename.endswith(".xml"):
                    continue
                relative = member.filename
                if (
                    "/" not in relative
                    or relative.startswith("/")
                    or "\\" in relative
                    or any(part in ("", ".", "..") for part in relative.split("/"))
                    or not re.fullmatch(r"testDebugUnitTest/TEST-[^/]+\.xml", relative)
                    or member.flag_bits & 1
                    or member.file_size <= 0
                    or member.file_size > MAX_XML_BYTES
                    or member.compress_type not in (ZIP_STORED, ZIP_DEFLATED)
                    or stat.S_IFMT(member.external_attr >> 16) not in (0, stat.S_IFREG)
                    or relative in files
                ):
                    raise ComparisonError(f"{name}: unsafe or unexpected XML member {relative!r}")
                expanded += member.file_size
                if expanded > MAX_XML_TOTAL:
                    raise ComparisonError(f"{name}: XML archive exceeds expanded size limit")
                with archive.open(member) as entry:
                    content = entry.read(member.file_size + 1)
                if len(content) != member.file_size:
                    raise ComparisonError(f"{name}: XML member differs from its declared size")
                files[relative] = content
    except (OSError, EOFError, BadZipFile, NotImplementedError, zlib.error) as error:
        raise ComparisonError(f"{name}: unreadable JUnit archive: {error}")
    require(bool(files), f"{name}: no JUnit XML files")
    return files


class _NoDoctypeBuilder(ET.TreeBuilder):
    def doctype(self, name, pubid, system):
        raise ValueError("JUnit XML must not declare a document type")


def parse_junit_suite(content: bytes, class_name: str, label: str) -> dict:
    try:
        root = ET.fromstring(content, parser=ET.XMLParser(target=_NoDoctypeBuilder()))
    except (ET.ParseError, LookupError, ValueError) as error:
        raise ComparisonError(f"{label}: malformed JUnit XML: {error}")
    require(root.tag == "testsuite", f"{label}: root is not testsuite")
    require(bool((root.get("name") or "").strip()),
            f"{label}: testsuite has no name")
    counts = {}
    for key in ("tests", "skipped", "failures", "errors"):
        try:
            value = int(root.attrib[key])
        except (KeyError, ValueError):
            raise ComparisonError(f"{label}: suite count {key} is missing or non-numeric")
        if value < 0:
            raise ComparisonError(f"{label}: suite count {key} is negative")
        counts[key] = value
    cases = root.findall("testcase")
    require(counts["tests"] == len(cases) and cases,
            f"{label}: tests={counts['tests']} does not match {len(cases)} testcase elements")
    allowed_suite = {"properties", "system-out", "system-err", "testcase"}
    for child in root:
        if child.tag not in allowed_suite:
            raise ComparisonError(f"{label}: unexpected JUnit element {child.tag!r}")
    actual = {"skipped": 0, "failures": 0, "errors": 0}
    for case in cases:
        require(case.get("classname") == class_name,
                f"{label}: testcase classname differs from {class_name}")
        require(bool((case.get("name") or "").strip()),
                f"{label}: testcase has no name")
        skipped = case.findall("skipped")
        require(len(skipped) <= 1, f"{label}: testcase has duplicate skip markers")
        actual["skipped"] += len(skipped)
        for child in case:
            if child.tag not in {"properties", "system-out", "system-err",
                                 "skipped", "failure", "error"}:
                raise ComparisonError(f"{label}: unexpected testcase element {child.tag!r}")
        actual["failures"] += len(case.findall("failure"))
        actual["errors"] += len(case.findall("error"))
    for key in ("skipped", "failures", "errors"):
        require(counts[key] == actual[key],
                f"{label}: {key}={counts[key]} but {actual[key]} markers")
    require(counts["skipped"] < counts["tests"],
            f"{label}: suite did not execute any test")
    return counts


def parse_junit_archive(data: bytes, name: str) -> dict[str, tuple[int, int, int, int]]:
    files = read_junit_archive(data, name)
    parsed: dict[str, tuple[int, int, int, int]] = {}
    for relative, content in sorted(files.items()):
        class_name = relative[len("testDebugUnitTest/TEST-"):-len(".xml")]
        require(FQCN.fullmatch(class_name), f"{name}: invalid class name {class_name!r}")
        require(class_name not in parsed, f"{name}: duplicate XML for {class_name}")
        counts = parse_junit_suite(content, class_name, f"{name}/{relative}")
        parsed[class_name] = (
            counts["tests"], counts["skipped"], counts["failures"], counts["errors"]
        )
    return parsed


def parse_worker(data: bytes, sdk: str, name: str) -> str:
    members = _report_members(data, {"test-worker-identities.tsv"}, name,
                              limit=1024 * 1024)
    content = members["test-worker-identities.tsv"]
    pattern = rf"[1-9][0-9]{{0,18}}\tsdk={re.escape(sdk)};sqlite=framework\n".encode()
    require(re.fullmatch(pattern, content) is not None,
            f"{name}: expected exactly one sdk={sdk} framework SQLite worker row")
    return content.decode("utf-8").strip()


def parse_kover_shard0(data: bytes) -> dict:
    members = _report_members(data, {"native-sdk36.ic"}, KOVER36)
    binary = members["native-sdk36.ic"]
    try:
        sanitized = sanitize_kover(binary)
    except ValueError as error:
        raise ComparisonError(f"{KOVER36}: Kover compatibility failed: {error}")
    require(bool(sanitized), f"{KOVER36}: sanitizer returned an empty report")
    return {"member": "native-sdk36.ic", "bytes": len(binary),
            "sanitizedBytes": len(sanitized), "compatible": True}


def parse_kover_shard1(data: bytes) -> dict:
    members = _report_members(data, {"native-sdk36-2.ic"}, KOVER36_2)
    return {"member": "native-sdk36-2.ic",
            "bytes": len(members["native-sdk36-2.ic"])}


def parse_coverage_report(data: bytes) -> dict[str, tuple[int, int]]:
    members = _report_members(data, {"report.xml"}, KOVER_XML)
    content = members["report.xml"]
    with tempfile.TemporaryDirectory(prefix="router-sdk36-compare-") as temporary:
        path = Path(temporary) / "report.xml"
        path.write_bytes(content)
        try:
            verify_coverage(path, ci_thresholds=True)
        except (OSError, ValueError) as error:
            raise ComparisonError(f"{KOVER_XML}: coverage report or thresholds failed: {error}")
    try:
        root = ET.fromstring(content, parser=ET.XMLParser(target=_NoDoctypeBuilder()))
    except (ET.ParseError, LookupError, ValueError) as error:
        raise ComparisonError(f"{KOVER_XML}: malformed XML: {error}")
    counters: dict[str, tuple[int, int]] = {}
    for counter in root.findall("counter"):
        kind = counter.get("type")
        if not kind or kind in counters:
            raise ComparisonError(f"{KOVER_XML}: duplicate or empty project counter")
        try:
            covered = int(counter.attrib["covered"])
            missed = int(counter.attrib["missed"])
        except (KeyError, ValueError):
            raise ComparisonError(f"{KOVER_XML}: invalid project counter {kind}")
        if covered < 0 or missed < 0:
            raise ComparisonError(f"{KOVER_XML}: negative project counter {kind}")
        counters[kind] = (covered, missed)
    if not {"LINE", "BRANCH"} <= set(counters):
        raise ComparisonError(f"{KOVER_XML}: project LINE/BRANCH counters are missing")
    return counters


@dataclass
class RunEvidence:
    run_id: int
    role: str
    summary: dict
    problems: list[str] = field(default_factory=list)
    base_sha: str = ""
    head_sha: str = ""
    merge_sha: str = ""
    pr_number: int | None = None
    attempt: int = 0
    classes: tuple[str, ...] = ()
    per_class: dict[str, tuple[int, int, int, int]] = field(default_factory=dict)
    junit_green: bool = False
    worker_labels: tuple[str, ...] = ()
    kover_compatible: bool = False
    coverage_thresholds: bool = False
    coverage_counters: dict[str, tuple[int, int]] = field(default_factory=dict)
    receipt: dict | None = None
    group_started_at: datetime | None = None


def _summary_problems(problems: list[str], message: str) -> None:
    if message not in problems:
        problems.append(message)


def collect_run(fetch, repo: str, run_id: int, role: str) -> RunEvidence:
    summary = {
        "id": run_id,
        "role": role,
        "attempt": 0,
        "headBranch": None,
        "headSha": None,
        "baseSha": None,
        "mergeSha": None,
        "prNumber": None,
        "workflowPath": None,
        "event": None,
        "conclusion": None,
        "timings": {},
        "steps": {},
        "artifacts": {"required": len(REQUIRED_ARTIFACTS), "checked": 0},
        "junit": None,
        "workers": None,
        "kover": None,
        "coverage": None,
        "receipt": None,
        "problems": [],
    }
    evidence = RunEvidence(run_id=run_id, role=role, summary=summary)
    problems = evidence.problems

    try:
        run = _json(fetch, f"repos/{repo}/actions/runs/{run_id}")
    except ComparisonError as error:
        problems.append(f"run metadata: {error}")
        summary["problems"] = problems
        return evidence
    if not isinstance(run, dict):
        problems.append("run metadata is not an object")
        summary["problems"] = problems
        return evidence

    evidence.attempt = run.get("run_attempt") if (
        type(run.get("run_attempt")) is int and run.get("run_attempt") > 0
    ) else 0
    summary["attempt"] = evidence.attempt
    summary["headBranch"] = run.get("head_branch")
    summary["headSha"] = run.get("head_sha")
    summary["workflowPath"] = run.get("path")
    summary["event"] = run.get("event")
    summary["conclusion"] = run.get("conclusion")

    def check(condition, message):
        if not condition:
            problems.append(message)

    check(run.get("id") == run_id and type(run.get("id")) is int
          and run.get("id") > 0, "run id differs from requested id")
    check(run.get("path") == ".github/workflows/ci.yml",
          "run workflow is not .github/workflows/ci.yml")
    check(run.get("event") == "pull_request", "run event is not pull_request")
    check(run.get("status") == "completed", "run is not completed")
    check(run.get("conclusion") == "success", "run conclusion is not success")
    check(evidence.attempt == 1, f"run attempt is {evidence.attempt}, not first attempt")
    check(isinstance(run.get("head_sha"), str) and SHA.fullmatch(run["head_sha"]),
          "run head_sha is not a full lowercase SHA")
    repository = run.get("repository") or {}
    head_repository = run.get("head_repository") or {}
    check(isinstance(repository, dict) and repository.get("full_name") == repo,
          "run repository differs from requested repository")
    check(isinstance(head_repository, dict) and head_repository.get("full_name") == repo,
          "run head repository differs from requested repository")

    artifacts: dict[str, dict] = {}
    jobs_by_name: dict[str, dict] = {}
    try:
        jobs_payload = _json(
            fetch, f"repos/{repo}/actions/runs/{run_id}/attempts/1/jobs?per_page=100"
        )
        require(isinstance(jobs_payload, dict), "jobs payload is not an object")
        jobs = jobs_payload.get("jobs")
        total = jobs_payload.get("total_count")
        require(
            isinstance(jobs, list) and type(total) is int and total == len(jobs),
            "jobs listing is incomplete or malformed",
        )
        require(len(jobs) <= 100, "jobs listing exceeds one page")
        for job in jobs:
            if not isinstance(job, dict) or not isinstance(job.get("name"), str):
                problems.append("jobs listing contains a malformed row")
                continue
            name = job["name"]
            if name not in REQUIRED_JOBS:
                continue
            if name in jobs_by_name:
                problems.append(f"duplicate job {name!r}")
                continue
            jobs_by_name[name] = job
        for name in REQUIRED_JOBS:
            if name not in jobs_by_name:
                problems.append(f"missing required job {name!r}")
                continue
            job = jobs_by_name[name]
            check(job.get("run_id") == run_id, f"job {name!r} belongs to another run")
            check(job.get("run_attempt") == 1, f"job {name!r} belongs to another attempt")
            check(job.get("head_sha") == run.get("head_sha"),
                  f"job {name!r} belongs to another head revision")
            check(job.get("status") == "completed", f"job {name!r} is not completed")
            check(job.get("conclusion") == "success",
                  f"job {name!r} conclusion is {job.get('conclusion')!r}")
    except ComparisonError as error:
        problems.append(f"jobs: {error}")

    pure = jobs_by_name.get(PURE_JVM_JOB)
    if pure and pure.get("id"):
        try:
            log = fetch(
                f"repos/{repo}/actions/jobs/{pure['id']}/logs", allow_escape=True
            ).decode("utf-8", "replace")
            parsed = parse_merge_log(log)
            if parsed["headSha"] != run.get("head_sha"):
                raise ComparisonError(
                    f"tested head {parsed['headSha']} differs from run head_sha "
                    f"{run.get('head_sha')!r}"
                )
            evidence.base_sha = parsed["baseSha"]
            evidence.head_sha = parsed["headSha"]
            evidence.merge_sha = parsed["mergeSha"]
            evidence.pr_number = parsed["prNumber"]
            summary["baseSha"] = evidence.base_sha
            summary["mergeSha"] = evidence.merge_sha
            summary["prNumber"] = evidence.pr_number
        except (ComparisonError, UnicodeDecodeError) as error:
            problems.append(f"merge revision: {error}")
    elif pure is None:
        problems.append("cannot resolve merge revision without Pure JVM job")

    run_created = run_updated = None
    try:
        run_created = _time(run.get("created_at"), "run created_at")
        run_updated = _time(run.get("updated_at"), "run updated_at")
        if run_updated < run_created:
            raise ComparisonError("run finished before it started")
        summary["timings"]["runWallS"] = int((run_updated - run_created).total_seconds())
    except ComparisonError as error:
        problems.append(str(error))

    group_job = jobs_by_name.get(JOB_NAME)
    if group_job is not None:
        try:
            started = _time(group_job.get("started_at"), "SDK 36 job started_at")
            completed = _time(group_job.get("completed_at"), "SDK 36 job completed_at")
            if completed < started:
                raise ComparisonError("SDK 36 job finished before it started")
            evidence.group_started_at = started
            summary["timings"]["groupJobS"] = int((completed - started).total_seconds())
            if run_created is not None:
                summary["timings"]["groupQueueS"] = int(
                    (started - run_created).total_seconds()
                )
            summary["groupJobId"] = group_job.get("id")
        except ComparisonError as error:
            problems.append(str(error))
        raw_steps = group_job.get("steps")
        steps: dict[str, dict] = {}
        if not isinstance(raw_steps, list):
            problems.append("SDK 36 job has no step list")
        else:
            for step in raw_steps:
                if not isinstance(step, dict) or not isinstance(step.get("name"), str):
                    problems.append("SDK 36 job has a malformed step row")
                    continue
                name = step["name"]
                if name in INSPECTED_STEPS:
                    if name in steps:
                        problems.append(f"duplicate SDK 36 step {name!r}")
                    else:
                        steps[name] = step
            for name in INSPECTED_STEPS:
                if name not in steps:
                    problems.append(f"missing SDK 36 step {name!r}")
            summary["steps"] = {
                name: steps[name].get("conclusion")
                for name in INSPECTED_STEPS if name in steps
            }
        if role == "standard":
            hosted = steps.get("Run Room native SDK 36")
            preflight = steps.get("Preflight SDK 36 candidate with Kover")
            if not hosted or hosted.get("conclusion") != "success":
                problems.append("standard run did not execute hosted Room native SDK 36 tests")
            if preflight and preflight.get("conclusion") == "success":
                problems.append("standard run adopted pilot reports instead of hosted tests")
        else:
            receive = steps.get("Receive SDK 36 evidence")
            preflight = steps.get("Preflight SDK 36 candidate with Kover")
            hosted = steps.get("Run Room native SDK 36")
            if not receive or receive.get("conclusion") != "success":
                problems.append("pilot run receiver did not succeed")
            if not preflight or preflight.get("conclusion") != "success":
                problems.append(
                    "pilot run fell back to hosted Room native SDK 36 tests "
                    "(preflight not successful)"
                )
            if not hosted or hosted.get("conclusion") != "skipped":
                problems.append("pilot run did not skip hosted Room native SDK 36 tests")
        for name in UPLOAD_STEPS:
            step = steps.get(name)
            if not step or step.get("conclusion") != "success":
                problems.append(f"SDK 36 job did not succeed at {name!r}")

    second = jobs_by_name.get(SECOND_SHARD_JOB)
    if second is not None:
        try:
            summary["timings"]["secondShardJobS"] = _duration_seconds(
                second, "SDK 36 second shard"
            )
        except ComparisonError as error:
            problems.append(str(error))

    coverage_job = jobs_by_name.get(COVERAGE_JOB)
    if coverage_job is not None:
        try:
            summary["timings"]["koverJobS"] = _duration_seconds(
                coverage_job, "Kover aggregate gate"
            )
        except ComparisonError as error:
            problems.append(str(error))
        raw_steps = coverage_job.get("steps")
        if isinstance(raw_steps, list):
            threshold_steps = [
                step for step in raw_steps
                if isinstance(step, dict)
                and step.get("name") == "Generate merged reports and enforce thresholds"
            ]
            if len(threshold_steps) != 1 or threshold_steps[0].get("conclusion") != "success":
                problems.append("coverage job did not execute the threshold step successfully")

    try:
        listing = _artifact_map(fetch, repo, run)
    except ComparisonError as error:
        problems.append(f"artifacts: {error}")
        listing = None
    if listing is not None:
        for name in sorted(listing):
            if name.startswith("worker-ids-") and name not in {WORKER35, WORKER36}:
                problems.append(f"unexpected worker-identity artifact {name!r}")
        entries: dict[str, dict] = {}
        for name in REQUIRED_ARTIFACTS:
            try:
                entries[name] = _artifact_entry(listing, run, name)
            except ComparisonError as error:
                problems.append(str(error))
        summary["artifacts"]["checked"] = len(entries)

        def artifact_bytes(name: str) -> bytes | None:
            if name not in entries:
                return None
            try:
                return _download_artifact(fetch, repo, entries[name])
            except ComparisonError as error:
                problems.append(str(error))
                return None

        junit_data = artifact_bytes(TEST_RESULTS)
        if junit_data is not None:
            try:
                parsed_classes = parse_junit_archive(junit_data, TEST_RESULTS)
                classes = tuple(sorted(parsed_classes))
                evidence.classes = classes
                evidence.per_class = parsed_classes
                scope = JvmReceiptScope(
                    evidence.merge_sha or "0" * 40, run_id, 1, GROUP, classes, True
                )
                sdk36_classes(scope)
                totals = {
                    "classCount": len(classes),
                    "tests": sum(value[0] for value in parsed_classes.values()),
                    "skipped": sum(value[1] for value in parsed_classes.values()),
                    "failures": sum(value[2] for value in parsed_classes.values()),
                    "errors": sum(value[3] for value in parsed_classes.values()),
                }
                evidence.junit_green = totals["failures"] == 0 and totals["errors"] == 0
                summary["junit"] = totals
            except (ComparisonError, ValueError) as error:
                problems.append(f"JUnit evidence: {error}")

        worker_rows: dict[str, str] = {}
        for artifact_name, sdk in ((WORKER35, "35"), (WORKER36, "36")):
            data = artifact_bytes(artifact_name)
            if data is None:
                continue
            try:
                worker_rows[artifact_name] = parse_worker(data, sdk, artifact_name)
            except ComparisonError as error:
                problems.append(str(error))
        if len(worker_rows) == 2:
            rows = list(worker_rows.values())
            pids = [row.split("\t", 1)[0] for row in rows]
            labels = [row.split("\t", 1)[1] for row in rows]
            if len(set(pids)) != 2 or len(set(labels)) != 2:
                problems.append(
                    "worker identities must show two distinct JVMs and SDK labels"
                )
            evidence.worker_labels = tuple(sorted(labels))
            summary["workers"] = {
                "sdk35": worker_rows.get(WORKER35),
                "sdk36": worker_rows.get(WORKER36),
                "distinctPids": len(set(pids)) == 2,
                "distinctLabels": len(set(labels)) == 2,
            }

        kover_data = artifact_bytes(KOVER36)
        if kover_data is not None:
            try:
                kover = parse_kover_shard0(kover_data)
                evidence.kover_compatible = True
                summary["kover"] = kover
            except ComparisonError as error:
                problems.append(str(error))
        shard1_data = artifact_bytes(KOVER36_2)
        if shard1_data is not None:
            try:
                shard1 = parse_kover_shard1(shard1_data)
                kover_summary = summary.get("kover")
                if not isinstance(kover_summary, dict):
                    kover_summary = {}
                    summary["kover"] = kover_summary
                kover_summary["shard1Bytes"] = shard1["bytes"]
            except ComparisonError as error:
                problems.append(str(error))

        report_data = artifact_bytes(KOVER_XML)
        if report_data is not None:
            try:
                counters = parse_coverage_report(report_data)
                evidence.coverage_counters = counters
                evidence.coverage_thresholds = True
                summary["coverage"] = {
                    "thresholdsPassed": True,
                    "counters": {
                        name: [covered, missed]
                        for name, (covered, missed) in sorted(counters.items())
                    },
                    "partitionArtifacts": sum(
                        name in entries for name in PARTITION_COVERAGE_ARTIFACTS
                    ),
                }
            except ComparisonError as error:
                problems.append(str(error))

    if role == "pilot":
        if not evidence.merge_sha or evidence.group_started_at is None or not evidence.classes:
            problems.append(
                "receipt cannot be verified without exact merge, job start and JUnit classes"
            )
        else:
            try:
                receipt = verify_pilot_receipt(
                    fetch, repo, evidence.merge_sha, run_id, evidence.classes,
                    evidence.group_started_at,
                )
                evidence.receipt = receipt
                summary["receipt"] = receipt
            except (ComparisonError, ValueError, KeyError, TypeError, AttributeError,
                    StopIteration, OSError, subprocess.SubprocessError) as error:
                problems.append(f"receipt verification failed: {error}")

    summary["baseSha"] = evidence.base_sha or None
    summary["mergeSha"] = evidence.merge_sha or None
    summary["prNumber"] = evidence.pr_number
    summary["problems"] = problems
    return evidence


def verify_pilot_receipt(fetch, repo: str, merge_sha: str, run_id: int,
                         classes: tuple[str, ...], started: datetime) -> dict:
    scope = JvmReceiptScope(merge_sha, run_id, 1, GROUP, tuple(sorted(classes)), True)
    sdk36_classes(scope)
    api = lambda endpoint: fetch(f"repos/{repo}/{endpoint}")
    publisher_id, description = publisher_receipt(api, scope, started)
    artifact_id, size, digest = evidence_artifact(api, scope, publisher_id)
    outer = fetch(f"repos/{repo}/actions/artifacts/{artifact_id}/zip")
    require(len(outer) == size, "publisher carrier archive size differs from metadata")
    require("sha256:" + hashlib.sha256(outer).hexdigest() == digest,
            "publisher carrier archive digest differs from metadata")
    expected_outer = {f"{kind}-{GROUP}.zip" for kind in ("test-results", "kover", "worker-ids")}
    members = _report_members(outer, expected_outer, "sdk36-evidence", ARCHIVE_LIMIT)
    with tempfile.TemporaryDirectory(prefix="router-sdk36-receipt-") as temporary:
        reports = {}
        for name, data in members.items():
            path = Path(temporary) / name
            path.write_bytes(data)
            reports[path.stem] = path
        actual = jvm_receipt_description(scope, reports)
        if actual != description:
            raise ComparisonError(
                "publisher receipt description differs from class inventory and carrier reports"
            )
        validate_sdk36_fixture(scope, reports)
    return {
        "context": scope.context,
        "publisherRunId": publisher_id,
        "carrierArtifactId": artifact_id,
        "carrierSize": size,
        "carrierDigest": digest,
        "description": description,
    }


def compare_runs(standard_run_id: int, pilot_run_id: int, *,
                 repo: str = REPOSITORY, fetch=None) -> dict:
    fetch = fetch or _gh
    standard = collect_run(fetch, repo, standard_run_id, "standard")
    pilot = collect_run(fetch, repo, pilot_run_id, "pilot")
    pair_problems: list[str] = []
    mismatch_problems: list[str] = []
    if standard_run_id <= 0 or pilot_run_id <= 0:
        raise ComparisonError("run IDs must be positive")
    if standard_run_id == pilot_run_id:
        pair_problems.append("standard and pilot run IDs are identical")

    comparison = {
        "sameBaseSha": bool(standard.base_sha and standard.base_sha == pilot.base_sha),
        "sameHeadSha": bool(standard.head_sha and standard.head_sha == pilot.head_sha),
        "sameMergeSha": bool(standard.merge_sha and standard.merge_sha == pilot.merge_sha),
        "samePrNumber": standard.pr_number is not None
        and standard.pr_number == pilot.pr_number,
        "sameAttempt": standard.attempt == pilot.attempt == 1,
        "sameGroup": True,
        "sameClassSet": False,
        "samePerClassCounts": False,
        "junitVerdictsMatch": False,
        "workerIdentitiesMatch": False,
        "koverCompatible": False,
        "coverageReportThresholdsMatch": False,
        "sameCoverageCounters": False,
        "pilotReceiptVerified": pilot.receipt is not None,
        "differingClasses": [],
    }
    for key, label in (
        ("Base", "base"),
        ("Head", "head"),
        ("Merge", "merge"),
    ):
        if not comparison[f"same{key}Sha"]:
            pair_problems.append(
                f"{label} SHA differs: standard={getattr(standard, label + '_sha') or 'unknown'} "
                f"pilot={getattr(pilot, label + '_sha') or 'unknown'}"
            )
    if not comparison["samePrNumber"]:
        pair_problems.append(
            f"PR number differs: standard={standard.pr_number} pilot={pilot.pr_number}"
        )
    if not comparison["sameAttempt"]:
        pair_problems.append(
            f"both runs must be first attempts: standard={standard.attempt} "
            f"pilot={pilot.attempt}"
        )

    if standard.classes and pilot.classes:
        same_set = set(standard.classes) == set(pilot.classes)
        comparison["sameClassSet"] = same_set
        if not same_set:
            only_standard = sorted(set(standard.classes) - set(pilot.classes))
            only_pilot = sorted(set(pilot.classes) - set(standard.classes))
            pair_problems.append(
                "class inventory differs: only standard=" + ", ".join(only_standard[:10])
                + "; only pilot=" + ", ".join(only_pilot[:10])
            )
        differences = []
        for name in sorted(set(standard.per_class) | set(pilot.per_class)):
            left = standard.per_class.get(name)
            right = pilot.per_class.get(name)
            if left != right:
                differences.append({
                    "class": name,
                    "standard": list(left) if left is not None else None,
                    "pilot": list(right) if right is not None else None,
                })
        comparison["differingClasses"] = differences
        comparison["samePerClassCounts"] = same_set and not differences
        if differences:
            mismatch_problems.append(
                f"{len(differences)} class(es) differ in JUnit counts between standard and pilot"
            )
        if not standard.junit_green:
            mismatch_problems.append("standard run JUnit XML has failures or errors")
        if not pilot.junit_green:
            mismatch_problems.append("pilot run JUnit XML has failures or errors")
        comparison["junitVerdictsMatch"] = (
            comparison["samePerClassCounts"] and standard.junit_green and pilot.junit_green
        )
    else:
        pair_problems.append("JUnit class evidence is missing in at least one run")

    if standard.worker_labels and pilot.worker_labels:
        comparison["workerIdentitiesMatch"] = standard.worker_labels == pilot.worker_labels
        if not comparison["workerIdentitiesMatch"]:
            mismatch_problems.append("worker identity labels differ between standard and pilot")
    else:
        pair_problems.append("worker identity evidence is incomplete")

    comparison["koverCompatible"] = standard.kover_compatible and pilot.kover_compatible
    if not comparison["koverCompatible"]:
        pair_problems.append("shard-zero Kover binary is missing or contract-incompatible")

    if standard.coverage_thresholds and pilot.coverage_thresholds:
        same_counters = standard.coverage_counters == pilot.coverage_counters
        comparison["sameCoverageCounters"] = same_counters
        comparison["coverageReportThresholdsMatch"] = same_counters
        if not same_counters:
            mismatch_problems.append(
                "aggregate Kover project counters differ between standard and pilot"
            )
    else:
        pair_problems.append("aggregate coverage report or thresholds are missing/failed")

    if pilot.receipt is None:
        pair_problems.append("pilot receipt was not verified")

    blocking = [*standard.problems, *pilot.problems, *pair_problems]
    if blocking:
        outcome = "blocked"
        reasons = blocking
    elif mismatch_problems:
        outcome = "mismatch"
        reasons = mismatch_problems
    else:
        outcome = "comparable"
        reasons = [
            "identical base/head/merge revisions, first attempts, group and class "
            "inventory; JUnit, worker identities, Kover compatibility and aggregate "
            "coverage match"
        ]

    timing = None
    identity_ok = (
        comparison["sameBaseSha"] and comparison["sameHeadSha"]
        and comparison["sameMergeSha"] and comparison["samePrNumber"]
        and comparison["sameAttempt"]
    )
    if identity_ok:
        std_timing = standard.summary.get("timings", {})
        pil_timing = pilot.summary.get("timings", {})
        if all(key in std_timing and key in pil_timing
               for key in ("runWallS", "groupJobS", "koverJobS")):
            timing = {
                "standardGroupJobS": std_timing["groupJobS"],
                "pilotGroupJobS": pil_timing["groupJobS"],
                "groupJobDeltaS": std_timing["groupJobS"] - pil_timing["groupJobS"],
                "standardRunWallS": std_timing["runWallS"],
                "pilotRunWallS": pil_timing["runWallS"],
                "runWallDeltaS": std_timing["runWallS"] - pil_timing["runWallS"],
                "standardKoverJobS": std_timing["koverJobS"],
                "pilotKoverJobS": pil_timing["koverJobS"],
                "koverJobDeltaS": std_timing["koverJobS"] - pil_timing["koverJobS"],
                "validForExpansion": outcome == "comparable",
            }

    action = "stop"
    if outcome == "comparable" and timing is not None and timing["groupJobDeltaS"] > 0:
        action = "prepare-next-group"
    return {
        "schema": 1,
        "kind": "ci-router-sdk36-comparison",
        "issuesMergeVerdict": False,
        "standardRun": standard_run_id,
        "pilotRun": pilot_run_id,
        "outcome": outcome,
        "reasons": reasons,
        "comparison": comparison,
        "timingComparison": timing,
        "runs": {
            "standard": standard.summary,
            "pilot": pilot.summary,
        },
        "expansionAction": action,
    }


def summary_markdown(report: dict) -> str:
    comparison = report["comparison"]
    lines = [
        "## Read-only порівняння Room native SDK 36",
        "",
        "Це не merge verdict і не запуск тестів.",
        "",
        f"- Стандартний run: `{report['standardRun']}`, пілот: `{report['pilotRun']}`",
        f"- Результат: **{report['outcome']}**; розширення: "
        f"`{report['expansionAction']}`",
    ]
    for label in ("standard", "pilot"):
        run = report["runs"][label]
        lines.append(
            f"- {label}: base `{run.get('baseSha')}`, head `{run.get('headSha')}`, "
            f"merge `{run.get('mergeSha')}`, attempt `{run.get('attempt')}`"
        )
        timings = run.get("timings", {})
        lines.append(
            "  - час: run "
            f"{timings.get('runWallS')} s, SDK 36 {timings.get('groupJobS')} s, "
            f"Kover {timings.get('koverJobS')} s"
        )
        junit = run.get("junit")
        if junit:
            lines.append(
                f"  - JUnit: {junit['classCount']} клас(ів), "
                f"{junit['tests']} тест(ів), failures={junit['failures']}, "
                f"errors={junit['errors']}, skipped={junit['skipped']}"
            )
        coverage = run.get("coverage")
        if coverage:
            lines.append(
                f"  - покриття: thresholds={coverage['thresholdsPassed']}, "
                f"partition artifacts={coverage['partitionArtifacts']}/10"
            )
    lines.append(
        "- Збіжність: "
        + ", ".join(
            f"{key}={comparison[key]}" for key in (
                "sameBaseSha", "sameHeadSha", "sameMergeSha", "sameAttempt",
                "sameClassSet", "samePerClassCounts", "junitVerdictsMatch",
                "workerIdentitiesMatch", "koverCompatible",
                "coverageReportThresholdsMatch", "pilotReceiptVerified",
            )
        )
    )
    lines.append("- Причини:")
    lines.extend(f"  - {reason}" for reason in report["reasons"])
    return "\n".join(lines) + "\n"


def _parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description=__doc__)
    subparsers = parser.add_subparsers(dest="command", required=True)
    compare = subparsers.add_parser(
        "compare", help="порівняти наявні стандартний і пілотний runs read-only"
    )
    compare.add_argument("--standard-run", type=int, required=True)
    compare.add_argument("--pilot-run", type=int, required=True)
    compare.add_argument("--repo", default=REPOSITORY)
    compare.add_argument("--output", type=Path)
    compare.add_argument("--summary", type=Path)
    return parser


def main(argv: list[str] | None = None) -> int:
    args = _parser().parse_args(argv)
    if args.standard_run <= 0 or args.pilot_run <= 0:
        print("comparison error: run IDs must be positive", file=sys.stderr)
        return 2
    try:
        report = compare_runs(args.standard_run, args.pilot_run, repo=args.repo)
    except ComparisonError as error:
        print(f"comparison error: {error}", file=sys.stderr)
        return 2
    rendered = json.dumps(report, ensure_ascii=False, indent=2, sort_keys=True) + "\n"
    if args.output:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(rendered, encoding="utf-8")
    print(rendered, end="")
    if args.summary:
        args.summary.parent.mkdir(parents=True, exist_ok=True)
        args.summary.write_text(summary_markdown(report), encoding="utf-8")
    return {"comparable": 0, "mismatch": 1, "blocked": 2}[report["outcome"]]


if __name__ == "__main__":
    raise SystemExit(main())
