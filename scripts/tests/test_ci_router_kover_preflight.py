import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


SCRIPT = Path(__file__).resolve().parents[1] / "ci_router_kover_preflight.py"
WITNESS = "com/slukhayka/audiobooks/data/metadata/StoredMetadataScrub"


class KoverPreflightTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.temp = Path(temporary.name).resolve()
        git_local = subprocess.check_output(["git", "rev-parse", "--local-env-vars"], text=True).split()
        self.env = {key: value for key, value in os.environ.items() if key not in git_local}
        self.root = self.temp / "checkout"
        self.root.mkdir()
        self.git("init", "-q")
        self.git("-c", "user.name=CI", "-c", "user.email=ci@example.com",
                 "commit", "-qm", "Pilot", "--allow-empty")
        self.merge = self.git("rev-parse", "HEAD").strip()
        self.candidate = self.temp / "candidate"
        self.files = {
            "test-results/testDebugUnitTest/TEST-Probe.xml": b"<testsuite/>",
            "kover/partition/native-sdk36.ic": b"verified candidate bytes",
            "test-worker-identities.tsv": b"123\tsdk=36;sqlite=framework\n",
        }
        for name, data in self.files.items():
            path = self.candidate / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(data)
        self.adopted = self.temp / "router-sdk36-adopted"
        self.output = self.temp / "github-output"

    def git(self, *args):
        return subprocess.check_output(
            ["git", "-c", "core.hooksPath=/dev/null", *args], cwd=self.root, env=self.env, text=True,
        )

    def fake_gradle(self, xml, exit_code=0, extra=""):
        wrapper = self.root / "gradlew"
        wrapper.write_text(f"""#!{sys.executable}
from pathlib import Path
import sys

args = sys.argv[1:]
assert args[0] == ':app:koverXmlReportDebug'
assert args[args.index('-x') + 1] == ':app:testDebugUnitTest'
assert {{'--no-build-cache', '--no-configuration-cache', '--no-daemon'}} <= set(args)
candidate = Path(next(a.split('=', 1)[1] for a in args if a.startswith('-Pkover.additionalBinaryReportsDir=')))
output = Path(next(a.split('=', 1)[1] for a in args if a.startswith('-Prouter.sdk36PreflightXml=')))
assert list(candidate.iterdir()) == [candidate / 'native-sdk36.ic']
assert (candidate / 'native-sdk36.ic').read_bytes() == b'verified candidate bytes'
assert not output.exists()
{extra}
if {xml is not None!r}:
    output.write_text({xml!r})
sys.exit({exit_code})
""")
        wrapper.chmod(0o755)

    def run_preflight(self, **overrides):
        return subprocess.run([sys.executable, str(SCRIPT)], cwd=self.root, env={
            **self.env,
            "ROUTER_JVM_CANDIDATE": str(self.candidate),
            "ROUTER_JVM_PILOT_MODE": "accept",
            "ROUTER_JVM_PILOT_MERGE": self.merge,
            "GITHUB_SHA": self.merge,
            "GITHUB_OUTPUT": str(self.output),
            "RUNNER_TEMP": str(self.temp),
            **overrides,
        }, capture_output=True, text=True)

    @staticmethod
    def report(covered=1, name=WITNESS):
        return (f'<report><package><class name="{name}"><method name="scrubOnce">'
                f'<counter type="INSTRUCTION" covered="{covered}"/>'
                '</method></class></package></report>')

    def test_publishes_all_three_reports_after_the_candidate_contributes(self):
        self.fake_gradle(self.report())
        result = self.run_preflight()
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(f"reports={self.adopted}\n", self.output.read_text())
        self.assertFalse(self.candidate.exists())
        self.assertEqual(self.files, {
            str(path.relative_to(self.adopted)): path.read_bytes()
            for path in self.adopted.rglob("*") if path.is_file()
        })

    def test_bad_or_missing_kover_output_never_becomes_uploadable(self):
        for xml, exit_code in (
            (None, 0), ("<report>", 0), (self.report(0), 0),
            (self.report(name="other/Product"), 0), (self.report(), 1),
        ):
            with self.subTest(xml=xml, exit_code=exit_code):
                self.fake_gradle(xml, exit_code)
                result = self.run_preflight()
                self.assertEqual(1, result.returncode, result.stdout)
                self.assertEqual("", self.output.read_text())
                self.assertFalse(self.adopted.exists())
                self.assertTrue(self.candidate.is_dir())

    def test_requires_an_exact_clean_checkout_and_explicit_accept_mode(self):
        for overrides in (
            {"ROUTER_JVM_PILOT_MODE": ""}, {"ROUTER_JVM_PILOT_MODE": "ACCEPT"},
            {"ROUTER_JVM_PILOT_MERGE": "a" * 40},
            {"GITHUB_SHA": "a" * 40, "ROUTER_JVM_PILOT_MERGE": "a" * 40},
        ):
            with self.subTest(overrides=overrides):
                result = self.run_preflight(**overrides)
                self.assertEqual(1, result.returncode, result.stdout)
                self.assertNotIn("No such file or directory: './gradlew'", result.stderr)
                self.assertFalse(self.adopted.exists())

        tracked = self.root / "build.gradle.kts"
        tracked.write_text("before")
        self.git("add", tracked.name)
        self.git("-c", "user.name=CI", "-c", "user.email=ci@example.com",
                 "commit", "-qm", "Gradle settings")
        self.merge = self.git("rev-parse", "HEAD").strip()
        tracked.write_text("after")
        self.fake_gradle(self.report())
        self.assertEqual(1, self.run_preflight().returncode)
        self.assertFalse(self.adopted.exists())

    def test_reports_must_still_match_when_gradle_finishes(self):
        for relative in ("kover/partition/native-sdk36.ic", "test-worker-identities.tsv"):
            with self.subTest(relative=relative):
                self.fake_gradle(self.report(), extra=f"Path({str(self.candidate / relative)!r}).write_bytes(b'other')")
                self.assertEqual(1, self.run_preflight().returncode)
                self.assertFalse(self.adopted.exists())
                (self.candidate / relative).write_bytes(self.files[relative])
