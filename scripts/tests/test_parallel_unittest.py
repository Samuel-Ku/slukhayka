from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


class ParallelDiscoveryTest(unittest.TestCase):
    def test_complete_discovery_and_failure_propagation(self):
        with tempfile.TemporaryDirectory() as root:
            def run():
                return subprocess.run(
                    [sys.executable, "-m", "scripts.parallel_unittest", "discover",
                     "-s", root, "-p", "test_*.py"],
                    cwd=Path(__file__).resolve().parents[2], capture_output=True, text=True,
                )

            self.assertNotEqual(run().returncode, 0)
            for i in range(6):
                Path(root, f"test_sample_{i}.py").write_text(
                    "import unittest\nclass Sample(unittest.TestCase):\n"
                    "    def test_ok(self): pass\n"
                )
            success = run()
            self.assertEqual(success.returncode, 0, success.stderr)
            self.assertIn("Ran 6 tests", success.stdout)
            Path(root, "test_broken.py").write_text("raise RuntimeError('broken import')\n")
            failed = run()
            self.assertNotEqual(failed.returncode, 0)
            self.assertIn("broken import", failed.stderr)
            self.assertIn("Ran 7 tests", failed.stdout)
