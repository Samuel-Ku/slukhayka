#!/usr/bin/env python3
"""Одна копія, що не відстає: підтягнути `main`, смуги й прибрати поглинуте.

Навіщо. `scripts/check-base-sync.sh` бачить розсинхрон лише на PR і лише падає:
«відстати — сигнал, а не заборона». `scripts/branch-hygiene.py` прибирає те, що
доведено вже в `main`, — але коли воно вже мертве. Між ними лишалася копія, яка
тихо старіє: головне дерево стояло далеко позаду `origin/main`, робота сесії
лягала на стару базу, а push відмовляв, бо гілка «відстає». Те саме зі смугами:
вони живуть днями, і ніщо їх не підтягує.

Що робить (у цьому порядку):

  1) `git fetch origin --prune` — свіжий ref, а не той, що лишився з минулого
     разу (вимикається `--no-fetch`);
  2) головне дерево: `git merge --ff-only origin/main`, коли воно стоїть на
     `main` і не має власних комітів; інакше — назване й пропущене;
  3) кожна смуга (`git worktree list`, крім головного дерева й detached):
     `git merge --ff-only origin/main`, а з власними комітами —
     `git merge --no-edit origin/main`; брудна — названа й пропущена;
  4) `scripts/branch-hygiene.py local --apply` — прибрати ЛИШЕ доведено
     поглинуте; правила, пороги й захищені назви живуть там, не тут
     (вимикається `--no-prune`);
  5) один рядок на дію й підсумок.

Межі, названі прямо:

  * push не робить НІКОЛИ: оновлена гілка стає видимою іншим лише після
    push, тож PR на GitHub не рухається, доки його не запушить координатор;
  * чужі смуги (поза цією копією — інший агент, завантажена збірка) не
    чіпаються: їхнє дерево не наше, і merge в ньому — чужа робота; вони названі
    одним рядком;
  * невідстежені файли не читаються (`--untracked-files=no`): вони не блокують
    fast-forward, а прогулянка ними коштує хвилину в смузі з цілим деревом
    завантажень;
  * брудне дерево не чіпається: `git merge` відмовив би, а `--force` стер би
    чужі правки. Відмова git названа в рядку дії, а не схована;
  * `main` із власними комітами не зливається сам: merge-коміт на головній
    лінії — рішення людини, а не таймера;
  * немає `origin/main` — це код 2, а не «усе гаразд»: без бази нема з чим
    порівнювати.

Коди виходу (як у сусідніх механізмів):
    0 — усе, що відставало, підтягнуто (можливо, підтягувати було нічого);
    1 — лишилося те, що вирішує людина: брудне дерево, відмова злиття, гілка
        з відкритим PR, власні коміти на `main`;
    2 — перевірити не вдалося: не git-дерево, немає `origin/main`, fetch не
        пройшов.

Виклик:
    scripts/branch-sync.py plan [--state факти.json]   # сухий прогін
    scripts/branch-sync.py sync [--no-fetch] [--no-prune] [--quiet]
"""

from __future__ import annotations

import argparse
import json
import subprocess
import sys
from pathlib import Path

MAIN_REF = "origin/main"
MAIN_NAME = "main"
HYGIENE = "scripts/branch-hygiene.py"
GIT_TIMEOUT = 60
DIRTY_TIMEOUT = 20


class GitError(Exception):
    pass


def git(*args, cwd=None, check=True, timeout=GIT_TIMEOUT):
    try:
        result = subprocess.run(
            ["git", *args], cwd=cwd, text=True, capture_output=True, timeout=timeout
        )
    except subprocess.TimeoutExpired:
        if check:
            raise GitError("git %s: тайм-аут" % " ".join(args))
        return subprocess.CompletedProcess(
            args, 124, "", "тайм-аут: git %s" % " ".join(args)
        )
    if check and result.returncode:
        raise GitError(
            "git %s: %s"
            % (" ".join(args), (result.stderr or result.stdout).strip())
        )
    return result


def parse_worktrees(text):
    """Блоки `git worktree list --porcelain` — дерево й гілка кожного."""
    entries, current = [], {}
    for line in text.splitlines():
        if not line.strip():
            if current.get("path"):
                entries.append(current)
            current = {}
            continue
        key, _, value = line.partition(" ")
        if key == "worktree":
            current["path"] = value
        elif key == "branch":
            current["branch"] = (
                value[len("refs/heads/"):] if value.startswith("refs/heads/") else value
            )
        elif key == "detached":
            current["detached"] = True
    if current.get("path"):
        entries.append(current)
    return entries


def behind_ahead(path):
    """Скільки комітів лише в `origin/main` і лише тут; None — немає ref."""
    result = git(
        "rev-list", "--left-right", "--count", "%s...HEAD" % MAIN_REF,
        cwd=path, check=False,
    )
    if result.returncode:
        return None, None
    left, _, right = result.stdout.strip().partition("\t")
    return int(left), int(right)


def dirty(path):
    """Незакомічені рядки; None — стан не прочитано.

    `--untracked-files=no`: невідстежений файл не блокує fast-forward, а
    прогулянка ним коштує хвилину в смузі з цілим деревом завантажень.
    """
    result = git(
        "status", "--porcelain", "--untracked-files=no",
        cwd=path, check=False, timeout=DIRTY_TIMEOUT,
    )
    if result.returncode:
        return None
    return [row for row in result.stdout.splitlines() if row.strip()]


def collect(root=None):
    """Факти про копію: головне дерево, його база й кожна смуга."""
    root = Path(git("rev-parse", "--show-toplevel", cwd=root).stdout.strip())
    branch = git("rev-parse", "--abbrev-ref", "HEAD", cwd=root).stdout.strip()
    behind, ahead = behind_ahead(root)
    facts = {
        "root": str(root),
        "branch": branch,
        "main": {"behind": behind, "ahead": ahead, "dirty": dirty(root)},
        "lanes": [],
        "external": [],
    }
    listed = git("worktree", "list", "--porcelain", cwd=root).stdout
    for entry in parse_worktrees(listed):
        path = Path(entry["path"])
        if path == root or entry.get("detached") or not path.is_dir():
            continue
        if not path.is_relative_to(root):
            # Смуга іншої копії (інший агент, завантажена збірка): її дерево
            # не наше, і merge в ньому — чужа робота.
            facts["external"].append(
                {"path": str(path), "branch": entry.get("branch")}
            )
            continue
        lane_behind, lane_ahead = behind_ahead(path)
        facts["lanes"].append(
            {
                "path": str(path),
                "branch": entry.get("branch"),
                "behind": lane_behind,
                "ahead": lane_ahead,
                "dirty": dirty(path),
            }
        )
    return facts


def plan(facts, rebase_local=False):
    """Що зробити з цими фактами — без жодного git-виклику."""
    actions = []

    def add(kind, target, say, path=None):
        actions.append({"kind": kind, "target": target, "say": say, "path": path})

    main = facts["main"]
    root = facts["root"]
    if main.get("behind") is None:
        add("unknown", MAIN_NAME, "немає %s: відстати ні з чим порівнювати" % MAIN_REF, root)
    elif facts.get("branch") != MAIN_NAME:
        add("human", MAIN_NAME,
            "головне дерево на «%s», а не %s: підтягувати нема чого"
            % (facts.get("branch"), MAIN_NAME), root)
    elif main.get("dirty") is None:
        add("unknown", MAIN_NAME, "не вдалося прочитати стан дерева", root)
    elif main["dirty"]:
        add("human", MAIN_NAME, "дерево брудне: підтягнути руками", root)
    elif main.get("ahead") and rebase_local:
        add("rebase", MAIN_NAME,
            "main позаду на %d і має власні %d → rebase (локальні коміти, ще не пушені)"
            % (main["behind"], main["ahead"]), root)
    elif main.get("ahead"):
        add("human", MAIN_NAME,
            "main має власні коміти (%d): merge-коміт на головній лінії — рішення "
            "людини; `--rebase-local` перепише їх на %s" % (main["ahead"], MAIN_REF),
            root)
    elif main.get("behind"):
        add("advance", MAIN_NAME,
            "main позаду на %d → fast-forward" % main["behind"], root)
    for lane in facts.get("lanes") or []:
        branch = lane.get("branch") or lane["path"]
        if lane.get("behind") is None:
            add("unknown", branch, "немає %s у %s" % (MAIN_REF, lane["path"]), lane["path"])
        elif lane.get("dirty") is None:
            add("unknown", branch, "не вдалося прочитати стан дерева", lane["path"])
        elif not lane["behind"]:
            continue
        elif lane.get("dirty"):
            add("human", branch,
                "позаду на %d, а дерево брудне: підтягнути руками" % lane["behind"],
                lane["path"])
        elif lane.get("ahead"):
            add("merge", branch,
                "позаду на %d й має свої %d → merge (коміт)" % (lane["behind"], lane["ahead"]),
                lane["path"])
        else:
            add("advance", branch,
                "позаду на %d → fast-forward" % lane["behind"], lane["path"])
    if facts.get("external"):
        add("external", "external",
            "зовнішні смуги: %d — поза цією копією, не чіпаються"
            % len(facts["external"]))
    return actions


def apply(actions):
    """Виконати дії; відмова git лишається в рядку, а не тоне."""
    results = []
    for action in actions:
        if action["kind"] not in ("advance", "merge", "rebase"):
            results.append(dict(action, result="unknown" if action["kind"] == "unknown" else "skipped"))
            continue
        if action["kind"] == "rebase":
            path = action["path"]
            directory = git("rev-parse", "--absolute-git-dir", cwd=path, check=False)
            if directory.returncode or not directory.stdout.strip():
                results.append(dict(action, result="unknown", detail="невідомий каталог Git"))
                continue
            gitdir = Path(directory.stdout.strip())
            states = [gitdir / name for name in ("rebase-merge", "rebase-apply")]
            if any(state.exists() for state in states):
                results.append(dict(action, result="failed", detail="rebase вже триває"))
                continue
            attempt = git("rebase", MAIN_REF, cwd=path, check=False)
            if attempt.returncode:
                if any((state / "head-name").is_file() for state in states):
                    git("rebase", "--abort", cwd=path, check=False)
                detail = (attempt.stderr or attempt.stdout).strip().splitlines()
                results.append(
                    dict(action, result="failed",
                         detail=detail[0] if detail else "git rebase failed")
                )
            else:
                results.append(dict(action, result="done"))
            continue
        arguments = (
            ["merge", "--ff-only", MAIN_REF]
            if action["kind"] == "advance"
            else ["merge", "--no-edit", MAIN_REF]
        )
        attempt = git(*arguments, cwd=action.get("path"), check=False)
        if attempt.returncode:
            detail = (attempt.stderr or attempt.stdout).strip().splitlines()
            results.append(
                dict(action, result="failed", detail=detail[0] if detail else "git merge failed")
            )
        else:
            results.append(dict(action, result="done"))
    return results


def prune(root):
    """Прибрати доведено поглинуте — правила живуть у `branch-hygiene.py`."""
    script = Path(root) / HYGIENE
    if not script.is_file():
        return {"kind": "prune", "result": "skipped", "say": "немає %s" % HYGIENE}
    attempt = subprocess.run(
        [sys.executable, str(script), "local", "--apply", "--no-out", "--json", "-"],
        cwd=root, text=True, capture_output=True,
    )
    say = "прибирання"
    deleted = None
    if attempt.stdout.strip():
        try:
            payload = json.loads(attempt.stdout)
        except json.JSONDecodeError:
            payload = None
        if isinstance(payload, dict) and "deleted" in payload:
            deleted = len(payload["deleted"])
    if deleted is not None:
        say = "прибирання: %d" % deleted
    if attempt.returncode == 0:
        return {"kind": "prune", "result": "done", "say": say}
    if attempt.returncode == 1:
        return {"kind": "prune", "result": "failed", "say": say}
    return {"kind": "prune", "result": "unknown", "say": say}


def render(results, quiet=False):
    """Рядки для людини: дії, відмови, підсумок."""
    lines = []
    for item in results:
        if item.get("kind") == "prune":
            if item["result"] != "done":
                lines.append("%s → %s" % (item["say"], item["result"]))
            elif not quiet:
                lines.append("%s → done" % item["say"])
            continue
        if item.get("kind") == "external":
            if not quiet:
                lines.append(item["say"])
            continue
        if quiet and item["result"] == "done":
            continue
        line = "%s: %s → %s" % (item["target"], item["say"], item["result"])
        if item.get("detail"):
            line = "%s (%s)" % (line, item["detail"])
        lines.append(line)
    counts = {}
    for item in results:
        counts[item["result"]] = counts.get(item["result"], 0) + 1
    lines.append(
        "підсумок: done %d, human %d, failed %d, unknown %d, skipped %d"
        % (
            counts.get("done", 0),
            sum(1 for item in results if item.get("kind") == "human"),
            counts.get("failed", 0),
            counts.get("unknown", 0),
            counts.get("skipped", 0),
        )
    )
    return lines


def exit_code(results):
    if any(item["result"] == "unknown" for item in results):
        return 2
    if any(item["kind"] == "human" or item["result"] == "failed" for item in results):
        return 1
    return 0


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("command", choices=("plan", "sync"))
    parser.add_argument("--root", help="корінь копії (типово — поточна тека)")
    parser.add_argument("--state", help="факти з JSON замість збору (для `plan`)")
    parser.add_argument("--main-only", action="store_true",
                        help="лише головне дерево: смуги не чіпати")
    parser.add_argument("--no-fetch", action="store_true", help="не оновлювати ref")
    parser.add_argument("--no-prune", action="store_true", help="не прибирати поглинуте")
    parser.add_argument("--rebase-local", action="store_true",
                        help="переписати власні (ще не пушені) коміти main на origin/main")
    parser.add_argument("--quiet", action="store_true", help="лише те, що лишилося людині")
    options = parser.parse_args(argv)
    if options.state is not None and options.command != "plan":
        parser.error("--state доступний лише для plan")
    try:
        if options.state:
            facts = json.loads(Path(options.state).read_text(encoding="utf-8"))
        else:
            root = options.root
            if not options.no_fetch:
                # fetch мусить іти в ТІЙ копії, яку просили: інакше він оновлює
                # ref поточної теки, а `collect` міряє стару базу — і `sync`
                # мовчки не робить нічого.
                root = git(
                    "rev-parse", "--show-toplevel", cwd=options.root
                ).stdout.strip()
                fetched = git("fetch", "origin", "--prune", cwd=root, check=False)
                if fetched.returncode:
                    print(
                        "branch-sync: fetch не пройшов: %s"
                        % (fetched.stderr or fetched.stdout).strip(),
                        file=sys.stderr,
                    )
                    return 2
            facts = collect(root)
    except (GitError, OSError, ValueError, json.JSONDecodeError) as error:
        print("branch-sync: %s" % error, file=sys.stderr)
        return 2
    if options.main_only:
        facts["lanes"] = []
        options.no_prune = True
    actions = plan(facts, options.rebase_local)
    if options.command == "plan":
        # Сухий прогін: те, що `sync` зробив би, — «зроблено», а не «advance»;
        # «human» і «unknown» лишаються собою, бо це не дія.
        results = [
            dict(action, result="done"
                 if action["kind"] in ("advance", "merge", "rebase")
                 else action["kind"])
            for action in actions
        ]
        if not options.no_prune:
            results.append(
                {"kind": "prune", "result": "done",
                 "say": "прибирання: %s local --apply" % HYGIENE}
            )
        for line in render(results, options.quiet):
            print(line)
        return exit_code(results)
    results = apply(actions)
    if not options.no_prune:
        results.append(prune(facts["root"]))
    for line in render(results, options.quiet):
        print(line)
    return exit_code(results)


if __name__ == "__main__":
    sys.exit(main())
