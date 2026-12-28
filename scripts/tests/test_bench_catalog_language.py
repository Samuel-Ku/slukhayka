"""Run the catalog SQL from the DAO against the exported Room schema."""
from contextlib import redirect_stdout
from io import StringIO
from itertools import product
from pathlib import Path
import re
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

    def test_empty_page_still_reports_a_timing(self):
        with redirect_stdout(StringIO()) as output:
            catalog.benchmark(self.db, self.source, 0)
        self.assertIn("1 page empty ", output.getvalue())
        self.assertIn("1 count 0 ", output.getvalue())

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

    def test_playable_language_requires_fresh_matching_edition(self):
        for key in ("fresh", "expired", "missing", "foreign"):
            catalog.work(self.db, key, key, 1)
            catalog.entry(self.db, "copy-" + key, key)
            catalog.edition(self.db, "fallback-" + key, "copy-" + key, "uk")
            if key == "missing":
                continue
            catalog.edition(self.db, key, key, "en" if key == "foreign" else "uk")
            self.db.execute("""INSERT INTO edition_facets
                (editionId,workId,updatedAt,availabilityAvailable,
                 availabilityObservedAtMillis,availabilityTtlSeconds)
                VALUES(?,?,1,1,?,1)""", (key, key, 0 if key == "expired" else 1))
        params = dict(catalogLanguageActive=1, playableNow=1, availabilityNowMillis=1000)
        self.assertEqual(1, self.rows(catalog.COUNT, **params)[0][0])
        for method in catalog.SORTS:
            rows = self.rows(method, **params)
            self.assertEqual([("fresh", "fresh")],
                             [(r["workId"], r["matchingEditionId"]) for r in rows])

    def test_selected_narrator_must_own_the_available_language(self):
        catalog.work(self.db, "w", "Book", 1)
        for voice, language in (("a", "uk"), ("b", "pl")):
            catalog.edition(self.db, voice, "w", language)
            self.db.execute("""INSERT INTO edition_facets
                (editionId,workId,narratorId,updatedAt,availabilityAvailable,
                 availabilityObservedAtMillis,availabilityTtlSeconds)
                VALUES(?,'w',?,1,1,1,60)""", (voice, voice))
        options = dict(catalogLanguageActive=1, playableNow=1, availabilityNowMillis=1000,
                       narratorActive=1, narratorIds="b")
        for language, expected in (("uk", []), ("pl", ["b"])):
            options["catalogLanguages"] = language
            self.assertEqual(len(expected), self.rows(catalog.COUNT, **options)[0][0])
            for method in catalog.SORTS:
                rows = self.rows(method, **options)
                self.assertEqual(expected, [row["matchingEditionId"] for row in rows])

    def legacy_query(self, method):
        # Restore only the ownership predicate from 4a159a40. Keep the rest of
        # the DAO query identical, even in a shallow checkout without Git history.
        sql, replacements = re.subn(
            r"e\.workId\s+IN\s*\(SELECT\s+[^()]+\)",
            "(e.workId=w.id OR EXISTS (SELECT 1 FROM library_entries le "
            "WHERE le.id=e.workId AND le.workId=w.id))",
            catalog.query(self.source, method),
        )
        self.assertEqual(3 if method == catalog.COUNT else 4, replacements)
        return sql

    def test_pages_and_count_match_legacy_ownership(self):
        db = self.db
        db.row_factory = None  # Show actual column values in page diffs.
        # Reverse insertion order, with NOCASE and addedAt ties across pages.
        for i in reversed(range(72)):
            catalog.work(db, f"w{i}", ("A", "a", "B")[i % 3], i % 2)
        # One edition is visible to two works. Another reaches one work twice.
        catalog.entry(db, "w0", "w1")
        catalog.edition(db, "shared", "w0", "uk")
        catalog.entry(db, "w2", "w2")
        catalog.edition(db, "same", "w2", "uk")
        # w3 has no editions. Mix direct, library and facet paths on the rest.
        for i in range(4, 72):
            work = f"w{i}"
            catalog.entry(db, f"copy{i}", work)
            catalog.edition(db, f"plain{i}", work, ("", "en", "uk")[i % 3])
            catalog.edition(db, f"audio{i}", f"copy{i}", ("uk", "", "en")[i % 3])
            if i % 5:
                db.execute("""INSERT INTO edition_facets
                              (editionId,workId,language,durationBucketId,updatedAt)
                              VALUES(?,?,?,?,7)""",
                           (f"audio{i}", work, (None, "", "uk", "en")[i % 4],
                            ("short", "long", None)[i % 3]))

        for language, duration, unknown in product((0, 1), repeat=3):
            params = dict(catalogLanguageActive=language, durationActive=duration,
                          includeUnknown=unknown, durationBucketIds="short")
            old_count = self.legacy_query(catalog.COUNT)
            total = db.execute(old_count, catalog.bindings(old_count, **params)).fetchone()[0]
            self.assertEqual(total, self.rows(catalog.COUNT, **params)[0][0], params)
            for method in catalog.SORTS:
                with self.subTest(method=method, **params):
                    sql = catalog.query(self.source, method)
                    args = catalog.bindings(sql, **params)
                    expected = db.execute(self.legacy_query(method), args).fetchall()
                    self.assertEqual(total, len(expected))
                    self.assertEqual(total, db.execute(f"SELECT COUNT(*) FROM ({sql})",
                                                       args).fetchone()[0])
                    for offset in range(0, total + 7, 7):
                        page = db.execute(sql + " LIMIT 7 OFFSET :offset",
                                          dict(args, offset=offset)).fetchall()
                        self.assertEqual(expected[offset:offset + 7], page, offset)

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
