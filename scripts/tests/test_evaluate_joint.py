"""Known shelves for calibration and mixed-interest experiments."""
import unittest

from scripts.recommend.evaluate_joint import WEIGHTS, flatten, metrics, select_weight


class JointTest(unittest.TestCase):
    def setUp(self):
        self.catalog = set("abcdefghijklmnopqrstuvwxyz")
        self.pair = dict(seeds=["a", "b"], expected=[list("cde"), list("fgh")], avoid=list("ij"))
        self.pairs = [self.pair]
        self.labels = flatten(self.pairs, [], self.catalog)

    def test_selects_gain_then_recall_then_smallest_weight(self):
        grid = {str(w): dict(ndcg_at_10=0.2, recall_at_10=0.3) for w in WEIGHTS}
        self.assertEqual(min(WEIGHTS), select_weight(grid))
        grid["0.2"]["recall_at_10"] = 0.4
        self.assertEqual(0.2, select_weight(grid))
        grid["0.4"]["ndcg_at_10"] = 0.21
        self.assertEqual(0.4, select_weight(grid))

    def test_rejects_calibration_leak_and_overlapping_interests(self):
        for seed in self.pair["seeds"]:
            with self.assertRaises(ValueError):
                flatten(self.pairs, [dict(seed="k", expected=[seed], avoid=[])], self.catalog)
        self.pair["expected"][1][0] = "c"
        with self.assertRaises(ValueError):
            flatten(self.pairs, [], self.catalog)

    def test_two_hits_on_same_topic_do_not_cover_both(self):
        shelves = {("a", 0): list("cdklmnopqr"), ("a", 1): list("cfkstuvwxy"),
                   ("a", 2): list("cflstuvwxy")}
        result = metrics(self.pairs, self.labels, shelves, self.catalog, days=3)
        self.assertEqual(2, result["both_interests"])
        self.assertEqual(1, result["transitions_above_two"])
        self.assertEqual(3, result["distinct_hits"])
        self.assertEqual(6, result["labelled_hits"])

    def test_second_seed_cannot_be_a_recommendation(self):
        with self.assertRaises(ValueError):
            metrics(self.pairs, self.labels, {("a", 0): list("bcdklmnopq")}, self.catalog, days=1)
