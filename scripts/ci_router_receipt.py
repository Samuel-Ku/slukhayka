"""Read-only optimization. A miss always leaves the original command enabled."""
import json
import os
import subprocess
import sys


def verified(statuses, sha, run, task):
    context = f"router-v2/{run}/1/{task}"
    for item in statuses:
        if item.get("context") == context:
            return (
                item.get("state") == "success"
                and item.get("sha") == sha
                and (item.get("creator") or {}).get("login") == "Samuel-Ku"
                and item.get("target_url") == f"https://github.com/Samuel-Ku/slukhayka/actions/runs/{run}"
            )
    return False


def main(task):
    sha = os.environ["GITHUB_SHA"]
    run = os.environ["GITHUB_RUN_ID"]
    try:
        # The statuses list may omit the SHA. The endpoint itself is scoped to
        # the exact merge commit, never to the PR head or a moving ref.
        raw = subprocess.check_output(
            ["gh", "api", f"repos/Samuel-Ku/slukhayka/commits/{sha}/statuses?per_page=100"],
            text=True, timeout=10,
        )
        statuses = [dict(s, sha=s.get("sha", sha)) for s in json.loads(raw)]
        if verified(statuses, sha, run, task):
            with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as output:
                print("verified=true", file=output)
            print(f"Verified router-v2/{run}/1/{task} on {sha}")
    except (OSError, ValueError, TypeError, KeyError, AttributeError, subprocess.SubprocessError):
        print("No verified receipt. Running on GitHub.")


if __name__ == "__main__":
    main(sys.argv[1])
