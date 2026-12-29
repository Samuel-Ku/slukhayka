import os
from pathlib import Path
import subprocess
import tempfile
import unittest


WORKFLOW = Path(__file__).resolve().parents[2] / ".github/workflows/ci.yml"
RELEASE = ".github/workflows/release-approved-candidate.yml"


class CIPathScopeTest(unittest.TestCase):
    def setUp(self):
        scratch = tempfile.TemporaryDirectory()
        self.addCleanup(scratch.cleanup)
        self.root = Path(scratch.name)
        self.env = {key: value for key, value in os.environ.items() if not key.startswith("GIT_")}
        self.git("init", "-q")
        self.write("app/AndroidManifest.xml", "manifest")
        self.base = self.commit()

    def git(self, *args):
        return subprocess.check_output(["git", *args], cwd=self.root, env=self.env, text=True).strip()

    def write(self, name, content):
        path = self.root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content)

    def commit(self):
        self.git("add", "-A")
        self.git("-c", "user.name=test", "-c", "user.email=test@example.com", "commit", "-qm", "test")
        return self.git("rev-parse", "HEAD")

    def classify(self, head):
        workflow = WORKFLOW.read_text()
        section = workflow.split("\n  classify:\n", 1)[1].split("\n  lint:\n", 1)[0]
        script = "\n".join(line[10:] for line in section.split("        run: |\n", 1)[1].splitlines())
        replacements = {"github.event_name": "pull_request",
                        "github.event.pull_request.base.sha": self.base,
                        "github.event.pull_request.head.sha": head}
        for key, value in replacements.items():
            script = script.replace("${{ " + key + " }}", value)
        output = self.root / ".git" / "classification"
        subprocess.run(["bash", "-c", script], cwd=self.root,
                       env={**self.env, "GITHUB_OUTPUT": str(output)}, check=True)
        return dict(line.split("=", 1) for line in output.read_text().splitlines())

    def test_only_the_approved_candidate_workflow_skips_android(self):
        self.write(RELEASE, "release")
        self.assertEqual({"android": "false", "web": "false"}, self.classify(self.commit()))
        self.write(".github/workflows/review-gate.yml", "review")
        self.assertEqual("true", self.classify(self.commit())["android"])

    def test_renaming_an_android_file_to_an_excluded_path_preserves_android_checks(self):
        (self.root / ".github/workflows").mkdir(parents=True)
        (self.root / "app/AndroidManifest.xml").rename(self.root / RELEASE)
        self.assertEqual("true", self.classify(self.commit())["android"])

    def test_web_frontend_keeps_web_checks_and_skips_android(self):
        self.write("web/src/App.tsx", "ui")
        self.write("docs/change.md", "notes")
        self.assertEqual({"android": "false", "web": "true"}, self.classify(self.commit()))
        self.write("app/build.gradle.kts", "android")
        self.assertEqual({"android": "true", "web": "true"}, self.classify(self.commit()))

    def test_worker_fixtures_are_inputs_to_android_tests(self):
        self.write("web/src/worker/fixtures/soundbooks-categories.html", "genres")
        self.assertEqual({"android": "true", "web": "true"}, self.classify(self.commit()))

    def test_e5_asset_inputs_trigger_android_verification(self):
        for suffix in ("sh", "sha256"):
            self.write("scripts/e5-assets." + suffix, "changed")
            self.assertEqual({"android": "true", "web": "false"}, self.classify(self.commit()))
            self.base = self.git("rev-parse", "HEAD")

    def test_move_from_android_to_web_still_checks_both(self):
        (self.root / "web").mkdir()
        (self.root / "app/AndroidManifest.xml").rename(self.root / "web/index.html")
        self.assertEqual({"android": "true", "web": "true"}, self.classify(self.commit()))

    def test_empty_diff_fails_open_to_both_suites(self):
        self.assertEqual({"android": "true", "web": "true"}, self.classify(self.base))

    def test_unicode_frontend_path_runs_web(self):
        self.write("web/src/книга.ts", "book")
        self.assertEqual({"android": "false", "web": "true"}, self.classify(self.commit()))

    def test_quoted_path_keeps_both_checks(self):
        self.write("web/src/tab\tname.ts", "book")
        self.assertEqual({"android": "true", "web": "true"}, self.classify(self.commit()))
