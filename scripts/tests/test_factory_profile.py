import json
import os
from pathlib import Path
import sqlite3
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch


SCRIPTS = Path(__file__).resolve().parents[1]
SCRIPT = SCRIPTS / "factory_profile.py"
EXAMPLE = SCRIPTS / "factory-project.example.json"


class FactoryProfileTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name).resolve()
        # Git URL rewrites in the runner's user config are not fixture data.
        environment = patch.dict(os.environ, {
            **{k: v for k, v in os.environ.items() if not k.startswith("GIT_")},
            "HOME": str(self.root / "home"),
            "XDG_CONFIG_HOME": str(self.root / "config"),
        }, clear=True)
        environment.start()
        self.addCleanup(environment.stop)

    def git(self, checkout, *args):
        subprocess.run(["git", "-C", str(checkout), *args], capture_output=True, check=True)

    def installation(self, name):
        home = self.root / name
        home.mkdir()
        checkout = home / "checkout"
        state = home / "state"
        state.mkdir()
        self.git(home, "init", "--bare", "origin.git")
        self.git(home, "init", "checkout")
        self.git(checkout, "remote", "add", "origin", str(home / "origin.git"))

        profile = json.loads(EXAMPLE.read_text())
        profile.update(project_id=name, repository=f"example/{name}")
        marker = {key: profile[key] for key in ("project_id", "repository")}
        (state / ".factory-project.json").write_text(json.dumps(marker))

        # Public synthetic rows, with deliberately colliding issue and PR numbers.
        with sqlite3.connect(state / "fixture.sqlite") as db:
            db.execute("CREATE TABLE task (source_key TEXT, issue INTEGER, pr INTEGER, title TEXT)")
            db.execute("INSERT INTO task VALUES ('local:17', 17, 18, ?)", (name,))
        (state / "reservation-17").write_text(name)
        (checkout / "result-18.txt").write_text(name)
        return home, profile

    def inspect(self, home, profile):
        path = home / "profile.json"
        path.write_text(json.dumps(profile))
        return subprocess.run(
            [sys.executable, str(SCRIPT), "inspect", "--project", str(path)],
            capture_output=True, text=True, check=False,
        )

    def assert_rejected(self, home, profile, error):
        result = self.inspect(home, profile)
        self.assertEqual(result.returncode, 2, result.stderr)
        self.assertEqual(result.stdout, "")
        self.assertIn(error, result.stderr)

    def test_two_installations_are_read_only(self):
        installations = [self.installation(name) for name in ("first", "second")]
        def snapshot(home):
            return {path: path.read_bytes() for path in home.rglob("*")
                    if path.is_file() and path.name != "profile.json"}
        before = {home: snapshot(home) for home, _ in installations}
        for home, profile in installations:
            result = self.inspect(home, profile)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertEqual(self.inspect(home, profile).stdout, result.stdout)
            self.assertEqual(
                json.loads(result.stdout),
                {**profile, "checkout": str(home / "checkout"),
                 "state_root": str(home / "state"), "git_remote": str(home / "origin.git")},
            )
        self.assertEqual({home: snapshot(home) for home, _ in installations}, before)

    def test_duplicate_fields_and_symlinked_ownership_are_rejected(self):
        home, profile = self.installation("first")
        path = home / "profile.json"
        path.write_text(json.dumps(profile)[:-1] + ', "schema_version": 1}')
        result = subprocess.run(
            [sys.executable, str(SCRIPT), "inspect", "--project", str(path)],
            capture_output=True, text=True,
        )
        self.assertEqual(result.returncode, 2)
        owner = home / "state" / ".factory-project.json"
        saved = home / "owner.json"
        owner.rename(saved)
        owner.symlink_to(saved)
        self.assert_rejected(home, profile, "ownership file")

    def test_remote_substitution_is_rejected(self):
        first, profile = self.installation("first")
        second, _ = self.installation("second")
        self.git(first / "checkout", "remote", "set-url", "origin", str(second / "origin.git"))
        self.assert_rejected(first, profile, "configured Git remote")

    def test_separate_push_destination_is_rejected(self):
        first, profile = self.installation("first")
        second, _ = self.installation("second")
        self.git(first / "checkout", "remote", "set-url", "--push", "origin", str(second / "origin.git"))
        self.assert_rejected(first, profile, "configured Git remote")

    def test_local_url_rewrite_is_rejected(self):
        home, profile = self.installation("rewrite")
        profile.update(
            repository="Samuel-Ku/slukhayka",
            git_remote="https://github.com/Samuel-Ku/slukhayka.git",
            adapters={"intake": "github", "executor": "dsh"},
            credential_refs=["FACTORY_GITHUB_READ_TOKEN"],
        )
        self.git(home / "checkout", "remote", "set-url", "origin", profile["git_remote"])
        self.git(home / "checkout", "config", "url.ssh://git@github.com/.insteadOf",
                 "https://github.com/")
        self.assert_rejected(home, profile, "configured Git remote")

    def test_shared_state_through_alias_is_rejected(self):
        first, profile = self.installation("first")
        second, _ = self.installation("second")
        (first / "state-alias").symlink_to(second / "state", target_is_directory=True)
        self.assert_rejected(first, {**profile, "state_root": "state-alias"}, "different project")

    def test_unowned_state_is_rejected_without_claiming_it(self):
        home, profile = self.installation("first")
        owner = home / "state" / ".factory-project.json"
        owner.unlink()
        self.assert_rejected(home, profile, "ownership file")
        self.assertFalse(owner.exists())

    def test_missing_field_and_unknown_version_are_rejected(self):
        home, profile = self.installation("first")
        self.assert_rejected(home, {**profile, "schema_version": 2}, "schema_version")
        del profile["credential_refs"]
        self.assert_rejected(home, profile, "missing or unknown fields")

    def test_local_intake_refuses_external_permissions(self):
        home, profile = self.installation("first")
        profile["permissions"]["external_writes"] = True
        self.assert_rejected(home, profile, "external permissions disabled")

    def test_project_github_url_is_checked_without_contacting_github(self):
        home, profile = self.installation("slukhayka")
        profile.update(
            repository="Samuel-Ku/slukhayka",
            git_remote="https://github.com/Samuel-Ku/slukhayka.git",
            adapters={"intake": "github", "executor": "dsh"},
            credential_refs=["FACTORY_GITHUB_READ_TOKEN"],
        )
        self.git(home / "checkout", "remote", "set-url", "origin", profile["git_remote"])
        (home / "state" / ".factory-project.json").write_text(json.dumps({
            "project_id": profile["project_id"], "repository": profile["repository"],
        }))
        result = self.inspect(home, profile)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(json.loads(result.stdout)["git_remote"], profile["git_remote"])
        profile["git_remote"] = "https://example.test/Samuel-Ku/slukhayka.git"
        self.assert_rejected(home, profile, "credential-free GitHub URL")


if __name__ == "__main__":
    unittest.main()
