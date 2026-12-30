import unittest
from pathlib import Path
import tempfile
import textwrap
import subprocess
from scripts.crash_implementation import gate, gate_contract
from scripts.crash_implementation import select_contract
from scripts.crash_tracer import normalize_group
import dataclasses


class CrashImplementationTest(unittest.TestCase):
    def test_workflow_checks_every_file_it_will_commit(self):
        workflow = (Path(__file__).resolve().parents[2] / ".github/workflows/crash-collect.yml").read_text()
        guard = workflow.split(
            'sha256sum --check "$RUNNER_TEMP/implementation-plan.sha256"\n'
        )[-1].split("      - name:", 1)[0]
        for path, content, staged, expected in (
            (".github/config", "changed", True, "protected automation"),
            ("app/src/main/New.kt", 'println("debug")', False, "diagnostic instrumentation"),
            ("app/src/test/New.kt", 'println("test")', False, None),
        ):
            with self.subTest(path=path), tempfile.TemporaryDirectory() as directory:
                def git(*args):
                    subprocess.run(["git", *args], cwd=directory, check=True, capture_output=True)
                git("init")
                git("-c", "user.name=Test", "-c", "user.email=test@example.com",
                    "commit", "--allow-empty", "-m", "base")
                for name, body in (("Fix.kt", "fix"), (path, content)):
                    file = Path(directory) / name
                    file.parent.mkdir(parents=True, exist_ok=True)
                    file.write_text(body)
                if staged:
                    git("add", path)
                result = subprocess.run(["bash", "-ec", textwrap.dedent(guard)], cwd=directory,
                                        capture_output=True, text=True)
                self.assertEqual(2 if expected else 0, result.returncode, result.stderr)
                if expected:
                    self.assertIn(expected, result.stderr)

    def test_all_guards_must_pass_before_branch_proposal(self):
        self.assertEqual("codex/crash-42", gate(42, "ready-for-agent", 1, False).branch)
        self.assertFalse(gate(42, "needs-triage", 1, False).allowed)
        self.assertFalse(gate(42, "ready-for-agent", 0, False).allowed)
        self.assertFalse(gate(42, "ready-for-agent", 1, True).allowed)

    def test_verified_contract_must_be_red_again_before_edit_access(self):
        contract = {
            "red_command": "python3 -m unittest example.ExampleTest.test_regression", "red_exit_code": 1,
            "reproduction": "Minimal fixture.", "hypotheses": ["A", "B", "C"],
            "evidence": ["Observed red test."], "regression_test": "example.ExampleTest.test_regression", "cleanup_plan": "Remove instrumentation.",
        }
        red = lambda args, **kwargs: subprocess.CompletedProcess(args, 1, stderr='FAIL: test_regression (example.ExampleTest.test_regression)\nRan 1 test in 0.001s\nFAILED (failures=1)\n')
        green = lambda args, **kwargs: subprocess.CompletedProcess(args, 0)

        self.assertTrue(gate_contract(42, contract, False, red).allowed)
        self.assertFalse(gate_contract(42, contract, False, green).allowed)
        self.assertFalse(gate_contract(42, {"bad": "contract"}, False, red).allowed)

    def test_only_requested_ready_issue_gets_a_contract(self):
        group = dataclasses.asdict(normalize_group({
            "event_type": "fatal", "app_version": "1.3.0", "affected_install_count": 1, "event_count": 1,
            "exception": {"type": "java.lang.IllegalStateException", "frames": []},
            "context": {"app_visibility": "foreground", "playback_state": "playing", "playback_service": "started", "audio_origin": "remote", "cast_active": False},
        }))
        contract = {
            "red_command": "python3 -m unittest example.ExampleTest.test_regression", "red_exit_code": 1, "reproduction": "Fixture.",
            "hypotheses": ["A", "B", "C"], "evidence": ["Red."], "regression_test": "example.ExampleTest.test_regression", "cleanup_plan": "Clean up.",
        }
        plan = select_contract(
            {"diagnose": [group], "retained": []},
            {"diagnoses": [{"fingerprint": group["fingerprint"], "status": "ready-for-agent", "reason": "verified", "contract": contract}]},
            {"issues": [{"fingerprint": group["fingerprint"], "event_type": "fatal", "issue_number": 42, "action": "created"}]},
            42,
        )
        self.assertEqual(contract, plan["contract"])
        self.assertIsNone(select_contract({"diagnose": [group], "retained": []}, {"diagnoses": []}, {"issues": []}, 42))


if __name__ == "__main__":
    unittest.main()
