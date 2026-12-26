"""Public CI checks fail-closed inputs without importing a Factory runtime."""
import hashlib
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


SCRIPT = Path(__file__).resolve().parents[1] / 'dispatcher-eval.py'
POLICY = SCRIPT.with_name('fixtures') / 'dispatcher-eval.json'


class DispatcherEvalInputsTest(unittest.TestCase):
    def run_gate(self, directory, revision, digest):
        report = directory / 'report.json'
        completed = subprocess.run(
            [sys.executable, '-I', str(SCRIPT), '--runtime', str(directory),
             '--revision', revision, '--policy-sha256', digest, '--report', str(report)],
            capture_output=True, text=True, timeout=30,
        )
        self.assertEqual(1, completed.returncode, completed.stderr)
        receipt = json.loads(report.read_text())
        self.assertEqual('BLOCK', receipt['decision'])
        self.assertEqual({}, receipt['scenarios'])
        return receipt['error']

    def test_requires_an_approved_policy_hash(self):
        with tempfile.TemporaryDirectory() as temporary:
            error = self.run_gate(Path(temporary), 'a' * 40, 'b' * 64)
        self.assertIn('differ from approved digest', error)

    def test_rejects_a_registry_shim_at_a_verified_commit(self):
        with tempfile.TemporaryDirectory() as temporary:
            repo = Path(temporary)
            subprocess.run(['git', 'init', '-q', str(repo)], check=True)
            (repo / 'sdlc.py').write_text('def registry():\n    return {}\n')
            subprocess.run(['git', 'add', 'sdlc.py'], cwd=repo, check=True)
            subprocess.run(['git', '-c', 'user.name=Eval', '-c', 'user.email=eval@example.invalid',
                            '-c', 'commit.gpgsign=false', '-c', 'core.hooksPath=/dev/null',
                            'commit', '-qm', 'Fixture registry'], cwd=repo, check=True)
            revision = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=repo, text=True).strip()
            error = self.run_gate(repo, revision, hashlib.sha256(POLICY.read_bytes()).hexdigest())
        self.assertIn('did not supply the Dispatcher action runtime', error)


if __name__ == '__main__':
    unittest.main()
