"""Одна копія, що не відстає: рішення, рядки й коди виходу.

`scripts/branch-sync.py` тримає `main` і чисті смуги на `origin/main`, а
поглинуте лишає `branch-hygiene.py`. Тут — його рішення (без жодного git), його
рядки й коди виходу; справжній git перевіряє окремий клас, і він пропускається
там, де git не може створити `.git` (пісочниця цього чату — саме такий випадок).

  * `PlanTest` — що зробити з фактами: чисті й позаду — fast-forward; брудне
    дерево пропускається; власні коміти на
    `main` — рішення людини, а на смузі — merge; немає бази — невідомість;
  * `CommandTest` — `plan --state`: коди 0/1/2 і те, що `--quiet` ховає лише
    зроблене, а не те, що лишилося людині;
  * `SyncTest` — справжній git: origin, клон, смуга, новий коміт в origin і
    підтягнута смуга. Пропускається без права створити `.git`.
"""

import importlib.util
import io
import json
import os
import subprocess
import sys
import tempfile
import unittest
from contextlib import redirect_stderr, redirect_stdout
from pathlib import Path
from unittest import mock

# Хук і CI можуть запускати ці тести з GIT_DIR/GIT_INDEX_FILE у оточенні. Тоді
# `git init` і `git commit` у тимчасових репозиторіях працюють зі СПРАВЖНІМ
# репозиторієм автора: перевірено — коміт «base» ліг у робочу гілку, а індекс
# замінився індексом фікстури. Дочірні git-процеси мусять бачити чисте оточення.
for _leaked in (
    "GIT_DIR", "GIT_WORK_TREE", "GIT_INDEX_FILE", "GIT_COMMON_DIR",
    "GIT_OBJECT_DIRECTORY", "GIT_ALTERNATE_OBJECT_DIRECTORIES", "GIT_PREFIX",
):
    os.environ.pop(_leaked, None)


SCRIPT = Path(__file__).resolve().parents[1] / "branch-sync.py"
SPEC = importlib.util.spec_from_file_location("branch_sync", SCRIPT)
sync = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(sync)


def facts(behind=0, ahead=0, branch="main", lanes=(), dirty=()):
    return {
        "root": "/repo",
        "branch": branch,
        "main": {"behind": behind, "ahead": ahead, "dirty": dirty},
        "lanes": [
            {
                "path": "/repo/.worktrees/%s" % name,
                "branch": name,
                "behind": lane_behind,
                "ahead": lane_ahead,
                "dirty": lane_dirty,
            }
            for name, lane_behind, lane_ahead, lane_dirty in lanes
        ],
    }


def kinds(actions):
    return [(action["kind"], action["target"]) for action in actions]


class PlanTest(unittest.TestCase):
    def test_a_copy_on_its_base_needs_nothing(self):
        self.assertEqual([], sync.plan(facts()))

    def test_dirty_main_blocks_advance_and_rebase(self):
        for ahead in (0, 1):
            state = facts(behind=62, ahead=ahead, dirty=[" M AGENTS.md"])
            self.assertEqual([("human", "main")], kinds(sync.plan(state, rebase_local=True)))

    def test_unknown_status_prevents_writes_and_survives_apply(self):
        state = facts(behind=1, dirty=None, lanes=[("a", 2, 1, None), ("b", 2, 0, None)])
        actions = sync.plan(state)
        self.assertEqual([("unknown", name) for name in ("main", "a", "b")], kinds(actions))
        self.assertEqual(2, sync.exit_code(sync.apply(actions)))
        self.assertEqual(2, sync.exit_code(sync.apply(sync.plan(facts(behind=None)))))

    def test_local_commits_are_rebased_only_when_asked(self):
        state = facts(behind=5, ahead=1)
        self.assertEqual([("human", "main")], kinds(sync.plan(state)))
        self.assertEqual(
            [("rebase", "main")], kinds(sync.plan(state, rebase_local=True))
        )

    def test_main_with_its_own_commits_is_a_humans_decision(self):
        actions = sync.plan(facts(behind=3, ahead=2))
        self.assertEqual([("human", "main")], kinds(actions))
        self.assertIn("власні", actions[0]["say"])

    def test_a_lane_behind_and_clean_is_a_fast_forward(self):
        self.assertEqual(
            [("advance", "t1-a")],
            kinds(sync.plan(facts(lanes=[("t1-a", 4, 0, [])]))),
        )

    def test_a_lane_with_its_own_commits_is_a_merge(self):
        self.assertEqual(
            [("merge", "t2-b")],
            kinds(sync.plan(facts(lanes=[("t2-b", 4, 3, [])]))),
        )

    def test_a_dirty_lane_is_named_and_skipped(self):
        actions = sync.plan(facts(lanes=[("t3-c", 4, 0, [" M app/Main.kt"])]))
        self.assertEqual([("human", "t3-c")], kinds(actions))
        self.assertIn("брудне", actions[0]["say"])

    def test_a_lane_without_the_base_is_unknown(self):
        self.assertEqual(
            [("unknown", "t4-d")],
            kinds(sync.plan(facts(lanes=[("t4-d", None, None, None)]))),
        )

    def test_the_root_off_main_is_named(self):
        self.assertEqual(
            [("human", "main")],
            kinds(sync.plan(facts(behind=4, branch="t9-x"))),
        )

    def test_a_missing_base_is_unknown(self):
        self.assertEqual(
            [("unknown", "main")],
            kinds(sync.plan(facts(behind=None, ahead=None))),
        )


class CommandTest(unittest.TestCase):
    def run_plan(self, state, *args):
        with tempfile.TemporaryDirectory() as temporary:
            path = Path(temporary, "state.json")
            path.write_text(json.dumps(state), encoding="utf-8")
            out, err = io.StringIO(), io.StringIO()
            with redirect_stdout(out), redirect_stderr(err):
                code = sync.main(["plan", "--state", str(path), *args])
        return code, out.getvalue(), err.getvalue()

    def test_sync_rejects_saved_state_before_reading_it(self):
        with redirect_stderr(io.StringIO()), self.assertRaises(SystemExit) as error:
            sync.main(["sync", "--state", "unread.json"])
        self.assertEqual(2, error.exception.code)

    def test_main_only_never_plans_or_runs_pruning(self):
        state = facts(lanes=[("lane", 1, 0, [])])
        self.assertNotIn("local --apply", self.run_plan(state, "--main-only")[1])
        with mock.patch.object(sync, "collect", return_value=state), \
                mock.patch.object(sync, "prune") as prune, redirect_stdout(io.StringIO()):
            self.assertEqual(0, sync.main(["sync", "--main-only", "--no-fetch"]))
            prune.assert_not_called()

    def test_a_converged_copy_is_green(self):
        code, out, err = self.run_plan(facts())
        self.assertEqual(0, code, err)
        self.assertIn("підсумок", out)

    def test_a_dirty_lane_is_a_human_verdict(self):
        code, out, _ = self.run_plan(facts(lanes=[("t3-c", 4, 0, [" M app/Main.kt"])]))
        self.assertEqual(1, code)
        self.assertIn("t3-c", out)

    def test_a_missing_base_is_an_unknown(self):
        code, out, _ = self.run_plan(facts(behind=None, ahead=None))
        self.assertEqual(2, code)
        self.assertIn("origin/main", out)

    def test_quiet_prints_only_what_a_human_decides(self):
        state = facts(behind=5, lanes=[("t1-a", 2, 0, []), ("t2-b", 3, 0, [" M x"])])
        code, out, _ = self.run_plan(state, "--quiet")
        self.assertEqual(1, code)
        self.assertNotIn("t1-a", out)
        self.assertIn("t2-b", out)

    def test_local_rebase_is_asked_for_by_flag(self):
        code, out, _ = self.run_plan(facts(behind=5, ahead=1), "--rebase-local")
        self.assertEqual(0, code)
        self.assertIn("rebase", out)


def git_can_init():
    with tempfile.TemporaryDirectory() as temporary:
        attempt = subprocess.run(
            ["git", "init", "-q", temporary], capture_output=True
        )
        return attempt.returncode == 0


def run(*arguments, cwd=None):
    return subprocess.run(
        ["git", *arguments], cwd=cwd, text=True, capture_output=True, check=True
    )


@unittest.skipUnless(git_can_init(), "git не може створити .git у цьому середовищі")
class SyncTest(unittest.TestCase):
    """Справжній git: origin, клон і смуга, яка відстала."""

    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        base = Path(self.temporary.name)
        self.origin = base / "origin"
        self.clone = base / "clone"
        run("init", "-q", "-b", "main", self.origin)
        run("config", "user.email", "t@example.com", cwd=self.origin)
        run("config", "user.name", "t", cwd=self.origin)
        (self.origin / "README.md").write_text("перший\n", encoding="utf-8")
        run("add", "README.md", cwd=self.origin)
        run("commit", "-q", "-m", "перший", cwd=self.origin)
        run("clone", "-q", str(self.origin), str(self.clone))
        run("config", "user.email", "t@example.com", cwd=self.clone)
        run("config", "user.name", "t", cwd=self.clone)
        run("branch", "t1-a", cwd=self.clone)
        self.lane = self.clone / ".worktrees" / "lane"
        run("worktree", "add", "-q", str(self.lane), "t1-a", cwd=self.clone)
        (self.origin / "README.md").write_text("другий\n", encoding="utf-8")
        run("commit", "-q", "-am", "другий", cwd=self.origin)

    def sync_here(self, *arguments):
        out, err = io.StringIO(), io.StringIO()
        with redirect_stdout(out), redirect_stderr(err):
            code = sync.main(["sync", "--root", str(self.clone), "--no-prune", *arguments])
        return code, out.getvalue(), err.getvalue()

    def test_conflict_aborts_only_our_rebase(self):
        (self.clone / "README.md").write_text("local", encoding="utf-8")
        run("commit", "-qam", "local", cwd=self.clone)
        run("fetch", "origin", cwd=self.clone)
        action = {"kind": "rebase", "path": str(self.clone)}
        self.assertEqual("failed", sync.apply([action])[0]["result"])
        self.assertEqual("local", (self.clone / "README.md").read_text())
        conflict = subprocess.run(["git", "rebase", "origin/main"], cwd=self.clone,
                                  capture_output=True)
        self.assertNotEqual(0, conflict.returncode)
        self.assertEqual("failed", sync.apply([action])[0]["result"])
        self.assertIn("<<<<<<<", (self.clone / "README.md").read_text())

    def test_a_clean_lane_is_fast_forwarded(self):
        code, out, err = self.sync_here()
        self.assertEqual(0, code, out + err)
        self.assertIn("t1-a", out)
        self.assertIn("другий", (self.lane / "README.md").read_text(encoding="utf-8"))

    def test_a_second_run_has_nothing_to_do(self):
        self.sync_here()
        code, out, err = self.sync_here()
        self.assertEqual(0, code, out + err)
        self.assertNotIn("t1-a:", out)

    def test_a_dirty_lane_is_left_alone(self):
        (self.lane / "README.md").write_text("своє\n", encoding="utf-8")
        code, out, _ = self.sync_here()
        self.assertEqual(1, code)
        self.assertIn("брудне", out)
        self.assertEqual("своє\n", (self.lane / "README.md").read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()
