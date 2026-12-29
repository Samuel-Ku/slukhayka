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
