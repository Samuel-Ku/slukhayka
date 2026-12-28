import os
import stat
import subprocess
import tempfile
import unittest
from pathlib import Path


REPO_ROOT = Path(__file__).resolve().parents[2]
READY_SCRIPT = REPO_ROOT / "scripts" / "wait-for-android-package-service.sh"
WORKFLOW = REPO_ROOT / ".github" / "workflows" / "ci.yml"


class AndroidEmulatorReadinessTest(unittest.TestCase):
    def setUp(self):
        self.temp_dir = tempfile.TemporaryDirectory()
        self.root = Path(self.temp_dir.name)
        self.state = self.root / "package-check-count"
        self.fake_adb = self.root / "adb"
        self.fake_adb.write_text(
            "#!/usr/bin/env bash\n"
            "set -u\n"
            "if [[ $* == 'wait-for-device' ]]; then sleep \"${FAKE_ADB_WAIT_SECONDS:-0}\"; exit 0; fi\n"
            "if [[ $* == 'shell getprop sys.boot_completed' ]]; then echo 1; exit 0; fi\n"
            "if [[ $* == 'shell service check package' ]]; then\n"
            "  count=0\n"
            "  [[ -f $FAKE_ADB_STATE ]] && count=$(<\"$FAKE_ADB_STATE\")\n"
            "  count=$((count + 1))\n"
            "  printf '%s' \"$count\" > \"$FAKE_ADB_STATE\"\n"
            "  if (( count >= FAKE_ADB_READY_AFTER )); then\n"
            "    echo 'Service package: found'; exit 0\n"
            "  fi\n"
            "  echo 'Service package: not found'; exit 0\n"
            "fi\n"
            "if [[ $* == 'shell pm path android' ]]; then\n"
            "  count=0\n"
            "  [[ -f $FAKE_ADB_STATE ]] && count=$(<\"$FAKE_ADB_STATE\")\n"
            "  (( count >= FAKE_ADB_READY_AFTER )) && { echo package:/system/framework/framework-res.apk; exit 0; }\n"
            "  exit 1\n"
            "fi\n"
            "if [[ $* == 'devices -l' ]]; then echo 'emulator-5554 device'; exit 0; fi\n"
            "if [[ $* == 'shell getprop' ]]; then echo '[sys.boot_completed]: [0]'; exit 0; fi\n"
            "exit 1\n",
            encoding="utf-8",
        )
        self.fake_adb.chmod(self.fake_adb.stat().st_mode | stat.S_IXUSR)

    def tearDown(self):
        self.temp_dir.cleanup()

    def environment(self, *, ready_after: int, attempts: int, wait_seconds: str,
                    device_timeout_seconds: str) -> dict:
        """Оточення підставного adb — своє, а не успадковане (#1265).

        CI-раннер приносить у процес власні змінні, і серед них може бути
        експортована функція (`BASH_FUNC_printf%%`, `BASH_FUNC_cat%%`), яка
        затіняє команду ВСЕРЕДИНІ підставного adb: він тоді не рахує спроби й
        не віддає `Service package`, а скрипт падає з діагностикою — при
        незмінних файлах фікстури. Саме так фікстура #1260 і почервоніла в CI,
        хоч локально була зелена.

        `scripts/tests/test_mutate.py` задає оточення так само — свіжим
        словником, а не `os.environ`. Змінні тут — лише свої: `FAKE_ADB_*`
        читає підставний adb, решта — вхід самого скрипта.
        """
        return {
            # Тека підставного adb називається через САМ інструмент, а не через
            # `self.root`: значення те саме — adb лежить у корені, — але видно,
            # ЩО кожен тест туди кладе.
            "PATH": f"{self.fake_adb.parent}:/usr/bin:/bin",
            "HOME": str(self.root),
            "LC_ALL": "C",
            "FAKE_ADB_STATE": str(self.state),
            "FAKE_ADB_READY_AFTER": str(ready_after),
            "FAKE_ADB_WAIT_SECONDS": wait_seconds,
            "ANDROID_DEVICE_READY_TIMEOUT_SECONDS": device_timeout_seconds,
            "ANDROID_PACKAGE_READY_ATTEMPTS": str(attempts),
            "ANDROID_PACKAGE_READY_SLEEP_SECONDS": "0",
        }

    def run_readiness(
        self,
        *,
        ready_after: int,
        attempts: int,
        wait_seconds: str = "0",
        device_timeout_seconds: str = "2",
    ):
        return subprocess.run(
            ["bash", str(READY_SCRIPT)],
            check=False,
            capture_output=True,
            text=True,
            env=self.environment(ready_after=ready_after, attempts=attempts,
                                 wait_seconds=wait_seconds,
                                 device_timeout_seconds=device_timeout_seconds),
        )

    def test_waits_until_android_package_service_is_usable(self):
        result = self.run_readiness(ready_after=3, attempts=4)

        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual("3", self.state.read_text(encoding="utf-8"))
        self.assertIn("Android package service is ready", result.stdout)

    def test_fails_with_diagnostics_when_package_service_never_appears(self):
        result = self.run_readiness(ready_after=99, attempts=2)

        self.assertNotEqual(0, result.returncode)
        self.assertIn("Android package service did not become ready", result.stderr)
        self.assertIn("emulator-5554 device", result.stderr)

    def test_fails_with_diagnostics_when_device_never_becomes_available(self):
        result = self.run_readiness(
            ready_after=1,
            attempts=1,
            wait_seconds="2",
            device_timeout_seconds="1",
        )

        self.assertNotEqual(0, result.returncode)
        self.assertIn("Android device did not become available within 1s", result.stderr)
        self.assertIn("emulator-5554 device", result.stderr)

    def test_workflow_builds_apks_before_starting_the_emulator(self):
        workflow = WORKFLOW.read_text(encoding="utf-8")
        prebuild = workflow.index("Prebuild accessibility APKs")
        emulator = workflow.index("reactivecircus/android-emulator-runner@v2")

        self.assertLess(prebuild, emulator)
        self.assertIn(":app:assembleDebug :app:assembleDebugAndroidTest", workflow)
        # v1.3.7 moved the journey's run logic into a wrapper script: the
        # workflow calls the wrapper, and the wrapper gates on the readiness
        # script (#424) before instrumentation starts.
        runner = workflow.index("bash .github/scripts/run-accessibility-test.sh")
        self.assertLess(emulator, runner)
        runner_script = (
            REPO_ROOT / ".github" / "scripts" / "run-accessibility-test.sh"
        ).read_text(encoding="utf-8")
        self.assertIn("scripts/wait-for-android-package-service.sh", runner_script)
        self.assertIn("target: google_atd", workflow)

    def test_dead_emulator_stops_the_journey_without_retrying(self):
        source = REPO_ROOT / ".github" / "scripts" / "run-accessibility-test.sh"
        runner = self.root / ".github" / "scripts" / source.name
        runner.parent.mkdir(parents=True)
        runner.write_bytes(source.read_bytes())
        readiness = self.root / "scripts" / READY_SCRIPT.name
        readiness.parent.mkdir()
        for path, body in (
            (readiness, "exit 0"),
            (self.root / "timeout", 'shift 3; exec "$@"'),
            (self.fake_adb, 'case "$*" in *"overlay list") echo "[x] com.android.internal.systemui.navbar.threebutton";; get-state) exit 1;; esac'),
            (self.root / "gradlew", 'echo attempted >> attempts; exit 1'),
        ):
            path.write_text(f"#!/usr/bin/env bash\n# Emulator disconnect fixture\n{body}\n")
            path.chmod(0o755)
        script = next(line.strip().removeprefix("script: ") for line in WORKFLOW.read_text().splitlines()
                      if line.strip().startswith("script: bash .github/scripts/run-accessibility-test.sh"))
        result = subprocess.run(["sh", "-c", script], cwd=self.root, text=True, capture_output=True,
                                env={"PATH": f"{self.root}{os.pathsep}{os.defpath}"})
        self.assertEqual(75, result.returncode, result.stdout + result.stderr)
        self.assertIn("Emulator disconnected during", result.stdout)
        self.assertEqual(["attempted"], (self.root / "attempts").read_text().splitlines())


if __name__ == "__main__":
    unittest.main()
