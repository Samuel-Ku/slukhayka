"""Relay only aggregate Crashlytics fields. The reader and sender run in separate jobs."""
import hashlib
import json
import os
import re
import sys
import urllib.request
from pathlib import Path

TYPES = {"FATAL": "Аварійне завершення", "ANR": "Застосунок не відповідає",
         "NON_FATAL": "Нефатальна помилка"}
VERSION = re.compile(r"[0-9]{1,6}(?:\.[0-9]{1,6}){1,3}(?:-main\.[0-9a-f]{7,40})?")
KEY = re.compile("[0-9a-f]{20}")
RECEIPTS = Path("crash-receipts.txt")


def summaries(groups):
    rows = {}
    for group in groups:
        issue = group["issue"]
        key = hashlib.sha256(issue["id"].encode()).hexdigest()[:20]
        version = issue.get("lastSeenVersion", "")
        (metrics,) = group["metrics"]
        rows[key] = [issue["errorType"], version if VERSION.fullmatch(version) else "", int(metrics["eventsCount"])]
    return rows


def render(key, row):
    kind, version, count = row
    if not KEY.fullmatch(key) or (version and not VERSION.fullmatch(version)):
        raise ValueError("invalid summary")
    if type(count) is not int or count < 1:
        raise ValueError("invalid count")
    return f"{TYPES[kind]} · остання версія {version or 'невідома'} · подій за 7 днів {count}\n[crash:{key}]"


def post(text):
    url = os.environ["SLACK_WEBHOOK"]
    if not re.fullmatch(r"https://hooks\.slack\.com/services/[A-Za-z0-9_-]+/[A-Za-z0-9_-]+/[A-Za-z0-9_-]+", url):
        raise ValueError("missing or invalid webhook")
    body = json.dumps({"text": text, "mrkdwn": False}).encode()
    req = urllib.request.Request(url, body, {"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=20) as response:
        if response.status != 200 or response.read().strip() != b"ok":
            raise ValueError("delivery not confirmed")


def deliver(rows, receipts):
    seen = set(receipts.read_text().splitlines()) if receipts.exists() else set()
    if any(not KEY.fullmatch(key) for key in seen):
        raise ValueError("invalid receipts")
    messages = {key: render(key, row) for key, row in rows.items()}
    for key, message in messages.items():
        if key not in seen:
            post(message)
            with receipts.open("a") as out:
                print(key, file=out)
            seen.add(key)


def main(mode):
    if mode == "collect":
        from crash_collect import CrashlyticsV1AlphaReader
        reader = CrashlyticsV1AlphaReader(os.environ["PROJECT"], os.environ["APP"], os.environ["ACCESS_TOKEN"])
        rows = summaries(reader.open_groups())
        for key, row in rows.items():
            render(key, row)
        payload = json.dumps(rows, separators=(",", ":"))
        if len(payload) > 450000:
            raise ValueError("report exceeds job output limit")
        with open(os.environ["GITHUB_OUTPUT"], "a") as out:
            print("groups=" + payload, file=out)
        print("Crashlytics aggregate read succeeded")
    elif mode == "test":
        post("Перевірка доставки з GitHub Actions. Звіт Crashlytics прочитано. Це тестове повідомлення.")
    elif mode == "send":
        deliver(json.loads(os.environ["GROUPS_JSON"]), RECEIPTS)
    else:
        raise ValueError("unknown mode")


if __name__ == "__main__":
    try:
        main(sys.argv[1])
    except Exception as error:
        # Never echo HTTP errors, request paths, webhook URLs or report content.
        sys.exit(f"Crash relay failed: {type(error).__name__} {getattr(error, 'code', '')}")
