import os
import subprocess
import tempfile
import unittest
from pathlib import Path


ROOM_CI = Path(__file__).resolve().parents[1] / "swarm" / "room-ci.sh"
SHA = "1" * 40


class RoomCiDispatchTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.bin = self.root / "bin"
        self.bin.mkdir()
        self.worker = self.root / "worker"
        for path in (
            "swarm/android-sdk/platforms/android-36.1",
            "swarm/android-sdk/build-tools/36.0.0",
            "swarm/jdk-21/bin",
            "swarm/slukhayka/.worktrees",
            "swarm/room-ci/checkout",
        ):
            (self.worker / path).mkdir(parents=True)
        (self.worker / "swarm/slukhayka/.worktrees/.build-slot").touch()
        self.executable(self.worker / "swarm/jdk-21/bin/java", "exit 0")
        self.executable(
            self.worker / "swarm/room-ci/checkout/gradlew",
            'printf "gradle %s\\n" "$*" >>"$DISPATCH_LOG"\nexit "${GRADLE_STATUS:-0}"',
        )
        self.log = self.root / "dispatch.log"
        for command, body in {
            "git": '''case "$1" in
                ls-remote) printf "%s\\trefs/heads/main\\n" "$MAIN_SHA" ;;
                rev-parse) printf "%s\\n" "$MAIN_SHA" ;;
            esac''',
            "ssh": '''while [ "$1" != dragonborn ]; do shift; done
                shift
                if [ "$1" = true ]; then exit "${PROBE_STATUS:-0}"; fi
                status=0
                HOME="$WORKER_HOME" "$@" || status=$?
                exit "${SSH_AFTER_BUILD_STATUS:-$status}"''',
            "flock": 'exit "${LOCK_STATUS:-0}"',
            "nice": 'shift 2; exec "$@"',
            "taskset": 'shift 2; exec "$@"',
            "python3": '''if [ "${GUARD_REFUSES:-0}" = 1 ]; then exit 3; fi
                while [ "$1" != -- ]; do shift; done
                shift
                exec "$@"''',
            "gh": 'printf "github %s\\n" "$*" >>"$DISPATCH_LOG"',
        }.items():
            self.executable(self.bin / command, body)

    @staticmethod
    def executable(path, body):
        path.write_text(f"#!/bin/bash\n{body}\n", encoding="utf-8")
        path.chmod(0o755)

    def dispatch(self, **overrides):
        self.log.write_text("", encoding="utf-8")
        env = {
            "HOME": str(self.root),
            "PATH": f"{self.bin}{os.pathsep}{os.defpath}",
            "WORKER_HOME": str(self.worker),
            "MAIN_SHA": SHA,
            "DISPATCH_LOG": str(self.log),
            **overrides,
        }
        result = subprocess.run(
            ["bash", str(ROOM_CI)], env=env, capture_output=True, text=True, timeout=10,
        )
        return result, self.log.read_text(encoding="utf-8").splitlines()

    def test_worker_unavailable_busy_or_below_memory_floor_dispatches_same_sha(self):
        for overrides in ({"PROBE_STATUS": "255"}, {"LOCK_STATUS": "75"}, {"GUARD_REFUSES": "1"}):
            with self.subTest(**overrides):
                result, calls = self.dispatch(**overrides)
                self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
                self.assertEqual(calls, [
                    f"github workflow run room-ci-fallback.yml --repo Samuel-Ku/slukhayka --ref main -f sha={SHA}",
                ])

    def test_worker_success_runs_only_the_selected_partition(self):
        result, calls = self.dispatch()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(len(calls), 1)
        self.assertIn(":app:testRoomNativeSdk36", calls[0])
        self.assertTrue(calls[0].startswith("gradle "))

    def test_started_gradle_failure_never_dispatches_github(self):
        for status in ("3", "75"):
            with self.subTest(status=status):
                result, calls = self.dispatch(GRADLE_STATUS=status)
                self.assertNotEqual(result.returncode, 0)
                self.assertEqual(len(calls), 1)
                self.assertTrue(calls[0].startswith("gradle "))

    def test_ssh_loss_after_start_never_dispatches_github(self):
        result, calls = self.dispatch(SSH_AFTER_BUILD_STATUS="255")
        self.assertEqual(result.returncode, 255)
        self.assertEqual(len(calls), 1)
        self.assertTrue(calls[0].startswith("gradle "))


class OfflineRobolectricTest(unittest.TestCase):
    def test_warm_cache_prepares_all_sdks_before_the_fallback_partition(self):
        root = ROOM_CI.parents[2]
        script = ".github/scripts/prepare-robolectric.sh"
        workflow = (root / ".github/workflows/room-ci-fallback.yml").read_text()
        self.assertLess(workflow.index("run: bash " + script), workflow.index(":app:testRoomNativeSdk36"))
        versions = (root / ".github/robolectric-sdks.txt").read_text().splitlines()
        with tempfile.TemporaryDirectory() as home:
            runtime = Path(home)
            env_file = runtime / "env"
            jars = {}
            for version in versions:
                if not version or version.startswith("#"):
                    continue
                cache = runtime / ".m2/repository/org/robolectric/android-all-instrumented" / version
                cache.mkdir(parents=True)
                name = f"android-all-instrumented-{version}.jar"
                jars[name] = version
                (cache / name).write_text(version)
            subprocess.run(
                ["bash", script], cwd=root, check=True,
                env=dict(os.environ, HOME=home, RUNNER_TEMP=home, GITHUB_ENV=str(env_file)),
            )
            offline = runtime / "robolectric-jars"
            self.assertEqual(jars, {jar.name: jar.read_text() for jar in offline.iterdir()})
            self.assertIn(f"-Drobolectric.offline=true -Drobolectric.dependency.dir={offline}", env_file.read_text())
