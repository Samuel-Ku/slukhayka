"""AC-1/AC-2: Release reconciliation before any redelivery (#2029).

Seam: the test recipient's delivery counter and the returned decision dicts.
A confirmed external success for the same merged SHA, candidate fingerprint
and recipient must never be delivered twice; an unknown external result
blocks only that one action while other ready actions keep moving.
"""

import importlib.util
import json
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
SCRIPT = REPO / "scripts" / "factory" / "release_reconciliation.py"

_spec = importlib.util.spec_from_file_location("release_reconciliation", SCRIPT)
mod = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(mod)


def action(action_id="act-1"):
    return {"action_id": action_id, "merged_sha": "a" * 40,
            "candidate_fingerprint": "fp-1", "recipient": "device-alias"}


class ReleaseReconciliationTest(unittest.TestCase):
    def test_success_before_receipt_write_is_not_delivered_twice(self):
        """«успіх перед записом квитанції не доставляється вдруге» (AC-2)."""
        recipient = mod.TestRecipient()
        first = mod.reconcile_release(action(), None, recipient, now=1000)
        self.assertEqual("delivered", first["action"])
        self.assertEqual(1, recipient.deliveries)
        # External system now confirms the same SHA/fingerprint/recipient,
        # even though our receipt write was interrupted.
        external = {"state": "confirmed_delivered", "merged_sha": "a" * 40,
                    "candidate_fingerprint": "fp-1", "recipient": "device-alias",
                    "receipt_id": "ext-1"}
        second = mod.reconcile_release(action(), external, recipient, now=1100)
        self.assertEqual("skip_redelivery", second["action"])
        self.assertFalse(second["delivered"])
        self.assertEqual(1, recipient.deliveries)

    def test_interruption_before_external_action_allows_one_delivery(self):
        """«переривання до зовнішньої дії» (AC-2): nothing happened yet, deliver once."""
        recipient = mod.TestRecipient()
        external = {"state": "not_delivered", "merged_sha": "a" * 40,
                    "candidate_fingerprint": "fp-1", "recipient": "device-alias"}
        result = mod.reconcile_release(action(), external, recipient, now=1000)
        self.assertEqual("delivered", result["action"])
        self.assertEqual(1, recipient.deliveries)

    def test_unknown_result_blocks_only_this_action(self):
        """«невідомий результат блокує лише цю дію» (AC-2)."""
        recipient = mod.TestRecipient()
        # The external system itself cannot establish the previous result.
        blocked = mod.reconcile_release(
            action("act-stuck"), {"state": "unknown"}, recipient, now=1000)
        self.assertEqual("blocked", blocked["action"])
        self.assertEqual("act-stuck", blocked["blocked_action"])
        self.assertEqual(1300, blocked["next_check_at"])
        self.assertEqual(0, recipient.deliveries)
        # Another ready action is not blocked by the stuck one.
        other = mod.reconcile_release(
            action("act-fine"),
            {"state": "not_delivered", "merged_sha": "a" * 40,
             "candidate_fingerprint": "fp-1", "recipient": "device-alias"},
            recipient, now=1000)
        self.assertEqual("delivered", other["action"])

    def test_identity_mismatch_is_blocked_not_delivered(self):
        recipient = mod.TestRecipient()
        external = {"state": "confirmed_delivered", "merged_sha": "b" * 40,
                    "candidate_fingerprint": "fp-1", "recipient": "device-alias"}
        result = mod.reconcile_release(action(), external, recipient, now=1000)
        self.assertEqual("blocked", result["action"])
        self.assertEqual(0, recipient.deliveries)


class EightFailuresTest(unittest.TestCase):
    def _record(self, i, cause="ci-timeout", external="not_delivered", gap=False):
        rec = {"run_id": f"rel-{i}", "stage": "release", "status": "timeout",
               "cause_class": None if gap else cause,
               "external_state": None if gap else external,
               "merged_sha": "a" * 40, "ci_state": "unknown",
               "candidate_fingerprint": "fp-1", "recipient": "device-alias",
               "receipt_id": None, "started_at": 1000 + i, "finished_at": 2000 + i,
               # private payloads that must never survive anonymisation:
               "note": "PRIVATE TEXT secret-token-123", "error": "traceback with secrets"}
        return rec

    def test_all_eight_failures_accounted_or_marked_as_evidence_gaps(self):
        """«усі вісім невдалих запусків Release обліковано або позначено прогалинами» (AC-1)."""
        records = [self._record(i) for i in range(7)] + [self._record(8, gap=True)]
        report = mod.classify_release_failures(records)
        self.assertEqual(8, report["total"])
        self.assertEqual(8, report["accounted"] + len(report["evidence_gaps"]))
        self.assertEqual(["rel-8"], report["evidence_gaps"])
        self.assertNotIn("PRIVATE TEXT", json.dumps(report))
        self.assertNotIn("secret-token-123", json.dumps(report))

    def test_anonymise_keeps_only_allowlisted_fields(self):
        """«allowlist-анонімізація» (AC-1)."""
        clean = mod.anonymize_record(self._record(1))
        self.assertNotIn("note", clean)
        self.assertNotIn("error", clean)
        self.assertEqual("rel-1", clean["run_id"])
        self.assertEqual("timeout", clean["status"])


if __name__ == "__main__":
    unittest.main()
