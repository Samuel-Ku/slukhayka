from dataclasses import replace
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import ci_router_receipt as receipt


class JvmReceipt(unittest.TestCase):
    def setUp(self):
        self.scope = receipt.JvmReceiptScope(
            "a"*40, 123, 1, "room-native-sdk36",
            ("pkg.SecondTest", "pkg.FirstTest"), needs_worker_ids=True,
        )
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        payloads = {
            "test-results-room-native-sdk36": b"JUnit archive",
            "kover-room-native-sdk36": b"Kover archive",
            "worker-ids-room-native-sdk36": b"worker identity archive",
        }
        self.reports = {}
        for name, payload in payloads.items():
            path = Path(tmp.name) / name
            path.write_bytes(payload)
            self.reports[name] = path
        self.manifest = {
            "repository": "Samuel-Ku/slukhayka",
            "run_id": 123,
            "run_attempt": 1,
            "merge_sha": "a"*40,
            "group": "room-native-sdk36",
            "classes_sha256": hashlib.sha256(b"pkg.FirstTest\npkg.SecondTest\n").hexdigest(),
            "reports": {name: hashlib.sha256(payload).hexdigest() for name, payload in payloads.items()},
        }

    def status(self, **overrides):
        document = json.dumps(self.manifest, sort_keys=True, separators=(",", ":")).encode()
        return {
            "context": "router-v5/123/1/room-native-sdk36",
            "sha": "a"*40,
            "state": "success",
            "creator": {"login": "Samuel-Ku"},
            "target_url": "https://github.com/Samuel-Ku/slukhayka/actions/runs/123",
            "description": "sha256:" + hashlib.sha256(document).hexdigest(),
        } | overrides

    def check_jvm(self, statuses, scope, reports):
        with patch.object(subprocess, "check_output", return_value=json.dumps(statuses)):
            return receipt.check_jvm(scope, reports)

    def test_owner_receipt_verifies_complete_group(self):
        self.assertTrue(self.check_jvm([self.status()], self.scope, self.reports))
        self.assertEqual(self.status()["description"], receipt.jvm_receipt_description(self.scope, self.reports))

    def test_owner_receipt_verifies_new_assignment_and_group_without_worker_probe(self):
        group = "room-native-sdk36-2"
        scope = replace(self.scope, group=group, classes=("pkg.OtherTest",), needs_worker_ids=False)
        reports = {
            f"test-results-{group}": self.reports["test-results-room-native-sdk36"],
            f"kover-{group}": self.reports["kover-room-native-sdk36"],
        }
        self.manifest["group"] = group
        self.manifest["classes_sha256"] = hashlib.sha256(b"pkg.OtherTest\n").hexdigest()
        self.manifest["reports"] = {
            f"test-results-{group}": hashlib.sha256(b"JUnit archive").hexdigest(),
            f"kover-{group}": hashlib.sha256(b"Kover archive").hexdigest(),
        }
        self.assertTrue(self.check_jvm([self.status(context=f"router-v5/123/1/{group}")], scope, reports))

    def test_hosted_fallback_when_github_cannot_confirm_owner_receipt(self):
        response = self.status()
        response.pop("sha")  # The commit-status list is scoped by its endpoint.
        with patch.object(subprocess, "check_output", return_value=json.dumps([response])) as get:
            self.assertTrue(receipt.check_jvm(self.scope, self.reports))
            self.assertIn(f"/commits/{'a'*40}/statuses?", get.call_args.args[0][-1])

        for unavailable in (OSError(), subprocess.TimeoutExpired("gh", 10), "[]", "{}", "bad"):
            with self.subTest(unavailable=unavailable):
                with patch.object(subprocess, "check_output") as get:
                    if isinstance(unavailable, Exception):
                        get.side_effect = unavailable
                    else:
                        get.return_value = unavailable
                    self.assertFalse(receipt.check_jvm(self.scope, self.reports))

    def test_hosted_fallback_for_wrong_receipt_identity_or_class_inventory(self):
        mismatches = (
            (replace(self.scope, merge_sha="b"*40), {"sha": "b"*40}),
            (replace(self.scope, run_attempt=2), {"context": "router-v5/123/2/room-native-sdk36"}),
            (replace(self.scope, run_id=456), {
                "context": "router-v5/456/1/room-native-sdk36",
                "target_url": "https://github.com/Samuel-Ku/slukhayka/actions/runs/456",
            }),
            (replace(self.scope, classes=("pkg.FirstTest", "pkg.OtherTest")), {}),
        )
        for scope, overrides in mismatches:
            with self.subTest(scope=scope):
                self.assertFalse(self.check_jvm([self.status(**overrides)], scope, self.reports))

        other_group = replace(self.scope, group="room-native-sdk36-2")
        other_reports = {f"{name}-2": path for name, path in self.reports.items()}
        status = self.status(context="router-v5/123/1/room-native-sdk36-2")
        self.assertFalse(self.check_jvm([status], other_group, other_reports))

    def test_hosted_fallback_for_incomplete_or_changed_reports(self):
        for missing in self.reports:
            with self.subTest(missing=missing):
                partial_reports = self.reports.copy()
                partial_reports.pop(missing)
                self.assertFalse(self.check_jvm([self.status()], self.scope, partial_reports))
                # An owner-issued receipt for the partial set still cannot
                # satisfy the requirements of this group.
                complete_digests = self.manifest["reports"]
                self.manifest["reports"] = {
                    name: digest for name, digest in complete_digests.items() if name != missing
                }
                incomplete_status = self.status()
                self.manifest["reports"] = complete_digests
                self.assertFalse(self.check_jvm([incomplete_status], self.scope, partial_reports))

        kover = self.reports["kover-room-native-sdk36"]
        for content in (b"", b"different archive"):
            with self.subTest(content=content):
                kover.write_bytes(content)
                self.assertFalse(self.check_jvm([self.status()], self.scope, self.reports))
        kover.unlink()
        self.assertFalse(self.check_jvm([self.status()], self.scope, self.reports))

    def test_hosted_fallback_for_untrusted_or_superseded_status(self):
        for wrong in (
            {"creator": {"login": "contributor"}}, {"sha": "b"*40},
            {"state": "failure"}, {"state": "pending"},
            {"target_url": "https://github.com/Samuel-Ku/slukhayka/actions/runs/456"},
            {"context": "router-v5/123/2/room-native-sdk36"},
            {"context": "router-v2/123/1/room-native-sdk36"},
        ):
            with self.subTest(wrong=wrong):
                self.assertFalse(self.check_jvm([self.status(**wrong)], self.scope, self.reports))
        statuses = [self.status(state="failure"), self.status()]
        self.assertFalse(self.check_jvm(statuses, self.scope, self.reports))

    def test_hosted_fallback_keeps_the_matrix_and_coverage_active(self):
        workflow = (Path(__file__).resolve().parents[2] / ".github/workflows/ci.yml").read_text()
        matrix = workflow.split("\n  jvm-partitions:\n")[1].split("\n  coverage:\n")[0]
        self.assertIn("steps.sdk36-preflight.outcome != 'success'", matrix)
        coverage = workflow.split("\n  coverage:\n")[1]
        self.assertIn("needs: [classify, jvm-partitions]", coverage)
        self.assertIn("Require all partition reports", coverage)
        self.assertIn("Require both native worker probes", coverage)
        self.assertIn("verify_partition_coverage.py app/build/reports/kover/report.xml --ci-thresholds", coverage)
        # #2352: partition ICs are Debug-instrumented. The Debug report avoids
        # compiling Release/MinifiedDebug just to aggregate them.
        self.assertIn(":app:koverXmlReportDebug", coverage)
        self.assertIn(":app:koverHtmlReportDebug", coverage)
        self.assertNotIn(":app:koverXmlReport :app:koverHtmlReport", coverage)

    def test_aggregate_binary_reports_route_to_debug_variant(self):
        build = (Path(__file__).resolve().parents[2] / "app/build.gradle.kts").read_text()
        # The aggregate branch pins the canonical paths the CI gate reads.
        self.assertIn('reports/kover/report.xml', build)
        self.assertIn('reports/kover/html', build)
        # The aggregate IC set is Debug-only; attaching it to the all-variant
        # total is what forced the Release/MinifiedDebug compilation (#2352).
        self.assertNotIn(
            "total {\n          additionalBinaryReports.addAll(binaryReports)\n        }",
            build,
        )


class Receipt(unittest.TestCase):
    def setUp(self):
        self.item = {
            "creator": {"login": "Samuel-Ku"},
            "state": "success",
            "context": "router-v2/123/1/scripts",
            "target_url": "https://github.com/Samuel-Ku/slukhayka/actions/runs/123",
        }

    def test_exact_merge_endpoint_and_creator(self):
        with tempfile.TemporaryDirectory() as tmp:
            output = Path(tmp) / "output"
            with patch.dict(os.environ, GITHUB_SHA="a"*40, GITHUB_RUN_ID="123", GITHUB_OUTPUT=str(output)):
                with patch.object(subprocess, "check_output", return_value=json.dumps([self.item])) as get:
                    receipt.main("scripts")
                    self.assertIn("/commits/" + "a"*40 + "/statuses?", get.call_args.args[0][-1])
                self.assertEqual("verified=true\n", output.read_text())

    def test_unavailable_or_malformed_runs_hosted(self):
        with patch.dict(os.environ, GITHUB_SHA="a"*40, GITHUB_RUN_ID="123"):
            with patch.object(subprocess, "check_output", side_effect=[OSError(), "{}", "bad", "[]"]):
                with patch("builtins.open") as output:
                    for _ in range(4):
                        receipt.main("scripts")
                    output.assert_not_called()

    def test_wrong_identity_cannot_replace_check(self):
        for wrong in (
            {"creator": {"login": "someone"}}, {"creator": None}, {"sha": "old"},
            {"state": "pending"}, {"state": "failure"}, {"target_url": "other"},
            {"context": "router-v2/123/1/lint"}, {"context": "router-v2/123/2/scripts"},
            {"context": "router-v2/124/1/scripts"},
        ):
            with self.subTest(wrong=wrong):
                item = {**self.item, "sha": "merge", **wrong}
                self.assertFalse(receipt.verified([item], "merge", "123", "scripts"))

    def test_original_checks_still_run_without_receipt(self):
        workflow = (Path(__file__).resolve().parents[2] / ".github/workflows/ci.yml").read_text()
        for name in ("Run Android Lint", "Run the script unit tests"):
            step = workflow.split("      - name: " + name + "\n")[1].split("\n\n")[0]
            self.assertIn("steps.receipt.outputs.verified != 'true'", step)
        self.assertEqual(2, workflow.count("github.run_attempt == 1"))
        self.assertEqual(2, workflow.count("github.event.pull_request.head.repo.full_name == 'Samuel-Ku/slukhayka'"))
