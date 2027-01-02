"""Тіньовий вибір JVM-тестів: доказ на підставному дереві й справжньому git.

Фікстура будує маленький репозиторій із десятьма тестовими класами (по одному
на шар/шард штатної матриці), справжніми base/head/merge-комітами й повним
набором `test-results-*` XML. Кожен тест змінює diff або XML і перевіряє, що
звіт не вгадує: повний fallback має причину, збій поза виборкою стає
`missed-failure`, а відсутній/неповний/неоднозначний доказ або зміна ревізії —
`unknown`, не зелений.
"""

import contextlib
import io
import json
import os
import shutil
import subprocess
import sys
import tempfile
import unittest
import unittest.mock
import zipfile
from pathlib import Path


REPO_ROOT = Path(__file__).resolve().parents[2]
MECHANISM = REPO_ROOT / "scripts" / "ci_test_selection_shadow.py"
sys.path.insert(0, str(MECHANISM.parent))

import ci_test_selection_shadow as shadow  # noqa: E402


FIXTURE_CLASSES = {
    "test-results-pure-jvm": ["example.player.SmartRewindTest"],
    "test-results-room-native-sdk35": ["example.db.Native35Test"],
    "test-results-room-native-sdk36": ["example.db.Native36ATest"],
    "test-results-room-native-sdk36-2": ["example.db.Native36BTest"],
    "test-results-room-native-default": ["example.db.NativeDefaultTest"],
    "test-results-room-robolectric-only": ["example.ui.NonNativeATest"],
    "test-results-room-robolectric-only-2": ["example.ui.NonNativeBTest"],
    "test-results-room-robolectric-only-3": ["example.ui.NonNativeCTest"],
    "test-results-room-robolectric-only-4": ["example.ui.NonNativeDTest"],
    "test-results-compose-roborazzi": ["example.snapshots.SnapshotTest"],
}

TEST_SOURCES = {
    "example/player/SmartRewindTest.kt": (
        "package example.player\nclass SmartRewindTest\n"
    ),
    "example/db/Native35Test.kt": (
        "package example.db\n"
        "import org.robolectric.RobolectricTestRunner\n"
        "import androidx.room.Room\n"
        "import org.robolectric.annotation.Config\n"
        "@Config(sdk = [35])\nclass Native35Test\n"
    ),
    "example/db/Native36ATest.kt": (
        "package example.db\n"
        "import org.robolectric.RobolectricTestRunner\n"
        "import androidx.room.Room\n"
        "import org.robolectric.annotation.Config\n"
        "@Config(sdk = [36])\nclass Native36ATest\n"
    ),
    "example/db/Native36BTest.kt": (
        "package example.db\n"
        "import org.robolectric.RobolectricTestRunner\n"
        "import androidx.room.Room\n"
        "import org.robolectric.annotation.Config\n"
        "@Config(sdk = [36])\nclass Native36BTest\n"
    ),
    "example/db/NativeDefaultTest.kt": (
        "package example.db\n"
        "import org.robolectric.RobolectricTestRunner\n"
        "import androidx.room.Room\nclass NativeDefaultTest\n"
    ),
    "example/ui/NonNativeATest.kt": (
        "package example.ui\nimport org.robolectric.RobolectricTestRunner\n"
        "class NonNativeATest\n"
    ),
    "example/ui/NonNativeBTest.kt": (
        "package example.ui\nimport org.robolectric.RobolectricTestRunner\n"
        "class NonNativeBTest\n"
    ),
    "example/ui/NonNativeCTest.kt": (
        "package example.ui\nimport org.robolectric.RobolectricTestRunner\n"
        "class NonNativeCTest\n"
    ),
    "example/ui/NonNativeDTest.kt": (
        "package example.ui\nimport org.robolectric.RobolectricTestRunner\n"
        "class NonNativeDTest\n"
    ),
    "example/snapshots/SnapshotTest.kt": (
        "package example.snapshots\n"
        "import com.github.takahirom.roborazzi.captureRoboImage\n"
        "class SnapshotTest\n"
    ),
}

BASE_FILES = {
    "app/src/main/java/example/player/SmartRewind.kt":
        "package example.player\nclass SmartRewind\n",
    "app/src/main/java/example/ui/Screen.kt":
        "package example.ui\nclass Screen\n",
    "app/src/main/java/example/db/Library.kt":
        "package example.db\nclass Library\n",
    "app/build.gradle.kts": "// gradle\n",
    ".github/workflows/ci.yml": "name: CI\n",
    "app/schemas/16.json": "{}\n",
    "app/src/test/resources/fixtures/sample.json": "{}\n",
    "web/src/worker/fixtures/sample.html": "<html></html>\n",
    "scripts/e5-assets.sh": "echo e5 assets\n",
    "scripts/e5-assets.sha256": "\n",
}


class ShadowFixture(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="shadow-selection-")
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name) / "tree"
        self.artifacts = Path(self.temp.name) / "artifacts"
        self.root.mkdir()
        clean = {key: value for key, value in os.environ.items() if not key.startswith("GIT_")}
        patcher = unittest.mock.patch.dict(os.environ, clean, clear=True)
        patcher.start()
        self.addCleanup(patcher.stop)
        for relative, content in {**BASE_FILES, **{
            f"app/src/test/java/{path}": body for path, body in TEST_SOURCES.items()
        }}.items():
            self.write(relative, content)
        self.git("init", "-q")
        self.git("add", "-A")
        self.git(
            "-c", "user.name=fixture", "-c", "user.email=fixture@example.invalid",
            "commit", "-qm", "base",
        )
        self.base = self.rev("HEAD")
        self.reset_artifacts()

    def write(self, relative: str, content: str) -> Path:
        path = self.root / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")
        return path

    def git(self, *arguments: str) -> str:
        result = subprocess.run(
            ["git", "-C", str(self.root), *arguments],
            capture_output=True, text=True, check=False,
        )
        self.assertEqual(0, result.returncode, result.stderr)
        return result.stdout.strip()

    def rev(self, revision: str) -> str:
        return self.git("rev-parse", revision)

    def make_case(
        self,
        changes: dict[str, str | None] | None = None,
        *,
        rename: tuple[str, str] | None = None,
        checkout: bool = True,
    ) -> tuple[str, str, str]:
        self.git("checkout", "-q", "--detach", self.base)
        for relative, content in (changes or {}).items():
            path = self.root / relative
            if content is None:
                path.unlink()
                continue
            self.write(relative, content)
        if rename is not None:
            old, new = rename
            target = self.root / new
            target.parent.mkdir(parents=True, exist_ok=True)
            self.git("mv", old, new)
        self.git("add", "-A")
        self.git(
            "-c", "user.name=fixture", "-c", "user.email=fixture@example.invalid",
            "commit", "-qm", "head",
        )
        head = self.rev("HEAD")
        tree = self.rev(f"{head}^{{tree}}")
        merge = self.git(
            "-c", "user.name=fixture", "-c", "user.email=fixture@example.invalid",
            "commit-tree", tree, "-p", self.base, "-p", head,
            "-m", f"Merge {head} into {self.base}",
        )
        if checkout:
            self.git("checkout", "-q", "--detach", merge)
        return self.base, head, merge

    def report(self, changes=None, *, rename=None, base=None, head=None, merge=None,
               artifacts=None, selector=None) -> dict:
        if merge is None:
            base, head, merge = self.make_case(changes, rename=rename)
        return shadow.build_report(
            root=self.root,
            artifacts_root=artifacts or self.artifacts,
            base_sha=base or self.base,
            head_sha=head or self.rev("HEAD"),
            merge_sha=merge,
            run_id=12345,
            run_attempt=1,
            selector=selector,
        )

    # -- JUnit fixture -----------------------------------------------------

    def xml_path(self, artifact: str, fqcn: str) -> Path:
        return self.artifacts / artifact / "testDebugUnitTest" / f"TEST-{fqcn}.xml"

    def write_xml(
        self,
        artifact: str,
        fqcn: str,
        *,
        tests: int | None = None,
        failures: int = 0,
        errors: int = 0,
        skipped: int = 0,
        suite_name: str | None = None,
        testcase_classname: str | None = None,
        test_names: list[str] | None = None,
        raw: str | None = None,
    ) -> Path:
        path = self.xml_path(artifact, fqcn)
        path.parent.mkdir(parents=True, exist_ok=True)
        if raw is not None:
            path.write_text(raw, encoding="utf-8")
            return path
        names = test_names if test_names is not None else ["works"]
        declared_tests = tests if tests is not None else len(names)
        cases = []
        for index, name in enumerate(names):
            classname = testcase_classname or fqcn
            marker = ""
            if index == 0 and failures:
                marker = '<failure message="boom" type="java.lang.AssertionError">boom</failure>'
            if index == 0 and errors:
                marker = '<error message="crash" type="java.lang.IllegalStateException">crash</error>'
            skip = "<skipped/>" if index < skipped else ""
            if marker:
                cases.append(
                    f'  <testcase name="{name}" classname="{classname}" time="0.1">'
                    f"{marker}</testcase>"
                )
            else:
                cases.append(
                    f'  <testcase name="{name}" classname="{classname}" time="0.1">'
                    f"{skip}</testcase>"
                )
        content = (
            '<?xml version="1.0" encoding="UTF-8"?>\n'
            f'<testsuite name="{suite_name or fqcn}" tests="{declared_tests}" '
            f'skipped="{skipped}" failures="{failures}" errors="{errors}">\n'
            + "\n".join(cases)
            + "\n</testsuite>\n"
        )
        path.write_text(content, encoding="utf-8")
        return path

    def reset_artifacts(self) -> None:
        if self.artifacts.exists():
            shutil.rmtree(self.artifacts)
        for artifact, classes in FIXTURE_CLASSES.items():
            (self.artifacts / artifact / "testDebugUnitTest").mkdir(parents=True)
            for fqcn in classes:
                self.write_xml(artifact, fqcn)

    def run_cli(self, arguments: list[str]) -> tuple[int, dict, str]:
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            code = shadow.main(arguments)
        return code, json.loads(out.getvalue()), err.getvalue()


class PlanAndFailureTest(ShadowFixture):
    def test_narrow_plan_outputs_classes_partitions_reason_and_build_time(self):
        changed = "app/src/main/java/example/player/SmartRewind.kt"
        report = self.report({changed: "package example.player\nclass SmartRewind {}\n"})
        plan = report["plan"]
        self.assertFalse(plan["fullSuite"])
        self.assertEqual(
            {"pure-jvm": ["example.player.SmartRewindTest"]}, plan["partitions"]
        )
        self.assertEqual(plan["partitions"], plan["effectivePartitions"])
        self.assertEqual(["example.player.SmartRewindTest"], plan["classes"])
        self.assertEqual([changed], plan["changedFiles"])
        self.assertGreaterEqual(plan["planBuildMs"], 0.0)
        self.assertEqual("matches", report["outcome"])
        self.assertFalse(report["issuesMergeVerdict"])
        self.assertEqual(10, len(report["evidence"]["expectedArtifacts"]))
        self.assertEqual(10, report["evidence"]["observedClasses"])

    def test_full_fallback_covers_gradle_ci_schema_shared_fixtures_and_unknown_path(self):
        cases = [
            ("app/build.gradle.kts", "shared infrastructure changed", None),
            (".github/workflows/ci.yml", "shared infrastructure changed", None),
            ("app/schemas/16.json", "shared infrastructure changed", None),
            ("app/src/test/resources/fixtures/sample.json",
             "shared infrastructure changed", None),
            ("web/src/worker/fixtures/sample.html",
             "shared infrastructure changed", ["web"]),
            ("scripts/e5-assets.sh", "shared infrastructure changed", ["script-tests"]),
            ("scripts/e5-assets.sha256", "shared infrastructure changed", ["script-tests"]),
            ("unknown/new-file.txt", "unmapped changed path", None),
        ]
        for path, reason, checks in cases:
            with self.subTest(path=path):
                change = "changed\n"
                report = self.report({path: change})
                plan = report["plan"]
                self.assertTrue(plan["fullSuite"], plan["reason"])
                self.assertEqual(reason, plan["reason"])
                self.assertEqual({}, plan["partitions"])
                self.assertEqual(10, len(plan["classes"]))
                if checks is not None:
                    self.assertEqual(checks, plan.get("checks"))
                self.assertEqual("matches", report["outcome"])

    def test_rename_keeps_both_paths_and_does_not_lose_old_android_module(self):
        old = "app/src/main/java/example/player/SmartRewind.kt"
        new = "docs/moved-rewind.txt"
        report = self.report(rename=(old, new))
        self.assertEqual(sorted([old, new]), sorted(report["plan"]["changedFiles"]))
        self.assertFalse(report["plan"]["fullSuite"])
        self.assertEqual(
            {"pure-jvm": ["example.player.SmartRewindTest"]},
            report["plan"]["partitions"],
        )

    def test_failure_inside_selection_is_not_missed(self):
        self.write_xml(
            "test-results-pure-jvm", "example.player.SmartRewindTest", failures=1
        )
        report = self.report({
            "app/src/main/java/example/player/SmartRewind.kt":
                "package example.player\nclass SmartRewind {}\n"
        })
        self.assertEqual("matches", report["outcome"])
        self.assertEqual(1, len(report["failures"]["inSelection"]))
        self.assertEqual([], report["failures"]["outsideSelection"])
        self.assertEqual("none", report["fastModeAction"])

    def test_failure_outside_selection_is_missed_failure_and_blocks_fast_mode(self):
        self.write_xml(
            "test-results-room-robolectric-only", "example.ui.NonNativeATest", failures=1
        )
        changed = "app/src/main/java/example/player/SmartRewind.kt"
        base, head, merge = self.make_case(
            {changed: "package example.player\nclass SmartRewind {}\n"}
        )
        arguments = [
            "report",
            "--root", str(self.root),
            "--artifacts", str(self.artifacts),
            "--base-sha", base,
            "--head-sha", head,
            "--merge-sha", merge,
            "--run-id", "77",
            "--run-attempt", "2",
        ]
        code, report, _ = self.run_cli(arguments)
        self.assertEqual(1, code)
        self.assertEqual("missed-failure", report["outcome"])
        self.assertEqual("block", report["fastModeAction"])
        self.assertEqual([], report["failures"]["inSelection"])
        outside = report["failures"]["outsideSelection"]
        self.assertEqual(
            [("example.ui.NonNativeATest", "works")],
            [(item["class"], item["test"]) for item in outside],
        )
        self.assertEqual({"id": 77, "attempt": 2}, report["run"])
        self.assertIn("outside selection", report["outcomeReasons"][0])


class EvidenceCompletenessTest(ShadowFixture):
    def assert_unknown(self, report: dict) -> None:
        self.assertEqual("unknown", report["outcome"])
        self.assertEqual("fallback-full", report["fastModeAction"])
        self.assertFalse(report["issuesMergeVerdict"])

    def test_missing_artifacts_and_missing_classes_are_unknown(self):
        shutil.rmtree(self.artifacts / "test-results-compose-roborazzi")
        report = self.report({"unknown/new.txt": "x\n"})
        self.assert_unknown(report)
        self.assertEqual(
            ["test-results-compose-roborazzi"],
            report["evidence"]["missingArtifacts"],
        )

        self.reset_artifacts()
        self.xml_path(
            "test-results-room-robolectric-only-4", "example.ui.NonNativeDTest"
        ).unlink()
        report = self.report({"unknown/new.txt": "x\n"})
        self.assert_unknown(report)
        self.assertIn("example.ui.NonNativeDTest", report["evidence"]["missingClasses"])
        self.assertTrue(report["evidence"]["incompleteXml"])

    def test_malformed_incomplete_and_zero_test_xml_are_unknown(self):
        cases = [
            ("malformed", lambda path: path.write_text("<not-xml", encoding="utf-8")),
            ("count-mismatch", lambda path: path.write_text(
                '<testsuite name="example.player.SmartRewindTest" tests="5" '
                'skipped="0" failures="0" errors="0">'
                '<testcase name="works" classname="example.player.SmartRewindTest"/>'
                "</testsuite>", encoding="utf-8")),
            ("zero-tests", lambda path: path.write_text(
                '<testsuite name="example.player.SmartRewindTest" tests="0" '
                'skipped="0" failures="0" errors="0"></testsuite>',
                encoding="utf-8")),
            ("failure-without-marker", lambda path: path.write_text(
                '<testsuite name="example.player.SmartRewindTest" tests="1" '
                'skipped="0" failures="1" errors="0">'
                '<testcase name="works" classname="example.player.SmartRewindTest"/>'
                "</testsuite>", encoding="utf-8")),
            ("marker-count-mismatch", lambda path: path.write_text(
                '<testsuite name="example.player.SmartRewindTest" tests="1" '
                'skipped="0" failures="0" errors="1">'
                '<testcase name="works" classname="example.player.SmartRewindTest">'
                '<failure message="boom"/></testcase>'
                "</testsuite>", encoding="utf-8")),
        ]
        for name, mutate in cases:
            with self.subTest(case=name):
                self.reset_artifacts()
                mutate(self.xml_path(
                    "test-results-pure-jvm", "example.player.SmartRewindTest"
                ))
                report = self.report({"unknown/new.txt": "x\n"})
                self.assert_unknown(report)
                self.assertTrue(
                    report["evidence"]["incompleteXml"],
                    report["evidence"]["incompleteXml"],
                )

    def test_ambiguous_names_are_unknown(self):
        # Дубль класу в чужій нозі / невідповідне ім'я suite / невідповідний
        # classname / дубль testcase / зайвий XML-шлях / чужий артефакт.
        cases = []
        def add_case(name, mutate):
            cases.append((name, mutate))

        add_case("duplicate-in-wrong-leg", lambda: shutil.copy(
            self.xml_path("test-results-pure-jvm", "example.player.SmartRewindTest"),
            self.xml_path("test-results-room-native-sdk35", "example.player.SmartRewindTest"),
        ))
        add_case("suite-name-mismatch", lambda: self.write_xml(
            "test-results-pure-jvm", "example.player.SmartRewindTest",
            suite_name="example.player.OtherTest",
        ))
        add_case("testcase-classname-mismatch", lambda: self.write_xml(
            "test-results-pure-jvm", "example.player.SmartRewindTest",
            testcase_classname="example.player.OtherTest",
        ))
        add_case("duplicate-testcase-name", lambda: self.write_xml(
            "test-results-pure-jvm", "example.player.SmartRewindTest",
            tests=2, test_names=["same", "same"],
        ))
        add_case("stray-xml-path", lambda: (
            self.artifacts / "test-results-pure-jvm" / "testDebugUnitTest" / "OTHER.xml"
        ).write_text("<testsuite/>", encoding="utf-8"))
        add_case("unexpected-artifact", lambda: (
            self.artifacts / "test-results-new-leg" / "testDebugUnitTest"
        ).mkdir(parents=True))
        add_case("unknown-class-xml", lambda: self.write_xml(
            "test-results-pure-jvm", "example.player.UnknownTest"
        ))
        for name, mutate in cases:
            with self.subTest(case=name):
                self.reset_artifacts()
                mutate()
                report = self.report({"unknown/new.txt": "x\n"})
                self.assert_unknown(report)
                self.assertTrue(
                    report["evidence"]["ambiguousNames"] or report["evidence"]["extraArtifacts"],
                    report["evidence"],
                )

    def test_revision_mismatch_is_unknown(self):
        changed = "app/src/main/java/example/player/SmartRewind.kt"
        base, head, merge = self.make_case(
            {changed: "package example.player\nclass SmartRewind {}\n"}
        )

        self.write(changed, "dirty\n")
        report = self.report(base=base, head=head, merge=merge)
        self.assert_unknown(report)
        self.assertTrue(report["evidence"]["revisionMismatch"])

        self.git("checkout", "--", changed)
        self.git("checkout", "-q", "--detach", head)
        report = self.report(base=base, head=head, merge=merge)
        self.assert_unknown(report)
        self.assertTrue(any("HEAD" in item for item in report["evidence"]["revisionMismatch"]))

        self.git("checkout", "-q", "--detach", merge)
        report = self.report(base=base, head=merge, merge=merge)
        self.assert_unknown(report)
        self.assertTrue(report["evidence"]["revisionMismatch"])

        report = self.report(base=base, head=head, merge=head)
        self.assert_unknown(report)
        self.assertTrue(report["evidence"]["revisionMismatch"])

    def test_cli_emits_unknown_with_exit_two_and_no_merge_verdict(self):
        shutil.rmtree(self.artifacts / "test-results-pure-jvm")
        base, head, merge = self.make_case({"unknown/new.txt": "x\n"})
        code, report, _ = self.run_cli([
            "report", "--root", str(self.root), "--artifacts", str(self.artifacts),
            "--base-sha", base, "--head-sha", head, "--merge-sha", merge,
            "--run-id", "9", "--run-attempt", "1",
        ])
        self.assertEqual(2, code)
        self.assertEqual("unknown", report["outcome"])
        self.assertFalse(report["issuesMergeVerdict"])
        self.assertEqual("fallback-full", report["fastModeAction"])

    def test_zip_artifacts_and_summary_output(self):
        changed = "app/src/main/java/example/player/SmartRewind.kt"
        base, head, merge = self.make_case(
            {changed: "package example.player\nclass SmartRewind {}\n"}
        )
        pure = self.artifacts / "test-results-pure-jvm"
        archive = self.artifacts / "test-results-pure-jvm.zip"
        with zipfile.ZipFile(archive, "w") as target:
            for path in pure.rglob("*"):
                if path.is_file():
                    target.write(path, path.relative_to(pure).as_posix())
        shutil.rmtree(pure)
        output = Path(self.temp.name) / "report.json"
        summary = Path(self.temp.name) / "summary.md"
        code, report, _ = self.run_cli([
            "report", "--root", str(self.root), "--artifacts", str(self.artifacts),
            "--base-sha", base, "--head-sha", head, "--merge-sha", merge,
            "--run-id", "10", "--run-attempt", "3",
            "--output", str(output), "--summary", str(summary),
        ])
        self.assertEqual(0, code)
        self.assertEqual("matches", report["outcome"])
        self.assertTrue(output.is_file())
        self.assertEqual(report, json.loads(output.read_text(encoding="utf-8")))
        summary_text = summary.read_text(encoding="utf-8")
        self.assertIn("не merge verdict", summary_text)
        self.assertIn("example.player.SmartRewindTest", summary_text)
        self.assertEqual(10, len(report["evidence"]["seenArtifacts"]))


class ResolveTest(unittest.TestCase):
    BASE = "a" * 40
    HEAD = "b" * 40
    MERGE = "c" * 40

    def merge_log(self, *, fetch_merge=None, head=None, base=None):
        fetch_merge = fetch_merge or self.MERGE
        head = head or self.HEAD
        base = base or self.BASE
        return (
            "2027-01-01T00:00:00Z [command]/usr/bin/git fetch origin "
            f"+{fetch_merge}:refs/remotes/pull/2349/merge\n"
            f"HEAD is now at {fetch_merge[:7]} Merge {head} into {base}\n"
        )

    def test_parse_merge_log_requires_one_exact_revision(self):
        parsed = shadow.parse_merge_log(self.merge_log())
        self.assertEqual(
            {
                "baseSha": self.BASE,
                "headSha": self.HEAD,
                "mergeSha": self.MERGE,
                "prNumber": 2349,
            },
            parsed,
        )
        ansi = f"\x1b[36;1m{self.merge_log()}\x1b[0m"
        self.assertEqual(parsed, shadow.parse_merge_log(ansi))
        for broken in (
            "",
            self.merge_log() + self.merge_log(),
            "fetch origin +" + "d" * 40 + ":refs/remotes/pull/1/merge\n"
            f"HEAD is now at {self.MERGE[:7]} Merge {self.HEAD} into {self.BASE}\n",
            f"HEAD is now at abcdef1 Merge {self.HEAD} into {self.BASE}\n",
        ):
            with self.subTest(log=broken[:40]):
                with self.assertRaises(shadow.ShadowError):
                    shadow.parse_merge_log(broken)

    def test_resolve_run_reads_api_and_skips_non_matrix_runs(self):
        run = {
            "event": "pull_request",
            "status": "completed",
            "run_attempt": 1,
            "head_sha": self.HEAD,
        }
        jobs = {"jobs": [{
            "name": "Pure JVM", "status": "completed", "conclusion": "success", "id": 42,
        }]}

        def fake_gh(gh, endpoint, raw=False):
            if endpoint.endswith("/attempts/1/jobs?per_page=100"):
                return jobs
            if endpoint.endswith("/jobs/42/logs"):
                self.assertTrue(raw)
                return self.merge_log()
            if endpoint.endswith("/actions/runs/123"):
                return run
            raise AssertionError(endpoint)

        with unittest.mock.patch.object(shadow, "_gh", side_effect=fake_gh):
            result = shadow.resolve_run(123, "Samuel-Ku/slukhayka")
        self.assertTrue(result.applicable)
        self.assertEqual((self.BASE, self.HEAD, self.MERGE),
                         (result.base_sha, result.head_sha, result.merge_sha))
        self.assertEqual(1, result.run_attempt)
        self.assertEqual(2349, result.pr_number)

        skipped = {"jobs": [{
            "name": "Pure JVM", "status": "completed", "conclusion": "skipped", "id": 42,
        }]}
        with unittest.mock.patch.object(shadow, "_gh", side_effect=lambda *a, **k: (
            skipped if a[1].endswith("/jobs?per_page=100") else run
        )):
            result = shadow.resolve_run(123, "Samuel-Ku/slukhayka")
        self.assertFalse(result.applicable)

        with unittest.mock.patch.object(shadow, "_gh", side_effect=lambda *a, **k: dict(
            run, event="push"
        )):
            result = shadow.resolve_run(123, "Samuel-Ku/slukhayka")
        self.assertFalse(result.applicable)
        self.assertIn("not pull_request", result.reason)

        with unittest.mock.patch.object(shadow, "_gh", return_value=dict(
            run, run_attempt=2
        )) as api:
            result = shadow.resolve_run(123, "Samuel-Ku/slukhayka")
        self.assertFalse(result.applicable)
        self.assertEqual(2, result.run_attempt)
        self.assertIn("cannot identify the attempt", result.reason)
        self.assertEqual(1, api.call_count)

        bad_run = dict(run, head_sha="d" * 40)
        def mismatch_gh(gh, endpoint, raw=False):
            if endpoint.endswith("/jobs/42/logs"):
                return self.merge_log()
            if endpoint.endswith("/attempts/1/jobs?per_page=100"):
                return jobs
            return bad_run
        with unittest.mock.patch.object(shadow, "_gh", side_effect=mismatch_gh):
            with self.assertRaises(shadow.ShadowError):
                shadow.resolve_run(123, "Samuel-Ku/slukhayka")

    def test_resolve_cli_writes_github_output(self):
        output = Path(tempfile.mkdtemp(prefix="shadow-resolve-")) / "out"
        self.addCleanup(shutil.rmtree, output.parent)
        result = shadow.ResolvedRun(
            True, "ok", 123, 2, self.BASE, self.HEAD, self.MERGE, 2349
        )
        with unittest.mock.patch.object(shadow, "resolve_run", return_value=result):
            code = shadow.main([
                "resolve", "--run-id", "123", "--github-output", str(output),
            ])
        self.assertEqual(0, code)
        lines = dict(line.split("=", 1) for line in output.read_text().splitlines())
        self.assertEqual("true", lines["applicable"])
        self.assertEqual(self.MERGE, lines["merge-sha"])
        self.assertEqual("2", lines["run-attempt"])


class WorkflowContractTest(unittest.TestCase):
    def test_shadow_workflow_is_separate_report_only_and_read_only(self):
        workflow = (
            REPO_ROOT / ".github" / "workflows" / "test-selection-shadow.yml"
        ).read_text(encoding="utf-8")
        self.assertIn("  workflow_run:", workflow)
        self.assertIn("  workflow_dispatch:", workflow)
        self.assertNotIn("  pull_request:", workflow)
        self.assertNotIn("  push:", workflow)
        self.assertIn("contents: read", workflow)
        self.assertIn("actions: read", workflow)
        self.assertNotIn("gradlew", workflow)
        self.assertNotIn(":app:test", workflow)
        self.assertNotIn("merge-pr", workflow)
        self.assertNotIn("review:pass", workflow)


if __name__ == "__main__":
    unittest.main()
