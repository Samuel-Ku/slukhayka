#!/usr/bin/env python3
"""Count the Factory retro metrics from the SDLC registry, read-only.

Reads the runs and events tables (the schema in scripts/sdlc.py on origin/main)
and prints one JSON object. Error classes are text matches on a run's error
field, with the same patterns dsh-role.py uses; they are not verified provider
codes. Cost is the recorded cost_usd, not an invoice.
"""

import argparse
import json
from pathlib import Path
import re
import sqlite3
from statistics import median
import sys

SCRIPTS = Path(__file__).resolve().parents[1]
if str(SCRIPTS) not in sys.path:
    sys.path.insert(0, str(SCRIPTS))

import sdlc  # noqa: E402

# Шлях до реєстру — той самий, що читає `scripts/sdlc.py` (`sdlc.ROOT`): одне
# джерело правди, а не друга копія шляху в цьому файлі. Реєстр називався в
# документі як `<registry.db>` — плейсхолдер, тож команда без аргументу
# відмовляла («required: registry»), хоч і `dsh-role.md`, і ретро-прогін кликали
# її саме так.
DEFAULT_REGISTRY = sdlc.ROOT / "state.sqlite3"


FAILED = ("failed", "timeout")
ERROR_CLASSES = (
    ("rate-limited", re.compile(r"\b429\b")),
    ("route-gone", re.compile(r"\b410\b")),
    ("model-missing", re.compile(r"model[^\n]{0,80}(not found|not configured|unknown)", re.IGNORECASE)),
)


def error_class(text):
    for name, pattern in ERROR_CLASSES:
        if pattern.search(text):
            return name
    return "other"


def succeeded(run):
    return run["exit_code"] == 0 and run["finished_at"] is not None


def recovery_seconds(runs):
    by_action = {}
    for run in runs:
        if run["action_id"]:
            by_action.setdefault(run["action_id"], []).append(run)
    seconds = []
    for group in by_action.values():
        failures = [run["started_at"] for run in group if run["status"] in FAILED]
        if not failures:
            continue
        first = min(failures)
        finished = [run["finished_at"] for run in group if succeeded(run) and run["started_at"] > first]
        if finished:
            seconds.append(min(finished) - first)
    return seconds


def repeat_failures(runs):
    failed_per_route = {}
    for run in runs:
        if run["status"] in FAILED and run["action_id"]:
            key = (run["action_id"], run["model"])
            failed_per_route[key] = failed_per_route.get(key, 0) + 1
    return sum(count - 1 for count in failed_per_route.values() if count > 1)


def summarize(db):
    db.row_factory = sqlite3.Row
    runs = [dict(row) for row in db.execute(
        "SELECT action_id, model, status, exit_code, error, started_at, finished_at, cost_usd "
        "FROM runs ORDER BY started_at, id"
    )]
    failed = [run for run in runs if run["status"] in FAILED]
    routes = {}
    for run in runs:
        route = routes.setdefault(run["model"], {"runs": 0, "failed": 0, "cost_usd": 0.0, "errors": {}})
        route["runs"] += 1
        route["cost_usd"] += run["cost_usd"] or 0
    for run in failed:
        route = routes[run["model"]]
        route["failed"] += 1
        if run["error"]:
            name = error_class(run["error"])
            route["errors"][name] = route["errors"].get(name, 0) + 1
    seconds = recovery_seconds(runs)
    repeats = repeat_failures(runs)
    return {
        "runs": len(runs),
        "failed_runs": len(failed),
        "cost_usd": round(sum(run["cost_usd"] or 0 for run in runs), 4),
        "cost_usd_failed": round(sum(run["cost_usd"] or 0 for run in failed), 4),
        "rate_limited_events": db.execute("SELECT COUNT(*) FROM events WHERE kind = 'rate-limited'").fetchone()[0],
        "repeat_failures": repeats,
        "repeat_share": round(repeats / len(failed), 4) if failed else None,
        "recovery_seconds": {"actions": len(seconds), "median": median(seconds) if seconds else None},
        "routes": routes,
    }


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("registry", type=Path, nargs="?", default=DEFAULT_REGISTRY,
                        help="path to the SQLite registry (default: %(default)s)")
    args = parser.parse_args(argv)
    registry = args.registry
    if not registry.is_file():
        # Реєстру немає — невідомість (код 2), а не стек: типовий шлях існує
        # лише там, де фабрика справді працювала.
        print("factory-retro-metrics: реєстру %s немає — міряти нічого" % registry,
              file=sys.stderr)
        return 2
    try:
        # Той самий вхід, що й фабрика (sdlc.connect), лише для читання.
        db = sdlc.connect(readonly=True, path=registry)
    except sqlite3.Error as error:
        print("factory-retro-metrics: реєстр %s не читається — %s" % (registry, error),
              file=sys.stderr)
        return 2
    try:
        print(json.dumps(summarize(db), ensure_ascii=False, indent=2, sort_keys=True))
    finally:
        db.close()
    return 0


if __name__ == "__main__":
    sys.exit(main())
