"""AC-7: the frozen shadow rule only predicts, for 48 continuous hours (#2029).

Seam: the shadow report command on recorded evidence. It names the frozen
rule version and the continuous window, counts zero external actions on the
shadow path, and restarts the window after a rule change or an observation
gap instead of issuing a fictitious conclusion.
"""

import importlib.util
import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
SCRIPT = REPO / "scripts" / "factory" / "dispatch-shadow-report.py"

_spec = importlib.util.spec_from_file_location("dispatch_shadow_report", SCRIPT)
mod = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(mod)

HOUR = 3600


def predictions(start=0, hours=49, version="rules-v1", step_hours=6):
    return [{"ts": start + h * HOUR, "rule_version": version,
             "input_ref": f"in-{h}", "predicted": "run"}
            for h in range(0, hours, step_hours)]


def actuals(preds, mismatched=()):
    return [{"input_ref": p["input_ref"],
             "actual": "wait" if p["input_ref"] in mismatched else "run",
             "reconciled": p["input_ref"] not in mismatched}
            for p in preds]


class ShadowReportTest(unittest.TestCase):
    def test_valid_48h_window_reports_zero_external_actions(self):
        preds = predictions()
        report = mod.build_report(preds, actuals(preds))
        self.assertTrue(report["valid"])
        self.assertEqual("rules-v1", report["frozen_version"])
        self.assertGreaterEqual(report["window_seconds"], 48 * HOUR)
        self.assertEqual(report["window_start"], preds[0]["ts"])
        self.assertEqual(report["window_end"], preds[-1]["ts"])
        self.assertEqual(len(preds), report["entries"])
        self.assertEqual([], report["unreconciled_discrepancies"])
        self.assertEqual(0, report["external_actions"])

    def test_command_on_recorded_evidence_exits_zero(self):
        preds = predictions()
        evidence = {"predictions": preds, "actuals": actuals(preds)}
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "evidence.json"
            path.write_text(json.dumps(evidence), encoding="utf-8")
            proc = subprocess.run([sys.executable, str(SCRIPT), "--evidence", str(path)],
                                  capture_output=True, text=True)
        self.assertEqual(0, proc.returncode, msg=proc.stderr)
        report = json.loads(proc.stdout)
        self.assertTrue(report["valid"])
        self.assertEqual(0, report["external_actions"])

    def test_rule_change_restarts_the_window(self):
        preds = predictions(hours=25) + predictions(start=49 * HOUR, hours=2,
                                                    version="rules-v2", step_hours=1)
        report = mod.build_report(preds, actuals(preds))
        self.assertFalse(report["valid"])
        self.assertEqual("rules-v2", report["frozen_version"])
        self.assertEqual("open", report["status"])

    def test_observation_gap_restarts_the_window(self):
        preds = predictions(hours=25) + predictions(start=40 * HOUR, hours=10)
        report = mod.build_report(preds, actuals(preds))
        self.assertFalse(report["valid"])
        self.assertEqual("open", report["status"])

    def test_unreconciled_discrepancy_blocks_validity(self):
        preds = predictions()
        acts = actuals(preds, mismatched={"in-6"})
        report = mod.build_report(preds, acts)
        self.assertFalse(report["valid"])
        self.assertEqual(["in-6"], report["unreconciled_discrepancies"])

    def test_too_few_entries_stays_open_instead_of_a_fictitious_conclusion(self):
        preds = predictions(hours=49, step_hours=24)  # only 3 entries over the span
        report = mod.build_report(preds, actuals(preds), min_entries=5)
        self.assertFalse(report["valid"])
        self.assertEqual("open", report["status"])


if __name__ == "__main__":
    unittest.main()
