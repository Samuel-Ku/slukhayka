"""Preflight must name a bare worktree and a tmp that cannot take a write."""

import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

REPO_ROOT = Path(__file__).resolve().parents[2]
SCRIPT = REPO_ROOT / "scripts" / "preflight.py"


def run(args, cwd=None):
    return subprocess.run(
        [sys.executable, str(SCRIPT), *args],
        capture_output=True,
        text=True,
        cwd=cwd or REPO_ROOT,
    )


class PreflightTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.tmp_dir = self.root / "tmp"
        self.tmp_dir.mkdir()

    def git(self, *arguments, cwd):
        return subprocess.run(
            ["git", *arguments], cwd=cwd, capture_output=True, text=True, check=True
        )

    def worktree(self):
        work = self.root / "work"
        work.mkdir()
        self.git("init", "-q", cwd=work)
        self.git("config", "user.email", "test@example.invalid", cwd=work)
        self.git("config", "user.name", "test", cwd=work)
        self.git("commit", "-q", "--allow-empty", "-m", "base", cwd=work)
        return work

    def test_a_normal_worktree_with_a_writable_tmp_passes(self):
        work = self.worktree()

        completed = run([
            "--cwd", str(work),
            "--tmp", str(self.tmp_dir),
            "--tmp-floor-mb", "0",
        ])

        self.assertEqual(0, completed.returncode, completed.stderr)
        self.assertIn("OK worktree", completed.stdout)
        self.assertIn("OK tmp", completed.stdout)
        self.assertIn("write probe passed", completed.stdout)

    def test_a_bare_tree_is_refused_with_the_remedy(self):
        bare = self.root / "bare.git"
        subprocess.run(["git", "init", "-q", "--bare", str(bare)], check=True)
        self.git("config", "core.bare", "true", cwd=bare)

        completed = run([
            "--cwd", str(bare),
            "--tmp", str(self.tmp_dir),
            "--tmp-floor-mb", "0",
        ])

        self.assertEqual(2, completed.returncode)
        self.assertIn("core.bare=true", completed.stderr)
        self.assertIn("git config --local core.bare false", completed.stderr)

    def test_an_unwritable_tmp_is_refused_before_work(self):
        completed = run([
            "--cwd", str(self.worktree()),
            "--tmp", str(self.root / "missing-tmp"),
            "--tmp-floor-mb", "0",
        ])

        self.assertEqual(2, completed.returncode)
        self.assertIn("cannot measure tmp budget", completed.stderr)

    def test_a_cwd_that_is_not_a_worktree_is_refused(self):
        not_git = self.root / "not-git"
        not_git.mkdir()

        completed = run([
            "--cwd", str(not_git),
            "--tmp", str(self.tmp_dir),
            "--tmp-floor-mb", "0",
        ])

        self.assertEqual(2, completed.returncode)
        self.assertIn("not inside a git worktree", completed.stderr)


if __name__ == "__main__":
    unittest.main()
