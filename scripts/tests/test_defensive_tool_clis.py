"""Run maintenance CLIs with synthetic inputs and disposable command stubs."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

SCRIPTS = Path(__file__).resolve().parents[1]


class ToolTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        (self.root / "scripts").mkdir()
        self.env = {"HOME": str(self.root), "PATH": f"{self.root}:{os.environ['PATH']}"}

    def stub(self, name, body):
        path = self.root / name
        path.write_text("#!/bin/sh\n" + body)
        path.chmod(0o700)

    def invoke(self, script, *args, answers=""):
        path = shutil.copy(SCRIPTS / script, self.root / "scripts")
        return subprocess.run(["bash", path, *args], cwd=self.root, env=self.env,
                              input=answers, capture_output=True, text=True)

    def test_existing_signing_outputs_stop_before_generation(self):
        self.stub("openssl", "touch invoked; echo mock")
        self.stub("keytool", "touch invoked")
        props = self.root / "keystore.properties"
        props.write_text("original")
        self.assertNotEqual(self.invoke("generate-keystore.sh").returncode, 0)
        self.assertEqual(props.read_text(), "original")
        other = self.root / "other"
        other.mkdir()
        (other / "my-upload-key.jks").symlink_to("missing")
        self.assertNotEqual(self.invoke("generate-keystore.sh", other).returncode, 0)
        self.assertFalse((self.root / "invoked").exists())

    def test_login_private_input_and_gradle_status(self):
        config = self.root / ".config/slukhayka"
        config.mkdir(parents=True)
        (config / "telegram-app.json").write_text(
            '{"api_id":98765,"api_hash":"dummyhash","phone":"+dummyphone"}')
        self.stub("gradlew", """printf '%s\\n' "$@" > argv
printenv ORG_GRADLE_PROJECT_android.testInstrumentationRunnerArguments.password > received
echo 'FAILED dummyhash fake password' >&2
exit 37""")
        script = "telegram-login-spike.sh"
        self.assertEqual(self.invoke(script, "old", "style").returncode, 2)
        self.assertFalse((self.root / "argv").exists())
        result = self.invoke(script, "--login", answers="mockcode\nfake password\n")
        self.assertEqual(result.returncode, 37, result.stderr)
        self.assertIn("FAILED", result.stdout)
        self.assertEqual((self.root / "received").read_text(), "fake password\n")
        for value in ("98765", "dummyhash", "+dummyphone", "mockcode", "fake password"):
            self.assertNotIn(value, (self.root / "argv").read_text() + result.stdout + result.stderr)
        self.stub("gradlew", "echo ignored")
        self.assertEqual(self.invoke(script).returncode, 0)

    def test_close_requires_all_matches_and_posted_report(self):
        self.stub("wslview", "exit 0")
        self.stub("gh", """echo "$@" >> calls
if [ "$2" = comment ]; then exit "$POST_STATUS"; fi
exit 0""")
        calls = self.root / "calls"
        for mismatch, post, status, close in [
            (0, "y", "0", False), (24, "y", "0", False), (None, "n", "0", False),
            (None, "y", "1", False), (None, "y", "0", True),
        ]:
            calls.write_text("")
            self.env["POST_STATUS"] = status
            rows = ["y" if i != mismatch else "n\nother" for i in range(25)]
            answers = "\n".join(["", "mock", "y", *rows, post, "y", ""])
            result = self.invoke("wizard-spec40-rules-matrix.sh", answers=answers)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertEqual("issue close" in calls.read_text(), close, calls.read_text())
