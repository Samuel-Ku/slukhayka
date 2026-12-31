package com.slukhayka.audiobooks.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.data.catalog.SourceCatalog
import com.slukhayka.audiobooks.data.db.AudiobookDao
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.imports.LibraryImport
import com.slukhayka.audiobooks.data.source.SourceAdapter
import com.slukhayka.audiobooks.data.source.SourceBook
import com.slukhayka.audiobooks.data.source.SourceBookDetail
import com.slukhayka.audiobooks.data.source.SourceChapter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Repository seam (spec-15 T3): the WebView catalogue hydration tool. Driven
 * by injected fake adapters — no network. Tests external behaviour: a crawl
 * writes every catalogue book into the MIRROR (Work + work source), never into
 * the listener's library (ADR-0063), re-hydration adds new books without
 * duplicating existing Works, a failing book never aborts the crawl, and an
 * unknown source is a no-op.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class HydrationRepositoryTest {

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

    private open class FakeAdapter(
        override val sourceId: String,
        protected val catalogBooks: List<SourceBook>,
        private val detailFor: (SourceBook) -> SourceBookDetail
    ) : SourceAdapter {
        override val sessionBound: Boolean get() = true

        override suspend fun search(query: String): List<SourceBook> = emptyList()

        override suspend fun fetchNew(limit: Int): List<SourceBook> = emptyList()

        override suspend fun fetchCatalog(limit: Int): List<SourceBook> = catalogBooks

        override suspend fun fetchBookPage(url: String): SourceBookDetail =
            catalogBooks.firstOrNull { it.url == url }?.let(detailFor)
                ?: SourceBookDetail("", "", url = url, chapters = emptyList())
    }

    // ADR-0002 (#138): the catalog tests construct the Source Catalog module
    // directly — no god module, no auto-sync on construction.
    private fun repo(vararg adapters: SourceAdapter) =
        SourceCatalog(dao, adapters.toList(), LibraryImport(dao, context, adapters.toList()))

    @Test
    fun `crawl batches its merge-on-write rows through the writeBatchRunner`() = runBlocking {
        // The endless feed's PagingSource is invalidated by every write to
        // works/work_sources; row-by-row invalidations starve every freshly-
        // switched feed generation (the «фільтри не працюють» bug). The crawl
        // must therefore route its writes through the batching seam — one
        // invocation per book here proves the routing exists and would wrap
        // in a transaction at the composition root.
        val pasazhyr = book("Пасажир", "Жан-Крістоф Гранже", "sluhay")
        val kobzar = book("Кобзар", "Тарас Шевченко", "sluhay")
        var batches = 0
        val repository = SourceCatalog(
            dao,
            listOf(FakeAdapter("sluhay", listOf(pasazhyr, kobzar), ::detailOf)),
            LibraryImport(dao, context, emptyList()),
            writeBatchRunner = { block ->
                batches++
                block()
            }
        )

        repository.hydrateWebSourceCatalog("sluhay")

        assertTrue("кравл не пройшов через батч-шов", batches >= 2)
        // ADR-0063 — hydration writes the mirror, so the library stays empty.
        assertEquals(2, dao.countWorks())
        assertTrue(dao.getAllAudiobooks().first().isEmpty())
    }

    private fun book(title: String, author: String, sourceId: String) =
        SourceBook(title = title, author = author, url = "https://$sourceId.example/${title.lowercase()}.html", sourceId = sourceId)

    private fun detailOf(book: SourceBook, chapters: Int = 2) = SourceBookDetail(
        title = book.title,
        author = book.author,
        url = book.url,
        chapters = (0 until chapters).map { i ->
            SourceChapter(title = "${book.title} ${i + 1}", streamUrl = "https://cdn.example/${book.title}/track-$i.mp3")
        }
    )

    @Test
    fun `hydration writes every catalogued book into the mirror and never the library`() = runBlocking {
        val pasazhyr = book("Пасажир", "Жан-Крістоф Гранже", "sluhay")
        val kobzar = book("Кобзар", "Тарас Шевченко", "sluhay")
        val repository = repo(FakeAdapter("sluhay", listOf(pasazhyr, kobzar), ::detailOf))

        val result = repository.hydrateWebSourceCatalog("sluhay")

        assertEquals(2, result.found)
        assertEquals(2, result.imported)
        assertEquals(0, result.failed)
        // ADR-0063 — the mirror gets covered Works, the listener's shelf does
        // not: opening a catalogue card is what materializes a book, later.
        assertEquals(2, dao.countWorks())
        assertEquals(listOf("Кобзар", "Пасажир"), dao.observeWorks().first().map { it.title }.sorted())
        assertTrue("гідратація не пише особисту бібліотеку", dao.getAllAudiobooks().first().isEmpty())
    }

    @Test
    fun `re-hydration adds new books without duplicating existing Works`() = runBlocking {
        val pasazhyr = book("Пасажир", "Жан-Крістоф Гранже", "sluhay")
        val kobzar = book("Кобзар", "Тарас Шевченко", "sluhay")
        val repository = repo(FakeAdapter("sluhay", listOf(pasazhyr, kobzar), ::detailOf))

        repository.hydrateWebSourceCatalog("sluhay")
        // The catalogue grows — a new book appears after the first run.
        val novyj = book("Новий світ", "Новий автор", "sluhay")
        val repository2 = repo(FakeAdapter("sluhay", listOf(pasazhyr, kobzar, novyj), ::detailOf))
        val result = repository2.hydrateWebSourceCatalog("sluhay")

        // Only the NEW book was imported as a Work; the two existing Works
        // merged (their sources re-attached, no duplicates).
        assertEquals(3, result.found)
        assertEquals(1, result.imported)
        assertEquals(2, result.merged)
        assertEquals(0, result.failed)
        // No duplicate Works — still exactly three mirror rows.
        assertEquals(3, dao.countWorks())
        assertEquals(3, dao.observeWorks().first().map { it.title }.toSet().size)
    }

    @Test
    fun `a failing book never aborts the crawl`() = runBlocking {
        val pasazhyr = book("Пасажир", "Жан-Крістоф Гранже", "sluhay")
        val broken = book("Зламана", "Без автора", "sluhay")
        val repository = repo(
            object : FakeAdapter("sluhay", listOf(pasazhyr, broken), ::detailOf) {
                override suspend fun fetchBookPage(url: String): SourceBookDetail {
                    if (url == broken.url) throw RuntimeException("boom")
                    return detailOf(pasazhyr)
                }
            }
        )

        val result = repository.hydrateWebSourceCatalog("sluhay")

        assertEquals(2, result.found)
        assertEquals(1, result.imported)
        assertEquals(1, result.failed)
        assertEquals(1, dao.countWorks())
    }

    @Test
    fun `unknown source is a no-op`() = runBlocking {
        val repository = repo(FakeAdapter("sluhay", listOf(book("Пасажир", "Жан-Крістоф Гранже", "sluhay")), ::detailOf))

        val result = repository.hydrateWebSourceCatalog("nope")

        assertEquals(0, result.found)
        assertEquals(0, result.imported)
        assertEquals(0, result.failed)
        assertEquals(0, dao.countWorks())
        assertTrue(dao.getAllAudiobooks().first().isEmpty())
    }

    // ---------------------------------------------------------------------
    // Spec-23 T3: hydrated rows ALSO land in the persisted browse layer
    // (works/editions) via merge-on-write, carrying the source's policy.
    // ---------------------------------------------------------------------

    @Test
    fun `hydration lands every row in works and editions with the source policy`() = runBlocking {
        val pasazhyr = book("Пасажир", "Жан-Крістоф Гранже", "sluhay")
        val kobzar = book("Кобзар", "Тарас Шевченко", "sluhay")
        val repository = repo(FakeAdapter("sluhay", listOf(pasazhyr, kobzar), ::detailOf))

        val result = repository.hydrateWebSourceCatalog("sluhay")

        assertEquals(2, result.found)
        assertEquals(2, dao.countWorks())
        // ADR-0007: the persisted browse rows are work_sources (one SOURCE
        // carrying a Work) — not the domain editions.
        assertEquals(2, dao.countWorkSources())
        for (work in dao.observeWorks().first()) {
            val source = dao.getWorkSourcesForWorkSync(work.id).single()
            assertEquals("sluhay", source.sourceId)
            // sluhay is downloadable — the source must not be stream-only.
            assertEquals(false, source.streamOnly)
        }
    }

    @Test
    fun `stream-only sources carry their policy into the browse layer`() = runBlocking {
        val pasazhyr = book("Пасажир", "Жан-Крістоф Гранже", "lihtar")
        val repository = repo(FakeAdapter("lihtar", listOf(pasazhyr), ::detailOf))

        repository.hydrateWebSourceCatalog("lihtar")

        val work = dao.observeWorks().first().single()
        val source = dao.getWorkSourcesForWorkSync(work.id).single()
        assertEquals("lihtar", source.sourceId)
        // lihtar is stream-only — the source must refuse downloads.
        assertEquals(true, source.streamOnly)
    }

    @Test
    fun `re-hydration never duplicates works or editions`() = runBlocking {
        val pasazhyr = book("Пасажир", "Жан-Крістоф Гранже", "sluhay")
        val kobzar = book("Кобзар", "Тарас Шевченко", "sluhay")
        val repository = repo(FakeAdapter("sluhay", listOf(pasazhyr, kobzar), ::detailOf))

        repository.hydrateWebSourceCatalog("sluhay")
        val second = repository.hydrateWebSourceCatalog("sluhay")

        // The second run merged everything back into known Works/Editions.
        assertEquals(2, second.found)
        assertEquals(0, second.imported)
        assertEquals(2, second.merged)
        assertEquals(2, dao.countWorks())
        assertEquals(2, dao.countWorkSources())
    }
}
