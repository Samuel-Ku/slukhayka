"""Один читач PR (#1970): поле й власник/назва додаються в одному місці.

Що піниться: `pr-snapshot`, `factory/status` і `pr_queue` беруть той самий
`fetch_prs`, тож нове поле перевірки з'являється тут, а не в трьох місцях.
Головна межа, названа прямо: відмова `gh` — це `GithubUnavailable`, а не
порожній список; власник і назва — з `git remote get-url origin`, бо `--repo .`
`gh` відкидає (`expected the "[HOST/]OWNER/REPO" format`).
"""

import json
import os
import subprocess
import sys
import tempfile
import textwrap
import unittest
import unittest.mock
from pathlib import Path


REPO_ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import pr_facts  # noqa: E402


# Підставний `gh`: читає файл поруч із собою і пише свій argv у `argv.txt`.
# Одна вбудована програма — так само, як `pr-snapshot` у наборі.
FAKE_GH = """#!/bin/sh
# pr_facts fake gh
here=$(dirname "$0")
printf '%s\\n' "$@" > "$here/argv.txt"
cat "$here/pulls.json"
"""


def pull(number=1):
    return {"number": number, "headRefName": "agent/x", "mergeable": "MERGEABLE"}


class Fixture(unittest.TestCase):
    def setUp(self):
        # Pre-commit хук може експортувати GIT_DIR/GIT_WORK_TREE; тимчасовий
        # клон у RepoTest інакше читає чужий репозиторій (той самий прийом,
        # що й clean_git_env у test_pr_snapshot).
        clean = {key: value for key, value in os.environ.items()
                 if not key.startswith("GIT_")}
        patcher = unittest.mock.patch.dict(os.environ, clean, clear=True)
        patcher.start()
        self.addCleanup(patcher.stop)
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.root = Path(self.directory.name)

    def fake_gh(self, payload):
        path = self.root / "fake-gh"
        path.write_text(FAKE_GH, encoding="utf-8")
        path.chmod(0o755)
        (self.root / "pulls.json").write_text(json.dumps(payload), encoding="utf-8")
        return str(path)

    def written(self):
        return self.root / "fixture.json"

    def fixture(self, payload):
        self.written().write_text(json.dumps(payload), encoding="utf-8")
        return str(self.written())

    def checkout(self, url):
        """Тимчасова тека з `origin`: `repo_slug` читає його, а не цей репозиторій."""
        work = Path(tempfile.mkdtemp(dir=self.root))
        subprocess.run(["git", "init", "-q"], cwd=work, check=True)
        subprocess.run(["git", "remote", "add", "origin", url], cwd=work, check=True)
        return work


class FetchTest(Fixture):
    def test_a_fixture_list_is_the_pulls_and_not_truncated(self):
        pulls, comments, truncated = pr_facts.fetch_prs(
            "o/r", fixture=self.fixture([pull(1), pull(2)]))
        self.assertEqual([1, 2], [one["number"] for one in pulls])
        self.assertEqual({}, comments)
        self.assertFalse(truncated)

    def test_a_full_page_is_named_truncated(self):
        pulls, _comments, truncated = pr_facts.fetch_prs(
            "o/r", fixture=self.fixture([pull(n) for n in range(pr_facts.PR_LIMIT)]))
        self.assertEqual(pr_facts.PR_LIMIT, len(pulls))
        self.assertTrue(truncated, "повна сторінка — це «список може бути обрізаний»")

    def test_a_fixture_dict_keeps_its_comments_and_truncation(self):
        payload = {"pulls": [pull(7)], "comments": {"1242": "claimed"}, "truncated": True}
        pulls, comments, truncated = pr_facts.fetch_prs(
            "o/r", fixture=self.fixture(payload))
        self.assertEqual(7, pulls[0]["number"])
        self.assertEqual({"1242": "claimed"}, comments)
        self.assertTrue(truncated)

    def test_a_refusal_is_unavailable_not_an_empty_list(self):
        """Порожній список — це «PR немає»; відмова `gh` — невідомість."""
        with self.assertRaises(pr_facts.GithubUnavailable):
            pr_facts.fetch_prs("o/r", gh="/nonexistent/gh")

    def test_one_field_list_names_the_field_every_reader_matches(self):
        fields = pr_facts.FIELDS.split(",")
        self.assertIn("headRefName", fields)
        self.assertIn("mergeable", fields)
        # Авто-злиття (#2005) вибирає найстаршого за createdAt і бачить
        # BLOCKED без другого запиту — поля піняться тут, одним списком.
        self.assertIn("createdAt", fields)
        self.assertIn("mergeStateStatus", fields)


class RepoTest(Fixture):
    def test_ssh_and_https_remotes_give_the_same_owner_and_name(self):
        self.assertEqual("Owner/Name", pr_facts.repo_slug(
            self.checkout("git@github.com:Owner/Name.git")))
        other = self.checkout("https://github.com/Owner/Name.git")
        self.assertEqual("Owner/Name", pr_facts.repo_slug(other))

    def test_a_remote_that_is_not_github_is_unavailable(self):
        with self.assertRaises(pr_facts.GithubUnavailable):
            pr_facts.repo_slug(self.checkout("https://example.com/Owner/Name.git"))

    def test_without_an_origin_it_is_unavailable(self):
        work = self.root / "empty"
        work.mkdir()
        subprocess.run(["git", "init", "-q"], cwd=work, check=True)
        with self.assertRaises(pr_facts.GithubUnavailable):
            pr_facts.repo_slug(work)

    def test_without_a_repo_the_slug_is_read_from_the_checkout(self):
        """`--repo .` `gh` відкидає, тож без `repo` читається `origin`, а не тека."""
        work = self.checkout("git@github.com:Owner/Name.git")
        gh = self.fake_gh([pull(3)])
        pulls, _comments, _truncated = pr_facts.fetch_prs(gh=gh, root=work)
        self.assertEqual([3], [one["number"] for one in pulls])
        self.assertIn("Owner/Name", (self.root / "argv.txt").read_text(encoding="utf-8"))


class ReaderTest(unittest.TestCase):
    def test_the_readers_do_not_ask_gh_for_the_pull_list_themselves(self):
        """Нове поле перевірки — в одному місці: читачі не мають свого `pr list`."""
        for name in ("pr-snapshot.py", "factory/status.py"):
            source = (REPO_ROOT / "scripts" / name).read_text(encoding="utf-8")
            self.assertNotIn('"pr", "list"', source, name)
            self.assertIn("fetch_prs", source, name)


if __name__ == "__main__":
    unittest.main()
