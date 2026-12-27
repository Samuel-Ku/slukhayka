from pathlib import Path
import subprocess
import tempfile
import unittest


WORKFLOW = Path(__file__).resolve().parents[2] / ".github/workflows/ci.yml"


class ModelCacheTest(unittest.TestCase):
    def test_only_complete_cache_skips_gradle(self):
        workflow = WORKFLOW.read_text()
        for job in ("coverage", "recommendation-eval", "signed-smoke-apk"):
            section = workflow.split(f"\n  {job}:\n", 1)[1].split("      - name: Download e5 model\n", 1)[1]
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
                    gradle = root / "gradlew"
                    gradle.write_text('#!/bin/sh\necho "$@"\nexit 17\n')
                    gradle.chmod(0o755)
                    result = subprocess.run(["bash", "-ec", script], cwd=root, text=True, capture_output=True)
                    if model and tokenizer:
                        self.assertEqual(0, result.returncode, result.stderr)
                        self.assertEqual("", result.stdout)
                    else:
                        self.assertEqual(17, result.returncode, result.stderr)
                        self.assertIn(":app:downloadE5Model", result.stdout)
