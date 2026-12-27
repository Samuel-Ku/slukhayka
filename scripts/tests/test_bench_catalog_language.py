"""Run the catalog SQL from the DAO against the exported Room schema."""
from pathlib import Path
import sqlite3
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import bench_catalog_language as catalog
sys.path.pop(0)


class CatalogLanguageTest(unittest.TestCase):
    def setUp(self):
        self.db = catalog.database()
        self.addCleanup(self.db.close)
        self.db.row_factory = sqlite3.Row
        self.source = catalog.DAO.read_text()

    def rows(self, method, **options):
        sql = catalog.query(self.source, method)
        return self.db.execute(sql, catalog.bindings(sql, **options)).fetchall()

    def test_filter_and_matching_edition(self):
        db = self.db
        for key in "hgfedcba":
            catalog.work(db, key, "A" if key == "c" else "B", 1)
        catalog.entry(db, "copy1", "a")
        catalog.entry(db, "copy2", "a")
        catalog.edition(db, "z", "a", "uk")
        catalog.edition(db, "y", "copy1", "uk")
        catalog.edition(db, "x", "copy2", "uk")
        catalog.edition(db, "direct", "b", "uk")
        catalog.entry(db, "copy3", "c")
        catalog.edition(db, "library", "copy3", "uk")
        catalog.entry(db, "d", "d")  # Same key via both paths.
        catalog.edition(db, "foreign", "d", "en")
        catalog.entry(db, "copy4", "e")
        catalog.edition(db, "empty", "copy4", "")
        catalog.edition(db, "directOnly", "g", "uk")
        catalog.edition(db, "directEmpty", "h", "")
        # f has no editions. Facets win over the lower, unfaceted id on b.
        for key in ("second", "first"):
            catalog.edition(db, key, "b", "uk")
            db.execute("""INSERT INTO edition_facets
                          (editionId,workId,language,durationBucketId,updatedAt)
                          VALUES(?,'b',NULL,'short',7)""", (key,))
        for options, recent, title in [
            ({}, "abcg", "cabg"),
            ({"includeUnknown": 1}, "abcefgh", "cabefgh"),
            ({"durationActive": 1, "durationBucketIds": "short"}, "b", "b"),
            ({"catalogLanguageActive": 0}, "abcdefgh", "cabdefgh"),
        ]:
            params = {"catalogLanguageActive": 1, **options}
            ids = dict(a="x", b="first", c="library", d="foreign", e="empty", f=None,
                       g="directOnly", h="directEmpty")
            self.assertEqual(len(recent), self.rows(catalog.COUNT, **params)[0][0])
            for method, order in zip(catalog.SORTS, (recent, title)):
                with self.subTest(method=method, options=options):
                    rows = self.rows(method, **params)
                    self.assertEqual(list(order), [r["workId"] for r in rows])
                    self.assertEqual([ids[k] if params["catalogLanguageActive"] else None
                                      for k in order], [r["matchingEditionId"] for r in rows])

    def test_ten_times_more_works_stays_below_quadratic_growth(self):
        # Count SQLite VM instructions in batches, independent of host load.
        def batches(method):
            count = 0

            def tick():
                nonlocal count
                count += 1
                return 0

            self.db.set_progress_handler(tick, 100)
            try:
                self.rows(method, catalogLanguageActive=1, includeUnknown=1)
            finally:
                self.db.set_progress_handler(None, 0)
            return count

        previous = 0
        methods = (*catalog.SORTS, catalog.COUNT)
        for size in (50, 500):
            for i in range(previous, size):
                catalog.work(self.db, str(i), "Title", i)
                catalog.entry(self.db, f"entry{i}", str(i))
                catalog.edition(self.db, str(i), f"entry{i}", "uk" if i % 2 else "en")
            measured = {method: batches(method) for method in methods}
            if previous:
                for method in methods:
                    self.assertLess(measured[method], small[method] * 25, method)
            small = measured
            previous = size
