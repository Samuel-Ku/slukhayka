"""GLM review wrapper: exact model/agent, caveman prompt, optional post."""

import os
from pathlib import Path
import subprocess
import tempfile
import unittest

REPO_ROOT = Path(__file__).resolve().parents[2]
SCRIPT = REPO_ROOT / "scripts" / "agent" / "glm-review.sh"

FAKE_GH = """#!/bin/sh
printf 'gh %s\\n' "$*" >> "$GLM_REVIEW_LOG"
if [ "$1 $2" = "pr view" ]; then
  printf '%s\\n' '{"headRefOid":"1234567890abcdef1234567890abcdef12345678"}'
fi
exit 0
"""

FAKE_OPENCODE = """#!/bin/sh
printf 'opencode %s\\n' "$*" >> "$GLM_REVIEW_LOG"
printf '%s\\n' 'context chatter'
printf '%s\\n' '## Spec review — head 12345678'
printf '%s\\n' '- AC1 PASS — File.kt:1 reason'
printf '%s\\n' 'VERDICT: PASS'
exit 0
"""


class GlmReviewTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.gh = self.root / "gh"
        self.gh.write_text(FAKE_GH, encoding="utf-8")
        self.gh.chmod(0o755)
        self.opencode = self.root / "opencode"
        self.opencode.write_text(FAKE_OPENCODE, encoding="utf-8")
        self.opencode.chmod(0o755)
        self.log = self.root / "log"

    def env(self):
        return {
            **os.environ,
            "GLM_REVIEW_GH": str(self.gh),
            "GLM_REVIEW_OPENCODE": str(self.opencode),
            "GLM_REVIEW_TMPDIR": str(self.root / "scratch"),
            "GLM_REVIEW_LOG": str(self.log),
        }

    def invoke(self, *args):
        return subprocess.run(
            [str(SCRIPT), *args], capture_output=True, text=True, env=self.env()
        )

    def test_uses_the_pinned_model_plan_agent_and_extracts_the_review(self):
        completed = self.invoke("42", "spec")

        self.assertEqual(0, completed.returncode, completed.stderr)
        self.assertIn("## Spec review — head 12345678", completed.stdout)
        self.assertIn("VERDICT: PASS", completed.stdout)
        calls = self.log.read_text()
        self.assertIn("--model opencode-go/glm-5.3", calls)
        self.assertIn("--agent plan", calls)
        self.assertIn("opencode run", calls)
        self.assertNotIn("pr review", calls)

    def test_post_publishes_the_extracted_body(self):
        completed = self.invoke("42", "spec", "--post")

        self.assertEqual(0, completed.returncode, completed.stderr)
        self.assertIn("pr review 42 --comment", self.log.read_text())

    def test_a_bad_kind_is_refused(self):
        completed = self.invoke("42", "style")

        self.assertEqual(2, completed.returncode)
        self.assertIn("spec або standards", completed.stderr)


if __name__ == "__main__":
    unittest.main()
