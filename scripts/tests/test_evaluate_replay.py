"""Known rankings for the offline evaluator, independent of the Android algorithm."""
import unittest

from scripts.recommend.evaluate_replay import score


class ReplayTest(unittest.TestCase):
    def setUp(self):
        self.catalog = set("abcdefghijklmnopqrstuv")
        self.labels = [dict(seed="a", expected=["b"], avoid=["c"])]
        self.rows = {("a", 0): list("bcdefghijk"), ("a", 1): list("blmnopqrst")}

    def test_repeats_count_once_for_coverage_and_each_time_for_exposure(self):
        report = score(self.labels, self.rows, self.catalog, 2)
        self.assertEqual(1, report["ndcg_at_10"])
        self.assertEqual(1, report["hit_at_10"])
        self.assertEqual(1, report["distinct_hits"])
        self.assertEqual(2, report["labelled_hits"])
        self.assertEqual(1, report["median_repeats"])
        self.assertEqual(1, report["avoid_appearances"])

    def test_lower_rank_and_a_missed_day_reduce_discounted_gain(self):
        self.rows["a", 0] = list("cbdefghijk")
        self.rows["a", 1] = list("klmnopqrst")
        report = score(self.labels, self.rows, self.catalog, 2)
        self.assertEqual(0.3155, report["ndcg_at_10"])
        self.assertEqual(0.5, report["hit_at_10"])

    def test_recall_counts_fraction_of_the_relevant_set(self):
        self.labels[0]["expected"].append("u")
        report = score(self.labels, self.rows, self.catalog, 2)
        self.assertEqual(0.5, report["recall_at_10"])
        self.assertEqual(1, report["hit_at_10"])

    def test_incomplete_or_leaking_shelves_are_rejected(self):
        for row in ("bcdefghi", "bbcdefghij", "abcdefghij", "zbcdefghij"):
            with self.subTest(row=row), self.assertRaises(ValueError):
                score(self.labels, {("a", 0): list(row)}, self.catalog, 1)
        with self.assertRaises(ValueError):
            score(self.labels, self.rows, self.catalog, 3)

    def test_unknown_or_contradictory_judgements_are_rejected(self):
        for key in ("a", "c", "z"):
            with self.subTest(key=key), self.assertRaises(ValueError):
                score([dict(seed="a", expected=[key], avoid=["c"])], self.rows, self.catalog, 2)
