from pathlib import Path
import hashlib
import re
import subprocess
import tempfile
import unittest


WORKFLOW = Path(__file__).resolve().parents[2] / ".github/workflows/ci.yml"


class ModelCacheTest(unittest.TestCase):
    def stage(self, root):
        scripts = root / "scripts"
        scripts.mkdir()
        (scripts / "e5-assets.sh").write_bytes((WORKFLOW.parents[2] / "scripts/e5-assets.sh").read_bytes())
        mirror = root / "mirror"
        (mirror / "onnx").mkdir(parents=True)
        (mirror / "onnx/model_quantized.onnx").write_bytes(b"model")
        (mirror / "tokenizer.json").write_bytes(b"tokenizer")
        (scripts / "e5-assets.sha256").write_text(
            f"{hashlib.sha256(b'model').hexdigest()}  model.onnx\n"
            f"{hashlib.sha256(b'tokenizer').hexdigest()}  tokenizer.json\n"
        )
        return mirror

    def test_bad_download_never_replaces_cache_and_retry_repairs_it(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            mirror = self.stage(root)
            helper = root / "scripts/e5-assets.sh"
            helper.write_text(re.sub(r"https://huggingface.co/[^\s]+", mirror.as_uri(), helper.read_text()))
            assets = root / "app/src/main/assets/models/e5"
            assets.mkdir(parents=True)
            model = assets / "model.onnx"
            model.write_bytes(b"old")
            source = mirror / "onnx/model_quantized.onnx"
            for bad in (b"503 Service unavailable", None):
                if bad is None:
                    source.unlink()
                else:
                    source.write_bytes(bad)
                result = subprocess.run(["bash", helper, "download"], cwd=root, capture_output=True)
                self.assertNotEqual(0, result.returncode)
                self.assertEqual(b"old", model.read_bytes())
            source.write_bytes(b"model")
            subprocess.run(["bash", helper, "download"], cwd=root, check=True)
            self.assertEqual(b"model", model.read_bytes())
            self.assertEqual(b"tokenizer", (assets / "tokenizer.json").read_bytes())
            source.unlink()
            subprocess.run(["bash", helper, "download"], cwd=root, check=True)
            subprocess.run(["bash", helper, "verify"], cwd=root, check=True)

    def test_bad_second_asset_preserves_the_installed_pair(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            mirror = self.stage(root)
            helper = root / "scripts/e5-assets.sh"
            helper.write_text(re.sub(r"https://huggingface.co/[^\s]+", mirror.as_uri(), helper.read_text()))
            assets = root / "app/src/main/assets/models/e5"
            assets.mkdir(parents=True)
            (assets / "model.onnx").write_bytes(b"old model")
            (assets / "tokenizer.json").write_bytes(b"old tokenizer")
            (mirror / "tokenizer.json").write_bytes(b"corrupt")
            result = subprocess.run(["bash", helper, "download"], cwd=root, capture_output=True)
            self.assertNotEqual(0, result.returncode)
            self.assertEqual(b"old model", (assets / "model.onnx").read_bytes())
            self.assertEqual(b"old tokenizer", (assets / "tokenizer.json").read_bytes())

    def test_only_complete_cache_skips_gradle(self):
        workflow = WORKFLOW.read_text()
        for job in ("coverage", "recommendation-eval", "signed-smoke-apk"):
            body = workflow.split(f"\n  {job}:\n", 1)[1]
            steps = re.split(r"^  [\w-]+:", body, maxsplit=1, flags=re.M)[0]
            section = steps.split("      - name: Download e5 model\n", 1)[1]
            step = section.split("\n\n", 1)[0].split("        run: ", 1)[1]
            script = step.removeprefix("|\n")
            for model, tokenizer in ((False, False), (True, False), (False, True), (True, True), ("bad", True), (True, "bad")):
                with self.subTest(job=job, model=model, tokenizer=tokenizer), tempfile.TemporaryDirectory() as tmp:
                    root = Path(tmp)
                    self.stage(root)
                    assets = root / "app/src/main/assets/models/e5"
                    assets.mkdir(parents=True)
                    if model:
                        (assets / "model.onnx").write_bytes(b"model" if model is True else b"error")
                    if tokenizer:
                        (assets / "tokenizer.json").write_bytes(b"tokenizer" if tokenizer is True else b"error")
                    # No wrapper in this temporary checkout. A cache miss must
                    # attempt the download and propagate Bash's command failure.
                    result = subprocess.run(
                        ["bash", "-exc", script], cwd=root, text=True, capture_output=True,
                        env={"PATH": "/usr/bin:/bin", "LC_ALL": "C"},
                    )
                    if model is True and tokenizer is True:
                        self.assertEqual(0, result.returncode, result.stderr)
                        self.assertNotIn("./gradlew", result.stderr)
                    else:
                        self.assertNotEqual(0, result.returncode, result.stderr)
                        self.assertIn("./gradlew :app:downloadE5Model", result.stderr)
