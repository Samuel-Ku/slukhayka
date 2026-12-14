"""AC-5: budgets by independent keys cannot be bypassed (#2029).

Seam: reserve/pause decisions and the confirmed-cost view. Failures never
raise the configured limits; missing provider charges are unknown, not zero.
"""

import importlib.util
import threading
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
SCRIPT = REPO / "scripts" / "factory" / "budget_guards.py"

_spec = importlib.util.spec_from_file_location("budget_guards", SCRIPT)
mod = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(mod)


class BudgetGuardsTest(unittest.TestCase):
    def setUp(self):
        self.guard = mod.BudgetGuard({"key-a": 100.0, "key-b": 50.0}, stale_after=3600)

    def _reserve(self, key="key-a", amount=10.0, **kw):
        base = dict(now=10_000, balance_as_of=9_900, balance=500.0)
        base.update(kw)
        return self.guard.reserve(key, amount, **base)

    def test_429_pauses_only_within_a_confirmed_quota(self):
        """«429 ставить паузу лише в межах квоти» (AC-5)."""
        unconfirmed = self.guard.pause_for_429("key-a", now=1000, retry_after=300,
                                               quota_confirmed=False)
        self.assertFalse(unconfirmed["paused"])
        confirmed = self.guard.pause_for_429("key-a", now=1000, retry_after=300,
                                             quota_confirmed=True)
        self.assertTrue(confirmed["paused"])
        self.assertEqual(1300, confirmed["paused_until"])
        self.assertEqual("key-a", confirmed["key"])

    def test_stale_balance_does_not_allow_reservation(self):
        """«застарілий баланс не дозволяє резервування» (AC-5)."""
        stale = self._reserve(balance_as_of=1000)  # now=10000, ttl 3600
        self.assertFalse(stale["allowed"])
        self.assertEqual("stale-balance", stale["reason"])

    def test_concurrent_keys_never_exceed_the_budget(self):
        """«конкурентні ключі не перевищують бюджет» (AC-5)."""
        results = []

        def attempt():
            results.append(self._reserve(amount=30.0)["allowed"])

        threads = [threading.Thread(target=attempt) for _ in range(10)]
        for t in threads:
            t.start()
        for t in threads:
            t.join()
        self.assertEqual(3, results.count(True))  # floor(100/30)
        # A different key has its own independent budget.
        self.assertTrue(self._reserve(key="key-b", amount=30.0)["allowed"])

    def test_failure_never_raises_the_limit(self):
        self.assertFalse(self._reserve(amount=10_000.0)["allowed"])
        self.assertEqual(100.0, self.guard.limits["key-a"])
        self.assertTrue(self._reserve(amount=10.0)["allowed"])

    def test_missing_charges_show_unknown_not_zero(self):
        """«відсутні списання показують невідоме, не нуль» (AC-5)."""
        view = self.guard.confirmed_cost("key-a", charges=None, estimate_usd=12.5)
        self.assertIsNone(view["cost_usd"])
        self.assertFalse(view["known"])
        self.assertEqual(12.5, view["estimate_usd"])
        known = self.guard.confirmed_cost("key-a", charges=[1.0, 2.5], estimate_usd=12.5)
        self.assertTrue(known["known"])
        self.assertEqual(3.5, known["cost_usd"])


if __name__ == "__main__":
    unittest.main()
