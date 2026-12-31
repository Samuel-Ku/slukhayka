package com.slukhayka.audiobooks.data.catalog

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.data.EditionId
import com.slukhayka.audiobooks.data.db.AudiobookDao
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.db.TombstoneEntity
import com.slukhayka.audiobooks.data.facets.GenreFacetAssertion
import com.slukhayka.audiobooks.data.facets.GenreSourceFacetReplacement
import com.slukhayka.audiobooks.data.facets.LocalFacetDelta
import com.slukhayka.audiobooks.data.facets.WorkFacetDelta
import com.slukhayka.audiobooks.data.imports.LibraryImport
import com.slukhayka.audiobooks.data.merge.MergeKey
import com.slukhayka.audiobooks.data.metadata.SearchCoverResolver
import com.slukhayka.audiobooks.data.metadata.SearchDurationResolver
import com.slukhayka.audiobooks.data.metadata.SharedBookMetaStore
import com.slukhayka.audiobooks.data.search.SearchCache
import com.slukhayka.audiobooks.data.search.SearchDocumentId
import com.slukhayka.audiobooks.data.search.SearchResultCodec
import com.slukhayka.audiobooks.data.source.SourceAdapter
import com.slukhayka.audiobooks.data.source.SourceBook
import com.slukhayka.audiobooks.data.source.SourceBookDetail
import com.slukhayka.audiobooks.testing.FakeSharedBookMetaStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * ADR-0040 — search cards carrying a claimed genre land a SEARCH-rank genre
 * document through the one facet door: the Work is anchored through the
 * merge-on-write door, an enumeration document always supersedes the search
 * document (rank, not time), tombstones block the write, and a blank genre
 * writes nothing. Best-effort: a facet failure never breaks search.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class SearchGenreAssertionTest {

    private lateinit var context: Context
    private lateinit var db: AudiobookDatabase
    private lateinit var dao: AudiobookDao

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AudiobookDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.audiobookDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun catalog(adapter: SourceAdapter) = SourceCatalog(
        dao,
        listOf(adapter),
        LibraryImport(dao, context, emptyList())
    )

    private class FakeSearchAdapter(
        private val results: List<SourceBook>,
        override val sourceId: String = "sluhay",
        override val contentLanguage: String = "uk"
    ) : SourceAdapter {
        override suspend fun search(query: String): List<SourceBook> = results
        override suspend fun fetchBookPage(url: String): SourceBookDetail =
            SourceBookDetail(title = "", author = "", url = url, chapters = emptyList())
        override suspend fun fetchNew(limit: Int): List<SourceBook> = emptyList()
    }

    private class FakeSearchCache : SearchCache {
        val documents = mutableMapOf<String, Map<String, Any>>()

        override suspend fun readDocument(documentId: String): Map<String, Any>? = documents[documentId]

        override suspend fun writeDocument(documentId: String, document: Map<String, Any>) {
            documents[documentId] = document
        }
    }

    private fun kobzarBook(genre: String, url: String = "https://sluhay.com/kobzar") = SourceBook(
        title = "Кобзар",
        author = "Тарас Шевченко",
        url = url,
        genre = genre,
        sourceId = "sluhay"
    )

    @Test
    fun `duration resolution uses the Editions left by the language filter`() = runBlocking {
        val uk = kobzarBook("", "https://sound-books.net/kobzar.html")
            .copy(sourceId = "sound-books", narrator = "Читець", language = "uk")
        val en = uk.copy(sourceId = "librivox", url = "https://librivox.org/kobzar/", language = "en")
        val workKey = MergeKey.keyFor(uk.title, uk.author)
        val ukId = EditionId.forBook(workKey, uk.url, "Читець", "uk")
        val enId = EditionId.forBook(workKey, en.url, "Читець", "en")
        val shared = FakeSharedBookMetaStore(durationHits = mapOf(ukId to 3_600L, enId to 7_200L))
        val catalog = SourceCatalog(
            dao,
            listOf(
                FakeSearchAdapter(listOf(uk), uk.sourceId, "uk"),
                FakeSearchAdapter(listOf(en), en.sourceId, "en")
            ),
            LibraryImport(dao, context, emptyList()),
            contentLanguageSelection = MutableStateFlow(setOf("uk")),
            durationResolver = SearchDurationResolver(dao, shared)
        )

        val card = catalog.searchAllSources("кобзар").single()

        assertEquals(listOf(uk.url), card.sources.map { it.url })
        assertEquals(3_600L, card.durationSeconds)
        assertEquals(listOf(listOf(ukId)), shared.durationBatches)
    }

    @Test
    fun `an unambiguous edition resolves duration before cover and before the cache write`() = runBlocking {
        val url = "https://sound-books.net/kobzar.html"
        val uk = kobzarBook("", url).copy(sourceId = "sound-books", narrator = "Читець", language = "uk")
        val workKey = MergeKey.keyFor(uk.title, uk.author)
        val editionId = EditionId.forBook(workKey, url, "Читець", "uk")
        val canonicalCover = "https://covers.example/kobzar.jpg"
        var coverReads = 0
        val durationStore = FakeSharedBookMetaStore(durationHits = mapOf(editionId to 3_600L))
        val shared = object : SharedBookMetaStore by durationStore {
            override suspend fun getCovers(mergeKeys: List<String>): Map<String, String> {
                assertEquals(listOf(listOf(editionId)), durationStore.durationBatches)
                coverReads++
                return if (workKey in mergeKeys) mapOf(workKey to canonicalCover) else emptyMap()
            }
        }
        val cache = FakeSearchCache()
        val catalog = SourceCatalog(
            dao,
            listOf(FakeSearchAdapter(listOf(uk), uk.sourceId, "uk")),
            LibraryImport(dao, context, emptyList()),
            contentLanguageSelection = MutableStateFlow(setOf("uk")),
            durationResolver = SearchDurationResolver(dao, shared),
            coverResolver = SearchCoverResolver(dao, shared),
            searchCache = cache
        )

        val visible = catalog.searchAllSources("кобзар").single()
        val cached = SearchResultCodec.fromMap(
            cache.documents.getValue(SearchDocumentId.of("кобзар")!!)
        )!!.results.single()

        assertEquals(3_600L, visible.durationSeconds)
        assertEquals(canonicalCover, visible.coverImageUrl)
        assertEquals(3_600L, cached.durationSeconds)
        assertEquals(canonicalCover, cached.coverImageUrl)
        assertEquals(listOf(uk.url), cached.sources.map { it.url })
        assertEquals(listOf(listOf(editionId)), durationStore.durationBatches)
        assertEquals(1, coverReads)
    }

    @Test
    fun `language filter re-resolves only narrowed cards and keeps ambiguous durations out of the cache`() = runBlocking {
        val uk = kobzarBook("", "https://sound-books.net/kobzar.html")
            .copy(sourceId = "sound-books", narrator = "Читець", language = "uk")
        val en = uk.copy(
            sourceId = "librivox",
            url = "https://librivox.org/kobzar/",
            narrator = "Reader",
            language = "en"
        )
        val single = SourceBook(
            title = "Лісова пісня",
            author = "Леся Українка",
            narrator = "Наратор",
            url = "https://sound-books.net/lisova.html",
            sourceId = "sound-books",
            language = "uk"
        )
        val workKey = MergeKey.keyFor(uk.title, uk.author)
        val ukId = EditionId.forBook(workKey, uk.url, uk.narrator, "uk")
        val enId = EditionId.forBook(workKey, en.url, en.narrator, "en")
        val singleKey = MergeKey.keyFor(single.title, single.author)
        val singleId = EditionId.forBook(singleKey, single.url, single.narrator, "uk")
        val shared = FakeSharedBookMetaStore(
            durationHits = mapOf(ukId to 3_600L, enId to 7_200L, singleId to 5_400L)
        )
        val cache = FakeSearchCache()
        val catalog = SourceCatalog(
            dao,
            listOf(
                FakeSearchAdapter(listOf(uk, single), "sound-books", "uk"),
                FakeSearchAdapter(listOf(en), "librivox", "en")
            ),
            LibraryImport(dao, context, emptyList()),
            contentLanguageSelection = MutableStateFlow(setOf("uk")),
            durationResolver = SearchDurationResolver(dao, shared),
            searchCache = cache
        )

        val visible = catalog.searchAllSources("кобзар")
        val visibleMixed = visible.single { it.title == "Кобзар" }
        val visibleSingle = visible.single { it.title == "Лісова пісня" }
        val cached = SearchResultCodec.fromMap(
            cache.documents.getValue(SearchDocumentId.of("кобзар")!!)
        )!!.results
        val cachedMixed = cached.single { it.title == "Кобзар" }
        val cachedSingle = cached.single { it.title == "Лісова пісня" }

        assertEquals(listOf(uk.url), visibleMixed.sources.map { it.url })
        assertEquals(3_600L, visibleMixed.durationSeconds)
        assertEquals(5_400L, visibleSingle.durationSeconds)
        assertEquals(setOf(uk.url, en.url), cachedMixed.sources.map { it.url }.toSet())
        assertNull(cachedMixed.durationSeconds)
        assertEquals(5_400L, cachedSingle.durationSeconds)
        assertEquals(listOf(listOf(singleId), listOf(ukId)), shared.durationBatches)
        assertTrue(shared.durationSingles.isEmpty())
    }

    @Test
    fun `a search hit with a claimed genre materializes the work and lands a search-rank assertion`() = runBlocking {
        val catalog = catalog(FakeSearchAdapter(listOf(kobzarBook("Детектив"))))

        catalog.searchAllSources("кобзар")

        val workId = MergeKey.keyFor("Кобзар", "Тарас Шевченко")
        val work = dao.findWorkByMergeKey(workId)
        assertEquals(workId, work?.id)
        val assertions = dao.genreAssertionsForWork(workId)
        assertEquals(listOf("Детектив"), assertions.map { it.rawText })
        assertTrue(assertions.all { it.sourceId == "sluhay" })
        assertEquals(
            listOf("detective"),
            dao.observeGenreFacetOptions().first().map { it.id }
        )
        // The document's rank is stored with the cursor.
        db.openHelper.writableDatabase.query(
            "SELECT provenance FROM genre_assertion_states WHERE workId=? AND sourceId='sluhay'",
            arrayOf(workId)
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("search", cursor.getString(0))
        }
    }

    @Test
    fun `a search hit never overwrites an existing enumeration genre set`() = runBlocking {
        val catalog = catalog(FakeSearchAdapter(listOf(kobzarBook("Фантастика"))))
        // The enumeration document lands first (catalogue hydration writes
        // the fuller set).
        catalog.writeWorkEdition(
            sourceId = "sluhay",
            title = "Кобзар",
            author = "Тарас Шевченко",
            narrator = "",
            sourceUrl = "https://sluhay.com/kobzar",
            genreTexts = listOf("Фентезі", "Детективи")
        )

        catalog.searchAllSources("кобзар")

        assertEquals(
            setOf("detective", "fantasy"),
            dao.observeGenreFacetOptions().first().map { it.id }.toSet()
        )
    }

    @Test
    fun `an enumeration document landing later supersedes the search assertion`() = runBlocking {
        val catalog = catalog(FakeSearchAdapter(listOf(kobzarBook("Детектив"))))
        catalog.searchAllSources("кобзар")
        assertEquals(
            listOf("detective"),
            dao.observeGenreFacetOptions().first().map { it.id }
        )

        catalog.writeWorkEdition(
            sourceId = "sluhay",
            title = "Кобзар",
            author = "Тарас Шевченко",
            narrator = "",
            sourceUrl = "https://sluhay.com/kobzar",
            genreTexts = listOf("Фентезі")
        )

        assertEquals(
            listOf("fantasy"),
            dao.observeGenreFacetOptions().first().map { it.id }
        )
    }

    @Test
    fun `a tombstoned work is never resurrected by a search hit`() = runBlocking {
        val catalog = catalog(FakeSearchAdapter(emptyList()))
        catalog.writeWorkEdition(
            sourceId = "sluhay",
            title = "Кобзар",
            author = "Тарас Шевченко",
            narrator = "",
            sourceUrl = "https://sluhay.com/kobzar"
        )
        val workId = MergeKey.keyFor("Кобзар", "Тарас Шевченко")
        dao.insertTombstone(TombstoneEntity(bookId = workId))
        val sourcesBefore = dao.getWorkSourcesForWorkSync(workId).size

        // The same Work surfaced by a NEW source search hit: the guard must
        // skip it — no source attachment, no genre assertion.
        val otherSource = FakeSearchAdapter(
            listOf(kobzarBook("Детектив", url = "https://sound-books.net/kobzar").copy(sourceId = "soundbooks"))
        )
        catalog(otherSource).searchAllSources("кобзар")

        assertEquals(sourcesBefore, dao.getWorkSourcesForWorkSync(workId).size)
        assertTrue(dao.genreAssertionsForWork(workId).isEmpty())
    }

    @Test
    fun `a blank genre writes nothing`() = runBlocking {
        val catalog = catalog(FakeSearchAdapter(listOf(kobzarBook("  "))))

        catalog.searchAllSources("кобзар")

        // #824 — the search gap-fill mirrors the hit (the next identical
        // query answers locally, like the genre door already anchored its
        // own hits), but a blank genre still writes no genre rows.
        assertNotNull(dao.findWorkByMergeKey(MergeKey.keyFor("Кобзар", "Тарас Шевченко")))
        assertTrue(dao.observeGenreFacetOptions().first().isEmpty())
    }

    @Test
    fun `the gap-fill mirrors no genre document at any rank`() = runBlocking {
        val catalog = catalog(FakeSearchAdapter(listOf(kobzarBook("  "))))

        catalog.searchAllSources("кобзар")

        // The mirror row exists (gap-fill), but no genre document was
        // started — neither SEARCH (no claim to carry) nor ENUMERATION
        // (search never promotes by persistence, ADR-0040).
        val workId = MergeKey.keyFor("Кобзар", "Тарас Шевченко")
        assertNotNull(dao.findWorkByMergeKey(workId))
        assertNull(dao.genreSourceState(workId, "sluhay"))
    }
}