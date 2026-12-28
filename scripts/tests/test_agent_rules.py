"""The factory's operating rules are pinned in AGENTS.md, not only in chat.

This is a source guard, not a behaviour proof: it keeps the always-loaded
instruction file from losing or weakening a rule silently. Its witness is
enrolled in `scripts/guard_witnesses.py`, where a mutation of one rule must
redden this test.
"""

import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
AGENTS = ROOT / "AGENTS.md"
sys.path.insert(0, str(ROOT / "scripts"))

from agent_rules import HEADING, RULES  # noqa: E402


class AgentRulesTest(unittest.TestCase):
    def test_operating_rules_are_pinned_in_agents(self):
        text = AGENTS.read_text(encoding="utf-8")
        self.assertEqual(1, text.count(HEADING))
        section = text.split(HEADING, 1)[1].split("\n## ", 1)[0]
        actual = tuple(line for line in section.splitlines() if line[:1].isdigit())
        self.assertEqual(RULES, actual)


if __name__ == "__main__":
    unittest.main()
