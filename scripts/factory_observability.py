#!/usr/bin/env python3
"""Read the Factory journal without importing or starting the Dispatcher."""

import argparse
from collections import Counter, defaultdict
from contextlib import closing
from datetime import datetime, timedelta
from html import escape
from http.server import BaseHTTPRequestHandler, HTTPServer
import json
import os
from pathlib import Path
import re
import sqlite3
import stat
from statistics import median
import tempfile
import time
from zoneinfo import ZoneInfo

REPO = "Samuel-Ku/slukhayka"
VERSION = 1
GITHUB_MAX_AGE_SECONDS = 900
IDENTIFIER = re.compile(r"[A-Za-z0-9][A-Za-z0-9_.:/@-]{0,119}")
UNSAFE_ID = re.compile(r"sk-|gh[oprsu]_|github_pat_|xox[baprs]-|^eyJ|@", re.IGNORECASE)
SHA = re.compile(r"[0-9a-f]{40}")
SLACK_KEY = re.compile(r"(?:(?:slack:)?([CG][A-Z0-9]+)[:/])?([0-9]{10})[.]([0-9]{6})")
WARSAW = ZoneInfo("Europe/Warsaw")
SLACK_URL = re.compile(r"https://app[.]slack[.]com/archives/[CG][A-Z0-9]+/p[0-9]{16}")
TABLES = {
    "tasks": "id state pr_number head_sha merge_sha source_item_id owner created_at updated_at done_at",
    "actions": "id task_id stage role state next_at created_at updated_at",
    "runs": "id task_id action_id stage role model session_id started_at finished_at status wall_seconds",
    "reviews": "id task_id pr_number head_sha axis verdict reviewer_run created_at",
    "events": "id ts actor kind task_id payload_json",
    "source_items": "id kind external_key source_json state task_id received_at updated_at",
    "decisions": "id task_id state asked_at answered_at",
}
TABLE_IDENTITIES = {
    "tasks": ("id",),
    "actions": ("id", "task_id"),
    "runs": ("id", "task_id"),
    "reviews": ("id", "task_id"),
    "events": ("id", "ts", "kind"),
    "source_items": ("id", "kind"),
    "decisions": ("id", "state"),
}


def identifier(value):
    if isinstance(value, str) and IDENTIFIER.fullmatch(value) and not UNSAFE_ID.search(value):
        return value
    return None


def route_identifier(value):
    if value in ("opencode-go/beam-contributor@secondary",
                 "opencode-go/iceman-contributor-free@secondary"):
        return value
    return identifier(value)


def number(value):
    if type(value) is int and value > 0:
        return value
    return None


def sha(value):
    return value if isinstance(value, str) and SHA.fullmatch(value) else None


def document(text):
    try:
        value = json.loads(text or "{}")
    except (TypeError, ValueError):
        return {}
    return value if isinstance(value, dict) else {}


def read_journal(path):
    tables, coverage = {}, {}
    with closing(sqlite3.connect(path.resolve().as_uri() + "?mode=ro", uri=True, timeout=5)) as db:
        db.row_factory = sqlite3.Row
        db.execute("PRAGMA query_only=ON")
        db.execute("BEGIN")
        for table, field_list in TABLES.items():
            present = {row["name"] for row in db.execute(f'PRAGMA table_info("{table}")')}
            fields = field_list.split()
            missing = sorted(set(fields) - present)
            supported = all(field in present for field in TABLE_IDENTITIES[table])
            if table == "tasks" and not supported:
                raise ValueError("the journal lacks task identity")
            coverage[table] = {"available": supported, "missing_columns": missing}
            select = ", ".join(f'"{field}"' if field in present else f'NULL AS "{field}"' for field in fields)
            tables[table] = [dict(row) for row in db.execute(f'SELECT {select} FROM "{table}"')] if supported else []
    return tables, coverage


def github_checks(rollup):
    if not isinstance(rollup, list):
        return None
    outcomes = [item for item in rollup if isinstance(item, dict)]
    if not outcomes:
        return None
    counts = dict(passed=0, failed=0, pending=0, skipped=0)
    for check in outcomes:
        state = str(check.get("conclusion") or check.get("state") or "").upper()
        if state == "SUCCESS":
            counts["passed"] += 1
        elif state in {"FAILURE", "ERROR", "CANCELLED", "TIMED_OUT", "ACTION_REQUIRED", "STARTUP_FAILURE", "STALE"}:
            counts["failed"] += 1
        elif state in {"NEUTRAL", "SKIPPED"}:
            counts["skipped"] += 1
        else:
            counts["pending"] += 1
    return counts


def github_snapshot(path):
    if path is None:
        return {}, {"status": "not-configured", "captured_at": None}
    try:
        data = document(path.read_text(encoding="utf-8"))
        captured = datetime.fromisoformat(data["capturedAt"])
        pulls = data.get("pullRequests")
        if data.get("repo") != REPO or not isinstance(pulls, list) or captured.tzinfo is None:
            raise ValueError("unknown GitHub snapshot")
        return {
            item["number"]: {
                "head": sha(item.get("headRefOid")),
                "mergeability": identifier(item.get("mergeStateStatus")),
                "checks": github_checks(item.get("statusCheckRollup")),
            }
            for item in pulls if isinstance(item, dict) and number(item.get("number"))
        }, {"status": "available", "captured_at": int(captured.timestamp())}
    except (OSError, KeyError, TypeError, ValueError, OverflowError):
        return {}, {"status": "unavailable", "captured_at": None}


def slack_permalink(row):
    if row["kind"] != "slack":
        return None
    data = document(row["source_json"])
    for name in ("permalink", "slack_permalink", "url"):
        url = data.get(name)
        if isinstance(url, str) and SLACK_URL.fullmatch(url):
            return url
    match = SLACK_KEY.fullmatch(str(row["external_key"] or ""))
    if match:
        channel, seconds, micros = match.groups()
        channel = channel or data.get("channel") or data.get("channel_id")
        if isinstance(channel, str) and re.fullmatch(r"[CG][A-Z0-9]+", channel):
            return f"https://app.slack.com/archives/{channel}/p{seconds}{micros}"
    return None


def task_projection(row, actions, runs, reviews, pulls, sources, github_fresh):
    task_id = identifier(row["id"])
    active = [action for action in actions if action["state"] == "running"]
    queued = sorted((action for action in actions if action["state"] == "queued"),
                    key=lambda action: (number(action["next_at"]) or 0, number(action["created_at"]) or 0))
    action_by_id = {action["id"]: action for action in actions}
    pr = number(row["pr_number"])
    pull = pulls.get(pr, {})
    current_head = pull.get("head")
    attempts = []
    first_run = set()
    for run in sorted(runs, key=lambda run: (number(run["started_at"]) or 0, str(run["id"]))):
        action = action_by_id.get(run["action_id"], {})
        started = number(run["started_at"])
        finished = number(run["finished_at"])
        enqueued = number(action.get("created_at"))
        current_attempt = run["action_id"] in first_run
        first_run.add(run["action_id"])
        attempts.append({
            "id": identifier(run["id"]), "action": identifier(run["action_id"]),
            "role": identifier(run["role"]), "stage": identifier(run["stage"]),
            "session": identifier(run["session_id"]), "model": identifier(run["model"]),
            "status": identifier(run["status"]), "started_at": started, "finished_at": finished,
            "queue_seconds": started-enqueued if started and enqueued and started >= enqueued and not current_attempt else None,
            "run_seconds": finished-started if finished and started and finished >= started else None,
        })
    verdicts = []
    for review in sorted(reviews, key=lambda review: (number(review["created_at"]) or 0, str(review["id"]))):
        head = sha(review["head_sha"])
        comparable = pr and pr == number(review["pr_number"]) and head and current_head
        relative_head = "unknown"
        if comparable:
            relative_head = "historical"
            if head == current_head:
                relative_head = "current" if github_fresh else "last-observed"
        verdicts.append({
            "axis": identifier(review["axis"]), "verdict": identifier(review["verdict"]),
            "head": head, "head_status": relative_head, "at": number(review["created_at"]),
            "attempt": identifier(review["reviewer_run"]),
        })
    source = sources.get(row["source_item_id"]) or sources.get(task_id)
    return {
        "id": task_id, "state": identifier(row["state"]), "owner": identifier(row["owner"]),
        "current_roles": sorted({role for action in active if (role := identifier(action["role"]))}),
        "next_role": identifier(queued[0]["role"]) if queued else None,
        "next_at": number(queued[0]["next_at"]) if queued else None,
        "created_at": number(row["created_at"]), "last_activity_at": number(row["updated_at"]),
        "done_at": number(row["done_at"]), "attempts": attempts, "reviews": verdicts,
        "release": [r for r in attempts if r["stage"] == "release"],
        "source": {"kind": identifier(source["kind"]), "state": identifier(source["state"]),
                   "slack_url": slack_permalink(source)} if source else None,
        "pull": {
            "number": pr, "url": f"https://github.com/{REPO}/pull/{pr}" if pr else None,
            "head": current_head, "last_local_head": sha(row["head_sha"]),
            "recorded_merge_sha": sha(row["merge_sha"]), "checks": pull.get("checks"),
            "mergeability": pull.get("mergeability"),
        },
    }


def group_by_task(rows):
    grouped = defaultdict(list)
    for row in rows:
        grouped[row["task_id"]].append(row)
    return grouped


ROUTE_EVENTS = {
    "route-incident-opened", "route-incident-updated", "route-incident-recovered",
    "route-probe-started", "route-probe-finished", "route-switch",
}
LEGACY_EVENTS = {"rate-limited", "infra-failure", "provider-route-repair", "stage-blocked"}
ROUND_VERDICTS = ("kept", "reverted", "watch")
RECOVERY_HOLDS = {
    "action-recovery-held": "uncertain-session",
    "route-exhausted": "no-eligible-route",
}
RECOVERY_HINTS = {
    "uncertain-session": ("Невідомий стан сесії", "Звірити стан попередньої сесії."),
    "no-eligible-route": ("Немає доступного маршруту", "Перевірити дозволені маршрути при наступній спробі."),
}
TASK_EVENTS = {
    "task-created", "specified", "lane-queued", "lane-launched", "run-finished",
    "pr-open", "qa-passed", "review-spec-recorded", "review-standards-recorded",
    "merge-deferred-ci", "merged", "release-recorded", "report-posted", "decision-asked",
    "action-heartbeat", "run-heartbeat", "lane-heartbeat",
}


def http_counts(payload):
    requests, rate_limited = payload.get("http_requests"), payload.get("http_429")
    if type(requests) is not int or requests < 0:
        requests = None
    if type(rate_limited) is not int or rate_limited < 0:
        return requests, None
    if requests is not None and rate_limited > requests:
        return requests, None
    return requests, rate_limited


def project_events(rows):
    for row in sorted(rows, key=lambda row: (number(row["ts"]) or 0, str(row["id"]))):
        timestamp = number(row["ts"])
        identity = identifier(row["id"])
        kind = row["kind"]
        if not (timestamp and identity and kind in ROUTE_EVENTS | LEGACY_EVENTS | TASK_EVENTS | RECOVERY_HOLDS.keys()):
            continue
        payload = document(row["payload_json"])
        requests, rate_limited = http_counts(payload)
        slack_url = payload.get("permalink") or payload.get("slack_permalink")
        next_at = number(payload.get("next_at"))
        if kind == "route-exhausted" and (retry_in := number(payload.get("retry_in"))):
            next_at = timestamp + retry_in
        yield {
            "id": identity, "at": timestamp, "task": identifier(row["task_id"]),
            "kind": kind, "actor": identifier(row["actor"]),
            "incident": identifier(payload.get("incident")), "route": route_identifier(payload.get("route")),
            "reason": RECOVERY_HOLDS.get(kind) or identifier(payload.get("reason")),
            "scope": identifier(payload.get("scope")),
            "status": identifier(payload.get("status")),
            "attempt": identifier(payload.get("attempt") or payload.get("run")),
            "action": identifier(payload.get("action")),
            "stage": identifier(payload.get("stage")),
            "session": identifier(payload.get("session")) if kind == "action-recovery-held" else None,
            "blocked_routes": blocked_routes(payload.get("blocked")) if kind == "route-exhausted" else [],
            "key_alias": identifier(payload.get("key_alias")), "result": identifier(payload.get("result")),
            "quota_group": identifier(payload.get("quota_group")),
            "requested_model": identifier(payload.get("requested_model")),
            "served_model": identifier(payload.get("served_model")),
            "http_requests": requests, "http_429": rate_limited,
            "next_at": next_at, "head": sha(payload.get("head") or payload.get("head_sha")),
            "slack_url": slack_url if isinstance(slack_url, str) and SLACK_URL.fullmatch(slack_url) else None,
            "diagnostic": payload.get("diagnostic") is True or payload.get("result") == "diagnostic",
        }


def blocked_routes(value):
    if not isinstance(value, list):
        return []
    return sorted({
        route for item in value
        if isinstance(item, dict) and (route := route_identifier(item.get("route")))
    })


def current_recovery(task, actions):
    for event in reversed(task["events"]):
        kind = event["kind"]
        if event["diagnostic"] or kind not in RECOVERY_HOLDS:
            continue
        matching = [action for action in actions
                    if action["id"] == event["action"]
                    or (event["action"] is None and action["stage"] == event["stage"])]
        state = "failed" if kind == "action-recovery-held" else "queued"
        if kind == "action-recovery-held" and task["state"] != "blocked":
            continue
        for action in matching:
            if action["state"] != state:
                continue
            if any(attempt["action"] == action["id"]
                   and (attempt["started_at"] or 0) > event["at"] for attempt in task["attempts"]):
                continue
            if (kind == "route-exhausted" and event["next_at"] and number(action["next_at"])
                    and (number(action["updated_at"]) or 0) > event["at"] and action["next_at"] != event["next_at"]):
                continue
            return {key: event[key] for key in ("id", "at", "reason", "stage", "session", "next_at", "blocked_routes")}
    return None


def project_rounds(rows, as_of):
    rounds = []
    for row in rows:
        at = number(row["ts"])
        identity = identifier(row["id"])
        if row["kind"] != "round-recorded" or not (at and at <= as_of and identity):
            continue
        payload = document(row["payload_json"])
        round_number = number(payload.get("round"))
        verdict = payload.get("verdict")
        if round_number and verdict in ROUND_VERDICTS:
            rounds.append({"id": identity, "at": at, "round": round_number, "verdict": verdict})
    return sorted(rounds, key=lambda decision: (decision["at"], decision["id"]))


def group_incidents(events):
    grouped = {}
    phases = {"route-incident-opened": 0, "route-incident-recovered": 2}
    for event in sorted(events, key=lambda event: (event["at"], phases.get(event["kind"], 1), event["id"])):
        identity = event["incident"]
        if event["kind"] not in ROUTE_EVENTS or not identity:
            continue
        incident = grouped.setdefault(identity, {
            "id": identity, "first_at": event["at"], "last_at": event["at"], "opened_at": None, "tasks": [],
            "diagnostic": event["diagnostic"], "route": None, "reason": None,
            "scope": None, "next_at": None, "recovery": None, "events": [], "owner": None,
        })
        incident["last_at"] = event["at"]
        incident["diagnostic"] = incident["diagnostic"] or event["diagnostic"]
        if event["kind"] == "route-incident-opened" and incident["opened_at"] is None:
            incident["opened_at"] = event["at"]
        if event["kind"] in {"route-incident-opened", "route-incident-updated"}:
            for key in ("route", "reason", "scope", "next_at"):
                if event[key] is not None:
                    incident[key] = event[key]
            if event["actor"]:
                incident["owner"] = event["actor"]
        if event["task"] and event["task"] not in incident["tasks"]:
            incident["tasks"].append(event["task"])
        if event["kind"] == "route-incident-recovered":
            incident["recovery"] = {"at": event["at"], "event": event["id"], "attempt": event["attempt"]}
            incident["next_at"] = None
        incident["events"].append(event)
    return list(grouped.values())


def provider_metrics(events):
    by_run = {}
    fields = ("route", "key_alias", "quota_group", "requested_model", "served_model")
    for event in events:
        if event["kind"] != "run-finished" or not event["route"] or event["diagnostic"]:
            continue
        evidence = by_run.setdefault((event["route"], event["attempt"] or event["id"]), {})
        evidence.update({field: event[field] for field in fields if event[field] is not None})
        if event["http_requests"] is not None:
            evidence["http_requests"] = event["http_requests"]
        if event["http_429"] is not None:
            evidence["http_429"] = event["http_429"]
        if "http_requests" in evidence and evidence.get("http_429", 0) > evidence["http_requests"]:
            evidence.pop("http_429")
    by_route = defaultdict(list)
    for run in by_run.values():
        by_route[(run["route"], run.get("key_alias"), run.get("quota_group"))].append(run)
    metrics = []
    for (route, key_alias, quota), runs in sorted(
        by_route.items(), key=lambda item: tuple(value or "" for value in item[0])
    ):
        row = {"route": route, "key_alias": key_alias, "quota_group": quota, "dsh_runs": len(runs)}
        for field in ("http_requests", "http_429"):
            values = [run[field] for run in runs if field in run]
            row[field] = {"total": sum(values) if values else None, "measured_runs": len(values)}
        for field in ("requested_model", "served_model"):
            row[field + "s"] = sorted({run[field] for run in runs if field in run})
        metrics.append(row)
    return metrics


def projection(tables, coverage, pulls, github, as_of):
    actions = group_by_task(tables["actions"])
    runs = group_by_task(tables["runs"])
    reviews = group_by_task(tables["reviews"])
    sources = {row["task_id"]: row for row in tables["source_items"] if row["task_id"]}
    sources.update({row["id"]: row for row in tables["source_items"]})
    tasks = [
        task_projection(row, actions[row["id"]], runs[row["id"]], reviews[row["id"]], pulls, sources,
                        github["status"] == "available")
        for row in tables["tasks"] if identifier(row["id"])
    ]
    events = list(project_events(tables["events"]))
    event_by_task = defaultdict(list)
    heartbeat_by_run, route_by_run = {}, {}
    for event in events:
        if event["at"] > as_of:
            continue
        event_by_task[event["task"]].append(event)
        if event["attempt"] and event["kind"].endswith("-heartbeat"):
            heartbeat_by_run[event["attempt"]] = event["at"]
        if event["attempt"] and event["route"] and event["kind"] in {"lane-launched", "run-finished"}:
            route_by_run[event["attempt"]] = event["route"]
    for task in tasks:
        task["events"] = event_by_task[task["id"]]
        task["recovery"] = current_recovery(task, actions[task["id"]])
        if task["events"]:
            task["last_activity_at"] = max(task["last_activity_at"] or 0, task["events"][-1]["at"])
        for attempt in task["attempts"]:
            attempt["heartbeat_at"] = heartbeat_by_run.get(attempt["id"])
            attempt["route"] = route_by_run.get(attempt["id"])
    tasks.sort(key=lambda task: (-(task["last_activity_at"] or 0), task["id"]))
    events = [event for event in events if event["at"] <= as_of]
    return {
        "version": VERSION, "captured_at": as_of, "age_seconds": 0, "stale": False,
        "sources": {"journal": coverage, "github": github},
        "tasks": tasks, "incidents": group_incidents(events),
        "rounds": project_rounds(tables["events"], as_of),
        "incident_coverage_start": min((event["at"] for event in events
                                        if event["kind"] in ROUTE_EVENTS and not event["diagnostic"]), default=None),
        "legacy_signals": [event for event in events if event["kind"] in LEGACY_EVENTS],
        "provider_metrics": provider_metrics(events),
        "route_outcomes": [{
            key: event[key] for key in ("at", "route", "status", "reason", "diagnostic")
        } for event in events if event["kind"] == "run-finished" and event["route"]],
        "open_decisions": sum(row["state"] == "open" for row in tables["decisions"])
                          if coverage["decisions"]["available"] else None,
        "event_coverage_start": min((number(row["ts"]) for row in tables["events"]
                                     if number(row["ts"]) and number(row["ts"]) <= as_of), default=None),
    }


def timestamp(value):
    return datetime.fromtimestamp(value, WARSAW).strftime("%d.%m.%Y %H:%M:%S %Z") if value else "—"


def link(url, label):
    return f'<a href="{escape(url, quote=True)}">{escape(label)}</a>' if url else ""


def cell(value):
    return escape(str(value)) if value is not None else "—"


def event_rows(events):
    rows = []
    for event in events:
        attributes = " · ".join(
            cell(event[key]) for key in
            ("stage", "session", "route", "key_alias", "quota_group", "reason", "status", "result")
            if event.get(key)
        )
        blocked = ", ".join(event.get("blocked_routes") or ())
        if blocked:
            attributes += " · " + cell(blocked)
        evidence = link(event["slack_url"], "Slack")
        rows.append(f'<li><time>{timestamp(event["at"])}</time> · {cell(event["kind"])} · '
                    f'<code>{cell(event["id"])}</code> {attributes} {evidence}</li>')
    return "<ol>" + "".join(rows) + "</ol>" if rows else "<p>Подій немає у зрізі.</p>"


def recovery_html(recovery):
    if not recovery:
        return ""
    label, hint = RECOVERY_HINTS[recovery["reason"]]
    details = (
        label, recovery["stage"], recovery["session"], ", ".join(recovery["blocked_routes"]),
        timestamp(recovery["next_at"]) if recovery["next_at"] else None,
    )
    text = " · ".join(cell(detail) for detail in details if detail)
    return (f'<dt>Пауза відновлення</dt><dd>{text}<br>{hint} '
            f'<code>{cell(recovery["id"])}</code></dd>')


def task_html(task):
    identity = cell(task["id"])
    pr = task["pull"]
    source = task["source"] or {}
    checks = pr["checks"] or {}
    links = " · ".join(filter(None, (link(pr["url"], f"PR #{pr['number']}"),
                                    link(source.get("slack_url"), "Звернення у Slack"))))
    reviews = "".join(
        f'<li>{cell(review["axis"])} · {cell(review["verdict"])} · {cell(review["head_status"])} '
        f'<code>{cell(review["head"])}</code></li>' for review in task["reviews"]
    )
    attempts = "".join(
        "<tr>" + "".join(f"<td>{value}</td>" for value in (
            cell(run["role"]), cell(run["stage"]), cell(run["id"]), cell(run["session"]), cell(run["model"]),
            cell(run.get("route")), cell(run["status"]), timestamp(run["started_at"]), timestamp(run["heartbeat_at"]),
            cell(run["queue_seconds"]), cell(run["run_seconds"]),
        )) + "</tr>" for run in task["attempts"]
    )
    release = ", ".join(cell(run["status"]) for run in task["release"]) or "—"
    github = cell(pr["mergeability"])
    ci = " · ".join(f"{cell(key)} {cell(count)}" for key, count in checks.items()) or "—"
    search_terms = " ".join(filter(None, (task["id"], str(pr["number"] or ""),
                                          " ".join(task["current_roles"]), task["next_role"], task["state"])))
    return f"""<details class="task" data-search="{cell(search_terms)}">
<summary><strong>{identity}</strong> {f'· PR #{pr["number"]}' if pr["number"] else ''}
 <span>{cell(task["state"])}</span></summary>
<p>{links}</p>
<dl><dt>Поточні ролі</dt><dd>{cell(", ".join(task["current_roles"]) or None)}</dd>
<dt>Наступна роль</dt><dd>{cell(task["next_role"])} · {timestamp(task["next_at"])}</dd>
{recovery_html(task.get("recovery"))}
<dt>Остання дія</dt><dd>{timestamp(task["last_activity_at"])}</dd>
<dt>GitHub</dt><dd>{github} · {ci} <code>{cell(pr["head"])}</code></dd>
<dt>Запис про злиття</dt><dd><code>{cell(pr["recorded_merge_sha"])}</code></dd>
<dt>Релізна стадія</dt><dd>{release}</dd></dl>
<h3>Огляди</h3>{f"<ul>{reviews}</ul>" if reviews else "<p>Доказів немає у зрізі.</p>"}
<h3>Спроби</h3>
{f'<div class="scroll"><table><thead><tr><th>Роль</th><th>Стадія</th><th>Спроба</th><th>Сесія</th><th>Модель</th><th>Маршрут</th><th>Стан</th><th>Початок</th><th>Останній сигнал</th><th>У черзі, с</th><th>Робота, с</th></tr></thead><tbody>{attempts}</tbody></table></div>' if attempts else "<p>Спроб немає у зрізі.</p>"}
<h3>Передачі та події</h3>{event_rows(task["events"])}
</details>"""


def summarize_routes(outcomes):
    by_route = defaultdict(Counter)
    for event in outcomes:
        if not event["diagnostic"]:
            status = event["status"] or "невідомо"
            if event["reason"]:
                status += f" / {event['reason']}"
            by_route[event["route"]][status] += 1
    return sorted(by_route.items())


def provider_metrics_html(metrics):
    if not metrics:
        return "<p>Метрик провайдерів у зрізі немає.</p>"

    def measured(value, runs):
        unknown = runs - value["measured_runs"]
        if not unknown:
            return cell(value["total"])
        coverage = f"Невідомо для {unknown} із {runs} запусків"
        return f'{cell(value["total"])} · {coverage}' if value["total"] is not None else coverage

    rows = "".join(
        f'<tr><td><code>{cell(row["route"])}</code></td>'
        f'<td>{cell(row["key_alias"])}</td><td>{cell(row["quota_group"])}</td>'
        f'<td>{cell(", ".join(row["requested_models"]) or None)}</td>'
        f'<td>{cell(", ".join(row["served_models"]) or None)}</td>'
        f'<td>{row["dsh_runs"]}</td><td>{measured(row["http_requests"], row["dsh_runs"])}</td>'
        f'<td>{measured(row["http_429"], row["dsh_runs"])}</td></tr>'
        for row in metrics
    )
    return (
        '<div class="scroll"><table><thead><tr><th>Маршрут</th><th>Ключ</th><th>Квота</th>'
        '<th>Запитана модель</th><th>Модель відповіді</th><th>Запуски DSH з результатом</th>'
        f'<th>HTTP-запити</th><th>HTTP 429</th></tr></thead><tbody>{rows}</tbody></table></div>'
    )


def render_dashboard(snapshot):
    age = f' · збережений зріз, вік {snapshot["age_seconds"]} с' if snapshot["stale"] else ""
    github = snapshot["sources"]["github"]
    coverage = ", ".join(name for name, info in snapshot["sources"]["journal"].items()
                         if not info["available"] or info["missing_columns"])
    incidents = "".join(
        f'<details><summary><code>{cell(incident["id"])}</code> · {cell(incident["route"])} · '
        f'{cell(incident["reason"])} · {"діагностика" if incident["diagnostic"] else "Factory"}</summary>'
        f'<p>{timestamp(incident["first_at"])} → {timestamp(incident["last_at"])} · '
        f'{cell(", ".join(incident["tasks"]) or None)}</p>'
        f'<dl><dt>Область</dt><dd>{cell(incident["scope"])}</dd><dt>Відповідальний</dt>'
        f'<dd>{cell(incident["owner"])}</dd><dt>Наступна дія</dt><dd>{timestamp(incident["next_at"])}</dd>'
        f'<dt>Відновлення</dt><dd>{timestamp((incident["recovery"] or {}).get("at"))}</dd></dl>'
        f'{event_rows(incident["events"])}</details>'
        for incident in reversed(snapshot["incidents"])
    )
    routes = "".join(
        f'<li><code>{cell(route)}</code> · '
        + " · ".join(f"{cell(status)} {count}" for status, count in sorted(counts.items()))
        + "</li>"
        for route, counts in summarize_routes(snapshot["route_outcomes"])
    )
    return f"""<!doctype html>
<html lang="uk"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>Factory SDLC · Слухайка</title>
<style>
*{{box-sizing:border-box}} body{{margin:auto;max-width:76rem;padding:1.5rem;font:1rem/1.5 system-ui;color:#222720;background:#f8f6f0}}
main{{margin-top:2rem}} h1{{font:700 clamp(2rem,4vw,3rem) Georgia}} h2{{margin:1.5rem 0 .4rem}} a{{color:#245238}}
details{{background:#fff;margin:.55rem 0;padding:.75rem 1rem;border:1px solid #d6dacd;border-radius:.4rem}}
summary{{cursor:pointer}} summary span{{color:#365538}} input{{display:block;margin:.3rem 0 1rem;padding:.5rem;font:inherit;width:min(100%,32rem)}}
dl{{display:grid;grid-template-columns:max-content 1fr;gap:.2rem .7rem}} dd{{margin:0;word-break:break-word}}
.scroll{{overflow-x:auto}} table{{border-collapse:collapse;text-align:left}} th,td{{padding:.4rem;border-bottom:1px solid #d6dacd}}
code{{overflow-wrap:anywhere}} :focus-visible{{outline:2px solid #245238;outline-offset:3px}}
</style></head>
<body><header><h1>Factory SDLC</h1><p>Зріз {timestamp(snapshot["captured_at"])}{age}</p>
<p>GitHub · {cell(github["status"])} · {timestamp(github["captured_at"])}{f" · Обмежені дані: {cell(coverage)}" if coverage else ""}</p></header>
<main><section><h2>Інциденти</h2>{incidents or "<p>Інцидентів у цьому зрізі немає.</p>"}</section>
<section><h2>Маршрути у журналі</h2>
{provider_metrics_html(snapshot.get("provider_metrics", []))}
{f'<ul>{routes}</ul>' if routes else "<p>Результатів з ідентифікатором маршруту немає у зрізі.</p>"}</section>
<section><h2>Задачі</h2><label for="filter">ID задачі, номер PR, роль або стан</label>
<input id="filter" type="search" autocomplete="off">
<div id="tasks">{"".join(task_html(task) for task in snapshot["tasks"])}</div></section></main>
<script>
document.getElementById("filter").addEventListener("input", (event) => {{
  const term = event.target.value.trim().toLowerCase().replace(/^#/, "");
  for (const task of document.querySelectorAll(".task")) {{
    task.hidden = !task.dataset.search.toLowerCase().includes(term);
  }}
}});
</script></body></html>"""


def week_metrics(snapshot, start, end):
    incidents = [
        incident for incident in snapshot["incidents"]
        if start <= (incident.get("opened_at") or 0) < end and not incident["diagnostic"]
    ]
    events = [
        event for event in snapshot["legacy_signals"]
        if start <= event["at"] < end and not event["diagnostic"]
    ]
    durations = [
        incident["recovery"]["at"] - incident["opened_at"] for incident in incidents
        if incident["recovery"] and incident["opened_at"] <= incident["recovery"]["at"] < end
    ]
    repeats = Counter()
    for incident in snapshot["incidents"]:
        if incident["diagnostic"] or not incident["scope"]:
            continue
        failures = {
            event["attempt"] or event["id"] for event in incident["events"]
            if event["kind"] == "route-incident-updated"
            and event["result"] == "refused" and start <= event["at"] < end
        }
        if failures:
            repeats[(incident["scope"], incident["route"])] += len(failures)
    return incidents, Counter(event["kind"] for event in events), durations, repeats


def compare_weeks(previous, current, comparable):
    previous_durations, previous_repeats = previous
    current_durations, current_repeats = current
    if not comparable:
        observation = ["- Порівняння відновлення й повторів потребує двох вікон із покриттям структурованими подіями."]
        if current_durations:
            observation.append(f"- Медіана часу за записаними відновленнями поточного вікна · "
                               f"{median(current_durations):g} с ({len(current_durations)}).")
        if current_repeats:
            observation.append(f"- Записані повторні відмови поточного вікна · {sum(current_repeats.values())}.")
        return observation
    lines = []
    if previous_durations and current_durations:
        lines.append(f"- Медіана часу до відновлення, попереднє → поточне · "
                     f"{median(previous_durations):g} с → {median(current_durations):g} с "
                     f"({len(previous_durations)} → {len(current_durations)} відновлень).")
    else:
        lines.append("- Для медіани потрібне підтверджене відновлення в кожному вікні.")
    lines.append(f"- Повторні відмови в тій самій області, попереднє → поточне · "
                 f"{sum(previous_repeats.values())} → {sum(current_repeats.values())}.")
    for scope, route in sorted(previous_repeats.keys() | current_repeats.keys(),
                               key=lambda key: (-current_repeats[key], -previous_repeats[key], str(key))):
        label = f"{scope} · `{route}`" if route else scope
        lines.append(f"  - {label} · {previous_repeats[scope, route]} → {current_repeats[scope, route]}.")
    return lines


def render_retro(snapshot, as_of):
    end = datetime.fromtimestamp(as_of, WARSAW)
    start, previous = (int((end - timedelta(days=days)).timestamp()) for days in (7, 14))
    incidents, signals, durations, repeats = week_metrics(snapshot, start, as_of)
    prev_incidents, prev_signals, prev_durations, prev_repeats = week_metrics(snapshot, previous, start)
    first = snapshot["event_coverage_start"]
    coverage = snapshot["sources"]["journal"]["events"]
    incident_data = coverage["available"] and "payload_json" not in coverage["missing_columns"]
    report_count = len(incidents) if incident_data else "невідомо"
    recovery_count = len(durations) if incident_data else "невідомо"
    signal_count = signals["rate-limited"] if coverage["available"] else "невідомо"
    complete = incident_data and first is not None and first <= start and not snapshot["stale"]
    instrumented_from = snapshot.get("incident_coverage_start")
    previous_complete = incident_data and first is not None and first <= previous and snapshot["captured_at"] >= start
    comparable = complete and previous_complete and instrumented_from is not None and instrumented_from <= previous
    previous_text = (f"{len(prev_incidents)} інцидентів, {prev_signals['rate-limited']} сигналів 429"
                     if previous_complete else "повного покриття попереднього тижня немає")
    lines = [
        "# Ретроспектива Factory SDLC", "",
        f"Вікно {timestamp(start)} — {timestamp(as_of)}.",
        f"Журнал від {timestamp(first)}. Зріз {timestamp(snapshot['captured_at'])}."
        + ("" if complete else " Покриття неповне."),
        f"GitHub · {snapshot['sources']['github']['status']}.",
        "",
        f"- Інциденти: {report_count}. Підтверджені відновлення: {recovery_count}.",
        f"- Історичні сигнали 429: {signal_count}.",
        f"- Попереднє вікно · {previous_text}.",
        f"- Відкриті рішення на час зрізу · {snapshot['open_decisions'] if snapshot['open_decisions'] is not None else 'невідомо'}.",
        "",
    ]
    if instrumented_from is None or instrumented_from > start:
        lines.extend(["Покриття структурованими інцидентами не підтверджене. "
                      "Історичні сигнали показані окремо.", ""])
    if instrumented_from is not None:
        lines.extend([f"Перший структурований запис · {timestamp(instrumented_from)}.", ""])
    lines.extend(compare_weeks((prev_durations, prev_repeats), (durations, repeats), comparable))
    lines.append("")
    route_outcomes = [event for event in snapshot["route_outcomes"] if start <= event["at"] < as_of]
    routes = summarize_routes(route_outcomes)
    if routes:
        lines.extend(["Маршрути з відомим ідентифікатором:", ""])
        for route, counts in routes:
            outcomes = ", ".join(f"{status} {count}" for status, count in sorted(counts.items()))
            lines.append(f"- `{route}` · {outcomes}.")
        lines.append("")
    rounds = [decision for decision in snapshot.get("rounds", []) if previous <= decision["at"] < as_of]
    if rounds:
        lines.extend(["## Записані рішення", ""])
        for decision in rounds:
            window = "поточне вікно" if decision["at"] >= start else "попереднє вікно"
            lines.append(f'- Раунд {decision["round"]} · {decision["verdict"]} · {window} · '
                         f'{timestamp(decision["at"])} · подія `{decision["id"]}`.')
        lines.append("")
    lines.extend(["## Що перевірити", ""])
    sorted_incidents = sorted(incidents, key=lambda item: (-len(item["tasks"]), item["first_at"]))
    tasks = {task["id"]: task for task in snapshot["tasks"]}
    for incident in sorted_incidents[:3]:
        recovery = incident["recovery"]
        if recovery and incident["opened_at"] <= recovery["at"] < as_of:
            outcome = f'відновлення за {recovery["at"] - incident["opened_at"]} с, подія `{recovery["event"]}`'
        else:
            outcome = "підтвердження відновлення ще немає"
        evidence = []
        for task_id in incident["tasks"]:
            task = tasks.get(task_id) or {}
            pull, source = task.get("pull", {}), task.get("source") or {}
            if pull.get("url"):
                evidence.append(f"[PR #{pull['number']}]({pull['url']})")
            if source.get("slack_url"):
                evidence.append(f"[Slack]({source['slack_url']})")
        links = f" {' · '.join(dict.fromkeys(evidence))}" if evidence else ""
        lines.append(f'- `{incident["id"]}` · {incident["reason"] or "причина невідома"} · {outcome}. '
                     f'Відповідальний {incident["owner"] or "Dispatcher"}. '
                     f'На наступному ретро звірити повтори й час до відновлення.{links}')
    if not sorted_incidents:
        lines.append("Потрібні підтверджені події інцидентів для оцінки відновлення.")
    return "\n".join(lines) + "\n"


def atomic_write(path, text):
    fd, temporary = tempfile.mkstemp(prefix=f".{path.name}.", dir=path.parent, text=True)
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as file:
            file.write(text)
        os.replace(temporary, path)
    finally:
        Path(temporary).unlink(missing_ok=True)


def read_cache(path):
    if path is None:
        return {}
    try:
        info = path.lstat()
        if not stat.S_ISREG(info.st_mode) or info.st_uid != os.getuid() or info.st_mode & 0o077:
            return {}
        cache = document(path.read_text(encoding="utf-8"))
        return cache if cache.get("version") == VERSION else {}
    except (OSError, UnicodeError):
        return {}


def observe(args, now):
    cache = read_cache(args.cache)
    try:
        tables, coverage = read_journal(args.database)
    except (OSError, ValueError, sqlite3.Error):
        if not cache.get("snapshot"):
            raise
        snapshot = cache["snapshot"]
        snapshot["stale"] = True
        snapshot["age_seconds"] = max(0, now - snapshot["captured_at"])
        github_info = snapshot["sources"]["github"]
        if github_info["status"] == "available":
            github_info["status"] = "stale"
        for task in snapshot["tasks"]:
            for review in task["reviews"]:
                if review["head_status"] == "current":
                    review["head_status"] = "last-observed"
        return snapshot

    pulls, github = github_snapshot(args.github_snapshot)
    cached_github = cache.get("github")
    if github["status"] == "unavailable" and cached_github:
        github = {"status": "stale", "captured_at": cached_github["captured_at"]}
        pulls = {int(key): value for key, value in cached_github["pulls"].items()}
    if github["captured_at"] is not None:
        github["age_seconds"] = max(0, now - github["captured_at"])
        if github["age_seconds"] > GITHUB_MAX_AGE_SECONDS:
            github["status"] = "stale"
        cached_github = {"captured_at": github["captured_at"], "pulls": pulls}
    snapshot = projection(tables, coverage, pulls, github, now)
    if args.cache:
        atomic_write(args.cache, json.dumps(
            {"version": VERSION, "snapshot": snapshot, "github": cached_github}, ensure_ascii=False
        ))
    return snapshot


def serve(args):
    class Handler(BaseHTTPRequestHandler):
        def do_GET(self):
            if self.path != "/":
                self.send_error(404)
                return
            try:
                content = render_dashboard(observe(args, int(time.time()))).encode("utf-8")
            except (OSError, ValueError, sqlite3.Error):
                self.send_error(503, "Factory journal unavailable")
                return
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(content)))
            self.send_header("Cache-Control", "no-store")
            self.send_header("X-Content-Type-Options", "nosniff")
            self.end_headers()
            self.wfile.write(content)

        def log_message(self, _format, *_args):
            pass

    with HTTPServer(("127.0.0.1", args.port), Handler) as server:
        print(f"http://127.0.0.1:{server.server_port}/", flush=True)
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            pass


def output_paths_are_safe(args):
    database = args.database.resolve()
    inputs = {database, *(Path(str(database) + suffix) for suffix in ("-wal", "-shm", "-journal"))}
    if args.github_snapshot:
        inputs.add(args.github_snapshot.resolve())
    outputs = [path.resolve() for path in (args.cache, args.output) if path]
    return len(set(outputs)) == len(outputs) and not inputs.intersection(outputs)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=("snapshot", "dashboard", "retro", "serve"))
    parser.add_argument("--database", type=Path, required=True, help="existing Factory SQLite journal")
    parser.add_argument("--github-snapshot", type=Path, help="private pr-snapshot.py --full-json output")
    parser.add_argument("--cache", type=Path, help="last successful projection, written with owner-only permissions")
    parser.add_argument("--output", type=Path, help="write the result atomically instead of standard output")
    parser.add_argument("--as-of", type=int, help="Unix cutoff for tests or dated reports")
    parser.add_argument("--port", type=int, default=8765, help="local dashboard port")
    args = parser.parse_args()
    if not output_paths_are_safe(args):
        parser.error("output and cache must be different and must not overwrite a data source")
    if args.mode == "serve" and (args.output or args.as_of is not None):
        parser.error("serve refreshes on request and does not accept --output or --as-of")
    try:
        if args.mode == "serve":
            serve(args)
            return 0
        now = args.as_of if args.as_of is not None else int(time.time())
        snapshot = observe(args, now)
        if args.mode == "dashboard":
            result = render_dashboard(snapshot)
        elif args.mode == "retro":
            result = render_retro(snapshot, now)
        else:
            result = json.dumps(snapshot, ensure_ascii=False) + "\n"
        if args.output:
            atomic_write(args.output, result)
        else:
            print(result, end="")
    except (OSError, ValueError, sqlite3.Error):
        parser.exit(2, "Factory source or destination unavailable or unsupported.\n")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
