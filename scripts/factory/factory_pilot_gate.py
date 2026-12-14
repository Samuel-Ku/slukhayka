#!/usr/bin/env python3
"""Pilot evidence gate and comparable-week comparison (#2029, AC-8/AC-10).

Pilot: exactly one named public Android ticket under its own switch, the
expected result recorded before enabling, one confirmed transition and one
recorded result, no duplicate on the next cycle, and a kill switch that
restores the previous mode with evidence preserved. Anything missing is a
named reason, never a silent pass.

Weekly comparison: broader enabling needs comparable 7-day windows —
20% fewer Dispatcher tokens per confirmed transition without worse p95
wait or fewer completed transitions. A thin or empty sample keeps the
conclusion open and enables nothing.
"""

DEFAULT_MIN_TRANSITIONS = 20


def evaluate_pilot(evidence):
    reasons = []
    if not evidence.get("expected_recorded_before_enable"):
        reasons.append("expected-result-not-recorded-first")
    if not evidence.get("shadow_window_valid"):
        reasons.append("shadow-window-not-valid")
    if evidence.get("confirmed_transitions") != 1:
        reasons.append("confirmed-transitions-not-exactly-one")
    if evidence.get("results_recorded") != 1:
        reasons.append("results-not-exactly-one")
    if evidence.get("duplicates_next_cycle"):
        reasons.append("duplicate-on-next-cycle")
    if not evidence.get("kill_switch_disables"):
        reasons.append("kill-switch-does-not-disable")
    if not evidence.get("previous_mode_restored"):
        reasons.append("previous-mode-not-restored")
    if not evidence.get("evidence_preserved"):
        reasons.append("evidence-not-preserved")
    return {"pilot_ok": not reasons, "ticket": evidence.get("ticket"),
            "reasons": reasons}


def compare_windows(baseline, current, *, min_transitions=DEFAULT_MIN_TRANSITIONS):
    base_confirmed = baseline.get("confirmed_transitions") or 0
    cur_confirmed = current.get("confirmed_transitions") or 0
    base_tokens = baseline.get("dispatcher_tokens") or 0
    cur_tokens = current.get("dispatcher_tokens") or 0
    if (base_confirmed < min_transitions or cur_confirmed < min_transitions
            or not base_confirmed or not cur_confirmed):
        return {"conclusion": "open", "reason": "insufficient-sample",
                "token_change_pct": None, "enabled_allowed": False,
                "baseline_confirmed": base_confirmed,
                "current_confirmed": cur_confirmed}
    base_per = base_tokens / base_confirmed
    cur_per = cur_tokens / cur_confirmed
    change_pct = round((cur_per - base_per) / base_per * 100.0, 6) if base_per else None
    if change_pct is None:
        return {"conclusion": "open", "reason": "zero-baseline",
                "token_change_pct": None, "enabled_allowed": False,
                "baseline_confirmed": base_confirmed,
                "current_confirmed": cur_confirmed}
    p95_ok = (current.get("p95_wait_seconds") or 0) <= (baseline.get("p95_wait_seconds") or 0)
    throughput_ok = ((current.get("completed_transitions") or 0)
                     >= (baseline.get("completed_transitions") or 0))
    met = change_pct <= -20.0 and p95_ok and throughput_ok
    return {"conclusion": "met" if met else "not_met",
            "token_change_pct": change_pct,
            "p95_not_worse": p95_ok,
            "completed_not_fewer": throughput_ok,
            "enabled_allowed": met,
            "baseline_confirmed": base_confirmed,
            "current_confirmed": cur_confirmed}
