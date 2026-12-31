import os
import re
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from textwrap import dedent

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from ci_job_time import job_block
from verify_partition_coverage import verify

ROOT = Path(__file__).resolve().parents[2]
WORKFLOW = ROOT / ".github/workflows/ci.yml"


class VerifyPartitionCoverageTest(unittest.TestCase):
    def write_report(self, methods: dict[str, int], totals: str = "") -> Path:
        report = Path(self.temp_dir.name) / "report.xml"
        method_xml = "".join(
            f'<method name="{name}"><counter type="INSTRUCTION" missed="0" covered="{covered}"/></method>'
            for name, covered in methods.items()
        )
        report.write_text(
            '<report><package><class name="com/slukhayka/audiobooks/testing/PartitionCoverageProbe">'
            f"{method_xml}</class></package>{totals}</report>",
            encoding="utf-8",
        )
        return report

    def setUp(self):
        self.temp_dir = tempfile.TemporaryDirectory()

    def tearDown(self):
        self.temp_dir.cleanup()

    def test_accepts_coverage_from_all_three_partitions(self):
        report = self.write_report(
            {"pureJvm": 1, "roomRobolectric": 1, "composeRoborazzi": 1}
        )

        verify(report)

    def test_rejects_a_missing_partition_contribution(self):
        report = self.write_report(
            {"pureJvm": 1, "roomRobolectric": 0, "composeRoborazzi": 1}
        )

        with self.assertRaisesRegex(ValueError, "roomRobolectric"):
            verify(report)

    def test_verdict_parity_for_legacy_kover_bounds(self):
        # Kover 0.9.9's one-argument minBound uses LINE, even though the old
        # property was named kover.instructionThreshold. The project's
        # INSTRUCTION total is below 15% in every case.
        cases = [
            ("above both minimums", 16, 100, 10, True, 0),
            ("at both minimums", 15, 100, 9, True, 0),
            ("below line minimum", 14, 100, 10, True, 1),
            ("below branch minimum", 16, 100, 8, True, 1),
            ("round up to line minimum", 299_999, 2_000_000, 10, True, 0),
            ("round down below line minimum", 299_998, 2_000_000, 10, True, 1),
            ("missing partition contribution", 16, 100, 10, False, 1),
        ]
        for case, lines, line_total, branches, has_robolectric, legacy_verdict in cases:
            with self.subTest(case=case):
                report = self.write_report(
                    {"pureJvm": 1, "roomRobolectric": int(has_robolectric), "composeRoborazzi": 1},
                    f'<counter type="LINE" covered="{lines}" missed="{line_total - lines}"/>'
                    f'<counter type="BRANCH" covered="{branches}" missed="{100 - branches}"/>'
                    '<counter type="INSTRUCTION" covered="3" missed="97"/>',
                )
                result = subprocess.run(
                    [sys.executable, ROOT / "scripts/verify_partition_coverage.py", report, "--ci-thresholds"],
                    capture_output=True,
                    text=True,
                )
                self.assertEqual(legacy_verdict, result.returncode, result.stderr)

    def test_verdict_parity_requires_complete_reports_at_run_revision(self):
        job = "\n".join(job_block(WORKFLOW.read_text(), "coverage"))
        steps = dict(re.findall(r"^      - name: ([^\n]+)\n(.*?)(?=^      - name: |\Z)", job, re.M | re.S))
        # Without a token override download-artifact uses the current run.
        # A previous run's coverage files cannot satisfy this job's inventory.
        download = steps["Download all partition coverage"]
        self.assertIn("uses: actions/download-artifact@", download)
        self.assertNotRegex(download, r"(?m)^\s+(github-token|run-id|repository):")
        command = steps["Require all partition reports"].split("        run: ", 1)[1]
        command = dedent(command.removeprefix("|\n"))

        root = Path(self.temp_dir.name)
        # The pre-commit hook can export Git paths for the outer worktree.
        env = {key: value for key, value in os.environ.items() if not key.startswith("GIT_")}
        subprocess.run(["git", "init", "-q", root], env=env, check=True)
        for message in ("workflow run revision", "foreign revision"):
            subprocess.run(
                ["git", "-c", "user.name=Coverage test", "-c", "user.email=coverage@example.com",
                 "commit", "-qm", message, "--allow-empty", "--no-gpg-sign"],
                cwd=root,
                env=env,
                check=True,
            )
        revision, foreign = subprocess.check_output(
            ["git", "rev-parse", "HEAD^", "HEAD"], cwd=root, env=env, text=True,
        ).splitlines()
        subprocess.run(["git", "checkout", "-q", "--detach", revision], cwd=root, env=env, check=True)
        reports = root / "app/build/kover/ci"
        reports.mkdir(parents=True)
        for shard in range(10):
            (reports / f"{shard}.ic").touch()

        def verdict(expected_revision: str) -> int:
            return subprocess.run(
                ["bash", "-eo", "pipefail", "-c", command],
                cwd=root,
                env={**env, "GITHUB_SHA": expected_revision},
                capture_output=True,
                text=True,
            ).returncode

        self.assertEqual(0, verdict(revision))
        self.assertEqual(1, verdict(foreign))
        (reports / "9.ic").unlink()
        self.assertEqual(1, verdict(revision))


if __name__ == "__main__":
    unittest.main()
