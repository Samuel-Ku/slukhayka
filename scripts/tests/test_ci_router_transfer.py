import hashlib
import json
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from ci_router_transfer import PRIVATE_ID, probe


class PrivateTransfer(unittest.TestCase):
    def setUp(self):
        self.body = b"control bytes"
        self.artifact = {
            "id": 29,
            "expired": False,
            "size_in_bytes": len(self.body),
            "digest": "sha256:" + hashlib.sha256(self.body).hexdigest(),
            "workflow_run": {"id": 17, "repository_id": PRIVATE_ID},
        }
        self.paths = []

    def fetch(self, path):
        self.paths.append(path)
        if path == "artifacts/29":
            return json.dumps(self.artifact).encode()
        self.assertEqual(path, "artifacts/29/zip")
        return self.body

    def test_artifact_checks_pass_before_accepting_bytes(self):
        probe(17, 29, fetch=self.fetch)
        self.assertEqual(self.paths, ["artifacts/29", "artifacts/29/zip"])

    def test_different_runs_or_expired_artifacts_are_rejected_before_download(self):
        for run, expired in [(27, False), (17, True)]:
            with self.subTest(run=run, expired=expired):
                self.paths.clear()
                self.artifact["expired"] = expired
                with self.assertRaises(ValueError):
                    probe(run, 29, fetch=self.fetch)
                self.assertEqual(self.paths, ["artifacts/29"])

    def test_changed_bytes_fail_the_probe(self):
        self.body = b"altered bytes"
        with self.assertRaisesRegex(ValueError, "digest"):
            probe(17, 29, fetch=self.fetch)
