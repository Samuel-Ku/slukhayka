"""Prepare the protected public SDK 36 carrier from one private Actions run."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
from tempfile import TemporaryDirectory
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

from ci_router_coverage import sanitize_kover
from ci_router_evidence import read_report_zip, sanitize_junit, sdk36_classes, validate_sdk36_fixture
from ci_router_receipt import JvmReceiptScope, jvm_receipt_description
from ci_router_transfer import LIMIT, PRIVATE, PRIVATE_ID


_OWNER = "Samuel-Ku"
_GROUP = "room-native-sdk36"
_JUNIT = f"test-results-{_GROUP}"
_KOVER = f"kover-{_GROUP}"
_WORKER = f"worker-ids-{_GROUP}"
_REPORTS = {_JUNIT, _KOVER, _WORKER}
_IC = "native-sdk36.ic"
_WORKER_FILE = "test-worker-identities.tsv"


def fetch_private(path):
    # gh handles the artifact redirect. Stop reading once the shared limit is
    # exceeded and silence diagnostics that could include a signed URL.
    command = ["gh", "api", "--hostname", "github.com", f"repos/{PRIVATE}/actions/{path}"]
    with subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL) as process:
        try:
            data = process.stdout.read(LIMIT + 1)
            if len(data) > LIMIT or process.wait(timeout=10):
                raise ValueError("private Actions response unavailable or too large")
            return data
        finally:
            if process.poll() is None:
                process.kill()


def _id(value):
    if not re.fullmatch(r"[1-9][0-9]{0,18}", value):
        raise ValueError("invalid run ID")
    return int(value)


def _matches(data, fields):
    return all(key in data and type(data[key]) is type(value) and data[key] == value for key, value in fields.items())


def _private_run(fetch, private_id, scope, private_sha):
    base = f"runs/{private_id}"
    run = json.loads(fetch(base))
    repo = {"id": PRIVATE_ID, "full_name": PRIVATE, "private": True}
    if not (
        _matches(run, {
            "id": private_id, "path": ".github/workflows/jvm-evidence.yml",
            "head_branch": "main", "event": "workflow_dispatch", "run_attempt": 1,
            "status": "completed", "conclusion": "success",
            "display_title": f"SDK 36 evidence for public run {scope.run_id} / {scope.merge_sha}",
        })
        and all(_matches(run[key], repo) for key in ("repository", "head_repository"))
        and all(_matches(run[key], {"login": _OWNER}) for key in ("actor", "triggering_actor"))
        and run["head_sha"] == private_sha
    ):
        raise ValueError("private run provenance mismatch")

    return run["head_sha"]


def _private_job(fetch, private_id, private_sha):
    jobs = json.loads(fetch(f"runs/{private_id}/attempts/1/jobs"))
    if not _matches(jobs, {"total_count": 1}) or len(jobs["jobs"]) != 1 or not _matches(jobs["jobs"][0], {
        "run_id": private_id, "run_attempt": 1, "head_sha": private_sha,
        "status": "completed", "conclusion": "success", "runner_name": "dragonborn",
    }):
        raise ValueError("private run did not complete on dragonborn")


def _artifacts(fetch, private_id, private_sha):
    listing = json.loads(fetch(f"runs/{private_id}/artifacts"))
    entries = listing["artifacts"]
    if not _matches(listing, {"total_count": 3}) or len(entries) != 3 or {a["name"] for a in entries} != _REPORTS:
        raise ValueError("private run has the wrong artifact inventory")
    ids = {a["id"] for a in entries}
    if len(ids) != 3:
        raise ValueError("duplicate private artifact IDs")
    for artifact in entries:
        if (
            type(artifact["id"]) is not int or not 0 < artifact["id"] < 10**19
            or type(artifact["size_in_bytes"]) is not int or not 0 < artifact["size_in_bytes"] <= LIMIT
            or artifact["expired"] is not False
            or not re.fullmatch(r"sha256:[a-f0-9]{64}", artifact["digest"])
            or not _matches(artifact["workflow_run"], {
                "id": private_id, "repository_id": PRIVATE_ID, "head_repository_id": PRIVATE_ID,
                "head_branch": "main", "head_sha": private_sha,
            })
        ):
            raise ValueError("private artifact provenance mismatch")
    return {entry["name"]: entry for entry in entries}


def _download(fetch, artifact, expected):
    archive = fetch(f'artifacts/{artifact["id"]}/zip')
    if len(archive) != artifact["size_in_bytes"] or f"sha256:{hashlib.sha256(archive).hexdigest()}" != artifact["digest"]:
        raise ValueError("private artifact size or digest mismatch")
    return read_report_zip(archive, expected)


def _write_zip(path, files):
    with ZipFile(path, "w") as archive:
        for name, body in sorted(files.items()):
            # Construct new entries so private ZIP timestamps, attrs, comments,
            # extra fields and directory entries never cross the boundary.
            archive.writestr(ZipInfo(name), body, compress_type=ZIP_DEFLATED)


def prepare(public_run, private_run, merge, inventory, output, *, private_sha, fetch=fetch_private):
    """Populate output only after the entire bundle passes validation."""
    if (len(inventory) > 65536 or not re.fullmatch(r"[0-9a-f]{40}", merge)
            or not re.fullmatch(r"[0-9a-f]{40}", private_sha)):
        raise ValueError("invalid publisher scope")
    classes = tuple(inventory.removesuffix("\n").split("\n"))
    scope = JvmReceiptScope(merge, _id(public_run), 1, _GROUP, classes, True)
    private_id = _id(private_run)
    if classes != tuple(sorted(classes)):
        raise ValueError("expected a sorted class inventory")
    sdk36_classes(scope)

    backing_sha = _private_run(fetch, private_id, scope, private_sha)
    _private_job(fetch, private_id, backing_sha)
    artifacts = _artifacts(fetch, private_id, backing_sha)
    xml_paths = {f"TEST-{name}.xml": name for name in classes}
    junit = _download(fetch, artifacts[_JUNIT], set(xml_paths))
    kover = _download(fetch, artifacts[_KOVER], {_IC})
    workers = _download(fetch, artifacts[_WORKER], {_WORKER_FILE})
    # Artifact metadata identifies the run but does not identify its attempt.
    if _private_run(fetch, private_id, scope, private_sha) != backing_sha:
        raise ValueError("private run changed during transfer")
    reports = {
        _JUNIT: {f"testDebugUnitTest/{path}": sanitize_junit(body, xml_paths[path]) for path, body in junit.items()},
        _KOVER: {_IC: sanitize_kover(kover[_IC])},
        _WORKER: workers,
    }

    with TemporaryDirectory(dir=output.parent) as temp:
        staging = Path(temp) / "publish"
        carrier = staging / "sdk36-evidence"
        carrier.mkdir(parents=True)
        for name, files in reports.items():
            _write_zip(carrier / f"{name}.zip", files)
        archives = {name: carrier / f"{name}.zip" for name in reports}
        validate_sdk36_fixture(scope, archives)
        receipt = staging / "sdk36-receipt" / "receipt.json"
        receipt.parent.mkdir()
        receipt.write_text(json.dumps({
            "public_run": scope.run_id, "merge": merge, "description": jvm_receipt_description(scope, archives),
        }, sort_keys=True) + "\n", encoding="utf-8")
        staging.rename(output)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    try:
        if not os.environ.get("GH_TOKEN"):
            raise ValueError("missing private Actions credential")
        prepare(
            os.environ["PUBLIC_RUN"], os.environ["PRIVATE_RUN"], os.environ["MERGE"],
            os.environ["CLASSES"], args.output, private_sha=os.environ["ROUTER_JVM_PRIVATE_SHA"],
        )
    except (OSError, KeyError, TypeError, ValueError, subprocess.SubprocessError) as error:
        print(f"SDK 36 publisher rejected the private evidence ({type(error).__name__}).", file=sys.stderr)
        return 1
    print("Validated the SDK 36 carrier and receipt.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
