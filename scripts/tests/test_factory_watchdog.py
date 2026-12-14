"""AC-6: a ready action that does not move becomes visible (#2029).

Seam: evaluate()'s stall records. Two cycles without confirmed progress
name the obstacle and the next check time; confirmed progress closes a
stall; resource pressure cuts new parallelism without losing active proof.
"""

import importlib.util
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
SCRIPT = REPO / "scripts" / "factory" / "watchdog.py"

_spec = importlib.util.spec_from_file_location("factory_watchdog", SCRIPT)
mod = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(mod)

ACTIONS = [
    {"action_id": "oldest", "obstacle": "waiting on CI slot"},
    {"action_id": "moving", "obstacle": "waiting on CI slot"},
    {"action_id": "fresh", "obstacle": None},
]


class WatchdogTest(unittest.TestCase):
    def test_two_cycles_without_movement_name_the_obstacle(self):
        """«два цикли без руху називають перешкоду з часом перевірки» (AC-6)."""
        report = mod.evaluate(ACTIONS, cycles={"oldest": 2, "moving": 2, "fresh": 0},
                              progress=set(), now=1000)
        stalls = {s["action_id"]: s for s in report["stalls"]}
        self.assertIn("oldest", stalls)
        self.assertEqual("waiting on CI slot", stalls["oldest"]["obstacle"])
        self.assertEqual(1300, stalls["oldest"]["next_check_at"])
        self.assertEqual("oldest", report["oldest_ready"])
        self.assertNotIn("fresh", stalls)

    def test_confirmed_progress_closes_the_stall(self):
        """«підтверджений прогрес закриває простій» (AC-6)."""
        report = mod.evaluate(ACTIONS, cycles={"oldest": 5, "moving": 5, "fresh": 0},
                              progress={"oldest"}, now=1000)
        ids = [s["action_id"] for s in report["stalls"]]
        self.assertNotIn("oldest", ids)
        self.assertIn("moving", ids)

    def test_resource_pressure_cuts_parallelism_without_losing_proof(self):
        """«тиск ресурсів зменшує паралельність без втрати активних доказів» (AC-6)."""
        report = mod.evaluate(ACTIONS, cycles={"oldest": 0, "moving": 0, "fresh": 0},
                              progress=set(), now=1000,
                              memory_pressure=True, released_parallel=4,
                              active_work=["act-1", "act-2"],
                              completed_artifacts=["done-1"],
                              disk_low=True)
        self.assertLess(report["allowed_new_parallel"], 4)
        self.assertEqual(["act-1", "act-2"], report["preserved"])
        # Disk pressure may clean only finished artifacts, never active work.
        self.assertEqual(["done-1"], report["cleanup_allowed"])


if __name__ == "__main__":
    unittest.main()
