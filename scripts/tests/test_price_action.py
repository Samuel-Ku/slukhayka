"""Exercise the local composite action against real isolated shallow Git trees."""

import ast
import os
import re
from pathlib import Path
import subprocess
import sys
import tempfile
import textwrap
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import ci_job_time
import issue_premise

ROOT = Path(__file__).resolve().parents[2]
ACTION = ROOT / '.github/scripts/action.yml'


class PriceActionTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.source = self.root / 'source'
        self.source.mkdir()
        self.env = {key: value for key, value in os.environ.items() if not key.startswith('GIT_')}
        self.env['PYTHONDONTWRITEBYTECODE'] = '1'
        self.git('init', '-q')
        self.git('config', 'user.email', 'test@example.com')
        self.git('config', 'user.name', 'Test')
        script = self.source / 'scripts/issue_premise.py'
        script.parent.mkdir()
        self.original = (ROOT / 'scripts/issue_premise.py').read_text(encoding='utf-8')
        script.write_text(self.original, encoding='utf-8')
        self.git('add', '.')
        self.git('commit', '-qm', 'recorded tree')
        self.recorded = self.git('rev-parse', 'HEAD').stdout.strip()
        prices = issue_premise.measured_prices(self.recorded, self.source)
        lines = self.original.splitlines(keepends=True)
        for node in reversed(ast.parse(self.original).body):
            if isinstance(node, ast.Assign) and isinstance(node.targets[0], ast.Name):
                name = node.targets[0].id
                if name in ('PRICE_REF', 'PRICES'):
                    value = self.recorded if name == 'PRICE_REF' else prices
                    lines[node.lineno - 1:node.end_lineno] = [f'{name} = {value!r}\n']
        script.write_text(''.join(lines), encoding='utf-8')
        self.git('add', '.')
        self.git('commit', '-qm', 'record exact baseline')
        self.candidate = self.git('rev-parse', 'HEAD').stdout.strip()
        self.clone = self.root / 'candidate'
        self.git('clone', '--quiet', '--depth=1', self.source.as_uri(), str(self.clone))
        self.shell = textwrap.dedent(ACTION.read_text(encoding='utf-8').split('      run: |\n', 1)[1])

    def git(self, *args, cwd=None, check=True):
        return subprocess.run(['git', *args], cwd=cwd or self.source, env=self.env,
                              text=True, capture_output=True, check=check)

    def run_action(self, candidate=None):
        return subprocess.run(['bash', '-e', '-c', self.shell], cwd=self.clone,
                              env={**self.env, 'CANDIDATE_SHA': candidate or self.candidate},
                              capture_output=True, text=True, timeout=30)

    def test_fetches_only_missing_recorded_commit_and_checks_both_trees(self):
        self.assertNotEqual(0, self.git('cat-file', '-e', self.recorded, cwd=self.clone, check=False).returncode)
        result = self.run_action()
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn(self.recorded, result.stdout)
        self.assertIn(self.candidate, result.stdout)
        self.assertEqual(2, result.stdout.count('PASS:'))
        self.assertEqual('true', self.git('rev-parse', '--is-shallow-repository', cwd=self.clone).stdout.strip())

    def test_rejects_candidate_tree_growth(self):
        added = self.clone / 'unique-new-directory/a.txt'
        added.parent.mkdir()
        added.write_text('growth', encoding='utf-8')
        self.git('config', 'user.email', 'test@example.com', cwd=self.clone)
        self.git('config', 'user.name', 'Test', cwd=self.clone)
        self.git('add', '.', cwd=self.clone)
        self.git('commit', '-qm', 'grow candidate', cwd=self.clone)
        candidate = self.git('rev-parse', 'HEAD', cwd=self.clone).stdout.strip()
        result = self.run_action(candidate)
        self.assertEqual(1, result.returncode, result.stdout + result.stderr)
        self.assertIn('дерево змінило', result.stdout)

    def test_invalid_candidate_fails_before_fetching_history(self):
        result = self.run_action('short')
        self.assertEqual(2, result.returncode)
        self.assertIn('CANDIDATE_SHA must be', result.stderr)
        self.assertNotEqual(0, self.git('cat-file', '-e', self.recorded, cwd=self.clone, check=False).returncode)

    def test_invalid_recorded_sha_fails_before_fetching_history(self):
        script = self.clone / 'scripts/issue_premise.py'
        script.write_text(re.sub(r'^PRICE_REF = .+$', "PRICE_REF = 'bad'",
                                 script.read_text(encoding='utf-8'), flags=re.MULTILINE),
                          encoding='utf-8')
        result = self.run_action()
        self.assertNotEqual(0, result.returncode)
        self.assertIn('PRICE_REF must be', result.stderr)
        self.assertNotEqual(0, self.git('cat-file', '-e', self.recorded, cwd=self.clone, check=False).returncode)

    def test_failed_fetch_refuses_instead_of_skipping(self):
        self.git('remote', 'set-url', 'origin', str(self.root / 'absent'), cwd=self.clone)
        result = self.run_action()
        self.assertNotEqual(0, result.returncode)
        self.assertNotIn('PASS:', result.stdout)

    def test_real_workflow_keeps_exact_measured_suite_command(self):
        self.assertEqual(('python3', '-m', 'unittest', 'discover', '-s', 'scripts/tests',
                          '-p', 'test_*.py'), ci_job_time.local_command(ROOT))
        block = '\n'.join(ci_job_time.job_block((ROOT / '.github/workflows/ci.yml').read_text(), 'script-tests'))
        self.assertIn('uses: ./.github/scripts', block)
        self.assertIn('CANDIDATE_SHA: ${{ github.sha }}', block)
        self.assertLess(block.index('uses: ./.github/scripts'), block.index('run: python3'))


if __name__ == '__main__':
    unittest.main()
