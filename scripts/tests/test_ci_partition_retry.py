import os
from pathlib import Path
import subprocess
import tempfile
import textwrap
import unittest


WORKFLOW = Path(__file__).resolve().parents[2] / ".github/workflows/ci.yml"


class PartitionRetryTest(unittest.TestCase):
    def run_attempt(self, diagnostic, robolectric=True):
        workflow = WORKFLOW.read_text()
        start = workflow.index("          attempt=1\n")
        loop = textwrap.dedent(workflow[start:workflow.index("          done\n", start) + len("          done\n")])
        loop = loop.replace("${{ matrix.needs-robolectric }}", str(robolectric).lower())
        loop = loop.replace("${{ matrix.name }}", "test").replace("${{ matrix.tasks }}", "")
        loop = loop.replace("./gradlew", "build").replace("/tmp/robolectric-*", '"$RUNNER_TEMP"/robolectric-*')
        # A first failure followed by success exposes an unwanted retry.
        build = """
        build() {
          echo "run"
          if [ "$attempt" = 1 ]; then echo "$DIAGNOSTIC" >&2; return 42; fi
        }
        """
        with tempfile.TemporaryDirectory() as root:
            env = dict(os.environ, RUNNER_TEMP=root, GITHUB_STEP_SUMMARY=root + "/summary",
                       DIAGNOSTIC=diagnostic)
            result = subprocess.run(["bash", "-ec", build + loop], env=env, cwd=root,
                                    text=True, capture_output=True)
            return result.returncode, result.stdout.splitlines().count("run")

    def test_heap_and_compiler_errors_preserve_first_failure(self):
        for diagnostic in ("Terminating due to java.lang.OutOfMemoryError: Java heap space",
                           "java.lang.OutOfMemoryError: GC overhead limit exceeded",
                           "e: file:///src/App.kt:10:2 Unresolved reference",
                           "/src/App.java:15: error: cannot find symbol"):
            with self.subTest(diagnostic=diagnostic):
                self.assertEqual(self.run_attempt(diagnostic), (42, 1))

    def test_early_native_failure_still_retries_only_on_robolectric(self):
        self.assertEqual(self.run_attempt("SIGSEGV"), (0, 2))
        self.assertEqual(self.run_attempt("SIGSEGV", robolectric=False), (42, 1))

    def test_only_pure_jvm_requires_a_reusable_configuration(self):
        workflow = WORKFLOW.read_text()
        start = workflow.index('          EXTRA_FLAGS="--no-configuration-cache"')
        end_if = "          fi\n"
        flags = workflow[start:workflow.index(end_if, start) + len(end_if)]
        check = workflow.index("          done\n", workflow.index("          attempt=1\n")) + len("          done\n")
        gate = workflow[check:workflow.index(end_if, check) + len(end_if)]
        script = flags + 'echo "$EXTRA_FLAGS"\n' + gate
        for partition, message, status, expected in (
            ("pure-jvm", "stored.", 0, "--configuration-cache --configuration-cache-problems=fail"),
            ("pure-jvm", "reused.", 0, "--configuration-cache --configuration-cache-problems=fail"),
            ("pure-jvm", "discarded with 8072 problems.", 1, "--configuration-cache --configuration-cache-problems=fail"),
            ("room-native-sdk35", "discarded.", 0, "--no-configuration-cache"),
        ):
            with self.subTest(partition=partition, message=message), tempfile.TemporaryDirectory() as root:
                attempt_log = Path(root) / "attempt.log"
                attempt_log.write_text("BUILD SUCCESSFUL\nConfiguration cache entry " + message + "\n")
                result = subprocess.run(
                    ["bash", "-ec", script.replace("${{ matrix.id }}", partition)],
                    env=dict(os.environ, attempt_log=str(attempt_log)),
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, status, result.stderr)
                self.assertEqual(result.stdout.splitlines()[0], expected)
