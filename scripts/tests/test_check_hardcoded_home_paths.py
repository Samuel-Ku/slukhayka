"""Тести scripts/check_hardcoded_home_paths.py."""

import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
GUARD = REPO_ROOT / "scripts" / "check_hardcoded_home_paths.py"


def run_guard(root):
    return subprocess.run(
        [sys.executable, str(GUARD), "--root", str(root)],
        capture_output=True,
        text=True,
    )


class HardcodedHomePathsGuardTest(unittest.TestCase):
    def setUp(self):
        self.temp = Path(tempfile.mkdtemp(prefix="home-paths-guard-"))
        self.scripts = self.temp / "scripts"
        self.scripts.mkdir()

    def tearDown(self):
        import shutil
        shutil.rmtree(self.temp, ignore_errors=True)

    def test_violation_reported(self):
        (self.scripts / "bad.py").write_text('X = "/home/stealth/foo"\n', encoding="utf-8")
        result = run_guard(self.scripts)
        self.assertEqual(1, result.returncode, result.stdout + result.stderr)
        self.assertIn("bad.py", result.stdout + result.stderr)

    def test_clean_exits_zero(self):
        (self.scripts / "good.py").write_text('from pathlib import Path\nX = Path.home()\n', encoding="utf-8")
        result = run_guard(self.scripts)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)

    def test_ignores_tests_subdir(self):
        tests_dir = self.scripts / "tests"
        tests_dir.mkdir()
        (tests_dir / "fixture.py").write_text('X = "/home/stealth/foo"\n', encoding="utf-8")
        (self.scripts / "good.py").write_text('X = 1\n', encoding="utf-8")
        result = run_guard(self.scripts)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)

    def test_root_mode_scans_scripts_subdir(self):
        (self.temp / "scripts" / "bad.py").write_text('X = "/home/alice/foo"\n', encoding="utf-8")
        result = run_guard(self.temp)
        self.assertEqual(1, result.returncode, result.stdout + result.stderr)
        self.assertIn("bad.py", result.stdout + result.stderr)

    def test_repository_clean(self):
        result = run_guard(REPO_ROOT)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)


if __name__ == "__main__":
    unittest.main()
