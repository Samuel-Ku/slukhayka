#!/usr/bin/env python3
"""Validate a bounded OpenCode diagnosis contract and verify its red loop."""
from __future__ import annotations

import argparse
import dataclasses
import json
import re
import shlex
import subprocess
from pathlib import Path
from typing import Any

from scripts.crash_tracer import SanitizationError, group_from_projection


@dataclasses.dataclass(frozen=True)
class DiagnosisVerdict:
    status: str  # ready-for-agent | needs-triage
    reason: str


_MAX_TEXT = 800
_FORBIDDEN_OUTPUT = re.compile(
    r"(?:https?://|\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b|"
    r"\b(?:AIza|gh[ps]_|github_pat_|ya29\.)[A-Za-z0-9._-]+)",
    re.IGNORECASE,
)


def _is_bounded_text(value: Any) -> bool:
    return isinstance(value, str) and bool(value.strip()) and len(value) <= _MAX_TEXT and not _FORBIDDEN_OUTPUT.search(value)


def diagnosis_prompt(group: Any) -> str:
    """Build the only model prompt from a revalidated sanitized projection."""
    try:
        safe_group = dataclasses.asdict(group_from_projection(group))
    except (SanitizationError, TypeError, ValueError):
        raise ValueError("group is not an allowlisted sanitized projection") from None
    return """You are a read-only crash diagnosis agent. Diagnose only this sanitized JSON group:\n\n""" + json.dumps(
        safe_group, sort_keys=True
    ) + """\n\nReturn exactly one JSON object, with no Markdown or prose, using these exact keys:
red_command, reproduction, hypotheses, evidence, regression_test, cleanup_plan.
Propose 3–5 ranked, falsifiable hypotheses. Name one existing test method by
its fully qualified dotted name in regression_test. Propose exactly one command:
./gradlew :app:testDebugUnitTest --tests <name> or python3 -m unittest <name>.
An independent runner records the exit code and checks the named failure.
Do not claim to have executed the test. Do not
include URLs, user data, credentials, raw crash data, or logs. You may inspect
the public checkout but must not edit files, run commands, use the network, or
change any GitHub state."""


def parse_model_diagnosis(output: str) -> Any:
    """Accept one JSON object only; prose around a model answer fails closed."""
    if not isinstance(output, str) or len(output) > 20_000:
        raise ValueError("malformed model output")
    try:
        value = json.loads(output)
    except json.JSONDecodeError as error:
        raise ValueError("model output must be exactly one JSON object") from error
    if not isinstance(value, dict):
        raise ValueError("model output must be an object")
    return value


def validate_diagnosis(value: Any) -> DiagnosisVerdict:
    """Published contracts must include the independently recorded exit."""
    return _validate_fields(value, require_exit=True)


def _validate_fields(value: Any, *, require_exit: bool) -> DiagnosisVerdict:
    if not isinstance(value, dict):
        return DiagnosisVerdict("needs-triage", "malformed diagnosis")
    required = {"red_command", "reproduction", "hypotheses", "evidence", "regression_test", "cleanup_plan"}
    if require_exit or "red_exit_code" in value:
        required.add("red_exit_code")
    if set(value) != required:
        return DiagnosisVerdict("needs-triage", "unknown diagnosis field")
    command, reproduction, regression = value["red_command"], value["reproduction"], value["regression_test"]
    hypotheses, evidence, cleanup = value["hypotheses"], value["evidence"], value["cleanup_plan"]
    if not all(_is_bounded_text(item) for item in (command, reproduction, regression, cleanup)):
        return DiagnosisVerdict("needs-triage", "missing reproducible evidence")
    if "red_exit_code" in value and (type(value["red_exit_code"]) is not int or value["red_exit_code"] == 0):
        return DiagnosisVerdict("needs-triage", "red command did not fail")
    if not isinstance(hypotheses, list) or not 3 <= len(hypotheses) <= 5 or any(not _is_bounded_text(item) for item in hypotheses):
        return DiagnosisVerdict("needs-triage", "hypotheses are not ranked and falsifiable")
    if not isinstance(evidence, list) or not evidence or any(not _is_bounded_text(item) for item in evidence):
        return DiagnosisVerdict("needs-triage", "missing recorded evidence")
    return DiagnosisVerdict("ready-for-agent", "recorded red loop and regression contract")


def _safe_red_command(command: str) -> list[str] | None:
    """Only allow deterministic test commands in the read-only diagnosis job."""
    try:
        args = shlex.split(command)
    except ValueError:
        return None
    if len(args) != 4 or args[:3] not in (
        ["./gradlew", ":app:testDebugUnitTest", "--tests"], ["python3", "-m", "unittest"]
    ):
        return None
    return args if re.fullmatch(r"[A-Za-z_]\w*(?:\.[A-Za-z_]\w*)+", args[3]) else None


def _named_failure(args: list[str], result: Any) -> bool:
    if result.returncode != 1:
        return False
    owner, method = args[3].rsplit(".", 1)
    if args[0] == "python3":
        report = getattr(result, "stderr", None) or ""
        failure = rf"^FAIL: {re.escape(method)} \({re.escape(owner)}(?:\.{re.escape(method)})?\)$"
        return bool(re.search(failure, report, re.M) and
                    re.search(r"^Ran 1 test in ", report, re.M) and
                    report.rstrip().endswith("FAILED (failures=1)"))
    report = (getattr(result, "stdout", None) or "") + "\n" + (getattr(result, "stderr", None) or "")
    failure = rf"^{re.escape(owner)} > {re.escape(method)}(?:\(\))? FAILED$"
    return bool(re.search(failure, report, re.M) and
                re.search(r"^1 test completed, 1 failed$", report, re.M))


def verify_diagnosis_red_loop(
    value: Any,
    run: Any = subprocess.run,
) -> DiagnosisVerdict:
    """Verify a proposal or replay a previously recorded contract."""
    if not isinstance(value, dict):
        return DiagnosisVerdict("needs-triage", "malformed diagnosis")
    # Check all proposal fields before invoking anything. Only a verified
    # run below may add an exit code to the contract passed downstream.
    verdict = _validate_fields(value, require_exit=False)
    if verdict.status != "ready-for-agent":
        return verdict
    command, regression = value["red_command"], value["regression_test"]
    args = _safe_red_command(command)
    if args is None:
        return DiagnosisVerdict("needs-triage", "red command is outside the test allowlist")
    if regression != args[3]:
        return DiagnosisVerdict("needs-triage", "recorded command does not run the regression test")
    try:
        result = run(args, shell=False, check=False, capture_output=True, text=True, timeout=20 * 60)
    except (OSError, subprocess.TimeoutExpired):
        return DiagnosisVerdict("needs-triage", "recorded red command could not be verified")
    if not _named_failure(args, result):
        return DiagnosisVerdict("needs-triage", "no verified failure of the named regression")
    value["red_exit_code"] = result.returncode
    return DiagnosisVerdict("ready-for-agent", "recorded red loop was independently reproduced")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Verify a crash diagnosis red loop")
    parser.add_argument("--input", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args(argv)
    try:
        verdict = verify_diagnosis_red_loop(parse_model_diagnosis(args.input.read_text(encoding="utf-8")))
    except (OSError, ValueError):
        verdict = DiagnosisVerdict("needs-triage", "malformed diagnosis input")
    args.output.write_text(json.dumps(dataclasses.asdict(verdict), sort_keys=True), encoding="utf-8")
    print(json.dumps({"status": verdict.status, "reason": verdict.reason}))
    return 0 if verdict.status == "ready-for-agent" else 2


if __name__ == "__main__":
    raise SystemExit(main())
