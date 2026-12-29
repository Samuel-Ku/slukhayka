package com.slukhayka.audiobooks.data.repository

import android.content.Context
import com.slukhayka.audiobooks.data.search.GlobalSearchUpdate
import com.slukhayka.audiobooks.data.source.SourceRequestClass
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertThrows
import com.slukhayka.audiobooks.data.source.AudiobookCoUaAdapter
import com.slukhayka.audiobooks.data.source.SoundBooksAdapter
import com.slukhayka.audiobooks.data.source.SluhayuaAdapter
import com.slukhayka.audiobooks.testing.FakeFetcher
import okhttp3.ResponseBody.Companion.toResponseBody
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.data.catalog.SourceCatalog
import com.slukhayka.audiobooks.data.db.AudiobookDao
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.imports.LibraryImport
import com.slukhayka.audiobooks.data.search.SearchCache
import com.slukhayka.audiobooks.data.search.SearchDocumentId
import com.slukhayka.audiobooks.data.search.SearchFreshness
import com.slukhayka.audiobooks.data.search.SearchResultCodec
import com.slukhayka.audiobooks.data.source.GlobalSearchResult
import com.slukhayka.audiobooks.data.source.GlobalSearchSource
import com.slukhayka.audiobooks.data.source.SourceAdapter
import com.slukhayka.audiobooks.data.source.SourceBook
import com.slukhayka.audiobooks.data.source.sourceDisplayName
import com.slukhayka.audiobooks.data.source.sourceIdForUrl
import com.slukhayka.audiobooks.data.source.SourceBookDetail
import com.slukhayka.audiobooks.data.source.SourceChapter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Repository seam (spec-10 T4): the aggregated global search and the
 * import-from-result path, driven by injected fake adapters — no network.
 * Tests external behaviour: all sources are queried, results dedup into one
 * card per Work, feed-only sources are discovered by the query, and tapping a
 * result imports the Work with its source row.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GlobalSearchRepositoryTest {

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

    private class FakeAdapter(
        override val sourceId: String,
        private val searchBooks: List<SourceBook> = emptyList(),
        private val feedBooks: List<SourceBook> = emptyList(),
        private val detail: SourceBookDetail? = null,
        override val supportsSearch: Boolean = true
    ) : SourceAdapter {
        override suspend fun search(query: String): List<SourceBook> =
            searchBooks.filter { it.title.contains(query, ignoreCase = true) || it.author.contains(query, ignoreCase = true) }

        override suspend fun fetchBookPage(url: String): SourceBookDetail =
            detail ?: SourceBookDetail("", "", url = url, chapters = emptyList())

        override suspend fun fetchNew(limit: Int): List<SourceBook> = feedBooks
    }

    // ADR-0002 (#138): the catalog tests construct the Source Catalog module
    // directly — no god module, no auto-sync on construction. The import door
    // tests below construct the Library Import module beside it (DAG edge).
    private fun repo(vararg adapters: SourceAdapter, searchCache: SearchCache? = null) =
        SourceCatalog(dao, adapters.toList(), LibraryImport(dao, context, adapters.toList()), searchCache = searchCache)

    private fun imports(vararg adapters: SourceAdapter) =
        LibraryImport(dao, context, adapters.toList())

    private fun deferredAdapter(sourceId: String): SourceAdapter {
        val store = com.slukhayka.audiobooks.data.source.InMemorySourceGateBudgetStore()
        store.save("deferred.example", com.slukhayka.audiobooks.data.source.SourceBucketState(0, 1000L))
        val gate = com.slukhayka.audiobooks.data.source.SourceRequestGate(
            budgetStore = store,
            clock = { 1000L }
        )
        val fetcher = com.slukhayka.audiobooks.data.source.SourceGateFetcher(
            object : com.slukhayka.audiobooks.data.source.HttpFetcher() {
                override fun getText(url: String): String = error("dry gate must not fetch")
            }, gate,
            { com.slukhayka.audiobooks.data.source.SourceRequestProfile(
                com.slukhayka.audiobooks.data.source.SourceRequestClass.BACKGROUND, 0L
            ) }
        )
        return object : SourceAdapter by FakeAdapter(sourceId) {
            override suspend fun search(query: String): List<SourceBook> {
                fetcher.getText("https://deferred.example/search", com.slukhayka.audiobooks.data.source.SourceEndpoint.SEARCH)
                return emptyList()
            }
        }
    }

    @Test
    fun `retry bypasses fresh snapshot only for failed source and leaves healthy HTTP untouched`() = runBlocking {
        var failSecondPage = false
        val attempts = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger>()
        val transport = object : com.slukhayka.audiobooks.data.source.HttpFetcher() {
            public override fun executeRequest(url: String, extraHeaders: Map<String, String>): okhttp3.Response {
                val uri = java.net.URI(url)
                attempts.getOrPut(uri.host) { java.util.concurrent.atomic.AtomicInteger() }.incrementAndGet()
                val status = if (failSecondPage && uri.host == "retry.example" && uri.path == "/catalog/2") 503 else 200
                return okhttp3.Response.Builder().request(okhttp3.Request.Builder().url(url).build())
                    .protocol(okhttp3.Protocol.HTTP_1_1).code(status).message("fixture")
                    .body((if (status == 200) "ok" else "").toResponseBody()).build()
            }
        }
        val healthyBook = book("Кобзар", "Шевченко", "soundbooks")
        val prefix = book("Енеїда", "Котляревський", "sluhayua")
        val rest = book("Місто", "Підмогильний", "sluhayua")
        val healthy = object : SourceAdapter by FakeAdapter("soundbooks") {
            override suspend fun fetchCatalog(limit: Int): List<SourceBook> =
                if (transport.getText("https://healthy.example/catalog").isNotEmpty()) listOf(healthyBook) else emptyList()
        }
        val retrying = object : SourceAdapter by FakeAdapter("sluhayua") {
            override suspend fun fetchCatalog(limit: Int): List<SourceBook> = buildList {
                if (transport.getText("https://retry.example/catalog").isNotEmpty()) add(prefix)
                if (transport.getText("https://retry.example/catalog/2").isNotEmpty()) add(rest)
            }
        }
        val repository = repo(healthy, retrying)
        assertEquals(3, repository.refreshUnifiedCatalog().size)
        assertFalse(repository.unifiedCatalogHasSourceFailures.value)
        assertEquals(1, attempts.getValue("healthy.example").get())
        assertEquals(2, attempts.getValue("retry.example").get())
        failSecondPage = true
        assertEquals(2, repository.refreshUnifiedCatalog(forceRefresh = true).size)
        assertTrue(repository.unifiedCatalogHasSourceFailures.value)
        assertEquals(2, attempts.getValue("healthy.example").get())
        assertEquals(4, attempts.getValue("retry.example").get())
        failSecondPage = false
        val recovered = repository.refreshUnifiedCatalog()
        assertEquals(setOf("Кобзар", "Енеїда", "Місто"), recovered.map { it.title }.toSet())
        assertEquals(3, recovered.size)
        assertFalse(repository.unifiedCatalogHasSourceFailures.value)
        assertEquals("healthy fresh snapshot is reused", 2, attempts.getValue("healthy.example").get())
        assertEquals("failed fresh snapshot is bypassed", 6, attempts.getValue("retry.example").get())
        assertEquals(3, repository.refreshUnifiedCatalog().size)
        assertEquals(2, attempts.getValue("healthy.example").get())
        assertEquals(6, attempts.getValue("retry.example").get())
    }

    @Test
    fun `catalogue exposes partial status and a retry fills the list without duplicate cards`() = runBlocking<Unit> {
        var deferred = true
        val prefix = book("Кобзар", "Шевченко", "sluhayua")
        val rest = book("Енеїда", "Котляревський", "sluhayua")
        val adapter = object : SourceAdapter by FakeAdapter("sluhayua") {
            override suspend fun fetchCatalog(limit: Int): List<SourceBook> {
                if (deferred) {
                    com.slukhayka.audiobooks.data.source.SourceRequestStatus.record(
                        com.slukhayka.audiobooks.data.source.GateOutcome.Deferred(1000L)
                    )
                    return listOf(prefix)
                }
                return listOf(prefix, prefix, rest)
            }
        }
        val repository = repo(adapter)
        assertEquals(1, repository.refreshUnifiedCatalog().size)
        assertTrue(repository.unifiedCatalogHasSourceFailures.value)
        deferred = false
        assertEquals(2, repository.refreshUnifiedCatalog().size)
        assertFalse(repository.unifiedCatalogHasSourceFailures.value)
    }

    @Test
    fun `tag-only sources search their taxonomy before matching a title in recent books`() = runBlocking {
        val tags = "<urlset></urlset>"
        val audioTags = "https://audiobook.co.ua/post_tag-sitemap.xml"
        val audioFeed = "https://audiobook.co.ua/novinki-ozvuchivaniya/"
        val audio = FakeFetcher(mapOf(audioTags to tags, audioFeed to
            """<div class="item item-123"><div class="element title"><a href="https://audiobook.co.ua/kobzar/">Кобзар - Тарас Шевченко</a></div></div>"""))
        val soundTags = "https://sound-books.net/tags_pages.xml"
        val soundFeed = "https://sound-books.net/"
        val sound = FakeFetcher(mapOf(soundTags to tags, soundFeed to
            """<a class="short-title" href="https://sound-books.net/ukrainska-literatura/2851-kobzar.html">Кобзар - Тарас Шевченко</a>"""))
        val adapters = listOf(AudiobookCoUaAdapter(audio), SoundBooksAdapter(sound))
        val catalog = repo(*adapters.toTypedArray())
        for (adapter in adapters) {
            val hit = catalog.searchSource(adapter, "кобзар").single()
            assertEquals("Кобзар", hit.title)
            assertEquals(adapter.sourceId, hit.sourceId)
        }
        assertEquals(listOf(audioTags, audioFeed), audio.requestedUrls)
        assertEquals(listOf(soundTags, soundFeed), sound.requestedUrls)
    }

    @Test
    fun `failed tag-only search skips the feed instead of masking the failure`() = runBlocking {
        val adapter = CountingAdapter(
            "soundbooks",
            feedBooks = listOf(book("Кобзар", "Тарас Шевченко", "soundbooks")),
            searchesTagsOnly = true,
            searchFailure = java.io.IOException("tag index unavailable")
        )
        val updates = mutableListOf<GlobalSearchUpdate>()

        val results = repo(adapter).searchAllSources("кобзар", onUpdate = { updates += it })

        assertTrue(results.isEmpty())
        assertEquals(1, adapter.searchCalls)
        assertEquals("failed tag-only search must not touch the feed", 0, adapter.feedCalls)
        assertTrue(updates.last().hasSourceFailures)
    }

    @Test
    fun `a successful empty SluhayUA search settles without a second feed request`() = runBlocking {
        val endpoint = "https://sluhay.com.ua/find/allcards?search=%D0%BA%D0%BE%D0%B1%D0%B7%D0%B0%D1%80&page=1"
        val fetcher = FakeFetcher(mapOf(endpoint to """{"cards":[],"pageCount":1}"""))
        val updates = mutableListOf<GlobalSearchUpdate>()

        val results = repo(SluhayuaAdapter(fetcher)).searchAllSources("кобзар", onUpdate = { updates += it })

        assertTrue(results.isEmpty())
        assertEquals(listOf(endpoint), fetcher.requestedUrls)
        assertEquals(listOf(true, true, false), updates.map { it.isSearchingSources })
        assertEquals(false, updates.last().hasSourceFailures)
    }

    @Test
    fun `an unavailable SluhayUA search settles as partial without hiding another source`() = runBlocking {
        val fetcher = FakeFetcher()
        val updates = mutableListOf<GlobalSearchUpdate>()
        val catalog = repo(SluhayuaAdapter(fetcher), FakeAdapter("knigionline",
            searchBooks = listOf(book("Кобзар", "Тарас Шевченко", "knigionline"))))

        val result = catalog.searchAllSources("кобзар", onUpdate = { updates += it })

        assertEquals(listOf("Кобзар"), result.map { it.title })
        assertEquals(1, fetcher.requestedUrls.size)
        assertEquals(listOf(true, true, true, false), updates.map { it.isSearchingSources })
        assertTrue(updates.last().hasSourceFailures)
    }

    @Test
    fun `cancelling SluhayUA search never fetches a feed or publishes a settled answer`() {
        var requests = 0
        val fetcher = object : FakeFetcher() {
            override fun getText(url: String, extraHeaders: Map<String, String>,
                requestClass: SourceRequestClass,
                cacheTtlMillis: Long): String {
                requests++
                throw CancellationException("listener cancelled")
            }
        }
        val updates = mutableListOf<GlobalSearchUpdate>()
        assertThrows(CancellationException::class.java) {
            runBlocking { repo(SluhayuaAdapter(fetcher)).searchAllSources("кобзар", onUpdate = { updates += it }) }
        }
        assertEquals(1, requests)
        assertEquals(listOf(true), updates.map { it.isSearchingSources })
    }

    @Test
    fun `deferred sources settle as partial failure instead of an honest zero`() = runBlocking<Unit> {
        val repository = repo(deferredAdapter("sluhayua"), deferredAdapter("soundbooks"))
        val updates = mutableListOf<com.slukhayka.audiobooks.data.search.GlobalSearchUpdate>()
        assertTrue(repository.searchAllSources("кобзар", onUpdate = { updates += it }).isEmpty())
        assertTrue(updates.last().hasSourceFailures)
        assertFalse(updates.last().isSearchingSources)
    }

    @Test
    fun `one deferred source keeps the successful books and the retry signal`() = runBlocking {
        val repository = repo(
            deferredAdapter("sluhayua"),
            FakeAdapter("soundbooks", searchBooks = listOf(book("Кобзар", "Шевченко", "soundbooks")))
        )
        val updates = mutableListOf<com.slukhayka.audiobooks.data.search.GlobalSearchUpdate>()
        val results = repository.searchAllSources("кобзар", onUpdate = { updates += it })
        assertEquals(1, results.size)
        assertTrue(updates.last().hasSourceFailures)
    }

    @Test
    fun `successful empty sources settle without the partial failure signal`() = runBlocking<Unit> {
        val repository = repo(FakeAdapter("sluhayua"), FakeAdapter("soundbooks"))
        val updates = mutableListOf<com.slukhayka.audiobooks.data.search.GlobalSearchUpdate>()
        assertTrue(repository.searchAllSources("без збігів", onUpdate = { updates += it }).isEmpty())
        assertFalse(updates.last().hasSourceFailures)
    }

    @Test
    fun `sluhayua urls map to the sluhayua source`() {
        assertEquals("sluhayua", sourceIdForUrl("https://sluhay.com.ua/4508492:taras-shevchenko-Єretik"))
        assertEquals("sluhayua", sourceIdForUrl("https://mp3.sluhay.com.ua/Serdeshna/01.mp3"))
    }

    @Test
    fun `sluhay and sluhayknigi urls map to their own sources - never the cdn`() {
        // sluhay.com.ua is checked before sluhay.com (it contains it); the
        // shared redirectto.cc CDN and the knigi domain must resolve to the
        // right source so the Referer seam picks the owning site.
        assertEquals("sluhay", sourceIdForUrl("https://sluhay.com/svitova-literatura/6150-dzho-aberkrombi-trohi-nenavisti.html"))
        assertEquals("sluhayknigi", sourceIdForUrl("https://sluhayknigi.com/svitova-literatura/6066-klark-eshton-smit-metamorfoza-zemli.html"))
        // The book's sourceUrl is the PAGE url (never the mp3), but a stray
        // CDN url must still not map to sluhayua or unknown.
        assertEquals("sluhay", sourceIdForUrl("https://sluhay.com/uploads/books/6150/cover.webp"))
    }

    // ---------------------------------------------------------------------
    // spec-47 T5 (#633): the wave's three sources registered in the seam —
    // URL → source map and display-name badges, the same pins spec-11 T3
    // added for the original sources. Started by a contributor; finished
    // here with chytaylo and ukrainianaudiobooks.
    // ---------------------------------------------------------------------

    @Test
    fun `audiobookcoua urls map to their own source - spec-47 T5 registration`() {
        // Book page, novinki section and playlist txt all live on the site's
        // own host — one source identity for every URL the adapter emits. The
        // audio itself rides archive.org (T1): its /details/ shape stays
        // librivox's mirror mapping, and /download/ streams need no mapping
        // because the header seam keys off the book's PAGE url.
        assertEquals("audiobookcoua", sourceIdForUrl("https://audiobook.co.ua/pid-kupolom-stiven-king/"))
        assertEquals("audiobookcoua", sourceIdForUrl("https://audiobook.co.ua/novinki-ozvuchivaniya/"))
        assertEquals("audiobookcoua", sourceIdForUrl("https://audiobook.co.ua/playlist/pid-kupolom-stiven-king.txt"))
        // The adapter's audio rides the LibriVox mirror transport — the URL
        // mapping must not claim it (it stays librivox, or unknown outside
        // /details/): the header seam keys off the book's PAGE url.
        assertEquals("librivox", sourceIdForUrl("https://archive.org/details/librivoxaudio-pid-kupolom"))
    }

    @Test
    fun `chytaylo urls map to the chytaylo source - spec-47 T5 registration`() {
        // Listing, category and book pages all live on the site's own host;
        // the root-relative track URLs the adapter prefixes resolve there too.
        assertEquals("chytaylo", sourceIdForUrl("https://chytaylo.com.ua/audiobooks"))
        assertEquals("chytaylo", sourceIdForUrl("https://chytaylo.com.ua/audiobooks?categoryKey=roman"))
        assertEquals("chytaylo", sourceIdForUrl("https://chytaylo.com.ua/books/dzheyn-eyr"))
        assertEquals("chytaylo", sourceIdForUrl("https://chytaylo.com.ua/api/audio-local/book-dzheyn-eyr-part-001-76af7d7b3a3b.mp3"))
    }

    @Test
    fun `ukrainianaudiobooks urls map to their own source - spec-47 T5 registration`() {
        // The captured-page import door keys on the book's PAGE url (T1
        // verdict GATED — Cloudflare; the site's own host is the whole
        // identity today).
        assertEquals("ukrainianaudiobooks", sourceIdForUrl("https://ukrainianaudiobooks.com/books/some-book"))
        assertEquals("ukrainianaudiobooks", sourceIdForUrl("https://www.ukrainianaudiobooks.com/"))
    }

    @Test
    fun `knigionline urls map to their own source - spec-50 T4 registration`() {
        // Book pages, the novinki section and the AudioIgniter playlist all
        // live on the site's own host — one identity per host.
        assertEquals("knigionline", sourceIdForUrl("https://knigi-online.com.ua/audioknyha-toreadory-z-vasiukivky-vsevolod-nestayko/"))
        assertEquals("knigionline", sourceIdForUrl("https://knigi-online.com.ua/audioknyhy/"))
        assertEquals("knigionline", sourceIdForUrl("https://knigi-online.com.ua/?audioigniter_playlist_id=531"))
    }

    @Test
    fun `chitaka urls map to their own source - spec-50 T4 registration`() {
        assertEquals("chitaka", sourceIdForUrl("https://chitaka.com.ua/audioknigi/"))
        assertEquals("chitaka", sourceIdForUrl("https://chitaka.com.ua/knigi/1984/"))
        assertEquals("chitaka", sourceIdForUrl("https://chitaka.com.ua/wp-content/uploads/2022/10/1984.mp3"))
    }

    @Test
    fun `wave badges show the display names - spec-47 T5 registration`() {
        assertEquals("Audiobook.co.ua", sourceDisplayName("audiobookcoua"))
        // #1532 — the internal marker is not a name to show.
        assertEquals("", sourceDisplayName(com.slukhayka.audiobooks.data.source.UNKNOWN_SOURCE_ID))
        assertEquals("Читайло", sourceDisplayName("chytaylo"))
        assertEquals("Ukrainian Audiobooks", sourceDisplayName("ukrainianaudiobooks"))
        assertEquals("Knigi-Online", sourceDisplayName("knigionline"))
        assertEquals("Читака", sourceDisplayName("chitaka"))
    }

    @Test
    fun `default adapter registry constructs with sluhayua and sluhay registered`() {
        // The production default list (no injection) must build and know the
        // sluhayua + sluhay sources; adapter construction is inert (no network).
        val defaultCatalog = SourceCatalog(dao, emptyList(), LibraryImport(dao, context, emptyList()))
        assertEquals("sluhayua", sourceIdForUrl("https://sluhay.com.ua/1965454:olga-kobilyanska-priroda"))
        assertEquals("sluhay", sourceIdForUrl("https://sluhay.com/svitova-literatura/6150-dzho-aberkrombi-trohi-nenavisti.html"))
        // A WebView source has no server-fetch search — the registry still
        // holds the adapter (import path), but the feed stays empty (no row).
        val feed = defaultCatalog.sourceFeeds.value
        assertTrue(feed.none { it.sourceId == "sluhay" })
    }

    private fun book(title: String, author: String, sourceId: String) =
        SourceBook(title = title, author = author, url = "https://$sourceId.example/$title", sourceId = sourceId)

    @Test
    fun `global search queries all sources and merges deduped into one Work card`() = runBlocking {
        val repository = repo(
            FakeAdapter("sluhayua", searchBooks = listOf(book("Кобзар", "Тарас Шевченко", "sluhayua"))),
            FakeAdapter("soundbooks", feedBooks = listOf(book("КОБЗАР", "Тарас Шевченко", "soundbooks")), supportsSearch = false)
        )

        val results = repository.searchAllSources("кобзар")

        assertEquals(1, results.size)
        val card = results.single()
        assertEquals("Кобзар", card.title)
        assertEquals(listOf("soundbooks", "sluhayua"), card.sources.map { it.sourceId })
    }

    @Test
    fun `feed-only sources are discovered by the query`() = runBlocking {
        val repository = repo(
            FakeAdapter("sluhayua"), // no search hits
            FakeAdapter("lihtar", feedBooks = listOf(book("Лісова пісня", "", "lihtar")), supportsSearch = false)
        )

        assertEquals(1, repository.searchAllSources("лісова").size)
        assertEquals("lihtar", repository.searchAllSources("лісова").single().sources.single().sourceId)
        // A query nothing matches still returns no junk.
        assertEquals(0, repository.searchAllSources("неіснуюча книга").size)
    }

    @Test
    fun `feed matches with blank authors are enriched from the book page so the merge forms`() = runBlocking {
        // audiobookmp3-style page: a real author but no narrator markup, so the
        // enriched entry's merge key (title + author) matches the 4read card.
        // (Narrator-sensitivity is covered at the pure seam: GlobalSearchMergeTest.)
        val detail = SourceBookDetail(
            title = "Кобзар",
            author = "Тарас Шевченко",
            url = "https://audiobook-mp3.com/uk/kobzar.html",
            chapters = listOf(SourceChapter("Розділ 1", "https://cdn.example.com/kobzar/01.mp3"))
        )
        val repository = repo(
            FakeAdapter("sluhayua", searchBooks = listOf(book("Кобзар", "Тарас Шевченко", "sluhayua"))),
            FakeAdapter("audiobookmp3", feedBooks = listOf(book("Кобзар", "", "audiobookmp3")), detail = detail, supportsSearch = false)
        )

        val results = repository.searchAllSources("кобзар")

        // The blank-author feed entry was enriched from its own book page and
        // now merges with the 4read result: one card, two source badges.
        assertEquals(1, results.size)
        assertEquals("Кобзар", results.single().title)
        assertEquals("Тарас Шевченко", results.single().author)
        assertEquals(listOf("sluhayua", "audiobookmp3"), results.single().sources.map { it.sourceId })
    }

    @Test
    fun `global search is ephemeral - nothing is imported into Room`() = runBlocking {
        val repository = repo(
            FakeAdapter("sluhayua", searchBooks = listOf(book("Кобзар", "Тарас Шевченко", "sluhayua")))
        )

        repository.searchAllSources("кобзар")

        assertEquals(0, dao.getAllAudiobooks().first().size)
    }

    @Test
    fun `importFromSourceUrl fetches the page and imports the Work with its source row`() = runBlocking {
        val detail = SourceBookDetail(
            title = "Кобзар",
            author = "Тарас Шевченко",
            url = "https://sound-books.net/kobzar.html",
            chapters = listOf(SourceChapter("Розділ 1", "https://arch.sound-books.net/100/01.mp3"))
        )
        val book = imports(FakeAdapter("soundbooks", detail = detail)).importFromSourceUrl("soundbooks", detail.url)

        assertNotNull(book)
        assertEquals(1, dao.getAllAudiobooks().first().size)
        val sources = dao.getSourcesForBookSync(book!!.id)
        assertEquals(1, sources.size)
        assertEquals("soundbooks", sources.single().type)
        assertEquals(1, dao.getChaptersListForBook(book.id).size)
    }

    @Test
    fun `importFromSourceUrl returns null for unknown source or unplayable page`() = runBlocking {
        val importModule = imports()
        assertNull(importModule.importFromSourceUrl("nope", "https://unknown.example/x.html"))

        val unplayable = imports(
            FakeAdapter("soundbooks", detail = SourceBookDetail("К", "А", url = "https://u", chapters = emptyList()))
        )
        assertNull(unplayable.importFromSourceUrl("soundbooks", "https://u"))
        assertEquals(0, dao.getAllAudiobooks().first().size)
    }

    // ---------------------------------------------------------------------
    // spec-33 T2 (#227): the shared search cache in the search flow — a
    // fresh hit suppresses the source adapters, a miss resolves and writes
    // back, a stale entry re-fetches and refreshes, and repeated queries
    // returns the same result shape as the live path.
    // ---------------------------------------------------------------------

    /** In-memory [SearchCache] with a controllable clock — the flow's fake store. */
    private class FakeSearchCache : SearchCache {
        val documents = mutableMapOf<String, Map<String, Any>>()
        var nowMillis: Long = 1_000_000L

        override suspend fun readDocument(documentId: String): Map<String, Any>? = documents[documentId]

        override suspend fun writeDocument(documentId: String, document: Map<String, Any>) {
            documents[documentId] = document
        }

        override fun nowMillis(): Long = nowMillis
    }

    /** A fake adapter that counts search invocations — to prove suppression. */
    private class CountingAdapter(
        override val sourceId: String,
        private val searchBooks: List<SourceBook> = emptyList(),
        private val feedBooks: List<SourceBook> = emptyList(),
        override val supportsSearch: Boolean = true,
        override val searchesTagsOnly: Boolean = false,
        private val searchFailure: Exception? = null
    ) : SourceAdapter {
        var searchCalls = 0
        var feedCalls = 0

        override suspend fun search(query: String): List<SourceBook> {
            searchCalls++
            searchFailure?.let { throw it }
            return searchBooks
        }

        override suspend fun fetchBookPage(url: String): SourceBookDetail =
            SourceBookDetail("", "", url = url, chapters = emptyList())

        override suspend fun fetchNew(limit: Int): List<SourceBook> {
            feedCalls++
            return feedBooks
        }
    }

    /** An adapter whose search waits on a gate — proves the sweep is parallel. */
    private class GatedAdapter(
        override val sourceId: String,
        private val gate: CompletableDeferred<Unit>,
        private val signal: CompletableDeferred<Unit>? = null
    ) : SourceAdapter {
        override suspend fun search(query: String): List<SourceBook> {
            signal?.complete(Unit)
            gate.await()
            return emptyList()
        }

        override suspend fun fetchBookPage(url: String): SourceBookDetail =
            SourceBookDetail("", "", url = url, chapters = emptyList())

        override suspend fun fetchNew(limit: Int): List<SourceBook> = emptyList()
    }

    private fun cachedCard() = GlobalSearchResult(
        title = "Кобзар",
        author = "Тарас Шевченко",
        mergeKey = "кобзар|тарас шевченко",
        sources = listOf(GlobalSearchSource("sluhayua", "sluhayua", "https://sluhay.com.ua/5359-taras-shevchenko-kobzar.html"))
    )

    @Test
    fun `a fresh shared cache cannot hide a new book from sources`() = runBlocking {
        val cache = FakeSearchCache()
        val adapter = CountingAdapter("sluhayua", searchBooks = listOf(book("Кобзареві думи", "Тарас Шевченко", "sluhayua")))
        val repository = repo(adapter, searchCache = cache)
        // The cache holds the merged card for the query — as if another
        // listener resolved it earlier today.
        cache.putResults("кобзар", listOf(cachedCard()))

        val results = repository.searchAllSources("кобзар")

        assertEquals(1, results.size)
        assertEquals("Кобзареві думи", results.single().title)
        // The cached card does not prove that the sources have no other books.
        assertEquals(1, adapter.searchCalls)
    }

    @Test
    fun `a cache miss resolves from the sources and writes the result back`() = runBlocking {
        val cache = FakeSearchCache()
        val repository = repo(
            CountingAdapter("sluhayua", searchBooks = listOf(book("Кобзар", "Тарас Шевченко", "sluhayua"))),
            searchCache = cache
        )

        val results = repository.searchAllSources("кобзар")

        assertEquals(1, results.size)
        // The merged result is still available to shared-cache consumers
        // under the derived document id (including replacement mapping).
        val document = cache.documents[SearchDocumentId.of("кобзар")!!]
        assertNotNull(document)
        assertEquals(results, SearchResultCodec.fromMap(document!!)?.results)
    }

    @Test
    fun `a cache miss with an empty result writes nothing back`() = runBlocking {
        val cache = FakeSearchCache()
        val repository = repo(CountingAdapter("sluhayua"), searchCache = cache)

        val results = repository.searchAllSources("нічого немає")

        assertTrue(results.isEmpty())
        // Negatives are never cached — the empty survivor is a no-op write.
        assertTrue(cache.documents.isEmpty())
    }

    @Test
    fun `a stale cached entry re-fetches from the sources and refreshes the cache`() = runBlocking {
        val cache = FakeSearchCache()
        val adapter = CountingAdapter("sluhayua", searchBooks = listOf(book("Кобзар", "Тарас Шевченко", "sluhayua")))
        val repository = repo(adapter, searchCache = cache)
        // A yesterday-old entry — past the ~24h freshness window.
        cache.putResults("кобзар", listOf(cachedCard()))
        cache.nowMillis += SearchFreshness.FRESHNESS_MILLIS + 60_000

        val results = repository.searchAllSources("кобзар")

        assertEquals(1, results.size)
        // The stale entry did not serve the query — the source was asked again.
        assertEquals(1, adapter.searchCalls)
        // ... and the entry was refreshed with the new fetch time.
        val refreshed = SearchResultCodec.fromMap(cache.documents[SearchDocumentId.of("кобзар")!!]!!)!!
        assertEquals(cache.nowMillis, refreshed.fetchedAt)
    }

    @Test
    fun `repeated queries keep their result shape while consulting sources`() = runBlocking {
        val cache = FakeSearchCache()
        val adapter = CountingAdapter("sluhayua", searchBooks = listOf(book("Кобзар", "Тарас Шевченко", "sluhayua")))
        val repository = repo(adapter, searchCache = cache)

        val live = repository.searchAllSources("кобзар")
        val cached = repository.searchAllSources("кобзар")

        // Repeated source answers still produce identical cards; consulting
        // sources must not introduce duplicates from the local preview.
        assertEquals(live, cached)
        // Each query consults sources, even when its result shape is unchanged.
        assertEquals(2, adapter.searchCalls)
    }

    @Test
    fun `with no shared cache - the Firebase-absent shape - search still resolves from the sources`() = runBlocking {
        // FirestoreSearchCache.create() returns null when Firebase is not
        // configured; the catalog receives that null and search must behave
        // exactly as it did before the shared cache existed.
        val adapter = CountingAdapter(
            "sluhayua",
            searchBooks = listOf(book("Кобзар", "Тарас Шевченко", "sluhayua"))
        )
        val repository = repo(adapter)

        val results = repository.searchAllSources("кобзар")

        assertEquals(1, results.size)
        assertEquals("Кобзар", results.single().title)
        assertEquals(1, adapter.searchCalls)
    }

    @Test
    fun `a scam source is never queried by global search`() = runBlocking {
        // #741: 4read is a scam source (52-second artefact) — the sweep skips
        // it entirely: no request, no card, no badge.
        val adapter = CountingAdapter("4read", searchBooks = listOf(book("Кобзар", "Тарас Шевченко", "4read")))
        val repository = repo(adapter)

        val results = repository.searchAllSources("кобзар")

        assertEquals(0, results.size)
        assertEquals(0, adapter.searchCalls)
        assertEquals(0, adapter.feedCalls)
        assertEquals(0, dao.getAllAudiobooks().first().size)
    }

    @Test
    fun `searchSource falls back to the feed when the endpoint has no search`() = runBlocking {
        // #721 — a direct source without a usable search endpoint answers
        // from its recent-arrivals feed, exactly as the aggregated search
        // always did; the replacement volley consumes the same seam.
        val adapter = CountingAdapter(
            "soundbooks",
            feedBooks = listOf(book("Кобзар", "Тарас Шевченко", "soundbooks")),
            supportsSearch = false
        )
        val repository = repo(adapter)

        val found = repository.searchSource(adapter, "кобзар")

        assertEquals(1, found.size)
        assertEquals("soundbooks", found.single().sourceId)
        assertEquals(0, adapter.searchCalls)
        assertEquals(1, adapter.feedCalls)
    }

    @Test
    fun `searchSource never touches the feed when the endpoint answers`() = runBlocking {
        val adapter = CountingAdapter(
            "sluhayua",
            searchBooks = listOf(book("Кобзар", "Тарас Шевченко", "sluhayua")),
            feedBooks = listOf(book("Кобзар", "Тарас Шевченко", "sluhayua"))
        )
        val repository = repo(adapter)

        val found = repository.searchSource(adapter, "кобзар")

        assertEquals(1, found.size)
        assertEquals(0, adapter.feedCalls)
    }

    @Test
    fun `global search queries sources concurrently - never a sequential crawl`() = runBlocking {
        // #722 — the first adapter cannot finish until the second has
        // STARTED: only a parallel volley can ever complete this search.
        val secondStarted = CompletableDeferred<Unit>()
        val repository = repo(
            GatedAdapter("aaa", gate = secondStarted),
            GatedAdapter("zzz", gate = CompletableDeferred(Unit), signal = secondStarted)
        )

        val results = withTimeout(10_000) {
            repository.searchAllSources("кобзар")
        }
        assertTrue(results.isEmpty())
    }
}
