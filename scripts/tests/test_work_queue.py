"""Exercise the queue as a process, with real child exits and event ordering."""

import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

CLI = Path(__file__).resolve().parents[1] / "work_queue.py"


def task(name, *needs, code="pass"):
    return {"id": name, "needs": list(needs), "argv": [sys.executable, "-c", code]}


class WorkQueueTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)

    def launch(self, tasks, jobs=1, expected=0):
        plan = self.root / "plan.json"
        plan.write_text(tasks if isinstance(tasks, str) else json.dumps(tasks))
        proc = subprocess.run(
            [sys.executable, CLI, plan, "--jobs", str(jobs)], cwd=self.root,
            capture_output=True, text=True, timeout=15,
        )
        self.assertEqual(expected, proc.returncode, proc.stderr + proc.stdout)
        return [json.loads(line) for line in proc.stdout.splitlines()]

    def test_diamond_runs_join_once_after_both_parents(self):
        events = self.launch([
            task("join", "left", "right", code="open('runs', 'a').write('x')"),
            task("left", "start"), task("right", "start"), task("start"),
        ], jobs=2)
        self.assertEqual("x", (self.root / "runs").read_text())
        order = [(event["id"], event["state"]) for event in events]
        for parent in ("left", "right"):
            self.assertLess(order.index(("start", "passed")), order.index((parent, "running")))
            self.assertLess(order.index((parent, "passed")), order.index(("join", "running")))
        self.assertEqual(8, len(order))

    def test_releases_successor_while_unrelated_task_is_still_running(self):
        # A barrier across a whole graph level would deadlock this handshake.
        os.mkfifo(self.root / "gate")
        self.launch([
            task("listener", code="import signal; signal.alarm(6); open('gate').read()"),
            task("prepare"),
            task("client", "prepare", code="import signal; signal.alarm(6); open('gate', 'w').close()"),
        ], jobs=2)

    def test_transitive_failure_does_not_stop_independent_work(self):
        events = self.launch([
            task("bad", code="raise SystemExit(7)"), task("other"),
            task("join", "bad", "other"), task("publish", "join"),
            task("independent", "other"),
        ], expected=1)
        final = {e["id"]: e for e in events}
        self.assertEqual(7, final["bad"]["exit"])
        self.assertEqual("passed", final["independent"]["state"])
        for name in ("join", "publish"):
            self.assertEqual(["blocked"], [e["state"] for e in events if e["id"] == name])
        self.assertEqual(["bad"], final["join"]["blocked_by"])

    def test_bad_plans_never_start_even_an_independent_root(self):
        root = task("root", code="open('ran', 'w').close()")
        for extra in ([task("a", "missing")], [task("root")], [task("a", "a")],
                      [task("a", "b"), task("b", "a")], [task("a", "root", "root")],
                      [{"id": "a", "argv": "echo x"}], [task("a") | {"need": ["b"]}]):
            with self.subTest(extra=extra):
                self.assertEqual([], self.launch([root, *extra], expected=2))
                self.assertFalse((self.root / "ran").exists())
        self.launch('[{"id":"a","argv":["touch","ran"],"needs":["missing"],"needs":[]}]', expected=2)
        self.launch([root], jobs=0, expected=2)
        self.assertFalse((self.root / "ran").exists())

    def test_missing_command_and_literal_arguments_have_separate_logs(self):
        literal = "$(touch leaked); echo hello"
        events = self.launch([
            {"id": "missing", "argv": ["./no-such-command"]},
            {"id": "print", "argv": [sys.executable, "-c", "import sys; print(sys.argv[1])", literal]},
        ], expected=1)
        self.assertEqual(["running", "failed", "running", "passed"], [e["state"] for e in events])
        self.assertEqual(127, events[1]["exit"])
        self.assertIn("no-such-command", Path(events[1]["log"]).read_text())
        self.assertEqual(literal, Path(events[-1]["log"]).read_text().strip())
        self.assertFalse((self.root / "leaked").exists())
