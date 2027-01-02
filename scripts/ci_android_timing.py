#!/usr/bin/env python3
"""Замір повного Android CI PR за даними GitHub Actions (етап 1 CI вдвічі швидше).

Інструмент лише читає GitHub API через `gh api` (жодних записів у GitHub, змін
workflow, налаштувань чи оплачуваних раннерів). Він будує відтворюваний звіт:
вибірку останніх завершених повних Android PR, один рядок на спробу
(`run_id` + `run_attempt`) для перевірки, p50/p90 для зіставних успішних перших
спроб і явні причини виключень.

Що саме міряється (і чого не міряється):

  * повний Android PR — завершений прогін `ci.yml` з подією `pull_request`, де
    присутні всі штатні джоби повного Android PR із `ci.yml` (десять частин JVM,
    Kover, Android Lint, R8, Recommendation eval, API 35, класифікація, гейти й
    script-tests). `web` і `signed-smoke-apk` — умовні/релізні джоби, вони не
    входять у штатний набір; якщо `web` усе ж виконався, його назва лишається в
    `extra_executed_jobs`, а його runner-хвилини входять у загальну суму
    `runner_minutes_total` (окремого поля для web немає). Зіставна вибірка бере
    останній завершений повний Android
    прогін на кожну окрему гілку PR; старіші прогони тієї самої гілки
    перелічуються як виключені (`superseded_by_newer_run_same_branch`).
  * однаковий набір штатних джобів із виконаними кроками — усі штатні джоби
    присутні одноразово й виконали свої робочі кроки (для JVM, Lint, R8,
    Recommendation eval, Kover, API 35 і script-tests це саме робочі кроки
    блоку `ci.yml`, а не лише setup/receipt). Пропущена частина матриці,
    відсутній timestamp, дубль джоби, повторна спроба, скасування чи помилка
    дають окремий рядок з причиною й не потрапляють у p50/p90.
  * `elapsed_s` — від `created_at` спроби до технічного завершення: максимум
    `completed_at` виконаних джоб спроби. Черга входить; сума паралельних джоб
    сюди не додається. Паралельні інтервали — це стінний час, а не сума.
  * `first_useful_start_s` — від `created_at` до найранішого `started_at`
    Android-перевірки (JVM-частини, Lint, R8, Recommendation eval, Kover, API 35).
  * `queue_s` — черга на критичному шляху від створення спроби до технічного
    завершення: сума очікувань лише тих етапів, що ведуть до останньої
    виконаної джоби. Паралельні очікування різних гілок не додаються.
  * JVM/Kover/API 35 — окремі інтервали залежностей:
      - JVM: від завершення `classify` до завершення останньої частини JVM;
        `jvm_queue_s` — доки стартували всі частини після `classify`,
        `jvm_run_s` — стінний час від усіх стартів до останнього завершення.
      - Kover: від завершення передумов (`classify` і всі JVM) до завершення
        Kover; `kover_queue_s` — очікування після передумов, `kover_run_s` —
        робота Kover.
      - API 35: від завершення передумов (`release-lineage` і `classify`) до
        завершення API 35; `api35_queue_s` — очікування після передумов,
        `api35_run_s` — робота API 35.
    Для залежних джоб відлік черги починається після завершення передумов.
  * `runner_minutes_*` — сума `completed_at − started_at` окремо для всіх
    виконаних джоб, JVM-частин, Kover й API 35. Це окремий раннер-час, а не
    тривалість PR.
  * p50/p90 — лінійна інтерполяція за відсортованими значеннями зіставних
    рядків (успішна перша спроба). Мала вибірка не приховується: якщо
    зіставних рядків менше за `MIN_SAMPLE`, у звіті є `small_sample: true` і
    попередження; p50/p90 при цьому рахуються лише за наявними рядками.

Коди виходу: 0 — звіт побудовано (попередження про малу вибірку не є
помилкою); 2 — перевірити/прочитати не вдалося (немає `gh`, API помилка,
немає workflow/очікуваних джоб, некоректний аргумент, не прочитано ревізію
`origin`).

Перевикористовує `scripts/ci_job_time.py`: `gh_api`, `repository`, читання
блоку джоби з `ci.yml`, розбір ISO-часу. Це не дубль `ci_job_time.py`: той
міряє час однієї джоби `script-tests` на `main` для підлоги запасу, а цей —
повний Android PR, чергу, залежні інтервали, раннер-хвилини й вибірку спроб.
"""

from __future__ import annotations

import argparse
import csv
import datetime
import json
import math
import re
import sys
from collections import Counter
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Iterable

import ci_job_time

ROOT = Path(__file__).resolve().parents[1]

WORKFLOW = ci_job_time.WORKFLOW
SAMPLE = 30
MAX_PAGES = 5
PER_PAGE = 100
MIN_SAMPLE = 20

# Умовні/релізні джоби не входять у штатний набір повного Android PR.
EXCLUDED_KEYS = frozenset({"web", "signed-smoke-apk"})

# Робочі кроки, які мусять реально виконатися для зіставного повного прогону.
# Це якорі до поточного `ci.yml`; якщо крок перейменують, завантаження workflow
# назве розбіжність невідомістю, а не порахує тихо інший набір.
CORE_STEP_BY_KEY = {
    "lint": "Run Android Lint",
    "r8-minified-apk": "Build the R8 canary (minifiedDebug)",
    "recommendation-eval": "Recommendation eval gate (real ONNX model)",
    "coverage": "Generate merged reports and enforce thresholds",
    "accessibility-api35": "Run the seeded MainActivity accessibility journey",
    "script-tests": "Run the script unit tests",
}

REASON_PRIORITY = (
    "retry_attempt",
    "cancelled",
    "failed",
    "incomplete_run",
    "non_pr",
    "missing_android",
    "partial_matrix",
    "missing_standard_job",
    "duplicate_job",
    "reused_job_timestamps",
    "required_job_not_executed",
    "missing_timestamp",
    "invalid_timestamp",
)

METRICS = (
    "elapsed_s",
    "workflow_queue_s",
    "first_useful_start_s",
    "queue_s",
    "jvm_interval_s",
    "jvm_queue_s",
    "jvm_run_s",
    "kover_interval_s",
    "kover_queue_s",
    "kover_run_s",
    "api35_interval_s",
    "api35_queue_s",
    "api35_run_s",
    "runner_minutes_total",
    "runner_minutes_jvm",
    "runner_minutes_kover",
    "runner_minutes_api35",
)

RUNNER_MINUTE_KEYS = (
    "runner_minutes_total",
    "runner_minutes_jvm",
    "runner_minutes_kover",
    "runner_minutes_api35",
)

DEFINITIONS = {
    "elapsed_s": (
        "attempt created_at -> max completed_at of executed jobs in the attempt; "
        "queue included; wall clock, never sum of parallel jobs"
    ),
    "workflow_queue_s": (
        "attempt created_at -> earliest started_at of any executed job "
        "(waiting before any job starts)"
    ),
    "first_useful_start_s": (
        "attempt created_at -> earliest started_at among Android verification jobs "
        "(JVM legs, Lint, R8, Recommendation eval, Kover, API 35)"
    ),
    "queue_s": (
        "queue on the critical dependency path from attempt creation to technical "
        "completion; waits start after prerequisite completion; parallel waits not added"
    ),
    "jvm_interval_s": (
        "classify completed_at -> last JVM leg completed_at; jvm_queue_s is until "
        "all JVM legs started after classify, jvm_run_s is the remaining wall span"
    ),
    "kover_interval_s": (
        "max(classify, last JVM) completed_at -> Kover completed_at; "
        "kover_queue_s after prerequisites + kover_run_s"
    ),
    "api35_interval_s": (
        "max(release-lineage, classify) completed_at -> API 35 completed_at; "
        "api35_queue_s after prerequisites + api35_run_s"
    ),
    "runner_minutes_total": (
        "sum of completed_at - started_at for all executed jobs, in minutes; "
        "reported separately from elapsed"
    ),
    "runner_minutes_jvm": "sum of runtimes of the ten JVM legs, in minutes",
    "runner_minutes_kover": "Kover aggregate gate runtime, in minutes",
    "runner_minutes_api35": "Accessibility journey (API 35) runtime, in minutes",
}


class TimingError(Exception):
    """Помилка читання/розбору — невідомість (код 2), а не вигадане число."""


@dataclass
class WorkflowSpec:
    keys: tuple[str, ...]
    key_to_names: dict[str, tuple[str, ...]]
    names_to_key: dict[str, str]
    needs: dict[str, tuple[str, ...]]
    android_keys: tuple[str, ...]
    excluded_keys: tuple[str, ...]
    standard_names: tuple[str, ...]
    android_names: tuple[str, ...]
    jvm_key: str
    jvm_names: tuple[str, ...]
    coverage_key: str
    coverage_name: str
    api35_key: str
    api35_name: str
    classify_key: str
    classify_name: str
    release_key: str
    release_name: str
    script_tests_name: str
    core_steps: dict[str, tuple[str, ...]]


def load_workflow_spec(root: Path = ROOT) -> WorkflowSpec:
    """Прочитати штатні джоби, потреби й робочі кроки з `ci.yml`."""
    try:
        lines = ci_job_time.workflow_lines(root, WORKFLOW)
    except ci_job_time.JobTimeError as error:
        raise TimingError(str(error))
    text = "\n".join(lines)
    keys: list[str] = []
    in_jobs = False
    for line in lines:
        if line.rstrip() == "jobs:":
            in_jobs = True
            continue
        if in_jobs and line and not line[0].isspace():
            in_jobs = False
        if in_jobs:
            match = re.match(r"^  ([A-Za-z0-9_-]+):\s*$", line)
            if match:
                keys.append(match.group(1))
    if not keys:
        raise TimingError("у %s не знайдено блоку `jobs:`" % WORKFLOW)

    key_to_names: dict[str, tuple[str, ...]] = {}
    needs: dict[str, tuple[str, ...]] = {}
    blocks: dict[str, str] = {}
    android_keys: list[str] = []
    for key in keys:
        try:
            block = ci_job_time.job_block(text, key)
        except ci_job_time.JobTimeError as error:
            raise TimingError(str(error))
        block_text = "\n".join(block)
        blocks[key] = block_text
        if key == "jvm-partitions":
            names: list[str] = []
            in_include = False
            for line in block:
                if line.strip() == "include:":
                    in_include = True
                    continue
                if in_include:
                    # Поля `name:` матриці стоять на 12 пробілах; `name:` у
                    # кроках `with:` має інший відступ і сюди не належить.
                    match = re.match(r"^            name:\s*(\S.*?)\s*$", line)
                    if match:
                        names.append(match.group(1))
            if not names:
                raise TimingError("у матриці `jvm-partitions` не знайдено жодної назви")
            key_to_names[key] = tuple(names)
        else:
            try:
                key_to_names[key] = (ci_job_time.job_field(block, "name"),)
            except ci_job_time.JobTimeError as error:
                raise TimingError(str(error))
        found_needs: list[str] = []
        for line in block:
            match = re.match(r"^    needs:\s*(.+?)\s*$", line)
            if match:
                raw = match.group(1).strip()
                if raw.startswith("[") and raw.endswith("]"):
                    raw = raw[1:-1]
                found_needs = [part.strip() for part in raw.split(",") if part.strip()]
                break
        needs[key] = tuple(found_needs)
        if "needs.classify.outputs.android" in block_text:
            android_keys.append(key)

    names_to_key = {
        name: key for key, names in key_to_names.items() for name in names
    }
    excluded_keys = tuple(key for key in keys if key in EXCLUDED_KEYS)
    standard_names = tuple(
        name for key in keys if key not in EXCLUDED_KEYS for name in key_to_names[key]
    )
    android_names = tuple(
        name for key in android_keys for name in key_to_names[key]
    )
    for required in ("classify", "jvm-partitions", "coverage",
                     "accessibility-api35", "release-lineage"):
        if required not in key_to_names:
            raise TimingError("у %s немає очікуваної джоби %r" % (WORKFLOW, required))

    core_steps: dict[str, tuple[str, ...]] = {}
    for key, names in key_to_names.items():
        if key == "jvm-partitions":
            template = "Run ${{ matrix.name }}"
            if template not in blocks[key]:
                raise TimingError(
                    "у блоці `%s` немає очікуваного кроку %r" % (key, template)
                )
            for name in names:
                core_steps[name] = ("Run %s" % name,)
        elif key in CORE_STEP_BY_KEY:
            step = CORE_STEP_BY_KEY[key]
            if step not in blocks[key]:
                raise TimingError(
                    "у блоці `%s` немає очікуваного кроку %r" % (key, step)
                )
            for name in names:
                core_steps[name] = (step,)

    return WorkflowSpec(
        keys=tuple(keys),
        key_to_names=key_to_names,
        names_to_key=names_to_key,
        needs=needs,
        android_keys=tuple(android_keys),
        excluded_keys=excluded_keys,
        standard_names=standard_names,
        android_names=android_names,
        jvm_key="jvm-partitions",
        jvm_names=key_to_names["jvm-partitions"],
        coverage_key="coverage",
        coverage_name=key_to_names["coverage"][0],
        api35_key="accessibility-api35",
        api35_name=key_to_names["accessibility-api35"][0],
        classify_key="classify",
        classify_name=key_to_names["classify"][0],
        release_key="release-lineage",
        release_name=key_to_names["release-lineage"][0],
        script_tests_name=key_to_names["script-tests"][0],
        core_steps=core_steps,
    )


# --------------------------------------------------------------------------
# Читання GitHub Actions API (лише GET)
# --------------------------------------------------------------------------


def _fetch_runs_page(repo: str, page: int) -> list[dict]:
    workflow = Path(WORKFLOW).name
    payload = ci_job_time.gh_api(
        "repos/%s/actions/workflows/%s/runs?per_page=%d&event=pull_request&page=%d"
        % (repo, workflow, PER_PAGE, page)
    )
    runs = payload.get("workflow_runs")
    if not isinstance(runs, list):
        raise TimingError("відповідь API для прогонів не має `workflow_runs`")
    return runs


def _fetch_run(repo: str, run_id: str) -> dict:
    payload = ci_job_time.gh_api("repos/%s/actions/runs/%s" % (repo, run_id))
    if not isinstance(payload, dict):
        raise TimingError("відповідь API для прогону %s — не об'єкт" % run_id)
    return payload


def _fetch_attempt(repo: str, run_id: str, attempt: int) -> dict:
    payload = ci_job_time.gh_api(
        "repos/%s/actions/runs/%s/attempts/%d" % (repo, run_id, attempt)
    )
    if not isinstance(payload, dict):
        raise TimingError(
            "відповідь API для прогону %s, спроби %d — не об'єкт"
            % (run_id, attempt)
        )
    return payload


def _fetch_attempt_jobs(repo: str, run_id: str, attempt: int) -> list[dict]:
    jobs: list[dict] = []
    page = 1
    while True:
        payload = ci_job_time.gh_api(
            "repos/%s/actions/runs/%s/attempts/%d/jobs?per_page=%d&page=%d"
            % (repo, run_id, attempt, PER_PAGE, page)
        )
        chunk = payload.get("jobs")
        if not isinstance(chunk, list):
            raise TimingError(
                "відповідь API для джоб прогону %s, спроби %d не має `jobs`"
                % (run_id, attempt)
            )
        jobs.extend(chunk)
        total = payload.get("total_count")
        if (
            not chunk
            or len(chunk) < PER_PAGE
            or (isinstance(total, int) and len(jobs) >= total)
        ):
            break
        page += 1
    return jobs


# --------------------------------------------------------------------------
# Класифікація спроби й метрики
# --------------------------------------------------------------------------


def _job_steps(job: dict) -> list[dict]:
    steps = job.get("steps")
    return [step for step in steps if isinstance(step, dict)] if isinstance(steps, list) else []


def _job_has_executed_steps(job: dict) -> bool:
    return any(
        step.get("conclusion") not in (None, "skipped")
        for step in _job_steps(job)
    )


def _job_core_steps_ok(job: dict, core: tuple[str, ...]) -> bool:
    if not core:
        return _job_has_executed_steps(job)
    steps = _job_steps(job)
    by_name: dict[str, list[dict]] = {}
    for step in steps:
        by_name.setdefault(str(step.get("name") or ""), []).append(step)
    for name in core:
        candidates = by_name.get(name, [])
        if not any(step.get("conclusion") == "success" for step in candidates):
            return False
    return True


def _pr_number(payload: dict | None) -> int | None:
    if not isinstance(payload, dict):
        return None
    pull_requests = payload.get("pull_requests")
    if isinstance(pull_requests, list):
        for item in pull_requests:
            if isinstance(item, dict) and isinstance(item.get("number"), int):
                return item["number"]
    return None


def _parse_timestamp(value: object, where: str, missing: list[str]) -> datetime.datetime | None:
    if not isinstance(value, str) or not value:
        missing.append(where)
        return None
    try:
        return ci_job_time.timestamp(value, where)
    except ci_job_time.JobTimeError:
        missing.append(where)
        return None


def _iso(value: datetime.datetime | None) -> str | None:
    if value is None:
        return None
    return value.astimezone(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def _seconds_between(earlier: datetime.datetime, later: datetime.datetime) -> float:
    return (later - earlier).total_seconds()


def _critical_path_queue_seconds(
    spec: WorkflowSpec,
    timings: dict[str, tuple[datetime.datetime, datetime.datetime]],
    created_at: datetime.datetime,
) -> float:
    """Черга на критичному шляху: лише очікування до останньої виконаної джоби."""

    def finish_of_key(key: str) -> datetime.datetime:
        names = spec.key_to_names[key]
        values = [timings[name][1] for name in names if name in timings]
        if len(values) != len(names):
            raise TimingError("для черги бракує часу джоб ключа %r" % key)
        return max(values)

    def queue_delay(key: str) -> float:
        names = spec.key_to_names[key]
        needs = spec.needs[key]
        if key == spec.jvm_key or len(names) > 1:
            starts = [timings[name][0] for name in names if name in timings]
            if len(starts) != len(names):
                raise TimingError("для черги бракує часу джоб ключа %r" % key)
            prerequisite = max(finish_of_key(need) for need in needs) if needs else created_at
            delay = _seconds_between(prerequisite, max(starts))
        else:
            name = names[0]
            if name not in timings:
                raise TimingError("для черги бракує часу джоби %r" % name)
            start = timings[name][0]
            if needs:
                prerequisite = max(finish_of_key(need) for need in needs)
                delay = _seconds_between(prerequisite, start)
            else:
                delay = _seconds_between(created_at, start)
        if delay < 0:
            raise TimingError("від'ємна черга для ключа %r" % key)
        return delay

    def path_to_key(key: str) -> float:
        needs = spec.needs[key]
        if not needs:
            return queue_delay(key)
        chosen = max(needs, key=lambda need: finish_of_key(need))
        return path_to_key(chosen) + queue_delay(key)

    critical_name = max(timings, key=lambda name: (timings[name][1], name))
    critical_key = spec.names_to_key.get(critical_name)
    if critical_key is None:
        raise TimingError("невідома критична джоба %r" % critical_name)
    return path_to_key(critical_key)


def _derive_metrics(
    spec: WorkflowSpec,
    timings: dict[str, tuple[datetime.datetime, datetime.datetime]],
    created_at: datetime.datetime,
) -> dict[str, Any]:
    """Похідні метрики спроби; від'ємний інтервал — невідомість, не нуль."""

    def timing(name: str) -> tuple[datetime.datetime, datetime.datetime]:
        if name not in timings:
            raise TimingError("немає часових полів джоби %r" % name)
        return timings[name]

    classify_start, classify_finish = timing(spec.classify_name)
    release_start, release_finish = timing(spec.release_name)
    jvm_pairs = [timing(name) for name in spec.jvm_names]
    jvm_min_start = min(start for start, _ in jvm_pairs)
    jvm_max_start = max(start for start, _ in jvm_pairs)
    jvm_max_finish = max(finish for _, finish in jvm_pairs)
    kover_start, kover_finish = timing(spec.coverage_name)
    api35_start, api35_finish = timing(spec.api35_name)

    first_useful_start = min(
        timing(name)[0] for name in spec.android_names
    )
    workflow_queue = min(start for start, _ in timings.values())

    jvm_queue = _seconds_between(classify_finish, jvm_max_start)
    jvm_run = _seconds_between(jvm_max_start, jvm_max_finish)
    jvm_interval = _seconds_between(classify_finish, jvm_max_finish)

    kover_prerequisite = max(classify_finish, jvm_max_finish)
    kover_queue = _seconds_between(kover_prerequisite, kover_start)
    kover_run = _seconds_between(kover_start, kover_finish)
    kover_interval = _seconds_between(kover_prerequisite, kover_finish)

    api35_prerequisite = max(release_finish, classify_finish)
    api35_queue = _seconds_between(api35_prerequisite, api35_start)
    api35_run = _seconds_between(api35_start, api35_finish)
    api35_interval = _seconds_between(api35_prerequisite, api35_finish)

    queue = _critical_path_queue_seconds(spec, timings, created_at)
    elapsed = _seconds_between(created_at, max(finish for _, finish in timings.values()))
    first_useful_delay = _seconds_between(created_at, first_useful_start)
    workflow_queue_delay = _seconds_between(created_at, workflow_queue)

    raw = {
        "elapsed_s": elapsed,
        "workflow_queue_s": workflow_queue_delay,
        "first_useful_start_s": first_useful_delay,
        "queue_s": queue,
        "jvm_interval_s": jvm_interval,
        "jvm_queue_s": jvm_queue,
        "jvm_run_s": jvm_run,
        "kover_interval_s": kover_interval,
        "kover_queue_s": kover_queue,
        "kover_run_s": kover_run,
        "api35_interval_s": api35_interval,
        "api35_queue_s": api35_queue,
        "api35_run_s": api35_run,
    }
    for name, value in raw.items():
        if value < 0:
            raise TimingError("від'ємний інтервал %s" % name)

    total_seconds = sum(
        _seconds_between(start, finish) for start, finish in timings.values()
    )
    jvm_seconds = sum(_seconds_between(start, finish) for start, finish in jvm_pairs)
    kover_seconds = _seconds_between(kover_start, kover_finish)
    api35_seconds = _seconds_between(api35_start, api35_finish)
    runner = {
        "runner_minutes_total": total_seconds / 60.0,
        "runner_minutes_jvm": jvm_seconds / 60.0,
        "runner_minutes_kover": kover_seconds / 60.0,
        "runner_minutes_api35": api35_seconds / 60.0,
    }
    for name, value in runner.items():
        if value < 0:
            raise TimingError("від'ємний інтервал %s" % name)

    result: dict[str, Any] = {
        name: int(round(value)) for name, value in raw.items()
    }
    result.update({name: round(value, 2) for name, value in runner.items()})
    return result


def analyze_attempt(
    spec: WorkflowSpec,
    attempt: dict,
    jobs: list[dict],
    run_hint: dict | None = None,
) -> dict:
    """Один рядок на спробу: статус, причини виключення й метрики, якщо вони є."""
    reasons: list[str] = []

    def add_reason(reason: str) -> None:
        if reason not in reasons:
            reasons.append(reason)

    jobs = [job for job in jobs if isinstance(job, dict)]
    name_counts = Counter(str(job.get("name") or "") for job in jobs)
    duplicate_names = sorted(name for name, count in name_counts.items() if count > 1)
    job_map = {
        str(job.get("name") or ""): job
        for job in jobs
        if name_counts.get(str(job.get("name") or "")) == 1
    }
    present_names = set(name_counts)

    run_id = str(attempt.get("id") or (run_hint or {}).get("id") or "?")
    run_attempt = attempt.get("run_attempt")
    if not isinstance(run_attempt, int):
        run_attempt = (run_hint or {}).get("run_attempt")
    if not isinstance(run_attempt, int):
        run_attempt = 1
    status = str(attempt.get("status") or "")
    conclusion = str(attempt.get("conclusion") or "")
    event = str(attempt.get("event") or "")
    branch = str(
        attempt.get("head_branch")
        or (run_hint or {}).get("head_branch")
        or ""
    )
    head_sha = str(
        attempt.get("head_sha")
        or (run_hint or {}).get("head_sha")
        or ""
    )
    pr = _pr_number(attempt)
    if pr is None:
        pr = _pr_number(run_hint)

    missing_ts: list[str] = []
    created_raw = attempt.get("created_at")
    started_raw = attempt.get("run_started_at")
    created_at = _parse_timestamp(created_raw, "created_at", missing_ts)
    started_at = _parse_timestamp(started_raw, "run_started_at", missing_ts)
    if created_at is None:
        add_reason("missing_timestamp")
    if started_at is None:
        add_reason("missing_timestamp")

    if run_attempt > 1:
        add_reason("retry_attempt")
    if event != "pull_request":
        add_reason("non_pr")
    if status != "completed":
        add_reason("incomplete_run")
    if conclusion == "cancelled":
        add_reason("cancelled")
    elif conclusion and conclusion != "success":
        add_reason("failed")

    standard_missing = [
        name for name in spec.standard_names if name not in present_names
    ]
    jvm_missing = [
        name for name in spec.jvm_names if name not in present_names
    ]
    android_missing = [
        name for name in spec.android_names if name not in present_names
    ]
    if duplicate_names:
        add_reason("duplicate_job")

    executed_jobs = [
        job for job in jobs
        if job.get("conclusion") != "skipped" and _job_has_executed_steps(job)
    ]
    android_executed = [
        job for job in executed_jobs
        if str(job.get("name") or "") in set(spec.android_names)
    ]
    if not android_executed:
        add_reason("missing_android")
    if jvm_missing:
        add_reason("partial_matrix")
    elif android_missing or standard_missing:
        add_reason("missing_standard_job")

    failed_jobs = sorted({
        str(job.get("name") or "")
        for job in jobs
        if job.get("conclusion") in ("failure", "timed_out", "startup_failure")
    })
    if failed_jobs:
        add_reason("failed")

    not_executed: list[str] = []
    for name in spec.standard_names:
        job = job_map.get(name)
        if job is None:
            continue
        core = spec.core_steps.get(name, ())
        if job.get("conclusion") == "skipped" or not _job_has_executed_steps(job):
            not_executed.append(name)
        elif core and not _job_core_steps_ok(job, core):
            not_executed.append(name)
    if not_executed:
        if any(name in spec.jvm_names for name in not_executed):
            add_reason("partial_matrix")
        add_reason("required_job_not_executed")

    timings: dict[str, tuple[datetime.datetime, datetime.datetime]] = {}
    invalid_order: list[str] = []
    for job in executed_jobs:
        name = str(job.get("name") or "")
        started = _parse_timestamp(
            job.get("started_at"), "%s: started_at" % name, missing_ts
        )
        completed = _parse_timestamp(
            job.get("completed_at"), "%s: completed_at" % name, missing_ts
        )
        if started is None or completed is None:
            continue
        if completed < started:
            invalid_order.append(name)
            continue
        if name in timings or name_counts[name] > 1:
            continue
        timings[name] = (started, completed)
    if missing_ts:
        add_reason("missing_timestamp")
    if invalid_order:
        add_reason("invalid_timestamp")

    reused_names: list[str] = []
    if created_at is not None:
        reused_names = sorted(
            name for name, (start, finish) in timings.items()
            if start < created_at or finish < created_at
        )
    if reused_names:
        add_reason("reused_job_timestamps")

    technical_completed_at: datetime.datetime | None = None
    if (
        created_at is not None
        and timings
        and not missing_ts
        and not invalid_order
        and not duplicate_names
    ):
        candidate = max(finish for _, finish in timings.values())
        if candidate < created_at:
            add_reason("invalid_timestamp")
        else:
            technical_completed_at = candidate

    elapsed_s: int | None = None
    if created_at is not None and technical_completed_at is not None:
        elapsed_s = int(round(_seconds_between(created_at, technical_completed_at)))

    metrics_complete = (
        created_at is not None
        and technical_completed_at is not None
        and not duplicate_names
        and not standard_missing
        and not android_missing
        and not not_executed
        and not reused_names
        and not missing_ts
        and not invalid_order
    )
    derived: dict[str, Any] | None = None
    if metrics_complete:
        try:
            derived = _derive_metrics(spec, timings, created_at)
        except TimingError:
            add_reason("invalid_timestamp")
            derived = None
    elif elapsed_s is not None:
        pass

    ordered_reasons = [
        reason for reason in REASON_PRIORITY if reason in set(reasons)
    ] + sorted(set(reasons) - set(REASON_PRIORITY))
    included = (
        not ordered_reasons
        and run_attempt == 1
        and status == "completed"
        and conclusion == "success"
    )
    if not included and not ordered_reasons:
        ordered_reasons = ["other"]
        reasons.append("other")

    extra_executed_jobs = sorted(
        name for name in timings if name not in set(spec.standard_names)
    )
    jobs_executed = len(executed_jobs)
    jvm_jobs_executed = sum(
        1 for job in executed_jobs if str(job.get("name") or "") in set(spec.jvm_names)
    )

    row: dict[str, Any] = {
        "run_id": run_id,
        "run_attempt": run_attempt,
        "pr": pr,
        "branch": branch,
        "head_sha": head_sha,
        "created_at": _iso(created_at),
        "started_at": _iso(started_at),
        "technical_completed_at": _iso(technical_completed_at),
        "status": status,
        "conclusion": conclusion,
        "included": included,
        "exclusion_primary": ordered_reasons[0] if not included else "",
        "exclusion_reasons": ordered_reasons,
        "elapsed_s": elapsed_s,
        "workflow_queue_s": None,
        "first_useful_start_s": None,
        "queue_s": None,
        "jvm_interval_s": None,
        "jvm_queue_s": None,
        "jvm_run_s": None,
        "kover_interval_s": None,
        "kover_queue_s": None,
        "kover_run_s": None,
        "api35_interval_s": None,
        "api35_queue_s": None,
        "api35_run_s": None,
        "runner_minutes_total": None,
        "runner_minutes_jvm": None,
        "runner_minutes_kover": None,
        "runner_minutes_api35": None,
        "metrics_available": derived is not None,
        "jobs_executed": jobs_executed,
        "jvm_jobs_executed": jvm_jobs_executed,
        "extra_executed_jobs": extra_executed_jobs,
        "missing_jobs": standard_missing,
        "not_executed_jobs": not_executed,
        "reused_jobs": reused_names,
        "missing_timestamps": missing_ts,
        "failed_jobs": failed_jobs,
    }
    if derived is not None:
        row.update(derived)
    return row


# --------------------------------------------------------------------------
# Вибірка й звіт
# --------------------------------------------------------------------------


def _android_requested(spec: WorkflowSpec, jobs: list[dict]) -> bool:
    android_names = set(spec.android_names)
    for job in jobs:
        if not isinstance(job, dict):
            continue
        if str(job.get("name") or "") not in android_names:
            continue
        if job.get("conclusion") != "skipped" or _job_has_executed_steps(job):
            return True
    return False


def _latest_attempt_for_selection(repo: str, run: dict) -> int:
    attempt = run.get("run_attempt")
    if isinstance(attempt, int) and attempt > 0:
        return attempt
    run_id = str(run.get("id"))
    full = _fetch_run(repo, run_id)
    attempt = full.get("run_attempt")
    if not isinstance(attempt, int) or attempt < 1:
        raise TimingError("прогін %s не має номера спроби" % run_id)
    return attempt


def select_recent_prs(
    repo: str,
    spec: WorkflowSpec,
    sample: int,
    max_pages: int,
) -> tuple[list[dict], dict]:
    selected: list[dict] = []
    selected_branches: list[str] = []
    seen_branches: set[str] = set()
    excluded_candidates: list[dict] = []
    screened = Counter()
    scanned = 0
    pages_fetched = 0
    for page in range(1, max_pages + 1):
        runs = _fetch_runs_page(repo, page)
        pages_fetched += 1
        for run in sorted(
            runs,
            key=lambda item: (str(item.get("created_at") or ""), int(item.get("id") or 0)),
            reverse=True,
        ):
            if run.get("event") != "pull_request":
                raise TimingError(
                    "API віддав прогін %s з подією %r попри фільтр pull_request"
                    % (run.get("id"), run.get("event"))
                )
            scanned += 1
            run_id = str(run.get("id"))
            branch = str(run.get("head_branch") or "run:%s" % run_id)
            if run.get("status") != "completed":
                screened["in_progress"] += 1
                continue
            attempt = _latest_attempt_for_selection(repo, run)
            jobs = _fetch_attempt_jobs(repo, run_id, attempt)
            if not _android_requested(spec, jobs):
                screened["not_android"] += 1
                continue
            names = {str(job.get("name") or "") for job in jobs if isinstance(job, dict)}
            missing = [name for name in spec.standard_names if name not in names]
            if missing:
                screened["partial_android"] += 1
                excluded_candidates.append({
                    "run_id": run_id,
                    "run_attempt": attempt,
                    "branch": branch,
                    "conclusion": run.get("conclusion"),
                    "reason": "partial_android_or_missing_standard_job",
                    "missing_jobs": missing,
                })
                continue
            if branch in seen_branches:
                screened["superseded_same_branch"] += 1
                excluded_candidates.append({
                    "run_id": run_id,
                    "run_attempt": attempt,
                    "branch": branch,
                    "conclusion": run.get("conclusion"),
                    "reason": "superseded_by_newer_run_same_branch",
                    "missing_jobs": [],
                })
                continue
            seen_branches.add(branch)
            selected_branches.append(branch)
            selected.append(run)
            if len(selected) >= sample:
                break
        if len(selected) >= sample or len(runs) < PER_PAGE:
            break
    selection = {
        "mode": "recent_full_android_prs",
        "criteria": (
            "latest completed pull_request ci.yml run per distinct head_branch with the "
            "full standard Android job set present; all attempts of each selected run"
        ),
        "requested_sample": sample,
        "selected_runs": len(selected),
        "selected_run_ids": [str(run.get("id")) for run in selected],
        "selected_pr_branches": selected_branches,
        "unique_pr_branches": len(selected_branches),
        "scanned_runs": scanned,
        "pages_fetched": pages_fetched,
        "screened": dict(sorted(screened.items())),
        "excluded_candidates": excluded_candidates,
    }
    return selected, selection


def _rows_for_run(
    repo: str,
    spec: WorkflowSpec,
    run_id: str,
    run_hint: dict | None = None,
) -> list[dict]:
    run = run_hint if isinstance(run_hint, dict) else _fetch_run(repo, run_id)
    latest = run.get("run_attempt")
    if not isinstance(latest, int) or latest < 1:
        latest = _fetch_run(repo, run_id).get("run_attempt")
    if not isinstance(latest, int) or latest < 1:
        raise TimingError("прогін %s не має номера спроби" % run_id)
    rows = []
    for attempt_number in range(1, latest + 1):
        attempt = _fetch_attempt(repo, run_id, attempt_number)
        jobs = _fetch_attempt_jobs(repo, run_id, attempt_number)
        row = analyze_attempt(spec, attempt, jobs, run_hint=run)
        rows.append(row)
    return rows


def _percentile(values: Iterable[float], q: float) -> float | None:
    ordered = sorted(float(value) for value in values)
    if not ordered:
        return None
    if len(ordered) == 1:
        return ordered[0]
    rank = (len(ordered) - 1) * q / 100.0
    lower = math.floor(rank)
    upper = math.ceil(rank)
    if lower == upper:
        return ordered[lower]
    return ordered[lower] + (ordered[upper] - ordered[lower]) * (rank - lower)


def _rounded_metric(metric: str, value: float | None) -> float | None:
    if value is None:
        return None
    digits = 2 if metric.startswith("runner_minutes") else 1
    return round(value, digits)


def summarize(rows: list[dict], selection: dict) -> dict:
    included = [row for row in rows if row.get("included")]
    n = len(included)
    metrics: dict[str, dict[str, Any]] = {}
    for metric in METRICS:
        values = [row[metric] for row in included if row.get(metric) is not None]
        metrics[metric] = {
            "p50": _rounded_metric(metric, _percentile(values, 50)),
            "p90": _rounded_metric(metric, _percentile(values, 90)),
            "n": len(values),
        }
    runner_totals = {
        key.removeprefix("runner_minutes_"): round(
            sum(float(row[key]) for row in included if row.get(key) is not None), 2
        )
        for key in RUNNER_MINUTE_KEYS
    }
    primary_counts = Counter(
        row.get("exclusion_primary") or "other"
        for row in rows
        if not row.get("included")
    )
    reason_counts = Counter(
        reason
        for row in rows
        if not row.get("included")
        for reason in row.get("exclusion_reasons", [])
    )
    warnings: list[str] = []
    if n < MIN_SAMPLE:
        warnings.append(
            "мала вибірка: зіставних успішних перших спроб — %d (<%d); "
            "p50/p90 пораховані лише за наявними рядками, мала вибірка не прихована"
            % (n, MIN_SAMPLE)
        )
    if n == 0:
        warnings.append("немає зіставних успішних перших спроб — p50/p90 порожні")
    requested = selection.get("requested_sample")
    selected = selection.get("selected_runs")
    if (
        selection.get("mode") == "recent_full_android_prs"
        and isinstance(requested, int)
        and isinstance(selected, int)
        and selected < requested
    ):
        warnings.append(
            "знайдено %d повних Android PR із запитаних %d — вибірка неповна"
            % (selected, requested)
        )
    return {
        "attempt_rows": len(rows),
        "comparable_rows": n,
        "excluded_rows": len(rows) - n,
        "small_sample": n < MIN_SAMPLE,
        "warnings": warnings,
        "exclusions": {
            "by_primary": dict(sorted(primary_counts.items())),
            "by_reason": dict(sorted(reason_counts.items())),
        },
        "metrics": metrics,
        "runner_minutes_totals": runner_totals,
    }


def _csv_rows(rows: list[dict]) -> tuple[list[str], list[dict]]:
    if rows:
        fieldnames = list(rows[0].keys())
    else:
        fieldnames = [
            "run_id", "run_attempt", "pr", "branch", "head_sha", "created_at",
            "started_at", "technical_completed_at", "status", "conclusion",
            "included", "exclusion_primary", "exclusion_reasons", "elapsed_s",
            "workflow_queue_s", "first_useful_start_s", "queue_s",
            "jvm_interval_s", "jvm_queue_s", "jvm_run_s", "kover_interval_s",
            "kover_queue_s", "kover_run_s", "api35_interval_s", "api35_queue_s",
            "api35_run_s", "runner_minutes_total", "runner_minutes_jvm",
            "runner_minutes_kover", "runner_minutes_api35", "metrics_available",
            "jobs_executed", "jvm_jobs_executed", "extra_executed_jobs",
            "missing_jobs", "not_executed_jobs", "reused_jobs",
            "missing_timestamps", "failed_jobs",
        ]
    prepared: list[dict] = []
    for row in rows:
        item = {}
        for key in fieldnames:
            value = row.get(key)
            if isinstance(value, bool):
                item[key] = "true" if value else "false"
            elif isinstance(value, list):
                item[key] = ";".join(str(part) for part in value)
            elif value is None:
                item[key] = ""
            else:
                item[key] = value
        prepared.append(item)
    return fieldnames, prepared


def _read_sample_file(path: Path) -> list[str]:
    try:
        text = path.read_text(encoding="utf-8")
    except OSError as error:
        raise TimingError("не прочитано файл вибірки %s: %s" % (path, error))
    if path.suffix.lower() == ".json":
        try:
            data = json.loads(text)
        except ValueError as error:
            raise TimingError("файл вибірки %s не JSON: %s" % (path, error))
        if isinstance(data, dict):
            ids = data.get("selected_run_ids")
            if ids is None and isinstance(data.get("selection"), dict):
                ids = data["selection"].get("selected_run_ids")
            if ids is None and isinstance(data.get("attempts"), list):
                ids = []
                for row in data["attempts"]:
                    if isinstance(row, dict):
                        run_id = row.get("run_id")
                        if run_id is not None and str(run_id) not in ids:
                            ids.append(str(run_id))
        elif isinstance(data, list):
            ids = data
        else:
            ids = []
    else:
        ids = [part for part in re.split(r"[\s,]+", text.strip()) if part]
    if not isinstance(ids, list) or not ids:
        raise TimingError("файл вибірки %s не містить ідентифікаторів прогонів" % path)
    return [str(value).strip() for value in ids if str(value).strip()]


def build_report(
    root: Path,
    repo: str | None,
    sample: int,
    max_pages: int,
    run_ids: list[str],
    sample_file: Path | None,
) -> dict:
    spec = load_workflow_spec(root)
    repository_name = repo or ci_job_time.repository(root)
    explicit_ids = list(run_ids)
    if sample_file is not None:
        explicit_ids.extend(_read_sample_file(sample_file))
    if explicit_ids:
        unique_ids: list[str] = []
        for run_id in explicit_ids:
            if run_id not in unique_ids:
                unique_ids.append(run_id)
        rows: list[dict] = []
        for run_id in unique_ids:
            rows.extend(_rows_for_run(repository_name, spec, run_id))
        branches = sorted({row["branch"] for row in rows if row.get("branch")})
        selection = {
            "mode": "explicit_run_ids",
            "criteria": "explicit run_id list; all attempts of each run included",
            "requested_sample": len(unique_ids),
            "selected_runs": len(unique_ids),
            "selected_run_ids": unique_ids,
            "selected_pr_branches": branches,
            "unique_pr_branches": len(branches),
            "scanned_runs": len(unique_ids),
            "pages_fetched": 0,
            "screened": {},
            "excluded_candidates": [],
        }
    else:
        selected, selection = select_recent_prs(
            repository_name, spec, sample, max_pages
        )
        rows = []
        for run in selected:
            rows.extend(
                _rows_for_run(repository_name, spec, str(run.get("id")), run_hint=run)
            )
    return {
        "schema": "ci-android-timing/v1",
        "source": {
            "repo": repository_name,
            "workflow": WORKFLOW,
            "event": "pull_request",
            "read_only": True,
        },
        "definitions": DEFINITIONS,
        "selection": selection,
        "summary": summarize(rows, selection),
        "attempts": rows,
    }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Read-only звіт часу повного Android CI PR за даними GitHub Actions: "
                    "рядок на спробу, p50/p90, черга, JVM/Kover/API35 і runner-хвилини.",
    )
    parser.add_argument("--root", type=Path, default=ROOT, help="корінь дерева")
    parser.add_argument("--repo", default=None,
                        help="owner/name; типово — origin цього дерева")
    parser.add_argument("--sample", type=int, default=SAMPLE,
                        help="скільки останніх повних Android PR у вибірці (типово %d)" % SAMPLE)
    parser.add_argument("--max-pages", type=int, default=MAX_PAGES,
                        help="скільки сторінок прогонів щонайбільше переглянути (типово %d)"
                             % MAX_PAGES)
    parser.add_argument("--run-id", action="append", default=[],
                        help="явний run_id (можна повторювати); вимикає автоматичну вибірку")
    parser.add_argument("--sample-file", type=Path, default=None,
                        help="заморожена вибірка: JSON зі selected_run_ids або список run_id")
    parser.add_argument("--format", choices=("json", "csv"), default="json",
                        help="json (типово, з p50/p90 і причинами) або csv (рядок на спробу)")
    arguments = parser.parse_args(argv)
    root = arguments.root.resolve()

    if arguments.sample < 1:
        print("НЕВІДОМО: --sample %d — вибірка мусить бути додатною" % arguments.sample,
              file=sys.stderr)
        return 2
    if arguments.max_pages < 1:
        print("НЕВІДОМО: --max-pages %d — мусить бути додатним" % arguments.max_pages,
              file=sys.stderr)
        return 2

    try:
        report = build_report(
            root=root,
            repo=arguments.repo,
            sample=arguments.sample,
            max_pages=arguments.max_pages,
            run_ids=arguments.run_id,
            sample_file=arguments.sample_file,
        )
    except (TimingError, ci_job_time.JobTimeError, OSError, ValueError) as error:
        print("НЕВІДОМО: %s" % error, file=sys.stderr)
        return 2

    if arguments.format == "csv":
        fieldnames, rows = _csv_rows(report["attempts"])
        writer = csv.DictWriter(sys.stdout, fieldnames=fieldnames, lineterminator="\n")
        writer.writeheader()
        writer.writerows(rows)
    else:
        print(json.dumps(report, ensure_ascii=False, indent=2))
    for warning in report["summary"]["warnings"]:
        print("УВАГА: %s" % warning, file=sys.stderr)
    return 0


if __name__ == "__main__":
    sys.exit(main())
