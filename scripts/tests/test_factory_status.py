"""Стан фабрики одним читанням (#1970).

Що піниться: одне читання дає те, що досі коштувало шести — PR, перевірки,
перший рядок кожного червоного, QA-звіт і порядок гілок. Мережі немає: `git`,
`gh run view --job` і `pr_facts.fetch_prs` підставляються (логу в наборі не
читають). Список PR читається через `pr_facts.fetch_prs`, а не власним
`gh pr list`: поле, яке додають, додають в одному місці, а не в трьох.

Головна межа, названа прямо: відмова `gh` не робить QA-звіт і порядок гілок
невідомими. До цього раннього `return` половина стану зникала разом із мережею.
"""

import contextlib
import importlib.util
import json
import unittest
import unittest.mock
from pathlib import Path
import tempfile


REPO_ROOT = Path(__file__).resolve().parents[2]
SCRIPT = REPO_ROOT / "scripts" / "factory" / "status.py"

spec = importlib.util.spec_from_file_location("factory_status", SCRIPT)
status = importlib.util.module_from_spec(spec)
spec.loader.exec_module(status)


RED = "FAILURE"
PULL = {
    "number": 1970,
    "title": "fix(factory)",
    "baseRefName": "main",
    "headRefOid": "94b62b9c" + "0" * 32,
    "mergeable": "BLOCKED",
    "reviewDecision": "",
    "statusCheckRollup": [
        {"__typename": "CheckRun", "name": "Script unit tests", "conclusion": RED,
         "detailsUrl": "https://github.com/o/r/actions/runs/1/job/145854551502"},
        {"__typename": "CheckRun", "name": "Signed smoke APK", "conclusion": "SKIPPED",
         "detailsUrl": ""},
        {"__typename": "CheckRun", "name": "Web check", "conclusion": "SUCCESS",
         "detailsUrl": ""},
        {"__typename": "CheckRun", "name": "Review gate", "conclusion": RED,
         "detailsUrl": "https://github.com/o/r/actions/runs/1/job/77"},
    ],
}

Branches = {
    "refs/heads/main": "",
    "refs/heads/agent/factory-sync": "",
}
Remote = {"refs/remotes/origin/main": "", "refs/remotes/origin/agent/factory-sync": ""}


class Fixture(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.root = Path(self.directory.name)
        (self.root / "docs" / "qa" / "2026-12-05-manual-qa").mkdir(parents=True)
        (self.root / "docs" / "qa" / "2026-12-05-manual-qa" / "report.md").write_text(
            "# звіт\n", encoding="utf-8")
        (self.root / "docs" / "qa" / "2026-12-05-manual-qa" / "bugs.json").write_text(
            json.dumps({"bugs": [{"id": "a"}, {"id": "b"}, {"id": "c"}]}), encoding="utf-8")

    def fake_git(self, root, *args):
        commands = {
            ("rev-parse", "--abbrev-ref", "HEAD"): "agent/factory-sync\n",
            ("rev-parse", "HEAD"): PULL["headRefOid"] + "\n",
            ("rev-list", "--left-right", "--count", "origin/main...HEAD"): "0\t11\n",
            ("for-each-ref", "--format=%(refname)", "refs/heads"):
                "\n".join(Branches) + "\n",
            ("for-each-ref", "--format=%(refname)", "refs/remotes/origin"):
                "\n".join(Remote) + "\n",
            ("worktree", "list", "--porcelain"):
                "worktree /a\nHEAD 1\n\nworktree /b\nHEAD 2\n\nworktree /c\nHEAD 3\n",
        }
        if args not in commands:
            raise status.StatusError("git %s: не підставлено" % " ".join(args))
        return commands[args]

    def fake_fetch(self, pulls=None):
        """`pr_facts.fetch_prs`: (pulls, коментарі з фікстури, обрізано)."""
        def fetch(repo=None, gh="gh", fixture=None, root=None):
            return ([PULL] if pulls is None else pulls), {}, False
        return fetch

    def fake_gh(self, root, *args):
        if args[:2] == ("run", "view"):
            return ("##[group]Run python3 -m unittest\n"
                    "FAIL: test_doc_numbers.RepositoryTest"
                    ".test_the_enrolled_prices_are_the_recorded_measurement "
                    "(test_doc_numbers.RepositoryTest)\n"
                    "AssertionError: 'мутацій не має' not found\n")
        raise status.StatusError("gh %s: не підставлено" % " ".join(args))


class StatusTest(Fixture):
    def report(self, logs=1, gh=None, fetch=None):
        """Один стан: `git`, `gh` і читач PR підставлені — як `branch_hygiene`."""
        with contextlib.ExitStack() as stack:
            stack.enter_context(unittest.mock.patch.object(status, "git", self.fake_git))
            stack.enter_context(unittest.mock.patch.object(status, "gh", gh or self.fake_gh))
            stack.enter_context(unittest.mock.patch.object(status.pr_facts, "fetch_prs",
                                                          fetch or self.fake_fetch()))
            return status.status(self.root, logs=logs)

    def test_red_checks_without_jobs_survive_the_log_budget(self):
        checks = [{"context": "external", "state": "FAILURE"}] + [
            {"name": state, "conclusion": state}
            for state in ("TIMED_OUT", "ACTION_REQUIRED", "STARTUP_FAILURE", "STALE")]
        gh = unittest.mock.Mock()
        report = self.report(logs=8, gh=gh, fetch=self.fake_fetch([dict(PULL, statusCheckRollup=checks)]))
        self.assertEqual([status.check_line(c) for c in checks],
                         [r["line"] for r in report["checks"]["red"]])
        gh.assert_not_called()

    def test_one_read_names_the_pull_and_its_head(self):
        report = self.report()
        self.assertEqual(1970, report["pull"]["number"])
        self.assertEqual("main", report["pull"]["base"])
        self.assertEqual("BLOCKED", report["pull"]["mergeable"])
        self.assertEqual("позаду 0, попереду 11", report["behind"])

    def test_every_red_is_named_with_its_first_failing_test(self):
        report = self.report()
        red = report["checks"]["red"]
        self.assertEqual(2, len(red))
        self.assertIn("Script unit tests", red[0]["line"])
        self.assertIn("job 145854551502", red[0]["line"])
        self.assertTrue(red[0]["first"].startswith("FAIL: test_doc_numbers"), red[0]["first"])
        self.assertEqual("", red[1]["first"], "лог другого червоного не читався — і це названо")

    def test_green_and_skipped_are_counted_once_each(self):
        report = self.report()
        self.assertEqual(1, report["checks"]["green"])
        self.assertEqual(1, report["checks"]["skipped"])

    def test_the_three_branch_counts_come_from_one_call(self):
        self.assertEqual({"local": 2, "worktrees": 3, "origin": 2},
                         self.report()["branches"])

    def test_the_qa_report_names_the_newest_and_counts_its_bugs(self):
        self.assertEqual({"report": "docs/qa/2026-12-05-manual-qa/report.md", "bugs": 3},
                         self.report()["qa"])

    def test_a_gh_refusal_leaves_the_qa_report_and_branches_known(self):
        """Ранній `return` на відмові `gh` з'їдав половину стану — і це була вада."""
        def failing(repo=None, gh="gh", fixture=None, root=None):
            raise status.pr_facts.GithubUnavailable("check your internet connection")
        report = self.report(fetch=failing)
        self.assertIsNone(report["pull"])
        self.assertEqual(1, len(report["unknown"]))
        self.assertIn("internet connection", report["unknown"][0])
        self.assertEqual({"local": 2, "worktrees": 3, "origin": 2}, report["branches"])
        self.assertEqual(3, report["qa"]["bugs"])

    def test_a_branch_without_a_pull_is_named_not_guessed(self):
        report = self.report(fetch=self.fake_fetch(pulls=[]))
        self.assertIsNone(report["pull"])
        self.assertIn("немає", report["unknown"][0])

    def test_the_pull_list_is_read_through_one_door(self):
        """`status` не питає `gh pr list` сам: список PR — у `pr_facts`."""
        source = SCRIPT.read_text(encoding="utf-8")
        self.assertNotIn('"pr", "list"', source)
        self.assertIn("pr_facts.fetch_prs", source)

    def test_no_logs_reads_no_log(self):
        """`--no-logs` — це швидкий стан: жодного `gh run view`, і це названо."""
        def gh_without_logs(root, *args):
            if args[:2] == ("run", "view"):
                raise AssertionError("лог читати не мали: %s" % (args,))
            return self.fake_gh(root, *args)
        report = self.report(logs=0, gh=gh_without_logs)
        self.assertEqual(2, len(report["checks"]["red"]))
        self.assertEqual(["", ""], [one["first"] for one in report["checks"]["red"]])


class RenderTest(Fixture):
    def test_the_lines_name_the_pr_the_reds_and_the_counts(self):
        with contextlib.ExitStack() as stack:
            stack.enter_context(unittest.mock.patch.object(status, "git", self.fake_git))
            stack.enter_context(unittest.mock.patch.object(status, "gh", self.fake_gh))
            stack.enter_context(unittest.mock.patch.object(status.pr_facts, "fetch_prs",
                                                          self.fake_fetch()))
            report = status.status(self.root, logs=1)
        text = status.render(report)
        self.assertIn("#1970  main <- agent/factory-sync", text)
        self.assertIn("1 зелено · 1 пропущено · 2 червоно", text)
        self.assertIn("docs/qa/2026-12-05-manual-qa/report.md · багів: 3", text)
        self.assertIn("2 локальних · 3 дерев · 2 в origin", text)

    def test_a_report_without_a_pull_says_so(self):
        with contextlib.ExitStack() as stack:
            stack.enter_context(unittest.mock.patch.object(status, "git", self.fake_git))
            stack.enter_context(unittest.mock.patch.object(status.pr_facts, "fetch_prs",
                                                          self.fake_fetch(pulls=[])))
            report = status.status(self.root, logs=0)
        self.assertIn("PR        —", status.render(report))


if __name__ == "__main__":
    unittest.main()
