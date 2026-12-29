from pathlib import Path
import re
import unittest


WORKFLOW = Path(__file__).resolve().parents[2] / ".github/workflows/ci.yml"


class CheckoutScopeTest(unittest.TestCase):
    def test_checkout_follows_the_same_scope_as_setup(self):
        workflow = WORKFLOW.read_text()
        for job in ("lint", "r8-minified-apk", "jvm-partitions", "coverage",
                    "recommendation-eval", "accessibility-api35", "web"):
            with self.subTest(job=job):
                scope = "web" if job == "web" else "android"
                steps = re.split(r"^  [\w-]+:", workflow.split(f"\n  {job}:\n", 1)[1], maxsplit=1, flags=re.M)[0]
                # Step guards alone still allocate a runner per matrix entry.
                header = steps.split("    steps:", 1)[0]
                release_dependency = job in ("jvm-partitions", "accessibility-api35")
                prefix = "github.event_name != 'pull_request' || " if release_dependency else ""
                self.assertIn(f"    if: {prefix}needs.classify.outputs.{scope} == 'true'", header.splitlines())
                checkout = steps.split("      - name: Checkout\n", 1)[1].split("      - name:", 1)[0]
                self.assertIn(f"if: needs.classify.outputs.{scope} == 'true'", checkout)
                self.assertIn("uses: actions/checkout@", checkout)

    def test_git_guards_keep_history_and_only_materialize_their_inputs(self):
        workflow = WORKFLOW.read_text()
        for job, paths in {
            "migration-slot": ["/scripts/check-migration-slot.sh", "/app/schemas/",
                               "/app/src/main/java/com/slukhayka/audiobooks/data/db/AudiobookDatabase.kt"],
            "base-sync": ["/scripts/check-base-sync.sh"],
            "test-count-guard": ["/scripts/test_count_guard.py"],
            "adr-numbers": ["/.github/workflows/ci.yml"],
            "classify": ["/.github/workflows/ci.yml"],
        }.items():
            with self.subTest(job=job):
                checkout = workflow.split(f"\n  {job}:\n", 1)[1].split("uses: actions/checkout@", 1)[1]
                checkout = checkout.split("\n      - ", 1)[0]
                self.assertIn("fetch-depth: 0", checkout)
                self.assertIn("sparse-checkout-cone-mode: false", checkout)
                self.assertEqual(re.findall(r"^            (/\S+)$", checkout, re.M), paths)
