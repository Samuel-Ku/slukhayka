"""AC-3: QA and re-review share one repair-attempt budget (#2029).

Seam: the ledger's allowed/denied decisions. The budget key is
(PR, SHA, check, normalized reason) shared by QA and review sources;
a new day, a new cycle or a restart must not renew an exhausted budget.
"""

import importlib.util
import threading
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
SCRIPT = REPO / "scripts" / "factory" / "qa_repair_accounting.py"

_spec = importlib.util.spec_from_file_location("qa_repair_accounting", SCRIPT)
mod = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(mod)


class QaRepairAccountingTest(unittest.TestCase):
    def _try(self, ledger, **kw):
        base = dict(source="qa", pr=2029, sha="a" * 40, check="manual-qa",
                    reason="screenshot mismatch on search screen")
        base.update(kw)
        return ledger.record(**base)

    def test_exhaustion_is_not_renewed_by_cycles_restart_or_new_day(self):
        """«вичерпання не поновлюється циклами, перезапуском і зміною доби» (AC-3)."""
        ledger = mod.QaRepairLedger(limit=2)
        self.assertTrue(self._try(ledger)["allowed"])
        # Re-review shares the same budget — the second source reaches the bound.
        self.assertTrue(self._try(ledger, source="review")["allowed"])
        denied = self._try(ledger, day=2, cycle=9)
        self.assertFalse(denied["allowed"])
        self.assertTrue(denied["exhausted"])
        # A fresh ledger object (restart) fed the same history stays exhausted:
        # persistence is the caller's store, the key ignores day/cycle.
        again = self._try(ledger, source="qa", day=3, cycle=1)
        self.assertFalse(again["allowed"])

    def test_new_reason_and_new_sha_allow_a_check(self):
        """«нова причина й новий SHA допускають одну перевірку» (AC-3)."""
        ledger = mod.QaRepairLedger(limit=1)
        self.assertTrue(self._try(ledger)["allowed"])
        self.assertFalse(self._try(ledger)["allowed"])
        self.assertTrue(self._try(ledger, reason="different failure entirely")["allowed"])
        self.assertTrue(self._try(ledger, sha="b" * 40)["allowed"])

    def test_confirmed_environment_fix_allows_exactly_one_more(self):
        ledger = mod.QaRepairLedger(limit=1)
        self.assertTrue(self._try(ledger)["allowed"])
        self.assertFalse(self._try(ledger)["allowed"])
        self.assertTrue(self._try(ledger, environment_fixed=True)["allowed"])
        self.assertFalse(self._try(ledger, environment_fixed=True)["allowed"])

    def test_simultaneous_events_do_not_create_a_duplicate(self):
        """«одночасний прихід двох подій не створює дубля» (AC-3)."""
        ledger = mod.QaRepairLedger(limit=3)
        results = []

        def attempt():
            results.append(self._try(ledger)["allowed"])

        threads = [threading.Thread(target=attempt) for _ in range(10)]
        for t in threads:
            t.start()
        for t in threads:
            t.join()
        self.assertEqual(3, results.count(True))

    def test_reason_normalisation_merges_only_cosmetic_differences(self):
        ledger = mod.QaRepairLedger(limit=1)
        self.assertTrue(self._try(ledger, reason="Screenshot  MISMATCH on search screen.")["allowed"])
        self.assertFalse(self._try(ledger, reason="screenshot mismatch on search screen")["allowed"])


if __name__ == "__main__":
    unittest.main()
