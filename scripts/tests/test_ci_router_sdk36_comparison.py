"""Read-only порівняння SDK 36: фікстура без мережі й без записів у GitHub.

Фікстура віддає повний набір відповідей Actions API для стандартного й
пілотного прогонів: run/jobs, Pure JVM job log з exact base/head/merge SHA,
артефакти з digest-ами, owner receipt, publisher run і outer carrier. Кожен
тест змінює одну річ і перевіряє, що невірний merge SHA, неповні докази,
застаріла квитанція, пілотний fallback або розбіжність результатів дають
`blocked`/`mismatch`, а не зелений `comparable`.
"""

from __future__ import annotations

import contextlib
import hashlib
import io
import json
import sys
import tempfile
import unittest
import unittest.mock
from datetime import datetime, timedelta, timezone
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile

REPO_ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO_ROOT / "scripts"))

import ci_router_sdk36_comparison as cmp  # noqa: E402
from ci_router_receipt import JvmReceiptScope, jvm_receipt_description  # noqa: E402


REPO = "Samuel-Ku/slukhayka"
OWNER = {"login": "Samuel-Ku"}
BASE = "a" * 40
HEAD = "b" * 40
MERGE = "c" * 40
OTHER_MERGE = "e" * 40
PUBLISHER_SHA = "d" * 40
PUBLISHER_ID = 456
PUB_ARTIFACT_ID = 999
REPO_ID = 1315901117
PROBE = "com.slukhayka.audiobooks.data.metadata.StoredMetadataScrubRoomTest"
OTHER = "com.slukhayka.audiobooks.data.fixture.InventoryTest"
CLASSES = tuple(sorted((OTHER, PROBE)))
START = datetime(2027, 1, 1, tzinfo=timezone.utc)


def iso(seconds: int) -> str:
    return (START + timedelta(seconds=seconds)).strftime("%Y-%m-%dT%H:%M:%SZ")


def archive(members: dict[str, bytes]) -> bytes:
    stream = io.BytesIO()
    with ZipFile(stream, "w", compression=ZIP_DEFLATED) as bundle:
        for name, body in members.items():
            bundle.writestr(name, body)
    return stream.getvalue()


def coverage_bytes(test_name: bytes = b"") -> bytes:
    # IntelliJ report v1: one class, method and covered line, no extra sections.
    def string(value: bytes) -> bytes:
        return bytes([len(value)]) + value

    return (
        b"\x01" + string(b"com.slukhayka.Fixture") + b"\x00\x01" + string(b"run()V")
        + b"\x01\x05" + string(test_name) + b"\x01\x00\x00\x01"
        + string(b"1.0.765") + b"\x00"
    )


def suite_xml(class_name: str, tests: int, *, sanitized: bool, failures: int = 0) -> bytes:
    cases = []
    for index in range(tests):
        test_name = f"test-{index + 1}" if sanitized else f"works {index + 1}"
        marker = '<failure message="boom"/>' if index == 0 and failures else ""
        cases.append(
            f'<testcase classname="{class_name}" name="{test_name}">{marker}</testcase>'
        )
    return (
        f'<testsuite name="{class_name}" tests="{tests}" skipped="0" '
        f'failures="{failures}" errors="0">' + "".join(cases) + "</testsuite>"
    ).encode()


def junit_artifact(counts: dict[str, int], *, sanitized: bool, binary: bool = False) -> bytes:
    members = {
        f"testDebugUnitTest/TEST-{name}.xml": suite_xml(name, tests, sanitized=sanitized)
        for name, tests in counts.items()
    }
    if binary:
        members["testDebugUnitTest/binary/output-events.bin"] = b"binary"
    return archive(members)


REPORT_XML = b"""<?xml version="1.0" encoding="UTF-8"?>
<report name="Kover Gradle Plugin XML report for :app">
  <package name="com/slukhayka/audiobooks/testing">
    <class name="com/slukhayka/audiobooks/testing/PartitionCoverageProbe">
      <method name="pureJvm"><counter type="INSTRUCTION" missed="0" covered="1"/></method>
      <method name="roomRobolectric"><counter type="INSTRUCTION" missed="0" covered="1"/></method>
      <method name="composeRoborazzi"><counter type="INSTRUCTION" missed="0" covered="1"/></method>
    </class>
  </package>
  <counter type="INSTRUCTION" covered="3" missed="97"/>
  <counter type="BRANCH" covered="10" missed="90"/>
  <counter type="LINE" covered="16" missed="84"/>
</report>
"""


def json_bytes(value) -> bytes:
    return json.dumps(value).encode("utf-8")


class ComparisonFixture(unittest.TestCase):
    def setUp(self):
        self.standard_id = 101
        self.pilot_id = 202
        self.revisions = {
            self.standard_id: {"base": BASE, "head": HEAD, "merge": MERGE, "pr": 2349},
            self.pilot_id: {"base": BASE, "head": HEAD, "merge": MERGE, "pr": 2349},
        }
        self.run_fields = {
            self.standard_id: {
                "attempt": 1, "event": "pull_request", "path": ".github/workflows/ci.yml",
                "status": "completed", "conclusion": "success", "head_branch": "ci/test",
                "created": 0, "updated": 240,
            },
            self.pilot_id: {
                "attempt": 1, "event": "pull_request", "path": ".github/workflows/ci.yml",
                "status": "completed", "conclusion": "success", "head_branch": "ci/test",
                "created": 0, "updated": 160,
            },
        }
        self.group_times = {
            self.standard_id: (20, 120),
            self.pilot_id: (10, 40),
        }
        self.other_times = {
            self.standard_id: {"second": (20, 140), "kover": (140, 180)},
            self.pilot_id: {"second": (40, 140), "kover": (140, 160)},
        }
        self.step_conclusions = {
            self.standard_id: {
                "Receive SDK 36 evidence": "skipped",
                "Preflight SDK 36 candidate with Kover": "skipped",
                "Run Room native SDK 36": "success",
                "Upload worker-identity fragment": "success",
                "Upload partition coverage": "success",
                "Upload test results": "success",
            },
            self.pilot_id: {
                "Receive SDK 36 evidence": "success",
                "Preflight SDK 36 candidate with Kover": "success",
                "Run Room native SDK 36": "skipped",
                "Upload worker-identity fragment": "success",
                "Upload partition coverage": "success",
                "Upload test results": "success",
            },
        }
        self.receipt_present = True
        self.receipt_status_override: dict = {}
        self.receipt_time = iso(5)
        self.publisher_overrides: dict = {}
        self.omit_artifacts: set[tuple[int, str]] = set()
        self.artifact_overrides: dict[tuple[int, str], bytes] = {}
        self.artifact_meta: dict[tuple[int, str], dict] = {}
        self.artifact_data: dict[tuple[int, str], bytes] = {}
        self.standard_counts = {OTHER: 2, PROBE: 1}
        self.pilot_counts = {OTHER: 2, PROBE: 1}
        self.default_artifact_data()
        self.carrier_classes = CLASSES
        self.rebuild()

    def default_artifact_data(self):
        for run_id, counts, sanitized in (
            (self.standard_id, self.standard_counts, False),
            (self.pilot_id, self.pilot_counts, True),
        ):
            self.artifact_data[(run_id, cmp.TEST_RESULTS)] = junit_artifact(
                counts, sanitized=sanitized, binary=not sanitized
            )
            self.artifact_data[(run_id, cmp.KOVER36)] = archive({
                "native-sdk36.ic": coverage_bytes()
            })
            self.artifact_data[(run_id, cmp.KOVER36_2)] = archive({
                "native-sdk36-2.ic": b"opaque shard one"
            })
            self.artifact_data[(run_id, cmp.KOVER_XML)] = archive({"report.xml": REPORT_XML})
            pid35 = "3456" if run_id == self.standard_id else "4567"
            pid36 = "123" if run_id == self.standard_id else "124"
            self.artifact_data[(run_id, cmp.WORKER35)] = archive({
                "test-worker-identities.tsv":
                    f"{pid35}\tsdk=35;sqlite=framework\n".encode()
            })
            self.artifact_data[(run_id, cmp.WORKER36)] = archive({
                "test-worker-identities.tsv":
                    f"{pid36}\tsdk=36;sqlite=framework\n".encode()
            })
            for name in cmp.PARTITION_COVERAGE_ARTIFACTS:
                self.artifact_data.setdefault((run_id, name), b"opaque partition bytes")

    def merge_log(self, revision: dict) -> bytes:
        return (
            "2027-01-01T00:00:00Z [command]/usr/bin/git fetch origin "
            f"+{revision['merge']}:refs/remotes/pull/{revision['pr']}/merge\n"
            f"HEAD is now at {revision['merge'][:7]} Merge {revision['head']} "
            f"into {revision['base']}\n"
        ).encode()

    def carrier_description(self) -> str:
        reports = {}
        with tempfile.TemporaryDirectory() as temporary:
            for kind in ("test-results", "kover", "worker-ids"):
                name = f"{kind}-{cmp.GROUP}"
                path = Path(temporary) / name
                path.write_bytes(self.artifact_data[(self.pilot_id, name)])
                reports[name] = path
            scope = JvmReceiptScope(
                self.revisions[self.pilot_id]["merge"], self.pilot_id, 1,
                cmp.GROUP, self.carrier_classes, True,
            )
            return jvm_receipt_description(scope, reports)

    def steps_for(self, run_id: int, name: str, start: int, end: int):
        if name == cmp.JOB_NAME:
            return [
                {
                    "number": index + 1,
                    "name": step,
                    "status": "completed",
                    "conclusion": self.step_conclusions[run_id][step],
                    "started_at": iso(start),
                    "completed_at": iso(end),
                }
                for index, step in enumerate(cmp.INSPECTED_STEPS)
            ]
        if name == cmp.COVERAGE_JOB:
            return [{
                "number": 1,
                "name": "Generate merged reports and enforce thresholds",
                "status": "completed",
                "conclusion": "success",
                "started_at": iso(start),
                "completed_at": iso(end),
            }]
        return [{
            "number": 1,
            "name": "Run guard",
            "status": "completed",
            "conclusion": "success",
            "started_at": iso(start),
            "completed_at": iso(end),
        }]

    def rebuild(self):
        self.responses: dict[str, bytes] = {}
        carrier = archive({
            f"test-results-{cmp.GROUP}.zip": self.artifact_data[(self.pilot_id, cmp.TEST_RESULTS)],
            f"kover-{cmp.GROUP}.zip": self.artifact_data[(self.pilot_id, cmp.KOVER36)],
            f"worker-ids-{cmp.GROUP}.zip": self.artifact_data[(self.pilot_id, cmp.WORKER36)],
        })
        self.outer_carrier = carrier
        description = self.carrier_description()

        for run_id in (self.standard_id, self.pilot_id):
            revision = self.revisions[run_id]
            fields = self.run_fields[run_id]
            run = {
                "id": run_id,
                "path": fields["path"],
                "event": fields["event"],
                "status": fields["status"],
                "conclusion": fields["conclusion"],
                "run_attempt": fields["attempt"],
                "head_sha": revision["head"],
                "head_branch": fields["head_branch"],
                "created_at": iso(fields["created"]),
                "updated_at": iso(fields["updated"]),
                "repository": {"id": REPO_ID, "full_name": REPO},
                "head_repository": {"id": REPO_ID, "full_name": REPO},
                "pull_requests": [],
            }
            self.responses[f"repos/{REPO}/actions/runs/{run_id}"] = json_bytes(run)
            jobs = []
            for index, job_name in enumerate(cmp.REQUIRED_JOBS):
                if job_name == cmp.JOB_NAME:
                    start, end = self.group_times[run_id]
                elif job_name == cmp.SECOND_SHARD_JOB:
                    start, end = self.other_times[run_id]["second"]
                elif job_name == cmp.COVERAGE_JOB:
                    start, end = self.other_times[run_id]["kover"]
                else:
                    start, end = 1, 2
                job_id = run_id * 1000 + index + 1
                job = {
                    "id": job_id,
                    "run_id": run_id,
                    "run_attempt": 1,
                    "head_sha": revision["head"],
                    "name": job_name,
                    "status": "completed",
                    "conclusion": "success",
                    "started_at": iso(start),
                    "completed_at": iso(end),
                    "steps": self.steps_for(run_id, job_name, start, end),
                }
                jobs.append(job)
                if job_name == cmp.PURE_JVM_JOB:
                    self.responses[
                        f"repos/{REPO}/actions/jobs/{job_id}/logs"
                    ] = self.merge_log(revision)
            self.responses[
                f"repos/{REPO}/actions/runs/{run_id}/attempts/1/jobs?per_page=100"
            ] = json_bytes({"total_count": len(jobs), "jobs": jobs})
            artifact_rows = []
            for index, name in enumerate(sorted(cmp.REQUIRED_ARTIFACTS)):
                if (run_id, name) in self.omit_artifacts:
                    continue
                body = self.artifact_overrides.get((run_id, name))
                if body is None:
                    body = self.artifact_data.get((run_id, name))
                if body is None:
                    continue
                artifact_id = 100000 + run_id * 100 + index
                metadata = {
                    "id": artifact_id,
                    "name": name,
                    "expired": False,
                    "size_in_bytes": len(body),
                    "digest": "sha256:" + hashlib.sha256(body).hexdigest(),
                    "workflow_run": {
                        "id": run_id,
                        "head_sha": revision["head"],
                        "head_branch": fields["head_branch"],
                        "repository_id": REPO_ID,
                        "head_repository_id": REPO_ID,
                    },
                }
                metadata.update(self.artifact_meta.get((run_id, name), {}))
                artifact_rows.append(metadata)
                self.responses[
                    f"repos/{REPO}/actions/artifacts/{artifact_id}/zip"
                ] = body
            self.responses[
                f"repos/{REPO}/actions/runs/{run_id}/artifacts?per_page=100"
            ] = json_bytes({"total_count": len(artifact_rows), "artifacts": artifact_rows})

        pilot_revision = self.revisions[self.pilot_id]
        statuses = []
        if self.receipt_present:
            status = {
                "context": f"router-v5/{self.pilot_id}/1/{cmp.GROUP}",
                "sha": pilot_revision["merge"],
                "state": "success",
                "creator": OWNER.copy(),
                "target_url": f"https://github.com/{REPO}/actions/runs/{PUBLISHER_ID}",
                "description": description,
                "created_at": self.receipt_time,
                "updated_at": self.receipt_time,
            }
            status.update(self.receipt_status_override)
            statuses.append(status)
        self.responses[
            f"repos/{REPO}/commits/{pilot_revision['merge']}/statuses?per_page=100"
        ] = json_bytes(statuses)

        publisher = {
            "id": PUBLISHER_ID,
            "path": ".github/workflows/router-jvm-evidence.yml",
            "head_branch": "main",
            "head_sha": PUBLISHER_SHA,
            "event": "workflow_dispatch",
            "run_attempt": 1,
            "status": "completed",
            "conclusion": "success",
            "display_title": (
                f"SDK 36 evidence for public run {self.pilot_id} / "
                f"{pilot_revision['merge']}"
            ),
            "actor": OWNER.copy(),
            "triggering_actor": OWNER.copy(),
            "repository": {"id": REPO_ID, "full_name": REPO},
            "head_repository": {"id": REPO_ID, "full_name": REPO},
        }
        publisher.update(self.publisher_overrides)
        self.responses[f"repos/{REPO}/actions/runs/{PUBLISHER_ID}"] = json_bytes(publisher)
        self.responses[f"repos/{REPO}/branches/main"] = json_bytes(
            {"name": "main", "protected": True}
        )
        self.responses[f"repos/{REPO}/compare/{PUBLISHER_SHA}...main?per_page=1"] = json_bytes(
            {"status": "ahead"}
        )
        carrier_meta = {
            "id": PUB_ARTIFACT_ID,
            "name": "sdk36-evidence",
            "expired": False,
            "size_in_bytes": len(carrier),
            "digest": "sha256:" + hashlib.sha256(carrier).hexdigest(),
            "workflow_run": {
                "id": PUBLISHER_ID,
                "head_sha": PUBLISHER_SHA,
                "head_branch": "main",
                "repository_id": REPO_ID,
                "head_repository_id": REPO_ID,
            },
        }
        self.responses[
            f"repos/{REPO}/actions/runs/{PUBLISHER_ID}/artifacts"
            "?name=sdk36-evidence&per_page=100"
        ] = json_bytes({"total_count": 1, "artifacts": [carrier_meta]})
        self.responses[f"repos/{REPO}/actions/artifacts/{PUB_ARTIFACT_ID}/zip"] = carrier
        self.calls = []

    def fetch(self, endpoint: str, *, allow_escape: bool = False) -> bytes:
        self.calls.append((endpoint, allow_escape))
        if endpoint not in self.responses:
            raise AssertionError(f"unexpected endpoint: {endpoint}")
        return self.responses[endpoint]

    def compare(self) -> dict:
        return cmp.compare_runs(
            self.standard_id, self.pilot_id, repo=REPO, fetch=self.fetch
        )

    def replace_artifact(self, run_id: int, name: str, body: bytes) -> None:
        self.artifact_overrides[(run_id, name)] = body
        self.rebuild()

    def set_pilot_junit(self, counts: dict[str, int], *, sanitized=True,
                        failures: int = 0) -> None:
        members = {
            f"testDebugUnitTest/TEST-{name}.xml":
                suite_xml(name, tests, sanitized=sanitized, failures=failures)
            for name, tests in counts.items()
        }
        self.replace_artifact(self.pilot_id, cmp.TEST_RESULTS, archive(members))


class MatchingPairTest(ComparisonFixture):
    def test_complete_matching_pair_is_comparable_with_measured_timing_delta(self):
        report = self.compare()
        self.assertEqual("comparable", report["outcome"], report["reasons"])
        self.assertEqual("prepare-next-group", report["expansionAction"])
        self.assertFalse(report["issuesMergeVerdict"])
        comparison = report["comparison"]
        for key in (
            "sameBaseSha", "sameHeadSha", "sameMergeSha", "samePrNumber",
            "sameAttempt", "sameGroup", "sameClassSet", "samePerClassCounts",
            "junitVerdictsMatch", "workerIdentitiesMatch", "koverCompatible",
            "coverageReportThresholdsMatch", "sameCoverageCounters",
            "pilotReceiptVerified",
        ):
            self.assertTrue(comparison[key], key)
        timing = report["timingComparison"]
        self.assertEqual(240, timing["standardRunWallS"])
        self.assertEqual(160, timing["pilotRunWallS"])
        self.assertEqual(80, timing["runWallDeltaS"])
        self.assertEqual(100, timing["standardGroupJobS"])
        self.assertEqual(30, timing["pilotGroupJobS"])
        self.assertEqual(70, timing["groupJobDeltaS"])
        self.assertEqual(40, timing["standardKoverJobS"])
        self.assertEqual(20, timing["pilotKoverJobS"])
        self.assertEqual(20, timing["koverJobDeltaS"])
        self.assertTrue(timing["validForExpansion"])
        self.assertEqual("comparable", report["outcome"])
        self.assertEqual(
            {
                "sdk35": "3456\tsdk=35;sqlite=framework",
                "sdk36": "123\tsdk=36;sqlite=framework",
            },
            {
                "sdk35": report["runs"]["standard"]["workers"]["sdk35"],
                "sdk36": report["runs"]["standard"]["workers"]["sdk36"],
            },
        )

    def test_cli_writes_json_and_summary_and_returns_exit_zero_on_comparable(self):
        report = self.compare()
        output = Path(tempfile.mkdtemp(prefix="router-compare-")) / "report.json"
        summary = output.parent / "summary.md"
        with unittest.mock.patch.object(cmp, "compare_runs", return_value=report):
            with contextlib.redirect_stdout(io.StringIO()):
                code = cmp.main([
                    "compare", "--standard-run", str(self.standard_id),
                    "--pilot-run", str(self.pilot_id),
                    "--output", str(output), "--summary", str(summary),
                ])
        self.assertEqual(0, code)
        self.assertEqual(report, json.loads(output.read_text(encoding="utf-8")))
        text = summary.read_text(encoding="utf-8")
        self.assertIn("не merge verdict", text)
        self.assertIn("comparable", text)

    def test_standard_fallback_path_is_accepted_only_for_standard_run(self):
        self.assertEqual(
            "success",
            self.compare()["runs"]["standard"]["steps"]["Run Room native SDK 36"],
        )
        self.assertEqual(
            "skipped",
            self.compare()["runs"]["standard"]["steps"]["Preflight SDK 36 candidate with Kover"],
        )
        self.step_conclusions[self.standard_id]["Preflight SDK 36 candidate with Kover"] = "success"
        self.step_conclusions[self.standard_id]["Run Room native SDK 36"] = "skipped"
        self.rebuild()
        report = self.compare()
        self.assertEqual("blocked", report["outcome"])
        self.assertIn("standard run adopted pilot reports", " ".join(report["reasons"]))
        self.assertEqual("stop", report["expansionAction"])


class RevisionsAndReceiptTest(ComparisonFixture):
    def test_wrong_merge_sha_blocks_pair_and_removes_timing_claim(self):
        self.revisions[self.pilot_id]["merge"] = OTHER_MERGE
        self.rebuild()
        report = self.compare()
        self.assertEqual("blocked", report["outcome"])
        self.assertFalse(report["comparison"]["sameMergeSha"])
        self.assertIsNone(report["timingComparison"])
        self.assertIn("merge SHA differs", " ".join(report["reasons"]))
        self.assertEqual("stop", report["expansionAction"])

    def test_merge_log_requires_one_exact_revision(self):
        good = (
            f"git fetch +{MERGE}:refs/remotes/pull/2349/merge\n"
            f"HEAD is now at {MERGE[:7]} Merge {HEAD} into {BASE}\n"
        )
        self.assertEqual(
            {"baseSha": BASE, "headSha": HEAD, "mergeSha": MERGE, "prNumber": 2349},
            cmp.parse_merge_log(good),
        )
        for broken in (
            "",
            good + good,
            good.replace(BASE, HEAD),
            good.replace(f"+{MERGE}", "+" + OTHER_MERGE),
            good.replace("HEAD is now at " + MERGE[:7], "HEAD is now at abcdef1"),
        ):
            with self.subTest(broken=broken[:40]), self.assertRaises(cmp.ComparisonError):
                cmp.parse_merge_log(broken)

    def test_receipt_must_be_stale_safe_and_keyed_to_exact_merge_sha(self):
        self.receipt_status_override = {"sha": OTHER_MERGE}
        self.rebuild()
        report = self.compare()
        self.assertEqual("blocked", report["outcome"])
        self.assertIn("receipt verification failed", " ".join(report["reasons"]))

    def test_stale_receipt_at_or_after_job_start_falls_back(self):
        # Pilot SDK 36 job starts at second 10; a receipt at that same second is not strictly earlier.
        self.receipt_time = iso(10)
        self.rebuild()
        report = self.compare()
        self.assertEqual("blocked", report["outcome"])
        self.assertIn("receipt verification failed", " ".join(report["reasons"]))
        self.assertFalse(report["comparison"]["pilotReceiptVerified"])

    def test_absent_or_failed_receipt_is_blocked_and_no_timing_gain_claim(self):
        self.receipt_status_override = {"state": "failure"}
        self.rebuild()
        report = self.compare()
        self.assertEqual("blocked", report["outcome"])
        self.assertFalse(report["comparison"]["pilotReceiptVerified"])
        self.assertFalse(report["timingComparison"]["validForExpansion"])
        self.receipt_present = False
        self.receipt_status_override = {}
        self.rebuild()
        report = self.compare()
        self.assertEqual("blocked", report["outcome"])
        self.assertIn("receipt verification failed", " ".join(report["reasons"]))

    def test_receipt_description_must_match_recomputed_classes_and_carrier(self):
        self.receipt_status_override = {"description": "sha256:" + "0" * 64}
        self.rebuild()
        report = self.compare()
        self.assertEqual("blocked", report["outcome"])
        self.assertIn("receipt verification failed", " ".join(report["reasons"]))
        self.assertFalse(report["comparison"]["pilotReceiptVerified"])


class IncompleteEvidenceTest(ComparisonFixture):
    def test_missing_artifact_is_blocked(self):
        self.omit_artifacts.add((self.pilot_id, cmp.TEST_RESULTS))
        self.rebuild()
        report = self.compare()
        self.assertEqual("blocked", report["outcome"])
        self.assertIn(cmp.TEST_RESULTS, " ".join(report["reasons"]))

    def test_missing_partition_artifact_is_evidence_blocker(self):
        self.omit_artifacts.add((self.standard_id, "kover-pure-jvm"))
        self.rebuild()
        report = self.compare()
        self.assertEqual("blocked", report["outcome"])
        self.assertIn("kover-pure-jvm", " ".join(report["reasons"]))
        self.assertEqual("stop", report["expansionAction"])

    def test_missing_or_extra_class_xml_is_blocked(self):
        self.set_pilot_junit({OTHER: 2})
        report = self.compare()
        self.assertEqual("blocked", report["outcome"])
        self.assertIn("invalid frozen inventory", " ".join(report["reasons"]))

        self.setUp()
        extra = archive({
            f"testDebugUnitTest/TEST-{OTHER}.xml": suite_xml(OTHER, 2, sanitized=False),
            f"testDebugUnitTest/TEST-{PROBE}.xml": suite_xml(PROBE, 1, sanitized=False),
            "testDebugUnitTest/TEST-com.slukhayka.audiobooks.data.fixture.ExtraTest.xml":
                suite_xml("com.slukhayka.audiobooks.data.fixture.ExtraTest", 1, sanitized=False),
        })
        self.replace_artifact(self.standard_id, cmp.TEST_RESULTS, extra)
        report = self.compare()
        self.assertEqual("blocked", report["outcome"])
        self.assertIn("class inventory differs", " ".join(report["reasons"]))

    def test_malformed_or_inconsistent_junit_xml_is_blocked(self):
        bad = archive({
            f"testDebugUnitTest/TEST-{OTHER}.xml": suite_xml(OTHER, 2, sanitized=True),
            f"testDebugUnitTest/TEST-{PROBE}.xml": (
                f'<testsuite name="{PROBE}" tests="2" skipped="0" failures="0" errors="0">'
                f'<testcase classname="{PROBE}" name="test-1"/></testsuite>'
            ).encode(),
        })
        self.replace_artifact(self.pilot_id, cmp.TEST_RESULTS, bad)
        report = self.compare()
        self.assertEqual("blocked", report["outcome"])
        self.assertIn("JUnit evidence", " ".join(report["reasons"]))

    def test_invalid_worker_identity_is_blocked(self):
        bad = archive({"test-worker-identities.tsv": b"123\tsdk=35;sqlite=framework\n"})
        self.replace_artifact(self.pilot_id, cmp.WORKER36, bad)
        report = self.compare()
        self.assertEqual("blocked", report["outcome"])
        self.assertIn(cmp.WORKER36, " ".join(report["reasons"]))

    def test_duplicate_worker_artifact_is_blocked(self):
        listing_endpoint = f"repos/{REPO}/actions/runs/{self.standard_id}/artifacts?per_page=100"
        payload = json.loads(self.responses[listing_endpoint])
        extra = dict(payload["artifacts"][0], id=777777, name="worker-ids-extra")
        payload["artifacts"].append(extra)
        payload["total_count"] += 1
        self.responses[listing_endpoint] = json_bytes(payload)
        report = self.compare()
        self.assertEqual("blocked", report["outcome"])
        self.assertIn("unexpected worker-identity artifact", " ".join(report["reasons"]))

    def test_kover_incompatible_binary_is_blocked(self):
        bad = archive({"native-sdk36.ic": b"not a Kover binary"})
        self.replace_artifact(self.pilot_id, cmp.KOVER36, bad)
        report = self.compare()
        self.assertEqual("blocked", report["outcome"])
        self.assertIn("Kover compatibility", " ".join(report["reasons"]))

    def test_missing_kover_shard_or_coverage_report_is_blocked(self):
        bad = archive({"native-sdk36.ic": coverage_bytes()})
        self.replace_artifact(self.pilot_id, cmp.KOVER36_2, bad)
        report = self.compare()
        self.assertEqual("blocked", report["outcome"])
        self.assertIn(cmp.KOVER36_2, " ".join(report["reasons"]))

    def test_coverage_threshold_or_probe_failure_is_blocked(self):
        low = REPORT_XML.replace(
            b'<counter type="LINE" covered="16" missed="84"/>',
            b'<counter type="LINE" covered="14" missed="86"/>',
        )
        self.replace_artifact(self.pilot_id, cmp.KOVER_XML, archive({"report.xml": low}))
        report = self.compare()
        self.assertEqual("blocked", report["outcome"])
        self.assertIn("coverage report or thresholds failed", " ".join(report["reasons"]))

        missing_probe = REPORT_XML.replace(b'name="roomRobolectric"', b'name="other"')
        self.replace_artifact(self.standard_id, cmp.KOVER_XML, archive({"report.xml": missing_probe}))
        report = self.compare()
        self.assertEqual("blocked", report["outcome"])
        self.assertIn("partition coverage contributions", " ".join(report["reasons"]))

    def test_artifact_provenance_from_another_run_or_head_is_blocked(self):
        self.artifact_meta[(self.pilot_id, cmp.TEST_RESULTS)] = {
            "workflow_run": {
                "id": 999,
                "head_sha": HEAD,
                "head_branch": "ci/test",
                "repository_id": REPO_ID,
                "head_repository_id": REPO_ID,
            }
        }
        self.rebuild()
        report = self.compare()
        self.assertEqual("blocked", report["outcome"])
        self.assertIn("belongs to another run or revision", " ".join(report["reasons"]))


class FallbackAndVerdictTest(ComparisonFixture):
    def test_pilot_fallback_to_hosted_tests_is_blocked_not_comparable(self):
        self.step_conclusions[self.pilot_id]["Preflight SDK 36 candidate with Kover"] = "skipped"
        self.step_conclusions[self.pilot_id]["Run Room native SDK 36"] = "success"
        self.rebuild()
        report = self.compare()
        self.assertEqual("blocked", report["outcome"])
        self.assertIn("fell back to hosted", " ".join(report["reasons"]))
        self.assertEqual("stop", report["expansionAction"])

    def test_pilot_without_preflight_or_skipped_receive_is_blocked(self):
        self.step_conclusions[self.pilot_id]["Receive SDK 36 evidence"] = "skipped"
        self.step_conclusions[self.pilot_id]["Preflight SDK 36 candidate with Kover"] = "skipped"
        self.step_conclusions[self.pilot_id]["Run Room native SDK 36"] = "success"
        self.rebuild()
        report = self.compare()
        self.assertEqual("blocked", report["outcome"])
        self.assertIn("pilot run receiver did not succeed", " ".join(report["reasons"]))

    def test_different_junit_counts_are_mismatch_and_stop_expansion(self):
        self.set_pilot_junit({OTHER: 1, PROBE: 1})
        report = self.compare()
        self.assertEqual("mismatch", report["outcome"])
        self.assertTrue(report["comparison"]["sameClassSet"])
        self.assertFalse(report["comparison"]["samePerClassCounts"])
        self.assertFalse(report["comparison"]["junitVerdictsMatch"])
        self.assertEqual(
            [OTHER],
            [item["class"] for item in report["comparison"]["differingClasses"]],
        )
        self.assertFalse(report["timingComparison"]["validForExpansion"])
        self.assertEqual("stop", report["expansionAction"])

    def test_red_junit_verdict_is_mismatch_not_green(self):
        self.set_pilot_junit({OTHER: 2, PROBE: 1}, failures=1)
        report = self.compare()
        self.assertEqual("mismatch", report["outcome"])
        self.assertFalse(report["comparison"]["junitVerdictsMatch"])
        self.assertFalse(report["runs"]["pilot"]["junit"]["failures"] == 0)

    def test_comparable_without_group_gain_stops_expansion(self):
        # Повільніший пілот на тій самій ревізії не дає права на наступну групу.
        self.group_times[self.pilot_id] = (10, 130)
        self.other_times[self.pilot_id]["second"] = (130, 230)
        self.other_times[self.pilot_id]["kover"] = (230, 250)
        self.run_fields[self.pilot_id]["updated"] = 250
        self.rebuild()
        report = self.compare()
        self.assertEqual("comparable", report["outcome"])
        self.assertLess(report["timingComparison"]["groupJobDeltaS"], 0)
        self.assertEqual("stop", report["expansionAction"])

    def test_different_coverage_counters_are_mismatch(self):
        changed = REPORT_XML.replace(
            b'<counter type="LINE" covered="16" missed="84"/>',
            b'<counter type="LINE" covered="17" missed="83"/>',
        )
        self.replace_artifact(self.standard_id, cmp.KOVER_XML, archive({"report.xml": changed}))
        report = self.compare()
        self.assertEqual("mismatch", report["outcome"])
        self.assertFalse(report["comparison"]["sameCoverageCounters"])
        self.assertFalse(report["comparison"]["coverageReportThresholdsMatch"])
        self.assertEqual("stop", report["expansionAction"])

    def test_cli_returns_two_for_blocked_and_one_for_mismatch(self):
        blocked = self.compare()
        blocked["outcome"] = "blocked"
        with unittest.mock.patch.object(cmp, "compare_runs", return_value=blocked):
            with contextlib.redirect_stdout(io.StringIO()):
                self.assertEqual(2, cmp.main([
                    "compare", "--standard-run", str(self.standard_id),
                    "--pilot-run", str(self.pilot_id),
                ]))
        mismatch = self.compare()
        mismatch["outcome"] = "mismatch"
        with unittest.mock.patch.object(cmp, "compare_runs", return_value=mismatch):
            with contextlib.redirect_stdout(io.StringIO()):
                self.assertEqual(1, cmp.main([
                    "compare", "--standard-run", str(self.standard_id),
                    "--pilot-run", str(self.pilot_id),
                ]))


class ExistingChecksContractTest(unittest.TestCase):
    def test_current_workflow_still_keeps_standard_fallback_and_other_gates(self):
        workflow = (REPO_ROOT / ".github/workflows/ci.yml").read_text(encoding="utf-8")
        matrix = workflow.split("\n  jvm-partitions:\n")[1].split("\n  coverage:\n")[0]
        self.assertIn("steps.sdk36-preflight.outcome != 'success'", matrix)
        self.assertIn("steps.sdk36-preflight.outputs.reports == ''", matrix)
        self.assertIn("vars.ROUTER_JVM_PILOT_HEAD == github.event.pull_request.head.sha", matrix)
        self.assertIn("needs: [classify, jvm-partitions]", workflow)
        self.assertIn("verify_partition_coverage.py app/build/reports/kover/report.xml --ci-thresholds",
                      workflow)
        for job in (
            "lint:", "r8-minified-apk:", "web:", "script-tests:",
            "accessibility-api35:", "recommendation-eval:",
        ):
            self.assertIn(f"  {job}", workflow)
        self.assertTrue((REPO_ROOT / "scripts/merge-pr.sh").is_file())
        self.assertTrue((REPO_ROOT / ".github/workflows/review-gate.yml").is_file())


if __name__ == "__main__":
    unittest.main()
