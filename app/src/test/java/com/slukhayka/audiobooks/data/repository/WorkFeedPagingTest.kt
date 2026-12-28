package com.slukhayka.audiobooks.data.repository

import android.content.Context
import androidx.paging.PagingSource
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.data.catalog.SourceCatalog
import com.slukhayka.audiobooks.data.db.AudiobookDao
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.EditionEntity
import com.slukhayka.audiobooks.data.db.WorkEntity
import com.slukhayka.audiobooks.data.db.WorkFeedRow
import com.slukhayka.audiobooks.data.db.WorkSourceEntity
import com.slukhayka.audiobooks.data.imports.LibraryImport
import com.slukhayka.audiobooks.data.facets.GenreFacetAssertion
import com.slukhayka.audiobooks.data.facets.CanonicalGenreFacetAssertion
import com.slukhayka.audiobooks.data.facets.GenreSourceFacetReplacement
import com.slukhayka.audiobooks.data.facets.EditionFacetDelta
import com.slukhayka.audiobooks.data.facets.LocalFacetDelta
import com.slukhayka.audiobooks.data.facets.WorkFacetDelta
import com.slukhayka.audiobooks.data.facets.WorkFacetFilter
import com.slukhayka.audiobooks.data.metadata.FacetDurationBucket
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import com.slukhayka.audiobooks.data.facets.GenreIdentity
import org.robolectric.annotation.Config

/**
 * Repository seam (spec-23 T4): the endless merged feed pages through a
 * large synthetic catalogue without gaps or duplicates, and the local facet
 * sets / sort state compose with paging. Pages are pulled directly from
 * the PagingSource (deterministic — no flow-collection timing), which is
 * what Pager does over these sources: an initial Refresh followed by
 * Append loads using each page's nextKey until exhaustion.
 * Dedup is inherited from merge-on-write — the feed never
 * re-implements it at read time.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WorkFeedPagingTest {

    private lateinit var context: Context
    private lateinit var db: AudiobookDatabase
    private lateinit var dao: AudiobookDao
    private val feedBindCounts = CopyOnWriteArrayList<Int>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AudiobookDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryCallback({ sql, args ->
                if (sql.contains("matchingEditionId")) feedBindCounts += args.size
            }, Executor { it.run() })
            .build()
        dao = db.audiobookDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    // ADR-0002 (#140): the catalog tests construct the Source Catalog module
    // directly — no god module.
    private fun catalog() = SourceCatalog(dao, emptyList(), LibraryImport(dao, context, emptyList()))

    /** Pulls every page of [source] with an initial Refresh followed by Appends. */
    private suspend fun collectAll(source: PagingSource<Int, WorkFeedRow>): List<WorkFeedRow> {
        val rows = mutableListOf<WorkFeedRow>()
        var key: Int? = null
        do {
            val result = source.load(
                if (key == null) {
                    PagingSource.LoadParams.Refresh(key = null, loadSize = 25, placeholdersEnabled = false)
                } else {
                    PagingSource.LoadParams.Append(key = key, loadSize = 25, placeholdersEnabled = false)
                }
            )
            assertTrue("expected a page, got $result", result is PagingSource.LoadResult.Page)
            val page = result as PagingSource.LoadResult.Page
            rows += page.data
            key = page.nextKey
        } while (key != null)
        return rows
    }

    /** Applies an Edition language facet to one seeded Work. */
    private suspend fun languageOf(
        catalog: SourceCatalog,
        workId: String,
        editionId: String,
        language: String?
    ) {
        catalog.facetWriter.apply(
            listOf(
                LocalFacetDelta(
                    work = WorkFacetDelta(workId),
                    editions = listOf(
                        EditionFacetDelta(
                            editionId = editionId,
                            workId = workId,
                            language = language,
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                )
            )
        )
    }

    @Test
    fun `full narration and unplayed filters agree in Room and fake`() = runBlocking {
        for (storage in listOf(dao, com.slukhayka.audiobooks.testing.FakeAudiobookDao())) {
            var now = 10_000L
            val catalog = SourceCatalog(storage, emptyList(), LibraryImport(storage, context, emptyList()),
                feedNowMillis = { now })
            val work = catalog.writeWorkEdition("sluhayua", "Full narration", "Автор", "",
                "https://sluhay.com.ua/full-narration").work
            catalog.facetWriter.apply(listOf(LocalFacetDelta(work = WorkFacetDelta(work.id), editions = listOf(
                EditionFacetDelta("full", work.id, narratorId = "a", language = "uk", isAbridged = false,
                    durationSeconds = 3_600L, availabilityAvailable = true,
                    availabilityObservedAtMillis = 9_000L, availabilityTtlSeconds = 60L, updatedAt = 1L),
                EditionFacetDelta("abridged", work.id, narratorId = "b", language = "pl", isAbridged = true,
                    durationSeconds = 36_000L, availabilityAvailable = true,
                    availabilityObservedAtMillis = 9_000L, availabilityTtlSeconds = 30L, updatedAt = 2L),
                EditionFacetDelta("unknown", work.id, language = "uk", durationSeconds = 7_200L,
                    availabilityAvailable = true, availabilityObservedAtMillis = 9_000L,
                    availabilityTtlSeconds = 90L, updatedAt = 3L)
            ))))
            val full = WorkFacetFilter(unabridgedOnly = true, unplayedOnly = true, playableNow = true)
            suspend fun expect(filter: WorkFacetFilter, size: Int) {
                assertEquals(size, catalog.filteredWorkCount(filter).first())
                for (source in listOf(catalog.pagedWorkFeedRecent(filter), catalog.pagedWorkFeedByTitle(filter))) {
                    val rows = collectAll(source)
                    assertEquals(size, rows.size)
                    if (size > 0 && filter.unabridgedOnly) {
                        assertEquals("full", rows.single().matchingEditionId)
                        assertEquals(3_600L, rows.single().durationSeconds)
                        assertEquals(3_600L, rows.single().durationMaxSeconds)
                    }
                }
            }
            expect(full, 1)
            now = 69_000L
            expect(full, 0)
            now = 10_000L
            expect(full.copy(narratorIds = setOf("b")), 0)
            expect(full.copy(catalogLanguages = setOf("pl")), 0)
            expect(full.copy(languages = setOf("pl")), 0)
            expect(full.copy(durationBucketIds = setOf(FacetDurationBucket.FIVE_TO_TEN_HOURS.wireName)), 0)
            assertEquals(listOf(69_000L), storage.observeAvailabilityBoundaries(
                emptyList(), 0, emptyList(), 0, emptyList(), 0, emptyList(), 0,
                availabilityNowMillis = 10_000L, unabridgedOnly = 1, unplayedOnly = 1).first())
            // State on another rendition excludes the whole Work, even at zero.
            storage.insertEdition(com.slukhayka.audiobooks.data.db.EditionEntity("other", work.id))
            storage.savePlaybackProgress(com.slukhayka.audiobooks.data.db.PlaybackProgressEntity("other", "other-copy"))
            expect(full, 0)
            assertEquals(emptyList<Long>(), storage.observeAvailabilityBoundaries(
                emptyList(), 0, emptyList(), 0, emptyList(), 0, emptyList(), 0,
                availabilityNowMillis = 10_000L, unabridgedOnly = 1, unplayedOnly = 1).first())
            expect(full.copy(unplayedOnly = false, hideFinished = true), 1)
            storage.deletePlaybackProgressForEdition("other")
            expect(full, 1)
            storage.upsertLibraryEntry("copy", work.id, false, 0L, 0f)
            storage.insertEdition(com.slukhayka.audiobooks.data.db.EditionEntity("library-edition", "copy"))
            storage.savePlaybackProgress(com.slukhayka.audiobooks.data.db.PlaybackProgressEntity("library-edition", "unrelated"))
            expect(full, 0)
            storage.deletePlaybackProgressForEdition("library-edition")
            storage.savePlaybackProgress(com.slukhayka.audiobooks.data.db.PlaybackProgressEntity("missing-edition", "copy"))
            expect(full, 0)
            storage.deletePlaybackProgressForEdition("missing-edition")
            expect(full, 1)
            storage.savePlaybackProgress(com.slukhayka.audiobooks.data.db.PlaybackProgressEntity("unknown", "unrelated"))
            expect(full, 0)
            storage.deletePlaybackProgressForEdition("unknown")
            for (pass in listOf(
                com.slukhayka.audiobooks.data.db.ReadthroughEntity(
                    "pass", "unrelated", work.id, "AUDIO", "FINISHED", 0L, 1L, null, "seconds", 0),
                com.slukhayka.audiobooks.data.db.ReadthroughEntity(
                    "pass", "copy", "unrelated", "AUDIO", "FINISHED", 0L, 1L, null, "seconds", 0),
                com.slukhayka.audiobooks.data.db.ReadthroughEntity(
                    "pass", "unrelated", "unrelated", "AUDIO", "FINISHED", 0L, 1L, "library-edition", "seconds", 0),
                com.slukhayka.audiobooks.data.db.ReadthroughEntity(
                    "pass", "unrelated", "unrelated", "AUDIO", "FINISHED", 0L, 1L, "unknown", "seconds", 0)
            )) {
                storage.upsertReadthrough(pass)
                expect(full, 0)
                expect(WorkFacetFilter(), 1)
                storage.deleteReadthrough("pass")
                expect(full, 1)
            }
            // A library entry ID is not a Work ID without a matching entry.
            storage.upsertReadthrough(com.slukhayka.audiobooks.data.db.ReadthroughEntity(
                "orphan", work.id, "unrelated", "AUDIO", "FINISHED", 0L, 1L, null, "seconds", 0))
            expect(full, 1)
            storage.deleteReadthrough("orphan")
            // Null deltas preserve existing completeness; use a separate unknown Work.
            val unknownWork = catalog.writeWorkEdition("sluhayua", "Unknown completeness", "Автор", "",
                "https://sluhay.com.ua/unknown-completeness").work
            catalog.facetWriter.apply(listOf(LocalFacetDelta(work = WorkFacetDelta(unknownWork.id), editions = listOf(
                EditionFacetDelta("fresh-unknown", unknownWork.id, language = "uk", durationSeconds = 3_600L,
                    availabilityAvailable = true, availabilityObservedAtMillis = 9_000L,
                    availabilityTtlSeconds = 60L, updatedAt = 1L)
            ))))
            expect(full.copy(includeUnknown = true), 1)
            assertEquals(listOf(work.id), collectAll(catalog.pagedWorkFeedRecent(full.copy(includeUnknown = true))).map { it.workId })
            expect(full.copy(unabridgedOnly = false), 2)
            expect(WorkFacetFilter(), 2)
        }
    }

    @Test
    fun `language filter keeps selected-language and unknown works and hides the rest`() = runBlocking {
        val catalog = catalog()
        // Same author/title works, distinct by title for readable assertions.
        catalog.writeWorkEdition("4read", "Pride and Prejudice", "Jane Austen", "", "https://4read/a", genreTexts = listOf("Фантастика"))
        catalog.writeWorkEdition("4read", "Emma", "Jane Austen", "", "https://4read/b")
        catalog.writeWorkEdition("soundbooks", "Кобзар", "Шевченко", "", "https://sb/a")
        catalog.writeWorkEdition("soundbooks", "Без мови", "Автор", "", "https://sb/unknown")
        val works = dao.observeWorks().first().associateBy { it.title }
        languageOf(catalog, works.getValue("Pride and Prejudice").id, "en-edition", "en")
        languageOf(catalog, works.getValue("Emma").id, "uk-edition", "uk")
        languageOf(catalog, works.getValue("Кобзар").id, "uk-edition-2", "uk")
        // «Без мови» has an Edition facet with an unknown (blank) language.
        languageOf(catalog, works.getValue("Без мови").id, "blank-edition", "")

        // English selection: the en Work, the blank-language Work and the
        // Works with no language signal at all stay; uk-only Works hide.
        assertEquals(
            setOf("Pride and Prejudice", "Без мови"),
            collectAll(catalog.pagedWorkFeedRecent(WorkFacetFilter(languages = setOf("en")))).map { it.title }.toSet()
        )
        // Empty selection (both content languages on) shows everything.
        assertEquals(4, collectAll(catalog.pagedWorkFeedRecent()).size)
        assertEquals(
            setOf("Pride and Prejudice", "Emma", "Кобзар", "Без мови"),
            collectAll(catalog.pagedWorkFeedRecent(WorkFacetFilter(languages = setOf("en", "uk")))).map { it.title }.toSet()
        )
        // A Work carrying BOTH an en and a uk Edition shows under either
        // selection — Pride was hidden under {uk} before its uk Edition arrived.
        languageOf(catalog, works.getValue("Pride and Prejudice").id, "en-edition-2", "uk")
        assertEquals(
            setOf("Pride and Prejudice", "Emma", "Кобзар", "Без мови"),
            collectAll(catalog.pagedWorkFeedRecent(WorkFacetFilter(languages = setOf("uk")))).map { it.title }.toSet()
        )
        // ... and its en facet is still there: {en} still shows Pride.
        assertEquals(
            setOf("Pride and Prejudice", "Без мови"),
            collectAll(catalog.pagedWorkFeedRecent(WorkFacetFilter(languages = setOf("en")))).map { it.title }.toSet()
        )
    }

    @Test
    fun `a work mixing a known and an unknown edition stays visible under any selection (R4)`() = runBlocking {
        val catalog = catalog()
        catalog.writeWorkEdition("4read", "Mixed Facet", "Автор А", "", "https://4read/mf")
        catalog.writeWorkEdition("4read", "English Only", "Автор Б", "", "https://4read/eo")
        val works = dao.observeWorks().first().associateBy { it.title }
        // FACET-signal mix: an en facet AND a blank facet on the SAME Work.
        languageOf(catalog, works.getValue("Mixed Facet").id, "mf-en", "en")
        languageOf(catalog, works.getValue("Mixed Facet").id, "mf-blank", "")
        languageOf(catalog, works.getValue("English Only").id, "eo-en", "en")

        // R4 (#511): a Work with ANY unknown-language Edition stays visible
        // under a uk-only selection (US17) — the unknown member is neutral,
        // never hidden by a known sibling and never hiding one.
        assertEquals(
            setOf("Mixed Facet"),
            collectAll(catalog.pagedWorkFeedRecent(WorkFacetFilter(languages = setOf("uk")))).map { it.title }.toSet()
        )
        // The same rule on the title-sorted feed.
        assertEquals(
            setOf("Mixed Facet"),
            collectAll(catalog.pagedWorkFeedByTitle(WorkFacetFilter(languages = setOf("uk")))).map { it.title }.toSet()
        )
        // Under an en selection BOTH works show: English Only has a known en
        // signal, Mixed Facet has one too (plus its neutral blank member).
        assertEquals(
            setOf("English Only", "Mixed Facet"),
            collectAll(catalog.pagedWorkFeedRecent(WorkFacetFilter(languages = setOf("en")))).map { it.title }.toSet()
        )
        // Empty selection stays inactive — everything returns.
        assertEquals(2, collectAll(catalog.pagedWorkFeedRecent()).size)
    }

    @Test
    fun `a work mixing known and unknown EDITION rows follows the same rule (R4)`() = runBlocking {
        val catalog = catalog()
        catalog.writeWorkEdition("4read", "Mixed Rows", "Автор В", "", "https://4read/mr")
        val workId = dao.observeWorks().first().single { it.title == "Mixed Rows" }.id
        // The import write path anchors editions on the library ENTRY; the
        // feed bridges through library_entries.workId to the Works row.
        dao.upsertLibraryEntry(
            id = workId, workId = workId, isFavorite = false,
            createdAt = System.currentTimeMillis(), downloadProgress = 0f
        )
        dao.insertEdition(
            EditionEntity(
                id = "mr-en", workId = workId, narrator = "Narrator A", language = "en",
                totalChapters = 0, totalDurationSeconds = 0L
            )
        )
        dao.insertEdition(
            EditionEntity(
                id = "mr-unknown", workId = workId, narrator = "Narrator A", language = "",
                totalChapters = 0, totalDurationSeconds = 0L
            )
        )

        // uk selection: the en row is hidden, the unknown row keeps the Work.
        assertEquals(
            listOf("Mixed Rows"),
            collectAll(catalog.pagedWorkFeedRecent(WorkFacetFilter(languages = setOf("uk")))).map { it.title }
        )
        assertEquals(
            listOf("Mixed Rows"),
            collectAll(catalog.pagedWorkFeedByTitle(WorkFacetFilter(languages = setOf("uk")))).map { it.title }
        )
    }

    @Test
    fun `the unknown-stays rule composes AND with a genre dimension (R4)`() = runBlocking {
        val catalog = catalog()
        catalog.writeWorkEdition("4read", "Mixed Fantasy", "Автор А", "", "https://4read/xf", genreTexts = listOf("Фентезі"))
        catalog.writeWorkEdition("4read", "English Fantasy", "Автор Б", "", "https://4read/ef", genreTexts = listOf("Фентезі"))
        val works = dao.observeWorks().first().associateBy { it.title }
        languageOf(catalog, works.getValue("Mixed Fantasy").id, "xf-en", "en")
        languageOf(catalog, works.getValue("Mixed Fantasy").id, "xf-blank", "")
        languageOf(catalog, works.getValue("English Fantasy").id, "ef-en", "en")

        // Genre AND language: the ORs live INSIDE the language dimension and
        // the genre dimension still composes with AND.
        val filter = WorkFacetFilter(genreIds = setOf("fantasy"), languages = setOf("uk"))
        assertEquals(
            listOf("Mixed Fantasy"),
            collectAll(catalog.pagedWorkFeedByTitle(filter)).map { it.title }
        )
        assertEquals(
            listOf("Mixed Fantasy"),
            collectAll(catalog.pagedWorkFeedRecent(filter)).map { it.title }
        )
    }

    @Test
    fun `language filter composes AND with a genre dimension`() = runBlocking {
        val catalog = catalog()
        catalog.writeWorkEdition("4read", "English Fantasy", "Автор А", "", "https://4read/ef", genreTexts = listOf("Фентезі"))
        catalog.writeWorkEdition("4read", "English Detective", "Автор Б", "", "https://4read/ed", genreTexts = listOf("Детектив"))
        val works = dao.observeWorks().first().associateBy { it.title }
        languageOf(catalog, works.getValue("English Fantasy").id, "ef-en", "en")
        languageOf(catalog, works.getValue("English Detective").id, "ed-en", "en")

        val englishFantasy = WorkFacetFilter(genreIds = setOf("fantasy"), languages = setOf("en"))

        assertEquals(
            listOf("English Fantasy"),
            collectAll(catalog.pagedWorkFeedByTitle(englishFantasy)).map { it.title }
        )
        // The genre alone (no language selection) still shows the detective book.
        assertEquals(
            setOf("English Fantasy", "English Detective"),
            collectAll(catalog.pagedWorkFeedByTitle(WorkFacetFilter(genreIds = setOf("fantasy", "detective")))).map { it.title }.toSet()
        )
    }

    @Test
    fun `feed pages through a large synthetic catalogue without gaps or duplicates`() = runBlocking {
        val catalog = catalog()
        val count = 500
        for (i in 0 until count) {
            catalog.writeWorkEdition(
                sourceId = "4read",
                title = "Книга $i",
                author = "Автор ${i % 50}",
                narrator = "",
                sourceUrl = "https://4read.org/book-$i.html"
            )
        }
        assertEquals(count, dao.countWorks())

        val rows = collectAll(catalog.pagedWorkFeedRecent())

        // Every synthetic book present exactly once — no gaps, no duplicates.
        assertEquals(count, rows.size)
        assertEquals(count, rows.map { it.workId }.toSet().size)
        assertEquals(count, rows.map { it.title }.toSet().size)
    }

    @Test
    fun `no facet filter includes Works from every Source`() = runBlocking {
        val catalog = catalog()
        val fourRead = 100
        val sluhay = 100
        for (i in 0 until fourRead) {
            catalog.writeWorkEdition(
                sourceId = "4read",
                title = "4read-книга $i",
                author = "Автор $i",
                narrator = "",
                sourceUrl = "https://4read.org/b$i.html"
            )
        }
        for (i in 0 until sluhay) {
            catalog.writeWorkEdition(
                sourceId = "sluhay",
                title = "Sluhay-книга $i",
                author = "Автор $i",
                narrator = "",
                sourceUrl = "https://sluhay.com/b$i.html"
            )
        }
        assertEquals(fourRead + sluhay, dao.countWorks())

        val rows = collectAll(catalog.pagedWorkFeedRecent())

        assertEquals(fourRead + sluhay, rows.size)
    }

    @Test
    fun `single and multi genre filters use indexed OR and empty selection means all`() = runBlocking {
        val catalog = catalog()
        catalog.writeWorkEdition("4read", "Дюна", "Френк Герберт", "", "https://4read/dune", genreTexts = listOf("Фантастика"))
        catalog.writeWorkEdition("4read", "Відьмак", "Анджей Сапковський", "", "https://4read/witcher", genreTexts = listOf("Фентезі"))
        catalog.writeWorkEdition("sluhay", "Пасажир", "Жан-Крістоф Гранже", "", "https://sluhay/passenger", genreTexts = listOf("Детектив"))
        catalog.writeWorkEdition("sluhay", "Без жанру", "Автор", "", "https://sluhay/unknown")

        assertEquals(listOf("Дюна"), collectAll(catalog.pagedWorkFeedRecent(WorkFacetFilter(setOf("science-fiction")))).map { it.title })
        assertEquals(
            setOf("Дюна", "Відьмак"),
            collectAll(catalog.pagedWorkFeedRecent(WorkFacetFilter(setOf("science-fiction", "fantasy")))).map { it.title }.toSet()
        )
        assertEquals(4, collectAll(catalog.pagedWorkFeedRecent()).size)
        assertTrue(collectAll(catalog.pagedWorkFeedRecent(WorkFacetFilter(setOf("poetry")))).isEmpty())
    }

    @Test
    fun `duration OR composes with genre AND while one Work carries an honest Edition range`() = runBlocking {
        val catalog = catalog()
        catalog.writeWorkEdition("4read", "Коротке фентезі", "Автор А", "", "https://4read/short-fantasy", genreTexts = listOf("Фентезі"))
        catalog.writeWorkEdition("4read", "Середнє фентезі", "Автор Б", "", "https://4read/medium-fantasy", genreTexts = listOf("Фентезі"))
        catalog.writeWorkEdition("4read", "Невідоме фентезі", "Автор В", "", "https://4read/unknown-fantasy", genreTexts = listOf("Фентезі"))
        catalog.writeWorkEdition("4read", "Короткий детектив", "Автор Г", "", "https://4read/short-detective", genreTexts = listOf("Детектив"))
        val works = dao.observeWorks().first().associateBy { it.title }

        suspend fun durations(title: String, vararg values: Pair<String, Long>) {
            val workId = works.getValue(title).id
            catalog.facetWriter.apply(
                listOf(
                    LocalFacetDelta(
                        work = WorkFacetDelta(workId),
                        editions = values.map { (editionId, seconds) ->
                            EditionFacetDelta(
                                editionId = editionId,
                                workId = workId,
                                durationSeconds = seconds,
                                updatedAt = seconds
                            )
                        }
                    )
                )
            )
        }
        durations("Коротке фентезі", "short-edition" to 10_800L, "long-edition" to 43_200L)
        durations("Середнє фентезі", "medium-edition" to 21_600L)
        durations("Короткий детектив", "detective-edition" to 14_399L)

        val durationOr = WorkFacetFilter(
            durationBucketIds = setOf(
                FacetDurationBucket.UNDER_FIVE_HOURS.wireName,
                FacetDurationBucket.FIVE_TO_TEN_HOURS.wireName
            )
        )
        assertEquals(
            setOf("Коротке фентезі", "Середнє фентезі", "Короткий детектив"),
            collectAll(catalog.pagedWorkFeedRecent(durationOr)).map { it.title }.toSet()
        )

        val fantasyAndShort = WorkFacetFilter(
            genreIds = setOf("fantasy"),
            durationBucketIds = setOf(FacetDurationBucket.UNDER_FIVE_HOURS.wireName)
        )
        val rows = collectAll(catalog.pagedWorkFeedRecent(fantasyAndShort))
        assertEquals(1, rows.size)
        assertEquals("Коротке фентезі", rows.single().title)
        assertEquals(10_800L, rows.single().durationSeconds)
        assertEquals(43_200L, rows.single().durationMaxSeconds)
        assertEquals("short-edition", rows.single().matchingEditionId)

        assertTrue(collectAll(catalog.pagedWorkFeedRecent(durationOr)).none { it.title == "Невідоме фентезі" })
        assertTrue(collectAll(catalog.pagedWorkFeedRecent()).any { it.title == "Невідоме фентезі" })
    }

    @Test
    fun `duration-filtered Work resolves an already imported matching Edition first`() = runBlocking {
        val catalog = catalog()
        catalog.writeWorkEdition("4read", "Дві начитки", "Автор", "", "https://4read/two-editions")
        val work = dao.observeWorks().first().single()

        suspend fun insertLibraryEdition(bookId: String, editionId: String, narrator: String, seconds: Long) {
            dao.insertAudiobooks(
                listOf(
                    AudiobookEntity(
                        id = bookId, title = work.title, author = work.author, narrator = narrator,
                        description = "", coverDrawableRes = 0, genre = "", sourceUrl = "https://example/$bookId",
                        totalDurationSeconds = seconds
                    )
                )
            )
            dao.upsertLibraryEntry(bookId, work.id, false, 0L, 0f)
            dao.insertEdition(EditionEntity(editionId, bookId, narrator = narrator, totalDurationSeconds = seconds))
        }
        insertLibraryEdition("book-short", "edition-short", "Коротка начитка", 10_800L)
        insertLibraryEdition("book-long", "edition-long", "Довга начитка", 43_200L)
        catalog.facetWriter.apply(
            listOf(
                LocalFacetDelta(
                    work = WorkFacetDelta(work.id),
                    editions = listOf(
                        EditionFacetDelta("edition-short", work.id, durationSeconds = 10_800L, updatedAt = 1),
                        EditionFacetDelta("edition-long", work.id, durationSeconds = 43_200L, updatedAt = 2)
                    )
                )
            )
        )

        val row = collectAll(
            catalog.pagedWorkFeedRecent(
                WorkFacetFilter(
                    durationBucketIds = setOf(FacetDurationBucket.TEN_TO_TWENTY_HOURS.wireName)
                )
            )
        ).single()

        assertEquals("edition-long", row.matchingEditionId)
        assertEquals("book-long", catalog.libraryBookForEdition(row.matchingEditionId)?.id)
    }

    @Test
    fun `duration filter prioritizes a matching browse Source when no Edition is imported`() = runBlocking {
        val catalog = catalog()
        val short = catalog.writeWorkEdition(
            sourceId = "4read",
            title = "Дюна",
            author = "Френк Герберт",
            narrator = "Коротка начитка",
            sourceUrl = "https://4read/dune-short",
            durationSeconds = 10_800L
        )
        catalog.writeWorkEdition(
            sourceId = "sluhay",
            title = "Дюна",
            author = "Френк Герберт",
            narrator = "Довга начитка",
            sourceUrl = "https://sluhay/dune-long",
            durationSeconds = 43_200L
        )

        val sources = catalog.workSourcesForWork(
            workId = short.work.id,
            preferredDurationBucketIds = setOf(FacetDurationBucket.TEN_TO_TWENTY_HOURS.wireName)
        )

        assertEquals("sluhay", sources.first().sourceId)
    }

    @Test
    fun `playable now and language must match one Edition in both sorts and count`() = runBlocking {
        val now = 10_000L
        val catalog = SourceCatalog(dao, emptyList(), LibraryImport(dao, context, emptyList()),
            feedNowMillis = { now })
        val work = catalog.writeWorkEdition("4read", "Дві мови", "Автор", "", "https://4read/two").work
        suspend fun edition(id: String, language: String, available: Boolean, observedAt: Long) {
            catalog.facetWriter.apply(listOf(LocalFacetDelta(
                work = WorkFacetDelta(work.id),
                editions = listOf(EditionFacetDelta(
                    editionId = id, workId = work.id, language = language,
                    durationSeconds = if (language == "pl") 43_200L else 3_600L,
                    availabilityAvailable = available,
                    availabilityObservedAtMillis = observedAt,
                    availabilityTtlSeconds = 9L,
                    updatedAt = observedAt
                ))
            )))
        }
        edition("uk", "uk", false, 999L)
        edition("pl", "pl", true, 9_000L)
        val ukNow = WorkFacetFilter(catalogLanguages = setOf("uk"), playableNow = true)
        val legacyUkNow = WorkFacetFilter(languages = setOf("uk"), playableNow = true)
        for (filter in listOf(ukNow, legacyUkNow)) {
            assertTrue(collectAll(catalog.pagedWorkFeedRecent(filter)).isEmpty())
            assertTrue(collectAll(catalog.pagedWorkFeedByTitle(filter)).isEmpty())
            assertEquals(0, catalog.filteredWorkCount(filter).first())
        }
        val plNow = ukNow.copy(catalogLanguages = setOf("pl"))
        assertEquals("pl", collectAll(catalog.pagedWorkFeedRecent(plNow)).single().matchingEditionId)
        assertEquals(1, catalog.filteredWorkCount(plNow).first())

        // The TTL edge is exclusive. Unknown inclusion never turns stale or
        // negative availability into proof that the Edition plays now.
        edition("uk", "uk", true, 1_000L)
        assertTrue(collectAll(catalog.pagedWorkFeedRecent(ukNow.copy(includeUnknown = true))).isEmpty())
        edition("uk", "uk", true, 9_001L)
        assertEquals("uk", collectAll(catalog.pagedWorkFeedByTitle(ukNow)).single().matchingEditionId)
        assertEquals(1, catalog.filteredWorkCount(ukNow).first())
        val longUkNow = ukNow.copy(durationBucketIds = setOf(FacetDurationBucket.TEN_TO_TWENTY_HOURS.wireName))
        assertTrue(collectAll(catalog.pagedWorkFeedRecent(longUkNow)).isEmpty())
        assertEquals(0, catalog.filteredWorkCount(longUkNow).first())
        assertEquals(1, collectAll(catalog.pagedWorkFeedRecent(WorkFacetFilter())).size)
    }

    @Test
    fun `playable unknown language obeys explicit filter and implicit preference contracts`() = runBlocking {
        val catalog = SourceCatalog(dao, emptyList(), LibraryImport(dao, context, emptyList()),
            feedNowMillis = { 10_000L })
        val work = catalog.writeWorkEdition("4read", "Мова невідома", "Автор", "", "https://4read/unknown-language").work
        catalog.facetWriter.apply(listOf(LocalFacetDelta(
            work = WorkFacetDelta(work.id),
            editions = listOf(EditionFacetDelta(
                editionId = "unknown-language", workId = work.id, language = "",
                availabilityAvailable = true, availabilityObservedAtMillis = 9_000L,
                availabilityTtlSeconds = 9L, updatedAt = 9_000L
            ))
        )))
        val explicit = WorkFacetFilter(catalogLanguages = setOf("uk"), playableNow = true)
        assertTrue(collectAll(catalog.pagedWorkFeedRecent(explicit)).isEmpty())
        assertEquals(0, catalog.filteredWorkCount(explicit).first())
        assertEquals(1, collectAll(catalog.pagedWorkFeedRecent(explicit.copy(includeUnknown = true))).size)
        assertEquals(1, collectAll(catalog.pagedWorkFeedRecent(
            WorkFacetFilter(languages = setOf("uk"), playableNow = true)
        )).size)
    }

    @Test
    fun `Room page bounds and matching editions agree with the catalog language count`() = runBlocking {
        val catalog = SourceCatalog(dao, emptyList(), LibraryImport(dao, context, emptyList()),
            feedNowMillis = { 10_000L })
        // All dates tie. The title tie for c/e crosses the playable page boundary.
        for ((id, title) in listOf("f" to "D", "e" to "C", "d" to "B", "c" to "C", "b" to "A", "a" to "Z")) {
            dao.upsertWorkWithSource(
                WorkEntity(id, id, title, "Автор", addedAt = 1L),
                WorkSourceEntity(id, id, "4read", "https://4read/$id")
            )
        }
        dao.upsertLibraryEntry(id = "copy", workId = "b", isFavorite = false,
            createdAt = 1L, downloadProgress = 0f)
        dao.insertEdition(EditionEntity("audio-a", "a", "uk"))
        dao.insertEdition(EditionEntity("audio-b", "copy", "pl"))
        dao.insertEdition(EditionEntity("audio-f", "f", "en"))
        // A fresh English facet cannot make a's unfaceted Ukrainian edition playable.
        for (id in listOf("a", "c", "d", "e")) {
            val edition = if (id == "a") "english" else "audio-$id"
            dao.insertEdition(EditionEntity(edition, id, if (id == "a") "en" else "uk"))
            catalog.facetWriter.apply(listOf(LocalFacetDelta(
                work = WorkFacetDelta(id),
                editions = listOf(EditionFacetDelta(
                    editionId = edition, workId = id, language = null,
                    availabilityAvailable = true, availabilityObservedAtMillis = 9_000L,
                    availabilityTtlSeconds = 9L, updatedAt = 9_000L
                ))
            )))
        }

        suspend fun checkPages(source: PagingSource<Int, WorkFeedRow>, order: String) {
            var key: Int? = null
            for ((index, ids) in order.chunked(2).withIndex()) {
                val result = source.load(if (index == 0) {
                    PagingSource.LoadParams.Refresh(null, 2, false)
                } else {
                    PagingSource.LoadParams.Append(requireNotNull(key), 2, false)
                })
                assertTrue("expected a page, got $result", result is PagingSource.LoadResult.Page)
                val page = result as PagingSource.LoadResult.Page
                assertEquals(ids.map { it.toString() }, page.data.map { it.workId })
                assertEquals(ids.map { "audio-$it" }, page.data.map { it.matchingEditionId })
                assertEquals(index * 2, page.itemsBefore)
                assertEquals(order.length - index * 2 - ids.length, page.itemsAfter)
                key = page.nextKey
            }
            assertNull(key)
        }

        val filter = WorkFacetFilter(catalogLanguages = setOf("uk", "pl"))
        val playable = filter.copy(playableNow = true)
        assertEquals(5, catalog.filteredWorkCount(filter).first())
        checkPages(catalog.pagedWorkFeedRecent(filter), "abcde")
        checkPages(catalog.pagedWorkFeedByTitle(filter), "bdcea")
        assertEquals(3, catalog.filteredWorkCount(playable).first())
        checkPages(catalog.pagedWorkFeedRecent(playable), "cde")
        checkPages(catalog.pagedWorkFeedByTitle(playable), "dce")
    }

    @Test
    fun `playable now counts Works once across pages and reset restores unavailable Works`() = runBlocking {
        val catalog = SourceCatalog(dao, emptyList(), LibraryImport(dao, context, emptyList()),
            feedNowMillis = { 10_000L })
        repeat(28) { index ->
            val work = catalog.writeWorkEdition("4read", "Твір $index", "Автор", "", "https://4read/page-$index").work
            catalog.facetWriter.apply(listOf(LocalFacetDelta(
                work = WorkFacetDelta(work.id),
                editions = listOf("a", "b").map { suffix -> EditionFacetDelta(
                    editionId = "edition-$index-$suffix", workId = work.id, language = "uk",
                    availabilityAvailable = true, availabilityObservedAtMillis = 9_000L,
                    availabilityTtlSeconds = 9L, updatedAt = 9_000L
                ) }
            )))
        }
        catalog.writeWorkEdition("4read", "Без перевірки", "Автор", "", "https://4read/unknown")
        val filter = WorkFacetFilter(catalogLanguages = setOf("uk"), playableNow = true)
        val recent = collectAll(catalog.pagedWorkFeedRecent(filter))
        val title = collectAll(catalog.pagedWorkFeedByTitle(filter))
        assertEquals(28, recent.size)
        assertEquals(28, recent.map { it.workId }.toSet().size)
        assertEquals(recent.map { it.workId }.toSet(), title.map { it.workId }.toSet())
        assertEquals(28, catalog.filteredWorkCount(filter).first())
        assertEquals(29, collectAll(catalog.pagedWorkFeedRecent(WorkFacetFilter())).size)
        assertEquals(29, catalog.filteredWorkCount(WorkFacetFilter()).first())
    }

    @Test
    fun `narrator language duration and availability match one Edition across pages and reset`() = runBlocking {
        val catalog = SourceCatalog(dao, emptyList(), LibraryImport(dao, context, emptyList()),
            feedNowMillis = { 10_000L })
        val workIds = mutableSetOf<String>()
        repeat(28) { index ->
            val work = catalog.writeWorkEdition("sluhayua", "Narrator $index", "Автор", "", "https://sluhay.com.ua/narrator-$index",
                genreTexts = listOf("Попаданці")).work
            workIds += work.id
            catalog.facetWriter.apply(listOf(LocalFacetDelta(work = WorkFacetDelta(work.id), editions = listOf(
                EditionFacetDelta(editionId = "a-$index", workId = work.id, narratorId = "voice-a", language = "uk",
                    durationSeconds = 36_000L, availabilityAvailable = false,
                    availabilityObservedAtMillis = 9_000L, availabilityTtlSeconds = 60L, updatedAt = 3L),
                EditionFacetDelta(editionId = "b-$index", workId = work.id, narratorId = "voice-b", language = "pl",
                    durationSeconds = 3_600L, availabilityAvailable = true,
                    availabilityObservedAtMillis = 9_000L, availabilityTtlSeconds = 60L, updatedAt = 2L),
                EditionFacetDelta(editionId = "b-copy-$index", workId = work.id, narratorId = "voice-b", language = "pl",
                    durationSeconds = 7_200L, availabilityAvailable = true,
                    availabilityObservedAtMillis = 9_000L, availabilityTtlSeconds = 30L, updatedAt = 1L)
            ))))
        }
        val unknown = catalog.writeWorkEdition("sluhayua", "Unknown voice", "Автор", "", "https://sluhay.com.ua/narrator-unknown").work
        catalog.facetWriter.apply(listOf(LocalFacetDelta(work = WorkFacetDelta(unknown.id), editions = listOf(
            EditionFacetDelta(editionId = "unknown-null", workId = unknown.id, narratorId = null, language = "pl", updatedAt = 1L),
            EditionFacetDelta(editionId = "unknown-blank", workId = unknown.id, narratorId = "", language = "pl", updatedAt = 1L)
        ))))
        val a = WorkFacetFilter(narratorIds = setOf("voice-a"), catalogLanguages = setOf("uk"), playableNow = true)
        val b = a.copy(narratorIds = setOf("voice-b"), catalogLanguages = setOf("pl"))
        suspend fun expect(filter: WorkFacetFilter, expected: Set<String>) {
            for (source in listOf(catalog.pagedWorkFeedRecent(filter), catalog.pagedWorkFeedByTitle(filter))) {
                val rows = collectAll(source)
                assertEquals(expected, rows.map { it.workId }.toSet())
                assertEquals(expected.size, rows.size)
                if (filter.narratorIds == setOf("voice-b") && expected.isNotEmpty()) {
                    assertTrue(rows.all { it.matchingEditionId?.startsWith("b-") == true })
                    assertTrue(rows.all { it.durationSeconds == 3_600L && it.durationMaxSeconds == 7_200L })
                }
            }
            assertEquals(expected.size, catalog.filteredWorkCount(filter).first())
        }
        expect(a, emptySet())
        expect(a.copy(playableNow = false), workIds)
        expect(b, workIds)
        expect(b.copy(genreIds = setOf("science-fiction")), workIds)
        expect(b.copy(genreIds = setOf("portal-fantasy")), workIds)
        expect(b.copy(genreIds = setOf("fantasy")), emptySet())
        expect(b.copy(durationBucketIds = setOf(FacetDurationBucket.UNDER_FIVE_HOURS.wireName)), workIds)
        expect(b.copy(catalogLanguages = setOf("uk")), emptySet())
        expect(b.copy(catalogLanguages = emptySet(), languages = setOf("uk")), emptySet())
        expect(a.copy(playableNow = false, durationBucketIds = setOf(FacetDurationBucket.UNDER_FIVE_HOURS.wireName)), emptySet())
        expect(b.copy(narratorIds = setOf("voice-a", "voice-b")), workIds)
        expect(b.copy(narratorIds = setOf("missing"), includeUnknown = true), emptySet())
        expect(b.copy(narratorIds = setOf(""), includeUnknown = true), emptySet())
        val all = workIds + dao.observeWorks().first().single { it.title == "Unknown voice" }.id
        expect(WorkFacetFilter(), all)
        // A's negative claim changes; B remains a different language and duration.
        db.openHelper.writableDatabase.execSQL("UPDATE edition_facets SET availabilityAvailable=1 WHERE narratorId='voice-a'")
        expect(a, workIds)
        assertEquals(listOf(39_000L, 69_000L), dao.observeAvailabilityBoundaries(
            emptyList(), 0, emptyList(), 0, emptyList(), 0, emptyList(), 0,
            catalogLanguages = listOf("pl"), catalogLanguageActive = 1,
            availabilityNowMillis = 10_000L, narratorIds = listOf("voice-b"), narratorActive = 1).first())
        assertEquals(emptyList<Long>(), dao.observeAvailabilityBoundaries(
            emptyList(), 0, emptyList(), 0, emptyList(), 0, emptyList(), 0,
            catalogLanguages = listOf("uk"), catalogLanguageActive = 1,
            availabilityNowMillis = 10_000L, narratorIds = listOf("voice-b"), narratorActive = 1).first())
    }

    @Test
    fun `maximum narrator and other dimensions fit old SQLite bind limit in both paging orders`() = runBlocking {
        val catalog = SourceCatalog(dao, emptyList(), LibraryImport(dao, context, emptyList()),
            feedNowMillis = { 10_000L })
        val expected = mutableSetOf<String>()
        repeat(28) { index ->
            val work = catalog.writeWorkEdition("sluhayua", "Maximum $index", "Автор", "",
                "https://sluhay.com.ua/maximum-$index", genreTexts = listOf("Попаданці")).work
            expected += work.id
            dao.insertEdition(EditionEntity("maximum-$index", work.id, language = "uk", narrator = "voice-match", addedAt = 1L))
            dao.linkWorkSourceEdition(work.id, "sluhayua", "https://sluhay.com.ua/maximum-$index", "maximum-$index")
            catalog.facetWriter.apply(listOf(LocalFacetDelta(
                work = WorkFacetDelta(work.id, canonicalAuthorId = "author-match", updatedAt = System.currentTimeMillis() + 1),
                editions = listOf(EditionFacetDelta("maximum-$index", work.id, narratorId = "voice-match",
                    language = "uk", isAbridged = false, durationSeconds = 3_600L, availabilityAvailable = true,
                    availabilityObservedAtMillis = 9_000L, availabilityTtlSeconds = 60L, updatedAt = 1L))
            )))
        }
        fun fullSet(value: String) = setOf(value) + (1..23).map { "$value-unused-$it" }
        // Selecting portal-fantasy separately would overlap the parent's expansion.
        // These 13 alias groups plus 11 unknown ids maximize the expanded list.
        val genres = GenreIdentity.canonicalIdentities.keys - "portal-fantasy"
        val filter = WorkFacetFilter(
            genreIds = genres + (1..11).map { "unknown-genre-$it" },
            authorIds = fullSet("author-match"),
            narratorIds = fullSet("voice-match"), sourceIds = fullSet("sluhayua"),
            languages = fullSet("uk"), catalogLanguages = fullSet("uk"),
            durationBucketIds = fullSet(FacetDurationBucket.UNDER_FIVE_HOURS.wireName),
            playableNow = true, unabridgedOnly = true, unplayedOnly = true
        )
        for (values in listOf(filter.genreIds, filter.authorIds, filter.narratorIds, filter.sourceIds,
            filter.languages, filter.catalogLanguages, filter.durationBucketIds)) assertEquals(24, values.size)
        assertEquals(56, GenreIdentity.queryIds(filter.genreIds).size)
        for (source in listOf(catalog.pagedWorkFeedRecent(filter), catalog.pagedWorkFeedByTitle(filter))) {
            feedBindCounts.clear()
            val rows = collectAll(source)
            assertEquals(expected, rows.map { it.workId }.toSet())
            assertEquals(28, rows.size)
            assertTrue("Room must execute the count and paged loads", feedBindCounts.size >= 3)
            assertTrue("SQLite 999-variable limit including paging binds: $feedBindCounts",
                feedBindCounts.all { it <= 999 })
        }
        assertEquals(28, catalog.filteredWorkCount(filter).first())
    }

    @Test
    fun `selected voice keeps its own personal Edition duration when its facet total is unknown`() = runBlocking {
        val catalog = SourceCatalog(dao, emptyList(), LibraryImport(dao, context, emptyList()),
            feedNowMillis = { 10_000L })
        val work = catalog.writeWorkEdition("sluhayua", "Особисті голоси", "Автор", "",
            "https://sluhay.com.ua/personal-voices").work
        suspend fun personalEdition(voice: String, seconds: Long) {
            val bookId = "personal-$voice"
            dao.insertAudiobooks(listOf(AudiobookEntity(
                id = bookId, title = work.title, author = work.author, narrator = voice,
                description = "", coverDrawableRes = 0, genre = "", sourceUrl = "https://example/$bookId"
            )))
            dao.upsertLibraryEntry(bookId, work.id, false, 0L, 0f)
            dao.insertEdition(EditionEntity("edition-$voice", bookId, narrator = voice,
                language = "uk", totalDurationSeconds = seconds))
            catalog.facetWriter.apply(listOf(LocalFacetDelta(work = WorkFacetDelta(work.id), editions = listOf(
                EditionFacetDelta("edition-$voice", work.id, narratorId = voice, durationSeconds = null,
                    availabilityAvailable = true, availabilityObservedAtMillis = 9_000L,
                    availabilityTtlSeconds = 60L, updatedAt = if (voice == "voice-a") 1L else 2L)
            ))))
        }
        personalEdition("voice-a", 3_600L)
        personalEdition("voice-b", 72_000L)
        assertNull(dao.getEditionFacet("edition-voice-a")?.durationSeconds)
        for (playable in listOf(false, true)) {
            val filter = WorkFacetFilter(narratorIds = setOf("voice-a"), catalogLanguages = setOf("uk"),
                languages = setOf("uk"), playableNow = playable)
            for (source in listOf(catalog.pagedWorkFeedRecent(filter), catalog.pagedWorkFeedByTitle(filter))) {
                val row = collectAll(source).single()
                assertEquals("edition-voice-a", row.matchingEditionId)
                assertEquals(3_600L, row.durationSeconds)
                assertEquals(3_600L, row.durationMaxSeconds)
                assertEquals("personal-voice-a", catalog.libraryBookForEdition(row.matchingEditionId)?.id)
            }
            assertEquals(1, catalog.filteredWorkCount(filter).first())
            val other = collectAll(catalog.pagedWorkFeedRecent(filter.copy(narratorIds = setOf("voice-b")))).single()
            assertEquals(72_000L, other.durationSeconds)
            assertEquals(72_000L, other.durationMaxSeconds)
        }
        val selected = requireNotNull(dao.getEditionById("edition-voice-a"))
        dao.insertEdition(selected.copy(totalDurationSeconds = 0L))
        val filter = WorkFacetFilter(narratorIds = setOf("voice-a"))
        for (source in listOf(catalog.pagedWorkFeedRecent(filter), catalog.pagedWorkFeedByTitle(filter))) {
            val row = collectAll(source).single()
            assertNull(row.durationSeconds)
            assertNull(row.durationMaxSeconds)
        }
    }

    @Test
    fun `duration filter keeps Work stable across fresh stale and negative availability`() = runBlocking {
        val catalog = catalog()
        listOf("Свіжа", "Протермінована", "Недоступна", "Без спостереження").forEachIndexed { index, title ->
            catalog.writeWorkEdition("4read", title, "Автор", "", "https://4read/availability-$index")
        }
        val works = dao.observeWorks().first().associateBy { it.title }
        suspend fun facet(title: String, available: Boolean?, observedAt: Long?, ttlSeconds: Long?) {
            val workId = works.getValue(title).id
            catalog.facetWriter.apply(
                listOf(
                    LocalFacetDelta(
                        work = WorkFacetDelta(workId),
                        editions = listOf(
                            EditionFacetDelta(
                                editionId = "edition-$title",
                                workId = workId,
                                durationSeconds = 3_600L,
                                availabilityAvailable = available,
                                availabilityObservedAtMillis = observedAt,
                                availabilityTtlSeconds = ttlSeconds,
                                updatedAt = 1
                            )
                        )
                    )
                )
            )
        }
        facet("Свіжа", available = true, observedAt = 1_001L, ttlSeconds = 9L)
        facet("Протермінована", available = true, observedAt = 1_000L, ttlSeconds = 9L)
        facet("Недоступна", available = false, observedAt = 9_999L, ttlSeconds = 900L)
        facet("Без спостереження", available = null, observedAt = null, ttlSeconds = null)

        val rows = collectAll(
            catalog.pagedWorkFeedRecent(
                filter = WorkFacetFilter(
                    durationBucketIds = setOf(FacetDurationBucket.UNDER_FIVE_HOURS.wireName)
                )
            )
        )

        assertEquals(
            setOf("Свіжа", "Протермінована", "Недоступна", "Без спостереження"),
            rows.map { it.title }.toSet()
        )
    }

    @Test
    fun `facet sync under active filter keeps the filter and one card per Work`() = runBlocking {
        val catalog = catalog()
        catalog.writeWorkEdition("4read", "Дюна", "Френк Герберт", "", "https://4read/dune", genreTexts = listOf("Фантастика"))
        catalog.writeWorkEdition("sluhay", "Дюна", "Френк Герберт", "", "https://sluhay/dune", genreTexts = listOf("Фентезі"))
        val filter = WorkFacetFilter(setOf("science-fiction"))

        assertEquals(listOf("Дюна"), collectAll(catalog.pagedWorkFeedRecent(filter)).map { it.title })
        val work = dao.observeWorks().first().single()
        catalog.facetWriter.apply(
            listOf(LocalFacetDelta(WorkFacetDelta(work.id, listOf(GenreFacetAssertion("Фантастика", "sync", 5)))))
        )

        val afterSync = collectAll(catalog.pagedWorkFeedRecent(filter))
        assertEquals(1, afterSync.size)
        assertEquals(work.id, afterSync.single().workId)
    }

    @Test
    fun `newer Source genre replacement removes only that Source and never duplicates a Work`() = runBlocking {
        val catalog = catalog()
        catalog.writeWorkEdition("4read", "Дюна", "Френк Герберт", "", "https://4read/dune", genreTexts = listOf("Фантастика"))
        catalog.writeWorkEdition("sluhay", "Дюна", "Френк Герберт", "", "https://sluhay/dune", genreTexts = listOf("Фентезі"))
        val work = dao.observeWorks().first().single()

        catalog.facetWriter.apply(
            listOf(
                LocalFacetDelta(
                    WorkFacetDelta(
                        workId = work.id,
                        genreSourceReplacements = listOf(
                            GenreSourceFacetReplacement(
                                sourceId = "4read",
                                documentUpdatedAt = Long.MAX_VALUE,
                                assertions = emptyList()
                            )
                        )
                    )
                )
            )
        )

        assertTrue(collectAll(catalog.pagedWorkFeedRecent(WorkFacetFilter(setOf("science-fiction")))).isEmpty())
        val remaining = collectAll(catalog.pagedWorkFeedRecent(WorkFacetFilter(setOf("fantasy"))))
        assertEquals(1, remaining.size)
        assertEquals(work.id, remaining.single().workId)
    }

    @Test
    fun `catalogue refresh with an explicit empty genre set clears that Source`() = runBlocking {
        val catalog = catalog()
        catalog.writeWorkEdition("4read", "Дюна", "Френк Герберт", "", "https://4read/dune")
        val work = dao.observeWorks().first().single()
        catalog.facetWriter.apply(
            listOf(
                LocalFacetDelta(
                    WorkFacetDelta(
                        workId = work.id,
                        genres = listOf(
                            GenreFacetAssertion(
                                rawText = "Фантастика",
                                sourceId = "4read",
                                observedAt = 1,
                                documentUpdatedAt = 1
                            )
                        )
                    )
                )
            )
        )
        assertEquals(1, collectAll(catalog.pagedWorkFeedRecent(WorkFacetFilter(setOf("science-fiction")))).size)

        catalog.writeWorkEdition(
            "4read", "Дюна", "Френк Герберт", "", "https://4read/dune", genreTexts = emptyList()
        )

        assertTrue(collectAll(catalog.pagedWorkFeedRecent(WorkFacetFilter(setOf("science-fiction")))).isEmpty())
    }

    @Test
    fun `title sort returns Works ordered by title and the module accessor serves the same feed`() = runBlocking {
        val catalog = catalog()
        val titles = listOf("Зебра", "атом", "Яблуко", "Море", "Вітер")
        titles.forEachIndexed { i, title ->
            catalog.writeWorkEdition(
                sourceId = "4read",
                title = title,
                author = "Автор",
                narrator = "",
                sourceUrl = "https://4read.org/sort-$i.html"
            )
        }

        val rows = collectAll(catalog.pagedWorkFeedByTitle())

        assertEquals(titles.size, rows.size)
        // SQLite COLLATE NOCASE is ASCII-only: it does NOT fold Cyrillic
        // case, so uppercase Cyrillic (U+0410–U+042F) sorts before lowercase
        // (U+0430–U+044F). Pin the real ordering contract — that is exactly
        // what the app's title-sorted feed shows.
        assertEquals(
            listOf("Вітер", "Зебра", "Море", "Яблуко", "атом"),
            rows.map { it.title }
        )
        // The recent-first feed also serves the same rows (different order),
        // and the module accessor is the same PagingSource the Pager uses.
        val recent = collectAll(catalog.pagedWorkFeedRecent())
        assertEquals(titles.size, recent.map { it.workId }.toSet().size)
    }

    @Test
    fun `feed row carries its Work's duration from the Edition`() = runBlocking {
        // Spec-24 T1: the feed card shows the full book duration, and the
        // duration is the Edition's listening total (ADR-0010) — joined for
        // Works whose library copy has an Edition; null for browse-only Works.
        val catalog = catalog()
        catalog.writeWorkEdition(
            sourceId = "4read",
            title = "Пасажир",
            author = "Жан-Крістоф Гранже",
            narrator = "",
            sourceUrl = "https://4read.org/pasazhir.html"
        )
        catalog.writeWorkEdition(
            sourceId = "sluhay",
            title = "Інша книга",
            author = "Інший автор",
            narrator = "",
            sourceUrl = "https://sluhay.com/insha.html"
        )

        // Link «Пасажир» into the library and give its Edition a real total
        // — the same shape importBookFromSource produces.
        val work = dao.observeWorks().first().first { it.title == "Пасажир" }
        dao.insertAudiobooks(
            listOf(
                AudiobookEntity(
                    id = "lib-pasazhir",
                    title = work.title,
                    author = work.author,
                    narrator = "",
                    description = "",
                    coverDrawableRes = 0,
                    coverImageUrl = null,
                    genre = "Детектив",
                    sourceUrl = "https://4read.org/pasazhir.html",
                    isDownloaded = false,
                    totalDurationSeconds = 60_061L,
                    totalChapters = 0,
                    rating = 0f
                )
            )
        )
        dao.upsertLibraryEntry(
            id = "lib-pasazhir",
            workId = work.id,
            isFavorite = false,
            createdAt = 0L,
            downloadProgress = 0f
        )
        dao.insertEdition(
            EditionEntity(
                id = "ed-pasazhir",
                workId = "lib-pasazhir",
                narrator = "",
                totalChapters = 0,
                totalDurationSeconds = 60_061L
            )
        )
        // A sibling rendition has its own library/Edition rows but must not
        // multiply the bibliographic Work card.
        dao.insertAudiobooks(
            listOf(
                AudiobookEntity(
                    id = "lib-pasazhir-2", title = work.title, author = work.author,
                    narrator = "Інший диктор", description = "", coverDrawableRes = 0,
                    genre = "Детектив", sourceUrl = "https://sluhay/pasazhir.html"
                )
            )
        )
        dao.upsertLibraryEntry("lib-pasazhir-2", work.id, false, 0L, 0f)
        dao.insertEdition(EditionEntity("ed-pasazhir-2", "lib-pasazhir-2", narrator = "Інший диктор", totalDurationSeconds = 61_000L))

        val rows = collectAll(catalog.pagedWorkFeedRecent())

        val pasazhir = rows.first { it.title == "Пасажир" }
        val insha = rows.first { it.title == "Інша книга" }
        assertEquals(1, rows.count { it.title == "Пасажир" })
        // The linked Work carries its Edition's total; the browse-only Work
        // has no Edition yet — null, never a fabricated duration.
        assertEquals(60_061L, pasazhir.durationSeconds)
        assertNull(insha.durationSeconds)
    }

    @Test
    fun `feed row carries the source count for the sources badge`() = runBlocking {
        val catalog = catalog()
        catalog.writeWorkEdition(
            sourceId = "4read",
            title = "Пасажир",
            author = "Жан-Крістоф Гранже",
            narrator = "",
            sourceUrl = "https://4read.org/pasazhir.html"
        )
        catalog.writeWorkEdition(
            sourceId = "sluhay",
            title = "Пасажир",
            author = "Жан-Крістоф Гранже",
            narrator = "",
            sourceUrl = "https://sluhay.com/pasazhir.html"
        )

        val rows = collectAll(catalog.pagedWorkFeedRecent())

        assertEquals(1, rows.size)
        // Two sources carry one Work — the «2 джерела» badge input
        // (ADR-0007: counted over work_sources).
        assertEquals(2, rows.single().sourceCount)
    }
    @Test
    fun `explicit catalog narrowing counts the same unique works as both paging orders`() = runBlocking {
        val catalog = catalog()
        catalog.writeWorkEdition("4read", "Два жанри", "Автор А", "", "https://4read/multi", genreTexts = listOf("Фентезі", "Детектив"))
        catalog.writeWorkEdition("4read", "Англійська", "Автор Б", "", "https://4read/en", genreTexts = listOf("Детектив"))
        catalog.writeWorkEdition("4read", "Невідомі дані", "Автор В", "", "https://4read/unknown")
        catalog.writeWorkEdition("4read", "Прослухана", "Автор Г", "", "https://4read/finished", genreTexts = listOf("Фентезі"))
        val works = dao.observeWorks().first().associateBy { it.title }
        for ((title, language) in listOf("Два жанри" to "uk", "Англійська" to "en", "Прослухана" to "uk")) {
            val workId = works.getValue(title).id
            catalog.facetWriter.apply(listOf(LocalFacetDelta(work = WorkFacetDelta(workId), editions = listOf(
                EditionFacetDelta(editionId = "facet-$workId", workId = workId, language = language,
                    durationSeconds = 10800L, updatedAt = 100)
            ))))
        }
        val finished = works.getValue("Прослухана").id
        dao.upsertReadthrough(com.slukhayka.audiobooks.data.db.ReadthroughEntity(
            id = "finished-pass", libraryEntryId = "fixture-entry", workId = finished, format = "AUDIO",
            state = "FINISHED", startedAt = 1, finishedAt = 2, editionId = null, unit = "SECONDS", unitValue = 10800
        ))
        val narrowed = WorkFacetFilter(genreIds = setOf("fantasy", "detective"),
            durationBucketIds = setOf(FacetDurationBucket.UNDER_FIVE_HOURS.wireName),
            catalogLanguages = setOf("uk"), hideFinished = true)
        assertEquals(4, catalog.catalogWorkCount.first())
        for (includeUnknown in listOf(false, true)) {
            val filter = narrowed.copy(includeUnknown = includeUnknown)
            val expected = if (includeUnknown) setOf("Два жанри", "Невідомі дані") else setOf("Два жанри")
            val recent = collectAll(catalog.pagedWorkFeedRecent(filter))
            val byTitle = collectAll(catalog.pagedWorkFeedByTitle(filter))
            assertEquals(expected, recent.map { it.title }.toSet())
            assertEquals(expected, byTitle.map { it.title }.toSet())
            assertEquals(expected.size, catalog.filteredWorkCount(filter).first())
            assertEquals(expected.size, recent.size)
        }
        val multi = collectAll(catalog.pagedWorkFeedRecent(narrowed)).single()
        assertTrue(multi.genre.orEmpty().contains("Фентезі"))
        assertTrue(multi.genre.orEmpty().contains("Детектив"))
    }

    @Test
    fun `catalog language and duration must describe the same Edition`() = runBlocking {
        val catalog = catalog()
        catalog.writeWorkEdition("4read", "Дві мови", "Автор", "", "https://4read/two-languages", genreTexts = listOf("Фентезі"))
        val work = dao.observeWorks().first().single()
        catalog.facetWriter.apply(listOf(LocalFacetDelta(work = WorkFacetDelta(work.id), editions = listOf(
            EditionFacetDelta("uk-long", work.id, language = "uk", durationSeconds = 72000, updatedAt = 1),
            EditionFacetDelta("en-short", work.id, language = "en", durationSeconds = 10800, updatedAt = 1)
        ))))
        val filter = WorkFacetFilter(catalogLanguages = setOf("uk"), durationBucketIds = setOf(FacetDurationBucket.UNDER_FIVE_HOURS.wireName))
        assertTrue(collectAll(catalog.pagedWorkFeedRecent(filter)).isEmpty())
        assertEquals(0, catalog.filteredWorkCount(filter).first())
        assertTrue(collectAll(catalog.pagedWorkFeedByTitle(filter)).isEmpty())
        val english = filter.copy(catalogLanguages = setOf("en"))
        val matching = collectAll(catalog.pagedWorkFeedRecent(english)).single()
        assertEquals("en-short", matching.matchingEditionId)
        assertEquals(10800L, matching.durationSeconds)
        assertEquals(10800L, matching.durationMaxSeconds)
        val ukOnly = collectAll(catalog.pagedWorkFeedRecent(WorkFacetFilter(catalogLanguages = setOf("uk")))).single()
        assertEquals(72000L, ukOnly.durationSeconds)
        assertEquals(72000L, ukOnly.durationMaxSeconds)
        val unfiltered = collectAll(catalog.pagedWorkFeedRecent()).single()
        assertEquals(10800L, unfiltered.durationSeconds)
        assertEquals(72000L, unfiltered.durationMaxSeconds)
        assertEquals(1, catalog.filteredWorkCount(english).first())
        catalog.collectionEditionMetadata(listOf(work.id)).filter { it.editionId !in setOf("uk-long", "en-short") }
            .forEach { dao.deleteEditionFacet(it.editionId) }
        catalog.facetWriter.apply(listOf(LocalFacetDelta(work = WorkFacetDelta(work.id), editions = listOf(
            EditionFacetDelta("uk-unknown-duration", work.id, language = "uk", updatedAt = 2)
        ))))
        val optedIn = filter.copy(includeUnknown = true)
        for (page in listOf(collectAll(catalog.pagedWorkFeedRecent(optedIn)), collectAll(catalog.pagedWorkFeedByTitle(optedIn)))) {
            assertEquals("uk-unknown-duration", page.single().matchingEditionId)
        }
        // Old persisted Editions can predate the facet projection. Explicit unknown
        // inclusion must still carry the proven eligible Edition through to opening.
        val facetIds = catalog.collectionEditionMetadata(listOf(work.id)).map { it.editionId }
        facetIds.forEach { dao.deleteEditionFacet(it) }
        dao.upsertLibraryEntry(id = "legacy-uk-entry", workId = work.id, isFavorite = false,
            createdAt = 1, downloadProgress = 0f)
        dao.insertEdition(EditionEntity(id = "legacy-uk-unknown", workId = "legacy-uk-entry",
            narrator = "Український голос", language = "uk", totalChapters = 0, totalDurationSeconds = 0))
        for (page in listOf(collectAll(catalog.pagedWorkFeedRecent(optedIn)), collectAll(catalog.pagedWorkFeedByTitle(optedIn)))) {
            assertEquals("legacy-uk-unknown", page.single().matchingEditionId)
        }
    }

    @Test
    fun `thematic discovery matches mirror works before any personal import`() = runBlocking {
        val catalog = SourceCatalog(dao, emptyList(), LibraryImport(dao, context, emptyList()),
            collectionLists = listOf(com.slukhayka.audiobooks.data.collections.CollectionList(
                "classics", "Класика", entries = listOf(com.slukhayka.audiobooks.data.collections.CollectionEntry("Леся Українка"))
            )))
        catalog.writeWorkEdition("soundbooks", "Лісова пісня", "Леся Українка", "", "https://sound-books.net/lisova")
        val collection = kotlinx.coroutines.withTimeout(5000) { catalog.discoveryCollections.first { it.isNotEmpty() } }.single()
        assertEquals("Класика", collection.name)
        assertEquals(listOf("Лісова пісня"), collection.books.map { it.title })
        assertTrue(dao.getPersonalAudiobooksOnce().isEmpty())
        assertTrue(catalog.smartCollections.value.isEmpty())
    }

    @Test
    fun `collection metadata resolves unique source URLs without guessing ambiguous identities and chunks large sets`() = runBlocking {
        val catalog = catalog()
        val unknownAuthor = catalog.writeWorkEdition("soundbooks", "Без автора", "", "", "https://sound-books.net/unique", genreTexts = listOf("Фентезі"), durationSeconds = 10800, language = "uk")
        val shared = "https://sound-books.net/ambiguous"
        val first = catalog.writeWorkEdition("soundbooks", "Перша", "Автор А", "", shared)
        catalog.writeWorkEdition("soundbooks", "Друга", "Автор Б", "", shared)
        val keys = (1..1100).map { "absent-$it" } + listOf("https://sound-books.net/unique", shared, first.work.id)
        val resolved = catalog.collectionWorkIds(keys)
        assertEquals(unknownAuthor.work.id, resolved["https://sound-books.net/unique"])
        assertEquals(first.work.id, resolved[first.work.id])
        assertTrue(shared !in resolved)
        val metadataKeys = keys + resolved.values
        assertEquals(setOf("Фентезі"), catalog.genresForCollection(metadataKeys)[unknownAuthor.work.id])
        assertTrue(catalog.collectionEditionMetadata(metadataKeys).any { it.workId == unknownAuthor.work.id && it.language == "uk" })
    }

    @Test
    fun `known catalogue Edition duration is filterable on first write and later updates do not erase it`() = runBlocking {
        val catalog = catalog()
        val url = "https://sound-books.net/known-duration"
        val written = catalog.writeWorkEdition("soundbooks", "Відома тривалість", "Автор", "Голос", url,
            durationSeconds = 10800, language = "uk")
        val short = WorkFacetFilter(catalogLanguages = setOf("uk"), durationBucketIds = setOf(FacetDurationBucket.UNDER_FIVE_HOURS.wireName))
        assertEquals(listOf(written.work.id), collectAll(catalog.pagedWorkFeedRecent(short)).map { it.workId })
        assertEquals(1, catalog.filteredWorkCount(short).first())
        catalog.writeWorkEdition("soundbooks", "Відома тривалість", "Автор", "Голос", url, durationSeconds = 21600, language = "uk")
        val medium = short.copy(durationBucketIds = setOf(FacetDurationBucket.FIVE_TO_TEN_HOURS.wireName))
        assertEquals(1, catalog.filteredWorkCount(medium).first())
        catalog.writeWorkEdition("soundbooks", "Відома тривалість", "Автор", "Голос", url, durationSeconds = 0, language = "uk")
        catalog.writeWorkEdition("soundbooks", "Відома тривалість", "Автор", "Голос", url, language = "uk")
        assertEquals(1, catalog.filteredWorkCount(medium).first())
        assertEquals(21600L, catalog.collectionEditionMetadata(listOf(written.work.id)).single().durationSeconds)
    }

    @Test
    fun `catalog browse options and counts drop works without discoverable sources`() = runBlocking {
        val catalog = catalog()
        val written = catalog.writeWorkEdition("soundbooks", "Лише дзеркало", "Автор дзеркала", "Голос",
            "https://sound-books.net/discoverable", genreTexts = listOf("Фентезі"), durationSeconds = 10800, language = "uk")
        assertEquals(1, catalog.catalogWorkCount.first())
        assertEquals(1, catalog.catalogGenreFacetOptions.first().single().workCount)
        assertEquals(1, catalog.catalogLanguages.first().single().workCount)
        val authorId = catalog.catalogAuthors.first().single().also { assertEquals(1, it.workCount) }.id
        assertEquals(listOf(written.work.id), catalog.catalogueAuthorWorks(authorId).map { it.id })
        dao.deleteWorkSourcesForWork(written.work.id)
        assertEquals(0, catalog.catalogWorkCount.first())
        assertTrue(collectAll(catalog.pagedWorkFeedRecent()).isEmpty())
        assertTrue(catalog.catalogGenreFacetOptions.first().isEmpty())
        assertTrue(catalog.catalogLanguages.first().isEmpty())
        assertTrue(catalog.catalogAuthors.first().isEmpty())
        assertTrue(catalog.catalogueAuthorWorks(authorId).isEmpty())
    }

    @Test
    fun `ordinary owned import writes its real Edition duration into catalog filtering`() = runBlocking {
        val importer = LibraryImport(dao, context, emptyList())
        val uri = "file:///owned-facet-duration.wav"
        val ownedId = importer.importBookFromSource("local", com.slukhayka.audiobooks.data.source.SourceBookDetail(
            title = "Власний короткий твір", author = "Автор імпорту", narrator = "Оповідач", url = uri,
            language = "uk", totalDurationSeconds = 10800,
            chapters = listOf(com.slukhayka.audiobooks.data.source.SourceChapter("Розділ", uri, 10800))
        ), writeBackProfile = false, origin = com.slukhayka.audiobooks.data.entries.LibraryEntryOrigin.EXPLICIT_IMPORT).id
        val catalog = catalog()
        assertEquals(10800L, catalog.collectionEditionMetadata(dao.observeWorks().first().map { it.id }).single().durationSeconds)
        assertTrue(collectAll(catalog.pagedWorkFeedRecent()).isEmpty())
        val workId = dao.observeWorks().first().single().id
        assertEquals(mapOf(ownedId to workId, workId to workId), catalog.collectionWorkIds(listOf(ownedId, workId)))
        assertEquals(listOf(ownedId), catalog.narrationsForWorks(listOf(workId))[workId].orEmpty().map { it.id })
        assertTrue(catalog.genresForCollection(listOf(workId))[workId].orEmpty().isEmpty())
        // Discovery needs a real browse claim; this write supplies no Edition metadata.
        catalog.writeWorkEdition("local", "Власний короткий твір", "Автор імпорту", "Оповідач", uri)
        val filter = WorkFacetFilter(catalogLanguages = setOf("uk"), durationBucketIds = setOf(FacetDurationBucket.UNDER_FIVE_HOURS.wireName))
        assertEquals(listOf("Власний короткий твір"), collectAll(catalog.pagedWorkFeedRecent(filter)).map { it.title })
        assertEquals(1, catalog.filteredWorkCount(filter).first())
        assertEquals(mapOf(ownedId to workId, workId to workId), catalog.collectionWorkIds(listOf(ownedId, workId)))
        assertEquals(10800L, catalog.collectionEditionMetadata(dao.observeWorks().first().map { it.id }).single().durationSeconds)
    }

    @Test
    fun `confirmed genre discovery is populated without history and retains every language member`() = runBlocking {
        val catalog = catalog()
        catalog.writeWorkEdition("local", "Фантазія українською", "Автор А", "", "file:///uk.wav", language = "uk", genreTexts = listOf("Фентезі"))
        catalog.writeWorkEdition("local", "Fantasy in English", "Author B", "", "file:///en.wav", language = "en", genreTexts = listOf("Фентезі"))
        val shelf = kotlinx.coroutines.withTimeout(5000) {
            catalog.discoveryCollections.first { rows -> rows.any { it.id.startsWith("genre:") && it.books.size == 2 } }
        }.first { it.id.startsWith("genre:") }
        assertEquals("Фентезі", shelf.name)
        assertEquals(setOf("Фантазія українською", "Fantasy in English"), shelf.books.map { it.title }.toSet())
        assertTrue(dao.getPersonalAudiobooksOnce().isEmpty())
    }

    @Test
    fun `discovery unifies legacy Fantasy labels with current memberships and deduplicates Works`() = runBlocking {
        val catalog = catalog()
        val expected = mutableSetOf<String>()
        for ((index, wording) in listOf("Fantasy", "Фантазія", "Фентезі").withIndex()) {
            val work = catalog.writeWorkEdition("sluhayua", "Legacy shelf $index", "Автор", "",
                "https://sluhayua.example/shelf-$index").work
            expected += work.id
            val normalized = wording.lowercase(java.util.Locale.ROOT)
            val oldId = com.slukhayka.audiobooks.data.facets.FacetIdentity.boundedId("genre", normalized)
            dao.insertGenreFacets(listOf(com.slukhayka.audiobooks.data.db.GenreFacetEntity(oldId, wording, normalized)))
            dao.insertWorkGenres(listOf(com.slukhayka.audiobooks.data.db.WorkGenreEntity(work.id, oldId, "sluhayua")))
            if (index == 0) {
                catalog.writeWorkEdition("soundbooks", work.title, work.author, "",
                    "https://soundbooks.example/shelf-current", genreTexts = listOf("Фентезі"))
            }
        }
        val current = catalog.writeWorkEdition("sluhayua", "Current shelf", "Автор", "",
            "https://sluhayua.example/shelf-current", genreTexts = listOf("Фентезі")).work
        expected += current.id
        val science = catalog.writeWorkEdition("sluhayua", "Science shelf", "Автор", "",
            "https://sluhayua.example/shelf-science", genreTexts = listOf("Наукова фантастика")).work
        val unknown = catalog.writeWorkEdition("sluhayua", "Unknown shelf", "Автор", "",
            "https://sluhayua.example/shelf-unknown").work
        val unknownId = com.slukhayka.audiobooks.data.facets.FacetIdentity.boundedId("genre", "міська проза")
        dao.insertGenreFacets(listOf(com.slukhayka.audiobooks.data.db.GenreFacetEntity(unknownId, "  МІСЬКА   ПРОЗА  ", "міська проза")))
        dao.insertWorkGenres(listOf(com.slukhayka.audiobooks.data.db.WorkGenreEntity(unknown.id, unknownId, "sluhayua")))
        val shelves = kotlinx.coroutines.withTimeout(5000) {
            catalog.discoveryCollections.first { rows -> rows.any { it.name == "Фентезі" && it.books.size == expected.size } }
        }.filter { it.id.startsWith("genre:") }
        assertEquals(3, shelves.size)
        val fantasy = shelves.single { it.name == "Фентезі" }
        assertEquals("genre:Фентезі", fantasy.id)
        assertEquals(expected, fantasy.books.map { it.key }.toSet())
        assertEquals(expected.size, fantasy.books.size)
        assertEquals(listOf(science.id), shelves.single { it.name == "Фантастика" }.books.map { it.key })
        val unknownShelf = shelves.single { it.name == "Міська проза" }
        assertEquals("genre:Міська проза", unknownShelf.id)
        assertEquals(listOf(unknown.id), unknownShelf.books.map { it.key })
        assertTrue(shelves.none { it.name == "Fantasy" || it.name == "Фантазія" })
    }

    @Test
    fun `distinct blank author catalogue Works sharing a URL keep separate collection identities`() = runBlocking {
        val catalog = catalog()
        val url = "https://example.org/ambiguous-audio-page"
        assertTrue("Identity fixture requires admitted providers", listOf("sluhayua", "soundbooks").none {
            com.slukhayka.audiobooks.data.source.SourceRegistry.isScam(it)
        })
        val first = catalog.writeWorkEdition("sluhayua", "Без автора перший", "", "", url, language = "uk", genreTexts = listOf("Фентезі"))
        val second = catalog.writeWorkEdition("soundbooks", "Без автора другий", "", "", url, language = "uk", genreTexts = listOf("Фентезі"))
        assertTrue(first.work.id != second.work.id)
        assertEquals(2, catalog.catalogGenreFacetOptions.first().single().workCount)
        val shelf = kotlinx.coroutines.withTimeout(5000) {
            catalog.discoveryCollections.first { rows -> rows.any { it.id.startsWith("genre:") } }
        }.first { it.id.startsWith("genre:") }
        assertEquals(2, shelf.books.size)
        assertEquals(setOf(first.work.id, second.work.id), shelf.books.map { it.key }.toSet())
        val cards = catalog.collectionCards(listOf(first.work.id, second.work.id))
        assertEquals(setOf(first.work.id, second.work.id), cards.values.map { it.key }.toSet())
        assertTrue(url !in catalog.collectionWorkIds(listOf(url)))
        dao.upsertReadthrough(com.slukhayka.audiobooks.data.db.ReadthroughEntity(
            id = "same-url-finished", libraryEntryId = "fixture-entry", workId = first.work.id,
            format = "AUDIO", state = "FINISHED", startedAt = 1, finishedAt = 2, editionId = null,
            unit = "SECONDS", unitValue = 10800))
        val completed = catalog.finishedCatalogueKeys.first()
        assertTrue(first.work.id in completed)
        assertTrue(second.work.id !in completed)
        assertTrue(url !in completed)

    }

    @Test
    fun `Fantasy aliases across admitted sources page as unique Works and playable now narrows the whole genre`() = runBlocking {
        val catalog = SourceCatalog(dao, emptyList(), LibraryImport(dao, context, emptyList()),
            feedNowMillis = { 10_000L })
        val providers = listOf("sluhayua", "soundbooks")
        assertTrue("Fixture providers must remain admitted", providers.none {
            com.slukhayka.audiobooks.data.source.SourceRegistry.isScam(it)
        })
        val expectedPlayable = (0 until 28).map { "Fantasy %02d".format(it) }
        for ((index, title) in (expectedPlayable + "Fantasy unavailable").withIndex()) {
            val source = providers[index % providers.size]
            val written = catalog.writeWorkEdition(source, title, "Автор фентезі", "Голос",
                "https://$source.example/fantasy-$index", language = "uk",
                genreTexts = listOf(if (index % 2 == 0) "Fantasy" else "Фентезі"))
            val edition = catalog.collectionEditionMetadata(listOf(written.work.id)).single()
            catalog.facetWriter.apply(listOf(LocalFacetDelta(
                work = WorkFacetDelta(written.work.id),
                editions = listOf(EditionFacetDelta(
                    editionId = edition.editionId, workId = written.work.id, language = "uk",
                    availabilityAvailable = index < 28, availabilityObservedAtMillis = 9_000L,
                    availabilityTtlSeconds = 60L, updatedAt = System.currentTimeMillis() + 1
                ))
            )))
        }
        val duplicate = catalog.writeWorkEdition("soundbooks", expectedPlayable.first(), "Автор фентезі", "Голос",
            "https://soundbooks.example/shared-fantasy", language = "uk", genreTexts = listOf("Фентезі"))
        val detective = catalog.writeWorkEdition("sluhayua", "Detective", "Автор детективу", "Голос",
            "https://sluhayua.example/detective", language = "uk", genreTexts = listOf("Детектив"))
        val polish = catalog.writeWorkEdition("soundbooks", "Fantasy unavailable", "Автор фентезі", "Polski głos",
            "https://soundbooks.example/fantasy-polish", language = "pl", genreTexts = listOf("Fantasy"))
        for ((written, language) in listOf(detective to "uk", polish to "pl")) {
            val edition = catalog.collectionEditionMetadata(listOf(written.work.id))
                .single { it.language == language }
            catalog.facetWriter.apply(listOf(LocalFacetDelta(
                work = WorkFacetDelta(written.work.id),
                editions = listOf(EditionFacetDelta(
                    editionId = edition.editionId, workId = written.work.id, language = edition.language,
                    availabilityAvailable = true, availabilityObservedAtMillis = 9_000L,
                    availabilityTtlSeconds = 60L, updatedAt = System.currentTimeMillis() + 1
                ))
            )))
        }

        val wholeGenre = WorkFacetFilter(genreIds = setOf("fantasy"), catalogLanguages = setOf("uk"))
        val playable = wholeGenre.copy(playableNow = true)
        assertEquals(30, catalog.catalogWorkCount.first())
        assertEquals(29, catalog.catalogGenreFacetOptions.first().single { it.id == "fantasy" }.workCount)
        val wholeCatalog = WorkFacetFilter(catalogLanguages = setOf("uk"))
        val allTitles = expectedPlayable + listOf("Fantasy unavailable", "Detective")
        // Clear availability, clear genre, then reapply both. Every step drains
        // the complete feed, including the second page, rather than a viewport.
        val steps = listOf(
            Triple(wholeCatalog, allTitles, 30),
            Triple(wholeGenre, expectedPlayable + "Fantasy unavailable", 29),
            Triple(playable, expectedPlayable, 28),
            Triple(playable.copy(catalogLanguages = setOf("pl")), listOf("Fantasy unavailable"), 1),
            Triple(playable.copy(catalogLanguages = setOf("uk", "pl")), expectedPlayable + "Fantasy unavailable", 29),
            Triple(wholeGenre, expectedPlayable + "Fantasy unavailable", 29),
            Triple(wholeCatalog, allTitles, 30),
            Triple(wholeCatalog.copy(playableNow = true), expectedPlayable + "Detective", 29),
            Triple(playable, expectedPlayable, 28),
            Triple(wholeCatalog, allTitles, 30)
        )
        for ((filter, expected, count) in steps) {
            val recent = collectAll(catalog.pagedWorkFeedRecent(filter))
            val byTitle = collectAll(catalog.pagedWorkFeedByTitle(filter))
            assertEquals(expected.toSet(), recent.map { it.title }.toSet())
            assertEquals(expected.sorted(), byTitle.map { it.title })
            assertEquals(count, recent.size)
            assertEquals(count, byTitle.size)
            assertEquals(count, recent.map { it.workId }.toSet().size)
            assertEquals(count, byTitle.map { it.workId }.toSet().size)
            assertEquals(count, catalog.filteredWorkCount(filter).first())
            if (expectedPlayable.first() in expected) {
                assertEquals(2, recent.single { it.workId == duplicate.work.id }.sourceCount)
            }
        }
        assertTrue(dao.getPersonalAudiobooksOnce().isEmpty())
    }

    @Test
    fun `all Fantasy option counts follow membership overlap while individual facet counts stay unchanged`() = runBlocking {
        val catalog = catalog()
        suspend fun work(slug: String, title: String) = catalog.writeWorkEdition("sluhayua", title, "Автор", "",
            "https://sluhay.com.ua/fantasy-overlap-$slug").work
        val overlap = work("same", "Перша книжка")
        val other = work("new", "Друга книжка")
        val science = catalog.writeWorkEdition("sluhayua", "Фантастика окремо", "Автор", "",
            "https://sluhay.com.ua/fantasy-overlap-science", genreTexts = listOf("Наукова фантастика")).work
        val unknown = work("unknown", "Без жанру")
        val legacy = listOf("Fantasy", "Фентезі", "Фантазія").map { label ->
            val normalized = label.lowercase(java.util.Locale.ROOT)
            com.slukhayka.audiobooks.data.db.GenreFacetEntity(
                com.slukhayka.audiobooks.data.facets.FacetIdentity.boundedId("genre", normalized), label, normalized)
        }
        val facets = legacy + com.slukhayka.audiobooks.data.db.GenreFacetEntity("fantasy", "Фентезі", "фентезі")
        dao.insertGenreFacets(facets)
        dao.insertWorkGenres(facets.map {
            com.slukhayka.audiobooks.data.db.WorkGenreEntity(overlap.id, it.id, it.id)
        })
        val fantasyIds = facets.map { it.id }.toSet()
        val rawBefore = dao.observeCatalogGenreFacetOptions().first()
        val identities = rawBefore.map { it.id to it.label }
        val updates = kotlinx.coroutines.channels.Channel<List<com.slukhayka.audiobooks.data.db.GenreFacetOption>>(
            kotlinx.coroutines.channels.Channel.UNLIMITED)
        val job = launch { catalog.catalogGenreFacetOptions.collect { updates.send(it) } }
        suspend fun awaitCounts(count: Int) = kotlinx.coroutines.withTimeout(5_000) {
            var options = updates.receive()
            while (options.filter { it.id in fantasyIds }.let { matching ->
                matching.size != fantasyIds.size || matching.any { it.workCount != count }
            }) options = updates.receive()
            options
        }
        try {
            val initial = awaitCounts(1)
            assertEquals(identities, initial.map { it.id to it.label })
            assertEquals(1, initial.single { it.id == "science-fiction" }.workCount)
            assertEquals(1, catalog.filteredWorkCount(WorkFacetFilter(setOf("fantasy"))).first())

            val moved = legacy.first().id
            db.withTransaction {
                dao.deleteWorkGenresForSource(overlap.id, moved)
                dao.insertWorkGenres(listOf(com.slukhayka.audiobooks.data.db.WorkGenreEntity(other.id, moved, moved)))
            }
            assertEquals(rawBefore, dao.observeCatalogGenreFacetOptions().first())
            val updated = awaitCounts(2)
            assertEquals(identities, updated.map { it.id to it.label })
            assertEquals(1, updated.single { it.id == "science-fiction" }.workCount)
            for (id in fantasyIds) {
                val filter = WorkFacetFilter(setOf(id))
                assertEquals(2, catalog.filteredWorkCount(filter).first())
                assertEquals(setOf(overlap.id, other.id), collectAll(catalog.pagedWorkFeedRecent(filter)).map { it.workId }.toSet())
                assertEquals(setOf(overlap.id, other.id), collectAll(catalog.pagedWorkFeedByTitle(filter)).map { it.workId }.toSet())
            }
            assertEquals(listOf(science.id), collectAll(catalog.pagedWorkFeedRecent(
                WorkFacetFilter(setOf("science-fiction")))).map { it.workId })
            assertEquals(setOf(overlap.id, other.id, science.id, unknown.id),
                collectAll(catalog.pagedWorkFeedRecent()).map { it.workId }.toSet())
        } finally {
            job.cancelAndJoin()
            updates.close()
        }
    }

    @Test
    fun `legacy Fantasy hashes match every synonym without rebuilding or duplicating Works`() = runBlocking {
        val catalog = catalog()
        val legacyTitles = mutableSetOf<String>()
        for ((index, wording) in listOf("Fantasy", "Фентезі", "Фантазія").withIndex()) {
            val title = "Legacy $wording"
            legacyTitles += title
            val work = catalog.writeWorkEdition("sluhayua", title, "Автор", "",
                "https://sluhayua.example/legacy-$index").work
            val normalized = wording.lowercase(java.util.Locale.ROOT)
            val oldId = com.slukhayka.audiobooks.data.facets.FacetIdentity.boundedId("genre", normalized)
            dao.insertGenreFacets(listOf(com.slukhayka.audiobooks.data.db.GenreFacetEntity(oldId, wording, normalized)))
            dao.insertWorkGenres(listOf(com.slukhayka.audiobooks.data.db.WorkGenreEntity(work.id, oldId, "sluhayua")))
            dao.insertGenreAssertions(listOf(com.slukhayka.audiobooks.data.db.GenreAssertionEntity(
                "legacy-$index", "source-$index", work.id, oldId, wording, "sluhayua", 1L)))
        }
        catalog.writeWorkEdition("sluhayua", "Два жанри", "Автор", "",
            "https://sluhayua.example/multi", genreTexts = listOf("Фентезі", "Детектив"))
        catalog.writeWorkEdition("sluhayua", "Наукова фантастика", "Автор", "",
            "https://sluhayua.example/science", genreTexts = listOf("Наукова фантастика"))
        catalog.writeWorkEdition("sluhayua", "Без жанру", "Автор", "",
            "https://sluhayua.example/unknown")
        val shared = catalog.writeWorkEdition("sluhayua", "Shared detective", "Автор", "",
            "https://sluhayua.example/shared-detective").work
        // Shared ids are opaque. Their spelling is not evidence that the
        // source claimed Fantasy: this legal assertion explicitly says Detective.
        catalog.facetWriter.apply(listOf(LocalFacetDelta(WorkFacetDelta(
            workId = shared.id,
            genreSourceReplacements = listOf(GenreSourceFacetReplacement(
                sourceId = "shared", documentUpdatedAt = 1L,
                assertions = listOf(CanonicalGenreFacetAssertion(
                    genreId = "фантазія", rawText = "Детектив", sourceId = "shared",
                    observedAt = 1L, assertionId = "shared-detective", documentUpdatedAt = 1L
                ))
            ))
        ))))
        val expected = legacyTitles + "Два жанри"
        val rawOptions = dao.observeCatalogGenreFacetOptions().first()
        val options = catalog.catalogGenreFacetOptions.first()
        assertEquals(rawOptions.map { it.id to it.label }, options.map { it.id to it.label })
        val fantasyIds = GenreIdentity.queryIds(listOf("fantasy")).toSet()
        val fantasyOptions = options.filter { it.id in fantasyIds }
        assertEquals(4, fantasyOptions.size)
        fantasyOptions.forEach { assertEquals(it.id, expected.size, it.workCount) }
        assertEquals(1, options.single { it.id == "science-fiction" }.workCount)
        assertEquals(1, options.single { it.id == "фантазія" }.workCount)
        for (wording in listOf("Fantasy", "Фентезі", "Фантазія")) {
            val id = com.slukhayka.audiobooks.data.facets.GenreIdentity.fromSourceText(wording).single().id
            val filter = WorkFacetFilter(genreIds = setOf(id))
            assertEquals(expected, collectAll(catalog.pagedWorkFeedRecent(filter)).map { it.title }.toSet())
            val byTitle = collectAll(catalog.pagedWorkFeedByTitle(filter))
            assertEquals(expected.size, byTitle.size)
            assertEquals(expected, byTitle.map { it.title }.toSet())
            assertEquals(expected.size, catalog.filteredWorkCount(filter).first())
        }
        for (wording in listOf("fantasy", "фентезі", "фантазія")) {
            val legacyId = com.slukhayka.audiobooks.data.facets.FacetIdentity.boundedId("genre", wording)
            val filter = WorkFacetFilter(genreIds = setOf(legacyId))
            assertEquals(expected, collectAll(catalog.pagedWorkFeedRecent(filter)).map { it.title }.toSet())
            assertEquals(expected, collectAll(catalog.pagedWorkFeedByTitle(filter)).map { it.title }.toSet())
            assertEquals(expected.size, catalog.filteredWorkCount(filter).first())
        }
        val both = WorkFacetFilter(genreIds = setOf("fantasy", "detective"))
        assertEquals(expected.size, collectAll(catalog.pagedWorkFeedRecent(both)).size)
        assertEquals(setOf("Наукова фантастика"), collectAll(catalog.pagedWorkFeedRecent(
            WorkFacetFilter(genreIds = setOf("science-fiction")))).map { it.title }.toSet())
        val sharedFilter = WorkFacetFilter(genreIds = setOf("фантазія"))
        assertEquals(listOf("Shared detective"), collectAll(catalog.pagedWorkFeedRecent(sharedFilter)).map { it.title })
        assertEquals(listOf("Shared detective"), collectAll(catalog.pagedWorkFeedByTitle(sharedFilter)).map { it.title })
        assertEquals(1, catalog.filteredWorkCount(sharedFilter).first())
        assertEquals(7, catalog.filteredWorkCount(WorkFacetFilter()).first())
        assertTrue(collectAll(catalog.pagedWorkFeedRecent()).any { it.title == "Без жанру" })
        assertEquals(expected + "Без жанру", collectAll(catalog.pagedWorkFeedRecent(
            WorkFacetFilter(genreIds = setOf("fantasy"), includeUnknown = true))).map { it.title }.toSet())
        db.openHelper.readableDatabase.query("SELECT rawText FROM genre_assertions WHERE id LIKE 'legacy-%' ORDER BY id").use { cursor ->
            val raw = mutableListOf<String>()
            while (cursor.moveToNext()) raw += cursor.getString(0)
            assertEquals(listOf("Fantasy", "Фентезі", "Фантазія"), raw)
        }
    }

    @Test
    fun `availability deadlines omit expired negative and invalid assertions`() = runBlocking {
        val catalog = catalog()
        val work = catalog.writeWorkEdition("sluhayua", "Межі доступності", "Автор", "", "https://sluhay.com.ua/boundaries").work
        val assertions = listOf(
            Triple("expired", 0L, 1L), Triple("future", 5_000L, 1L),
            Triple("current", 1_000L, 10L), Triple("invalid", 3_000L, 1L),
            Triple("negative", 3_000L, 1L),
            Triple("overflow", Long.MAX_VALUE, 1L)
        ).map { (id, observed, ttl) -> EditionFacetDelta(
            editionId = id, workId = work.id, availabilityAvailable = id != "negative",
            availabilityObservedAtMillis = observed, availabilityTtlSeconds = ttl, updatedAt = 1L)
        }
        catalog.facetWriter.apply(listOf(LocalFacetDelta(work = WorkFacetDelta(work.id), editions = assertions)))
        // A legacy/corrupt row can bypass today's writer validation.
        db.openHelper.writableDatabase.execSQL("UPDATE edition_facets SET availabilityTtlSeconds=0 WHERE editionId='invalid'")
        assertEquals(listOf(5_000L, 6_000L, 11_000L), dao.observeAvailabilityBoundaries(
            emptyList(), 0, emptyList(), 0, emptyList(), 0, emptyList(), 0,
            availabilityNowMillis = 2_000L).first())
    }

    @Test
    fun `availability deadlines follow selected genre and Edition language`() = runBlocking {
        val catalog = catalog()
        val fantasy = catalog.writeWorkEdition("sluhayua", "Мовні межі", "Автор", "", "https://sluhay.com.ua/filtered-boundaries",
            genreTexts = listOf("Фентезі")).work
        val detective = catalog.writeWorkEdition("sluhayua", "Інший жанр", "Автор", "", "https://sluhay.com.ua/other-boundaries",
            genreTexts = listOf("Детектив")).work
        for ((id, workId, language) in listOf(Triple("uk", fantasy.id, "uk"), Triple("pl", fantasy.id, "pl"),
            Triple("detective", detective.id, "uk"))) {
            catalog.facetWriter.apply(listOf(LocalFacetDelta(work = WorkFacetDelta(workId), editions = listOf(
                EditionFacetDelta(editionId = id, workId = workId, language = language,
                    availabilityAvailable = true, availabilityObservedAtMillis = 0L,
                    availabilityTtlSeconds = if (id == "uk") 10L else 1L, updatedAt = 1L)
            ))))
        }
        assertEquals(listOf(10_000L), dao.observeAvailabilityBoundaries(
            listOf("fantasy"), 1, emptyList(), 0, emptyList(), 0, emptyList(), 0,
            catalogLanguages = listOf("uk"), catalogLanguageActive = 1, availabilityNowMillis = 0L).first())
    }

    @Test
    fun `captured subgenres join parent paging count and deadlines without changing assertions`() = runBlocking {
        val catalog = catalog()
        val portal = catalog.writeWorkEdition("sluhayua", "Портал", "Автор", "",
            "https://sluhay.com.ua/portal", genreTexts = listOf("Попаданці")).work
        val space = catalog.writeWorkEdition("soundbooks", "Космос", "Автор", "",
            "https://sound-books.net/space", genreTexts = listOf("Космічна фантастика")).work
        catalog.writeWorkEdition("soundbooks", "Магія", "Автор", "",
            "https://sound-books.net/magic", genreTexts = listOf("Фентезі"))
        val parent = WorkFacetFilter(genreIds = setOf("science-fiction"))
        val expected = setOf("Портал", "Космос")
        assertEquals(expected, collectAll(catalog.pagedWorkFeedRecent(parent)).map { it.title }.toSet())
        assertEquals(expected, collectAll(catalog.pagedWorkFeedByTitle(parent)).map { it.title }.toSet())
        assertEquals(2, catalog.filteredWorkCount(parent).first())
        val child = WorkFacetFilter(genreIds = setOf("portal-fantasy"))
        assertEquals(listOf("Портал"), collectAll(catalog.pagedWorkFeedRecent(child)).map { it.title })
        assertEquals(1, catalog.filteredWorkCount(child).first())
        assertEquals(listOf("Магія"), collectAll(catalog.pagedWorkFeedRecent(
            WorkFacetFilter(genreIds = setOf("fantasy")))).map { it.title })
        for (work in listOf(portal, space)) {
            catalog.facetWriter.apply(listOf(LocalFacetDelta(work = WorkFacetDelta(work.id), editions = listOf(
                EditionFacetDelta(editionId = "${work.id}-available", workId = work.id,
                    availabilityAvailable = true, availabilityObservedAtMillis = 0L,
                    availabilityTtlSeconds = if (work.id == portal.id) 10L else 20L, updatedAt = 1L)
            ))))
        }
        assertEquals(listOf(10_000L, 20_000L), dao.observeAvailabilityBoundaries(
            com.slukhayka.audiobooks.data.facets.GenreIdentity.queryIds(parent.genreIds), 1,
            emptyList(), 0, emptyList(), 0, emptyList(), 0, availabilityNowMillis = 0L).first())
        db.openHelper.readableDatabase.query(
            "SELECT rawText FROM genre_assertions WHERE workId='${portal.id}'"
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("Попаданці", cursor.getString(0))
        }
    }

    @Test
    fun `parent option count follows distinct Works when child counts stay unchanged`() = runBlocking {
        val catalog = catalog()
        suspend fun work(title: String) = catalog.writeWorkEdition("sluhayua", title, "Автор", "",
            "https://sluhay.com.ua/parent-count-$title").work
        val parent = work("Батьківський")
        val overlap = work("Два піджанри")
        val other = work("Нове членство")
        work("Невідомий жанр")
        fun genres(workId: String, revision: Long, vararg labels: String) = LocalFacetDelta(WorkFacetDelta(
            workId = workId,
            genreSourceReplacements = listOf(GenreSourceFacetReplacement(
                sourceId = "sluhayua", documentUpdatedAt = revision,
                assertions = labels.map { label -> CanonicalGenreFacetAssertion(
                    genreId = com.slukhayka.audiobooks.data.facets.GenreIdentity.fromSourceText(label).single().id,
                    rawText = label, sourceId = "sluhayua", observedAt = revision,
                    assertionId = "$workId-$label", documentUpdatedAt = revision
                ) }
            ))
        ))
        catalog.facetWriter.apply(listOf(
            genres(parent.id, 1L, "Фантастика"),
            genres(overlap.id, 1L, "Попаданці", "Космічна фантастика", "Фентезі")
        ))
        val directBefore = dao.observeCatalogGenreFacetOptions().first()
        val updates = kotlinx.coroutines.channels.Channel<List<com.slukhayka.audiobooks.data.db.GenreFacetOption>>(
            kotlinx.coroutines.channels.Channel.UNLIMITED)
        val job = launch { catalog.catalogGenreFacetOptions.collect { updates.send(it) } }
        suspend fun awaitParent(count: Int) = kotlinx.coroutines.withTimeout(5_000) {
            var options = updates.receive()
            while (options.single { it.id == "science-fiction" }.workCount != count) options = updates.receive()
            options
        }
        try {
            val initial = awaitParent(2)
            assertEquals(1, initial.single { it.id == "portal-fantasy" }.workCount)
            assertEquals(1, initial.single { it.id == "fantasy" }.workCount)
            assertEquals(2, catalog.filteredWorkCount(WorkFacetFilter(genreIds = setOf("science-fiction"))).first())
            // Same per-genre counts, different overlap: the union grows from two Works to three.
            catalog.facetWriter.apply(listOf(
                genres(overlap.id, 2L, "Попаданці", "Фентезі"),
                genres(other.id, 2L, "Космічна фантастика")
            ))
            assertEquals(directBefore, dao.observeCatalogGenreFacetOptions().first())
            val updated = awaitParent(3)
            assertEquals(1, updated.single { it.id == "portal-fantasy" }.workCount)
            val filter = WorkFacetFilter(genreIds = setOf("science-fiction"))
            assertEquals(3, catalog.filteredWorkCount(filter).first())
            assertEquals(setOf(parent.id, overlap.id, other.id),
                collectAll(catalog.pagedWorkFeedRecent(filter)).map { it.workId }.toSet())
        } finally {
            job.cancelAndJoin()
            updates.close()
        }
    }

    @Test
    fun `selected source owns the same rendition across pages counts and deadlines`() = runBlocking {
        val catalog = SourceCatalog(dao, emptyList(), LibraryImport(dao, context, emptyList()),
            feedNowMillis = { 10_000L })
        val expected = mutableSetOf<String>()
        repeat(28) { index ->
            val id = "source-filter-$index"
            expected += id
            dao.upsertWork(WorkEntity(id, id, "Джерела $index", "Автор"))
            for ((source, language) in listOf("sluhayua" to "uk", "soundbooks" to "pl")) {
                val edition = "$id-$source"
                dao.insertEdition(EditionEntity(edition, id, language = language, narrator = source, addedAt = 1L))
                dao.upsertWorkSource(WorkSourceEntity("$id-claim-$source", id, source,
                    "https://example.test/$edition", editionId = edition))
                catalog.facetWriter.apply(listOf(LocalFacetDelta(work = WorkFacetDelta(id), editions = listOf(
                    EditionFacetDelta(edition, id, narratorId = source, language = language,
                        durationSeconds = if (language == "uk") 72_000L else 3_600L,
                        isAbridged = language != "uk", availabilityAvailable = language != "uk",
                        availabilityObservedAtMillis = 9_000L,
                        availabilityTtlSeconds = if (language == "uk") 30L else 60L, updatedAt = 1L)
                ))))
            }
        }
        suspend fun expect(filter: WorkFacetFilter, wanted: Set<String>) {
            assertEquals(wanted.size, catalog.filteredWorkCount(filter).first())
            for (page in listOf(catalog.pagedWorkFeedRecent(filter), catalog.pagedWorkFeedByTitle(filter))) {
                val rows = collectAll(page)
                assertEquals(wanted, rows.map { it.workId }.toSet())
                assertEquals(wanted.size, rows.size)
                if (filter.playableNow && wanted.isNotEmpty()) {
                    rows.forEach { row ->
                        assertEquals("${row.workId}-soundbooks", row.matchingEditionId)
                        assertEquals(3_600L, row.durationSeconds)
                        assertEquals(3_600L, row.durationMaxSeconds)
                    }
                }
            }
        }
        val first = WorkFacetFilter(sourceIds = setOf("sluhayua"))
        expect(first, expected)
        // Spec-45 language preferences apply to the Work, unlike the catalog filter.
        expect(first.copy(languages = setOf("pl")), expected)
        expect(first.copy(catalogLanguages = setOf("pl")), emptySet())
        expect(first.copy(narratorIds = setOf("soundbooks")), emptySet())
        expect(first.copy(durationBucketIds = setOf(FacetDurationBucket.UNDER_FIVE_HOURS.wireName)), emptySet())
        expect(first.copy(playableNow = true), emptySet())
        expect(first.copy(unabridgedOnly = true), expected)
        val second = WorkFacetFilter(sourceIds = setOf("soundbooks"), catalogLanguages = setOf("pl"),
            narratorIds = setOf("soundbooks"), durationBucketIds = setOf(FacetDurationBucket.UNDER_FIVE_HOURS.wireName),
            playableNow = true)
        expect(second, expected)
        expect(second.copy(unabridgedOnly = true), emptySet())
        expect(second.copy(sourceIds = setOf("missing")), emptySet())
        expect(WorkFacetFilter(), expected)
        assertEquals(listOf(69_000L), dao.observeAvailabilityBoundaries(
            emptyList(), 0, emptyList(), 0, emptyList(), 0, emptyList(), 0,
            availabilityNowMillis = 10_000L, sourceIds = listOf("soundbooks"), sourceActive = 1).first())
        assertEquals(emptyList<Long>(), dao.observeAvailabilityBoundaries(
            emptyList(), 0, emptyList(), 0, emptyList(), 0, emptyList(), 0,
            availabilityNowMillis = 10_000L, sourceIds = listOf("sluhayua"), sourceActive = 1).first())
    }

    @Test
    fun `source alone keeps unknown carriers but strict rendition filters reject absent foreign or conflicting proof`() = runBlocking {
        val catalog = catalog()
        for (id in listOf("unknown", "conflict", "foreign", "owner")) {
            dao.upsertWork(WorkEntity(id, id, id, "Автор"))
            dao.insertEdition(EditionEntity("$id-edition", id, language = "uk", addedAt = 1L))
            catalog.facetWriter.apply(listOf(LocalFacetDelta(work = WorkFacetDelta(id), editions = listOf(
                EditionFacetDelta("$id-edition", id, language = "uk", updatedAt = 1L)
            ))))
            dao.replaceWorkSource(WorkSourceEntity("$id-carrier", id, "sluhayua", "https://example.test/$id",
                editionId = when(id) { "unknown" -> null; "foreign" -> "owner-edition"; else -> "$id-edition" },
                editionEvidenceConflict = id == "conflict"))
        }
        suspend fun ids(filter: WorkFacetFilter): Set<String> {
            val recent = collectAll(catalog.pagedWorkFeedRecent(filter))
            val byTitle = collectAll(catalog.pagedWorkFeedByTitle(filter))
            assertEquals(recent.map { it.workId }.toSet(), byTitle.map { it.workId }.toSet())
            assertEquals(recent.size, catalog.filteredWorkCount(filter).first())
            return recent.map { it.workId }.toSet()
        }
        val source = WorkFacetFilter(sourceIds = setOf("sluhayua"))
        assertEquals(setOf("unknown", "conflict", "foreign", "owner"), ids(source))
        assertEquals(setOf("owner"), ids(source.copy(catalogLanguages = setOf("uk"))))
        assertEquals(setOf("owner"), ids(source.copy(catalogLanguages = setOf("uk"), includeUnknown = true)))
    }

}
