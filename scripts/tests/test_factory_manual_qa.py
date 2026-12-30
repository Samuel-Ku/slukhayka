"""Очі й руки на підставному `adb`: версія, знімок, тап і звіт.

`scripts/factory/manual-qa.py` ставить збірку на телефон, знімає екран і пише
`bugs.json`; тут — його контракт без телефону: `devices`, `install`, `snapshot`,
`tap`, `catalogue` і `report` на підставному `adb`. Справжній прогін на телефоні
лишається ручним гейтом (`docs/agents/manual-qa.md`).

  * `DevicesTest` — рівно один телефон і його версія;
  * `InstallTest` — найновіший APK, sha256 і `-r -d`, коли `main` молодший за
    release на телефоні;
  * `SnapshotTest` — знімок штампує версію, `FATAL EXCEPTION` — це баг;
  * `TapTest` — точний збіг раніше за довший рядок, порожній тап — невідомість;
  * `ReportTest` — баг несе версію, з якої його видно;
  * `CatalogueTest` — кожен екран має пункт.
"""

import hashlib
import importlib.util
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest


SCRIPT = Path(__file__).resolve().parents[1] / "factory" / "manual-qa.py"
SPEC = importlib.util.spec_from_file_location("factory_manual_qa", SCRIPT)
manual_qa = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(manual_qa)
PACKAGE = "com.slukhayka.audiobooks"
SERIAL = "2e7073f4"
# Підставний `adb`: відповідає на ті самі виклики, що справжній, і пише журнал.
FAKE_ADB = '''#!PYTHON
import json, os, sys
from pathlib import Path
argv = sys.argv[1:]
state = Path(os.environ["FAKE_ADB_STATE"])
with (state / "calls.jsonl").open("a", encoding="utf-8") as log:
    log.write(json.dumps({"argv": argv}, ensure_ascii=False) + "\\n")
if argv[:1] == ["devices"]:
    sys.stdout.write("List of devices attached\\n")
    if os.environ.get("FAKE_ADB_SERIAL"):
        sys.stdout.write(os.environ["FAKE_ADB_SERIAL"] + "\\tdevice usb:1-3 "
                         "product:OnePlus8Pro model:IN2023 device:OnePlus8Pro "
                         "transport_id:3\\n")
    sys.exit(0)
rest = argv[2:]
if rest[:3] == ["shell", "dumpsys", "package"]:
    sys.stdout.write("    versionCode=%s minSdk=24 targetSdk=36\\n"
                     % os.environ["FAKE_ADB_VERSION_CODE"])
    sys.stdout.write("    versionName=%s\\n" % os.environ["FAKE_ADB_VERSION_NAME"])
    sys.exit(0)
if rest[:3] == ["shell", "dumpsys", "connectivity"]:
    sys.stdout.write("Active default network: %s\\n"
                     % os.environ.get("FAKE_ADB_NETWORK", "none"))
    sys.exit(0)
if rest[:3] == ["shell", "dumpsys", "wifi"]:
    sys.stdout.write("Wi-Fi is %s\\n" % os.environ.get("FAKE_ADB_WIFI", "enabled"))
    sys.exit(0)
if rest[:1] == ["install"]:
    flags = [item for item in rest[1:] if item.startswith("-")]
    if os.environ.get("FAKE_ADB_DOWNGRADE") and "-d" not in flags:
        sys.stdout.write("Failure [INSTALL_FAILED_VERSION_DOWNGRADE]\\n")
        sys.exit(1)
    if os.environ.get("FAKE_ADB_INSTALL_FAILURE"):
        sys.stdout.write("Failure [%s]\\n" % os.environ["FAKE_ADB_INSTALL_FAILURE"])
        sys.exit(1)
    (state / "installed.txt").write_text(rest[-1], encoding="utf-8")
    sys.stdout.write("Success\\n")
    sys.exit(0)
if rest[:3] == ["exec-out", "screencap", "-p"]:
    sys.stdout.buffer.write(b"\\x89PNG\\r\\n\\x1a\\n fake")
    sys.exit(0)
if rest[:3] == ["shell", "uiautomator", "dump"]:
    sys.exit(0)
if rest[:2] == ["exec-out", "cat"]:
    sys.stdout.write(os.environ["FAKE_ADB_UI"])
    sys.exit(0)
if rest[:1] == ["logcat"]:
    sys.stdout.write(os.environ["FAKE_ADB_LOG"])
    sys.exit(0)
if rest[:3] == ["shell", "am", "start"]:
    sys.stdout.write("Starting: Intent { cmp=%s/.MainActivity }\\n" % PACKAGE)
    sys.exit(0)
sys.exit(0)
'''
UI = """<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>
<hierarchy rotation="0">
  <node index="0" text="" class="android.widget.FrameLayout" bounds="[0,0][1080,2400]">
    <node index="1" text="Доктор Сон" bounds="[40,1800][600,1880]" />
    <node index="2" text="Доктор Сон, Стівен Кінг" bounds="[40,1900][900,1980]" />
    <node index="3" text="Продовжити" content-desc="Продовжити з 14:13" bounds="[40,200][1040,300]" />
  </node>
</hierarchy>
"""
VERSION = {"package": PACKAGE, "versionName": "1.4.2", "versionCode": 30}


class ManualQaTest(unittest.TestCase):
    """Підставний `adb` і тека, у якій пишуться докази."""

    def directory(self) -> Path:
        path = Path(tempfile.mkdtemp(prefix="manual-qa-"))
        self.addCleanup(shutil.rmtree, path, ignore_errors=True)
        return path

    def apk(self, directory: Path, name: str = "slukhayka-v1.4.2.apk",
            content: bytes = b"apk bytes") -> Path:
        path = directory / name
        path.write_bytes(content)
        return path

    def invoke(self, args, *, version="1.4.2", code=30, serial=SERIAL,
               ui="", log="I/App: ok\n", downgrade=False,
               apk_package=PACKAGE, install_failure="", start_error="",
               network="103", wifi="enabled") -> subprocess.CompletedProcess:
        directory = self.directory()
        bin_dir = directory / "bin"
        bin_dir.mkdir()
        aapt = bin_dir / "aapt2"
        aapt.write_text(f"""#!/bin/sh
echo "package: name='{apk_package}' versionCode='30' versionName='1.4.2'"
""")
        aapt.chmod(0o755)
        fake = bin_dir / "adb"
        fake.write_text(FAKE_ADB.replace("PYTHON", sys.executable), encoding="utf-8")
        fake.chmod(0o755)
        state = directory / "state"
        state.mkdir()
        env = {
            "PATH": str(bin_dir),
            "MANUAL_QA_ADB": str(fake),
            "MANUAL_QA_PACKAGE": PACKAGE,
            "FAKE_ADB_STATE": str(state),
            "FAKE_ADB_SERIAL": serial,
            "FAKE_ADB_VERSION_NAME": version,
            "FAKE_ADB_VERSION_CODE": str(code),
            "FAKE_ADB_NETWORK": network,
            "FAKE_ADB_WIFI": wifi,
            "FAKE_ADB_UI": ui,
            "FAKE_ADB_LOG": log,
            "FAKE_ADB_START_ERROR": start_error,
            "FAKE_ADB_DOWNGRADE": "1" if downgrade else "",
            "FAKE_ADB_INSTALL_FAILURE": install_failure,
        }
        return subprocess.run(
            [sys.executable, str(SCRIPT), *args],
            capture_output=True, text=True, env=env, cwd=directory,
        )


class DevicesTest(ManualQaTest):
    def test_devices_names_the_version_on_the_phone(self):
        attempt = self.invoke(["devices"])
        self.assertEqual(0, attempt.returncode, attempt.stderr)
        self.assertEqual({"devices": [SERIAL], "app": VERSION},
                         json.loads(attempt.stdout))

    def test_devices_without_a_phone_is_a_refusal(self):
        attempt = self.invoke(["devices"], serial="")
        self.assertEqual(1, attempt.returncode)
        self.assertEqual({"devices": [], "app": None}, json.loads(attempt.stdout))
        self.assertIn("немає підключеного телефону", attempt.stderr)


class InstallTest(ManualQaTest):
    def test_explicit_debug_or_unrelated_package_is_refused_before_install(self):
        apk = self.apk(self.directory())
        for package in (PACKAGE + ".debug", "other.app"):
            attempt = self.invoke(["install", "--apk", str(apk)], apk_package=package)
            self.assertEqual(2, attempt.returncode)
            self.assertIn("APK не належить", attempt.stderr)

    def test_install_stamps_the_apk_and_the_version(self):
        apk = self.apk(self.directory())
        attempt = self.invoke(["install", "--apk", str(apk)])
        self.assertEqual(0, attempt.returncode, attempt.stderr)
        payload = json.loads(attempt.stdout)
        self.assertEqual(str(apk.resolve()), payload["apk"])
        self.assertEqual(hashlib.sha256(b"apk bytes").hexdigest(), payload["sha256"])
        self.assertEqual(VERSION, payload["version"])
        self.assertFalse(payload["downgrade"])
        self.assertTrue(payload["installed"])

    def test_install_over_a_newer_release_retries_with_downgrade(self):
        # main молодший за release на телефоні (виміряно 2026-12-05: 30 проти 35),
        # і чесний шлях — поставити новіший код поверх `-r -d`, а не лишитися на
        # release-лінії й назвати її «найновішою».
        apk = self.apk(self.directory())
        attempt = self.invoke(["install", "--apk", str(apk)], downgrade=True)
        self.assertEqual(0, attempt.returncode, attempt.stderr)
        payload = json.loads(attempt.stdout)
        self.assertTrue(payload["downgrade"])
        self.assertTrue(payload["installed"])

    def test_install_failure_is_a_refusal(self):
        apk = self.apk(self.directory())
        attempt = self.invoke(["install", "--apk", str(apk)],
                              install_failure="INSTALL_FAILED_NO_MATCHING_ABIS")
        self.assertEqual(1, attempt.returncode)
        payload = json.loads(attempt.stdout)
        self.assertFalse(payload["installed"])
        self.assertIsNone(payload["version"])
        self.assertIn("APK не став", attempt.stderr)

    def test_the_newest_apk_is_not_an_android_test_one(self):
        root = self.directory()
        release = root / "app" / "build" / "outputs" / "apk" / "release"
        release.mkdir(parents=True)
        old, new = release / "slukhayka-v1.4.2.apk", release / "slukhayka-v1.5.0.apk"
        test = release / "slukhayka-v1.6.0-androidTest.apk"
        debug = release.parent / "debug" / "app-debug.apk"
        debug.parent.mkdir()
        for path, stamp in ((old, 1000), (new, 2000), (test, 3000), (debug, 4000)):
            path.write_bytes(b"apk")
            os.utime(path, (stamp, stamp))
        self.assertEqual(new, manual_qa.newest_apk(root))


class SnapshotTest(ManualQaTest):
    def test_a_snapshot_is_stamped_with_the_version(self):
        out = self.directory() / "qa"
        attempt = self.invoke(
            ["snapshot", "--out", str(out), "--label", "listen-open"],
            ui=UI,
        )
        self.assertEqual(0, attempt.returncode, attempt.stderr)
        record = json.loads((out / "listen-open.json").read_text(encoding="utf-8"))
        self.assertEqual(VERSION, record["version"])
        self.assertEqual({"activeDefaultNetwork": "103", "wifi": "enabled"},
                         record["network"])
        self.assertEqual(4, record["nodes"])
        self.assertEqual(0, record["crashes"])
        self.assertTrue((out / "listen-open.png").is_file())
        self.assertTrue((out / "listen-open.ui.xml").is_file())

    def test_a_snapshot_records_an_offline_phone(self):
        # Виміряно 2026-12-05: Wi-Fi вимкнено, VPN без базової мережі — і
        # «немає обкладинки» / «не грає» виглядали як баги. Знімок штампує
        # мережу, щоб вердикт бачив стан, а не здогадувався.
        out = self.directory() / "qa"
        attempt = self.invoke(
            ["snapshot", "--out", str(out), "--label", "player"],
            ui=UI, network="none", wifi="disabled",
        )
        self.assertEqual(0, attempt.returncode, attempt.stderr)
        record = json.loads((out / "player.json").read_text(encoding="utf-8"))
        self.assertEqual({"activeDefaultNetwork": "none", "wifi": "disabled"},
                         record["network"])
        self.assertEqual("немає", manual_qa.format_network(record["network"]))

    def test_a_fatal_exception_makes_the_snapshot_a_bug(self):
        out = self.directory() / "qa"
        attempt = self.invoke(
            ["snapshot", "--out", str(out), "--label", "library"],
            log="E/AndroidRuntime: FATAL EXCEPTION: main\n",
        )
        self.assertEqual(1, attempt.returncode)
        self.assertIn("FATAL EXCEPTION", attempt.stderr)
        self.assertTrue((out / "library.logcat.txt").is_file())


class TapTest(ManualQaTest):
    def test_an_exact_label_wins_over_a_longer_row(self):
        attempt = self.invoke(["tap", "--text", "Доктор Сон"], ui=UI)
        self.assertEqual(0, attempt.returncode, attempt.stderr)
        payload = json.loads(attempt.stdout)
        self.assertEqual("Доктор Сон", payload["matched"])
        self.assertEqual((320, 1840), (payload["x"], payload["y"]))

    def test_a_prefix_matches_a_row_whose_description_continues(self):
        attempt = self.invoke(["tap", "--text", "Продовжити"], ui=UI)
        self.assertEqual(0, attempt.returncode, attempt.stderr)
        payload = json.loads(attempt.stdout)
        self.assertEqual("Продовжити з 14:13", payload["contentDescription"])
        self.assertEqual((540, 250), (payload["x"], payload["y"]))

    def test_a_label_that_is_not_on_screen_is_a_refusal(self):
        attempt = self.invoke(["tap", "--text", "Немає такого"], ui=UI)
        self.assertEqual(1, attempt.returncode)
        self.assertIn("тап не зроблено", attempt.stderr)

    def test_an_empty_label_is_not_a_tap(self):
        attempt = self.invoke(["tap", "--text", "  "], ui=UI)
        self.assertEqual(2, attempt.returncode)
        self.assertIn("порожній --text", attempt.stderr)


class TypeTest(ManualQaTest):
    def test_ascii_text_reaches_the_focused_field(self):
        attempt = self.invoke(["type", "--text", "King"])
        self.assertEqual(0, attempt.returncode, attempt.stderr)
        self.assertEqual({"text": "King"}, json.loads(attempt.stdout))

    def test_cyrillic_is_not_typed(self):
        # `adb shell input text` бере лише ASCII; кирилиця мовчки не друкується,
        # тож інструмент відмовляє, а не вдає, що надрукував.
        attempt = self.invoke(["type", "--text", "Кінг"])
        self.assertEqual(2, attempt.returncode)
        self.assertIn("не ASCII", attempt.stderr)

    def test_an_empty_text_is_not_typed(self):
        attempt = self.invoke(["type", "--text", "  "])
        self.assertEqual(2, attempt.returncode)
        self.assertIn("порожній --text", attempt.stderr)


class CatalogueTest(ManualQaTest):
    def test_the_catalogue_covers_every_screen(self):
        attempt = self.invoke(["catalogue"])
        self.assertEqual(0, attempt.returncode, attempt.stderr)
        scenarios = json.loads(attempt.stdout)["scenarios"]
        self.assertEqual(22, len(scenarios))
        self.assertIn("book-detail", {scenario["id"] for scenario in scenarios})


class ReportTest(ManualQaTest):
    def results(self, directory: Path, entries) -> Path:
        path = directory / "results.json"
        path.write_text(json.dumps(entries, ensure_ascii=False), encoding="utf-8")
        return path

    def test_a_bug_carries_the_version_it_was_seen_on(self):
        directory = self.directory()
        results = self.results(directory, [
            {"id": "book-detail", "verdict": "fail", "actual": "«nieznane»",
             "version": {"package": PACKAGE, "versionName": "1.6.2",
                         "versionCode": 35},
             "evidence": ["book.png"]},
            {"id": "library-tabs", "verdict": "pass"},
        ])
        attempt = self.invoke(
            ["report", "--results", str(results), "--out", str(directory)])
        self.assertEqual(1, attempt.returncode)
        bug = json.loads((directory / "bugs.json").read_text(encoding="utf-8"))["bugs"][0]
        self.assertEqual(35, bug["version"]["versionCode"])
        self.assertEqual(["1.6.2 (35)"], json.loads(attempt.stdout)["versions"])
        report = (directory / "report.md").read_text(encoding="utf-8")
        self.assertIn("Збірка: 1.6.2 (35)", report)
        self.assertIn("Версія: 1.6.2 (35)", report)

    def test_a_bug_names_the_network_it_was_seen_on(self):
        directory = self.directory()
        results = self.results(directory, [
            {"id": "player-controls", "verdict": "fail", "actual": "буфер",
             "version": {"package": PACKAGE, "versionName": "1.4.2",
                         "versionCode": 30},
             "network": {"activeDefaultNetwork": "none", "wifi": "disabled"}},
        ])
        attempt = self.invoke(
            ["report", "--results", str(results), "--out", str(directory)])
        self.assertEqual(1, attempt.returncode, attempt.stderr)
        bug = json.loads((directory / "bugs.json").read_text(encoding="utf-8"))["bugs"][0]
        self.assertEqual({"activeDefaultNetwork": "none", "wifi": "disabled"},
                         bug["network"])
        report = (directory / "report.md").read_text(encoding="utf-8")
        self.assertIn("Мережа: немає", report)

    def test_a_bug_without_a_version_names_the_one_on_the_phone(self):
        directory = self.directory()
        results = self.results(directory, [
            {"id": "book-detail", "verdict": "fail", "actual": "«nieznane»"},
        ])
        attempt = self.invoke(
            ["report", "--results", str(results), "--out", str(directory)])
        self.assertEqual(1, attempt.returncode, attempt.stderr)
        bug = json.loads((directory / "bugs.json").read_text(encoding="utf-8"))["bugs"][0]
        self.assertEqual(VERSION, bug["version"])
        report = (directory / "report.md").read_text(encoding="utf-8")
        self.assertIn("Збірка: 1.4.2 (30)", report)

    def test_a_report_without_bugs_is_green(self):
        directory = self.directory()
        results = self.results(directory, [
            {"id": "library-tabs", "verdict": "pass",
             "evidence": ["library.png"]},
        ])
        attempt = self.invoke(
            ["report", "--results", str(results), "--out", str(directory)])
        self.assertEqual(0, attempt.returncode, attempt.stderr)
        payload = json.loads(attempt.stdout)
        self.assertEqual([], payload["versions"])
        self.assertEqual({"bugs": []},
                         json.loads((directory / "bugs.json").read_text()))
        self.assertNotIn("Збірка", (directory / "report.md").read_text())

    def test_an_unknown_scenario_is_not_verified(self):
        directory = self.directory()
        results = self.results(directory, [{"id": "nope", "verdict": "pass"}])
        attempt = self.invoke(
            ["report", "--results", str(results), "--out", str(directory)])
        self.assertEqual(2, attempt.returncode)
        self.assertIn("пунктів немає в каталозі", attempt.stderr)

    def test_a_verdict_outside_the_three_is_not_verified(self):
        directory = self.directory()
        results = self.results(directory, [{"id": "library-tabs", "verdict": "ok"}])
        attempt = self.invoke(
            ["report", "--results", str(results), "--out", str(directory)])
        self.assertEqual(2, attempt.returncode)
        self.assertIn("verdict мусить бути pass|fail|blocked", attempt.stderr)


if __name__ == "__main__":
    unittest.main()
