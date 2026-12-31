#!/usr/bin/env python3
"""Verify the download path from the private CI repository."""

import argparse
import hashlib
import json
import re
import subprocess
import sys

PRIVATE = "Samuel-Ku/slukhayka-ci"
PRIVATE_ID = 1513678295
LIMIT = 16 * 1024 * 1024


def gh_api(path):
    return subprocess.check_output(
        ["gh", "api", "--hostname", "github.com", f"repos/{PRIVATE}/actions/{path}"],
        stderr=subprocess.DEVNULL,
        timeout=30,
    )


def probe(run_id: int, artifact_id: int, *, fetch=gh_api) -> None:
    if run_id <= 0 or artifact_id <= 0:
        raise ValueError("invalid run or artifact ID")
    prefix = f"artifacts/{artifact_id}"
    artifact = json.loads(fetch(prefix))
    source = artifact["workflow_run"]
    size = artifact["size_in_bytes"]
    digest = artifact["digest"]
    if (
        artifact["id"] != artifact_id
        or artifact["expired"] is not False
        or source["id"] != run_id
        or source["repository_id"] != PRIVATE_ID
        or type(size) is not int
        or not 0 < size <= LIMIT
        or not re.fullmatch(r"sha256:[a-f0-9]{64}", digest)
    ):
        raise ValueError("private artifact metadata differs from the requested transfer")
    archive = fetch(prefix + "/zip")
    if len(archive) != size or f"sha256:{hashlib.sha256(archive).hexdigest()}" != digest:
        raise ValueError("private artifact size or digest did not match")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--run-id", type=int, required=True)
    parser.add_argument("--artifact-id", type=int, required=True)
    args = parser.parse_args()
    try:
        probe(args.run_id, args.artifact_id)
    except (OSError, KeyError, TypeError, ValueError, subprocess.SubprocessError) as error:
        print(f"Artifact transfer failed ({type(error).__name__})", file=sys.stderr)
        return 1
    print("Private artifact downloaded and verified.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
