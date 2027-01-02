import json
import subprocess
import tempfile
import unittest
from pathlib import Path


REPO_ROOT = Path(__file__).resolve().parents[2]
CLI = REPO_ROOT / "scripts" / "test_partitions.py"


class TestPartitionsCliTest(unittest.TestCase):
    def setUp(self):
        self.temp_dir = tempfile.TemporaryDirectory()
        self.root = Path(self.temp_dir.name)

    def tearDown(self):
        self.temp_dir.cleanup()

    def write_test(self, package: str, name: str, body: str = "") -> None:
        package_path = Path(*package.split("."))
        target = self.root / "app/src/test/java" / package_path / f"{name}.kt"
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(f"package {package}\n{body}\nclass {name}\n", encoding="utf-8")

    def run_cli(self, *args: str, expected_status: int = 0):
        result = subprocess.run(
            ["python3", str(CLI), "--root", str(self.root), *args],
            check=False,
            capture_output=True,
            text=True,
        )
        self.assertEqual(expected_status, result.returncode, result.stderr)
        return result

    def write_script_test(self, name: str) -> None:
        """Файл під `scripts/tests/`: селектор бачить його лише в цьому дереві."""
        target = self.root / "scripts" / "tests" / name
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text("", encoding="utf-8")

    def test_only_unambiguous_sdk36_classes_share_a_worker(self):
        plain = "application = android.app.Application::class"
        for name, config in [
            ("PinnedTest", f"@Config({plain}, sdk = [36])"),
            ("AppTest", "@Config(sdk = [36])"),
            ("ImplicitTest", ""),
            ("OtherTest", "@Config(sdk = [35])"),
            ("MixedTest", f"@Config({plain}, sdk = [36, 35])"),
        ]:
            self.write_test("example", name, "import org.robolectric.RobolectricTestRunner\n" + config)
        args = ("list", "--partition", "room-robolectric", "--cohort")
        self.assertEqual(self.run_cli(*args, "non-native-sdk36").stdout.splitlines(),
                         ["example.PinnedTest"])
        self.assertCountEqual(self.run_cli(*args, "non-native-isolated").stdout.splitlines(),
                              ["example.AppTest", "example.ImplicitTest", "example.OtherTest", "example.MixedTest"])

    def read_shard(self, cohort, index, history, *args):
        return self.run_cli(
            "list", "--partition", "room-robolectric", "--cohort", cohort,
            "--shard", str(index), "--shard-count", "2", "--durations", str(history), *args,
        ).stdout.splitlines()

    def test_balanced_inventory_keeps_compatibility_and_native_probe(self):
        runner = "import org.robolectric.RobolectricTestRunner\n"
        app = "application = android.app.Application::class"
        fixtures = {
            "non-native-sdk36": {
                "BatchOneTest": f"@Config({app}, sdk = [36])",
                "BatchTwoTest": f"@Config({app}, sdk = [36])",
            },
            "non-native-isolated": {
                "ImplicitApplicationTest": "@Config(sdk = [36])",
                "MixedSdkTest": f"@Config({app}, sdk = [36, 35])",
                "Sdk35Test": f"@Config({app}, sdk = [35])",
            },
            "native-sdk36": {
                name: "import androidx.room.Room\n@Config(sdk = [36])"
                for name in ("ANativeTest", "BNativeTest", "ZWorkerProbeTest")
            },
        }
        for classes in fixtures.values():
            for name, config in classes.items():
                self.write_test("example", name, runner + config)
        self.seed_three_partitions()

        history = self.root / "durations.json"
        for state, seconds in (
            ("cold", {}),
            ("partial", {"example.MixedSdkTest": 50}),
            ("full", {f"example.{name}": index
                      for classes in fixtures.values() for index, name in enumerate(classes, 1)}),
        ):
            history.write_text(json.dumps({"seconds": seconds}), encoding="utf-8")
            for cohort, classes in fixtures.items():
                with self.subTest(state=state, cohort=cohort):
                    pin = ("--shard-zero-class", "example.ZWorkerProbeTest") if cohort == "native-sdk36" else ()
                    shards = [self.read_shard(cohort, index, history, *pin) for index in range(2)]
                    self.assertTrue(all(shards))
                    self.assertCountEqual(shards[0] + shards[1], [f"example.{name}" for name in classes])
                    if pin:
                        self.assertIn("example.ZWorkerProbeTest", shards[0])
                    if state in ("cold", "partial"):
                        if pin:
                            self.assertEqual(shards, [
                                ["example.ANativeTest", "example.ZWorkerProbeTest"], ["example.BNativeTest"],
                            ])
                        else:
                            ordered = [f"example.{name}" for name in sorted(classes)]
                            self.assertEqual(shards, [ordered[::2], ordered[1::2]])

    def test_hosted_only_class_is_kept_out_of_the_pilot_shard(self):
        names = ("AComposeTest", "BRoomTest", "ZWorkerProbeTest")
        for name in names:
            self.write_test("example", name, "import org.robolectric.RobolectricTestRunner\n"
                            "import androidx.room.Room\n@Config(sdk = [36])")
        self.seed_three_partitions()
        history = self.root / "durations.json"
        for timings in ({}, {f"example.{name}": 10 for name in names}):
            history.write_text(json.dumps({"seconds": timings}), encoding="utf-8")
            pins = ("--shard-zero-class", "example.ZWorkerProbeTest",
                    "--hosted-only-class", "example.AComposeTest")
            shards = [self.read_shard("native-sdk36", i, history, *pins) for i in range(2)]
            self.assertIn("example.ZWorkerProbeTest", shards[0])
            self.assertIn("example.AComposeTest", shards[1])
            self.assertCountEqual(shards[0] + shards[1], [f"example.{name}" for name in names])

    def test_balance_duration_reduces_the_longest_shard(self):
        names = ["example.ATest", "example.BTest", "example.CTest", "example.DTest"]
        minutes = dict(zip(names, (9, 1, 8, 2)))
        for name in names:
            self.write_test(
                "example", name.split(".")[-1],
                "import org.robolectric.RobolectricTestRunner\n"
                "@Config(application = android.app.Application::class, sdk = [36])",
            )
        history = self.root / "durations.json"

        def longest_shard():
            return max(
                sum(minutes[name] for name in self.read_shard("non-native-sdk36", index, history))
                for index in range(2)
            )

        self.assertEqual(longest_shard(), 17)
        history.write_text(json.dumps({"seconds": {name: 60 * minutes[name] for name in names}}))
        self.assertEqual(longest_shard(), 10)

    def test_balance_duration_accounts_for_worker_startup_per_cohort(self):
        names = [f"example.{letter}Test" for letter in "ABCDEF"]
        seconds = dict(zip(names, (3, 1, 1, 1, 1, 1)))
        history = self.root / "durations.json"
        history.write_text(json.dumps({"seconds": seconds, "workerStartupSeconds": 5}), encoding="utf-8")

        for application, cohort, classes_per_worker, expected in (
            ("", "non-native-isolated", 1, 20),
            ("application = android.app.Application::class, ", "non-native-sdk36", 4, 9),
        ):
            with self.subTest(cohort=cohort):
                for name in names:
                    self.write_test(
                        "example", name.split(".")[-1],
                        "import org.robolectric.RobolectricTestRunner\n"
                        f"@Config({application}sdk = [36])",
                    )
                shards = [self.read_shard(cohort, index, history) for index in range(2)]
                self.assertEqual(max(
                    sum(seconds[name] for name in shard)
                    + 5 * ((len(shard) + classes_per_worker - 1) // classes_per_worker)
                    for shard in shards
                ), expected)

    def seed_three_partitions(self) -> None:
        self.write_test("com.slukhayka.audiobooks.player", "SmartRewindTest")
        self.write_test(
            "com.slukhayka.audiobooks.data.db",
            "LibraryRoomTest",
            "import org.robolectric.RobolectricTestRunner\nimport androidx.room.Room\n"
            "import org.robolectric.annotation.Config\n@Config(sdk = [35])",
        )
        self.write_test(
            "com.slukhayka.audiobooks.ui.snapshots",
            "LibrarySnapshotTest",
            "import org.robolectric.RobolectricTestRunner\nimport com.github.takahirom.roborazzi.captureRoboImage",
        )

    def seed_ui_tree(self) -> None:
        """The shape the #1219 report describes: a component whose package has
        tests, a subpackage of it that has tests, the ancestor `ui` package
        (where `WidePlayerPaneTest` lives), the module root, and a sibling
        package the change must not select."""
        self.write_test("com.slukhayka.audiobooks.ui.components", "MetadataChipTest")
        self.write_test("com.slukhayka.audiobooks.ui.components.chip", "ChipContrastTest")
        self.write_test("com.slukhayka.audiobooks.ui", "WidePlayerPaneTest")
        self.write_test("com.slukhayka.audiobooks.ui", "AdaptiveNavigationLayoutTest")
        self.write_test("com.slukhayka.audiobooks", "RootContractTest")
        self.write_test("com.slukhayka.audiobooks.player", "SmartRewindTest")

    def test_validate_reports_an_exhaustive_disjoint_partition(self):
        self.seed_three_partitions()

        result = self.run_cli("validate")

        self.assertEqual(
            {
                "compose-roborazzi": 1,
                "pure-jvm": 1,
                "room-native": 1,
                "room-robolectric": 1,
                "total": 3,
            },
            json.loads(result.stdout),
        )

    def test_validate_rejects_a_test_matching_two_partitions(self):
        self.write_test(
            "com.slukhayka.audiobooks.ui.snapshots",
            "RoomSnapshotTest",
            "import org.robolectric.RobolectricTestRunner\n"
            "import androidx.room.Room\n"
            "import com.github.takahirom.roborazzi.captureRoboImage",
        )

        result = self.run_cli("validate", expected_status=2)

        self.assertIn("matched ['compose-roborazzi', 'room-robolectric']", result.stderr)

    def test_list_emits_fully_qualified_test_classes(self):
        self.seed_three_partitions()

        result = self.run_cli("list", "--partition", "pure-jvm")

        self.assertEqual("com.slukhayka.audiobooks.player.SmartRewindTest\n", result.stdout)

    def write_multi_class_test(self, package: str, name: str, classes: list[str]) -> str:
        """A *Test.kt file that declares several test classes (#1634)."""
        package_path = Path(*package.split("."))
        target = self.root / "app/src/test/java" / package_path / f"{name}.kt"
        target.parent.mkdir(parents=True, exist_ok=True)
        body = (
            "import org.robolectric.RobolectricTestRunner\n"
            + "\n".join(f"class {class_name}" for class_name in classes)
        )
        target.write_text(f"package {package}\n{body}\n", encoding="utf-8")
        return f"app/src/test/java/{package_path.as_posix()}/{name}.kt"

    def test_list_includes_every_top_level_test_class_in_a_file(self):
        # #1634 — CI runs the partition list; a second class in the same file
        # must not be silently absent from it.
        self.write_multi_class_test(
            "com.slukhayka.audiobooks.ui",
            "CanonicalStateFacadesTest",
            ["CanonicalStateFacadesGuardTest", "CanonicalStateFacadesBehaviorTest"],
        )

        listed = self.run_cli("list", "--partition", "room-robolectric").stdout.split()

        self.assertEqual(
            [
                "com.slukhayka.audiobooks.ui.CanonicalStateFacadesBehaviorTest",
                "com.slukhayka.audiobooks.ui.CanonicalStateFacadesGuardTest",
            ],
            sorted(listed),
        )

    def test_declared_class_name_wins_over_the_file_stem(self):
        # #1634 — the stem is only a fallback for a file that declares no
        # *Test class at all; it must never add a phantom class the source
        # does not contain.
        target = self.root / "app/src/test/java/com/slukhayka/audiobooks/ui/RenamedGateTest.kt"
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(
            "package com.slukhayka.audiobooks.ui\n"
            "import org.robolectric.RobolectricTestRunner\n"
            "class RealGateTest\n",
            encoding="utf-8",
        )

        listed = self.run_cli("list", "--partition", "room-robolectric").stdout.split()

        self.assertEqual(["com.slukhayka.audiobooks.ui.RealGateTest"], listed)

    def test_helper_classes_do_not_join_the_test_list(self):
        # #1636 — the «ends with Test» filter is what keeps fakes, abstract bases
        # and data holders out of the partition list. Without it a mutation on a
        # real repository adds ~20 helpers to the list CI runs — and every one of
        # them is not a test.
        target = self.root / "app/src/test/java/com/slukhayka/audiobooks/ui/FacadeTest.kt"
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(
            "package com.slukhayka.audiobooks.ui\n"
            "import org.robolectric.RobolectricTestRunner\n"
            "abstract class AbstractFacade\n"
            "class Helper\n"
            "class TestDataFactory\n"
            "class FacadeTest\n",
            encoding="utf-8",
        )

        listed = self.run_cli("list", "--partition", "room-robolectric").stdout.split()

        self.assertEqual(["com.slukhayka.audiobooks.ui.FacadeTest"], listed)

    def test_changed_test_file_selects_every_class_it_declares(self):
        # #1634 — `select --changed-file <the file>` used to look up only the
        # file stem, so a co-located class made the whole file "unknown" and
        # fell back to the full suite instead of its two classes.
        changed = self.write_multi_class_test(
            "com.slukhayka.audiobooks.ui",
            "CanonicalStateFacadesTest",
            ["CanonicalStateFacadesGuardTest", "CanonicalStateFacadesBehaviorTest"],
        )

        payload = json.loads(self.run_cli("select", "--changed-file", changed).stdout)

        self.assertFalse(payload["fullSuite"])
        self.assertEqual(
            {
                "room-robolectric-only": [
                    "com.slukhayka.audiobooks.ui.CanonicalStateFacadesBehaviorTest",
                    "com.slukhayka.audiobooks.ui.CanonicalStateFacadesGuardTest",
                ]
            },
            payload["partitions"],
        )

    def test_changed_production_package_selects_its_tests(self):
        self.seed_three_partitions()

        result = self.run_cli(
            "select",
            "--changed-file",
            "app/src/main/java/com/slukhayka/audiobooks/player/SmartRewind.kt",
        )

        self.assertEqual(
            {
                "fullSuite": False,
                "partitions": {
                    "pure-jvm": ["com.slukhayka.audiobooks.player.SmartRewindTest"]
                },
                "reason": "matched changed logical modules",
            },
            json.loads(result.stdout),
        )

    def test_changed_production_package_selects_the_tests_of_every_ancestor_package(self):
        self.seed_ui_tree()

        result = self.run_cli(
            "select",
            "--changed-file",
            "app/src/main/java/com/slukhayka/audiobooks/ui/components/PlayerPane.kt",
        )

        payload = json.loads(result.stdout)
        self.assertFalse(payload["fullSuite"])
        # The ancestors above `ui.components` contribute their own tests —
        # `ui` is where `WidePlayerPaneTest` and `AdaptiveNavigationLayoutTest`
        # live — while the changed package keeps its whole subtree and the
        # sibling `player` package stays out.
        self.assertEqual(
            {
                "pure-jvm": [
                    "com.slukhayka.audiobooks.RootContractTest",
                    "com.slukhayka.audiobooks.ui.AdaptiveNavigationLayoutTest",
                    "com.slukhayka.audiobooks.ui.WidePlayerPaneTest",
                    "com.slukhayka.audiobooks.ui.components.MetadataChipTest",
                    "com.slukhayka.audiobooks.ui.components.chip.ChipContrastTest",
                ]
            },
            payload["partitions"],
        )

    def test_changed_web_path_selects_the_web_check_not_the_full_suite(self):
        self.seed_three_partitions()

        for changed_file in (
            "web/src/ui/adaptiveLayout.ts",
            "web/package-lock.json",
        ):
            with self.subTest(changed_file=changed_file):
                result = self.run_cli("select", "--changed-file", changed_file)

                payload = json.loads(result.stdout)
                self.assertFalse(payload["fullSuite"])
                self.assertEqual({}, payload["partitions"])
                self.assertEqual(["web"], payload["checks"])
                # The payload names the check's three steps, so a caller
                # routing it never has to guess that web costs an npm install.
                for step in ("npm ci", "tsc --noEmit", "vitest run"):
                    self.assertIn(step, payload["reason"])

    def test_changed_web_and_production_paths_select_both_surfaces(self):
        self.seed_three_partitions()

        result = self.run_cli(
            "select",
            "--changed-file",
            "web/src/ui/adaptiveLayout.ts",
            "--changed-file",
            "app/src/main/java/com/slukhayka/audiobooks/player/SmartRewind.kt",
        )

        payload = json.loads(result.stdout)
        self.assertFalse(payload["fullSuite"])
        self.assertEqual(["web"], payload["checks"])
        self.assertEqual(
            {"pure-jvm": ["com.slukhayka.audiobooks.player.SmartRewindTest"]},
            payload["partitions"],
        )

    def test_changed_test_selects_that_exact_class(self):
        self.seed_three_partitions()

        result = self.run_cli(
            "select",
            "--changed-file",
            "app/src/test/java/com/slukhayka/audiobooks/data/db/LibraryRoomTest.kt",
        )

        payload = json.loads(result.stdout)
        self.assertFalse(payload["fullSuite"])
        self.assertEqual(
            ["com.slukhayka.audiobooks.data.db.LibraryRoomTest"],
            payload["partitions"]["room-native-sdk35"],
        )

    def test_changes_in_multiple_logical_modules_select_each_modules_tests(self):
        self.seed_three_partitions()

        result = self.run_cli(
            "select",
            "--changed-file",
            "app/src/main/java/com/slukhayka/audiobooks/player/SmartRewind.kt",
            "--changed-file",
            "app/src/main/java/com/slukhayka/audiobooks/data/db/Library.kt",
        )

        payload = json.loads(result.stdout)
        self.assertFalse(payload["fullSuite"])
        self.assertEqual(
            {"pure-jvm", "room-native-sdk35"}, set(payload["partitions"])
        )

    def test_validate_rejects_an_unknown_native_room_sdk_cohort(self):
        self.write_test(
            "com.slukhayka.audiobooks.data.db",
            "FutureRoomTest",
            "import org.robolectric.RobolectricTestRunner\n"
            "import androidx.room.Room\n"
            "@org.robolectric.annotation.Config(sdk = [37])",
        )

        result = self.run_cli("validate", expected_status=2)

        self.assertIn("unsupported SDK cohort", result.stderr)

    def test_documentation_only_change_selects_nothing(self):
        self.seed_three_partitions()

        for changed_files in (
            ("docs/plans/2026-10-27-retro-agent-environment.md",),
            ("AGENTS.md", "CONTRIBUTING.md"),
            ("README.md",),
            ("docs/adr/0039-source-request-gate.md", "docs/agents/swarm.md"),
            # A non-markdown file under docs/ is still documentation: the
            # prefix branch, not the suffix one (#1493, review of #1494 — the
            # prefix alone was unpinned, a mutation removing it survived).
            ("docs/screenshots/01-listen.webp",),
            ("docs/agents/fixtures/report.xml", "docs/adr/0001-recording.md"),
            # A markdown file under a code tree is documentation too: it cannot
            # change the web build, and the web check is reserved for the tree.
            ("web/README.md",),
        ):
            with self.subTest(changed_files=changed_files):
                arguments = ["select"]
                for changed_file in changed_files:
                    arguments += ["--changed-file", changed_file]
                result = self.run_cli(*arguments)
                payload = json.loads(result.stdout)
                self.assertFalse(payload["fullSuite"])
                self.assertEqual({}, payload["partitions"])
                self.assertEqual("documentation only", payload["reason"])

    def test_documentation_mixed_with_code_maps_the_code(self):
        self.seed_three_partitions()

        result = self.run_cli(
            "select",
            "--changed-file",
            "docs/plans/2026-10-27-retro-agent-environment.md",
            "--changed-file",
            "app/src/main/java/com/slukhayka/audiobooks/player/SmartRewind.kt",
        )

        payload = json.loads(result.stdout)
        self.assertFalse(payload["fullSuite"])
        self.assertEqual({"pure-jvm"}, set(payload["partitions"]))

    def test_shared_or_unknown_change_falls_back_to_full_suite(self):
        self.seed_three_partitions()

        # A documentation file is no longer part of this loop: it selects
        # nothing (#1493), and test_documentation_only_change_selects_nothing
        # pins that separately.
        for changed_file in ("app/build.gradle.kts", "app/schemas/16.json"):
            with self.subTest(changed_file=changed_file):
                result = self.run_cli("select", "--changed-file", changed_file)
                self.assertTrue(json.loads(result.stdout)["fullSuite"])

    def test_changed_android_shared_inputs_fall_back_to_full_suite(self):
        self.seed_three_partitions()
        cases = (
            (".github/workflows/ci.yml", None),
            ("app/build.gradle.kts", None),
            ("gradle/libs.versions.toml", None),
            ("app/schemas/16.json", None),
            ("app/src/test/resources/fixtures/googlebooks-volumes-empty.json", None),
            ("app/src/androidTest/assets/sample.txt", None),
            ("web/src/worker/fixtures/soundbooks-categories.html", ["web"]),
            ("scripts/e5-assets.sh", ["script-tests"]),
            ("scripts/e5-assets.sha256", ["script-tests"]),
        )
        for changed_file, checks in cases:
            with self.subTest(changed_file=changed_file):
                payload = json.loads(self.run_cli(
                    "select", "--changed-file", changed_file).stdout)
                self.assertTrue(payload["fullSuite"], payload)
                self.assertEqual("shared infrastructure changed", payload["reason"])
                if checks is not None:
                    self.assertEqual(checks, payload.get("checks"))

    def test_unknown_path_still_falls_back_to_full_suite(self):
        self.seed_three_partitions()
        payload = json.loads(self.run_cli(
            "select", "--changed-file", "unknown/new.txt").stdout)
        self.assertTrue(payload["fullSuite"])
        self.assertEqual("unmapped changed path", payload["reason"])

    def test_no_changed_files_falls_back_to_full_suite(self):
        self.seed_three_partitions()

        result = self.run_cli("select")

        self.assertTrue(json.loads(result.stdout)["fullSuite"])

    def test_full_suite_keeps_checks_even_after_an_early_fallback(self):
        self.seed_three_partitions()
        for name in ("test_partitions", "test_count_guard"):
            self.write_script_test(f"test_{name}.py")
        for path in ("build.gradle.kts", "unknown", "app/src/test/java/x/LostTest.kt",
                     "app/src/main/java/unrelated/Unmapped.kt"):
            with self.subTest(path=path):
                payload = json.loads(self.run_cli(
                    "select", "--changed-file", path, "--changed-file", "web/a.ts",
                    "--changed-file", "scripts/test_partitions.py",
                    "--changed-file", "scripts/test_count_guard.py").stdout)
                self.assertTrue(payload["fullSuite"])
                self.assertEqual(["script-tests", "web"], payload["checks"])
                for name in ("test_partitions", "test_count_guard"):
                    self.assertIn(f"scripts.tests.test_{name}", payload["scriptModules"])

    def test_a_change_under_scripts_tests_selects_the_fixture_registry(self):
        """Реєстр сканує КОЖЕН файл під `scripts/tests/` — і чужий теж.

        Новий `FAKE_GH` у `test_pr_facts.py` не був у реєстрі, і це побачив
        лише CI через 5 хв 48 с: `select` реєстру не вибирав (вимір 2026-12-06).
        """
        self.seed_three_partitions()
        self.write_script_test("test_pr_facts.py")

        result = self.run_cli(
            "select", "--changed-file", "scripts/tests/test_pr_facts.py")

        payload = json.loads(result.stdout)
        self.assertFalse(payload["fullSuite"])
        self.assertEqual(["script-tests"], payload["checks"])
        self.assertIn("scripts.tests.test_fixture_environments.RegistryTest",
                      payload["scriptModules"])
        self.assertIn("scripts.tests.test_pr_facts", payload["scriptModules"])

    def test_the_registry_class_is_not_run_beside_its_whole_module(self):
        """Два імені прогнали б ті самі одинадцять тестів двічі."""
        self.seed_three_partitions()
        self.write_script_test("test_fixture_environments.py")
        self.write_script_test("test_pr_facts.py")

        result = self.run_cli(
            "select",
            "--changed-file", "scripts/tests/test_fixture_environments.py",
            "--changed-file", "scripts/tests/test_pr_facts.py")

        payload = json.loads(result.stdout)
        self.assertIn("scripts.tests.test_fixture_environments",
                      payload["scriptModules"])
        self.assertNotIn("scripts.tests.test_fixture_environments.RegistryTest",
                         payload["scriptModules"])

    def test_the_registry_file_selects_its_whole_module_once(self):
        """Сам реєстр — його модуль цілком, без класу другим рядком.

        Модуль уже містить `RegistryTest`, тож додати клас означало б прогнати
        ті самі 11 тестів двічі.
        """
        self.seed_three_partitions()
        self.write_script_test("test_fixture_environments.py")

        result = self.run_cli(
            "select", "--changed-file",
            "scripts/tests/test_fixture_environments.py")

        payload = json.loads(result.stdout)
        # Піни `scripts/` (`test_named_boundaries`, `test_doc_numbers`) біжать
        # на кожну зміну під `scripts/` — реєстр лише один раз, модулем.
        self.assertEqual(
            ["scripts.tests.test_doc_numbers",
             "scripts.tests.test_fixture_environments",
             "scripts.tests.test_named_boundaries"],
            payload["scriptModules"],
        )


if __name__ == "__main__":
    unittest.main()
