#!/usr/bin/env python3
"""Refuse a PR that closes an already-closed issue or a merged closing PR.

The queue had duplicates (#1896 for #1773, #1897 for #1774) created after the
issue was already merged. A human closed them by hand; this guard makes the
duplicate visible on the PR itself. #1863 landed as a Refs follow-up, not as a
closing duplicate, and is not counted.

Read-only except the optional explanatory comment. Exit 0 = no duplicate,
1 = duplicate, 2 = arguments/GitHub unavailable. The CI workflow runs it on
`pull_request_target` from `main`, never checking out the PR head.
"""

import argparse
import json
import re
from pathlib import Path
import subprocess
import sys

CLOSING_RE = re.compile(
    r"(?i)\b(?:close[sd]?|fix(?:e[sd])?|resolve[sd]?)\s+#(\d+)"
)


def closing_issues(body):
    numbers = []
    for match in CLOSING_RE.finditer(body or ""):
        number = int(match.group(1))
        if number not in numbers:
            numbers.append(number)
    return numbers


def gh_json(gh, *arguments):
    completed = subprocess.run(
        [gh, *arguments], capture_output=True, text=True
    )
    if completed.returncode != 0:
        raise RuntimeError(completed.stderr.strip() or "gh failed")
    try:
        return json.loads(completed.stdout or "{}")
    except ValueError as error:
        raise RuntimeError(f"gh returned invalid JSON: {error}")


def fixture_state(path):
    try:
        return json.loads(Path(path).read_text(encoding="utf-8"))
    except (OSError, ValueError) as error:
        raise RuntimeError(f"cannot read fixture: {error}")


def merged_references(issue):
    references = []
    for reference in issue.get("closedByPullRequestsReferences") or []:
        if isinstance(reference, dict) and reference.get("state") == "MERGED":
            references.append(reference.get("number"))
    return [number for number in references if isinstance(number, int)]


def find_duplicate(pull, issue_states):
    duplicates = []
    for number in closing_issues(pull.get("body")):
        issue = issue_states.get(str(number)) or issue_states.get(number)
        if not isinstance(issue, dict):
            continue
        if issue.get("state") != "CLOSED":
            continue
        merged = merged_references(issue)
        duplicates.append((number, merged))
    return duplicates


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("pr", type=int, help="pull request number")
    parser.add_argument("--repo", help="owner/name (derived by gh by default)")
    parser.add_argument("--gh", default="gh", help="gh executable (tests inject a fake)")
    parser.add_argument("--fixture", help="read pull + issue states from this JSON file")
    parser.add_argument("--no-comment", action="store_true", help="do not post a comment")
    parser.add_argument("--dry-run", action="store_true", help="report only")
    args = parser.parse_args(argv)

    try:
        if args.fixture:
            payload = fixture_state(args.fixture)
            pull = payload.get("pull") or {}
            issue_states = payload.get("issues") or {}
        else:
            repo_args = ["--repo", args.repo] if args.repo else []
            pull = gh_json(
                args.gh, "pr", "view", str(args.pr), *repo_args,
                "--json", "number,body,state,headRefName,baseRefName",
            )
            issue_states = {}
            for number in closing_issues(pull.get("body")):
                issue_states[str(number)] = gh_json(
                    args.gh, "issue", "view", str(number), *repo_args,
                    "--json", "state,closedByPullRequestsReferences",
                )
    except RuntimeError as error:
        print(f"duplicate-pr: GitHub unavailable: {error}", file=sys.stderr)
        return 2

    duplicates = find_duplicate(pull, issue_states)
    if not duplicates:
        print(f"duplicate-pr: PR #{args.pr} is not a duplicate")
        return 0

    for issue_number, merged in duplicates:
        via = f" by merged PR #{', #'.join(map(str, merged))}" if merged else ""
        print(
            f"DUPLICATE: PR #{args.pr} closes #{issue_number}, already closed{via}"
        )
    if args.no_comment:
        return 1
    body = (
        "Duplicate guard: цей PR закриває issue, який уже закритий злитим PR. "
        "Закрий цей PR замість мерджу; відкривай знову лише для справді "
        "окремої зміни."
    )
    if args.dry_run:
        print("dry-run: would post duplicate-guard comment")
        return 1
    command = [args.gh, "pr", "comment", str(args.pr), "--body", body]
    if args.repo:
        command.extend(["--repo", args.repo])
    completed = subprocess.run(command, capture_output=True, text=True)
    if completed.returncode != 0:
        print(f"duplicate-pr: comment failed: {completed.stderr.strip()}", file=sys.stderr)
        return 2
    return 1


if __name__ == "__main__":
    sys.exit(main())
