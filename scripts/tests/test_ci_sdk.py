from pathlib import Path
import os
import subprocess
import tempfile
import textwrap
import unittest


class AndroidSdkTest(unittest.TestCase):
    def test_fast_path_requires_installed_tools_and_platform(self):
        action = Path(__file__).resolve().parents[2] / ".github/actions/android-sdk/action.yml"
        text = action.read_text()
        probe = textwrap.dedent(text.split("run: |\n")[1].split("    - if:")[0])
        self.assertIn("if: steps.sdk.outputs.ready != 'true'", text)
        self.assertIn("uses: android-actions/setup-android@v4", text)
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            output = root / "output"
            tools = ["platforms/android-36.1/android.jar", "platform-tools/adb",
                     "build-tools/36.0.0/aapt2", "build-tools/36.0.0/apksigner",
                     "build-tools/36.0.0/zipalign"]
            for tool in tools:
                path = root / tool
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text("installed")
                path.chmod(0o755)
            for missing in [None, *tools]:
                with self.subTest(missing=missing):
                    if missing:
                        (root / missing).rename(root / "hidden")
                    output.write_text("")
                    subprocess.run(["bash", "-ec", probe], check=True,
                                   env=dict(os.environ, ANDROID_HOME=tmp, GITHUB_OUTPUT=str(output)))
                    self.assertEqual(output.read_text(), "" if missing else "ready=true\n")
                    if missing:
                        (root / "hidden").rename(root / missing)
