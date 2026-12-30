#!/usr/bin/env python3
"""Run a trusted JSON command plan. Release dependents on completion events."""

import argparse
from collections import deque
from concurrent.futures import FIRST_COMPLETED, ThreadPoolExecutor, wait
from graphlib import TopologicalSorter
import json
from pathlib import Path
import subprocess
import tempfile


def unique_fields(pairs):
    # A second "needs" must never silently discard prerequisites.
    if len(dict(pairs)) != len(pairs):
        raise ValueError("duplicate task field")
    return dict(pairs)


def validate(plan):
    if not isinstance(plan, list) or not plan:
        raise ValueError("expected a nonempty array of tasks")
    tasks = {}
    graph = TopologicalSorter()
    for item in plan:
        if not isinstance(item, dict) or item.keys() - {"id", "argv", "needs"}:
            raise ValueError("expected task with id, argv and optional needs")
        name, argv, needs = item.get("id"), item.get("argv"), item.get("needs", [])
        if not isinstance(name, str) or not name.strip() or name in tasks:
            raise ValueError(f"invalid or duplicate task id: {name!r}")
        if (not isinstance(argv, list) or not argv or not argv[0]
                or any(not isinstance(arg, str) or "\0" in arg for arg in argv)):
            raise ValueError(f"{name}: expected a command argument array")
        if (not isinstance(needs, list) or not all(isinstance(n, str) for n in needs)
                or len(needs) != len(set(needs))):
            raise ValueError(f"{name}: expected distinct prerequisite IDs")
        tasks[name] = (argv, needs)
        graph.add(name, *needs)
    for name, (_, needs) in tasks.items():
        missing = set(needs) - tasks.keys()
        if missing:
            raise ValueError(f"{name}: unknown prerequisites {sorted(missing)}")
    graph.prepare()  # Reject cycles before starting even an unrelated root.
    return tasks, graph


def execute(argv, log):
    with log.open("wb") as output:
        try:
            return subprocess.run(argv, stdin=subprocess.DEVNULL, stdout=output,
                                  stderr=subprocess.STDOUT).returncode
        except OSError as error:
            output.write(str(error).encode())
            return 127 if isinstance(error, FileNotFoundError) else 126


def emit(name, state, **details):
    print(json.dumps({"id": name, "state": state, **details}), flush=True)


def run(tasks, graph, jobs):
    root = Path.cwd() / ".remote-runs"
    root.mkdir(exist_ok=True)
    directory = Path(tempfile.mkdtemp(prefix="queue-", dir=root))
    ready = deque(graph.get_ready())
    failed = set()
    active = {}
    launched = 0
    with ThreadPoolExecutor(max_workers=jobs) as pool:
        while ready or active:
            while ready and len(active) < jobs:
                name = ready.popleft()
                argv, needs = tasks[name]
                blockers = [parent for parent in needs if parent in failed]
                if blockers:
                    failed.add(name)
                    emit(name, "blocked", blocked_by=blockers)
                    graph.done(name)
                    ready.extend(graph.get_ready())
                    continue
                launched += 1
                log = directory / f"{launched}.log"
                emit(name, "running", log=str(log))
                active[pool.submit(execute, argv, log)] = (name, str(log))
            if active:
                completed, _ = wait(active, return_when=FIRST_COMPLETED)
                for future in completed:
                    name, log = active.pop(future)
                    code = future.result()
                    if code:
                        failed.add(name)
                    emit(name, "failed" if code else "passed", exit=code, log=log)
                    graph.done(name)
                ready.extend(graph.get_ready())
    return int(bool(failed))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("plan", type=Path)
    parser.add_argument("--jobs", type=int, default=1, help="maximum concurrent commands (default 1)")
    args = parser.parse_args()
    if args.jobs < 1:
        parser.error("--jobs must be positive")
    try:
        tasks, graph = validate(json.loads(args.plan.read_text(encoding="utf-8"), object_pairs_hook=unique_fields))
    except (OSError, ValueError) as error:
        parser.error(str(error))
    return run(tasks, graph, args.jobs)


if __name__ == "__main__":
    raise SystemExit(main())
