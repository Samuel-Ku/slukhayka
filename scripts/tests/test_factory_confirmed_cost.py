"""AC-9 (measurement seam): cost per unique confirmed transition (#2029).

Seam: a pure report over registry-shaped rows. Repeats stay in the cost,
the result is counted once per (task, stage, result version), missing
provider charges are unknown rather than zero, and a zero denominator
never crashes.
"""

import importlib.util
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
SCRIPT = REPO / "scripts" / "factory" / "factory_confirmed_cost.py"

_spec = importlib.util.spec_from_file_location("factory_confirmed_cost", SCRIPT)
mod = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(mod)


def row(task, stage, version, tokens, cost, confirmed=True, **kw):
    base = {"task_id": task, "stage": stage, "result_version": version,
            "input_tokens": tokens, "output_tokens": 0, "cost_usd": cost,
            "confirmed": confirmed, "provider": "p1", "model": "m1",
            "role": "core-lead", "key_alias": "key-a", "receipt": True}
    base.update(kw)
    return base


class ConfirmedCostTest(unittest.TestCase):
    def test_repeats_count_in_cost_result_counts_once(self):
        rows = [
            row("t1", "implement", "v1", 100, 2.0),
            row("t1", "implement", "v1", 100, 3.0),   # repeat: cost counts, result once
            row("t1", "implement", "v2", 100, 1.0),   # new version: a new result
            row("t2", "qa", "v1", 50, 4.0),
            row("t2", "qa", "v1", 50, 6.0, confirmed=False),
        ]
        report = mod.confirmed_cost_report(rows, charges=None)
        self.assertEqual(3, report["unique_confirmed"])
        self.assertEqual(16.0, report["total_cost_usd"])
        self.assertAlmostEqual(16.0 / 3, report["cost_per_confirmed"], places=6)
        self.assertIsNone(report["confirmed_charges_usd"])
        self.assertFalse(report["charges_known"])

    def test_breakdown_by_provider_model_role_and_key_alias(self):
        rows = [row("t1", "implement", "v1", 10, 1.0),
                row("t2", "qa", "v1", 10, 2.0, provider="p2", model="m2",
                    role="qa-lead", key_alias="key-b")]
        report = mod.confirmed_cost_report(rows, charges=[2.5])
        self.assertEqual(1.0, report["by_provider"]["p1"])
        self.assertEqual(2.0, report["by_provider"]["p2"])
        self.assertEqual(2.0, report["by_role"]["qa-lead"])
        self.assertEqual(1.0, report["by_key_alias"]["key-a"])
        self.assertEqual(2.5, report["confirmed_charges_usd"])
        self.assertTrue(report["charges_known"])

    def test_zero_denominator_is_unknown_not_a_crash(self):
        report = mod.confirmed_cost_report([], charges=None)
        self.assertEqual(0, report["unique_confirmed"])
        self.assertIsNone(report["cost_per_confirmed"])
        self.assertTrue(report["cost_per_confirmed_unknown"])


if __name__ == "__main__":
    unittest.main()
