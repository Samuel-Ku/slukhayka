#!/usr/bin/env python3
"""Авто-злиття PR (#2005): знаходить найстаршого готового кандидата і кличе гейт.

Навіщо. Злиття PR трималося на координаторі вручну: оглядач ставив свіжу
мітку `review:pass`, а далі хтось мав сам прогнати `scripts/merge-pr.sh`.
Між цими двома моментами черга стояла без нагляду. Цей скрипт — механічна
половина, яка крутиться за розкладом у GitHub Actions
(`.github/workflows/pr-auto-merge.yml`): вона знімає питання «хто зіллє
готове», але не чіпає жодного рішення, яке за людиною.

Що тут навмисно НЕМАЄ: другої реалізації гейта. Попередній відбір лише
вибирає ОДНОГО кандидата зі списку відкритих PR (див. `skip_reason`);
вердикт «зливати чи ні» завжди віддає `scripts/merge-pr.sh` — включно зі
свіжістю мітки `review:pass`, правок самого гейта і налаштуванням
`delete_branch_on_merge`. Якби відбір міг розійтися з гейтом, безпечна
сторона розбіжності обрана навмисно: відбір суворіший, гейт лишається
останнім словом, а `gh pr merge` напряму цей скрипт не кличе ніколи.

Чому один кандидат за прогін. Squash-злиття рухає `main`; наступний
кандидат після цього — уже проти іншого `main`, і його чеки й вердикт
треба переоцінити свіжим прогоном. Серія злиттів в одному прогоні
зливала б другий PR за доказами, зібраними до першого злиття. Наступний
прогін за розкладом береться сам; ціна — до одного інтервалу розкладу
на PR.

Кандидати — від найстаршого за `createdAt` (поле додано до спільного
списку `scripts/pr_facts.py` саме для цього). PR, чийого запису немає на
сторінці `gh pr list`, відбору не видно: повна сторінка названа
`truncated` попередженням у звіті, а не доказом «черга вся тут».

Межі, названі прямо:

- У CI локальні перевірки гейта (незавершений ребаз у робочій копії,
  цілісність локальної гілки за патчами, #1239) не мають предмета:
  свіжий клон не знає смугових гілок і worktree, тож гейт там дає WARN,
  а не відмову. Цей клас ловить лише локальний прогін
  `scripts/merge-pr.sh` у координатора — автоматизація його не замінює.
- PR, що редагує файли самого гейта, відбір може вибрати, але гейт
  відмовить (код 1), а дозволу `MERGE_PR_ALLOW_GATE_EDITS` воркфлоу
  навмисно не передає: дерево PR не переписує те, що його перевіряє.
- Токен типово `GITHUB_TOKEN` із воркфлоу: злиття ним не тригерить
  workflow-и на `main` після злиття. Як завести PAT для повного
  ланцюга — `docs/runbooks/pr-auto-merge.md`.

Режим типово — сухий (`--dry-run` гейту): голий запуск скрипта нічого
не зливає, як сухий прогін у `scripts/branch-hygiene.py`. Справжнє
злиття вимагає явного `--apply`.

Виклик: python3 scripts/pr-auto-merge.py [--apply] [--dry-run]
       [--repo OWNER/NAME] [--label NAME]
Змінні: PR_AUTO_MERGE_GH — шлях до gh (типово `gh`; потрібен для тестів),
        PR_AUTO_MERGE_LABEL — мітка вердикту (типово `review:pass`),
        PR_AUTO_MERGE_SCRIPT — гейт (типово `merge-pr.sh` поруч із цим
        файлом; потрібен для тестів). Назву мітки гейт отримує тією
        самою змінною `MERGE_PR_LABEL`, тож відбір і гейт не розійдуться
        у виборі мітки.
Коди виходу: 0 — прогін завершено (злито / гейт відмовив / кандидатів
              немає / сухий прогін); 1 — не використовується: відмова
              гейта є очікуваним результатом, а не падінням прогону;
             2 — перевірити не вдалося (GitHub не читається, гейт
              повернув 2, гейт не запустився).
"""

import argparse
import os
import subprocess
import sys
from datetime import datetime, timezone
from pathlib import Path

from pr_facts import GithubUnavailable, fetch_prs

DEFAULT_LABEL = "review:pass"
# Один кандидат за прогін — рішення #2005, а не налаштування: після
# squash-злиття `main` рухається, і другий кандидат за той самий прогін
# зливався б за доказами, зібраними до першого злиття.
MAX_PER_RUN = 1
GREEN = {"SUCCESS", "SKIPPED", "NEUTRAL"}
# Ті самі висновки падання, що в `scripts/merge-pr.sh` (CHECK_FAIL).
RED = {"FAILURE", "TIMED_OUT", "STARTUP_FAILURE", "ACTION_REQUIRED", "STALE", "ERROR"}
GATE_TIMEOUT_SECONDS = 600


def moment(value):
    if not value:
        return None
    try:
        return datetime.fromisoformat(str(value).replace("Z", "+00:00"))
    except ValueError:
        return None


def latest_checks(rollup):
    """Останній прогін кожного чека за назвою — як рахує гейт (#1492).

    GitHub тримає кілька прогонів з однією назвою на одному HEAD: впалий
    лишається у зведенні й після перезапуску в зелене, тож вирішує лише
    найновіший. Незавершений прогін приходить із `completedAt` нульової
    дати (`0001-01-01…`): як справжній час він переміг би старий зелений
    прогін, тому речення падає на `startedAt`, а прогін без жодного
    придатного часу вважається найновішим — невідомість не вибирає
    старіше зелене мовчки.
    """
    sentinel = datetime.max.replace(tzinfo=timezone.utc)

    def recency(item):
        for key in ("completedAt", "startedAt"):
            when = moment(item.get(key))
            if when is not None and when.year > 1970:
                return when
        return sentinel

    latest = {}
    for item in rollup or []:
        name = item.get("name") or item.get("context") or "?"
        when = recency(item)
        current = latest.get(name)
        if current is None or when > current[0]:
            latest[name] = (when, item)
    return {name: item for name, (_, item) in latest.items()}


def check_problems(rollup):
    """Чому чеки не є зеленими доказами, або порожній список, коли зелені.

    Порожній `rollup` — невідомість («GitHub не віддав чеки»), а не
    «усе зелене». Класифікація суворіша за гейт рівно в одному місці:
    невідомий стан контексту рахується «ще біжить», а не мовчки зеленим.
    """
    if not rollup:
        return ["GitHub не віддав жодного чека — це невідомість, не зелене"]
    problems = []
    for name, item in sorted(latest_checks(rollup).items()):
        if item.get("__typename") == "StatusContext":
            state = (item.get("state") or "").upper()
            if state in {"FAILURE", "ERROR"}:
                problems.append(f"'{name}' — {state}")
            elif state != "SUCCESS":
                problems.append(f"'{name}' ще не завершено ({state or 'невідомий стан'})")
            continue
        conclusion = (item.get("conclusion") or "").upper()
        status = (item.get("status") or "").upper()
        if conclusion in RED:
            problems.append(f"'{name}' — {conclusion}")
        elif conclusion == "CANCELLED":
            problems.append(f"'{name}' — скасовано")
        elif conclusion in GREEN:
            continue
        elif status == "COMPLETED":
            problems.append(f"'{name}' завершився без висновку")
        else:
            problems.append(f"'{name}' ще біжить ({status or conclusion or 'невідомий стан'})")
    return problems


def skip_reason(pull, label):
    """Причина, чому PR не кандидат попереднього відбору; None — кандидат.

    Порядок причин — від структурних до доказових: спершу те, що
    автоматизація не лікує ніколи (чернетка, чужа база), потім мітка
    вердикту, потім чеки, потім стан злиття в GitHub.
    """
    if pull.get("isDraft"):
        return "чернетка (draft)"
    base = pull.get("baseRefName") or "невідома"
    if base != "main":
        return f"base={base} — автоматизація зливає лише в main"
    labels = {item.get("name") for item in pull.get("labels") or []}
    if label not in labels:
        return f"немає мітки вердикту '{label}'"
    problems = check_problems(pull.get("statusCheckRollup"))
    if problems:
        return "чеки: " + "; ".join(problems)
    mergeable = pull.get("mergeable") or ""
    merge_state = pull.get("mergeStateStatus") or ""
    if mergeable == "CONFLICTING" or merge_state == "DIRTY":
        return "гілка конфліктує з main"
    if merge_state == "BLOCKED":
        return "GitHub позначив злиття BLOCKED (захист гілки або потрібні рев'ю)"
    if mergeable == "UNKNOWN":
        return "GitHub ще рахує mergeable — наступний прогін переоцінить"
    return None


def candidate_order(pull):
    """Найстарший першим; невідомий час — останнім, а не першим."""
    when = moment(pull.get("createdAt")) or datetime.max.replace(tzinfo=timezone.utc)
    return (when, pull.get("number") or 0)


def select(pulls, label):
    """(кандидати за віком, пропущені з причинами) — відбір, не вердикт."""
    candidates, skipped = [], []
    for pull in pulls:
        reason = skip_reason(pull, label)
        if reason is None:
            candidates.append(pull)
        else:
            skipped.append((pull, reason))
    candidates.sort(key=candidate_order)
    skipped.sort(key=lambda row: row[0].get("number") or 0)
    return candidates[:MAX_PER_RUN], candidates[MAX_PER_RUN:], skipped


def run_gate(merge_script, number, label, apply, stdout):
    """Викликає гейт рівно для одного PR; повертає код виходу автоматизації."""
    command = [str(merge_script), str(number)]
    if not apply:
        command.append("--dry-run")
    env = dict(os.environ)
    env["MERGE_PR_LABEL"] = label
    try:
        completed = subprocess.run(
            command, capture_output=True, text=True, env=env,
            timeout=GATE_TIMEOUT_SECONDS,
        )
    except (OSError, subprocess.TimeoutExpired) as error:
        print(f"FAIL  гейт не запустився ({command[0]}): {error}", file=stdout)
        return 2
    for line in (completed.stdout or "").splitlines():
        print(f"  {line}", file=stdout)
    for line in (completed.stderr or "").splitlines():
        print(f"  {line}", file=stdout)
    if completed.returncode == 0:
        if apply:
            print(f"ЗЛИТО #{number}: гейт пройдено, squash у main виконано цим прогоном.", file=stdout)
        else:
            print(f"DRY-RUN #{number}: гейт злив би цей PR; нічого не злито.", file=stdout)
        return 0
    if completed.returncode == 1:
        # Відмова гейта — очікуваний результат прогону, а не його падіння:
        # запланований кожні 15 хвилин прогін не має червоніти лише тому,
        # що кандидат застарів або вердикт не покриває HEAD. Причина — у
        # виводі гейта вище, прогін зупиняється на цьому кандидатів.
        print(f"ВІДМОВА ГЕЙТА #{number}: гейт не злив PR (код 1). Наступного кандидата цей прогін не бере.", file=stdout)
        return 0
    print(f"FAIL  гейт повернув код {completed.returncode} для #{number} — перевірити чи злити не вдалося; прогін падає.", file=stdout)
    return 2


def main(argv=None, stdout=None):
    stdout = stdout if stdout is not None else sys.stdout
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", help="owner/name; типово — з origin поточної копії")
    parser.add_argument("--gh", default=os.environ.get("PR_AUTO_MERGE_GH", "gh"),
                        help="gh executable (тести підставляють свій)")
    parser.add_argument("--fixture", help="JSON відкритих PR із файлу замість GitHub (офлайн і тести)")
    parser.add_argument("--label", default=os.environ.get("PR_AUTO_MERGE_LABEL", DEFAULT_LABEL),
                        help=f"мітка вердикту огляду (типово '{DEFAULT_LABEL}')")
    parser.add_argument("--apply", action="store_true",
                        help="справді злити кандидата; без прапорця — сухий прогін гейта")
    parser.add_argument("--dry-run", action="store_true",
                        help="явний сухий прогін (типова поведінка без --apply)")
    parser.add_argument("--merge-script",
                        default=os.environ.get("PR_AUTO_MERGE_SCRIPT") or str(Path(__file__).with_name("merge-pr.sh")),
                        help="шлях до гейта (тести підставляють записаний; типово — поруч із цим файлом)")
    args = parser.parse_args(argv)
    if args.apply and args.dry_run:
        parser.error("--apply і --dry-run разом не мають сенсу: вибери один режим")

    try:
        pulls, _comments, truncated = fetch_prs(args.repo, gh=args.gh, fixture=args.fixture)
    except GithubUnavailable as error:
        print(f"FAIL  не вдалося прочитати відкриті PR: {error}", file=stdout)
        print("Далі: перевір `gh auth status`; автоматизація нічого не зливала.", file=stdout)
        return 2

    mode = "apply (зливаю)" if args.apply else "dry-run (нічого не зливаю)"
    print(f"auto-merge: repo={args.repo or 'з origin'} відкритих PR={len(pulls)} режим: {mode}", file=stdout)
    if truncated:
        print("WARN  список відкритих PR урізано лімітом gh — найстаршого кандидата може не бути на сторінці.", file=stdout)
    chosen, waiting, skipped = select(pulls, args.label)
    for pull, reason in skipped:
        print(f"  пропуск #{pull.get('number')}: {reason}", file=stdout)
    if not chosen:
        print("ГОТОВИХ НЕМАЄ: жоден відкритий PR не пройшов попередній відбір; гейт не кликано.", file=stdout)
        return 0
    candidate = chosen[0]
    number = candidate.get("number")
    head = (candidate.get("headRefOid") or "")[:7] or "невідомий"
    created = candidate.get("createdAt") or "невідомий час"
    print(f"КАНДИДАТ #{number} (найстарший): створено {created}, head {head}, "
          f"мітка '{args.label}' стоїть, чеки зелені на попередній перевірці.", file=stdout)
    if waiting:
        names = ", ".join(f"#{pull.get('number')}" for pull in waiting)
        print(f"ще готові за відбором: {names} — їх візьме наступний прогін (один за прогін).", file=stdout)
    print(f"кличу гейт: {args.merge_script} {number}" + ("" if args.apply else " --dry-run"), file=stdout)
    return run_gate(args.merge_script, number, args.label, args.apply, stdout)


if __name__ == "__main__":
    sys.exit(main())
