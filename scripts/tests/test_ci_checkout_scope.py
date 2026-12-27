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
                checkout = steps.split("      - name: Checkout\n", 1)[1].split("      - name:", 1)[0]
                self.assertIn(f"if: needs.classify.outputs.{scope} == 'true'", checkout)
                self.assertIn("uses: actions/checkout@", checkout)
