"""AC-8/AC-10: pilot evidence and the comparable-week gate (#2029).

Seam: pure evidence dicts. The pilot passes only with the expected result
recorded before enabling, exactly one confirmed transition and result, no
duplicate on the next cycle, and a kill switch that restores the previous
mode with evidence preserved. The weekly comparison stays open on thin
samples instead of enabling anything.
"""

import importlib.util
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
SCRIPT = REPO / "scripts" / "factory" / "factory_pilot_gate.py"

_spec = importlib.util.spec_from_file_location("factory_pilot_gate", SCRIPT)
mod = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(mod)

GOOD_PILOT = {
    "ticket": "android-pilot-1",
    "expected_recorded_before_enable": True,
    "confirmed_transitions": 1,
    "results_recorded": 1,
    "duplicates_next_cycle": 0,
    "kill_switch_disables": True,
    "previous_mode_restored": True,
    "evidence_preserved": True,
    "shadow_window_valid": True,
}


class PilotTest(unittest.TestCase):
    def test_single_confirmed_transition_passes(self):
        verdict = mod.evaluate_pilot(dict(GOOD_PILOT))
        self.assertTrue(verdict["pilot_ok"])
        self.assertEqual([], verdict["reasons"])

    def test_duplicate_next_cycle_fails(self):
        bad = dict(GOOD_PILOT, duplicates_next_cycle=1)
        verdict = mod.evaluate_pilot(bad)
        self.assertFalse(verdict["pilot_ok"])
        self.assertIn("duplicate-on-next-cycle", verdict["reasons"])

    def test_missing_expected_result_or_window_fails(self):
        bad = dict(GOOD_PILOT, expected_recorded_before_enable=False,
                   shadow_window_valid=False)
        verdict = mod.evaluate_pilot(bad)
        self.assertFalse(verdict["pilot_ok"])
        self.assertIn("expected-result-not-recorded-first", verdict["reasons"])
        self.assertIn("shadow-window-not-valid", verdict["reasons"])

    def test_kill_switch_must_restore_previous_mode_preserving_evidence(self):
        bad = dict(GOOD_PILOT, kill_switch_disables=False,
                   previous_mode_restored=False, evidence_preserved=False)
        verdict = mod.evaluate_pilot(bad)
        self.assertFalse(verdict["pilot_ok"])
        self.assertIn("kill-switch-does-not-disable", verdict["reasons"])


class WeeklyComparisonTest(unittest.TestCase):
    BASE = {"dispatcher_tokens": 100_000, "confirmed_transitions": 100,
            "p95_wait_seconds": 600, "completed_transitions": 90}
    BETTER = {"dispatcher_tokens": 72_000, "confirmed_transitions": 100,
              "p95_wait_seconds": 540, "completed_transitions": 92}

    def test_twenty_percent_cheaper_per_confirmed_transition(self):
        report = mod.compare_windows(self.BASE, self.BETTER)
        self.assertEqual("met", report["conclusion"])
        self.assertAlmostEqual(-28.0, report["token_change_pct"], places=6)
        self.assertTrue(report["enabled_allowed"])

    def test_thin_sample_stays_open_and_enables_nothing(self):
        thin = dict(self.BETTER, confirmed_transitions=3)
        report = mod.compare_windows(self.BASE, thin)
        self.assertEqual("open", report["conclusion"])
        self.assertFalse(report["enabled_allowed"])

    def test_worse_p95_is_not_met(self):
        worse = dict(self.BETTER, p95_wait_seconds=900)
        report = mod.compare_windows(self.BASE, worse)
        self.assertEqual("not_met", report["conclusion"])
        self.assertFalse(report["enabled_allowed"])

    def test_zero_denominator_is_open_not_a_crash(self):
        empty = {"dispatcher_tokens": 0, "confirmed_transitions": 0,
                 "p95_wait_seconds": 0, "completed_transitions": 0}
        report = mod.compare_windows(empty, self.BETTER)
        self.assertEqual("open", report["conclusion"])


if __name__ == "__main__":
    unittest.main()
