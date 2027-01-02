from pathlib import Path
import re
import unittest


WORKFLOW = (Path(__file__).resolve().parents[2] / ".github/workflows/ci.yml").read_text()


class CheckoutScopeTest(unittest.TestCase):
    def test_checkout_follows_the_same_scope_as_setup(self):
        for job in ("lint", "r8-minified-apk", "jvm-partitions", "coverage",
                    "recommendation-eval", "accessibility-api35", "web"):
            with self.subTest(job=job):
                scope = "web" if job == "web" else "android"
                steps = re.split(r"^  [\w-]+:", WORKFLOW.split(f"\n  {job}:\n", 1)[1], maxsplit=1, flags=re.M)[0]
                # Step guards alone still allocate a runner per matrix entry.
                header = steps.split("    steps:", 1)[0]
                release_dependency = job in ("jvm-partitions", "accessibility-api35")
                condition = f"    if: needs.classify.outputs.{scope} == 'true'"
                if release_dependency:
                    # Signing waits for these jobs even on a docs-only release.
                    condition += (" || github.event_name == 'workflow_dispatch'"
                                  " || (github.event_name == 'push' && startsWith(github.ref, 'refs/heads/release/'))")
                self.assertIn(condition, header.splitlines())
                checkout = steps.split("      - name: Checkout\n", 1)[1].split("      - name:", 1)[0]
                self.assertIn(f"if: needs.classify.outputs.{scope} == 'true'", checkout)
                self.assertIn("uses: actions/checkout@", checkout)

    def test_git_guards_keep_history_and_only_materialize_their_inputs(self):
        for job, paths in {
            "migration-slot": ["/scripts/check-migration-slot.sh", "/app/schemas/",
                               "/app/src/main/java/com/slukhayka/audiobooks/data/db/AudiobookDatabase.kt"],
            "base-sync": ["/scripts/check-base-sync.sh"],
            "test-count-guard": ["/scripts/test_count_guard.py"],
            "adr-numbers": ["/.github/workflows/ci.yml"],
            "classify": ["/.github/workflows/ci.yml", "/scripts/full_functional_gate.py"],
        }.items():
            with self.subTest(job=job):
                checkout = WORKFLOW.split(f"\n  {job}:\n", 1)[1].split("uses: actions/checkout@", 1)[1]
                checkout = checkout.split("\n      - ", 1)[0]
                self.assertIn("fetch-depth: 0", checkout)
                self.assertIn("sparse-checkout-cone-mode: false", checkout)
                self.assertEqual(re.findall(r"^            (/\S+)$", checkout, re.M), paths)

    def test_report_evidence_stays_before_the_signed_build_and_keeps_its_apk_check(self):
        classify = WORKFLOW.split("\n  classify:\n", 1)[1].split("\n  lint:\n", 1)[0]
        self.assertIn("      actions: read", classify)
        self.assertIn("      evidence: ${{ steps.d.outputs.evidence }}", classify)
        self.assertIn("GH_TOKEN: ${{ github.token }}", classify)
        self.assertIn("--release-evidence", classify)
        self.assertIn("docs/releases/full-functional-gate.json", classify)
        signed = WORKFLOW.split("\n  signed-smoke-apk:\n", 1)[1]
        needs = signed.split("\n    runs-on:", 1)[0]
        for job in ("classify", "jvm-partitions", "accessibility-api35"):
            self.assertIn(job, needs)
        self.assertIn("Show Android verification evidence", signed)
        self.assertIn("needs.classify.outputs.evidence", signed)
        self.assertIn("./gradlew :app:assembleRelease", signed)
        self.assertIn("if-no-files-found: error", signed)
        r8 = WORKFLOW.split("\n  r8-minified-apk:\n", 1)[1].split("\n  jvm-partitions:\n", 1)[0]
        self.assertIn("Verify the canary is a non-debuggable .debug build", r8)
