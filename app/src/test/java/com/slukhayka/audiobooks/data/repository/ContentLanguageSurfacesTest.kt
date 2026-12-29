package com.slukhayka.audiobooks.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.data.catalog.SourceCatalog
import com.slukhayka.audiobooks.data.collections.CollectionEntry
import com.slukhayka.audiobooks.data.collections.CollectionList
import com.slukhayka.audiobooks.data.db.AudiobookDao
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.WorkEntity
import com.slukhayka.audiobooks.data.facets.WorkFacetFilter
import com.slukhayka.audiobooks.data.recommend.recommendationCandidates
import com.slukhayka.audiobooks.data.recommend.observeRecommendationWorks
import com.slukhayka.audiobooks.data.db.TombstoneEntity
import com.slukhayka.audiobooks.data.facets.ContentLanguagePrefs
import com.slukhayka.audiobooks.data.imports.LibraryImport
import com.slukhayka.audiobooks.data.merge.MergeKey
import com.slukhayka.audiobooks.data.source.SourceAdapter
import com.slukhayka.audiobooks.data.source.SourceBook
import com.slukhayka.audiobooks.data.source.SourceBookDetail
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
 * Spec-45 (#405) T5 (#493): every ephemeral catalogue surface — the «Увесь
 * каталог» union, smart collections (matched over the union), the
 * cross-source «Новинки» rail, the per-source feed rows and global search —
 * drops cards whose content language is outside the injected selection, while
 * unknown-language ("" or unclaimed-source) rows stay visible (US17/US21).
 * The surfaces read ONE preference source: the [contentLanguageSelection]
 * flow injected into SourceCatalog — the same flow T6's persisted
 * «Мови контенту» preference will supply. An EMPTY selection = «Усі» = the
 * filter is inactive (US6).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ContentLanguageSurfacesTest {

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
        context.getSharedPreferences("content_language_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() {
        db.close()
        context.getSharedPreferences("content_language_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private open class FakeAdapter(
        override val sourceId: String,
        override val contentLanguage: String,
        private val catalogBooks: List<SourceBook> = emptyList(),
        private val newBooks: List<SourceBook> = emptyList(),
        private val searchBooks: List<SourceBook> = emptyList()
    ) : SourceAdapter {
        override suspend fun search(query: String): List<SourceBook> = searchBooks

        override suspend fun fetchBookPage(url: String): SourceBookDetail =
            SourceBookDetail("", "", url = url, chapters = emptyList())

        override suspend fun fetchNew(limit: Int): List<SourceBook> = newBooks

        override suspend fun fetchCatalog(limit: Int): List<SourceBook> = catalogBooks
    }

    private fun book(title: String, author: String, sourceId: String, language: String = "") =
        SourceBook(
            title = title,
            author = author,
            url = "https://$sourceId.example/$title",
            sourceId = sourceId,
            language = language
        )

    private fun repo(
        selection: StateFlow<Set<String>>,
        adapters: List<SourceAdapter>,
        collections: List<CollectionList> = emptyList()
    ) = SourceCatalog(
        dao,
        adapters,
        LibraryImport(dao, context, adapters),
        collectionLists = collections,
        contentLanguageSelection = selection
    )

    @Test
    fun `union drops books outside the selection and keeps unknown rows`() = runBlocking {
        val selection = MutableStateFlow(setOf("uk"))
        val catalog = repo(
            selection,
            listOf(
                FakeAdapter("librivox", "en", catalogBooks = listOf(book("Emma", "Jane Austen", "librivox"))),
                FakeAdapter("soundbooks", "uk", catalogBooks = listOf(book("Кобзар", "Тарас Шевченко", "soundbooks"))),
                // An unclaimed source: every card stays unknown (""), never hidden.
                FakeAdapter("unclaimed", "", catalogBooks = listOf(book("Тінь", "Автор X", "unclaimed")))
            )
        )
        catalog.refreshUnifiedCatalog()

        assertEquals(
            setOf("Кобзар", "Тінь"),
            catalog.unifiedCatalog.value.map { it.title }.toSet()
        )
    }

    @Test
    fun `surfaces re-filter when the selection changes`() = runBlocking {
        val selection = MutableStateFlow(setOf("uk"))
        val catalog = repo(
            selection,
            listOf(
                FakeAdapter("librivox", "en", catalogBooks = listOf(book("Emma", "Jane Austen", "librivox"))),
                FakeAdapter("soundbooks", "uk", catalogBooks = listOf(book("Кобзар", "Тарас Шевченко", "soundbooks"))),
                FakeAdapter("unclaimed", "", catalogBooks = listOf(book("Тінь", "Автор X", "unclaimed")))
            )
        )
        catalog.refreshUnifiedCatalog()
        assertEquals(setOf("Кобзар", "Тінь"), catalog.unifiedCatalog.value.map { it.title }.toSet())

        // English on, Ukrainian off.
        selection.value = setOf("en")
        catalog.refreshUnifiedCatalog()
        assertEquals(setOf("Emma", "Тінь"), catalog.unifiedCatalog.value.map { it.title }.toSet())

        // Both on («Усі») = the filter is inactive.
        selection.value = emptySet()
        catalog.refreshUnifiedCatalog()
        assertEquals(setOf("Emma", "Кобзар", "Тінь"), catalog.unifiedCatalog.value.map { it.title }.toSet())
        // The merged cards carry truthful claims: the source's language for
        // unclaimed books (the T1 fallback), "" only when truly unknown.
        val byTitle = catalog.unifiedCatalog.value.associateBy { it.title }
        assertEquals("en", byTitle.getValue("Emma").language)
        assertEquals("uk", byTitle.getValue("Кобзар").language)
        assertEquals("", byTitle.getValue("Тінь").language)
    }

    @Test
    fun `global search filters at read time without any refresh`() = runBlocking {
        val selection = MutableStateFlow(setOf("uk"))
        val catalog = repo(
            selection,
            listOf(
                // Book carries no per-record claim — the adapter's en claim is
                // the effective language (the exact T1 write-path fallback).
                FakeAdapter("librivox", "en", searchBooks = listOf(book("Emma", "Jane Austen", "librivox"))),
                FakeAdapter("soundbooks", "uk", searchBooks = listOf(book("Кобзар", "Тарас Шевченко", "soundbooks")))
            )
        )
        // Search reads the CURRENT selection on every call — a pref change
        // re-filters search immediately, no refresh or cache invalidation.
        assertEquals(listOf("Кобзар"), catalog.searchAllSources("об").map { it.title })
        selection.value = setOf("en")
        assertEquals(listOf("Emma"), catalog.searchAllSources("об").map { it.title })
        selection.value = emptySet()
        assertEquals(setOf("Emma", "Кобзар"), catalog.searchAllSources("об").map { it.title }.toSet())
    }

    @Test
    fun `new-arrivals rail and per-source feed rows drop hidden-language books`() = runBlocking {
        val selection = MutableStateFlow(setOf("uk"))
        val catalog = repo(
            selection,
            listOf(
                FakeAdapter("librivox", "en", newBooks = listOf(book("Emma", "Jane Austen", "librivox"))),
                FakeAdapter("soundbooks", "uk", newBooks = listOf(book("Кобзар", "Тарас Шевченко", "soundbooks")))
            )
        )
        catalog.refreshSourceFeeds()

        // The per-source rows: the en source contributes no row at all.
        assertEquals(listOf("soundbooks"), catalog.sourceFeeds.value.map { it.sourceId })
        assertEquals(listOf("Кобзар"), catalog.sourceFeeds.value.single().books.map { it.title })
        // The cross-source «Новинки» rail shows the same filtered world.
        assertEquals(listOf("Кобзар"), catalog.newArrivals.value.map { it.title })

        // Both on: the rail and feed rows return without fetching again.
        selection.value = emptySet()
        catalog.reprojectContentLanguageSurfaces()
        assertEquals(setOf("librivox", "soundbooks"), catalog.sourceFeeds.value.map { it.sourceId }.toSet())
        assertEquals(setOf("Emma", "Кобзар"), catalog.newArrivals.value.map { it.title }.toSet())
    }

    @Test
    fun `the persisted preference store drives the surfaces live`() = runBlocking {
        // The REAL composition chain (T6 #494): the store's flow is injected
        // as SourceCatalog's contentLanguageSelection, so a preference write
        // re-filters the next union refresh — no restart, no extra wiring.
        val store = ContentLanguagePrefs(context)
        store.setLanguages(setOf("en"))
        val catalog = repo(
            store.languages,
            listOf(
                FakeAdapter("librivox", "en", catalogBooks = listOf(book("Emma", "Jane Austen", "librivox"))),
                FakeAdapter("soundbooks", "uk", catalogBooks = listOf(book("Кобзар", "Тарас Шевченко", "soundbooks")))
            )
        )
        catalog.refreshUnifiedCatalog()
        assertEquals(listOf("Emma"), catalog.unifiedCatalog.value.map { it.title })

        // Both on again («Усі») — the store normalizes, the surface follows.
        store.setLanguages(setOf("uk", "en"))
        catalog.refreshUnifiedCatalog()
        assertEquals(setOf("Emma", "Кобзар"), catalog.unifiedCatalog.value.map { it.title }.toSet())
    }

    @Test
    fun `persisted languages agree across discovery after live change and store recreation`() = runBlocking {
        val cards = listOf(
            book("Кобзар", "Тарас Шевченко", "soundbooks", "uk"),
            book("Emma", "Jane Austen", "librivox", "en"),
            book("Faust", "Goethe", "librivox", "de"),
            book("Тінь", "Автор X", "unclaimed")
        )
        val adapters = listOf(
            FakeAdapter("soundbooks", "uk", catalogBooks = cards.take(1), searchBooks = cards.take(1)),
            FakeAdapter("librivox", "", catalogBooks = cards.slice(1..2), searchBooks = cards.slice(1..2)),
            FakeAdapter("unclaimed", "", catalogBooks = cards.takeLast(1), searchBooks = cards.takeLast(1))
        )
        val ukrainian = setOf("Кобзар", "Тінь")
        val bilingual = setOf("Кобзар", "Emma", "Тінь")
        val all = cards.map { it.title }.toSet()
        val initialStore = ContentLanguagePrefs(context)
        initialStore.setLanguages(setOf("uk"))

        suspend fun exercise(store: ContentLanguagePrefs, expected: Set<String>, changeLive: Boolean) = coroutineScope {
            val catalog = repo(store.languages, adapters)
            catalog.refreshUnifiedCatalog()
            val recommendationTitles = MutableStateFlow<Set<String>>(emptySet())
            // Same production Mirror inputs and predicate as MainViewModel's candidate pool.
            val recommendationJob = launch {
                dao.observeRecommendationWorks(store.languages).collect { works ->
                    recommendationTitles.value = recommendationCandidates(works).map { it.title }.toSet()
                }
            }
            try {
                suspend fun assertDiscovery(titles: Set<String>) {
                    withTimeout(5_000) {
                        catalog.unifiedCatalog.first { it.map { card -> card.title }.toSet() == titles }
                        recommendationTitles.first { it == titles }
                    }
                    assertEquals(titles, catalog.searchAllSources("book").map { it.title }.toSet())
                    // ADR-0029 #1826: All Books has its own explicit filter.
                    assertEquals(4, catalog.filteredWorkCount(WorkFacetFilter()).first())
                    assertEquals(1, catalog.filteredWorkCount(WorkFacetFilter(catalogLanguages = setOf("en"))).first())
                    assertEquals(setOf("uk", "en", "de"), catalog.catalogLanguages.first().map { it.code }.toSet())
                }
                assertDiscovery(expected)
                if (changeLive) {
                    store.setLanguages(setOf("uk", "en"))
                    // No refresh or deterministic reprojection seam. Await the live collectors.
                    assertDiscovery(bilingual)
                    val emma = dao.observeCatalogWorks().first().single { it.title == "Emma" }
                    dao.insertTombstone(TombstoneEntity(emma.id))
                    withTimeout(5_000) { recommendationTitles.first { it == bilingual - "Emma" } }
                    dao.deleteTombstone(emma.id)
                    withTimeout(5_000) { recommendationTitles.first { it == bilingual } }
                    assertEquals(setOf("uk", "en"), store.languages.value)
                }
            } finally {
                recommendationJob.cancelAndJoin()
            }
        }

        exercise(initialStore, ukrainian, changeLive = true)
        val reopenedStore = ContentLanguagePrefs(context)
        assertEquals(setOf("uk", "en"), reopenedStore.languages.value)
        exercise(reopenedStore, bilingual, changeLive = false)
        reopenedStore.setLanguages(emptySet())
        exercise(ContentLanguagePrefs(context), all, changeLive = false)
    }

    @Test
    fun `smart collections read the library and ignore the content-language selection`() = runBlocking {
        val selection = MutableStateFlow(setOf("uk"))
        val austen = CollectionList(
            id = "en-classics",
            name = "Jane Austen",
            entries = listOf(CollectionEntry("Jane Austen", "Emma"))
        )
        // #735 / ADR-0041: the collection corpus is the Медіатека, not the
        // ephemeral union, and the Медіатека is not a discovery surface — the
        // content-language preference never hides a book the listener owns.
        own("Emma", "Jane Austen")
        val catalog = repo(
            selection,
            listOf(
                FakeAdapter("librivox", "en", catalogBooks = listOf(book("Emma", "Jane Austen", "librivox"))),
                FakeAdapter("soundbooks", "uk", catalogBooks = listOf(book("Кобзар", "Тарас Шевченко", "soundbooks")))
            ),
            collections = listOf(austen)
        )
        catalog.refreshUnifiedCatalog()
        // Emma is hidden from the union (en under a uk selection) but owned,
        // so her collection still renders her.
        assertTrue(catalog.unifiedCatalog.value.none { it.title == "Emma" })
        assertEquals(listOf("en-classics"), catalog.smartCollections.value.map { it.id })
        assertEquals(listOf("Emma"), catalog.smartCollections.value.single().books.map { it.title })

        selection.value = emptySet()
        catalog.refreshUnifiedCatalog()
        assertEquals(listOf("en-classics"), catalog.smartCollections.value.map { it.id })
        assertEquals(listOf("Emma"), catalog.smartCollections.value.single().books.map { it.title })
    }

    /** #735 — a row the listener actually owns; the collection corpus. */
    private suspend fun own(title: String, author: String) {
        val id = "owned-${title.hashCode()}"
        dao.insertAudiobooks(
            listOf(
                AudiobookEntity(
                    id = id,
                    title = title,
                    author = author,
                    narrator = "",
                    description = "",
                    coverDrawableRes = 0,
                    genre = "",
                    sourceUrl = "https://librivox.example/owned"
                )
            )
        )
        val workId = MergeKey.keyFor(title, author)
        dao.upsertWork(WorkEntity(id = workId, mergeKey = workId, title = title, author = author, addedAt = 0L))
        dao.upsertLibraryEntry(
            id = id,
            workId = workId,
            isFavorite = false,
            createdAt = 0L,
            downloadProgress = 0f
        )
    }
}
