"""Public behavior of the opt-in model benchmark using a stand-in DSH executable."""

import contextlib
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from scripts import factory_review_benchmark as benchmark


FLINT = "recursive/flint-v1.0:free"


class FactoryReviewBenchmarkTest(unittest.TestCase):
    def run_benchmark(self, response, case="clean", *, fail=None, price="0"):
        with tempfile.TemporaryDirectory() as work:
            dsh = Path(work) / "dsh"
            calls = Path(work) / "calls"
            dsh.write_text(
                "#!/usr/bin/env python3\n"
                "import pathlib, sys\n"
                f"p = pathlib.Path({str(calls)!r})\n"
                "patch = pathlib.Path(sys.argv[sys.argv.index('--patch') + 1]).read_text()\n"
                "p.write_text(patch + '\\n' + sys.argv[-1])\n"
                + (f"print({fail!r},file=sys.stderr); sys.exit(1)\n" if fail else f"print({json.dumps({'type': 'final', 'text': response})!r})\n")
            )
            dsh.chmod(0o700)
            catalog = {"data": [{
                "id": FLINT,
                "pricing": {"prompt": price, "completion": "0"},
                "supported_parameters": ["tools"],
                "context_length": 100000,
            }]}
            with patch("urllib.request.urlopen", return_value=io.BytesIO(json.dumps(catalog).encode())):
                with contextlib.redirect_stdout(io.StringIO()) as output:
                    rc = benchmark.main(["--model", "flint", "--case", case, "--dsh", str(dsh)])
            return rc, json.loads(output.getvalue()), calls.read_text() if calls.exists() else None

    def test_pins_model_and_accepts_clean_public_case(self):
        rc, output, sent = self.run_benchmark('{"verdict":"clean","evidence":[]}')
        self.assertEqual(0, rc)
        self.assertEqual("matched", output["status"])
        self.assertEqual(FLINT, output["requested_model"])
        self.assertIsNone(output["served_model"])
        self.assertIn(FLINT, sent)
        self.assertIn("PUBLIC BENCHMARK", sent)

    def test_requires_exact_evidence_for_a_code_blocker(self):
        rc, output, _ = self.run_benchmark(
            '{"verdict":"code-blocker","evidence":["L1"]}', "code-blocker",
        )
        self.assertEqual(1, rc)
        self.assertEqual("quality-miss", output["status"])
        self.assertEqual("code-blocker", output["verdict"])

    def test_accepts_missing_verification_as_a_separate_outcome(self):
        rc, output, _ = self.run_benchmark(
            '{"verdict":"missing-evidence","evidence":["E1"]}', "missing-evidence",
        )
        self.assertEqual(0, rc)
        self.assertEqual("matched", output["status"])
        self.assertEqual("missing-evidence", output["verdict"])

    def test_classifies_provider_rate_limit_separately_from_quality(self):
        rc, output, _ = self.run_benchmark(
            "", fail="dsh: RATE_LIMIT: 429: provider limit",
        )
        self.assertEqual(1, rc)
        self.assertEqual("rate-limited", output["status"])
        self.assertIsNone(output["verdict"])

    def test_classifies_unregistered_adapter_separately(self):
        rc, output, _ = self.run_benchmark(
            "", fail="dsh: NO_ADAPTER: no adapter is registered",
        )
        self.assertEqual(1, rc)
        self.assertEqual("no-adapter", output["status"])

    def test_rejects_non_free_catalog_before_running_dsh(self):
        rc, output, sent = self.run_benchmark("", price="0.01")
        self.assertEqual(1, rc)
        self.assertEqual("catalog-refused", output["status"])
        self.assertIsNone(sent)

    def test_suite_stops_without_spending_more_attempts_on_an_unavailable_model(self):
        for unavailable in ("rate-limited", "timeout"):
            with self.subTest(unavailable=unavailable):
                with patch.object(benchmark, "run_case", return_value={"status": unavailable}) as run:
                    with contextlib.redirect_stdout(io.StringIO()) as output:
                        self.assertEqual(1, benchmark.main(["--model", "flint", "--suite"]))
                    self.assertEqual(unavailable, json.loads(output.getvalue())["status"])
                self.assertEqual(1, run.call_count)


if __name__ == "__main__":
    unittest.main()
