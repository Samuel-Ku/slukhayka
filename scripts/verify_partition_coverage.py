#!/usr/bin/env python3
"""Check partition contributions and, in CI, the merged Kover thresholds."""

from __future__ import annotations

import argparse
import sys
import xml.etree.ElementTree as ET
from decimal import Decimal, ROUND_HALF_UP
from pathlib import Path


EXPECTED_METHODS = {"pureJvm", "roomRobolectric", "composeRoborazzi"}


def verify(report: Path, *, ci_thresholds: bool = False) -> None:
    root = ET.parse(report).getroot()
    if ci_thresholds:
        verify_thresholds(root)
    probe = next(
        (
            item
            for item in root.findall(".//class")
            if item.attrib.get("name", "").endswith("/PartitionCoverageProbe")
        ),
        None,
    )
    if probe is None:
        raise ValueError("PartitionCoverageProbe is absent from the merged Kover report")

    covered: set[str] = set()
    for method in probe.findall("method"):
        counter = method.find("counter[@type='INSTRUCTION']")
        if counter is not None and int(counter.attrib["covered"]) > 0:
            covered.add(method.attrib["name"])
    missing = EXPECTED_METHODS - covered
    if missing:
        raise ValueError(f"partition coverage contributions are missing: {sorted(missing)}")


def verify_thresholds(root: ET.Element) -> None:
    # Kover 0.9.9's minBound(Int) defaults to LINE. Its IntelliJ verifier
    # rounds the covered fraction to six decimal places and skips empty units.
    for unit, minimum in (("LINE", Decimal("0.15")), ("BRANCH", Decimal("0.09"))):
        counters = root.findall(f"counter[@type='{unit}']")
        if len(counters) != 1:
            raise ValueError(f"expected exactly one project-wide {unit} counter")
        covered = int(counters[0].get("covered", ""))
        missed = int(counters[0].get("missed", ""))
        if covered < 0 or missed < 0:
            raise ValueError(f"invalid project-wide {unit} counter")
        total = covered + missed
        if total == 0:
            continue
        rate = (Decimal(covered) / total).quantize(Decimal("0.000001"), rounding=ROUND_HALF_UP)
        if rate < minimum:
            raise ValueError(f"{unit} coverage {rate:.4%} is below {minimum:.0%}")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("report", type=Path)
    parser.add_argument("--ci-thresholds", action="store_true", help="enforce CI line and branch minimums")
    args = parser.parse_args()
    try:
        verify(args.report, ci_thresholds=args.ci_thresholds)
    except (OSError, ET.ParseError, ValueError) as error:
        print(f"partition coverage error: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
