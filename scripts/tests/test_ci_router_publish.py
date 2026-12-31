import hashlib
from io import BytesIO
import json
from pathlib import Path
import sys
import tempfile
import unittest
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from ci_router_receipt import JvmReceiptScope, jvm_receipt_description
from ci_router_transfer import PRIVATE, PRIVATE_ID


PROBE = "com.slukhayka.audiobooks.data.metadata.StoredMetadataScrubRoomTest"
JUNIT = "test-results-room-native-sdk36"
KOVER = "kover-room-native-sdk36"
WORKER = "worker-ids-room-native-sdk36"
MERGE = "a" * 40
PRIVATE_SHA = "b" * 40
TITLE = f"SDK 36 evidence for public run 123 / {MERGE}"
RUN = "runs/456"
JOBS = RUN + "/attempts/1/jobs"
ARTIFACTS = RUN + "/artifacts"
SUITE = f"""<testsuite name="raw" tests="1" failures="0" errors="0" skipped="0"
 hostname="private.host" timestamp="private timestamp">
 <properties><property name="user.home" value="/private/path"/></properties>
 <testcase classname="{PROBE}" name="test /private/path" time="1.5"/>
 <system-out>private logs</system-out>
</testsuite>""".encode()


def archive(files):
    stream = BytesIO()
    with ZipFile(stream, "w") as bundle:
        bundle.comment = b"private ZIP comment"
        for name, body in files.items():
            bundle.writestr(name, body)
    return stream.getvalue()


def coverage(test_name=b""):
    # IntelliJ report v1. One class, method and covered line, no extra sections.
    def string(value):
        return bytes([len(value)]) + value

    return (
        b"\x01" + string(b"com.slukhayka.Fixture") + b"\x00\x01" + string(b"run()V")
        + b"\x01\x05" + string(test_name) + b"\x01\x00\x00\x01" + string(b"1.0.765") + b"\x00"
    )


class Publisher(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.output = Path(temp.name) / "publish"
        repo = {"id": PRIVATE_ID, "full_name": PRIVATE, "private": True}
        owner = {"login": "Samuel-Ku"}
        self.run = {
            "id": 456, "path": ".github/workflows/jvm-evidence.yml", "repository": repo,
            "head_repository": repo, "head_sha": PRIVATE_SHA, "head_branch": "main",
            "event": "workflow_dispatch", "run_attempt": 1, "status": "completed",
            "conclusion": "success", "actor": owner, "triggering_actor": owner,
            "display_title": TITLE,
        }
        self.job = {
            "run_id": 456, "run_attempt": 1, "head_sha": PRIVATE_SHA, "runner_name": "dragonborn",
            "status": "completed", "conclusion": "success",
        }
        self.source = {}
        self.metadata = {}
        self.supply(41, JUNIT, archive({f"TEST-{PROBE}.xml": SUITE}))
        self.supply(42, KOVER, archive({"native-sdk36.ic": coverage(b"/private/path")}))
        self.supply(43, WORKER, archive({"test-worker-identities.tsv": b"123\tsdk=36;sqlite=framework\n"}))
        self.calls = []

    def supply(self, ident, name, body):
        self.source[ident] = body
        self.metadata[ident] = {
            "id": ident, "name": name, "expired": False, "size_in_bytes": len(body),
            "digest": "sha256:" + hashlib.sha256(body).hexdigest(),
            "workflow_run": {
                "id": 456, "repository_id": PRIVATE_ID, "head_repository_id": PRIVATE_ID,
                "head_branch": "main", "head_sha": PRIVATE_SHA,
            },
        }

    def fetch(self, path):
        self.calls.append(path)
        if path.startswith("artifacts/"):
            _, ident, kind = path.split("/")
            self.assertEqual(kind, "zip")
            return self.source[int(ident)]
        documents = {
            RUN: self.run,
            JOBS: {"total_count": 1, "jobs": [self.job]},
            ARTIFACTS: {"total_count": 3, "artifacts": list(self.metadata.values())},
        }
        return json.dumps(documents[path]).encode()

    def publish(self, classes=PROBE + "\n", *, fetch=None):
        import ci_router_publish

        ci_router_publish.prepare("123", "456", MERGE, classes, self.output, private_sha=PRIVATE_SHA, fetch=fetch or self.fetch)

    def test_unapproved_private_workflow_revision_is_rejected(self):
        self.run["head_sha"] = "c" * 40
        with self.assertRaisesRegex(ValueError, "provenance"):
            self.publish()
        self.assertEqual(self.calls, [RUN])
        self.assertFalse(self.output.exists())

    def test_publishes_only_sanitized_archives_and_bound_receipt(self):
        self.publish()
        directory = self.output / "sdk36-evidence"
        reports = {name: directory / f"{name}.zip" for name in (JUNIT, KOVER, WORKER)}
        self.assertEqual(set(directory.iterdir()), set(reports.values()))
        with ZipFile(reports[JUNIT]) as junit:
            self.assertEqual(junit.namelist(), [f"testDebugUnitTest/TEST-{PROBE}.xml"])
            self.assertEqual(junit.comment, b"")
            xml = junit.read(junit.namelist()[0])
            self.assertNotIn(b"private", xml)
            self.assertIn(b'tests="1"', xml)
        with ZipFile(reports[KOVER]) as kover:
            self.assertEqual(kover.namelist(), ["native-sdk36.ic"])
            self.assertNotIn(b"private", kover.read("native-sdk36.ic"))
        receipt = self.output / "sdk36-receipt" / "receipt.json"
        scope = JvmReceiptScope(MERGE, 123, 1, "room-native-sdk36", (PROBE,), True)
        self.assertEqual(json.loads(receipt.read_text()), {
            "public_run": 123, "merge": MERGE, "description": jvm_receipt_description(scope, reports),
        })

    def test_run_metadata_mismatches_fail_before_artifact_reads(self):
        for key, value in {
            "id": 789, "path": ".github/workflows/other.yml", "head_branch": "topic",
            "event": "pull_request", "run_attempt": 2, "status": "in_progress",
            "conclusion": "failure", "triggering_actor": {"login": "someone"},
            "actor": {"login": "someone"}, "display_title": TITLE + " ",
            "head_repository": {"full_name": "someone/fork"},
            "repository": {"id": 1, "full_name": PRIVATE, "private": True},
        }.items():
            with self.subTest(key=key):
                original = self.run[key]
                self.run[key] = value
                self.calls.clear()
                with self.assertRaises(ValueError):
                    self.publish()
                self.assertEqual(self.calls, [RUN])
                self.assertFalse(self.output.exists())
                self.run[key] = original

    def test_wrong_runner_or_artifact_run_fail_before_download(self):
        self.job["runner_name"] = "GitHub Actions"
        with self.assertRaises(ValueError):
            self.publish()
        self.assertEqual(self.calls, [RUN, JOBS])

        self.job["runner_name"] = "dragonborn"
        self.metadata[43]["workflow_run"]["id"] = 789
        self.calls.clear()
        with self.assertRaises(ValueError):
            self.publish()
        self.assertEqual(self.calls, [RUN, JOBS, ARTIFACTS])
        self.assertFalse(self.output.exists())

    def test_integrity_mismatch_leaves_no_public_output(self):
        self.source[42] = self.source[42].replace(b"private", b"changed")
        with self.assertRaises(ValueError):
            self.publish()
        self.assertFalse(self.output.exists())

    def test_invalid_archive_payload_leaves_no_public_output(self):
        for ident, name, files in [
            (41, JUNIT, {f"TEST-{PROBE}.xml": SUITE, "../private.xml": b"private"}),
            (41, JUNIT, {f"TEST-{PROBE}.xml": SUITE.replace(b'failures="0"', b'failures="1"')}),
            (42, KOVER, {"native-sdk36.ic": coverage() + b"/private/trailing"}),
            (42, KOVER, {"native-sdk36.ic": coverage().replace(b"com.slukhayka.Fixture", b"/home/secret/Filename")}),
            (43, WORKER, {"test-worker-identities.tsv": b"123\tsdk=35;sqlite=framework\n"}),
        ]:
            with self.subTest(name=name, files=list(files)):
                old = self.source[ident]
                self.supply(ident, name, archive(files))
                with self.assertRaises(ValueError):
                    self.publish()
                self.assertFalse(self.output.exists())
                self.supply(ident, name, old)

    def test_run_rerun_during_download_invalidates_artifact_scope(self):
        def fetch(path):
            if path == "artifacts/43/zip":
                self.run["run_attempt"] = 2
            return self.fetch(path)

        with self.assertRaises(ValueError):
            self.publish(fetch=fetch)
        self.assertFalse(self.output.exists())

    def test_inventory_must_be_sorted_unique_and_exact(self):
        for classes in (PROBE * 2, f"{PROBE}\n{PROBE}", f"z.fixture.Extra\n{PROBE}", f"a.fixture.Missing\n{PROBE}"):
            with self.subTest(classes=classes):
                with self.assertRaises(ValueError):
                    self.publish(classes)
                self.assertFalse(self.output.exists())
