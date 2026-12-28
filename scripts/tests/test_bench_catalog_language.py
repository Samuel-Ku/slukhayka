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

    def test_selected_site_must_carry_the_matching_rendition(self):
        catalog.work(self.db, "w", "Book", 1)
        catalog.edition(self.db, "uk-ed", "w", "uk")
        catalog.edition(self.db, "pl-ed", "w", "pl")
        self.db.execute("""INSERT INTO edition_facets
            (editionId,workId,narratorId,updatedAt,availabilityAvailable,
             availabilityObservedAtMillis,availabilityTtlSeconds)
            VALUES('uk-ed','w','one',1,1,1000,30),('pl-ed','w','two',1,1,1000,60)""")
        self.db.execute("""INSERT INTO work_sources
            (id,workId,sourceId,sourceUrl,streamOnly,addedAt,editionId)
            VALUES('second','w','other','https://example.org/pl',1,0,'pl-ed')""")
        site = dict(sourceActive=1, sourceIds="s")
        self.assertEqual(1, self.rows(catalog.COUNT, **site)[0][0])
        self.assertEqual(0, self.rows(catalog.COUNT, sourceActive=1, sourceIds="missing")[0][0])
        active = dict(site, playableNow=1, availabilityNowMillis=2000)
        for link, conflict, expected in ((None, 0, []), ("uk-ed", 1, []), ("uk-ed", 0, ["uk-ed"])):
            self.db.execute("UPDATE work_sources SET editionId=?, editionEvidenceConflict=? WHERE id='w'",
                            (link, conflict))
            for method in catalog.SORTS:
                row, = self.rows(method, **site)
                self.assertEqual(link if not conflict else None, row["matchingEditionId"])
            self.assertEqual(len(expected), self.rows(catalog.COUNT, **active)[0][0])
            self.assertEqual([31000] if expected else [], [r[0] for r in self.rows(
                "observeAvailabilityBoundaries", **active)])
            for method in catalog.SORTS:
                self.assertEqual(expected, [r["matchingEditionId"] for r in self.rows(method, **active)])
                self.assertEqual([], self.rows(method, **active, narratorActive=1, narratorIds="two"))
                self.assertEqual([], self.rows(method, **active, catalogLanguageActive=1, catalogLanguages="pl"))
        self.assertEqual(0, self.rows(catalog.COUNT, **dict(active, availabilityNowMillis=31000))[0][0])

    def test_source_cannot_claim_shared_availability_or_another_catalog_language(self):
        catalog.work(self.db, "w", "Book", 1)
        for key, lang in (("ed", "en"), ("uk-ed", "uk")):
            catalog.edition(self.db, key, "w", lang)
            self.db.execute("""INSERT INTO edition_facets
                (editionId,workId,language,updatedAt,availabilityAvailable,
                 availabilityObservedAtMillis,availabilityTtlSeconds)
                VALUES(?,'w',?,1,1,1000,30)""", (key, lang))
        self.db.execute("UPDATE work_sources SET editionId='ed' WHERE id='w'")
        self.db.execute("""INSERT INTO work_sources
            (id,workId,sourceId,sourceUrl,streamOnly,addedAt,editionId)
            VALUES('alt','w','other','https://example.org/uk',1,0,'uk-ed')""")
        site = dict(sourceActive=1, sourceIds="s", availabilityNowMillis=2000)
        for method in (*catalog.SORTS, catalog.COUNT):
            def count(**filters):
                rows = self.rows(method, **site, **filters)
                return rows[0][0] if method == catalog.COUNT else len(rows)
            self.assertEqual(1, count(langActive=1, languages="uk"))
            self.assertEqual(0, count(catalogLanguageActive=1, catalogLanguages="uk"))
            self.assertEqual(1, count(playableNow=1))
        self.db.execute("UPDATE work_sources SET editionId='ed' WHERE id='alt'")
        for source in ("s", "other"):
            site["sourceIds"] = source
            self.assertEqual(1, self.rows(catalog.COUNT, **site)[0][0])
            self.assertEqual(0, self.rows(catalog.COUNT, **site, playableNow=1)[0][0])
            for method in catalog.SORTS:
                self.assertEqual([], self.rows(method, **site, playableNow=1))
            self.assertEqual([], self.rows("observeAvailabilityBoundaries", **site))

        self.db.execute("DELETE FROM work_sources WHERE id='alt'")
        self.db.execute("""INSERT INTO sources (id,bookId,editionId,type,url,streamOnly,addedAt)
                           VALUES('copy','book','ed','local','file:///copy',0,0)""")
        site["sourceIds"] = "s"
        self.assertEqual(0, self.rows(catalog.COUNT, **site, playableNow=1)[0][0])
        for method in catalog.SORTS:
            self.assertEqual([], self.rows(method, **site, playableNow=1))
        self.assertEqual([], self.rows("observeAvailabilityBoundaries", **site))
        self.db.execute("UPDATE sources SET type='s' WHERE id='copy'")
        self.assertEqual(1, self.rows(catalog.COUNT, **site, playableNow=1)[0][0])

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

    def test_full_narration_owns_all_constraints_and_deadlines(self):
        catalog.work(self.db, "w", "Book", 1)
        for key, abridged, language, duration, ttl in (
                ("full", 0, "uk", 3600, 60),
                ("shortened", 1, "pl", 7200, 30),
                ("unknown", None, "uk", 10800, 90)):
            catalog.edition(self.db, key, "w", language)
            self.db.execute("""INSERT INTO edition_facets
                (editionId,workId,narratorId,isAbridged,language,durationSeconds,
                 durationBucketId,updatedAt,availabilityAvailable,
                 availabilityObservedAtMillis,availabilityTtlSeconds)
                VALUES(?,'w',?,?,?,?,'short',1,1,1000,?)""",
                            (key, key, abridged, language, duration, ttl))
        options = dict(unabridgedOnly=1, playableNow=1, availabilityNowMillis=2000)
        for extra, expected in (({}, ["full"]),
                (dict(catalogLanguageActive=1, catalogLanguages="pl"), []),
                (dict(narratorActive=1, narratorIds="shortened"), []),
                (dict(durationActive=1, durationBucketIds="long", includeUnknown=1), []),
                (dict(availabilityNowMillis=61000), [])):
            params = {**options, **extra}
            self.assertEqual(len(expected), self.rows(catalog.COUNT, **params)[0][0])
            for method in catalog.SORTS:
                rows = self.rows(method, **params)
                self.assertEqual(expected, [r["matchingEditionId"] for r in rows])
                if rows:
                    self.assertEqual((3600, 3600), (rows[0]["durationSeconds"], rows[0]["durationMaxSeconds"]))
        self.assertEqual([61000], [r[0] for r in self.rows(
            "observeAvailabilityBoundaries", unabridgedOnly=1, availabilityNowMillis=2000)])
        self.db.execute("UPDATE edition_facets SET isAbridged=NULL WHERE editionId='full'")
        self.assertEqual(0, self.rows(catalog.COUNT, unabridgedOnly=1, includeUnknown=1)[0][0])
        self.assertEqual(1, self.rows(catalog.COUNT)[0][0])

    def test_unplayed_excludes_zero_state_and_completed_pass_through_every_key(self):
        for route in ("direct", "entry", "facet", "book", "work-pass", "entry-pass", "edition-pass"):
            with self.subTest(route=route):
                self.db.execute("DELETE FROM playback_progress")
                self.db.execute("DELETE FROM readthroughs")
                self.db.execute("DELETE FROM edition_facets")
                self.db.execute("DELETE FROM editions")
                self.db.execute("DELETE FROM library_entries")
                self.db.execute("DELETE FROM work_sources")
                self.db.execute("DELETE FROM works")
                catalog.work(self.db, "w", "Book", 1)
                catalog.entry(self.db, "copy", "w")
                catalog.edition(self.db, "e", "copy" if route == "entry" else "w", "uk")
                if route == "facet":
                    self.db.execute("UPDATE editions SET workId='elsewhere'")
                    self.db.execute("INSERT INTO edition_facets(editionId,workId,updatedAt) VALUES('e','w',1)")
                if route.endswith("pass"):
                    self.db.execute("""INSERT INTO readthroughs
                        (id,libraryEntryId,workId,format,state,startedAt,finishedAt,editionId,unit,unitValue,journalJson)
                        VALUES('rt',?,?,'AUDIO','FINISHED',0,1,?,'seconds',0,'[]')""",
                        ("copy" if route == "entry-pass" else "other",
                         "w" if route == "work-pass" else "other",
                         "e" if route == "edition-pass" else None))
                else:
                    self.db.execute("""INSERT INTO playback_progress
                        (editionId,bookId,currentChapterIndex,currentPositionSeconds,lastListenedAt,isCompleted)
                        VALUES(?,?,0,0,0,0)""", ("other" if route == "book" else "e", "copy" if route == "book" else "other"))
                self.assertEqual(0, self.rows(catalog.COUNT, unplayedOnly=1)[0][0])
                for method in catalog.SORTS:
                    self.assertEqual([], self.rows(method, unplayedOnly=1))
                self.assertEqual(1, self.rows(catalog.COUNT)[0][0])
                if not route.endswith("pass"):
                    self.assertEqual(1, self.rows(catalog.COUNT, hideFinished=1)[0][0])

    def test_expanded_filters_execute_under_999_positional_bind_limit(self):
        sizes = dict(genreIds=56, durationBucketIds=24, authorIds=24,
                     languages=24, catalogLanguages=24, narratorIds=24, sourceIds=24)
        self.db.setlimit(sqlite3.SQLITE_LIMIT_VARIABLE_NUMBER, 999)
        for method in (*catalog.SORTS, catalog.COUNT, "observeAvailabilityBoundaries"):
            sql = catalog.query(self.source, method)
            sql = re.sub(r"--[^\n]*", "", sql)
            args = []

            def positional(match):
                size = sizes.get(match[1], 1)
                args.extend([0] * size)
                return ",".join(["?"] * size)

            sql = re.sub(r":(\w+)", positional, sql)
            if method in catalog.SORTS:
                sql += " LIMIT ? OFFSET ?"
                args.extend((25, 0))
            self.assertLessEqual(len(args), 999, method)
            self.db.execute(sql, args).fetchall()

    def test_completed_edition_lookup_materializes_uncorrelated_lists(self):
        for method in (*catalog.SORTS, catalog.COUNT, "observeAvailabilityBoundaries"):
            sql = catalog.query(self.source, method)
            plan = self.db.execute("EXPLAIN QUERY PLAN " + sql,
                                   catalog.bindings(sql, unplayedOnly=1)).fetchall()
            nodes = {row[0]: (row[1], row[3]) for row in plan}
            # Completed passes are scanned once for the global Work exclusion list.
            scans = [row for row in plan if row[3] == "SCAN rt"]
            self.assertEqual(3, len(scans), method)
            for row in scans:
                parent = row[1]
                while parent:
                    parent, detail = nodes[parent]
                    self.assertNotIn("CORRELATED", detail, plan)
                    if detail.startswith("LIST SUBQUERY"):
                        break
                else:
                    self.fail(f"Completed-pass scan has no uncorrelated list: {plan}")

    def test_completed_work_exclusion_keys_are_non_null(self):
        for table in ("works", "editions", "library_entries", "edition_facets"):
            key = "id" if table == "works" else "workId"
            columns = {row[1]: row for row in self.db.execute(f"PRAGMA table_info({table})")}
            self.assertEqual(1, columns[key][3], (table, key))
        catalog.work(self.db, "w", "Book", 1)
        self.db.execute("""INSERT INTO readthroughs
            (id,libraryEntryId,workId,editionId,format,state,startedAt,
             finishedAt,unit,unitValue,journalJson)
            VALUES('other','other','other',NULL,'PAPER','FINISHED',1,2,'pages',1,'[]')""")
        self.assertEqual(1, self.rows(catalog.COUNT, unplayedOnly=1)[0][0])
        for method in catalog.SORTS:
            self.assertEqual(["w"], [row["workId"] for row in self.rows(method, unplayedOnly=1)])

    def legacy_query(self, method):
        # Restore only the ownership predicate from 4a159a40. Keep the rest of
        # the DAO query identical, even in a shallow checkout without Git history.
        sql, replacements = re.subn(
            r"e\.workId\s+IN\s*\(SELECT\s+[^()]+\)",
            "(e.workId=w.id OR EXISTS (SELECT 1 FROM library_entries le "
            "WHERE le.id=e.workId AND le.workId=w.id))",
            catalog.query(self.source, method),
        )
        # One extra ownership lookup belongs to unplayed listening state.
        self.assertEqual(4 if method == catalog.COUNT else 5, replacements)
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

    def test_unplayed_growth_tracks_works_instead_of_works_times_completed_passes(self):
        def measure(method):
            batches = 0

            def tick():
                nonlocal batches
                batches += 1
                return 0

            self.db.set_progress_handler(tick, 100)
            try:
                rows = self.rows(method, unplayedOnly=1)
            finally:
                self.db.set_progress_handler(None, 0)
            self.assertEqual(size * 9 // 10,
                             rows[0][0] if method == catalog.COUNT else len(rows))
            return batches

        previous = 0
        for size in (100, 1000):
            for i in range(previous, size):
                work, edition, entry = f"w{i}", f"e{i}", f"l{i}"
                catalog.work(self.db, work, work, i)
                catalog.entry(self.db, entry, work)
                catalog.edition(self.db, edition, entry, "uk")
                if i % 10 == 0:
                    self.db.execute("""INSERT INTO readthroughs
                        (id,libraryEntryId,workId,editionId,format,state,startedAt,
                         finishedAt,unit,unitValue,journalJson)
                        VALUES(?,?,?,?,'AUDIO','FINISHED',1,2,'seconds',0,'[]')""",
                                    (edition, entry, work, edition))
            measured = {method: measure(method) for method in (*catalog.SORTS, catalog.COUNT)}
            if previous:
                for method, batches in measured.items():
                    self.assertLess(batches, small[method] * 20, method)
            small = measured
            previous = size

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
