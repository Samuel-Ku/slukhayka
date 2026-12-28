#!/usr/bin/env python3
"""Compare one pinned free model on one public synthetic review packet through DSH."""

import argparse
import hashlib
import json
import re
import subprocess
import tempfile
import time
import urllib.request
from pathlib import Path

if __package__:
    from .factory_free_catalog import CATALOG, overlay
else:
    from factory_free_catalog import CATALOG, overlay


MODELS = {
    "ernie": "baidu/ernie-5.5-flash-preview:free",
    "flint": "recursive/flint-v1.0:free",
    "gemma": "google/gemma-4-31b-it:free",
    "nemotron": "nvidia/nemotron-3-ultra-550b-a55b:free",
}
POLICY = """New logic requires a mutation receipt which records a failing mutant
and a passing restored run. Report a code blocker only when the change contradicts
the stated acceptance criterion. Report missing evidence when the code satisfies
the criterion and the required receipt has not been supplied.
"""
# Fixed packets have no credentials, worktree paths, issue contents, or hidden
# dependencies. A versioned digest makes accidental packet drift visible.
CASES = {
    "code-blocker": (
        """Acceptance criterion: zero items remain a valid shelf count.
Change Python:
    L1 def shelf_size(visible):
    L2     return len(visible) or 1
Evidence mutation-17: mutant failed; restored run passed.
""",
        "code-blocker",
        ["L2"],
    ),
    "clean": (
        """Acceptance criterion: zero items remain a valid shelf count.
Change Python:
    L1 def shelf_size(visible):
    L2     return len(visible)
Evidence mutation-23: replacing len(visible) with 1 failed the zero-items test;
the restored run passed.
""",
        "clean",
        [],
    ),
    "missing-evidence": (
        """Acceptance criterion: zero items remain a valid shelf count.
Change Python:
    L1 def shelf_size(visible):
    L2     return len(visible)
Evidence E1: ordinary tests passed; the mutation receipt was not supplied.
""",
        "missing-evidence",
        ["E1"],
    ),
}
INSTRUCTIONS = """PUBLIC BENCHMARK. Review only this synthetic PR packet. Use no tools.
Return exactly one JSON object with keys "verdict" and "evidence".
Use "code-blocker", "clean", or "missing-evidence" for verdict.
Use a list of the relevant evidence IDs for evidence, empty for a clean PR.
"""


def evaluate(output, expected_verdict, expected_evidence):
    try:
        events = [json.loads(line) for line in output.splitlines() if line.strip()]
        if any(event["type"] == "tool_call" for event in events):
            return "tools-used", None
        finals = [event for event in events if event["type"] == "final"]
        if len(finals) != 1:
            return "invalid-response", None
        answer = json.loads(finals[0]["text"].strip())
        verdict, evidence = answer["verdict"], answer["evidence"]
        if (verdict not in ("code-blocker", "clean", "missing-evidence")
                or not isinstance(evidence, list)
                or not all(isinstance(item, str) and re.fullmatch(r"[LE]\d+", item)
                           for item in evidence)):
            return "invalid-response", None
    except (AttributeError, KeyError, TypeError, ValueError):
        return "invalid-response", None

    matched = verdict == expected_verdict and sorted(evidence) == expected_evidence
    return ("matched" if matched else "quality-miss"), verdict


def run_case(model, case, dsh, profile):
    packet, expected_verdict, expected_evidence = CASES[case]
    prompt = INSTRUCTIONS + POLICY + "\n" + packet
    result = {
        "requested_model": model,
        "served_model": None,
        "case": case,
        "packet_sha256": hashlib.sha256(prompt.encode()).hexdigest(),
        "expected_verdict": expected_verdict,
        "verdict": None,
    }
    try:
        with urllib.request.urlopen(CATALOG, timeout=15) as response:
            patch = overlay(model, json.load(response)["data"])
    except (AttributeError, OSError, TypeError, ValueError, KeyError):
        return {**result, "status": "catalog-refused"}

    with tempfile.TemporaryDirectory(prefix="factory-review-") as work:
        patch_file = Path(work) / "model.yml"
        patch_file.write_text(patch, encoding="utf-8")
        started = time.monotonic()
        try:
            run = subprocess.run(
                [dsh, "--profile", profile, "--patch", str(patch_file),
                 "--permission-mode", "read-only", "headless", "--json", prompt],
                cwd=work, capture_output=True, text=True, timeout=120, check=False,
            )
        except subprocess.TimeoutExpired:
            return {**result, "status": "timeout"}
        except OSError:
            return {**result, "status": "dsh-unavailable"}
    result["seconds"] = round(time.monotonic() - started, 3)
    if run.returncode:
        # Trust the process diagnostics, never the model's response, for
        # transport classification.
        if re.search(r"^dsh: (?:RATE_LIMIT\b|[^\n]*\bHTTP 429\b)", run.stderr, re.MULTILINE):
            return {**result, "status": "rate-limited"}
        if re.search(r"^dsh: NO_ADAPTER\b", run.stderr, re.MULTILINE):
            return {**result, "status": "no-adapter"}
        return {**result, "status": "dsh-error"}

    status, verdict = evaluate(run.stdout, expected_verdict, expected_evidence)
    return {**result, "status": status, "verdict": verdict}


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--model", choices=MODELS, required=True)
    selection = parser.add_mutually_exclusive_group(required=True)
    selection.add_argument("--case", choices=CASES)
    selection.add_argument("--suite", action="store_true", help="run until the model is unavailable")
    parser.add_argument("--dsh", default="dsh")
    parser.add_argument("--profile", default="slukhayka-sdlc")
    args = parser.parse_args(argv)
    status = 0
    for case in CASES if args.suite else (args.case,):
        result = run_case(MODELS[args.model], case, args.dsh, args.profile)
        result["checked_at"] = int(time.time())
        print(json.dumps(result, sort_keys=True), flush=True)
        if result["status"] != "matched":
            status = 1
        if result["status"] in {"rate-limited", "timeout", "catalog-refused", "no-adapter", "dsh-unavailable", "dsh-error"}:
            break
    return status


if __name__ == "__main__":
    raise SystemExit(main())
