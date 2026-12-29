"""Версія QA-збірки: штамп і читання — один формат, два адаптери.

Що тут піниться:

  * `stamp` — номер над найвищим `origin/release*` (`floor + 1`), назва
    `<версія main>+main.<sha>`, і переписаний текст Gradle. Саме цей номер
    потрібен `install -r`: збірка з нижчим номером — це `INSTALL_FAILED_
    VERSION_DOWNGRADE`, а не «версія інша»;
  * `read` — версія з `dumpsys package`, і `None`, коли ні назви, ні номера;
  * `format` — один рядок: `1.4.2+main.aecd80c2 (36)`; без номера — назва;
  * зворотний хід, який досі робив огляд: рядок зі штампа мусить читатися
    тим самим `read` і давати той самий `format` — інакше звіт називає збірку,
    якої на телефоні немає;
  * оболонка `qa-apk.sh` більше не тримає штамп у here-doc: регекс `versionCode`
    живе тільки тут, і жоден адаптер не копіює формат іншого.
"""

import contextlib
import importlib.util
import io
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path


REPO_ROOT = Path(__file__).resolve().parents[2]
SCRIPT = REPO_ROOT / "scripts" / "factory" / "qa_version.py"
SHELL = REPO_ROOT / "scripts" / "factory" / "qa-apk.sh"

spec = importlib.util.spec_from_file_location("qa_version", SCRIPT)
qa_version = importlib.util.module_from_spec(spec)
sys.modules["qa_version"] = qa_version
spec.loader.exec_module(qa_version)


GRADLE = """android {
    defaultConfig {
        applicationId = "com.slukhayka.audiobooks"
        versionCode = 30
        versionName = "1.4.2"
    }
}
"""

DUMPSYS = """Packages:
  Package [com.slukhayka.audiobooks] (a1b2c3):
    userId=10123
    pkg=Package{4f5e6d com.slukhayka.audiobooks}
    versionCode=36 minSdk=24 targetSdk=36
    versionName=1.4.2+main.aecd80c2
"""


class StampTest(unittest.TestCase):
    def test_the_code_goes_above_the_release_floor(self):
        """`release/1.6.2` має 35 ⇒ штамп 36, інакше `install -r` відмовить."""
        version, text = qa_version.stamp(GRADLE, "aecd80c2", 35)
        self.assertEqual(36, version.code)
        self.assertEqual("1.4.2+main.aecd80c2", version.name)
        self.assertIn("versionCode = 36", text)
        self.assertIn('versionName = "1.4.2+main.aecd80c2"', text)

    def test_a_main_code_that_is_already_higher_stays(self):
        """`main` 40 над релізною лінією 35 — штамп лишає 40, а не 36."""
        gradle = GRADLE.replace("versionCode = 30", "versionCode = 40")
        version, _ = qa_version.stamp(gradle, "abc1234", 35)
        self.assertEqual(40, version.code)

    def test_a_tree_without_the_version_is_a_refusal(self):
        with self.assertRaises(ValueError):
            qa_version.stamp("android {}\n", "abc1234", 0)

    def test_the_stamp_is_a_qa_stamp_not_a_release_version(self):
        version, _ = qa_version.stamp(GRADLE, "abc1234", 0)
        self.assertEqual("1.4.2+main.abc1234", version.name)


class ReadTest(unittest.TestCase):
    def test_the_phone_version_is_named(self):
        version = qa_version.read(DUMPSYS)
        self.assertEqual("1.4.2+main.aecd80c2", version.name)
        self.assertEqual(36, version.code)

    def test_a_package_without_a_version_is_an_absence(self):
        self.assertIsNone(qa_version.read("Packages:\n  Package [x]\n"))

    def test_a_name_without_a_code_keeps_the_name(self):
        version = qa_version.read("versionName=1.0.0\n")
        self.assertEqual("1.0.0", version.name)
        self.assertIsNone(version.code)
        self.assertEqual("1.0.0", qa_version.format(version))

    def test_no_version_is_formatted_as_absent(self):
        self.assertEqual("невідома", qa_version.format(None))


class RoundTripTest(unittest.TestCase):
    def test_the_stamp_reads_back_as_the_same_version(self):
        """Зворотний хід: штамп і читання мусять дати той самий рядок.

        Це та сама пара, яку досі порівнювала людина очима: `qa-apk.sh`
        друкував `versionName`/`versionCode`, а звіт — свій рядок з телефона.
        """
        stamped, _ = qa_version.stamp(GRADLE, "aecd80c2", 35)
        phone = "    versionCode=%d\n    versionName=%s\n" % (stamped.code, stamped.name)
        read = qa_version.read(phone)
        self.assertEqual(qa_version.format(stamped), qa_version.format(read))
        self.assertEqual("1.4.2+main.aecd80c2 (36)", qa_version.format(read))


class ShellTest(unittest.TestCase):
    def test_reuse_requires_clean_source_and_matching_embedded_version(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            checkout = root / "qa"
            def git(*args):
                return subprocess.run(["git", *args], cwd=root, check=True, capture_output=True,
                                      text=True).stdout.strip()

            git("init")
            (root / "app").mkdir()
            (root / "app/build.gradle.kts").write_text(GRADLE)
            (root / ".gitignore").write_text("app/build/\n")
            git("add", "app/build.gradle.kts", ".gitignore")
            git("-c", "user.name=Fixture", "-c", "user.email=fixture@example.org",
                "commit", "-m", "fixture")
            sha = git("rev-parse", "--short", "HEAD")
            git("worktree", "add", "--detach", str(checkout), "HEAD")
            tool = root / "aapt2"
            tool.write_text('#!/bin/sh\ncat "$3"\n')
            tool.chmod(0o755)
            release = checkout / "app/build/outputs/apk/release"
            release.mkdir(parents=True)
            apk = release / "one.apk"
            source = checkout / "app/build.gradle.kts"

            def check():
                return subprocess.run(
                    ["bash", str(SHELL), "--no-fetch", "--no-build", "--rev", "HEAD", "--out", str(checkout)],
                    cwd=root, env=dict(os.environ, PATH=str(root) + os.pathsep + os.environ["PATH"]),
                    capture_output=True, text=True,
                )

            valid = f"package: name='com.slukhayka.audiobooks' versionCode='30' versionName='1.4.2+main.{sha}'"
            for wrong in (valid.replace(sha, "stale"), valid.replace("'30'", "'31'"),
                          valid.replace("audiobooks", "audiobooks.debug")):
                apk.write_text(wrong)
                result = check()
                self.assertNotEqual(0, result.returncode)
                self.assertNotIn("APK:", result.stdout)
            (release / "two.apk").write_text(valid)
            for _ in range(2):
                result = check()
                self.assertEqual(0, result.returncode, result.stderr)
                self.assertIn("two.apk", result.stdout)
                self.assertEqual(GRADLE, source.read_text())
            for changed in (GRADLE + "// local edit", qa_version.stamp(GRADLE, sha)[1]):
                source.write_text(changed)
                result = check()
                self.assertNotEqual(0, result.returncode)
                self.assertIn("попередній штамп", result.stderr)
                self.assertEqual(changed, source.read_text())

    def test_the_shell_does_not_carry_the_stamp_any_more(self):
        """Штамп живе в модулі: регекс `versionCode` в оболонці — це копія.

        Here-doc оболонки друкував `%d %s`, а його регекс мовчки розходився з
        регексом `manual-qa.py` — формат, який тримався на очах оглядача.
        """
        text = SHELL.read_text(encoding="utf-8")
        self.assertNotIn("<<'PY'", text, "штамп лишився here-doc-ом")
        self.assertIn("qa_version.py", text, "оболонка мусить кликати модуль")
        self.assertNotIn("re.search(r\"versionCode", text)

    def test_the_shell_names_the_module_it_calls(self):
        text = SHELL.read_text(encoding="utf-8")
        self.assertTrue((SHELL.parent / "qa_version.py").is_file())
        self.assertIn('"$here/qa_version.py"', text)


class MainTest(unittest.TestCase):
    def run_main(self, *argv):
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            code = qa_version.main(list(argv))
        return code, out.getvalue(), err.getvalue()

    def test_stamp_rewrites_the_tree_and_prints_code_and_name(self):
        with tempfile.TemporaryDirectory() as directory:
            checkout = Path(directory)
            (checkout / "app").mkdir()
            (checkout / "app" / "build.gradle.kts").write_text(GRADLE, encoding="utf-8")
            code, out, _ = self.run_main(
                "stamp", "--checkout", str(checkout), "--sha", "aecd80c2", "--floor", "35")
            text = (checkout / "app" / "build.gradle.kts").read_text(encoding="utf-8")
        self.assertEqual(0, code)
        self.assertEqual("36 1.4.2+main.aecd80c2", out.strip())
        self.assertIn("versionCode = 36", text)

    def test_a_tree_without_the_version_is_code_two(self):
        """Копія без `versionCode`/`versionName` — невідомість, а не «штамп є»."""
        with tempfile.TemporaryDirectory() as directory:
            checkout = Path(directory)
            (checkout / "app").mkdir()
            (checkout / "app" / "build.gradle.kts").write_text(
                "android {}\n", encoding="utf-8")
            code, _, err = self.run_main(
                "stamp", "--checkout", str(checkout), "--sha", "abc1234")
        self.assertEqual(2, code)
        self.assertIn("немає versionCode/versionName", err)

    def test_a_missing_gradle_file_names_the_file_not_the_version(self):
        """Немає файлу — причина в файлі, а не в «немає versionCode»."""
        with tempfile.TemporaryDirectory() as directory:
            code, _, err = self.run_main(
                "stamp", "--checkout", directory, "--sha", "abc1234")
        self.assertEqual(2, code)
        self.assertIn("build.gradle.kts", err)
        self.assertNotIn("немає versionCode/versionName", err)

    def test_format_prints_one_line(self):
        code, out, _ = self.run_main("format", "--name", "1.4.2", "--code", "30")
        self.assertEqual(0, code)
        self.assertEqual("1.4.2 (30)", out.strip())

    def test_read_prints_the_phone_version(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "dumpsys.txt"
            path.write_text(DUMPSYS, encoding="utf-8")
            code, out, _ = self.run_main("read", "--path", str(path))
        self.assertEqual(0, code)
        self.assertEqual("36 1.4.2+main.aecd80c2", out.strip())


if __name__ == "__main__":
    unittest.main()
