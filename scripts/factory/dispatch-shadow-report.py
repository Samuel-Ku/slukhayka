#!/usr/bin/env python3
"""Shadow-rule report over recorded evidence (#2029, AC-7).

The frozen shadow rule only predicts: this report reads recorded
predictions and actuals, performs no external actions (the counter is
structurally zero — there is no delivery path here) and reconciles every
discrepancy. A valid window is at least 48 continuous hours under one
frozen rule version with no observation gap longer than
``max_gap_seconds``. A rule change or a gap restarts the window at that
point; too few entries keeps the conclusion open instead of inventing one.

Usage: dispatch-shadow-report.py --evidence evidence.json
Evidence: {"predictions": [{"ts", "rule_version", "input_ref", "predicted"}],
           "actuals": [{"input_ref", "actual", "reconciled"}]}
Exit: 0 valid window, 1 window still open, 2 unreadable evidence.
"""

import argparse
import json
import sys

MIN_WINDOW_SECONDS = 48 * 3600
MAX_GAP_SECONDS = 6 * 3600
DEFAULT_MIN_ENTRIES = 2


def _final_window(predictions, max_gap_seconds):
    """Entries after the last reset: rule-version change or observation gap."""
    ordered = sorted(predictions, key=lambda p: p["ts"])
    window = []
    frozen = None
    previous_ts = None
    for entry in ordered:
        resets = (
            frozen is None
            or entry.get("rule_version") != frozen
            or (previous_ts is not None
                and entry["ts"] - previous_ts > max_gap_seconds)
        )
        if resets:
            window = []
            frozen = entry.get("rule_version")
        window.append(entry)
        previous_ts = entry["ts"]
    return window, frozen


def build_report(predictions, actuals=None, *,
                 max_gap_seconds=MAX_GAP_SECONDS,
                 min_window_seconds=MIN_WINDOW_SECONDS,
                 min_entries=DEFAULT_MIN_ENTRIES):
    window, frozen = _final_window(predictions or [], max_gap_seconds)
    actual_by_ref = {a["input_ref"]: a for a in (actuals or [])}
    unreconciled = []
    for entry in window:
        actual = actual_by_ref.get(entry["input_ref"])
        if actual is None:
            continue
        if (actual.get("actual") != entry.get("predicted")
                and not actual.get("reconciled")):
            unreconciled.append(entry["input_ref"])
    if window:
        window_start = window[0]["ts"]
        window_end = window[-1]["ts"]
        window_seconds = window_end - window_start
    else:
        window_start = window_end = None
        window_seconds = 0
    valid = (window_seconds >= min_window_seconds
             and len(window) >= min_entries
             and not unreconciled)
    return {
        "valid": valid,
        "status": "valid" if valid else "open",
        "frozen_version": frozen,
        "window_start": window_start,
        "window_end": window_end,
        "window_seconds": window_seconds,
        "entries": len(window),
        "unreconciled_discrepancies": unreconciled,
        # The shadow path has no delivery/execution door at all.
        "external_actions": 0,
    }


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__,
                                     formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--evidence", required=True, help="recorded evidence JSON")
    parser.add_argument("--min-entries", type=int, default=DEFAULT_MIN_ENTRIES)
    args = parser.parse_args(argv)
    try:
        with open(args.evidence, encoding="utf-8") as handle:
            data = json.load(handle)
    except (OSError, ValueError) as error:
        print("dispatch-shadow-report: %s" % error, file=sys.stderr)
        return 2
    report = build_report(data.get("predictions", []), data.get("actuals"),
                          min_entries=args.min_entries)
    print(json.dumps(report, ensure_ascii=False, indent=2, sort_keys=True))
    return 0 if report["valid"] else 1


if __name__ == "__main__":
    sys.exit(main())
