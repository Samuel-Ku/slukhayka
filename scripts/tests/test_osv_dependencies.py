"""The Android dependency lockfile generator converts the resolved graph, not guesses.

OSV-Scanner cannot read `gradle/libs.versions.toml` and this repository has no
committed Gradle lockfile, so `scripts/osv-dependencies.py` asks Gradle for the
resolved release runtime graph and writes the custom lockfile. These tests pin
the parse/lockfile contract and the Gradle invocation that makes it real.
"""

import importlib.util
import json
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest import mock


REPO_ROOT = Path(__file__).resolve().parents[2]
SCRIPT = REPO_ROOT / "scripts" / "osv-dependencies.py"
SPEC = importlib.util.spec_from_file_location("osv_dependencies", SCRIPT)
osv = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(osv)


class ParseComponentsTest(unittest.TestCase):
    def test_reads_marker_lines_dedupes_and_sorts(self):
        output = "\n".join(
            [
                "noise from Gradle",
                "OSV_DEP org.example:zeta:2.0",
                "OSV_DEP org.example:alpha:1.0",
                "OSV_DEP org.example:alpha:1.0",
            ]
        )
        self.assertEqual(
            osv.parse_components(output),
            [("org.example:alpha", "1.0"), ("org.example:zeta", "2.0")],
        )

    def test_rejects_a_malformed_coordinate_instead_of_dropping_it(self):
        with self.assertRaisesRegex(ValueError, "org.example:broken"):
            osv.parse_components("OSV_DEP org.example:broken\n")

    def test_empty_output_is_an_empty_graph_not_a_default(self):
        self.assertEqual(osv.parse_components("BUILD SUCCESSFUL\n"), [])

    def test_unresolved_marker_is_an_explicit_error(self):
        output = (
            "OSV_UNRESOLVED org.example:missing:1.0: Could not find "
            "org.example:missing:1.0\n"
            "OSV_DEP org.example:present:2.0\n"
        )
        with self.assertRaisesRegex(
            ValueError, r"Unresolved Gradle dependencies: org\.example:missing:1\.0"
        ):
            osv.parse_components(output)

    def test_init_script_checks_unresolved_dependencies_before_components(self):
        script = osv.INIT_SCRIPT
        self.assertIn("allDependencies", script)
        self.assertIn("UnresolvedDependencyResult", script)
        self.assertIn(osv.UNRESOLVED, script)
        self.assertLess(script.index("allDependencies"), script.index("allComponents"))


class LockfileTest(unittest.TestCase):
    def test_emits_osv_scanner_custom_lockfile_shape(self):
        payload = osv.lockfile([("androidx.core:core", "1.18.0")])
        self.assertEqual(
            payload,
            {
                "results": [
                    {
                        "packages": [
                            {
                                "package": {
                                    "name": "androidx.core:core",
                                    "version": "1.18.0",
                                    "ecosystem": "Maven",
                                }
                            }
                        ]
                    }
                ]
            },
        )


class RunGradleTest(unittest.TestCase):
    def setUp(self):
        scratch = tempfile.TemporaryDirectory()
        self.addCleanup(scratch.cleanup)
        self.root = Path(scratch.name)
        (self.root / "gradlew").write_text("", encoding="utf-8")

    def test_invokes_the_init_task_with_configuration_cache_disabled(self):
        completed = subprocess.CompletedProcess(
            args=[],
            returncode=0,
            stdout="OSV_DEP org.example:lib:3.0\n",
            stderr="",
        )
        captured = {}

        def fake_run(command, **kwargs):
            captured["command"] = command
            captured["kwargs"] = kwargs
            init_path = Path(command[command.index("-I") + 1])
            captured["init"] = init_path.read_text(encoding="utf-8")
            captured["init_existed"] = init_path.exists()
            return completed

        with mock.patch.object(osv.subprocess, "run", side_effect=fake_run):
            result = osv.run_gradle(self.root)

        self.assertEqual(result, [("org.example:lib", "3.0")])
        self.assertIn(":app:printOsvDependencies", captured["command"])
        self.assertIn("--no-configuration-cache", captured["command"])
        self.assertIn("releaseRuntimeClasspath", captured["init"])
        self.assertEqual(captured["kwargs"]["cwd"], self.root)
        self.assertFalse(Path(captured["command"][captured["command"].index("-I") + 1]).exists())

    def test_gradle_failure_names_the_exit_code_and_stderr(self):
        completed = subprocess.CompletedProcess(
            args=[], returncode=7, stdout="", stderr="could not resolve dependency"
        )
        with mock.patch.object(osv.subprocess, "run", return_value=completed):
            with self.assertRaisesRegex(
                RuntimeError, r"(?s)exit 7.*could not resolve dependency"
            ):
                osv.run_gradle(self.root)

    def test_missing_wrapper_is_an_explicit_failure(self):
        (self.root / "gradlew").unlink()
        with self.assertRaisesRegex(FileNotFoundError, "Gradle wrapper"):
            osv.run_gradle(self.root)


class MainTest(unittest.TestCase):
    def test_writes_lockfile_to_requested_path(self):
        with tempfile.TemporaryDirectory() as scratch:
            output = Path(scratch) / "nested" / "osv-deps.json"
            with mock.patch.object(
                osv, "run_gradle", return_value=[("org.example:lib", "3.0")]
            ):
                code = osv.main(["--root", scratch, "--output", str(output)])
            self.assertEqual(code, 0)
            payload = json.loads(output.read_text(encoding="utf-8"))
            self.assertEqual(payload, osv.lockfile([("org.example:lib", "3.0")]))

    def test_empty_graph_exits_nonzero(self):
        with mock.patch.object(osv, "run_gradle", return_value=[]):
            self.assertEqual(osv.main(["--root", str(REPO_ROOT)]), 1)


if __name__ == "__main__":
    unittest.main()
