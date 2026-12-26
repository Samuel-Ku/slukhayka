"""Inspect a Factory project profile without starting the Dispatcher."""

import argparse
import json
import os
from pathlib import Path
import re
import subprocess


class ProfileError(ValueError):
    pass


OWNER_FILE = ".factory-project.json"
IDENTIFIER = r"[a-z][a-z0-9-]*"
REPOSITORY = r"[A-Za-z0-9-]+/[A-Za-z0-9_][A-Za-z0-9_.-]*?"
GITHUB_REMOTE = (
    r"(?:https://github\.com/|ssh://git@github\.com/|git@github\.com:)"
    rf"(?P<repository>{REPOSITORY})(?:\.git)?"
)


def unique_object(pairs):
    result = {}
    for key, value in pairs:
        require(key not in result, "duplicate JSON field")
        result[key] = value
    return result


def require(condition, message):
    if not condition:
        raise ProfileError(message)


def read_object(path):
    try:
        value = json.loads(path.read_text(encoding="utf-8"), object_pairs_hook=unique_object)
    except (OSError, ValueError):
        raise ProfileError("cannot read valid JSON from " + str(path)) from None
    require(isinstance(value, dict), "expected a JSON object in " + str(path))
    return value


def matches(pattern, value):
    return isinstance(value, str) and re.fullmatch(pattern, value)


def plain_text(value):
    return isinstance(value, str) and bool(value.strip()) and not any(
        ord(character) < 32 or ord(character) == 127 for character in value
    )


def profile_directory(profile_path, value, field):
    require(plain_text(value), f"{field} must name a directory")
    directory = (profile_path.parent / value).resolve()
    require(directory.is_dir(), f"{field} must be an existing directory")
    return directory


def git(checkout, *args):
    # An inherited Git context (such as a hook's GIT_DIR) can redirect -C.
    env = {key: value for key, value in os.environ.items() if not key.startswith("GIT_")}
    try:
        result = subprocess.run(
            ["git", "-C", str(checkout), *args], env=env, capture_output=True,
            text=True, timeout=10, check=True,
        )
    except (OSError, UnicodeError, subprocess.SubprocessError):
        raise ProfileError("local Git check failed for " + args[0]) from None
    return result.stdout.splitlines()


def validate_repository(checkout, remote, base):
    require(
        git(checkout, "rev-parse", "--show-toplevel") == [str(checkout)],
        "checkout must be the root of a Git worktree",
    )
    git(checkout, "check-ref-format", "refs/heads/" + base)
    for direction in ((), ("--push",)):
        require(
            git(checkout, "remote", "get-url", "--all", *direction, "origin") == [remote],
            "origin must have exactly the configured Git remote for fetch and push",
        )


def validate_profile(profile):
    require(
        type(profile.get("schema_version")) is int and profile["schema_version"] == 1,
        "schema_version must be 1",
    )
    fields = {
        "schema_version", "project_id", "repository", "git_remote", "base_branch",
        "checkout", "state_root", "stages", "checks", "adapters", "permissions",
        "credential_refs",
    }
    require(profile.keys() == fields, "profile has missing or unknown fields")
    require(matches(IDENTIFIER, profile["project_id"]), "invalid project_id")
    require(matches(REPOSITORY, profile["repository"]), "invalid repository")
    require(plain_text(profile["git_remote"]), "invalid git_remote")
    require(plain_text(profile["base_branch"]), "invalid base_branch")

    stages = profile["stages"]
    require(isinstance(stages, list) and stages, "stages must be a nonempty array")
    for stage in stages:
        require(
            isinstance(stage, dict) and stage.keys() == {"name", "role"}
            and all(matches(IDENTIFIER, item) for item in stage.values()),
            "each stage must name a stage and role",
        )
    require(len({stage["name"] for stage in stages}) == len(stages), "duplicate stage")

    checks = profile["checks"]
    require(
        isinstance(checks, list) and checks and all(
            isinstance(argv, list) and argv and all(plain_text(arg) for arg in argv)
            for argv in checks
        ),
        "checks must contain process argument arrays",
    )
    adapters = profile["adapters"]
    require(
        isinstance(adapters, dict) and adapters.keys() == {"intake", "executor"}
        and all(matches(IDENTIFIER, item) for item in adapters.values()),
        "adapters must name intake and executor",
    )
    permissions = profile["permissions"]
    require(
        isinstance(permissions, dict)
        and permissions.keys() == {"external_reads", "external_writes", "merge"}
        and all(type(value) is bool for value in permissions.values()),
        "permissions must declare external_reads, external_writes, and merge",
    )
    require(
        not permissions["merge"] or permissions["external_writes"],
        "merge requires external_writes",
    )
    credentials = profile["credential_refs"]
    require(
        isinstance(credentials, list)
        and all(matches(r"[A-Z][A-Z0-9_]*", name) for name in credentials)
        and len(set(credentials)) == len(credentials),
        "credential_refs must contain distinct environment variable names",
    )


def expected_remote(profile_path, profile):
    remote = profile["git_remote"]
    if profile["adapters"]["intake"] == "local":
        require(
            not any(profile["permissions"].values()) and not profile["credential_refs"],
            "local intake requires all external permissions disabled and no credentials",
        )
        bare_repo = profile_directory(profile_path, remote, "git_remote")
        require(
            git(bare_repo, "rev-parse", "--is-bare-repository") == ["true"],
            "local git_remote must be a bare repository",
        )
        return str(bare_repo)

    github = matches(GITHUB_REMOTE, remote)
    require(
        github and github["repository"] == profile["repository"],
        "git_remote must be a credential-free GitHub URL matching repository",
    )
    return remote


def inspect_profile(profile_path):
    profile_path = profile_path.resolve()
    profile = read_object(profile_path)
    validate_profile(profile)

    checkout = profile_directory(profile_path, profile["checkout"], "checkout")
    state_root = profile_directory(profile_path, profile["state_root"], "state_root")
    require(
        checkout != state_root and checkout not in state_root.parents
        and state_root not in checkout.parents,
        "checkout and state_root must be disjoint",
    )
    remote = expected_remote(profile_path, profile)
    validate_repository(checkout, remote, profile["base_branch"])
    owner_file = state_root / OWNER_FILE
    require(
        owner_file.is_file() and not owner_file.is_symlink(),
        f"state_root requires a regular {OWNER_FILE} ownership file",
    )
    owner = {key: profile[key] for key in ("project_id", "repository")}
    require(read_object(owner_file) == owner, "state_root belongs to a different project")
    return {
        **profile, "checkout": str(checkout), "git_remote": remote,
        "state_root": str(state_root),
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    inspect = commands.add_parser("inspect")
    inspect.add_argument("--project", type=Path, required=True)
    args = parser.parse_args()
    try:
        profile = inspect_profile(args.project)
    except (ProfileError, OSError, RuntimeError) as error:
        parser.exit(2, f"factory: {error}\n")
    print(json.dumps(profile, indent=2, sort_keys=True))


if __name__ == "__main__":
    main()
