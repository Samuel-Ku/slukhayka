"""Read-only receipt checks. A miss leaves the original command enabled.

The v5 issuer posts a commit status on the exact merge SHA with the scope's
context, the current Actions run URL, and the description returned by
jvm_receipt_description. The authority is GitHub's owner-issued status.

Build the expected scope from the trusted run and its frozen class assignment.
The inventory is sorted, UTF-8, and LF-terminated, with one FQCN per line.
The committed document is compact JSON with sorted keys. Its report digests
bind the exact downloaded archive bytes to the attestation.

The JVM workflow still runs every hosted group. A future caller must apply the
existing trusted-PR gate, preserve hosted results once started, and verify
report contents through the existing gates before a receipt can replace work.
"""
from dataclasses import dataclass
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys


REPOSITORY = "Samuel-Ku/slukhayka"


@dataclass(frozen=True)
class JvmReceiptScope:
    """Expected identity from GitHub and the selector for this attempt."""

    merge_sha: str
    run_id: int
    run_attempt: int
    group: str
    classes: tuple[str, ...]
    needs_worker_ids: bool = False


    @property
    def context(self) -> str:
        return f"router-v5/{self.run_id}/{self.run_attempt}/{self.group}"


def jvm_receipt_description(scope: JvmReceiptScope, reports: dict[str, Path]) -> str:
    """Describe the exact report archives an owner is attesting to.

    The keys are GitHub artifact names. Each path points to an opaque archive of
    that artifact. Report content remains subject to the existing CI gates.
    """
    required = {f"test-results-{scope.group}", f"kover-{scope.group}"}
    if scope.needs_worker_ids:
        required.add(f"worker-ids-{scope.group}")
    if reports.keys() != required:
        raise ValueError("JVM report set differs from the group requirements")
    if not scope.classes or len(set(scope.classes)) != len(scope.classes):
        raise ValueError("JVM receipt requires a nonempty inventory of distinct classes")
    if any(not name or "\r" in name or "\n" in name for name in scope.classes):
        raise ValueError("JVM receipt requires one class name per line")

    report_digests = {}
    for name, path in reports.items():
        with path.open("rb") as report:
            if not report.read(1):
                raise ValueError(f"Empty JVM report archive: {name}")
            report.seek(0)
            report_digests[name] = hashlib.file_digest(report, "sha256").hexdigest()

    inventory = ("\n".join(sorted(scope.classes)) + "\n").encode()
    document = {
        "repository": REPOSITORY,
        "run_id": scope.run_id,
        "run_attempt": scope.run_attempt,
        "merge_sha": scope.merge_sha,
        "group": scope.group,
        "classes_sha256": hashlib.sha256(inventory).hexdigest(),
        "reports": report_digests,
    }
    manifest = json.dumps(document, sort_keys=True, separators=(",", ":")).encode()
    return "sha256:" + hashlib.sha256(manifest).hexdigest()


def _owner_success(statuses, context, sha, run):
    for item in statuses:
        if item.get("context") == context:
            if (
                item.get("state") == "success"
                and item.get("sha") == sha
                and (item.get("creator") or {}).get("login") == "Samuel-Ku"
                and item.get("target_url") == f"https://github.com/{REPOSITORY}/actions/runs/{run}"
            ):
                return item
            break
    return None


def check_jvm(scope: JvmReceiptScope, reports: dict[str, Path]) -> bool:
    """Fetch owner attestations for the expected merge and verify the reports."""
    if not re.fullmatch(r"[a-f0-9]{40}", scope.merge_sha):
        return False
    try:
        statuses = _github_statuses(scope.merge_sha)
        status = _owner_success(statuses, scope.context, scope.merge_sha, scope.run_id)
        if status is None:
            return False
        return status.get("description") == jvm_receipt_description(scope, reports)
    except (OSError, ValueError, TypeError, AttributeError, subprocess.SubprocessError):
        return False


def verified(statuses, sha, run, task):
    return _owner_success(statuses, f"router-v2/{run}/1/{task}", sha, run) is not None


def _github_statuses(sha):
    # GitHub's status list may omit the SHA. This endpoint is scoped to the
    # exact merge commit, never to the PR head or a moving ref.
    raw = subprocess.check_output(
        ["gh", "api", "--hostname", "github.com", f"repos/{REPOSITORY}/commits/{sha}/statuses?per_page=100"],
        text=True, timeout=10,
    )
    return [dict(item, sha=item.get("sha", sha)) for item in json.loads(raw)]


def main(task):
    sha = os.environ["GITHUB_SHA"]
    run = os.environ["GITHUB_RUN_ID"]
    try:
        if verified(_github_statuses(sha), sha, run, task):
            with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as output:
                print("verified=true", file=output)
            print(f"Verified router-v2/{run}/1/{task} on {sha}")
    except (OSError, ValueError, TypeError, KeyError, AttributeError, subprocess.SubprocessError):
        print("No verified receipt. Running on GitHub.")


if __name__ == "__main__":
    main(sys.argv[1])
