#!/usr/bin/env python3
"""Тіньовий звіт вибору JVM-тестів на наявних артефактах CI.

Звіт нічого не запускає й не видає merge verdict. Він бере:

  * план із чинного `scripts/test_partitions.py select` для diff
    `base..merge` (без renames, тож обидва шляхи перейменування лишаються в
    diff — старий Android-шлях не зникає через новий docs/web шлях);
  * повний перелік класів і партицій тієї самої тестової ревізії;
  * JUnit XML зі штатних артефактів `test-results-*` десяти ніг JVM;
  * точну прив'язку до `base`, `head`, `merge` SHA та `run_id`/`run_attempt`.

Із цього він виводить класи, партиції, повний fallback і його причину, час
побудови плану, збої в межах і поза межами виборки. Порожній або
пошкоджений XML, відсутній артефакт/клас, неоднозначне ім'я чи розбіжність
ревізій дають `unknown`, а не зелений результат. Пропущений збій поза
вибіркою дає `missed-failure` (блокер увімкнення швидкого режиму); невідомий
результат вимагає повного набору.

Межа офлайн-режиму: артефакти GitHub не містять усередині SHA ревізії, тому
`report` довіряє виклику, що передані `--artifacts` походять із переданих
`--run-id`/`--run-attempt`; але він сам перевіряє, що checkout `--root` стоїть
на `--merge-sha`, а merge-коміт має батьків `base` і `head`, тож підміна
дерева або ревізії дає `unknown`. `resolve` читає run/job log через `gh api`
для production workflow і повертає саме ту ревізію, яку тестував CI.

Коди виходу `report`: 0 — докази повні, усі збої в межах плану;
1 — є збій поза виборкою (`missed-failure`); 2 — `unknown` або відмова
побудувати план. Коди виходу `resolve`: 0 — ревізію знайдено або запуск не
стосується повної JVM-матриці; 2 — не вдалося однозначно визначити ревізію.
"""

from __future__ import annotations

import argparse
import json
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
import zipfile
from dataclasses import dataclass
from pathlib import Path


# Групи штатної JVM-матриці `.github/workflows/ci.yml`. Ключ — артефакт
# `test-results-<id>`, значення — execution partition(и), чиї класи він може
# містити. Це перелік контракту артефактів, а не список перевірок: нову ногу
# матриці треба додати сюди явно, інакше її XML стане невідомим доказом.
ARTIFACT_GROUPS = {
    "test-results-pure-jvm": ("pure-jvm",),
    "test-results-room-native-sdk35": ("room-native-sdk35",),
    "test-results-room-native-sdk36": ("room-native-sdk36",),
    "test-results-room-native-sdk36-2": ("room-native-sdk36",),
    "test-results-room-native-default": ("room-native-default",),
    "test-results-room-robolectric-only": ("room-robolectric-only",),
    "test-results-room-robolectric-only-2": ("room-robolectric-only",),
    "test-results-room-robolectric-only-3": ("room-robolectric-only",),
    "test-results-room-robolectric-only-4": ("room-robolectric-only",),
    "test-results-compose-roborazzi": ("compose-roborazzi",),
}

# Як назвати кожну execution partition через наявний `test_partitions.py list`.
PARTITION_LISTS = {
    "pure-jvm": ("--partition", "pure-jvm"),
    "room-native-sdk35": ("--partition", "room-robolectric", "--cohort", "native-sdk35"),
    "room-native-sdk36": ("--partition", "room-robolectric", "--cohort", "native-sdk36"),
    "room-native-default": ("--partition", "room-robolectric", "--cohort", "native-default"),
    "room-robolectric-only": ("--partition", "room-robolectric", "--cohort", "non-native"),
    "compose-roborazzi": ("--partition", "compose-roborazzi"),
}

JUNIT_DIR = "testDebugUnitTest"
FQCN = re.compile(r"^[A-Za-z_][\w$]*(?:\.[A-Za-z_][\w$]*)*$")
SHA = re.compile(r"^[0-9a-f]{40}$")
ANSI = re.compile(r"\x1b\[[0-9;]*[A-Za-z]")
MAX_XML_BYTES = 64 * 1024 * 1024
MAX_MESSAGE = 400


class ShadowError(Exception):
    """Вхід, який не дає однозначного звіту."""


class _NoDoctype(ET.TreeBuilder):
    def doctype(self, name, pubid, system):
        raise ValueError("JUnit XML must not declare a document type")


@dataclass(frozen=True)
class ResolvedRun:
    applicable: bool
    reason: str
    run_id: int
    run_attempt: int
    base_sha: str = ""
    head_sha: str = ""
    merge_sha: str = ""
    pr_number: int | None = None


def _git(root: Path, *arguments: str, binary: bool = False):
    result = subprocess.run(
        ["git", "-C", str(root), *arguments],
        capture_output=True,
        text=not binary,
        timeout=120,
    )
    if result.returncode != 0:
        stderr = result.stderr.decode("utf-8", "replace") if binary else result.stderr
        raise ShadowError(f"git {' '.join(arguments)} failed: {stderr.strip()}")
    return result.stdout


def _selector_path() -> Path:
    return Path(__file__).resolve().with_name("test_partitions.py")


def _run_selector(selector: Path, root: Path, arguments: list[str]) -> tuple[int, str, str, float]:
    started = time.perf_counter()
    result = subprocess.run(
        [sys.executable, str(selector), "--root", str(root), *arguments],
        capture_output=True,
        text=True,
        timeout=120,
    )
    elapsed_ms = (time.perf_counter() - started) * 1000.0
    return result.returncode, result.stdout, result.stderr, elapsed_ms


def changed_files(root: Path, base_sha: str, merge_sha: str) -> list[str]:
    """Diff бази до фактично тестованого merge-коміту без renames.

    `--no-renames` навмисний: перейменування з Android у docs/web лишає в diff
    і старий Android-шлях, і новий; інакше вибірка побачила б лише docs/web і
    пропустила тести старого модуля.
    """
    raw = _git(
        root,
        "-c", "core.quotePath=false",
        "diff", "--no-renames", "--name-only", "-z",
        f"{base_sha}..{merge_sha}", "--",
        binary=True,
    )
    return [part.decode("utf-8", "surrogateescape") for part in raw.split(b"\0") if part]


def build_plan(selector: Path, root: Path, files: list[str]) -> tuple[dict, list[str]]:
    """Викликає чинний `select` і повертає його payload та можливу відмову."""
    arguments = ["select"]
    for path in files:
        arguments.extend(("--changed-file", path))
    try:
        code, stdout, stderr, elapsed_ms = _run_selector(selector, root, arguments)
    except (OSError, subprocess.SubprocessError) as error:
        return (
            {
                "fullSuite": True,
                "partitions": {},
                "reason": f"test_partitions select failed: {error}",
                "planBuildMs": 0.0,
            },
            [f"plan selector failed: {error}"],
        )
    if code != 0:
        detail = (stderr or stdout).strip().splitlines()[-1:] or ["no output"]
        reason = f"test_partitions select exited {code}: {detail[0]}"
        return (
            {"fullSuite": True, "partitions": {}, "reason": reason,
             "planBuildMs": round(elapsed_ms, 3)},
            [reason],
        )
    try:
        payload = json.loads(stdout)
        if not isinstance(payload, dict) or not isinstance(payload.get("fullSuite"), bool):
            raise ValueError("missing boolean fullSuite")
        if not isinstance(payload.get("partitions"), dict) or not isinstance(
            payload.get("reason"), str
        ):
            raise ValueError("missing partitions or reason")
    except (ValueError, json.JSONDecodeError) as error:
        reason = f"test_partitions select returned invalid JSON: {error}"
        return (
            {"fullSuite": True, "partitions": {}, "reason": reason,
             "planBuildMs": round(elapsed_ms, 3)},
            [reason],
        )
    payload["planBuildMs"] = round(elapsed_ms, 3)
    return payload, []


def test_inventory(selector: Path, root: Path) -> tuple[dict[str, str], dict[str, list[str]], list[str]]:
    """Очікувані класи й execution-партиції з тієї самої ревізії."""
    class_to_group: dict[str, str] = {}
    group_to_classes: dict[str, list[str]] = {}
    problems: list[str] = []
    for group, arguments in PARTITION_LISTS.items():
        try:
            code, stdout, stderr, _ = _run_selector(
                selector, root, ["list", *arguments]
            )
        except (OSError, subprocess.SubprocessError) as error:
            problems.append(f"inventory list {group} failed: {error}")
            group_to_classes[group] = []
            continue
        if code != 0:
            detail = (stderr or stdout).strip().splitlines()[-1:] or ["no output"]
            problems.append(f"inventory list {group} exited {code}: {detail[0]}")
            group_to_classes[group] = []
            continue
        classes = [line.strip() for line in stdout.splitlines() if line.strip()]
        seen: set[str] = set()
        for name in classes:
            if not FQCN.fullmatch(name):
                problems.append(f"inventory list {group} returned an invalid class name: {name!r}")
                continue
            if name in seen:
                problems.append(f"inventory list {group} repeated a class name: {name}")
                continue
            seen.add(name)
            previous = class_to_group.get(name)
            if previous is not None and previous != group:
                problems.append(
                    f"ambiguous class name: {name} appears in both {previous} and {group}"
                )
                continue
            class_to_group[name] = group
        group_to_classes[group] = sorted(seen)
    return class_to_group, group_to_classes, problems


def _artifact_files(path: Path) -> tuple[dict[str, bytes] | None, list[str]]:
    """Читає XML-файли розпакованого артефакту або його zip."""
    problems: list[str] = []
    files: dict[str, bytes] = {}
    if path.is_dir():
        for candidate in sorted(path.rglob("*")):
            if not candidate.is_file():
                continue
            relative = candidate.relative_to(path).as_posix()
            if not relative.endswith(".xml"):
                continue
            try:
                files[relative] = candidate.read_bytes()
            except OSError as error:
                problems.append(f"{path.name}: cannot read {relative}: {error}")
        return files, problems
    if path.is_file() and path.suffix == ".zip":
        try:
            with zipfile.ZipFile(path) as archive:
                for member in archive.infolist():
                    if member.is_dir() or not member.filename.endswith(".xml"):
                        continue
                    relative = member.filename
                    if (
                        relative.startswith("/")
                        or "\\" in relative
                        or any(part in ("", ".", "..") for part in relative.split("/"))
                        or member.flag_bits & 1
                        or member.file_size > MAX_XML_BYTES
                    ):
                        problems.append(f"{path.name}: unsafe XML member {relative!r}")
                        continue
                    with archive.open(member) as stream:
                        content = stream.read(MAX_XML_BYTES + 1)
                    if len(content) > MAX_XML_BYTES:
                        problems.append(f"{path.name}: XML member exceeds size limit: {relative}")
                        continue
                    files[relative] = content
        except (OSError, zipfile.BadZipFile, KeyError, RuntimeError) as error:
            problems.append(f"{path.name}: unreadable artifact zip: {error}")
            return None, problems
        return files, problems
    return None, problems


def _parse_suite(
    content: bytes,
    expected_class: str,
    artifact: str,
    relative: str,
) -> tuple[list[dict], list[str], list[str]]:
    """Повертає збої, неоднозначності та неповноту одного XML-файлу."""
    failures: list[dict] = []
    ambiguous: list[str] = []
    incomplete: list[str] = []
    try:
        root = ET.fromstring(
            content, parser=ET.XMLParser(target=_NoDoctype())
        )
    except (ET.ParseError, LookupError, ValueError) as error:
        return [], [], [f"malformed JUnit XML {artifact}/{relative}: {error}"]
    if root.tag != "testsuite":
        return [], [], [f"{artifact}/{relative}: root is not testsuite"]
    if root.get("name") != expected_class:
        ambiguous.append(
            f"{artifact}/{relative}: suite name {root.get('name')!r} != {expected_class!r}"
        )
    try:
        declared = {
            key: int(root.attrib[key])
            for key in ("tests", "skipped", "failures", "errors")
        }
    except (KeyError, ValueError):
        incomplete.append(f"{artifact}/{relative}: suite counts are missing or non-numeric")
        declared = {key: 0 for key in ("tests", "skipped", "failures", "errors")}
    cases = root.findall("testcase")
    if declared["tests"] != len(cases):
        incomplete.append(
            f"{artifact}/{relative}: tests={declared['tests']} but {len(cases)} testcase elements"
        )
    if len(cases) == 0:
        incomplete.append(f"{artifact}/{relative}: suite executed no tests")
    seen_tests: set[str] = set()
    child_counts = {"skipped": 0, "failures": 0, "errors": 0}
    for case in cases:
        classname = case.get("classname")
        test_name = case.get("name")
        if classname != expected_class:
            ambiguous.append(
                f"{artifact}/{relative}: testcase classname {classname!r} != {expected_class!r}"
            )
        if not test_name or not test_name.strip():
            incomplete.append(f"{artifact}/{relative}: testcase has no name")
            continue
        if test_name in seen_tests:
            ambiguous.append(
                f"{artifact}/{relative}: duplicate testcase name {test_name!r} in {expected_class}"
            )
        seen_tests.add(test_name)
        skipped = case.findall("skipped")
        failure_markers = [*case.findall("failure"), *case.findall("error")]
        child_counts["skipped"] += len(skipped)
        if len(skipped) > 1:
            incomplete.append(
                f"{artifact}/{relative}: duplicate skipped marker in {expected_class}.{test_name}"
            )
        for marker in failure_markers:
            kind = marker.tag
            text = marker.get("message") or (marker.text or "")
            first_line = next((line.strip() for line in text.splitlines() if line.strip()), "")
            failures.append(
                {
                    "class": expected_class,
                    "test": test_name,
                    "kind": kind,
                    "artifact": artifact,
                    "message": first_line[:MAX_MESSAGE],
                }
            )
        child_counts["failures"] += len(case.findall("failure"))
        child_counts["errors"] += len(case.findall("error"))
    for key in ("skipped", "failures", "errors"):
        if declared[key] != child_counts[key]:
            incomplete.append(
                f"{artifact}/{relative}: {key}={declared[key]} but {child_counts[key]} markers"
            )
    if (declared["failures"] or declared["errors"]) and not failures:
        incomplete.append(
            f"{artifact}/{relative}: suite reports failures/errors without failing testcases"
        )
    return failures, ambiguous, incomplete


def scan_artifacts(
    artifacts_root: Path,
    class_to_group: dict[str, str],
    group_to_classes: dict[str, list[str]],
) -> dict:
    expected_artifacts = sorted(ARTIFACT_GROUPS)
    missing_artifacts: list[str] = []
    seen_artifacts: list[str] = []
    incomplete_xml: list[str] = []
    ambiguous_names: list[str] = []
    failures: list[dict] = []
    observed: dict[str, str] = {}
    xml_count = 0
    extra_entries: list[str] = []

    if artifacts_root.is_dir():
        for entry in sorted(artifacts_root.iterdir()):
            name = entry.name
            if name.endswith(".zip"):
                name = name[:-4]
            if name.startswith("test-results-") and name not in ARTIFACT_GROUPS:
                extra_entries.append(entry.name)
    else:
        incomplete_xml.append(f"artifacts directory is missing: {artifacts_root}")

    for artifact in expected_artifacts:
        directory = artifacts_root / artifact
        archive = artifacts_root / f"{artifact}.zip"
        if directory.exists() and archive.exists():
            ambiguous_names.append(f"{artifact}: both directory and zip are present")
            continue
        path = directory if directory.exists() else archive
        if not path.exists():
            missing_artifacts.append(artifact)
            continue
        seen_artifacts.append(artifact)
        files, problems = _artifact_files(path)
        incomplete_xml.extend(problems)
        if files is None:
            continue
        if not files:
            incomplete_xml.append(f"{artifact}: no JUnit XML files")
            continue
        allowed_groups = ARTIFACT_GROUPS[artifact]
        allowed_classes = {
            name for group in allowed_groups for name in group_to_classes.get(group, [])
        }
        for relative, content in sorted(files.items()):
            xml_count += 1
            parts = relative.split("/")
            if len(parts) != 2 or parts[0] != JUNIT_DIR or not (
                parts[1].startswith("TEST-") and parts[1].endswith(".xml")
            ):
                ambiguous_names.append(f"{artifact}/{relative}: unexpected XML path")
                continue
            expected_class = parts[1][len("TEST-"):-len(".xml")]
            if not FQCN.fullmatch(expected_class):
                ambiguous_names.append(
                    f"{artifact}/{relative}: invalid class name in XML filename"
                )
                continue
            if expected_class not in class_to_group:
                ambiguous_names.append(
                    f"{artifact}/{relative}: class is absent from the merge inventory"
                )
            if expected_class not in allowed_classes:
                ambiguous_names.append(
                    f"{artifact}/{relative}: class belongs to another JVM leg"
                )
            if expected_class in observed:
                ambiguous_names.append(
                    f"{artifact}/{relative}: duplicate XML for {expected_class} "
                    f"(already in {observed[expected_class]})"
                )
            else:
                observed[expected_class] = artifact
            xml_failures, xml_ambiguous, xml_incomplete = _parse_suite(
                content, expected_class, artifact, relative
            )
            failures.extend(xml_failures)
            ambiguous_names.extend(xml_ambiguous)
            incomplete_xml.extend(xml_incomplete)

    expected_classes = set(class_to_group)
    observed_classes = set(observed)
    missing_classes = sorted(expected_classes - observed_classes)
    for name in sorted(observed_classes - expected_classes):
        ambiguous_names.append(f"observed class is absent from merge inventory: {name}")

    return {
        "expectedArtifacts": expected_artifacts,
        "seenArtifacts": seen_artifacts,
        "missingArtifacts": missing_artifacts,
        "extraArtifacts": extra_entries,
        "xmlFiles": xml_count,
        "expectedClasses": len(expected_classes),
        "observedClasses": len(observed_classes),
        "missingClasses": missing_classes,
        "incompleteXml": incomplete_xml,
        "ambiguousNames": ambiguous_names,
        "observed": observed,
        "failures": failures,
    }


def validate_revision(root: Path, base_sha: str, head_sha: str, merge_sha: str) -> list[str]:
    problems: list[str] = []
    for label, value in (("base", base_sha), ("head", head_sha), ("merge", merge_sha)):
        if not SHA.fullmatch(value or ""):
            problems.append(f"{label} SHA is not a full lowercase hexadecimal SHA: {value!r}")
    if base_sha == head_sha or merge_sha in (base_sha, head_sha):
        problems.append("base, head and merge SHAs must be distinct revisions")
    if problems:
        return problems
    if not root.is_dir():
        return [f"checkout root is missing: {root}"]
    try:
        top = _git(root, "rev-parse", "--is-inside-work-tree").strip()
    except (ShadowError, subprocess.SubprocessError) as error:
        return [f"checkout root is not a git work tree: {error}"]
    if top != "true":
        return [f"checkout root is not a git work tree: {root}"]
    try:
        actual_head = _git(root, "rev-parse", "HEAD").strip()
    except (ShadowError, subprocess.SubprocessError) as error:
        return [f"cannot read checkout HEAD: {error}"]
    if actual_head != merge_sha:
        problems.append(f"checkout HEAD {actual_head} differs from tested merge SHA {merge_sha}")
    try:
        parents = _git(root, "show", "-s", "--format=%P", merge_sha).strip().split()
    except (ShadowError, subprocess.SubprocessError) as error:
        problems.append(f"cannot read merge commit {merge_sha}: {error}")
        parents = []
    if parents != [base_sha, head_sha]:
        problems.append(
            f"merge parents {parents} differ from [base {base_sha}, head {head_sha}]"
        )
    try:
        status = _git(root, "status", "--porcelain", "--untracked-files=no").strip()
    except (ShadowError, subprocess.SubprocessError) as error:
        problems.append(f"cannot read working tree status: {error}")
        status = ""
    if status:
        problems.append("checkout has uncommitted tracked changes")
    try:
        untracked = _git(
            root, "status", "--porcelain", "--untracked-files=all", "--",
            "app/src/test/java", "scripts/test_partitions.py", "scripts/test-changed.sh",
        ).strip()
    except (ShadowError, subprocess.SubprocessError):
        untracked = ""
    if untracked:
        problems.append("checkout has untracked files in the test/revision inputs")
    return problems


def build_report(
    *,
    root: Path,
    artifacts_root: Path,
    base_sha: str,
    head_sha: str,
    merge_sha: str,
    run_id: int,
    run_attempt: int,
    selector: Path | None = None,
) -> dict:
    selector = selector or _selector_path()
    revision_problems = validate_revision(root, base_sha, head_sha, merge_sha)
    changed: list[str] = []
    plan_problems: list[str] = []
    if not revision_problems:
        try:
            changed = changed_files(root, base_sha, merge_sha)
        except (ShadowError, subprocess.SubprocessError) as error:
            plan_problems.append(f"cannot diff base..merge: {error}")
            plan = {
                "fullSuite": True,
                "partitions": {},
                "reason": f"changed files unavailable: {error}",
                "planBuildMs": 0.0,
            }
        else:
            plan, plan_problems = build_plan(selector, root, changed)
    else:
        plan = {
            "fullSuite": True,
            "partitions": {},
            "reason": "revision mismatch: " + "; ".join(revision_problems),
            "planBuildMs": 0.0,
        }
    class_to_group, group_to_classes, inventory_problems = test_inventory(selector, root)
    inventory_problems.extend(plan_problems)
    evidence = scan_artifacts(artifacts_root, class_to_group, group_to_classes)
    evidence["revisionMismatch"] = revision_problems
    evidence["planErrors"] = inventory_problems
    observed = evidence.pop("observed")

    full_suite = bool(plan.get("fullSuite"))
    if full_suite:
        effective_partitions = {
            group: sorted(group_to_classes.get(group, []))
            for group in PARTITION_LISTS
            if group_to_classes.get(group)
        }
        selected_classes = sorted(class_to_group)
    else:
        effective_partitions = {
            group: sorted(classes)
            for group, classes in sorted(plan.get("partitions", {}).items())
            if classes
        }
        selected_classes = sorted({
            name for classes in effective_partitions.values() for name in classes
        })
    selected_set = set(selected_classes)
    unknown_selected = sorted(selected_set - set(class_to_group))
    if unknown_selected:
        evidence["ambiguousNames"].append(
            "plan selected classes absent from merge inventory: " + ", ".join(unknown_selected)
        )
    plan.update(
        {
            "changedFiles": changed,
            "classes": selected_classes,
            "effectivePartitions": effective_partitions,
        }
    )

    in_selection: list[dict] = []
    outside_selection: list[dict] = []
    for failure in sorted(
        evidence["failures"],
        key=lambda item: (item["class"], item["test"], item["artifact"], item["kind"]),
    ):
        record = dict(failure, classname=failure["class"])
        if full_suite or failure["class"] in selected_set:
            in_selection.append(record)
        else:
            outside_selection.append(record)
    evidence["observedFailures"] = len(in_selection) + len(outside_selection)
    evidence["failures"] = sorted(
        evidence["failures"],
        key=lambda item: (item["class"], item["test"], item["artifact"], item["kind"]),
    )

    hard_problems = (
        revision_problems
        or evidence["missingArtifacts"]
        or evidence["extraArtifacts"]
        or evidence["missingClasses"]
        or evidence["incompleteXml"]
        or evidence["ambiguousNames"]
        or evidence["planErrors"]
    )
    if hard_problems:
        outcome = "unknown"
        fast_mode_action = "fallback-full"
        reasons = []
        if revision_problems:
            reasons.append("revision mismatch: " + "; ".join(revision_problems))
        if evidence["missingArtifacts"]:
            reasons.append("missing artifact(s): " + ", ".join(evidence["missingArtifacts"]))
        if evidence["extraArtifacts"]:
            reasons.append("unexpected artifact(s): " + ", ".join(evidence["extraArtifacts"]))
        if evidence["missingClasses"]:
            reasons.append(
                f"{len(evidence['missingClasses'])} expected class(es) have no JUnit XML"
            )
        if evidence["incompleteXml"]:
            reasons.append(
                f"{len(evidence['incompleteXml'])} incomplete XML evidence item(s)"
            )
        if evidence["ambiguousNames"]:
            reasons.append(
                f"{len(evidence['ambiguousNames'])} ambiguous evidence item(s)"
            )
        if evidence["planErrors"]:
            reasons.append("plan/inventory errors: " + "; ".join(evidence["planErrors"]))
    elif outside_selection:
        outcome = "missed-failure"
        fast_mode_action = "block"
        reasons = [
            "observed failure(s) outside selection: "
            + ", ".join(f"{item['class']}.{item['test']}" for item in outside_selection)
        ]
    else:
        outcome = "matches"
        fast_mode_action = "none"
        reasons = [
            "evidence complete and every observed failure is inside the plan"
        ]

    return {
        "schema": 1,
        "kind": "ci-test-selection-shadow",
        "issuesMergeVerdict": False,
        "revision": {
            "baseSha": base_sha,
            "headSha": head_sha,
            "mergeSha": merge_sha,
        },
        "run": {"id": run_id, "attempt": run_attempt},
        "plan": plan,
        "evidence": evidence,
        "failures": {
            "inSelection": in_selection,
            "outsideSelection": outside_selection,
        },
        "outcome": outcome,
        "outcomeReasons": reasons,
        "fastModeAction": fast_mode_action,
    }


def summary_markdown(report: dict) -> str:
    plan = report["plan"]
    evidence = report["evidence"]
    lines = [
        "## Тіньовий звіт вибору JVM-тестів",
        "",
        "Це не merge verdict і не запуск тестів; звіт лише зіставляє план із "
        "наявними JUnit XML.",
        "",
        f"- Ревізії: base `{report['revision']['baseSha']}`, "
        f"head `{report['revision']['headSha']}`, "
        f"merge `{report['revision']['mergeSha']}`",
        f"- Run: `{report['run']['id']}`, attempt `{report['run']['attempt']}`",
        f"- Результат: **{report['outcome']}** "
        f"(fast mode: `{report['fastModeAction']}`)",
        f"- План: fullSuite=`{plan['fullSuite']}`, причина: {plan['reason']}",
        f"- Час побудови плану: {plan['planBuildMs']} ms",
        f"- Класів у виборці: {len(plan['classes'])}",
    ]
    if plan["classes"]:
        lines.append("- Класи: " + ", ".join(f"`{name}`" for name in plan["classes"]))
    for group, classes in plan.get("effectivePartitions", {}).items():
        lines.append(f"- Партиція `{group}`: {len(classes)} клас(ів)")
        if classes:
            lines.append("  - " + ", ".join(f"`{name}`" for name in classes))
    lines.extend(
        [
            f"- Артефакти: {len(evidence['seenArtifacts'])}/"
            f"{len(evidence['expectedArtifacts'])}, XML: {evidence['xmlFiles']}",
            f"- Класи в XML: {evidence['observedClasses']}/"
            f"{evidence['expectedClasses']}",
            f"- Збої: у виборці {len(report['failures']['inSelection'])}, "
            f"поза виборкою {len(report['failures']['outsideSelection'])}",
        ]
    )
    for label in ("missingArtifacts", "extraArtifacts", "missingClasses"):
        values = evidence.get(label, [])
        if values:
            lines.append(f"- {label}: " + ", ".join(f"`{value}`" for value in values))
    for label in ("incompleteXml", "ambiguousNames", "revisionMismatch", "planErrors"):
        values = evidence.get(label, [])
        if values:
            lines.append(f"- {label}:")
            lines.extend(f"  - {value}" for value in values)
    for label, title in (
        ("inSelection", "Збої в межах виборки"),
        ("outsideSelection", "Збої поза виборкою"),
    ):
        lines.append(f"- {title}: {len(report['failures'][label])}")
        for item in report["failures"][label]:
            lines.append(
                f"  - `{item['class']}.{item['test']}` ({item['kind']}, "
                f"`{item['artifact']}`): {item['message']}"
            )
    lines.append("- Причини результату:")
    lines.extend(f"  - {reason}" for reason in report["outcomeReasons"])
    return "\n".join(lines) + "\n"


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
        raise ShadowError(
            "job log does not name exactly one tested merge revision "
            f"(fetch={len(fetch_lines)}, checkout={len(checkout_lines)})"
        )
    merge_sha, pr_number = fetch_lines[0]
    short_merge, head_sha, base_sha = checkout_lines[0]
    if not merge_sha.startswith(short_merge) or len(short_merge) < 7:
        raise ShadowError("job log merge SHA does not match its checkout prefix")
    if len({base_sha, head_sha, merge_sha}) != 3:
        raise ShadowError("job log merge revision is not distinct from base/head")
    return {
        "baseSha": base_sha,
        "headSha": head_sha,
        "mergeSha": merge_sha,
        "prNumber": pr_number,
    }


def _gh(gh: str, endpoint: str, *, raw: bool = False) -> bytes | str:
    command = [gh, "api"]
    if raw:
        command.append("--allow-escape-sequences")
    command.append(endpoint)
    try:
        result = subprocess.run(
            command, capture_output=True, timeout=60
        )
    except (OSError, subprocess.SubprocessError) as error:
        raise ShadowError(f"cannot run {gh}: {error}")
    if result.returncode != 0:
        detail = result.stderr.decode("utf-8", "replace").strip().splitlines()
        last = detail[-1] if detail else "no stderr"
        raise ShadowError(f"gh api {endpoint} failed: {last}")
    if raw:
        return result.stdout.decode("utf-8", "replace").lstrip("\ufeff")
    try:
        return json.loads(result.stdout.decode("utf-8"))
    except (UnicodeDecodeError, json.JSONDecodeError) as error:
        raise ShadowError(f"gh api {endpoint} returned invalid JSON: {error}")


def resolve_run(run_id: int, repo: str, gh: str = "gh") -> ResolvedRun:
    run = _gh(gh, f"repos/{repo}/actions/runs/{run_id}")
    if not isinstance(run, dict):
        raise ShadowError("run API returned a non-object")
    attempt = run.get("run_attempt")
    if not isinstance(attempt, int) or attempt < 1:
        raise ShadowError("run API did not return a positive run_attempt")
    if run.get("event") != "pull_request":
        return ResolvedRun(
            False, f"source run event is {run.get('event')!r}, not pull_request",
            run_id, attempt,
        )
    if attempt != 1:
        return ResolvedRun(
            False, "artifact names cannot identify the attempt of a rerun",
            run_id, attempt,
        )
    if run.get("status") != "completed":
        raise ShadowError(f"source run is not completed: {run.get('status')!r}")
    jobs_payload = _gh(
        gh, f"repos/{repo}/actions/runs/{run_id}/attempts/{attempt}/jobs?per_page=100"
    )
    jobs = jobs_payload.get("jobs", []) if isinstance(jobs_payload, dict) else []
    pure_jobs = [job for job in jobs if job.get("name") == "Pure JVM"]
    if not pure_jobs:
        return ResolvedRun(
            False, "source run has no Pure JVM job (standard JVM matrix did not run)",
            run_id, attempt,
        )
    if len(pure_jobs) != 1:
        raise ShadowError("source run has more than one Pure JVM job")
    job = pure_jobs[0]
    if job.get("conclusion") == "skipped":
        return ResolvedRun(
            False, "Pure JVM job was skipped (standard JVM matrix did not run)",
            run_id, attempt,
        )
    if job.get("status") != "completed" or not job.get("id"):
        raise ShadowError("Pure JVM job has no completed job log")
    log = _gh(gh, f"repos/{repo}/actions/jobs/{job['id']}/logs", raw=True)
    parsed = parse_merge_log(log)
    head_from_run = run.get("head_sha")
    if not isinstance(head_from_run, str) or parsed["headSha"] != head_from_run:
        raise ShadowError(
            f"tested head {parsed['headSha']} differs from run head_sha {head_from_run!r}"
        )
    return ResolvedRun(
        True,
        "resolved tested merge revision from Pure JVM checkout log",
        run_id,
        attempt,
        parsed["baseSha"],
        parsed["headSha"],
        parsed["mergeSha"],
        parsed["prNumber"],
    )


def _append_summary(path: Path, text: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("a", encoding="utf-8") as stream:
        stream.write(text)


def _resolve_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description="Resolve the tested base/head/merge revision of an existing CI run."
    )
    parser.add_argument("--run-id", type=int, required=True)
    parser.add_argument("--repo", default="Samuel-Ku/slukhayka")
    parser.add_argument("--gh", default="gh")
    parser.add_argument("--github-output", type=Path)
    parser.add_argument("--summary", type=Path)
    return parser


def _report_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description="Read-only shadow report over existing standard JVM JUnit XML artifacts."
    )
    parser.add_argument("--root", type=Path, required=True)
    parser.add_argument("--artifacts", type=Path, required=True)
    parser.add_argument("--base-sha", required=True)
    parser.add_argument("--head-sha", required=True)
    parser.add_argument("--merge-sha", required=True)
    parser.add_argument("--run-id", type=int, required=True)
    parser.add_argument("--run-attempt", type=int, required=True)
    parser.add_argument("--selector", type=Path)
    parser.add_argument("--output", type=Path)
    parser.add_argument("--summary", type=Path)
    return parser


def _main_resolve(arguments: list[str]) -> int:
    args = _resolve_parser().parse_args(arguments)
    try:
        if args.run_id < 1:
            raise ShadowError("--run-id must be positive")
        result = resolve_run(args.run_id, args.repo, args.gh)
    except ShadowError as error:
        print(f"shadow report error: {error}", file=sys.stderr)
        if args.summary:
            _append_summary(
                args.summary,
                "## Тіньовий звіт вибору JVM-тестів\n\n"
                f"Невідомо: {error}. Це не merge verdict.\n",
            )
        return 2
    values = {
        "applicable": "true" if result.applicable else "false",
        "run-id": str(result.run_id),
        "run-attempt": str(result.run_attempt),
        "reason": result.reason,
    }
    if result.applicable:
        values.update(
            {
                "base-sha": result.base_sha,
                "head-sha": result.head_sha,
                "merge-sha": result.merge_sha,
                "pr-number": str(result.pr_number or ""),
            }
        )
    if args.github_output:
        args.github_output.parent.mkdir(parents=True, exist_ok=True)
        with args.github_output.open("a", encoding="utf-8") as stream:
            for key, value in values.items():
                stream.write(f"{key}={value}\n")
    else:
        print(json.dumps(values, ensure_ascii=False, sort_keys=True))
    if args.summary and not result.applicable:
        _append_summary(
            args.summary,
            "## Тіньовий звіт вибору JVM-тестів\n\n"
            f"Не застосовно: {result.reason}. Це не merge verdict.\n",
        )
    return 0


def _main_report(arguments: list[str]) -> int:
    args = _report_parser().parse_args(arguments)
    if args.run_id < 1 or args.run_attempt < 1:
        print("shadow report error: --run-id and --run-attempt must be positive",
              file=sys.stderr)
        return 2
    report = build_report(
        root=args.root,
        artifacts_root=args.artifacts,
        base_sha=args.base_sha,
        head_sha=args.head_sha,
        merge_sha=args.merge_sha,
        run_id=args.run_id,
        run_attempt=args.run_attempt,
        selector=args.selector,
    )
    rendered = json.dumps(report, ensure_ascii=False, indent=2, sort_keys=True) + "\n"
    if args.output:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(rendered, encoding="utf-8")
    print(rendered, end="")
    if args.summary:
        _append_summary(args.summary, summary_markdown(report))
    return {"matches": 0, "missed-failure": 1, "unknown": 2}[report["outcome"]]


def main(argv: list[str] | None = None) -> int:
    arguments = list(sys.argv[1:] if argv is None else argv)
    if arguments and arguments[0] == "report":
        return _main_report(arguments[1:])
    if arguments and arguments[0] == "resolve":
        return _main_resolve(arguments[1:])
    print(
        "usage: ci_test_selection_shadow.py report ... | resolve ...",
        file=sys.stderr,
    )
    return 2


if __name__ == "__main__":
    raise SystemExit(main())
