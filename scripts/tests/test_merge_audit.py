"""Аудит злиття: гілка не має повторювати рядок, який `main` уже змінив (#1885).

Що тут піниться, і чому саме так:

  * знахідка — пара `−X +Y` з дифу, у якій різняться ЛИШЕ цифри і в якій `Y` є в
    ІСТОРІЇ бази (`git log -S`). Саме так виглядав живий випадок PR #1970:
    `main` перемірив якір на 149, а гілка принесла 144 зі старої копії файлу;
  * власне нове число гілки (якого історія `main` не знає) — не знахідка:
    інакше кожна зміна `versionCode` ставала б червоною;
  * рядок, переписаний разом із текстом, — не пара: аудит бачить лише цифри;
  * `git`, який відмовляє, — невідомість (код 2), а не «чисто».
"""

import contextlib
import importlib.util
import io
import json
import sys
import unittest
import unittest.mock
from pathlib import Path


REPO_ROOT = Path(__file__).resolve().parents[2]
SCRIPT = REPO_ROOT / "scripts" / "merge-audit.py"

spec = importlib.util.spec_from_file_location("merge_audit", SCRIPT)
merge_audit = importlib.util.module_from_spec(spec)
# `from __future__ import annotations` робить анотації рядками, а `dataclasses`
# розв'язує їх через `sys.modules` — модуль мусить бути там ДО `exec_module`.
sys.modules["merge_audit"] = merge_audit
spec.loader.exec_module(merge_audit)


DIFF = """diff --git a/scripts/guard_witnesses.py b/scripts/guard_witnesses.py
index 1111111..2222222 100644
--- a/scripts/guard_witnesses.py
+++ b/scripts/guard_witnesses.py
@@ -726,2 +726,2 @@ GUARDS = (
-                find="«будь-який збіг-дерево» — 149",
-                replace="«будь-який збіг-дерево» — 148",
+                find="«будь-який збіг-дерево» — 144",
+                replace="«будь-який збіг-дерево» — 145",
diff --git a/app/build.gradle.kts b/app/build.gradle.kts
index 3333333..4444444 100644
--- a/app/build.gradle.kts
+++ b/app/build.gradle.kts
@@ -30 +30 @@ android {
-    versionCode = 36
+    versionCode = 37
"""


class Fake:
    """Підставлений `git`: диф і історія `-S` — без репозиторію й без мережі."""

    def __init__(self, diff=DIFF,
                 history=('                find="«будь-який збіг-дерево» — 144",',),
                 failure=None):
        self.diff = diff
        self.history = tuple(history)
        self.failure = failure
        self.calls = []

    def __call__(self, root, *args):
        self.calls.append(args)
        if self.failure:
            raise merge_audit.AuditError(self.failure)
        if args[:2] == ("diff", "-U0"):
            return self.diff
        if args[:1] == ("log",):
            line = args[args.index("-S") + 1]
            return "001c31df\n" if line in self.history else ""
        raise AssertionError("не підставлено: %s" % (args,))


class AuditTest(unittest.TestCase):
    def audit(self, fake=None):
        """Аудит із підставленим `git` — тим самим способом, що `branch_hygiene`."""
        with unittest.mock.patch.object(merge_audit, "git", fake or Fake()):
            return merge_audit.audit(Path("."), "origin/main")

    def test_a_line_the_base_moved_is_a_finding(self):
        findings = self.audit()
        self.assertEqual(1, len(findings), findings)
        self.assertEqual("scripts/guard_witnesses.py", findings[0].file)
        self.assertEqual(726, findings[0].line)
        self.assertEqual("149", merge_audit.numbers(findings[0].was))
        self.assertEqual("144", merge_audit.numbers(findings[0].now))

    def test_a_branch_number_the_base_never_had_is_no_finding(self):
        """`versionCode 36 → 37` — власна робота гілки, а не повтор минулого."""
        findings = self.audit()
        self.assertNotIn("app/build.gradle.kts", [one.file for one in findings])

    def test_a_line_rewritten_with_text_is_not_a_pair(self):
        """Рядок, переписаний разом із текстом, — не пара: аудит бачить лише цифри."""
        diff = (
            "diff --git a/scripts/guard_witnesses.py b/scripts/guard_witnesses.py\n"
            "--- a/scripts/guard_witnesses.py\n"
            "+++ b/scripts/guard_witnesses.py\n"
            "@@ -727 +727 @@ GUARDS = (\n"
            '-                find="«будь-який збіг-дерево» — 149",\n'
            '+                anchor="«будь-який збіг-дерево» — 144",\n'
        )
        self.assertEqual([], self.audit(Fake(diff=diff)))

    def test_the_history_is_asked_for_each_candidate_line_once(self):
        fake = Fake()
        self.audit(fake)
        asked = [args[args.index("-S") + 1] for args in fake.calls if args[:1] == ("log",)]
        self.assertEqual(3, len(asked), asked)
        self.assertEqual(3, len(set(asked)), "той самий рядок — один `git log -S`")

    def test_an_unreadable_base_is_an_unknown_not_clean(self):
        with self.assertRaises(merge_audit.AuditError):
            self.audit(Fake(failure="fatal: not a git repository"))


class MainTest(unittest.TestCase):
    def run_main(self, fake, *argv):
        out, err = io.StringIO(), io.StringIO()
        with contextlib.ExitStack() as stack:
            stack.enter_context(unittest.mock.patch.object(merge_audit, "git", fake))
            stack.enter_context(contextlib.redirect_stdout(out))
            stack.enter_context(contextlib.redirect_stderr(err))
            code = merge_audit.main([*argv])
        return code, out.getvalue(), err.getvalue()

    def test_a_finding_is_code_one_and_names_the_pair(self):
        code, out, _ = self.run_main(Fake())
        self.assertEqual(1, code)
        self.assertIn("1 знахідка(и)", out)
        self.assertIn("scripts/guard_witnesses.py:726", out)
        self.assertIn("main каже «149», гілка — «144»", out)

    def test_a_clean_tree_is_code_zero(self):
        code, out, _ = self.run_main(Fake(history=()))
        self.assertEqual(0, code)
        self.assertIn("0 знахідок", out)

    def test_json_names_the_pair(self):
        code, out, _ = self.run_main(Fake(), "--json")
        self.assertEqual(1, code)
        record = json.loads(out)["findings"][0]
        self.assertEqual({"file": "scripts/guard_witnesses.py", "line": 726,
                          "main": "149", "branch": "144"}, record)

    def test_an_unreadable_base_is_code_two(self):
        code, _, err = self.run_main(Fake(failure="fatal: not a git repository"))
        self.assertEqual(2, code)
        self.assertIn("базу не прочитати", err)

    def test_quiet_prints_nothing_but_keeps_the_code(self):
        code, out, _ = self.run_main(Fake(), "-q")
        self.assertEqual(1, code)
        self.assertEqual("", out)


if __name__ == "__main__":
    unittest.main()
