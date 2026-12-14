#!/usr/bin/env python3
"""Cost per unique confirmed transition (#2029, AC-9 measurement seam).

Over registry-shaped rows: repeats stay in the cost (every run was paid
for), while a result is counted once per (task, stage, result version).
Breakdowns split by provider, model, role and key alias. Estimates and
confirmed provider charges stay separate; missing charges are unknown
(None), never zero, and a zero denominator reports unknown instead of
crashing. This module measures; it does not invent a dashboard.
"""

from collections import defaultdict


def _breakdown(rows, field):
    totals = defaultdict(float)
    for row in rows:
        totals[row.get(field)] += row.get("cost_usd") or 0.0
    return {key: round(value, 6) for key, value in sorted(totals.items(), key=lambda kv: str(kv[0]))}


def confirmed_cost_report(rows, *, charges=None):
    rows = list(rows)
    unique = {(r.get("task_id"), r.get("stage"), r.get("result_version"))
              for r in rows if r.get("confirmed")}
    total_cost = round(sum(r.get("cost_usd") or 0.0 for r in rows), 6)
    total_tokens = sum((r.get("input_tokens") or 0) + (r.get("output_tokens") or 0)
                       for r in rows)
    if unique:
        per_confirmed = round(total_cost / len(unique), 6)
        unknown = False
    else:
        per_confirmed = None
        unknown = True
    charges_known = charges is not None
    return {
        "unique_confirmed": len(unique),
        "total_cost_usd": total_cost,
        "total_tokens": total_tokens,
        "cost_per_confirmed": per_confirmed,
        "cost_per_confirmed_unknown": unknown,
        "tokens_per_confirmed": (round(total_tokens / len(unique), 6)
                                 if unique else None),
        "confirmed_charges_usd": (round(sum(charges), 6) if charges_known else None),
        "charges_known": charges_known,
        "estimated_cost_usd": total_cost,
        "by_provider": _breakdown(rows, "provider"),
        "by_model": _breakdown(rows, "model"),
        "by_role": _breakdown(rows, "role"),
        "by_key_alias": _breakdown(rows, "key_alias"),
        "receipt_coverage": (
            round(sum(1 for r in rows if r.get("receipt")) / len(rows), 4)
            if rows else None),
    }
