"""The merge gate names a bare worktree before it reads GitHub or checks."""

import os
from pathlib import Path
import subprocess
import tempfile
import unittest

REPO_ROOT = Path(__file__).resolve().parents[2]
SCRIPT = REPO_ROOT / "scripts" / "merge-pr.sh"


class MergePrBareTest(unittest.TestCase):
    def test_a_bare_cwd_is_refused_before_any_gh_call(self):
        with tempfile.TemporaryDirectory() as tmp:
            bare = Path(tmp) / "bare.git"
            subprocess.run(["git", "init", "-q", "--bare", str(bare)], check=True)
            log = Path(tmp) / "gh.log"
            env = {**os.environ, "MERGE_PR_GH": "/bin/false", "MERGE_PR_GH_LOG": str(log)}

            completed = subprocess.run(
                [str(SCRIPT), "1"], cwd=bare, capture_output=True, text=True, env=env
            )

            self.assertEqual(2, completed.returncode)
            self.assertIn("core.bare=true", completed.stderr)
            self.assertIn("git config --local core.bare false", completed.stderr)
            self.assertFalse(log.exists())


if __name__ == "__main__":
    unittest.main()
