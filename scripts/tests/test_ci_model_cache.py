from pathlib import Path
import re
import subprocess
import tempfile
import unittest


WORKFLOW = Path(__file__).resolve().parents[2] / ".github/workflows/ci.yml"


class ModelCacheTest(unittest.TestCase):
    def test_only_complete_cache_skips_gradle(self):
        workflow = WORKFLOW.read_text()
        for job in ("coverage", "recommendation-eval", "signed-smoke-apk"):
            body = workflow.split(f"\n  {job}:\n", 1)[1]
            steps = re.split(r"^  [\w-]+:", body, maxsplit=1, flags=re.M)[0]
            section = steps.split("      - name: Download e5 model\n", 1)[1]
            step = section.split("\n\n", 1)[0].split("        run: ", 1)[1]
            script = step.removeprefix("|\n")
            for model, tokenizer in ((False, False), (True, False), (False, True), (True, True)):
                with self.subTest(job=job, model=model, tokenizer=tokenizer), tempfile.TemporaryDirectory() as tmp:
                    root = Path(tmp)
                    assets = root / "app/src/main/assets/models/e5"
                    assets.mkdir(parents=True)
                    if model:
                        (assets / "model.onnx").touch()
                    if tokenizer:
                        (assets / "tokenizer.json").touch()
                    # No wrapper in this temporary checkout. A cache miss must
                    # attempt the download and propagate Bash's command failure.
                    result = subprocess.run(
                        ["bash", "-exc", script], cwd=root, text=True, capture_output=True,
                        env={"PATH": "/usr/bin:/bin", "LC_ALL": "C"},
                    )
                    if model and tokenizer:
                        self.assertEqual(0, result.returncode, result.stderr)
                        self.assertNotIn("./gradlew", result.stderr)
                    else:
                        self.assertNotEqual(0, result.returncode, result.stderr)
                        self.assertIn("./gradlew :app:downloadE5Model", result.stderr)
