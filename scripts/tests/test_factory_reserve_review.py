"""Public reserve review CLI with fixture provider and GitHub replies."""

import contextlib
import fcntl
import hashlib
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import urllib.error

from scripts import factory_reserve_review as reserve
from scripts.factory_review_benchmark import CASES, INSTRUCTIONS, MODELS, POLICY


NOW = 1_800_000_000
MODEL = MODELS["flint"]
BASE = "b" * 40


class FactoryReserveReviewTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.state = self.root / "state"
        self.sent = []
        self.failure = None
        self.changed_head = None
        self.receipts = []
        for case, (packet, verdict, _) in CASES.items():
            path = self.root / f"{case}.json"
            path.write_text(json.dumps({
                "checked_at": NOW - 60,
                "requested_model": MODEL,
                "case": case,
                "status": "matched",
                "verdict": verdict,
                "packet_sha256": hashlib.sha256((INSTRUCTIONS + POLICY + "\n" + packet).encode()).hexdigest(),
            }))
            self.receipts += ["--calibration", str(path)]

    def invoke(self, pr=10, *, model="flint", receipts=None, now=NOW, cost=0, context=60000):
        head = str(pr % 10) * 40

        def request(url, *, limit=2_000_000, headers=None, payload=None):
            self.sent.append((url, headers, payload))
            if url.endswith("/models"):
                return json.dumps({"data": [{
                    "id": MODELS[model], "context_length": context,
                    "supported_parameters": ["tools"],
                    "pricing": {"prompt": "0", "completion": "0", "request": "0"},
                }]}).encode()
            if url.endswith(f"/pulls/{pr}"):
                return json.dumps({
                    "state": "open",
                    "base": {"sha": BASE, "repo": {"private": False}},
                    "head": {"sha": self.changed_head or head, "repo": {"private": False}},
                }).encode()
            if "/compare/" in url:
                return b"diff --git a/public.txt b/public.txt\n"
            if url.endswith("/chat/completions"):
                if self.failure:
                    raise self.failure
                return json.dumps({
                    "model": MODELS[model], "usage": {"cost": cost},
                    "choices": [{"finish_reason": "stop", "message": {"content": "public review"}}],
                }).encode()
            raise AssertionError(f"unrecognized URL {url}")

        with (
            patch.object(reserve, "STATE", self.state),
            patch.object(reserve, "request", side_effect=request),
            patch.object(reserve.time, "time", return_value=now),
            patch.dict("os.environ", {"DSH_OPENROUTER_API_KEY": "test-key"}),
            contextlib.redirect_stdout(io.StringIO()) as stdout,
            contextlib.redirect_stderr(io.StringIO()) as stderr,
        ):
            code = reserve.main([
                str(pr), head, "--model", model, "--trigger", "disputed-verdict",
                *(self.receipts if receipts is None else receipts),
            ])
        return code, stdout.getvalue(), stderr.getvalue()

    def model_calls(self):
        return [(url, headers, payload) for url, headers, payload in self.sent if payload]

    def test_sends_exact_public_head_once_with_zero_price_ceiling(self):
        code, stdout, stderr = self.invoke()
        self.assertEqual(0, code, stderr)
        self.assertEqual({"model": MODEL, "cost": 0, "verdict": "public review"},
                         {name: json.loads(stdout)[name] for name in ("model", "cost", "verdict")})
        self.assertIn(f"/compare/{BASE}...{'0' * 40}", self.sent[2][0])
        _, headers, payload = self.model_calls()[0]
        self.assertEqual("Bearer test-key", headers["Authorization"])
        self.assertEqual({"prompt": 0, "completion": 0}, payload["provider"]["max_price"])
        self.assertFalse(payload["provider"]["allow_fallbacks"])
        self.assertEqual(1, self.invoke()[0])
        self.assertEqual(1, len(self.model_calls()))

    def test_second_pr_with_the_same_head_cannot_spend_another_attempt(self):
        self.assertEqual(0, self.invoke(pr=10)[0])
        code, _, error = self.invoke(pr=20)
        self.assertEqual(1, code)
        self.assertIn("already been attempted", error)
        self.assertEqual(1, len(self.model_calls()))

    def test_insufficient_model_context_does_not_consume_a_review_attempt(self):
        code, stdout, error = self.invoke(context=4096)
        self.assertEqual(1, code)
        self.assertEqual("", stdout)
        self.assertIn("context cannot fit", error)
        self.assertEqual([], self.model_calls())
        self.assertEqual(0, self.invoke()[0])
        self.assertEqual(1, len(self.model_calls()))

    def test_nonzero_provider_cost_never_produces_a_completed_receipt(self):
        code, stdout, error = self.invoke(cost=0.01)
        self.assertEqual(1, code)
        self.assertEqual("", stdout)
        self.assertIn("no complete zero-cost verdict", error)
        self.assertEqual(1, len(self.model_calls()))
        code, _, error = self.invoke()
        self.assertEqual(1, code)
        self.assertIn("already been attempted", error)
        self.assertEqual(1, len(self.model_calls()))

    def test_refuses_stale_or_mismatched_calibration_before_network(self):
        path = self.root / "clean.json"
        original = json.loads(path.read_text())
        for fields in (
            {"checked_at": NOW - 7 * 86400 - 1},
            {"requested_model": MODELS["gemma"]},
            {"packet_sha256": "f" * 64},
            {"status": "rate-limited"},
        ):
            with self.subTest(fields=fields):
                path.write_text(json.dumps({**original, **fields}))
                code, _, error = self.invoke()
                self.assertEqual(1, code)
                self.assertIn("calibration", error)
        self.assertEqual([], self.sent)

    def test_refuses_changed_head_without_sending_to_provider(self):
        self.changed_head = "a" * 40
        code, _, error = self.invoke()
        self.assertEqual(1, code)
        self.assertIn("head has changed", error)
        self.assertEqual([], self.model_calls())
        self.changed_head = None
        self.assertEqual(0, self.invoke()[0])

    def test_retry_after_parks_all_reserve_models_and_consumes_one_attempt(self):
        self.failure = urllib.error.HTTPError(
            "https://openrouter.ai/api/v1/chat/completions", 429, "rate-limited",
            {"Retry-After": "600"}, None,
        )
        self.assertEqual(1, self.invoke()[0])
        self.failure = None
        code, _, error = self.invoke(pr=11, now=NOW + 599)
        self.assertEqual(1, code)
        self.assertIn("cooldown", error)
        self.assertEqual(1, len(self.model_calls()))
        self.assertEqual(0, self.invoke(pr=11, now=NOW + 600)[0])
        code, _, error = self.invoke(pr=12, now=NOW + 601)
        self.assertEqual(1, code)
        self.assertIn("rolling 24-hour window", error)
        self.assertEqual(2, len(self.model_calls()))

    def test_refuses_a_symlink_calibration_even_if_its_target_is_valid(self):
        path = self.root / "clean.json"
        target = path.rename(self.root / "clean-real.json")
        path.symlink_to(target)
        self.assertEqual(1, self.invoke()[0])
        self.assertEqual([], self.sent)

    def test_refuses_nonregular_calibration_without_reading_it(self):
        path = self.root / "clean.json"
        path.unlink()
        path.mkdir()
        self.assertEqual(1, self.invoke()[0])
        self.assertEqual([], self.sent)

    def test_refuses_nonprivate_or_symlink_state_directory(self):
        self.state.mkdir(mode=0o755)
        self.assertEqual(1, self.invoke()[0])
        self.state.rmdir()
        actual = self.root / "actual"
        actual.mkdir(mode=0o700)
        self.state.symlink_to(actual, target_is_directory=True)
        self.assertEqual(1, self.invoke()[0])
        self.assertEqual([], self.sent)

    def test_refuses_unsafe_state_entries_before_network(self):
        self.state.mkdir(mode=0o700)
        target = self.root / "outside"
        target.write_text("unchanged")
        target.chmod(0o600)
        for name in ("reserve-review.lock", "reserve-review.sqlite3", "reserve-review.sqlite3-journal"):
            path = self.state / name
            for create in (path.symlink_to, path.hardlink_to):
                with self.subTest(path=name, create=create.__name__):
                    create(target)
                    self.assertEqual(1, self.invoke()[0])
                    path.unlink()
            path.mkdir()
            self.assertEqual(1, self.invoke()[0])
            path.rmdir()
        self.assertEqual([], self.sent)
        self.assertEqual("unchanged", target.read_text())

    def test_refuses_concurrent_provider_request_before_network(self):
        self.state.mkdir(mode=0o700)
        with (self.state / "reserve-review.lock").open("a") as in_flight:
            Path(in_flight.name).chmod(0o600)
            fcntl.flock(in_flight, fcntl.LOCK_EX | fcntl.LOCK_NB)
            code, _, error = self.invoke()
        self.assertEqual(1, code)
        self.assertIn("already has a request in flight", error)
        self.assertEqual([], self.sent)


if __name__ == "__main__":
    unittest.main()
