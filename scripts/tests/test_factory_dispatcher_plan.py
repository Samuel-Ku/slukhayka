"""AC-4: dispatcher plan parts carry an accept or a concrete rejection (#2029).

Seam: validate_plan's accepted/rejected lists and the model-call counter.
An unchanged wait must not call the model; new evidence resumes planning.
"""

import importlib.util
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
SCRIPT = REPO / "scripts" / "factory" / "dispatcher_plan.py"

_spec = importlib.util.spec_from_file_location("dispatcher_plan", SCRIPT)
mod = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(mod)

KNOWN = {"t1", "t2"}
READY = {"t1": "implement", "t2": "qa"}
ROLE_FOR = {"implement": "core-lead", "qa": "qa-lead"}


def part(task="t1", action="run", role="core-lead", **kw):
    base = {"task": task, "action": action, "role": role, "attempt": 1,
            "pr": 2029, "sha": "a" * 40, "receipt_ref": "rcpt-1"}
    base.update(kw)
    return base


class DispatcherPlanTest(unittest.TestCase):
    def test_partial_rejection_keeps_accepted_actions_and_reasons(self):
        """«часткове відхилення зберігає прийняті дії та причини відмов» (AC-4)."""
        parts = [
            part(),                                                     # accepted
            part(task="t1"),                                            # duplicate
            part(task="ghost"),                                         # unknown-task
            part(task="t2", role="core-lead"),                          # role-mismatch (qa needs qa-lead)
            part(task="t2", role="qa-lead", action="run", attempt=2),   # accepted
        ]
        result = mod.validate_plan(parts, known_tasks=KNOWN, ready=READY, role_for=ROLE_FOR)
        self.assertEqual(2, len(result["accepted"]))
        reasons = sorted(r["reason"] for r in result["rejected"])
        self.assertEqual(["duplicate", "role-mismatch", "unknown-task"], reasons)
        accepted = result["accepted"][0]
        for field in ("task", "action", "attempt", "role", "pr", "sha", "receipt_ref"):
            self.assertIn(field, accepted)

    def test_not_ready_stage_is_rejected_with_reason(self):
        parts = [part(task="t3")]
        result = mod.validate_plan(parts, known_tasks=KNOWN | {"t3"},
                                   ready=READY, role_for=ROLE_FOR)
        self.assertEqual([{"task": "t3", "reason": "stage-not-ready"}],
                         [{"task": r["task"], "reason": r["reason"]} for r in result["rejected"]])

    def test_unchanged_wait_calls_the_model_zero_times(self):
        """«незмінне очікування створює нуль викликів моделі» (AC-4)."""
        calls = []

        def model(context):
            calls.append(context)
            return {"action": "wait"}

        planner = mod.DispatcherPlanner(model)
        first = planner.decide("state-v1", {})
        self.assertEqual(1, len(calls))
        second = planner.decide("state-v1", {})
        self.assertEqual("wait", second["action"])
        self.assertEqual(0, second["model_calls_this_call"])
        self.assertEqual(1, len(calls))

    def test_new_evidence_resumes_planning(self):
        """«новий доказ відновлює планування» (AC-4)."""
        calls = []

        def model(context):
            calls.append(context)
            return {"action": "wait"} if not context.get("new_evidence") else {"action": "run"}

        planner = mod.DispatcherPlanner(model)
        planner.decide("state-v1", {})
        resumed = planner.decide("state-v2", {"new_evidence": True})
        self.assertEqual("run", resumed["action"])
        self.assertEqual(1, resumed["model_calls_this_call"])
        self.assertEqual(2, len(calls))


if __name__ == "__main__":
    unittest.main()
