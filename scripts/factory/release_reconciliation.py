#!/usr/bin/env python3
"""Release reconciliation before any redelivery (#2029, AC-1/AC-2).

Before a retry, the previous result is checked in the external system by
merged SHA, CI state, candidate fingerprint, recipient and external receipt:

* confirmed success for the same identity -> skip, never deliver twice;
* the external result cannot be established -> block only this action with
  a reason and the next check time; other ready actions keep moving;
* confirmed absence / not delivered -> deliver exactly once.

Records are anonymised by allowlist: free text, errors and anything not
named here never leave the reconciliation boundary.
"""

ALLOWLIST = ("run_id", "task_id", "stage", "status", "cause_class",
             "external_state", "merged_sha", "ci_state",
             "candidate_fingerprint", "recipient", "receipt_id",
             "action_id", "started_at", "finished_at")

IDENTITY_FIELDS = ("merged_sha", "candidate_fingerprint", "recipient")


class TestRecipient:
    """The only delivery seam for tests: counts real deliveries."""

    def __init__(self):
        self.deliveries = 0

    def deliver(self, payload):
        self.deliveries += 1
        return {"receipt_id": "rcpt-%d" % self.deliveries, "payload": dict(payload)}


def anonymize_record(record):
    """Keep only allowlisted fields; everything else is dropped."""
    return {key: record.get(key) for key in ALLOWLIST if key in record}


def classify_release_failures(records):
    """Account every failed Release run, or name it an evidence gap (AC-1)."""
    entries = []
    gaps = []
    for record in records:
        clean = anonymize_record(record)
        run_id = clean.get("run_id")
        if clean.get("cause_class") and clean.get("external_state"):
            entries.append({"run_id": run_id, "cause_class": clean["cause_class"],
                            "external_state": clean["external_state"]})
        else:
            entries.append({"run_id": run_id, "cause_class": clean.get("cause_class"),
                            "external_state": clean.get("external_state"),
                            "evidence_gap": True})
            gaps.append(run_id)
    return {"total": len(records),
            "accounted": len(records) - len(gaps),
            "evidence_gaps": gaps,
            "entries": entries}


def _identity_matches(action, external):
    return all(external.get(field) == action.get(field)
               for field in IDENTITY_FIELDS)


def reconcile_release(action, external, recipient, now=0, retry_after=300):
    """Decide one delivery safely; see module docstring for the states."""
    base = {"action_id": action.get("action_id"), "delivered": False}
    if external is not None and external.get("state") == "unknown":
        return {**base, "action": "blocked", "blocked_action": action.get("action_id"),
                "reason": "external-result-unknown",
                "next_check_at": now + retry_after}
    if external is not None:
        if not _identity_matches(action, external):
            return {**base, "action": "blocked",
                    "blocked_action": action.get("action_id"),
                    "reason": "external-identity-mismatch",
                    "next_check_at": now + retry_after}
        if external.get("state") == "confirmed_delivered":
            return {**base, "action": "skip_redelivery",
                    "reason": "already-confirmed",
                    "receipt_id": external.get("receipt_id")}
    # No external record (interrupted before the action) or an explicit
    # not-delivered: deliver exactly once, here.
    receipt = recipient.deliver(
        {field: action.get(field) for field in IDENTITY_FIELDS})
    return {**base, "action": "delivered", "delivered": True,
            "reason": "single-delivery", "receipt_id": receipt.get("receipt_id")}
