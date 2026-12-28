"""Known rankings for the offline evaluator, independent of the Android algorithm."""
import unittest

from scripts.recommend.evaluate_replay import compare, e5, paired_start, potion, score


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

    def test_graphs_must_cover_the_same_seven_daily_snapshots(self):
        day = 86_400_000
        base = dict(model=potion.MODEL, generatedAt=0, expiresAt=7 * day,
                    catalogSha256="a" * 64, workKeys=["a", "b"], neighbors=[[[1, 0.9]], []])
        trial = dict(base, model=e5.MODEL, revision=e5.REVISION, generatedAt=day - 1,
                     expiresAt=8 * day - 1)
        self.assertEqual(day - 1, paired_start(base, trial))
        for change in (dict(generatedAt=day), dict(catalogSha256="b" * 64),
                       dict(workKeys=["a", "c"]), dict(neighbors=[[], []]),
                       dict(revision="0" * 40), dict(model=potion.MODEL)):
            with self.subTest(change=change), self.assertRaises(ValueError):
                paired_start(base, dict(trial, **change))

    def test_controls_preserve_order_but_membership_ignores_reordering(self):
        reordered = {index: row[::-1] for index, row in self.rows.items()}
        base = dict(light=self.rows, local=self.rows, hybrid=reordered)
        trial = dict(base, hybrid={**self.rows, ("a", 1): list("ulmnopqrst")})
        self.assertEqual(dict(vs_local=1, vs_potion=1), compare(base, trial))
        for control in ("light", "local"):
            with self.subTest(control=control), self.assertRaises(ValueError):
                compare(base, {**trial, control: reordered})
