#!/usr/bin/env python3
"""Стан фабрики одним читанням: PR, перевірки, QA-звіт і порядок гілок.

Навіщо. Один рядок правди — «що червоне і чому» — коштував шести викликів:
`git_status` (утім 40 файлів), `gh pr view`, `gh pr checks`, `gh run view
--log-failed` (1400 рядків на один червоний), три `git branch | wc -l` і
`branch-hygiene.py local`. Питання «у якому стані фабрика» повторюється
кожного кола, і щоразу ті самі шість.

Що друкує:
  * PR — номер, база й голова, mergeable;
  * перевірки — скільки зелених, пропущених і червоних, і на кожен червоний
    ПЕРШИЙ рядок, що називає тест (`FAIL test_…`), а не 1400 рядків логу;
  * QA — свіжий `docs/qa/<дата>/report.md` і скільки в ньому багів;
  * гілки — три числа: локальні, дерева, `origin`.

Межа названа: логи червоних читаються лише для них (`--logs N`, типово 3) і
лише з `--logs`-джоби, тож червоний, чий лог не влізе в N, названий без
першого тесту; `--no-logs` вимикає це зовсім. Без `gh` (немає автентифікації
або мережі) PR і перевірки — невідомість (`—`), а не «зедено»: код виходу 2.

Коди виходу: 0 — жодного червоного; 1 — є червоні перевірки; 2 — стан PR не
прочитати.
"""

from __future__ import annotations

import argparse
import json
import re
import subprocess
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import pr_facts  # noqa: E402

# Джоби, лог яких читається за першим тестом: більше — це знову 1400 рядків.
DEFAULT_LOGS = 3

# Перший рядок логу, що називає тест або збій. `FAIL:` — рядок unittest, `##
# [error]` — крок GitHub Actions, `AssertionError:` — те, що впало.
FAILING = re.compile(r"^(?:FAIL(?::|  )|ERROR(?::|  )|##\[error\]|AssertionError)", re.MULTILINE)


class StatusError(Exception):
    """Те, що прочитати не вдалося. Невідомість, а не «зелено»."""


def run(root: Path, argv: list[str], timeout: int = 60) -> str:
    """Вивід команди або `StatusError`: порожній вивід замість відмови — не факт."""
    try:
        result = subprocess.run(argv, cwd=str(root), capture_output=True, text=True,
                                check=False, timeout=timeout)
    except (OSError, subprocess.TimeoutExpired) as error:
        raise StatusError("%s: %s" % (argv[0], error)) from error
    if result.returncode != 0:
        lines = result.stderr.strip().splitlines()
        raise StatusError("%s: %s" % (argv[0], lines[-1] if lines else result.returncode))
    return result.stdout


def git(root: Path, *args: str) -> str:
    return run(root, ["git", *args])


def gh(root: Path, *args: str) -> str:
    return run(root, ["gh", *args])


def branch_of(root: Path) -> str:
    return git(root, "rev-parse", "--abbrev-ref", "HEAD").strip()


def head_of(root: Path) -> str:
    return git(root, "rev-parse", "HEAD").strip()


def pull_request(root: Path, branch: str) -> dict | None:
    """Відкритий PR цієї гілки — тим самим читачем, що `pr-snapshot` і `pr_queue`.

    `pr_facts.fetch_prs` — один список полів на всіх читачів: нове поле
    перевірки з'являється в одному місці, а не в трьох. Відмова GitHub — це
    `StatusError`, а не `None`: `None` означає «PR немає», і зливати ці два
    стани означало б звітувати невідомість як відсутність.
    """
    try:
        pulls, _comments, _truncated = pr_facts.fetch_prs(root=root)
    except pr_facts.GithubUnavailable as error:
        raise StatusError(str(error)) from error
    if not pulls:
        return None
    for pull in pulls:
        if pull.get("headRefName") == branch:
            return pull
    head = head_of(root)
    for pull in pulls:
        if pull.get("headRefOid") == head:
            return pull
    return None


def check_line(check: dict) -> str:
    """Один рядок перевірки: ім'я, стан і робота, до якої вона належить."""
    name = check.get("name") or check.get("context") or "?"
    state = check.get("conclusion") or check.get("state") or check.get("status") or "?"
    job = ""
    url = check.get("detailsUrl") or check.get("targetUrl") or ""
    match = re.search(r"/job/(\d+)", url)
    if match:
        job = " — job %s" % match.group(1)
    return "%s (%s)%s" % (name, str(state).lower(), job)


def red_checks(pull: dict) -> list[dict]:
    """Червоні перевірки PR — ті, що називають першим рядком `FAIL`."""
    return [check for check in pull.get("statusCheckRollup") or []
            if (check.get("conclusion") or check.get("state")) in {"FAILURE", "ERROR",
                                                                 "CANCELLED"}]


def first_failure(root: Path, job: str) -> str:
    """Перший рядок логу кроку, що називає тест або збій."""
    try:
        output = gh(root, "run", "view", "--job", job, "--log-failed")
    except StatusError as error:
        return "лог не прочитати: %s" % error
    for line in output.splitlines():
        for match in FAILING.finditer(line):
            return line[match.start():].strip()[:200]
    return ""


def qa_report(root: Path) -> tuple[str, int] | None:
    """Свіжий QA-звіт і кількість багів у ньому — або `None`, якщо звітів немає."""
    reports = sorted((root / "docs" / "qa").glob("*/report.md"),
                     key=lambda path: path.stat().st_mtime)
    if not reports:
        return None
    report = reports[-1]
    bugs = report.parent / "bugs.json"
    count = 0
    if bugs.is_file():
        try:
            count = len(json.loads(bugs.read_text(encoding="utf-8")).get("bugs") or [])
        except (ValueError, OSError):
            count = -1
    return str(report.relative_to(root)), count


def branches(root: Path) -> dict[str, int]:
    local = git(root, "for-each-ref", "--format=%(refname)", "refs/heads").splitlines()
    remote = git(root, "for-each-ref", "--format=%(refname)", "refs/remotes/origin").splitlines()
    trees = [line for line in git(root, "worktree", "list", "--porcelain").splitlines()
             if line.startswith("worktree ")]
    return {"local": len(local), "worktrees": len(trees), "origin": len(remote)}


def describe_behind(root: Path) -> str:
    try:
        behind, ahead = git(root, "rev-list", "--left-right", "--count",
                            "origin/main...HEAD").split()
        return "позаду %s, попереду %s" % (behind, ahead)
    except StatusError as error:
        return "origin/main не прочитати: %s" % error


def status(root: Path, logs: int = DEFAULT_LOGS) -> dict:
    """Все, що потрібно, щоб сказати «ось де фабрика».

    QA-звіт і порядок гілок читаються ЗАВЖДИ: відмова `gh` не робить їх
    невідомими, інакше половина стану зникала б разом із мережею.
    """
    report: dict = {"branch": branch_of(root), "head": head_of(root),
                    "behind": describe_behind(root), "pull": None,
                    "checks": {"green": 0, "skipped": 0, "red": []},
                    "qa": None, "branches": branches(root), "unknown": []}
    qa = qa_report(root)
    report["qa"] = {"report": qa[0], "bugs": qa[1]} if qa else None
    try:
        pull = pull_request(root, report["branch"])
    except (StatusError, ValueError) as error:
        report["unknown"].append("PR не прочитати: %s" % error)
        return report
    if pull is None:
        report["unknown"].append("відкритого PR на цю гілку немає")
        return report
    checks = pull.get("statusCheckRollup") or []
    red = red_checks(pull)
    report["pull"] = {"number": pull.get("number"), "title": pull.get("title"),
                      "base": pull.get("baseRefName"), "head": pull.get("headRefOid"),
                      "mergeable": pull.get("mergeable"),
                      "review": pull.get("reviewDecision")}
    report["checks"]["green"] = sum(
        1 for check in checks
        if (check.get("conclusion") or check.get("state")) in {"SUCCESS", "NEUTRAL"})
    report["checks"]["skipped"] = sum(
        1 for check in checks
        if (check.get("conclusion") or check.get("state")) in {"SKIPPED", "PENDING", "QUEUED"})
    for check in red[:max(0, logs)]:
        job = re.search(r"/job/(\d+)", check.get("detailsUrl") or "")
        if job:
            report["checks"]["red"].append(
                {"line": check_line(check), "first": first_failure(root, job.group(1))})
    for check in red[max(0, logs):]:
        report["checks"]["red"].append({"line": check_line(check), "first": ""})
    return report


def render(report: dict) -> str:
    lines = []
    pull = report["pull"]
    if pull:
        lines.append("PR        #%s  %s <- %s  голова %s  mergeable: %s"
                     % (pull["number"], pull["base"], report["branch"],
                        (pull["head"] or "")[:8], pull["mergeable"]))
    else:
        lines.append("PR        —")
    lines.append("гілка     %s (%s)" % (report["branch"], report["behind"]))
    checks = report["checks"]
    lines.append("перевірки %d зелено · %d пропущено · %d червоно"
                 % (checks["green"], checks["skipped"], len(checks["red"])))
    for red in checks["red"]:
        lines.append("  ЧЕРВОНО  %s" % red["line"])
        if red["first"]:
            lines.append("           %s" % red["first"])
    qa = report["qa"]
    lines.append("QA        %s · багів: %d" % (qa["report"], qa["bugs"])
                 if qa else "QA        —")
    counts = report["branches"]
    lines.append("гілки     %d локальних · %d дерев · %d в origin"
                 % (counts["local"], counts["worktrees"], counts["origin"]))
    for unknown in report["unknown"]:
        lines.append("НЕВІДОМО  %s" % unknown)
    return "\n".join(lines)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter,
    )
    parser.add_argument("--root", type=Path, default=Path("."),
                        help="корінь дерева (типово — поточний каталог)")
    parser.add_argument("--logs", type=int, default=DEFAULT_LOGS,
                        help="скільком червоним прочитати лог за першим тестом "
                             "(типово %d; 0 — жодному)" % DEFAULT_LOGS)
    parser.add_argument("--no-logs", action="store_true",
                        help="не читати логів зовсім (швидкий стан по перевірках)")
    parser.add_argument("--json", action="store_true", help="стан одним JSON")
    args = parser.parse_args(argv)
    logs = 0 if args.no_logs else args.logs
    try:
        report = status(args.root, logs=logs)
    except StatusError as error:
        print("status: %s" % error, file=sys.stderr)
        return 2
    if args.json:
        print(json.dumps(report, ensure_ascii=False, indent=2, sort_keys=True))
    else:
        print(render(report))
    if report["unknown"]:
        return 2
    return 1 if report["checks"]["red"] else 0


if __name__ == "__main__":
    sys.exit(main())
