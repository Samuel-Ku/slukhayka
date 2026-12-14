#!/usr/bin/env python3
"""Deterministic dispatcher plan validation (#2029, AC-4).

Every part of a plan is accepted or rejected with a concrete reason
(duplicate, unknown-task, stage-not-ready, role-mismatch) without losing
the accepted actions. Accepted parts keep the
task-action-attempt-role-PR-SHA-receipt link and carry no free text.

The planner caches an unchanged wait state: repeating the same state
fingerprint costs zero model calls; new evidence (a new fingerprint)
resumes planning with exactly one call.
"""

LINK_FIELDS = ("task", "action", "attempt", "role", "pr", "sha", "receipt_ref")


def validate_plan(parts, *, known_tasks, ready, role_for):
    accepted = []
    rejected = []
    seen = set()
    for part in parts:
        task = part.get("task")
        marker = (task, part.get("action"), part.get("attempt"))
        if marker in seen:
            rejected.append({"task": task, "reason": "duplicate"})
            continue
        seen.add(marker)
        if task not in known_tasks:
            rejected.append({"task": task, "reason": "unknown-task"})
            continue
        stage = ready.get(task)
        if stage is None:
            rejected.append({"task": task, "reason": "stage-not-ready"})
            continue
        if part.get("role") != role_for.get(stage):
            rejected.append({"task": task, "reason": "role-mismatch"})
            continue
        accepted.append({field: part.get(field) for field in LINK_FIELDS})
    return {"accepted": accepted, "rejected": rejected}


class DispatcherPlanner:
    def __init__(self, model):
        self.model = model
        self._cache = {}

    def decide(self, fingerprint, context):
        """One model call per new state; an unchanged wait is free."""
        cached = self._cache.get(fingerprint)
        if cached is not None and cached.get("action") == "wait":
            return {**cached, "model_calls_this_call": 0}
        result = dict(self.model(context))
        self._cache[fingerprint] = result
        return {**result, "model_calls_this_call": 1}
