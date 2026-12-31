"""Verify the SDK 36 shard-zero receipt and optionally stage its reports."""

from datetime import datetime
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
from tempfile import TemporaryDirectory, mkdtemp

from ci_router_evidence import read_report_zip, validate_sdk36_fixture
from ci_router_receipt import REPOSITORY, JvmReceiptScope, jvm_receipt_description


GROUP = "room-native-sdk36"
OWNER = "Samuel-Ku"
PUBLISHER = ".github/workflows/router-jvm-evidence.yml"
RUN_URL = f"https://github.com/{REPOSITORY}/actions/runs/"
JOB_NAME = "Room native SDK 36"
ARTIFACT = "sdk36-evidence"
ARCHIVE_LIMIT = 49 * 1024 * 1024  # Three bounded inner ZIPs plus the outer ZIP headers.
REPORTS = {f"{kind}-{GROUP}" for kind in ("test-results", "kover", "worker-ids")}


def require(condition):
    if not condition:
        raise ValueError("unverified SDK 36 evidence")


def timestamp(value):
    require(isinstance(value, str) and re.fullmatch(
        r"[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:\.[0-9]{1,6})?Z", value
    ))
    return datetime.fromisoformat(value.replace("Z", "+00:00"))


def positive_id(value):
    return type(value) is int and value > 0


def single(payload, key, predicate):
    rows = payload[key]
    require(type(payload["total_count"]) is int and payload["total_count"] == len(rows))
    row, = (row for row in rows if predicate(row))
    return row


def runner_start(api, run, head):
    jobs = json.loads(api(f"actions/runs/{run}/attempts/1/jobs?per_page=100"))
    job = single(jobs, "jobs", lambda row: row["name"] == JOB_NAME)
    require(
        job["run_id"] == run and positive_id(job["run_id"])
        and job["run_attempt"] == 1 and positive_id(job["run_attempt"]) and job["head_sha"] == head
        and positive_id(job["id"]) and positive_id(job["runner_id"]) and job["status"] == "in_progress"
    )
    return timestamp(job["started_at"])


def publisher_receipt(api, scope, started):
    statuses = json.loads(api(f"commits/{scope.merge_sha}/statuses?per_page=100"))
    status = next(item for item in statuses if item["context"] == scope.context)
    target = re.fullmatch(re.escape(RUN_URL) + r"([1-9][0-9]{0,18})", status["target_url"])
    require(
        target is not None and status["state"] == "success" and status["creator"]["login"] == OWNER
        and status.get("sha", scope.merge_sha) == scope.merge_sha
        and re.fullmatch(r"sha256:[a-f0-9]{64}", status["description"])
        and timestamp(status["created_at"]) <= timestamp(status["updated_at"]) < started
    )
    return int(target[1]), status["description"]


def evidence_artifact(api, scope, publisher_id):
    run = json.loads(api(f"actions/runs/{publisher_id}"))
    repo_id = run["repository"]["id"]
    sha = run["head_sha"]
    require(
        run["id"] == publisher_id and run["path"] == PUBLISHER and run["head_branch"] == "main"
        and run["event"] == "workflow_dispatch" and run["run_attempt"] == 1 and positive_id(run["run_attempt"])
        and run["status"] == "completed" and run["conclusion"] == "success"
        and run["display_title"] == f"SDK 36 evidence for public run {scope.run_id} / {scope.merge_sha}"
        and run["actor"]["login"] == OWNER and run["triggering_actor"]["login"] == OWNER
        and run["repository"]["full_name"] == REPOSITORY and run["head_repository"]["full_name"] == REPOSITORY
        and positive_id(repo_id) and run["head_repository"]["id"] == repo_id
        and re.fullmatch(r"[a-f0-9]{40}", sha)
    )
    branch = json.loads(api("branches/main"))
    require(branch["name"] == "main" and branch["protected"] is True)
    require(json.loads(api(f"compare/{sha}...main?per_page=1"))["status"] in {"ahead", "identical"})

    payload = json.loads(api(f"actions/runs/{publisher_id}/artifacts?name={ARTIFACT}&per_page=100"))
    artifact = single(payload, "artifacts", lambda row: row["name"] == ARTIFACT)
    source = artifact["workflow_run"]
    require(
        artifact["expired"] is False and positive_id(artifact["id"])
        and positive_id(artifact["size_in_bytes"]) and artifact["size_in_bytes"] <= ARCHIVE_LIMIT
        and source["id"] == publisher_id and source["head_sha"] == sha and source["head_branch"] == "main"
        and source["repository_id"] == repo_id and source["head_repository_id"] == repo_id
    )
    require(re.fullmatch(r"sha256:[a-f0-9]{64}", artifact["digest"]))
    return artifact["id"], artifact["size_in_bytes"], artifact["digest"]


def receive_sdk36(env, root, api):
    """Return reports only after validating their receipt and contents."""
    stage = "workflow context"
    try:
        merge = env["GITHUB_SHA"]
        require(
            env["GITHUB_REPOSITORY"] == REPOSITORY and env["GITHUB_SERVER_URL"] == "https://github.com"
            and env["GITHUB_EVENT_NAME"] == "pull_request" and env["GITHUB_RUN_ATTEMPT"] == "1"
            and env["GITHUB_JOB"] == "jvm-partitions" and env["ROUTER_JVM_GROUP"] == GROUP
            and env["GITHUB_ACTOR"] == env["GITHUB_TRIGGERING_ACTOR"] == OWNER
            and re.fullmatch(r"[a-f0-9]{40}", merge)
            and re.fullmatch(r"[1-9][0-9]{0,18}", env["GITHUB_RUN_ID"])
        )
        stage = "pull request identity"
        pr = json.loads(Path(env["GITHUB_EVENT_PATH"]).read_bytes())["pull_request"]
        head = pr["head"]["sha"]
        require(
            pr["user"]["login"] == OWNER
            and env["ROUTER_JVM_PILOT_HEAD"] == head
            and pr["head"]["repo"]["full_name"] == pr["base"]["repo"]["full_name"] == REPOSITORY
            and pr["base"]["ref"] == "main" and re.fullmatch(r"[a-f0-9]{40}", head)
        )
        stage = "merge checkout"
        require(subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True, timeout=5).strip() == merge)
        run = int(env["GITHUB_RUN_ID"])
        stage = "runner assignment"
        started = runner_start(api, run, head)
        stage = "test class inventory"
        with TemporaryDirectory() as temporary:
            tmp = Path(temporary)
            durations = tmp / "durations.json"
            durations.write_text(env["JVM_SHARD_DURATIONS"], encoding="utf-8")
            classes = subprocess.check_output([
                sys.executable, "scripts/test_partitions.py", "list", "--partition", "room-robolectric",
                "--cohort", "native-sdk36", "--shard", "0", "--shard-count", "2", "--durations", str(durations),
                "--shard-zero-class", "com.slukhayka.audiobooks.data.metadata.StoredMetadataScrubRoomTest",
                "--hosted-only-class", "com.slukhayka.audiobooks.ui.WorkFeedFilterWiringTest",
            ], cwd=root, text=True, timeout=15).splitlines()
            scope = JvmReceiptScope(merge, run, 1, GROUP, tuple(classes), needs_worker_ids=True)
            stage = "receipt scope and timing"
            publisher, description = publisher_receipt(api, scope, started)
            stage = "publisher provenance"
            artifact, size, digest = evidence_artifact(api, scope, publisher)
            stage = "report integrity and contents"
            outer = api(f"actions/artifacts/{artifact}/zip")
            require(len(outer) == size and f"sha256:{hashlib.sha256(outer).hexdigest()}" == digest)
            reports = {}
            members = read_report_zip(outer, {f"{name}.zip" for name in REPORTS}, ARCHIVE_LIMIT)
            for name, data in members.items():
                path = tmp / name
                path.write_bytes(data)
                reports[path.stem] = path
            require(jvm_receipt_description(scope, reports) == description)
            return validate_sdk36_fixture(scope, reports)
    except (OSError, ValueError, TypeError, KeyError, AttributeError, StopIteration, subprocess.SubprocessError):
        print(f"SDK 36 evidence unavailable at {stage}.")
        return None


def github_api(endpoint):
    return subprocess.check_output(
        ["gh", "api", "--hostname", "github.com", f"repos/{REPOSITORY}/{endpoint}"], timeout=10,
    )


def main():
    env = os.environ
    reports = receive_sdk36(env, Path.cwd(), github_api)
    if reports is None:
        print("No verified SDK 36 shadow evidence. Hosted tests still run.")
    elif env.get("ROUTER_JVM_PILOT_MODE") == "accept":
        stage = Path(mkdtemp(prefix="router-sdk36-candidate-", dir=env["RUNNER_TEMP"]))
        for name, content in reports.items():
            path = stage / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(content)
        with open(env["GITHUB_OUTPUT"], "a", encoding="utf-8") as output:
            print(f"candidate={stage}", file=output)
            print(f"merge={env['GITHUB_SHA']}", file=output)
        print("Verified SDK 36 receipt. Candidate staged for Kover preflight.")
    else:
        print("Verified SDK 36 shadow evidence. Hosted tests still run.")


if __name__ == "__main__":
    main()
