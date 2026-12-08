#!/usr/bin/env python3
"""Щотижнева перевірка безкоштовних моделей OpenCode Go.

Читає каталог моделей провайдера (через ``opencode models`` або з файлу),
відбирає безкоштовні моделі ``opencode-go/*`` і порівнює їх із набором,
який реально підключений у фабриці. Звіт (нові / зниклі / без змін) друкується
в stdout і, за бажанням, записується у файл. Перевірка НІКОЛИ не підключає
моделі автоматично — вона лише повідомляє про різницю.
"""
from __future__ import annotations

import argparse
import json
import subprocess
import sys
from datetime import datetime, timezone
from pathlib import Path


def filter_free_models(model_ids):
    """Повертає лише безкоштовні моделі провайдера opencode-go."""
    out = []
    for mid in model_ids:
        if not isinstance(mid, str):
            continue
        mid = mid.strip()
        if not mid or not mid.startswith("opencode-go/"):
            continue
        name = mid.split("/", 1)[1]
        if "free" in name.lower():
            out.append(mid)
    # стабільний порядок, без дублікатів
    seen = set()
    result = []
    for m in out:
        if m in seen:
            continue
        seen.add(m)
        result.append(m)
    result.sort()
    return result


def diff_models(catalogue_free, connected):
    cat = set(catalogue_free)
    con = set(connected)
    new = sorted(cat - con)
    removed = sorted(con - cat)
    unchanged = sorted(cat & con)
    return {"new": new, "removed": removed, "unchanged": unchanged}


def load_models_from_file(path):
    lines = Path(path).read_text(encoding="utf-8").splitlines()
    return [ln.strip() for ln in lines if ln.strip()]


def load_connected(path):
    p = Path(path)
    if not p.exists():
        return []
    data = json.loads(p.read_text(encoding="utf-8"))
    if isinstance(data, list):
        return [str(x) for x in data]
    if isinstance(data, dict) and "models" in data:
        return [str(x) for x in data["models"]]
    return []


def fetch_models():
    proc = subprocess.run(
        ["opencode", "models"],
        check=False,
        capture_output=True,
        text=True,
    )
    if proc.returncode != 0:
        raise RuntimeError(
            "не вдалося отримати каталог моделей: " + (proc.stderr or "").strip()[:500]
        )
    return [ln.strip() for ln in proc.stdout.splitlines() if ln.strip()]


def build_report(catalogue_free, connected, source):
    d = diff_models(catalogue_free, connected)
    return {
        "generated_at": datetime.now(timezone.utc).isoformat(),
        "source": source,
        "catalogue_free": sorted(catalogue_free),
        "connected": sorted(connected),
        "new": d["new"],
        "removed": d["removed"],
        "unchanged": d["unchanged"],
        "auto_connected": False,
    }


def main(argv=None):
    parser = argparse.ArgumentParser(prog="opencode_go_free_models")
    parser.add_argument("--models-file", default=None,
                        help="Файл зі списком моделей (офлайн). Якщо не задано — виклик opencode models.")
    parser.add_argument("--connected-file", default=None,
                        help="JSON-файл підключеного набору безкоштовних моделей.")
    parser.add_argument("--report", default=None,
                        help="Шлях для запису звіту (JSON).")
    parser.add_argument("--source", default="opencode models",
                        help="Підпис джерела каталогу у звіті.")
    args = parser.parse_args(argv)

    if args.models_file:
        raw_models = load_models_from_file(args.models_file)
        source = args.source if args.source != "opencode models" else f"file:{args.models_file}"
    else:
        raw_models = fetch_models()
        source = args.source

    catalogue_free = filter_free_models(raw_models)

    if args.connected_file:
        connected = load_connected(args.connected_file)
    else:
        connected = []

    report = build_report(catalogue_free, connected, source)

    text = json.dumps(report, ensure_ascii=False, indent=2)
    print(text)
    if args.report:
        out = Path(args.report)
        out.parent.mkdir(parents=True, exist_ok=True)
        out.write_text(text + "\n", encoding="utf-8")
    return 0


if __name__ == "__main__":
    sys.exit(main())
