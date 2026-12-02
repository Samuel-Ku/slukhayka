import importlib.util
import pathlib
import unittest

SPEC = importlib.util.spec_from_file_location(
    "factory_free_catalog", pathlib.Path(__file__).parents[1] / "factory_free_catalog.py"
)
catalog = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(catalog)


class FreeCatalogTests(unittest.TestCase):
    def setUp(self):
        self.model = {
            "id": "recursive/flint-v1.0:free",
            "context_length": 262144,
            "pricing": {"prompt": "0", "completion": "0", "request": "0"},
            "supported_parameters": ["tools"],
        }

    def test_only_confirmed_catalog_entries_produce_a_pinned_dsh_overlay(self):
        self.assertIn(self.model["id"], catalog.overlay(self.model["id"], [self.model]))
        self.model["pricing"]["request"] = "0.01"
        with self.assertRaises(ValueError):
            catalog.overlay(self.model["id"], [self.model])

    def test_missing_price_or_required_tool_support_blocks_route(self):
        self.model["pricing"].pop("completion")
        with self.assertRaises(ValueError):
            catalog.overlay(self.model["id"], [self.model])
        self.model["pricing"]["completion"] = "0"
        self.model["supported_parameters"] = []
        with self.assertRaises(ValueError):
            catalog.overlay(self.model["id"], [self.model])

    def test_malformed_provider_metadata_cannot_confirm_a_free_route(self):
        for field, value in (
            ("supported_parameters", "tools"),
            ("supported_parameters", {"tools": True}),
            ("supported_parameters", ["tools", {}]),
            ("pricing", []),
            ("pricing", {"prompt": "NaN", "completion": "0"}),
            ("pricing", {"prompt": "0", "completion": "0", "request": None}),
        ):
            model = {**self.model, field: value}
            with self.subTest(field=field, value=value), self.assertRaises(ValueError):
                catalog.overlay(self.model["id"], [None, model])

    def test_discovery_ignores_malformed_rows_and_keeps_confirmed_candidates(self):
        ranked = [None, {"id": self.model["id"], "rank": 1}]
        official = [[], {"id": {}, "pricing": None}, self.model]
        self.assertEqual(catalog.candidates(ranked, official), [self.model["id"]])

    def test_dynamic_router_and_missing_models_are_rejected(self):
        for model in ("openrouter/free", "google/delisted:free"):
            with self.subTest(model=model), self.assertRaises(ValueError):
                catalog.overlay(model, [self.model])

    def test_discovery_only_ranks_models_confirmed_by_official_catalog(self):
        faster = {**self.model, "id": "test/model:free"}
        paid = {**self.model, "id": "test/paid:free", "pricing": {"prompt": "1", "completion": "0"}}
        ranked = [{"id": self.model["id"], "rank": 4}, {"id": paid["id"], "rank": 1},
                  {"id": faster["id"], "rank": 2}, {"id": "test/missing:free", "rank": 3}]
        self.assertEqual(catalog.candidates(ranked, [self.model, paid, faster]),
                         [faster["id"], self.model["id"]])
