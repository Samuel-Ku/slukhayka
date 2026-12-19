#!/usr/bin/env python3
"""Inspect, reserve or hand off issue work across this repository's worktrees."""

import argparse
from contextlib import contextmanager
from datetime import datetime, timezone
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile


ORIGIN = re.compile(
    r"(?:https://github\.com/|ssh://git@github\.com/|git@github\.com:)"
    r"([a-z0-9._-]+/[a-z0-9._-]+?)(?:\.git)?/?",
    re.IGNORECASE | re.ASCII,
)
HEAD_SHA = re.compile(r"[0-9a-f]{40}")
RECEIPT_FIELDS = {
    "operation", "repository", "issue", "pr", "fromOwner", "toOwner",
    "headSha", "isDraft", "claimSha256", "readyOwner",
}


def json_bytes(record):
    return (json.dumps(record, ensure_ascii=False, indent=2) + "\n").encode("utf-8")


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def owner_id(value):
    return isinstance(value, str) and bool(value) and value == value.strip()


def read_claim(path):
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return {"issue": path.stem, "status": "occupied-unreadable"}


def github_repository():
    url = subprocess.check_output(["git", "remote", "get-url", "origin"], text=True).strip()
    match = ORIGIN.fullmatch(url)
    if not match:
        raise ValueError("handoff requires a GitHub origin")
    return match[1]


def pr_state(repository, pr, issue):
    raw = subprocess.check_output([
        "gh", "pr", "view", str(pr), "--repo", repository, "--json",
        "number,url,state,isDraft,headRefOid,closingIssuesReferences",
    ], text=True, timeout=15)
    pull = json.loads(raw)
    root = f"https://github.com/{repository.lower()}"
    if (not isinstance(pull, dict) or pull.get("number") != pr
            or str(pull.get("url", "")).lower() != f"{root}/pull/{pr}"
            or pull.get("state") != "OPEN" or type(pull.get("isDraft")) is not bool):
        raise ValueError("handoff requires the exact open PR on this GitHub origin")
    references = pull.get("closingIssuesReferences")
    if not isinstance(references, list) or not any(
        isinstance(item, dict) and item.get("number") == issue
        and str(item.get("url", "")).lower() == f"{root}/issues/{issue}"
        for item in references
    ):
        raise ValueError(f"PR #{pr} is not linked to issue #{issue} on this origin")
    head = pull.get("headRefOid")
    if not isinstance(head, str) or not HEAD_SHA.fullmatch(head):
        raise ValueError("GitHub did not report a full PR head SHA")
    return head, pull["isDraft"]


def claim_snapshot(path, issue, owner):
    raw = path.read_bytes()
    claim = json.loads(raw)
    if (not isinstance(claim, dict) or type(claim.get("issue")) is not int
            or claim["issue"] != issue or not isinstance(claim.get("reservation"), str)
            or not claim["reservation"]):
        raise ValueError("claim is unreadable or has no reservation identity")
    if claim.get("ownerThread") != owner:
        raise ValueError("claim owner differs from the handoff owner")
    return claim, sha256(raw)


def handoff_preview(registry, args):
    if not owner_id(args.from_owner) or not owner_id(args.to_owner):
        raise ValueError("handoff requires explicit owner IDs")
    if args.from_owner == args.to_owner:
        raise ValueError("handoff requires different owners")
    if args.ready_owner is not None and not owner_id(args.ready_owner):
        raise ValueError("ready owner must be an explicit owner ID")
    repository = github_repository()
    _, fingerprint = claim_snapshot(
        registry / f"{args.issue}.json", args.issue, args.from_owner,
    )
    head, draft = pr_state(repository, args.pr, args.issue)
    receipt = json_bytes({
        "operation": "transfer-claim",
        "repository": repository,
        "issue": args.issue,
        "pr": args.pr,
        "fromOwner": args.from_owner,
        "toOwner": args.to_owner,
        "headSha": head,
        "isDraft": draft,
        "claimSha256": fingerprint,
        "readyOwner": args.ready_owner,
    })
    sys.stdout.buffer.write(receipt)
    print(f"receipt-sha256 {sha256(receipt)}", file=sys.stderr)
    return 0


def approved_receipt(path, digest):
    raw = path.read_bytes()
    if sha256(raw) != digest:
        raise ValueError("handoff receipt differs from the approved digest")
    receipt = json.loads(raw)
    if (not isinstance(receipt, dict) or set(receipt) != RECEIPT_FIELDS
            or raw != json_bytes(receipt) or receipt["operation"] != "transfer-claim"
            or any(type(receipt[key]) is not int or receipt[key] <= 0 for key in ("issue", "pr"))
            or not owner_id(receipt["fromOwner"]) or not owner_id(receipt["toOwner"])
            or receipt["fromOwner"] == receipt["toOwner"]
            or (receipt["readyOwner"] is not None and not owner_id(receipt["readyOwner"]))
            or type(receipt["isDraft"]) is not bool):
        raise ValueError("invalid handoff preview receipt")
    return receipt


def replace_claim(path, claim):
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as output:
        temporary = Path(output.name)
        try:
            output.write(json_bytes(claim))
            output.flush()
            os.fsync(output.fileno())
            os.replace(temporary, path)
        finally:
            temporary.unlink(missing_ok=True)


def confirmed_claim(path, receipt):
    claim, fingerprint = claim_snapshot(path, receipt["issue"], receipt["fromOwner"])
    if fingerprint != receipt["claimSha256"]:
        raise ValueError("reservation changed since the handoff preview")
    return claim


@contextmanager
def claim_lock(registry, issue):
    # Lock a separate, stable file because a transfer replaces the claim inode.
    with (registry / f".{issue}.lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        yield


def handoff_apply(registry, args):
    receipt = approved_receipt(args.receipt, args.receipt_sha256)
    repository = github_repository()
    if receipt["repository"] != repository:
        raise ValueError("handoff receipt belongs to a different GitHub origin")
    issue = receipt["issue"]
    path = registry / f"{issue}.json"
    # The coordinator stops the old executor before applying the receipt.
    with claim_lock(registry, issue):
        confirmed_claim(path, receipt)
        if pr_state(repository, receipt["pr"], issue) != (receipt["headSha"], receipt["isDraft"]):
            raise ValueError("PR head or readiness changed since the handoff preview")
        claim = confirmed_claim(path, receipt)
        claim["ownerThread"] = receipt["toOwner"]
        claim["handoff"] = {
            **receipt,
            "receiptSha256": args.receipt_sha256,
            "appliedAt": datetime.now(timezone.utc).isoformat(),
        }
        replace_claim(path, claim)
    print(json.dumps(claim, ensure_ascii=False))
    return 0


def rollback_claim(registry, issue):
    expected = json.load(sys.stdin)
    if (not isinstance(expected, dict) or type(expected.get("issue")) is not int
            or expected["issue"] != issue or expected.get("status") != "prepared-reserved"
            or "handoff" in expected):
        raise ValueError("rollback requires the original acquire result")
    if not registry.exists():
        return 0

    path = registry / f"{issue}.json"
    with claim_lock(registry, issue):
        try:
            current = path.read_bytes()
        except FileNotFoundError:
            return 0
        if current != json_bytes(expected):
            raise ValueError("reservation changed since acquire")
        path.unlink()
    return 0


def acquire_claim(registry, args):
    registry.mkdir(parents=True, exist_ok=True)
    path = registry / f"{args.issue}.json"
    with claim_lock(registry, args.issue):
        claim = {
            "issue": args.issue,
            "ownerThread": args.owner,
            "reservation": args.reservation,
            "status": "prepared-reserved",
            "createdAt": datetime.now(timezone.utc).isoformat(),
            "plan": args.plan,
        }
        try:
            descriptor = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        except FileExistsError:
            print(json.dumps({"error": "already-reserved", "claim": read_claim(path)},
                             ensure_ascii=False), file=sys.stderr)
            return 2
        # A partial claim still occupies its slot if the process crashes here.
        with os.fdopen(descriptor, "wb") as output:
            output.write(json_bytes(claim))
            output.flush()
            os.fsync(output.fileno())
    print(json.dumps(claim, ensure_ascii=False))
    return 0


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    status = commands.add_parser("status")
    status.add_argument("issue", type=int, nargs="?")
    acquire = commands.add_parser("acquire")
    acquire.add_argument("issue", type=int)
    acquire.add_argument("--owner", required=True)
    acquire.add_argument("--reservation", required=True)
    # Необов'язковий (#1337): пропущений `--plan` пише в запис `null` — чесне
    # «плану немає» замість вигаданого шляху, який нікуди не веде. Хто назве
    # шлях, той відповідає за те, що він існує; `new-lane.sh` це перевіряє.
    acquire.add_argument("--plan", default=None)
    rollback = commands.add_parser("rollback", help="remove only the unchanged acquire result from stdin")
    rollback.add_argument("issue", type=int)
    preview = commands.add_parser("handoff-preview", help="show the exact handoff for approval")
    preview.add_argument("issue", type=int)
    preview.add_argument("--pr", required=True, type=int)
    preview.add_argument("--from-owner", required=True)
    preview.add_argument("--to-owner", required=True)
    preview.add_argument("--ready-owner")
    apply = commands.add_parser("handoff-apply", help="apply the approved handoff receipt")
    apply.add_argument("receipt", type=Path)
    apply.add_argument("--receipt-sha256", required=True)
    args = parser.parse_args()
    if getattr(args, "issue", None) is not None and args.issue <= 0:
        parser.error("issue must be positive")
    if args.command == "handoff-preview" and args.pr <= 0:
        parser.error("PR must be positive")

    common = Path(subprocess.check_output(
        ["git", "rev-parse", "--path-format=absolute", "--git-common-dir"],
        text=True,
    ).strip())
    registry = common / "agent-work-claims"
    if args.command == "status":
        paths = ([registry / f"{args.issue}.json"] if args.issue is not None
                 else sorted(registry.glob("*.json")))
        print(json.dumps({"registry": str(registry), "claims": [
            read_claim(path) for path in paths if path.exists()
        ]}, ensure_ascii=False, indent=2))
        return 0
    if args.command in ("handoff-preview", "handoff-apply"):
        try:
            if args.command == "handoff-preview":
                return handoff_preview(registry, args)
            return handoff_apply(registry, args)
        except (OSError, ValueError, subprocess.SubprocessError) as error:
            print(f"handoff refused: {error}", file=sys.stderr)
            return 2

    try:
        if args.command == "rollback":
            return rollback_claim(registry, args.issue)
        return acquire_claim(registry, args)
    except (OSError, ValueError) as error:
        print(f"{args.command} refused: {error}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
