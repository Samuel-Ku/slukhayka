import hashlib
import json
from io import BytesIO
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from ci_router_jvm_receiver import receive_sdk36
from ci_router_receipt import JvmReceiptScope, jvm_receipt_description


ROOT = Path(__file__).resolve().parents[2]
REPO = "Samuel-Ku/slukhayka"
OWNER = {"login": "Samuel-Ku"}
PROBE = "com.slukhayka.audiobooks.data.metadata.StoredMetadataScrubRoomTest"
HOSTED = "com.slukhayka.audiobooks.ui.WorkFeedFilterWiringTest"
GROUP = "room-native-sdk36"
START = "2026-12-31T12:05:00Z"
RECEIPT_TIME = "2026-12-31T12:04:59Z"


def archive_bytes(members):
    buffer = BytesIO()
    with ZipFile(buffer, "w") as archive:
        for name, data in members.items():
            archive.writestr(name, data)
    return buffer.getvalue()


class ReceiverTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.temp = Path(temp.name)
        self.event_file = self.temp / "event.json"
        merge = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
        self.head = "b" * 40
        self.publisher_sha = "c" * 40
        self.event = {"pull_request": {
            "user": OWNER.copy(), "head": {"repo": {"full_name": REPO}, "sha": self.head},
            "base": {"repo": {"full_name": REPO}, "ref": "main"},
            "merge_commit_sha": merge,
        }}
        self.env = {
            "GITHUB_REPOSITORY": REPO, "GITHUB_SERVER_URL": "https://github.com",
            "GITHUB_EVENT_NAME": "pull_request", "GITHUB_ACTOR": "Samuel-Ku",
            "GITHUB_TRIGGERING_ACTOR": "Samuel-Ku", "GITHUB_RUN_ID": "123", "GITHUB_RUN_ATTEMPT": "1",
            "GITHUB_JOB": "jvm-partitions", "GITHUB_EVENT_PATH": str(self.event_file),
            "GITHUB_SHA": merge, "ROUTER_JVM_PILOT_HEAD": self.head,
            "ROUTER_JVM_GROUP": GROUP, "JVM_SHARD_DURATIONS": '""',
        }
        classes = subprocess.check_output([
            sys.executable, "scripts/test_partitions.py", "list", "--partition", "room-robolectric",
            "--cohort", "native-sdk36", "--shard", "0", "--shard-count", "2",
            "--shard-zero-class", PROBE, "--hosted-only-class", HOSTED,
        ], cwd=ROOT, text=True).splitlines()
        self.scope = JvmReceiptScope(merge, 123, 1, GROUP, tuple(classes), True)
        self.status = {
            "context": self.scope.context, "state": "success", "creator": OWNER.copy(),
            "target_url": f"https://github.com/{REPO}/actions/runs/456",
            "created_at": RECEIPT_TIME, "updated_at": RECEIPT_TIME,
        }
        self.job = {"id": 789, "name": "Room native SDK 36", "run_id": 123, "run_attempt": 1,
                    "head_sha": self.head, "runner_id": 987, "status": "in_progress", "started_at": START}
        self.publisher = {
            "id": 456, "path": ".github/workflows/router-jvm-evidence.yml", "head_branch": "main",
            "head_sha": self.publisher_sha, "event": "workflow_dispatch", "run_attempt": 1,
            "status": "completed", "conclusion": "success", "actor": OWNER.copy(),
            "triggering_actor": OWNER.copy(), "display_title": f"SDK 36 evidence for public run 123 / {merge}",
            "repository": {"id": 101, "full_name": REPO}, "head_repository": {"id": 101, "full_name": REPO},
        }
        self.branch = {"name": "main", "protected": True}
        self.comparison = {"status": "ahead"}
        self.artifact = {"id": 555, "name": "sdk36-evidence", "expired": False,
                         "workflow_run": {"id": 456, "head_sha": self.publisher_sha, "head_branch": "main",
                                          "repository_id": 101, "head_repository_id": 101}}
        self.archives = {
            f"test-results-{GROUP}.zip": archive_bytes({
                f"testDebugUnitTest/TEST-{name}.xml":
                    f'<testsuite name="{name}" tests="1" skipped="0" failures="0" errors="0">'
                    f'<testcase classname="{name}" name="executes"/></testsuite>'
                for name in classes
            }),
            f"kover-{GROUP}.zip": archive_bytes({"native-sdk36.ic": b"opaque IC, shadow only"}),
            f"worker-ids-{GROUP}.zip": archive_bytes({"test-worker-identities.tsv": b"123\tsdk=36;sqlite=framework\n"}),
        }
        self.seal_evidence()
        self.calls = []
        self.responses = {
            f"commits/{merge}/statuses?per_page=100": [self.status],
            "actions/runs/123/attempts/1/jobs?per_page=100": {"total_count": 1, "jobs": [self.job]},
            "actions/runs/456": self.publisher,
            "branches/main": self.branch,
            f"compare/{self.publisher_sha}...main?per_page=1": self.comparison,
            "actions/runs/456/artifacts?name=sdk36-evidence&per_page=100": {"total_count": 1, "artifacts": [self.artifact]},
            "actions/artifacts/555/zip": self.download,
        }

    def seal_evidence(self):
        reports = {}
        for name, data in self.archives.items():
            path = self.temp / name
            path.write_bytes(data)
            reports[path.stem] = path
        self.status["description"] = jvm_receipt_description(self.scope, reports)
        self.download = archive_bytes(self.archives)
        self.artifact["size_in_bytes"] = len(self.download)
        self.artifact["digest"] = "sha256:" + hashlib.sha256(self.download).hexdigest()

    def api(self, endpoint):
        self.calls.append(endpoint)
        response = self.responses[endpoint]
        return response if isinstance(response, bytes) else json.dumps(response).encode()

    def receive(self):
        self.event_file.write_text(json.dumps(self.event))
        return receive_sdk36(self.env, ROOT, self.api)

    def test_accepts_the_carrier_created_by_the_protected_publisher(self):
        from ci_router_publish import prepare
        from scripts.tests.test_ci_router_publish import JUNIT, KOVER, PRIVATE_SHA, Publisher, coverage

        private = Publisher()
        private.setUp()
        self.addCleanup(private.doCleanups)
        private.run["display_title"] = self.publisher["display_title"]
        with ZipFile(BytesIO(self.archives[f"test-results-{GROUP}.zip"])) as junit:
            private.supply(41, JUNIT, archive_bytes({
                Path(name).name: junit.read(name) for name in junit.namelist()
            }))
        private.supply(42, KOVER, archive_bytes({"native-sdk36.ic": coverage()}))
        prepare(
            str(self.scope.run_id), "456", self.scope.merge_sha,
            "\n".join(sorted(self.scope.classes)) + "\n", private.output, private_sha=PRIVATE_SHA, fetch=private.fetch,
        )
        receipt = json.loads((private.output / "sdk36-receipt" / "receipt.json").read_bytes())
        self.status["description"] = receipt["description"]
        outer = archive_bytes({
            report.name: report.read_bytes()
            for report in (private.output / "sdk36-evidence").glob("*.zip")
        })
        self.artifact["size_in_bytes"] = len(outer)
        self.artifact["digest"] = "sha256:" + hashlib.sha256(outer).hexdigest()
        self.responses["actions/artifacts/555/zip"] = outer
        received = self.receive()
        self.assertEqual(len(self.scope.classes) + 2, len(received))
        self.assertEqual(b"123\tsdk=36;sqlite=framework\n", received["test-worker-identities.tsv"])
        self.assertTrue(received["kover/partition/native-sdk36.ic"])
        self.status["updated_at"] = START
        self.assertFalse(self.receive())

    def test_declared_head_and_actual_merge_are_checked_independently(self):
        self.assertNotEqual(self.env["ROUTER_JVM_PILOT_HEAD"], self.env["GITHUB_SHA"])
        self.assertTrue(self.receive())
        for snapshot_sha in (None, "e" * 40):
            self.event["pull_request"]["merge_commit_sha"] = snapshot_sha
            self.assertTrue(self.receive())
        self.env["GITHUB_SHA"] = "e" * 40
        self.calls.clear()
        self.assertFalse(self.receive())
        self.assertEqual(self.calls, [])

    def test_receipt_must_be_strictly_before_the_exact_job_started(self):
        self.assertTrue(self.receive())
        for date in (START, "2026-12-31T12:05:01Z", None, "invalid"):
            with self.subTest(date=date):
                self.status["created_at"] = date
                self.status["updated_at"] = date
                self.calls.clear()
                self.assertFalse(self.receive())
                self.assertNotIn("actions/runs/456", self.calls)

    def test_ineligible_events_and_matrix_legs_make_no_requests(self):
        for field, value in {
            "GITHUB_EVENT_NAME": "push", "GITHUB_RUN_ATTEMPT": "2", "GITHUB_JOB": "coverage",
            "GITHUB_ACTOR": "other", "GITHUB_TRIGGERING_ACTOR": "other", "GITHUB_REPOSITORY": "fork/repo",
            "ROUTER_JVM_PILOT_HEAD": self.head.upper(), "ROUTER_JVM_GROUP": f"{GROUP}-2",
        }.items():
            with self.subTest(field=field):
                env = self.env.copy()
                self.env[field] = value
                self.assertFalse(self.receive())
                self.assertEqual([], self.calls)
                self.env = env
        for key, field, value in (
            ("user", "login", "other"), ("base", "ref", "release/v1"),
            ("head", "repo", {"full_name": "fork/repo"}),
        ):
            with self.subTest(key=key):
                data = self.event["pull_request"][key]
                original = data[field]
                data[field] = value
                self.assertFalse(self.receive())
                self.assertEqual([], self.calls)
                data[field] = original

    def test_missing_ambiguous_or_malformed_assignment_runs_hosted(self):
        endpoint = "actions/runs/123/attempts/1/jobs?per_page=100"
        start = self.responses[endpoint]
        for jobs, count in (
            ([], 0), ([self.job], 2), ([self.job, self.job], 2),
            ([{**self.job, "head_sha": "c" * 40}], 1), ([{**self.job, "runner_id": None}], 1),
            ([{**self.job, "run_attempt": 2}], 1), ([{**self.job, "run_attempt": True}], 1),
            ([{**self.job, "started_at": None}], 1),
        ):
            with self.subTest(jobs=jobs, count=count):
                self.responses[endpoint] = {"total_count": count, "jobs": jobs}
                self.calls.clear()
                self.assertFalse(self.receive())
                self.assertEqual([endpoint], self.calls)
        self.responses[endpoint] = start

    def test_receipt_requires_owner_success_and_exact_publisher_url(self):
        endpoint = f"commits/{self.scope.merge_sha}/statuses?per_page=100"
        for change in (
            {"context": "router-v5/123/2/room-native-sdk36"}, {"state": "failure"},
            {"creator": {"login": "somebody"}}, {"sha": self.head},
            {"target_url": self.status["target_url"] + "?other=1"},
            {"target_url": self.status["target_url"].replace("https://", "http://")},
            {"updated_at": START}, {"description": "anything"},
        ):
            with self.subTest(change=change):
                self.responses[endpoint] = [{**self.status, **change}, self.status] if "context" not in change else [change]
                self.calls.clear()
                self.assertFalse(self.receive())
                self.assertNotIn("actions/runs/456", self.calls)

    def test_only_successful_owner_dispatch_from_protected_main_can_publish(self):
        for change in (
            {"path": ".github/workflows/ci.yml"}, {"head_branch": "topic"}, {"conclusion": "failure"},
            {"status": "in_progress"}, {"display_title": "SDK 36 evidence for another run"},
            {"actor": {"login": "somebody"}}, {"triggering_actor": {"login": "somebody"}},
            {"head_repository": {"id": 102, "full_name": "fork/repo"}},
        ):
            with self.subTest(change=change):
                self.responses["actions/runs/456"] = {**self.publisher, **change}
                self.calls.clear()
                self.assertFalse(self.receive())
                self.assertNotIn("actions/artifacts/555/zip", self.calls)
        self.responses["actions/runs/456"] = self.publisher
        self.branch["protected"] = False
        self.assertFalse(self.receive())
        self.branch["protected"] = True
        self.comparison["status"] = "diverged"
        self.assertFalse(self.receive())

    def test_download_requires_exact_archive_members_and_attested_bytes(self):
        endpoint = "actions/artifacts/555/zip"
        for data in (
            b"not an archive", archive_bytes({**self.archives, "../extra.zip": b"data"}),
            archive_bytes({**self.archives, f"kover-{GROUP}.zip": archive_bytes({"native-sdk36.ic": b"other"})}),
        ):
            with self.subTest(size=len(data)):
                self.responses[endpoint] = data
                self.assertFalse(self.receive())

    def test_expired_or_ambiguous_publisher_artifact_is_never_downloaded(self):
        endpoint = "actions/runs/456/artifacts?name=sdk36-evidence&per_page=100"
        for artifacts in ([], [self.artifact, self.artifact], [{**self.artifact, "expired": True}]):
            with self.subTest(artifacts=artifacts):
                self.responses[endpoint] = {"total_count": len(artifacts), "artifacts": artifacts}
                self.calls.clear()
                self.assertFalse(self.receive())
                self.assertNotIn("actions/artifacts/555/zip", self.calls)

    def test_even_owner_attested_reports_must_match_the_frozen_classes_and_worker_probe(self):
        for name, members in (
            (f"test-results-{GROUP}.zip", {"testDebugUnitTest/TEST-fixture.OtherTest.xml": b"<testsuite/>"}),
            (f"worker-ids-{GROUP}.zip", {"test-worker-identities.tsv": b"123\tsdk=35;sqlite=framework\n"}),
        ):
            with self.subTest(name=name):
                original = self.archives[name]
                self.archives[name] = archive_bytes(members)
                self.seal_evidence()
                self.responses["actions/artifacts/555/zip"] = self.download
                self.assertFalse(self.receive())
                self.archives[name] = original

    def test_only_successfully_adopted_sdk36_reports_replace_hosted_outputs(self):
        workflow = (ROOT / ".github/workflows/ci.yml").read_text()
        matrix = workflow.split("\n  jvm-partitions:\n")[1].split("\n  coverage:\n")[0]
        pilot = matrix.split("      - name: Receive SDK 36 evidence\n")[1].split("\n      - name:")[0]
        self.assertIn("matrix.id == 'room-native-sdk36'", pilot)
        self.assertIn("matrix.shard == '0'", pilot)
        self.assertIn("vars.ROUTER_JVM_PILOT_HEAD == github.event.pull_request.head.sha", pilot)
        self.assertIn("continue-on-error: true", pilot)
        preflight = matrix.split("      - name: Preflight SDK 36 candidate with Kover\n")[1].split("\n      - name:")[0]
        self.assertIn("steps.sdk36-receipt.outcome == 'success'", preflight)
        self.assertIn("vars.ROUTER_JVM_PILOT_MODE == 'accept'", preflight)
        self.assertIn("continue-on-error: true", preflight)
        self.assertNotIn("GH_TOKEN", preflight)
        hosted = matrix.split("      - name: Run ${{ matrix.name }}\n")[1].split("\n      - name:")[0]
        self.assertIn("steps.sdk36-preflight.outcome != 'success'", hosted)
        self.assertIn("steps.sdk36-preflight.outputs.reports == ''", hosted)
        for name, path in (
            ("Upload worker-identity fragment", "test-worker-identities.tsv"),
            ("Upload partition coverage", "kover/partition/"),
            ("Upload test results", "test-results/"),
        ):
            step = matrix.split(f"      - name: {name}\n")[1].split("\n      - name:")[0]
            self.assertIn("steps.sdk36-preflight.outcome == 'success'", step)
            self.assertIn("steps.sdk36-preflight.outputs.reports != ''", step)
            self.assertIn(f"'app/build/{path}'", step)
