import json
from pathlib import Path
import subprocess
import sys
import unittest
from unittest.mock import patch

from scripts.recommend import pilot_collaborative as pilot


class CollaborativePilotTest(unittest.TestCase):
    def test_holdout_absent_from_training_and_local_history(self):
        catalog, receipts, facts, targets = pilot.fixture()
        self.assertEqual(len(receipts), len(targets))
        self.assertGreaterEqual(len(targets), 50)
        for profile, target in targets.items():
            history = [f for f in facts if f.profile == profile]
            self.assertNotIn(target, {f.work for f in history})
            scores, positive, negative = pilot.local_pool(catalog, history)
            self.assertIn(target, scores)
            self.assertGreater(len(scores) - len(negative), 10)
            self.assertGreaterEqual(len(positive), 3)
            self.assertEqual(negative, {f.work for f in history if f.rating == 1})
            self.assertEqual(len(negative), 1)
            self.assertTrue(negative.issubset(scores))

    def test_cli_replays_only_aggregate_metrics(self):
        script = Path(pilot.__file__)
        output = subprocess.check_output([sys.executable, "-B", str(script)], text=True)
        report = json.loads(output)
        self.assertEqual(report, pilot.run())
        self.assertEqual(report, {
            "cases": 120,
            "levels": [
                dict(percent=p, training_profiles=n, graph_available=available,
                     coverage=changed / 120, hit_at_10=hits / 120)
                for p, n, available, changed, hits in [
                    (10, 12, False, 0, 49),
                    (25, 30, False, 0, 49),
                    (50, 60, True, 4, 51),
                    (75, 90, True, 56, 80),
                    (100, 120, True, 102, 96),
                ]
            ],
            "local_hit_at_10": 49 / 120,
            "collaborative_hit_at_10": 96 / 120,
            "negative_leaks": 0,
            "revocation_blocked_graph": True,
            "stale_graph_changes": 0,
        })

    def test_nested_training_cohorts_and_fixed_evaluation_pool(self):
        _, receipts, _, targets = pilot.fixture()
        previous = set()
        for level, cohort in pilot.cohorts(receipts):
            self.assertEqual(len(cohort), len(targets) * level // 100)
            self.assertLess(previous, set(cohort))
            self.assertTrue(all(profile in targets for profile, _ in cohort))
            previous = set(cohort)
        self.assertEqual(previous, set(receipts))

    def test_without_edges_the_two_rankings_agree(self):
        empty = dict(consentGeneration=1, generatedAt=0, expiresAt=1, workKeys=[], neighbors=[])
        with patch.object(pilot.model, "build", return_value=empty):
            report = pilot.run()
        for level in report["levels"]:
            self.assertTrue(level["graph_available"])
            self.assertEqual(level["coverage"], 0)
            self.assertEqual(report["local_hit_at_10"], level["hit_at_10"])
