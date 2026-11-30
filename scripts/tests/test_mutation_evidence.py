"""Тести scripts/mutation_evidence.py на підставному `mutate.sh`.

Стиль той самий, що в test_review_gate.py: скрипт запускається як процес, а
`mutate.sh` підмінюється змінною MUTATION_EVIDENCE_MUTATE. Жоден тест не ходить
у мережу й не читає справжній репозиторій.

Перевіряється рівно те, що робить гейт: PASS лише за killed/mutational/
headMatches; відмова (код 1) за відсутнім/застарілим/чужим/вижившим/
нечитаним свідченням; невідомість (код 2) — ніколи не PASS.
"""

import json
import os
import stat
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
SCRIPT = REPO_ROOT / "scripts" / "mutation_evidence.py"
WITNESS = "com.example.GuardTest"

FAKE_MUTATE = r"""#!/usr/bin/env python3
import json
import os
import sys

arguments = sys.argv[1:]
if os.environ.get("FAKE_MUTATE_FAIL"):
    print("mutate: simulated failure", file=sys.stderr)
    sys.exit(2)
# status mode
if arguments and arguments[0] == "status":
    payload = os.environ.get("FAKE_STATUS_JSON", "{}")
    print(payload)
    sys.exit(0)
print(f"fake mutate: unexpected arguments {arguments}", file=sys.stderr)
sys.exit(2)
"""


def status_payload(verdict="mutational", outcome="killed", head_matches=True,
                   recorded_head="abc123456789", worktree_head="abc123456789",
                   recorded_class=WITNESS, outcome_value="killed"):
    newest = {
        "class": recorded_class,
        "outcome": outcome_value,
        "head": recorded_head,
    }
    return json.dumps({
        "verdict": verdict,
        "headMatches": head_matches,
        "worktreeHead": worktree_head,
        "class": recorded_class,
        "newestRun": newest,
    })


class MutationEvidenceTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.mkdtemp(prefix="mutation-evidence-")
        self.mutate = Path(self.temp) / "mutate.sh"
        self.mutate.write_text(FAKE_MUTATE, encoding="utf-8")
        self.mutate.chmod(self.mutate.stat().st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)

    def tearDown(self):
        import shutil
        shutil.rmtree(self.temp, ignore_errors=True)

    def run_check(self, **environment):
        env = dict(os.environ)
        env.update({
            "MUTATION_EVIDENCE_MUTATE": str(self.mutate),
        })
        env.update({k: v for k, v in environment.items() if v is not None})
        completed = subprocess.run(
            [sys.executable, str(SCRIPT), "--witness", WITNESS],
            capture_output=True, text=True, env=env, check=False,
        )
        return completed.returncode, completed.stdout, completed.stderr

    def test_killed_mutational_head_matches_passes(self):
        code, out, err = self.run_check(
            FAKE_STATUS_JSON=status_payload(),
        )
        self.assertEqual(0, code, out + err)
        self.assertIn("PASS", out)

    def test_no_evidence_refuses(self):
        code, out, err = self.run_check(
            FAKE_STATUS_JSON=status_payload(verdict="unknown"),
        )
        self.assertEqual(1, code, out + err)
        self.assertIn(WITNESS, out + err)
        self.assertIn("FAIL", out + err)

    def test_survived_refuses(self):
        code, out, err = self.run_check(
            FAKE_STATUS_JSON=status_payload(verdict="mutational", outcome_value="survived"),
        )
        # outcome != killed → refusal
        self.assertEqual(1, code, out + err)
        self.assertIn("FAIL", out + err)

    def test_no_artifact_refuses(self):
        code, out, err = self.run_check(
            FAKE_STATUS_JSON=json.dumps({"verdict": "no-artifact", "headMatches": False,
                                         "class": WITNESS, "newestRun": None,
                                         "worktreeHead": "abc123456789"}),
        )
        self.assertEqual(1, code, out + err)
        self.assertIn("FAIL", out + err)

    def test_stale_head_refuses_and_names_both(self):
        code, out, err = self.run_check(
            FAKE_STATUS_JSON=status_payload(recorded_head="111111111111",
                                            worktree_head="222222222222",
                                            head_matches=False),
        )
        self.assertEqual(1, code, out + err)
        self.assertIn("111111111111"[:8], out + err)
        self.assertIn("222222222222"[:8], out + err)

    def test_reviewed_head_mismatch_refuses(self):
        env = dict(os.environ)
        env.update({"MUTATION_EVIDENCE_MUTATE": str(self.mutate)})
        env["FAKE_STATUS_JSON"] = status_payload()
        completed = subprocess.run(
            [sys.executable, str(SCRIPT), "--witness", WITNESS,
             "--reviewed-head", "ffffffffffffffff"],
            capture_output=True, text=True, env=env, check=False,
        )
        self.assertEqual(1, completed.returncode, completed.stdout + completed.stderr)
        self.assertIn("FAIL", completed.stdout + completed.stderr)

    def test_wrong_witness_refuses(self):
        code, out, err = self.run_check(
            FAKE_STATUS_JSON=status_payload(recorded_class="com.example.OtherTest"),
        )
        self.assertEqual(1, code, out + err)
        self.assertIn("FAIL", out + err)

    def test_unknown_verdict_never_passes(self):
        code, out, err = self.run_check(
            FAKE_STATUS_JSON=status_payload(verdict="genuine"),
        )
        self.assertNotEqual(0, code)
        self.assertIn("FAIL", out + err)

    def test_failing_mutate_is_unknown(self):
        code, out, err = self.run_check(FAKE_MUTATE_FAIL="1")
        self.assertEqual(2, code, out + err)
        self.assertNotIn("PASS", out + err)

    def test_no_witness_is_unknown(self):
        env = dict(os.environ)
        env.update({"MUTATION_EVIDENCE_MUTATE": str(self.mutate)})
        completed = subprocess.run(
            [sys.executable, str(SCRIPT)],
            capture_output=True, text=True, env=env, check=False,
        )
        self.assertEqual(2, completed.returncode, completed.stdout + completed.stderr)

    def test_help_exits_zero(self):
        code, out, _ = self.run_check()
        # help via arg
        env = dict(os.environ)
        env.update({"MUTATION_EVIDENCE_MUTATE": str(self.mutate)})
        completed = subprocess.run(
            [sys.executable, str(SCRIPT), "--help"],
            capture_output=True, text=True, env=env, check=False,
        )
        self.assertEqual(0, completed.returncode, completed.stdout)
        self.assertIn("usage", completed.stdout.lower())


if __name__ == "__main__":
    unittest.main()
