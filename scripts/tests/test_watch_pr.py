"""watch-pr.sh is one blocking call, and it passes the wait flags to gh."""

import os
from pathlib import Path
import subprocess
import tempfile
import unittest

REPO_ROOT = Path(__file__).resolve().parents[2]
SCRIPT = REPO_ROOT / "scripts" / "agent" / "watch-pr.sh"

FAKE_GH = """#!/bin/sh
printf '%s\\n' "$*" > "$WATCH_PR_LOG"
exit "${WATCH_PR_EXIT:-0}"
"""


class WatchPrTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.gh = self.root / "gh"
        self.gh.write_text(FAKE_GH, encoding="utf-8")
        self.gh.chmod(0o755)
        self.log = self.root / "log"

    def env(self):
        return {
            **os.environ,
            "WATCH_PR_GH": str(self.gh),
            "WATCH_PR_LOG": str(self.log),
            "WATCH_PR_INTERVAL": "7",
        }

    def test_one_call_passes_watch_and_interval_to_gh(self):
        completed = subprocess.run(
            [str(SCRIPT), "42"], capture_output=True, text=True, env=self.env()
        )

        self.assertEqual(0, completed.returncode, completed.stderr)
        self.assertEqual("pr checks 42 --watch --interval 7\n", self.log.read_text())

    def test_a_failing_check_is_returned_as_one(self):
        completed = subprocess.run(
            [str(SCRIPT), "42"],
            capture_output=True,
            text=True,
            env={**self.env(), "WATCH_PR_EXIT": "1"},
        )

        self.assertEqual(1, completed.returncode)

    def test_a_missing_pr_number_is_refused_with_usage(self):
        completed = subprocess.run(
            [str(SCRIPT)], capture_output=True, text=True, env=self.env()
        )

        self.assertEqual(2, completed.returncode)
        self.assertIn("usage:", completed.stderr)

    def test_a_non_numeric_pr_is_refused(self):
        completed = subprocess.run(
            [str(SCRIPT), "main"], capture_output=True, text=True, env=self.env()
        )

        self.assertEqual(2, completed.returncode)
        self.assertIn("номер PR має бути числом", completed.stderr)

    def test_an_empty_interval_is_refused(self):
        completed = subprocess.run(
            [str(SCRIPT), "42", "--interval", ""],
            capture_output=True,
            text=True,
            env=self.env(),
        )

        self.assertEqual(2, completed.returncode)
        self.assertIn("інтервал має бути додатним", completed.stderr)

    def test_a_zero_interval_is_refused(self):
        completed = subprocess.run(
            [str(SCRIPT), "42", "--interval", "0"],
            capture_output=True,
            text=True,
            env=self.env(),
        )

        self.assertEqual(2, completed.returncode)
        self.assertIn("інтервал має бути додатним", completed.stderr)


if __name__ == "__main__":
    unittest.main()
