import json
import unittest
from dataclasses import replace
from scripts.recommend.build_collaborative import EvaluationGraph, Fact, Receipt, build


class CollaborativeGraphTest(unittest.TestCase):
    def setUp(self):
        self.receipts = {}
        self.catalog = {"x", "y", "z", "a", "b"}
        self.facts = []
        for i in range(50):
            uid = f"listener-{i}"
            self.receipts[uid, "phone"] = Receipt(1, 2, True)
            self.facts.extend(Fact(uid, "phone", 1, key, 1, completed=True)
                              for key in ("xyzab" if i < 10 else "xyz"))

    def graph(self):
        return build(self.facts, self.receipts, 1, 0, self.catalog)

    def test_exact_support_and_no_private_fields(self):
        graph = self.graph()
        keys = graph["workKeys"]
        self.assertIn([keys.index("b"), .5], graph["neighbors"][keys.index("a")])
        self.assertNotIn("listener-", json.dumps(graph))
        self.assertNotIn("phone", json.dumps(graph))
        self.assertNotIn("support", json.dumps(graph))
        self.assertEqual(72 * 3600000, graph["expiresAt"])

    def test_49_profiles_or_old_consent_gives_no_graph(self):
        self.receipts["listener-49", "phone"] = Receipt(1, 1, True)
        self.assertIsNone(self.graph())
        self.receipts["listener-49", "phone"] = Receipt(2, 2, True)
        self.assertIsNone(self.graph())

    def test_nine_people_with_duplicate_devices_cannot_publish_an_edge(self):
        self.facts = [f for f in self.facts if not (f.work == "a" and f.profile == "listener-9")]
        self.receipts["listener-0", "tablet"] = Receipt(1, 2, True)
        self.facts += [replace(f, device="tablet") for f in self.facts if f.profile == "listener-0"]
        self.assertNotIn("a", self.graph()["workKeys"])

    def test_popular_works_with_only_nine_shared_listeners_have_no_edge(self):
        self.facts = [f for f in self.facts if not (f.work == "a" and f.profile == "listener-9")]
        self.facts.append(Fact("listener-10", "phone", 1, "a", 1, completed=True))
        graph = self.graph()
        keys = graph["workKeys"]
        for source, target in (("a", "b"), ("b", "a")):
            row = graph["neighbors"][keys.index(source)]
            self.assertNotIn(keys.index(target), [index for index, _ in row])

    def test_low_or_neutral_rating_overrides_completion_and_favorite(self):
        for rating in (1, 2, 3):
            self.facts.insert(0, Fact("listener-0", "phone", 1, "a", rating + 1,
                                      rating=rating, favorite=True, completed=True))
            self.assertNotIn("a", self.graph()["workKeys"])

    def test_revocation_expiration_and_failed_rebuild_hide_old_graph(self):
        cache = EvaluationGraph()
        cache.rebuild(self.facts, self.receipts, 1, 0, self.catalog)
        self.assertIsNotNone(cache.read(1, 1))
        self.assertIsNone(cache.read(1, 72 * 3600000))
        self.assertIsNone(cache.read(2, 1))
        with self.assertRaises(ValueError):
            cache.rebuild(self.facts + [replace(self.facts[0], rating=8)], self.receipts, 2, 2, self.catalog)
        self.assertIsNone(cache.read(1, 3))
        self.receipts["listener-0", "phone"] = Receipt(2, 2, False)
        cache.rebuild(self.facts, self.receipts, 3, 3, self.catalog)
        self.assertIsNone(cache.read(3, 4))
        with self.assertRaises(ValueError):
            cache.rebuild(self.facts, self.receipts, 1, 4, self.catalog)

    def test_hybrid_replay_never_restores_hidden_or_disliked_books(self):
        from scripts.recommend.build_collaborative import rerank
        graph = self.graph()
        local = {"a": .1, "z": .9, "uncovered": .15}
        def replay(generation):
            return rerank(graph, local, {"b": 1, "x": -1}, {"z"}, generation=generation, now_ms=1)
        self.assertEqual("a", max(replay(1), key=replay(1).get))
        self.assertNotIn("z", replay(1))
        self.assertEqual({"a": .1, "uncovered": .15}, replay(2))
        self.assertEqual(.15, replay(1)["uncovered"])
