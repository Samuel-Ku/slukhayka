"""Duplicate guard: a PR closing an already-closed issue must not pass silently."""

import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

REPO_ROOT = Path(__file__).resolve().parents[2]
SCRIPT = REPO_ROOT / "scripts" / "duplicate_pr.py"

FAKE_GH = """#!/bin/sh
printf '%s\\n' "$*" >> "$DUPLICATE_PR_LOG"
exit 0
"""


class DuplicatePrTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.gh = self.root / "gh"
        self.gh.write_text(FAKE_GH, encoding="utf-8")
        self.gh.chmod(0o755)
        self.log = self.root / "log"

    def fixture(self, body, issues):
        path = self.root / "fixture.json"
        path.write_text(json.dumps({
            "pull": {"number": 1900, "body": body},
            "issues": issues,
        }), encoding="utf-8")
        return str(path)

    def invoke(self, *args):
        return subprocess.run(
            [sys.executable, str(SCRIPT), *args],
            capture_output=True,
            text=True,
            env={**os.environ, "DUPLICATE_PR_LOG": str(self.log)},
        )

    def test_a_closed_issue_is_a_duplicate(self):
        fixture = self.fixture(
            "Closes #1858.",
            {"1858": {
                "state": "CLOSED",
                "closedByPullRequestsReferences": [{"number": 1859, "state": "MERGED"}],
            }},
        )

        completed = self.invoke("1900", "--fixture", fixture, "--no-comment")

        self.assertEqual(1, completed.returncode)
        self.assertIn("DUPLICATE: PR #1900 closes #1858", completed.stdout)
        self.assertIn("merged PR #1859", completed.stdout)

    def test_an_open_issue_is_not_a_duplicate(self):
        fixture = self.fixture(
            "Fixes #1858.",
            {"1858": {"state": "OPEN", "closedByPullRequestsReferences": []}},
        )

        completed = self.invoke("1900", "--fixture", fixture, "--no-comment")

        self.assertEqual(0, completed.returncode)
        self.assertIn("not a duplicate", completed.stdout)

    def test_no_closing_keyword_is_not_a_duplicate(self):
        fixture = self.fixture("References #1858.", {})

        completed = self.invoke("1900", "--fixture", fixture, "--no-comment")

        self.assertEqual(0, completed.returncode)

    def test_a_duplicate_posts_one_explanatory_comment(self):
        fixture = self.fixture(
            "Closes #1858.",
            {"1858": {
                "state": "CLOSED",
                "closedByPullRequestsReferences": [{"number": 1859, "state": "MERGED"}],
            }},
        )

        completed = self.invoke(
            "1900", "--fixture", fixture, "--gh", str(self.gh), "--repo", "Owner/Name"
        )

        self.assertEqual(1, completed.returncode)
        self.assertIn("pr comment 1900", self.log.read_text())
        self.assertIn("--repo Owner/Name", self.log.read_text())

    def test_github_unavailable_is_exit_two(self):
        completed = self.invoke("1900", "--gh", "/bin/false")

        self.assertEqual(2, completed.returncode)
        self.assertIn("GitHub unavailable", completed.stderr)


if __name__ == "__main__":
    unittest.main()
