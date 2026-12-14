#!/usr/bin/env python3
"""Watchdog for ready actions that do not move (#2029, AC-6).

A ready action with no confirmed progress for two cycles gets a visible
stall record naming the obstacle and the next check time, alongside the
oldest ready action. Confirmed progress closes the stall. Memory
pressure halves new parallelism; disk pressure may clean only finished
artifacts — active work and its evidence are always preserved.
"""

STALL_CYCLES = 2
NEXT_CHECK_IN = 300


def evaluate(actions, *, cycles, progress, now, next_check_in=NEXT_CHECK_IN,
             memory_pressure=False, released_parallel=4,
             active_work=(), completed_artifacts=(), disk_low=False):
    stalls = []
    for action in actions:
        action_id = action["action_id"]
        if cycles.get(action_id, 0) >= STALL_CYCLES and action_id not in progress:
            stalls.append({"action_id": action_id,
                           "obstacle": action.get("obstacle") or "no-obstacle-recorded",
                           "next_check_at": now + next_check_in})
    # Actions arrive in queue order: the first ready action is the oldest.
    oldest_ready = actions[0]["action_id"] if actions else None
    allowed_new_parallel = released_parallel
    if memory_pressure:
        allowed_new_parallel = max(0, released_parallel // 2)
    return {
        "stalls": stalls,
        "oldest_ready": oldest_ready,
        "allowed_new_parallel": allowed_new_parallel,
        "preserved": list(active_work),
        "cleanup_allowed": list(completed_artifacts) if disk_low else [],
    }
