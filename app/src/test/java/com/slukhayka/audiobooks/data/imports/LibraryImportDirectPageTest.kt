package com.slukhayka.audiobooks.data.imports

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.data.catalog.SourceCatalog
import com.slukhayka.audiobooks.data.db.SourceEntity
import com.slukhayka.audiobooks.data.db.AudiobookDao
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.db.PersonBookmarkEntity
import com.slukhayka.audiobooks.data.db.PersonRole
import com.slukhayka.audiobooks.data.entries.matchingLibraryQuery
import com.slukhayka.audiobooks.data.personbookmarks.PersonIdentity
import com.slukhayka.audiobooks.data.personbookmarks.PersonNewArrivals
import com.slukhayka.audiobooks.data.source.GlobalSearchResult
import com.slukhayka.audiobooks.data.source.GlobalSearchSource
import com.slukhayka.audiobooks.data.source.SourceAdapter
import com.slukhayka.audiobooks.data.source.SourceBook
import com.slukhayka.audiobooks.data.source.SourceBookDetail
import com.slukhayka.audiobooks.data.source.SourceChapter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #477 — the import layer of the best-effort direct browser-source page door,
 * exercised through a non-scam browser source (sluhay):
 *
 * - a directly fetchable page imports silently (no browser) and a REPEATED
 *   tap — which legitimately fetches the page again — merges into the SAME
 *   Work/Edition/Source rows (the MergeKey contract of #470, never a fork);
 * - a challenged/failed fetch and an empty playlist import nothing — the
 *   honest browser door stays, the library stays untouched;
 * - the scam source (4read) never reaches the door: no fetch, no rows.
 *
 * One fetch per call is pinned too: the door never caches or fabricates a
 * result, the transport discipline stays at the caller (coordinator).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class LibraryImportDirectPageTest {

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

    private class FakeBrowserAdapter(
        override val sourceId: String,
        private val capturedUrl: (String) -> String = { it },
        private val page: () -> SourceBookDetail
    ) : SourceAdapter {
        var fetchCalls = 0
        val capturedUrls = mutableListOf<String>()
        override suspend fun parseCapturedPage(html: String, url: String): SourceBookDetail {
            capturedUrls += url
            return page().copy(url = capturedUrl(url))
        }
        override suspend fun search(query: String): List<SourceBook> = emptyList()
        override suspend fun fetchBookPage(url: String): SourceBookDetail {
            fetchCalls += 1
            return page()
        }
        override suspend fun fetchNew(limit: Int): List<SourceBook> = emptyList()
    }

    private fun detail() = SourceBookDetail(
        title = "Пані Боварі",
        author = "Гюстав Флобер",
        narrator = "Іван Франко",
        url = "https://sluhay.com/bovari",
        chapters = listOf(SourceChapter("Розділ 1", "https://redirectto.cc/bovari/1.mp3"))
    )

    private fun imports(adapter: SourceAdapter) = LibraryImport(dao, context, listOf(adapter))

    @Test
    fun `catalogue unknown voice may resolve to a new edition only through its exact carrier`() = runBlocking {
        val page = detail().copy(language = "uk")
        val importer = imports(FakeBrowserAdapter("sluhay") { page })
        val catalog = SourceCatalog(dao, emptyList(), importer)
        val work = catalog.writeWorkEdition(
            sourceId = "sluhay", title = page.title, author = page.author,
            narrator = "", sourceUrl = page.url, language = "uk"
        ).work
        catalog.writeWorkEdition(
            sourceId = "other", title = page.title, author = page.author,
            narrator = "", sourceUrl = "https://other.example/bovari", language = "uk"
        )
        val selected = requireNotNull(dao.getWorkSourcesForCarrier(work.id, "sluhay", page.url).single().editionId)
        val untouched = dao.getWorkSourcesForCarrier(work.id, "other", "https://other.example/bovari").single()
        val candidate = SourceEntity("selected", work.id, selected, "sluhay", page.url)

        val book = requireNotNull(importer.importBrowserSourceDirectPage("sluhay", page.url))
        val materialized = requireNotNull(dao.getEditionForWork(book.id))

        assertNotEquals(selected, materialized.id)
        assertEquals(page.narrator, materialized.narrator)
        assertEquals("uk", materialized.language)
        assertEquals(materialized.id, dao.getWorkSourcesForCarrier(work.id, "sluhay", page.url).single().editionId)
        assertEquals(untouched, dao.getWorkSourceById(untouched.id))
        assertTrue(catalog.confirmedCatalogImport(work.id, selected, candidate, book.id))
        assertFalse(catalog.confirmedCatalogImport(work.id, selected,
            candidate.copy(url = "https://sluhay.com/another-book"), book.id))
        assertFalse(catalog.confirmedCatalogImport(work.id, selected,
            candidate.copy(type = "other"), book.id))

        val repeated = requireNotNull(importer.importBrowserSourceDirectPage("sluhay", page.url))
        assertEquals(book.id, repeated.id)
        assertEquals(materialized, dao.getEditionForWork(book.id))
        assertTrue(catalog.confirmedCatalogImport(work.id, selected, candidate, repeated.id))

        dao.deleteWorkSourceClaim(dao.getWorkSourcesForCarrier(work.id, "sluhay", page.url).single().id)
        assertFalse(catalog.confirmedCatalogImport(work.id, selected, candidate, book.id))
        assertEquals(untouched, dao.getWorkSourceById(untouched.id))
    }

    @Test
    fun `materialized page cannot confirm a selected catalogue voice or language it contradicts`() = runBlocking {
        for ((suffix, voice, language) in listOf(
            Triple("voice", "Інший голос", "uk"),
            Triple("language", detail().narrator, "en")
        )) {
            val page = detail().copy(url = "https://sluhay.com/bovari-$suffix", language = "uk")
            val importer = imports(FakeBrowserAdapter("sluhay") { page })
            val catalog = SourceCatalog(dao, emptyList(), importer)
            val work = catalog.writeWorkEdition(
                sourceId = "sluhay", title = page.title, author = page.author,
                narrator = voice, sourceUrl = page.url, language = language
            ).work
            val claim = dao.getWorkSourcesForCarrier(work.id, "sluhay", page.url).single()
            val selected = requireNotNull(claim.editionId)
            val candidate = SourceEntity("selected-$suffix", work.id, selected, "sluhay", page.url)

            val book = requireNotNull(importer.importBrowserSourceDirectPage("sluhay", page.url))

            assertNotEquals(selected, dao.getEditionForWork(book.id)?.id)
            assertFalse(suffix, catalog.confirmedCatalogImport(work.id, selected, candidate, book.id))
            val disputed = requireNotNull(dao.getWorkSourceById(claim.id))
            assertNull(disputed.editionId)
            assertTrue(disputed.editionEvidenceConflict)
        }
    }

    @Test
    fun `captured slash and fragment retain the exact selected catalogue carrier`() = runBlocking {
        val page = detail().copy(language = "uk")
        val adapter = FakeBrowserAdapter("sluhay") { page }
        val importer = imports(adapter)
        val catalog = SourceCatalog(dao, emptyList(), importer)
        val work = catalog.writeWorkEdition(
            sourceId = "sluhay", title = page.title, author = page.author,
            narrator = "", sourceUrl = page.url, language = "uk"
        ).work
        val selected = requireNotNull(dao.getWorkSourcesForWorkSync(work.id).single().editionId)
        val candidate = SourceEntity("selected", work.id, selected, "sluhay", page.url)
        val captured = page.url + "/#player"

        val book = requireNotNull(importer.importWebSourcePage(
            "sluhay", captured, "captured", catalogPageUrl = page.url
        ))

        assertEquals(0, adapter.fetchCalls)
        assertEquals(listOf(captured), adapter.capturedUrls)
        val carrier = dao.getWorkSourcesForWorkSync(work.id).single()
        val edition = requireNotNull(dao.getEditionForWork(book.id))
        assertNotEquals(selected, edition.id)
        assertEquals(page.url, carrier.sourceUrl)
        assertEquals(edition.id, carrier.editionId)
        assertEquals(page.url, dao.getSourcesForBookSync(book.id).single().url)
        assertTrue(catalog.confirmedCatalogImport(work.id, selected, candidate, book.id))
    }

    @Test
    fun `captured different query or adapter page cannot write into selected catalogue carrier`() = runBlocking {
        for (differentAdapterPage in listOf(false, true)) {
            val page = detail().copy(
                language = "uk", url = "https://sluhay.com/bovari-" + if (differentAdapterPage) "adapter" else "query"
            )
            val adapter = FakeBrowserAdapter("sluhay", capturedUrl = { received ->
                if (differentAdapterPage) "https://sluhay.com/another-book" else received
            }) { page }
            val importer = imports(adapter)
            val catalog = SourceCatalog(dao, emptyList(), importer)
            val work = catalog.writeWorkEdition(
                sourceId = "sluhay", title = page.title, author = page.author,
                narrator = "", sourceUrl = page.url, language = "uk"
            ).work
            val claims = dao.getWorkSourcesForWorkSync(work.id)
            val editions = dao.observeEditions().first()
            val captured = if (differentAdapterPage) page.url + "/#player" else page.url + "?book=other"

            val result = importer.importWebSourcePage("sluhay", captured, "captured", catalogPageUrl = page.url)

            assertNull(result)
            assertEquals(0, adapter.fetchCalls)
            assertTrue(dao.getAllAudiobooks().first().isEmpty())
            assertEquals(claims, dao.getWorkSourcesForWorkSync(work.id))
            assertEquals(editions, dao.observeEditions().first())
        }
    }

    @Test
    fun `a directly fetchable page imports silently and a repeated tap never forks`() = runBlocking {
        val adapter = FakeBrowserAdapter("sluhay") { detail() }
        val imports = imports(adapter)

        // Tap 1: the direct page resolves and imports without a browser.
        val first = imports.importBrowserSourceDirectPage("sluhay", detail().url)
        assertTrue(first != null)
        assertEquals(1, dao.getAllAudiobooks().first().size)

        // Tap 2 (another day, challenge passed): the page is fetched again —
        // one request, no fabricated cache — and merges into the SAME rows.
        val second = imports.importBrowserSourceDirectPage("sluhay", detail().url)
        assertEquals(2, adapter.fetchCalls)
        assertEquals(first!!.id, second!!.id)
        assertEquals(1, dao.getAllAudiobooks().first().size)

        val bookId = first.id
        val sources = dao.getSourcesForBookSync(bookId).filter { it.type == "sluhay" }
        assertEquals(1, sources.size)
        assertTrue(dao.getEditionForWork(bookId) != null)
    }

    @Test
    fun `imported narrator edition projects through library entry to its Work`() = runBlocking {
        val page = detail()
        imports(FakeBrowserAdapter("sluhay") { page }).importBrowserSourceDirectPage("sluhay", page.url)
        val works = dao.observeWorks().first()
        val editions = dao.observeEditions().first()
        val entries = dao.observeLibraryEntries().first()
        assertTrue(works.single().id != editions.single().workId)
        val person = PersonIdentity.from(PersonRole.NARRATOR, page.narrator)
        val projection = PersonNewArrivals.projectCatalog(
            bookmarks = listOf(PersonBookmarkEntity(
                person.role.storageValue, person.id, person.displayName, person.normalizedName
            )),
            works = works, editions = editions, libraryEntries = entries,
            unifiedCatalog = listOf(GlobalSearchResult(
                title = page.title, author = page.author, narrator = page.narrator,
                mergeKey = works.single().mergeKey,
                sources = listOf(GlobalSearchSource("sluhay", "Sluhay", page.url))
            ))
        )
        assertEquals(1, projection.count)
        assertEquals(setOf(person.id), projection.bookmarkKeys.map { it.id }.toSet())
    }

    @Test
    fun `a challenged page imports nothing - the honest browser door stays`() = runBlocking {
        val adapter = FakeBrowserAdapter("sluhay") { error("403 / Cloudflare challenge") }
        val imports = imports(adapter)

        val result = imports.importBrowserSourceDirectPage("sluhay", "https://sluhay.com/bovari")

        assertNull(result)
        assertEquals(0, dao.getAllAudiobooks().first().size)
    }

    @Test
    fun `an empty playlist imports nothing`() = runBlocking {
        val adapter = FakeBrowserAdapter("sluhay") {
            SourceBookDetail(
                title = "Пані Боварі",
                author = "Гюстав Флобер",
                url = "https://sluhay.com/bovari",
                chapters = emptyList()
            )
        }
        val imports = imports(adapter)

        val result = imports.importBrowserSourceDirectPage("sluhay", "https://sluhay.com/bovari")

        assertNull(result)
        assertEquals(0, dao.getAllAudiobooks().first().size)
    }

    @Test
    fun `the scam source never reaches the direct-page door`() = runBlocking {
        val adapter = FakeBrowserAdapter("4read") { detail() }
        val imports = imports(adapter)

        val result = imports.importBrowserSourceDirectPage("4read", "https://4read.org/bovari")

        assertNull(result)
        assertEquals("no fetch for a scam source", 0, adapter.fetchCalls)
        assertEquals(0, dao.getAllAudiobooks().first().size)
    }

    /**
     * #737 — a live source hit imported through the ordinary door becomes a
     * LOCAL search hit: the same row the library-first section matches
     * offline, so the second search never needs the network again.
     */
    @Test
    fun `an imported source hit is found by the library-first search`() = runBlocking {
        val adapter = FakeBrowserAdapter("sluhay") { detail() }
        val imports = imports(adapter)

        val booksBefore = dao.getAllAudiobooks().first().map { it.toAudiobookEntity() }
        assertTrue(booksBefore.matchingLibraryQuery("Боварі").isEmpty())

        imports.importBrowserSourceDirectPage("sluhay", detail().url)

        val booksAfter = dao.getAllAudiobooks().first().map { it.toAudiobookEntity() }
        assertEquals(1, booksAfter.matchingLibraryQuery("Боварі").size)
        assertEquals(1, booksAfter.matchingLibraryQuery("Флобер").size)
        assertTrue(booksAfter.matchingLibraryQuery("Місто").isEmpty())
    }
}
