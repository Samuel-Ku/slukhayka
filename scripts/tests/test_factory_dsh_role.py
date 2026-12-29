import importlib.util
import io
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import time
import unittest
from unittest.mock import patch


SCRIPT = Path(__file__).resolve().parents[1] / "factory" / "dsh-role.py"
SPEC = importlib.util.spec_from_file_location("factory_dsh_role", SCRIPT)
launcher = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(launcher)
BRIEF = {"task_id": "t1", "action_id": "a1", "cycle": 0, "objective": "Перевірити"}
HEAD = "a" * 40
QA_BRIEF = dict(BRIEF, head_sha=HEAD, criteria=[{"id": "AC-1", "text": "Play audio"}])
# A stand-in for the real `dsh`: records each call and behaves as the test asks.
FAKE_DSH = """#!PYTHON
import json, os, sys, time
stdin = sys.stdin.read()
with open(os.environ["FAKE_DSH_LOG"], "a", encoding="utf-8") as log:
    log.write(json.dumps({"argv": sys.argv[1:], "stdin": stdin}, ensure_ascii=False) + "\\n")
mode = os.environ["FAKE_DSH_MODE"]
if mode == "ok":
    sys.stdout.write(os.environ["FAKE_DSH_REPORT"])
    sys.exit(0)
if mode == "hang":
    time.sleep(30)
sys.stderr.write(os.environ["FAKE_DSH_STDERR"])
sys.exit(int(os.environ["FAKE_DSH_CODE"]))
"""


class FactoryDshRoleTest(unittest.TestCase):
    def invoke(self, args, brief, report=None, mode="ok", stderr="", code=1, head=HEAD, path=None):
        stdout, stderr_io = io.StringIO(), io.StringIO()
        with tempfile.TemporaryDirectory() as tmp:
            bin_dir = Path(tmp, "bin")
            bin_dir.mkdir()
            fake = bin_dir / "dsh"
            fake.write_text(FAKE_DSH.replace("PYTHON", sys.executable), encoding="utf-8")
            fake.chmod(0o755)
            log = Path(tmp, "calls.jsonl")
            env = {
                "PATH": path if path is not None else str(bin_dir),
                "FAKE_DSH_LOG": str(log),
                "FAKE_DSH_MODE": mode,
                "FAKE_DSH_REPORT": json.dumps(report),
                "FAKE_DSH_STDERR": stderr,
                "FAKE_DSH_CODE": str(code),
            }
            with (
                patch.dict(os.environ, env),
                patch.object(sys, "argv", [str(SCRIPT), *args]),
                patch.object(sys, "stdin", io.StringIO(json.dumps(brief))),
                patch.object(sys, "stdout", stdout),
                patch.object(sys, "stderr", stderr_io),
                patch.object(launcher.subprocess, "check_output", return_value=head + "\n"),
            ):
                try:
                    result = launcher.main()
                except SystemExit as error:
                    result = error.code
            calls = [json.loads(line) for line in log.read_text(encoding="utf-8").splitlines()] if log.exists() else []
        return result, stdout.getvalue(), stderr_io.getvalue(), calls

    def test_renders_all_eight_roles_without_model_call(self):
        titles = {
            "researchy": "# Researchy",
            "qa": "# QA",
            "engineer-watch": "# Engineering Watch",
            "engineering-lead": "# Engineering Lead",
            "projects-manager": "# Projects Manager",
            "nightly-audit": "# Nightly Audit",
            "swe": "# SWE",
            "tinkabot": "# tinkabot",
        }
        brief = dict(QA_BRIEF)
        for role, title in titles.items():
            with self.subTest(role=role):
                code, output, error, calls = self.invoke(["render", role], brief)
                self.assertEqual((code, error), (0, ""))
                self.assertTrue(output.startswith(title + "\n"))
                self.assertEqual(json.loads(output.split("Бриф (JSON):\n", 1)[1]), brief)
                self.assertEqual(calls, [])

    def test_isolated_launcher_with_and_without_optional_hints(self):
        with tempfile.TemporaryDirectory() as tmp:
            copy = Path(tmp) / SCRIPT.name
            shutil.copyfile(SCRIPT, copy)
            shutil.copytree(SCRIPT.parent / "roles", copy.parent / "roles")
            for script in (SCRIPT, copy):
                result = subprocess.run([sys.executable, "-I", str(script), "render", "swe"],
                                        input=json.dumps(BRIEF), text=True, capture_output=True, cwd=tmp)
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertIn(BRIEF["objective"], result.stdout)
                self.assertEqual("Reuse Ladder" in result.stdout, script == SCRIPT)

    def test_guidance_reaches_agent_stdin_once_for_the_relevant_work(self):
        for role, objective, criteria, expected in [
            ("swe", "Вирівняти кнопки", [], (1, 0, 0)),
            ("swe", "Парсер позиції", [], (1, 1, 0)),
            ("tinkabot", "Persist settings", [], (1, 0, 1)),
            ("swe", "Модель запису", [{"text": "Зберегти нуль у кеші"}], (1, 1, 1)),
            ("researchy", "Парсер і кеш", [], (0, 0, 0)),
        ]:
            with self.subTest(role=role, objective=objective):
                brief = dict(BRIEF, objective=objective, criteria=criteria)
                report = {"status": "complete", "summary": "ok", "findings": []}
                code, _, error, calls = self.invoke(["run", role], brief, report)
                self.assertEqual(code, 0, error)
                prompt = calls[0]["stdin"]
                hints = ("Reuse Ladder", "відсутнє значення", "відмови запису")
                self.assertEqual(tuple(prompt.count(h) for h in hints), expected)
                self.assertEqual(json.loads(prompt.split("Бриф (JSON):\n")[1]), brief)

    def test_passes_brief_by_stdin_and_returns_validated_receipt(self):
        report = {"status": "complete", "summary": "Джерела звірено", "findings": []}
        code, output, error, calls = self.invoke(["run", "researchy"], BRIEF, report)
        self.assertEqual((code, error), (0, ""))
        self.assertEqual(calls[0]["argv"], ["--profile", "headless", "--permission-mode", "read-only", "-"])
        self.assertIn("Перевірити", calls[0]["stdin"])
        self.assertIn("Ліміт часу цього запуску: 20 хв", calls[0]["stdin"])
        self.assertEqual(json.loads(output), {
            "task_id": "t1", "action_id": "a1", "cycle": 0,
            "role": "researchy", "head_sha": None, "report": report,
        })

    def test_qa_rejects_missing_criterion_even_if_dsh_exits_zero(self):
        report = {"status": "complete", "summary": "Звіт готовий", "findings": [], "observed_sha": HEAD}
        code, output, error, _ = self.invoke(["run", "qa"], QA_BRIEF, report)
        self.assertEqual((code, output), (2, ""))
        self.assertIn("requires one verdict for AC-1", error)

    def test_qa_preserves_a_failed_criterion_in_a_complete_report(self):
        report = {
            "status": "complete", "summary": "Звіт готовий", "observed_sha": HEAD,
            "findings": [{"item": "AC-1", "status": "fail", "evidence": "qa/play.log"}],
        }
        code, output, error, _ = self.invoke(["run", "qa"], QA_BRIEF, report)
        self.assertEqual((code, error), (0, ""))
        self.assertEqual(json.loads(output)["report"], report)
        self.assertEqual(json.loads(output)["head_sha"], HEAD)

    def test_pinned_sha_must_be_named_and_match(self):
        for observed in (None, "b" * 40, "not-a-sha"):
            with self.subTest(observed=observed):
                report = {
                    "status": "complete", "summary": "Звіт готовий",
                    "findings": [{"item": "AC-1", "status": "pass", "evidence": "log"}],
                }
                if observed is not None:
                    report["observed_sha"] = observed
                code, output, error, _ = self.invoke(["run", "qa"], QA_BRIEF, report)
                self.assertEqual((code, output), (2, ""))
                self.assertIn("observed_sha", error)

    def test_refuses_write_for_qa_and_unpinned_qa_before_launch(self):
        for args, message in (
            (["run", "qa", "--workspace-write"], "only for swe and tinkabot"),
            (["run", "qa"], "require head_sha"),
        ):
            with self.subTest(args=args):
                code, output, error, calls = self.invoke(args, BRIEF)
                self.assertEqual((code, output), (2, ""))
                self.assertIn(message, error)
                self.assertEqual(calls, [])

    def test_rate_limit_failure_is_classified_without_stdout(self):
        code, output, error, calls = self.invoke(
            ["run", "researchy"], BRIEF, mode="fail",
            stderr="dsh: ERR_RATE_LIMIT: upstream answered 429, retry after 120 s\n",
        )
        self.assertEqual((code, output), (1, ""))
        self.assertIn("dsh exited with code 1", error)
        self.assertIn("ERR_RATE_LIMIT", error)
        failure = json.loads(error.strip().splitlines()[-1])
        self.assertEqual((failure["class"], failure["retry_after"]), ("rate-limited", 120))
        self.assertEqual(failure["stderr_tail"], "ERR_RATE_LIMIT: upstream answered 429, retry after 120 s")
        self.assertEqual(len(calls), 1)

    def test_retired_route_and_missing_model_are_classified(self):
        for stderr, kind in (
            ("dsh: 410: model route retired\n", "route-gone"),
            ("dsh: ERR_MODEL_NOT_FOUND: model 'x' not found in config\n", "model-missing"),
            ("dsh: ERR_THROWN: something else\n", "dsh-failed"),
        ):
            with self.subTest(kind=kind):
                code, output, error, _ = self.invoke(["run", "researchy"], BRIEF, mode="fail", stderr=stderr)
                self.assertEqual((code, output), (1, ""))
                self.assertEqual(json.loads(error.strip().splitlines()[-1])["class"], kind)

    def test_reasoning_stream_never_decides_the_failure_class(self):
        stderr = (
            "dsh: reasoning: the log mentions HTTP 429 and a retired route\n"
            "the same delta spills over onto its own line\n"
            "dsh: ERR_PROVIDER: upstream answered 500\n"
        )
        code, output, error, _ = self.invoke(["run", "researchy"], BRIEF, mode="fail", stderr=stderr)
        self.assertEqual((code, output), (1, ""))
        failure = json.loads(error.strip().splitlines()[-1])
        self.assertEqual(failure["class"], "dsh-failed")
        self.assertIsNone(failure["retry_after"])
        self.assertEqual(failure["stderr_tail"], "ERR_PROVIDER: upstream answered 500")

    def test_stderr_without_a_dsh_line_is_still_classified(self):
        code, output, error, _ = self.invoke(
            ["run", "researchy"], BRIEF, mode="fail",
            stderr="HTTP 429 Too Many Requests\nRetry-After: 120\n",
        )
        self.assertEqual((code, output), (1, ""))
        failure = json.loads(error.strip().splitlines()[-1])
        self.assertEqual((failure["class"], failure["retry_after"]), ("rate-limited", 120))

    def test_budget_timeout_kills_the_run_and_reports_timeout(self):
        started = time.monotonic()
        code, output, error, calls = self.invoke(
            ["run", "researchy"], dict(BRIEF, budget={"max_minutes": 0.01}), mode="hang",
        )
        self.assertLess(time.monotonic() - started, 15)
        self.assertEqual((code, output), (1, ""))
        self.assertIn("timed out", error)
        self.assertEqual(json.loads(error.strip().splitlines()[-1])["class"], "timeout")
        self.assertEqual(len(calls), 1)

    def test_missing_dsh_is_reported_as_a_launch_failure(self):
        with tempfile.TemporaryDirectory() as empty:
            code, output, error, calls = self.invoke(["run", "researchy"], BRIEF, path=empty)
        self.assertEqual((code, output), (1, ""))
        self.assertEqual(json.loads(error.strip().splitlines()[-1])["class"], "dsh-missing")
        self.assertEqual(calls, [])

    def test_budget_must_be_a_positive_number_within_the_cap(self):
        for budget in ({"max_minutes": 0}, {"max_minutes": True}, {"max_minutes": 500}, "20"):
            with self.subTest(budget=budget):
                code, output, error, calls = self.invoke(["run", "researchy"], dict(BRIEF, budget=budget))
                self.assertEqual((code, output), (2, ""))
                self.assertIn("budget requires", error)
                self.assertEqual(calls, [])

    def test_validate_accepts_a_native_dispatcher_report_without_calling_dsh(self):
        report = {"status": "complete", "summary": "Джерела звірено", "findings": []}
        code, output, error, calls = self.invoke(
            ["validate", "researchy"], {"brief": BRIEF, "report": report}
        )
        self.assertEqual((code, error), (0, ""))
        self.assertEqual(json.loads(output)["action_id"], BRIEF["action_id"])
        self.assertEqual(json.loads(output)["report"], report)
        self.assertEqual(calls, [])

    def test_write_run_refuses_a_moved_head_before_starting_dsh(self):
        code, output, error, calls = self.invoke(
            ["run", "swe", "--workspace-write"], dict(BRIEF, head_sha=HEAD), head="b" * 40,
        )
        self.assertEqual((code, output), (2, ""))
        self.assertIn("HEAD differs", error)
        self.assertEqual(calls, [])


if __name__ == "__main__":
    unittest.main()
