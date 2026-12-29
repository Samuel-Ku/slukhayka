#!/usr/bin/env python3
"""Audit factory token spend: totals by role/stage/task + loss mechanisms + top-3 cuts.

Read-only: reads the ``runs`` table of the factory registry (SQLite) and writes a
JSON report to the evidence store; the same JSON is printed to stdout so every
number can be reproduced by re-running this command.
"""
from __future__ import annotations

import argparse
import json
import os
import sqlite3
import statistics
import time
from collections import defaultdict
from datetime import datetime, timezone
from pathlib import Path

CONF = Path(os.environ.get("SDL_CONF", "/home/stealth/.config/slukhayka-sdlc"))
STATE = Path(os.environ.get("SDL_ROOT", "/home/stealth/.local/state/slukhayka-sdlc"))
DEFAULT_DB = STATE / "state.sqlite3"
DEFAULT_OUT = STATE / "evidence" / "factory-token-audit.json"


def connect(db_path):
    conn = sqlite3.connect(f"{Path(db_path).resolve().as_uri()}?mode=ro", uri=True)
    conn.row_factory = sqlite3.Row
    return conn


def fetch_runs(conn, as_of):
    rows = conn.execute(
        "SELECT id, task_id, stage, role, model, started_at, status, "
        "input_tokens, output_tokens, cost_usd FROM runs WHERE started_at <= ?",
        (as_of,),
    ).fetchall()
    return [dict(r) for r in rows]


def _group(rows, key):
    out = defaultdict(lambda: {"runs": 0, "cost_usd": 0.0,
                               "input_tokens": 0, "output_tokens": 0})
    for r in rows:
        k = r[key] if r[key] is not None else "(none)"
        g = out[k]
        g["runs"] += 1
        g["cost_usd"] += r["cost_usd"] or 0.0
        g["input_tokens"] += r["input_tokens"] or 0
        g["output_tokens"] += r["output_tokens"] or 0
    result = []
    for k, v in out.items():
        result.append({"key": k, "runs": v["runs"],
                       "cost_usd": round(v["cost_usd"], 6),
                       "input_tokens": v["input_tokens"],
                       "output_tokens": v["output_tokens"]})
    result.sort(key=lambda x: x["cost_usd"], reverse=True)
    return result


def _sum_cost(items):
    return round(sum(i["cost_usd"] for i in items), 6)


def build_report(db_path, as_of=None):
    if as_of is None:
        as_of = int(time.time())
    conn = connect(db_path)
    try:
        rows = fetch_runs(conn, as_of)
    finally:
        conn.close()

    total_cost = round(sum((r["cost_usd"] or 0.0) for r in rows), 6)
    total_in = sum((r["input_tokens"] or 0) for r in rows)
    total_out = sum((r["output_tokens"] or 0) for r in rows)

    by_role = _group(rows, "role")
    by_stage = _group(rows, "stage")
    by_task = _group(rows, "task_id")
    by_status = _group(rows, "status")

    # Loss mechanism 1: failed/timeout runs (no artifact produced).
    failed_rows = [r for r in rows if r["status"] in ("failed", "timeout")]
    failed_cost = round(sum((r["cost_usd"] or 0.0) for r in failed_rows), 6)

    # Loss mechanism 2: retry storms -- runs beyond the first per (task, stage).
    by_task_stage = defaultdict(list)
    for r in rows:
        by_task_stage[(r["task_id"], r["stage"])].append(r)
    retry_rows = []
    for grp in by_task_stage.values():
        if len(grp) <= 1:
            continue
        ordered = sorted(grp, key=lambda r: (r["started_at"], r["id"]))
        retry_rows.extend(ordered[1:])
    retry_cost = round(sum((r["cost_usd"] or 0.0) for r in retry_rows), 6)

    # Loss mechanism 3: heavy briefs -- input_tokens > 2x median for role/stage.
    # Small samples fall back to the global median so a single oversized run is
    # still caught (see fixture: one qa run with 200k input tokens).
    all_inputs = [r["input_tokens"] or 0 for r in rows]
    global_median = statistics.median(all_inputs) if all_inputs else 0
    role_inputs = defaultdict(list)
    stage_inputs = defaultdict(list)
    for r in rows:
        role_inputs[r["role"]].append(r["input_tokens"] or 0)
        stage_inputs[r["stage"]].append(r["input_tokens"] or 0)

    def _median_for(mapping, key):
        vals = mapping.get(key) or []
        if len(vals) >= 3:
            return statistics.median(vals)
        return global_median if global_median else (statistics.median(vals) if vals else 0)

    heavy_rows = []
    for r in rows:
        rmed = _median_for(role_inputs, r["role"])
        smed = _median_for(stage_inputs, r["stage"])
        medians = [m for m in (rmed, smed) if m]
        med = min(medians) if medians else 0
        if med and (r["input_tokens"] or 0) > 2 * med:
            heavy_rows.append(r)
    heavy_cost = round(sum((r["cost_usd"] or 0.0) for r in heavy_rows), 6)

    def share(c):
        return round((c / total_cost * 100.0) if total_cost else 0.0, 2)

    losses = {
        "retry_storms": {
            "cost_usd": retry_cost,
            "runs": len(retry_rows),
            "share_pct": share(retry_cost),
            "definition": "runs beyond the first per (task_id, stage) group, ordered by started_at",
        },
        "failed_timeout_runs": {
            "cost_usd": failed_cost,
            "runs": len(failed_rows),
            "share_pct": share(failed_cost),
            "definition": "runs with status in (failed, timeout) that produced no artifact",
        },
        "heavy_briefs": {
            "cost_usd": heavy_cost,
            "runs": len(heavy_rows),
            "share_pct": share(heavy_cost),
            "definition": "runs whose input_tokens exceed 2x the median input_tokens for their role",
        },
    }

    cut_specs = [
        ("retry_storms", "retry_storms",
         "dedup/retry control for repeated (task, stage) runs", False),
        ("failed_timeout_runs", "failed_timeout_runs",
         "reliability fix for failed/timeout runs", False),
        ("heavy_briefs", "heavy_briefs",
         "trim oversized briefs/contexts for heavy runs", True),
    ]
    cuts = []
    for mech, loss_key, slice_desc, owner in cut_specs:
        l = losses[loss_key]
        cuts.append({
            "mechanism": mech,
            "cost_usd": l["cost_usd"],
            "share_pct": l["share_pct"],
            "runs": l["runs"],
            "smallest_fix_slice": slice_desc,
            "expected_savings_usd": l["cost_usd"],
            "owner_decision": owner,
        })
    cuts.sort(key=lambda c: c["cost_usd"], reverse=True)
    for i, c in enumerate(cuts, 1):
        c["rank"] = i

    report = {
        "as_of": as_of,
        "generated_at": datetime.now(timezone.utc).isoformat(),
        "command": f"python3 scripts/factory_token_audit.py --db {db_path} --as-of {as_of}",
        "totals": {
            "runs": len(rows),
            "cost_usd": total_cost,
            "input_tokens": total_in,
            "output_tokens": total_out,
        },
        "by_role": by_role,
        "by_stage": by_stage,
        "by_task": by_task,
        "by_status": by_status,
        "losses": losses,
        "top3_cuts": cuts,
        "open_decisions": {
            "model_replacement_glm53": "dec-cbb118cad8",
            "first_improvement": "dec-5b168efbfe"
        },
        "blocked_tasks_fed": ["slk-20261130-934494", "slk-20261130-c7b94e"],
        "decision_bindings": {
            "retry_storms": "slk-20261130-c7b94e",
            "failed_timeout_runs": "slk-20261130-c7b94e",
            "heavy_briefs": "dec-5b168efbfe"
        },
        "repro_commands": {
            "totals": "SELECT COUNT(*), SUM(cost_usd), SUM(input_tokens), SUM(output_tokens) FROM runs WHERE started_at <= :as_of",
            "by_role": "SELECT role, COUNT(*), SUM(cost_usd), SUM(input_tokens), SUM(output_tokens) FROM runs WHERE started_at <= :as_of GROUP BY role",
            "by_stage": "SELECT stage, COUNT(*), SUM(cost_usd), SUM(input_tokens), SUM(output_tokens) FROM runs WHERE started_at <= :as_of GROUP BY stage",
            "by_task": "SELECT task_id, COUNT(*), SUM(cost_usd), SUM(input_tokens), SUM(output_tokens) FROM runs WHERE started_at <= :as_of GROUP BY task_id",
        },
        "notes": "Read-only audit; no runtime behaviour changed. as_of filters runs by started_at.",
    }
    return report


def main():
    parser = argparse.ArgumentParser(prog="factory_token_audit")
    parser.add_argument("--db", default=str(DEFAULT_DB))
    parser.add_argument("--out", default=str(DEFAULT_OUT))
    parser.add_argument("--as-of", type=int, default=None, dest="as_of")
    parser.add_argument("--no-write", action="store_true")
    args = parser.parse_args()
    if not args.no_write and args.out:
        out_path = Path(args.out)
        target = out_path.resolve()
        for base in (Path(args.db).absolute(), Path(args.db).resolve()):
            for suffix in ("", "-journal", "-wal", "-shm"):
                protected = Path(str(base) + suffix)
                if target == protected.resolve() or (
                    target.exists() and protected.exists() and target.samefile(protected)
                ):
                    parser.error("--out must not alias --db or its SQLite sidecars")
    report = build_report(args.db, args.as_of)
    text = json.dumps(report, ensure_ascii=False, indent=2)
    print(text)
    if not args.no_write and args.out:
        out_path.parent.mkdir(parents=True, exist_ok=True)
        out_path.write_text(text + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
