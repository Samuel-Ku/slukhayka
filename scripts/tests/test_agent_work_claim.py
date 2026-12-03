import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time
import unittest
from concurrent.futures import ThreadPoolExecutor


SCRIPT = Path(__file__).resolve().parents[1] / "agent-work-claim.py"
ORIGIN = "https://github.com/Samuel-Ku/slukhayka"
HEAD = "a" * 40

# Exercise the CLI and real Git metadata with a local substitute for the GitHub read.
CLI_WITH_GITHUB_FIXTURE = """
import fcntl
from pathlib import Path
import runpy
import subprocess
import sys
import time
from unittest.mock import patch

response = Path(sys.argv[1])
sys.argv = sys.argv[2:]
real_check_output = subprocess.check_output
real_flock = fcntl.flock
race_probe = response.with_name("probe-contention")
observed = response.with_name("rollback-lock")

def check_output(command, **kwargs):
    if command[0] == "gh":
        assert command[:7] == [
            "gh", "pr", "view", "31", "--repo", "Samuel-Ku/slukhayka", "--json",
        ], command
        if sys.argv[1] == "handoff-apply" and race_probe.exists():
            observed.with_name("handoff-has-lock").touch()
            deadline = time.monotonic() + 5
            while not observed.exists():
                if time.monotonic() >= deadline:
                    raise TimeoutError("rollback never reached the claim lock")
                time.sleep(0.01)
        replacement = response.with_name("claim-replacement.json")
        if replacement.exists():
            path = response.parent / ".git" / "agent-work-claims" / "18.json"
            replacement.replace(path)
        return response.read_text(encoding="utf-8")
    return real_check_output(command, **kwargs)

def flock(lock, mode):
    if sys.argv[1] == "rollback" and race_probe.exists():
        try:
            real_flock(lock, mode | fcntl.LOCK_NB)
        except BlockingIOError:
            observed.write_text("busy", encoding="utf-8")
        else:
            observed.write_text("free", encoding="utf-8")
            return
    real_flock(lock, mode)

with (patch.object(subprocess, "check_output", side_effect=check_output),
      patch.object(fcntl, "flock", side_effect=flock)):
    runpy.run_path(sys.argv[0], run_name="__main__")
"""


class HandoffTest(unittest.TestCase):
    def setUp(self):
        root = tempfile.TemporaryDirectory()
        self.addCleanup(root.cleanup)
        self.repo = Path(root.name)
        self.env = {key: value for key, value in os.environ.items() if not key.startswith("GIT_")}
        subprocess.run(["git", "init", "-q"], cwd=self.repo, env=self.env, check=True)
        subprocess.run(
            ["git", "remote", "add", "origin", ORIGIN + ".git"],
            cwd=self.repo, env=self.env, check=True,
        )
        self.response = self.repo / "pull.json"
        self.receipt = self.repo / "handoff.json"
        self.claim_path = self.repo / ".git" / "agent-work-claims" / "18.json"
        self.set_pull()
        acquired = self.run_cli("acquire", "18", "--owner", "factory:task", "--reservation", "slot")
        self.assertEqual(acquired.returncode, 0, acquired.stderr)
        self.original = self.claim_path.read_bytes()

    def set_pull(self, **overrides):
        data = {
            "number": 31,
            "state": "OPEN",
            "isDraft": True,
            "headRefOid": HEAD,
            "url": f"{ORIGIN}/pull/31",
            "closingIssuesReferences": [{"number": 18, "url": f"{ORIGIN}/issues/18"}],
        }
        self.response.write_text(json.dumps({**data, **overrides}), encoding="utf-8")

    def run_cli(self, *args, stdin=None):
        return subprocess.run(
            [sys.executable, "-c", CLI_WITH_GITHUB_FIXTURE, str(self.response), str(SCRIPT), *args],
            cwd=self.repo, env=self.env, capture_output=True, encoding="utf-8",
            input=stdin, timeout=10,
        )

    def preview(self):
        return self.run_cli(
            "handoff-preview", "18", "--pr", "31", "--from-owner", "factory:task",
            "--to-owner", "chat:current", "--ready-owner", "queue:ready",
        )

    def approve(self):
        result = self.preview()
        self.assertEqual(result.returncode, 0, result.stderr)
        raw = result.stdout.encode("utf-8")
        self.receipt.write_bytes(raw)
        digest = hashlib.sha256(raw).hexdigest()
        self.assertEqual(result.stderr.strip(), f"receipt-sha256 {digest}")
        return digest

    def apply(self, digest):
        return self.run_cli("handoff-apply", str(self.receipt), "--receipt-sha256", digest)

    def test_preview_identifies_transition_and_apply_preserves_the_claim(self):
        digest = self.approve()
        self.assertEqual(self.claim_path.read_bytes(), self.original)
        receipt = json.loads(self.receipt.read_bytes())
        self.assertEqual(
            {key: receipt[key] for key in ("issue", "pr", "operation", "fromOwner",
                                          "toOwner", "headSha", "readyOwner", "isDraft")},
            {"issue": 18, "pr": 31, "operation": "transfer-claim", "fromOwner": "factory:task",
             "toOwner": "chat:current", "headSha": HEAD, "readyOwner": "queue:ready", "isDraft": True},
        )

        with ThreadPoolExecutor(max_workers=2) as workers:
            results = list(workers.map(self.apply, [digest, digest]))
        self.assertEqual(sorted(result.returncode for result in results), [0, 2])
        claim = json.loads(self.claim_path.read_bytes())
        self.assertEqual(claim["ownerThread"], "chat:current")
        self.assertEqual(claim["handoff"]["receiptSha256"], digest)
        self.assertEqual(claim["handoff"]["readyOwner"], "queue:ready")
        self.assertEqual(claim["handoff"]["headSha"], HEAD)
        self.assertEqual(
            {key: claim[key] for key in ("issue", "reservation", "status", "createdAt", "plan")},
            {key: value for key, value in json.loads(self.original).items() if key != "ownerThread"},
        )
        status = self.run_cli("status", "18")
        self.assertEqual(status.returncode, 0, status.stderr)
        self.assertEqual(json.loads(status.stdout)["claims"], [claim])

    def test_refuses_when_the_pr_head_or_ready_state_moves(self):
        digest = self.approve()
        for drift in ({"headRefOid": "b" * 40}, {"isDraft": False}, {"state": "CLOSED"}):
            with self.subTest(drift=drift):
                self.set_pull(**drift)
                self.assertEqual(self.apply(digest).returncode, 2)
                self.assertEqual(self.claim_path.read_bytes(), self.original)

    def test_refuses_when_owner_or_reservation_changes_even_with_same_head(self):
        digest = self.approve()
        for drift in ({"ownerThread": "chat:other"}, {"reservation": "replaced-slot"}):
            with self.subTest(drift=drift):
                modified = json.dumps({**json.loads(self.original), **drift}).encode("utf-8")
                self.claim_path.write_bytes(modified)
                self.assertEqual(self.apply(digest).returncode, 2)
                self.assertEqual(self.claim_path.read_bytes(), modified)

    def test_refuses_edited_or_malformed_receipt(self):
        digest = self.approve()
        self.receipt.write_text("{}", encoding="utf-8")
        self.assertIn("approved digest", self.apply(digest).stderr)
        result = self.apply(hashlib.sha256(b"{}").hexdigest())
        self.assertEqual(result.returncode, 2)
        self.assertIn("invalid handoff preview receipt", result.stderr)
        self.assertEqual(self.claim_path.read_bytes(), self.original)

    def test_rechecks_claim_after_the_remote_read_before_replacing(self):
        digest = self.approve()
        modified = json.dumps({**json.loads(self.original), "reservation": "new-slot"})
        (self.repo / "claim-replacement.json").write_text(modified, encoding="utf-8")
        result = self.apply(digest)
        self.assertEqual(result.returncode, 2)
        self.assertIn("reservation changed", result.stderr)
        self.assertEqual(self.claim_path.read_text(encoding="utf-8"), modified)

    def test_rollback_waits_for_handoff_and_preserves_the_new_owner(self):
        digest = self.approve()
        (self.repo / "probe-contention").touch()
        marker = self.repo / "handoff-has-lock"
        with ThreadPoolExecutor(max_workers=1) as workers:
            handoff = workers.submit(self.apply, digest)
            deadline = time.monotonic() + 5
            while not marker.exists() and not handoff.done() and time.monotonic() < deadline:
                time.sleep(0.01)
            self.assertTrue(marker.exists(), "handoff did not enter the protected GitHub read")
            rollback = self.run_cli("rollback", "18", stdin=self.original.decode("utf-8"))
            applied = handoff.result()

        self.assertEqual(applied.returncode, 0, applied.stderr)
        self.assertEqual((self.repo / "rollback-lock").read_text(encoding="utf-8"), "busy")
        self.assertEqual(rollback.returncode, 2, rollback.stderr)
        self.assertIn("reservation changed", rollback.stderr)
        self.assertEqual(json.loads(self.claim_path.read_bytes())["ownerThread"], "chat:current")

    def test_rollback_refuses_a_later_acquire_with_the_same_owner_and_name(self):
        acquired = self.original.decode("utf-8")
        rollback = self.run_cli("rollback", "18", stdin=acquired)
        self.assertEqual(rollback.returncode, 0, rollback.stderr)
        self.assertFalse(self.claim_path.exists())
        retried = self.run_cli("acquire", "18", "--owner", "factory:task", "--reservation", "slot")
        self.assertEqual(retried.returncode, 0, retried.stderr)
        new_record = self.claim_path.read_bytes()

        rollback = self.run_cli("rollback", "18", stdin=acquired)

        self.assertEqual(rollback.returncode, 2, rollback.stderr)
        self.assertEqual(self.claim_path.read_bytes(), new_record)

    def test_preview_requires_linked_issue_in_same_repository(self):
        self.set_pull(closingIssuesReferences=[
            {"number": 18, "url": "https://github.com/OtherOrg/other/issues/18"},
        ])
        result = self.preview()
        self.assertEqual(result.returncode, 2)
        self.assertIn("not linked", result.stderr)
        self.assertEqual(self.claim_path.read_bytes(), self.original)

    def test_preview_requires_full_git_head(self):
        self.set_pull(headRefOid="a" * 7)
        result = self.preview()
        self.assertEqual(result.returncode, 2)
        self.assertIn("full PR head SHA", result.stderr)
        self.assertEqual(self.claim_path.read_bytes(), self.original)
