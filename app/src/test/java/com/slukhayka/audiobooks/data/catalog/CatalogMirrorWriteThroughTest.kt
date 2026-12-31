package com.slukhayka.audiobooks.data.catalog

import android.content.Context
import androidx.paging.PagingSource
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.data.db.AudiobookDao
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.LibraryEntryEntity
import com.slukhayka.audiobooks.data.db.TombstoneEntity
import com.slukhayka.audiobooks.data.db.WorkSourceEntity
import com.slukhayka.audiobooks.data.facets.WorkFacetFilter
import com.slukhayka.audiobooks.data.imports.LibraryImport
import com.slukhayka.audiobooks.data.merge.MergeKey
import com.slukhayka.audiobooks.data.source.SourceAdapter
import com.slukhayka.audiobooks.data.source.SourceBook
import com.slukhayka.audiobooks.data.source.SourceBookDetail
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
 * ADR-0041 / #731 — the Catalog Mirror write-through: every enumeration of
 * the union or of a source feed lands its mergeable cards in the local
 * works/editions layer through the merge-on-write door. Tombstoned Works are
 * never resurrected; cards without a Work identity never materialize; a
 * repeated refresh is idempotent; the pass makes no page requests; and the
 * endless feed reads the enumerations without any network.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CatalogMirrorWriteThroughTest {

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
        private val catalogBooks: List<SourceBook>,
        private val newBooks: List<SourceBook> = emptyList()
    ) : SourceAdapter {
        override val contentLanguage: String = "uk"
        override suspend fun search(query: String): List<SourceBook> = emptyList()
        override suspend fun fetchBookPage(url: String): SourceBookDetail =
            SourceBookDetail("", "", url = url, chapters = emptyList())
        override suspend fun fetchNew(limit: Int): List<SourceBook> = newBooks
        override suspend fun fetchCatalog(limit: Int): List<SourceBook> = catalogBooks
    }

    private fun catalog(vararg adapters: SourceAdapter) =
        SourceCatalog(dao, adapters.toList(), LibraryImport(dao, context, adapters.toList()))

    private fun book(
        title: String,
        author: String,
        sourceId: String,
        url: String = "https://$sourceId.example/$title"
    ) = SourceBook(title = title, author = author, url = url, sourceId = sourceId)

    @Test
    fun `catalog write does not capture an unrelated book-only entry`() = runBlocking {
        assertBookOnlyEntryIsNotCaptured(snapshot = false)
    }

    @Test
    fun `catalog snapshot does not capture an unrelated book-only entry`() = runBlocking {
        assertBookOnlyEntryIsNotCaptured(snapshot = true)
    }

    private suspend fun assertBookOnlyEntryIsNotCaptured(snapshot: Boolean) {
        val title = "Collision Title"
        val author = "Collision Author"
        val workId = MergeKey.catalogKeyFor(title, author, null)
        val oldBook = AudiobookEntity(
            id = workId,
            title = "Unrelated local book",
            author = "",
            narrator = "",
            description = "",
            coverDrawableRes = 0,
            genre = "",
            sourceUrl = "file:///local/other",
        )
        val entry = LibraryEntryEntity(id = workId, workId = workId, origin = "EXPLICIT_SAVE", isFavorite = true)
        dao.insertAudiobooks(listOf(oldBook))
        dao.storeLibraryEntry(entry)
        assertNull(dao.getAudiobookById(workId)?.workId)

        val result = runCatching {
            catalog().writeWorkEdition(
                sourceId = "soundbooks",
                title = title,
                author = author,
                narrator = "New reader",
                sourceUrl = "https://soundbooks.example/new",
                language = "uk",
                snapshotMissingIds = if (snapshot) setOf(workId) else null,
            )
        }

        assertNull("the personal book must not resolve to the unrelated catalog Work", dao.getAudiobookById(workId)?.workId)
        assertTrue("the catalog write must report the conflict", result.exceptionOrNull() is IllegalStateException)
        assertEquals(entry, dao.libraryEntryById(workId))
        assertEquals(oldBook.title, dao.getAudiobookById(workId)?.title)
        assertNull(dao.getWorkById(workId))
        assertTrue(dao.getWorkSourcesForWorkSync(workId).isEmpty())
        assertTrue(dao.catalogEditionMetadataForKeys(listOf(workId)).isEmpty())
        assertTrue(dao.workSearchDocuments(listOf(workId)).isEmpty())
    }

    @Test
    fun `confirmed series volume writes preserve four works and repeated sources`() = runBlocking {
        val repository = catalog()
        val series = "Хроніки Корума"
        val titles = listOf("Меч", "Світ", "Доля", "Браслет").map { "$series: $it" }
        val firstWrites = titles.mapIndexed { index, title ->
            repository.writeWorkEdition(
                sourceId = "soundbooks", title = title, author = "Майкл Муркок",
                narrator = "Читець", sourceUrl = "https://soundbooks.example/$index",
                seriesTitle = series, seriesIndex = index + 1, language = "uk"
            )
        }
        assertEquals(4, firstWrites.map { it.work.id }.distinct().size)
        for ((index, title) in titles.withIndex()) {
            val again = repository.writeWorkEdition(
                sourceId = "soundbooks", title = title, author = "Майкл Муркок",
                narrator = "Читець", sourceUrl = "https://soundbooks.example/$index",
                seriesTitle = series, seriesIndex = index + 1, language = "uk"
            )
            assertEquals(firstWrites[index].work.id, again.work.id)
            assertEquals(false, again.workCreated)
            assertEquals(1, dao.getWorkSourcesForWorkSync(again.work.id).size)
        }
    }

    @Test
    fun `a union refresh lands enumerated works in the local mirror`() = runBlocking {
        val repository = catalog(
            FakeAdapter("soundbooks", listOf(book("Кобзар", "Тарас Шевченко", "soundbooks")))
        )

        repository.refreshUnifiedCatalog()

        val work = dao.findWorkByMergeKey(MergeKey.keyFor("Кобзар", "Тарас Шевченко"))
        assertNotNull(work)
        assertEquals("Кобзар", work?.title)
    }

    @Test
    fun `a union refresh lands the card's language in the known set (spec-51 T5)`() = runBlocking {
        // #744 — the «Мови контенту» options read every Edition, not just the
        // Library: a multilingual enumeration must widen the offered set.
        val repository = catalog(
            FakeAdapter(
                "librivox",
                listOf(
                    book(
                        "Die Schatzinsel",
                        "Robert Louis Stevenson",
                        "librivox",
                        "https://archive.org/details/die_schatzinsel_2212_librivox"
                    ).copy(language = "de")
                )
            )
        )

        repository.refreshUnifiedCatalog()

        assertTrue("admitted language reaches the preference options", dao.knownEditionLanguages().contains("de"))
    }

    @Test
    fun `a repeated refresh is idempotent`() = runBlocking {
        val card = book("Кобзар", "Тарас Шевченко", "soundbooks")
        val repository = catalog(FakeAdapter("soundbooks", listOf(card)))

        repository.refreshUnifiedCatalog()
        repository.refreshUnifiedCatalog()

        val workId = MergeKey.keyFor("Кобзар", "Тарас Шевченко")
        assertEquals(1, dao.observeWorks().first().count { it.id == workId })
        assertEquals(1, dao.getWorkSourcesForWorkSync(workId).size)
    }

    @Test
    fun `a source feed refresh lands its works in the local mirror`() = runBlocking {
        val repository = catalog(
            FakeAdapter(
                "sluhayua",
                emptyList(),
                newBooks = listOf(book("Сад", "Ольга Слоньовська", "sluhayua"))
            )
        )

        repository.refreshSourceFeeds()

        assertNotNull(dao.findWorkByMergeKey(MergeKey.keyFor("Сад", "Ольга Слоньовська")))
    }

    @Test
    fun `a tombstoned work is never resurrected by enumeration`() = runBlocking {
        val repository = catalog(
            FakeAdapter("soundbooks", listOf(book("Кобзар", "Тарас Шевченко", "soundbooks"))),
            FakeAdapter(
                "lihtar",
                listOf(book("Кобзар", "Тарас Шевченко", "lihtar", "https://lihtar.example/kobzar"))
            )
        )
        repository.writeWorkEdition(
            sourceId = "soundbooks",
            title = "Кобзар",
            author = "Тарас Шевченко",
            narrator = "",
            sourceUrl = "https://soundbooks.example/Кобзар"
        )
        val workId = MergeKey.keyFor("Кобзар", "Тарас Шевченко")
        dao.insertTombstone(TombstoneEntity(bookId = workId))
        val sourcesBefore = dao.getWorkSourcesForWorkSync(workId).size

        repository.refreshUnifiedCatalog()

        assertEquals(sourcesBefore, dao.getWorkSourcesForWorkSync(workId).size)
        assertTrue(dao.getWorkSourcesForWorkSync(workId).none { it.sourceId == "lihtar" })
    }

    @Test
    fun `cards without a work identity never materialize`() = runBlocking {
        val repository = catalog(
            FakeAdapter(
                "sluhay",
                listOf(SourceBook(title = "Без автора", author = "", url = "https://sluhay.com/x", sourceId = "sluhay"))
            )
        )

        repository.refreshUnifiedCatalog()

        assertTrue(dao.observeWorks().first().isEmpty())
    }

    @Test
    fun `a failing enumeration leaves no partial rows`() = runBlocking {
        val repository = catalog(
            object : FakeAdapter("soundbooks", emptyList()) {
                override suspend fun fetchCatalog(limit: Int): List<SourceBook> =
                    throw RuntimeException("boom")
            }
        )

        val union = repository.refreshUnifiedCatalog()

        assertTrue(union.isEmpty())
        assertTrue(dao.observeWorks().first().isEmpty())
    }

    @Test
    fun `the write-through adds no page fetches beyond the enumeration`() = runBlocking {
        var catalogCalls = 0
        var pageCalls = 0
        val adapter = object : FakeAdapter("soundbooks", emptyList()) {
            override suspend fun fetchCatalog(limit: Int): List<SourceBook> {
                catalogCalls++
                return listOf(book("Кобзар", "Тарас Шевченко", "soundbooks"))
            }

            override suspend fun fetchBookPage(url: String): SourceBookDetail {
                pageCalls++
                return SourceBookDetail("", "", url = url, chapters = emptyList())
            }
        }

        catalog(adapter).refreshUnifiedCatalog()

        assertEquals(1, catalogCalls)
        assertEquals(0, pageCalls)
    }

    @Test
    fun `the endless feed reads enumerated works without network`() = runBlocking {
        val repository = catalog(
            FakeAdapter("soundbooks", listOf(book("Кобзар", "Тарас Шевченко", "soundbooks")))
        )

        repository.refreshUnifiedCatalog()

        val page = repository.pagedWorkFeedRecent(WorkFacetFilter()).load(
            PagingSource.LoadParams.Refresh<Int>(
                key = null,
                loadSize = 30,
                placeholdersEnabled = false
            )
        )
        val rows = (page as PagingSource.LoadResult.Page).data
        assertEquals(listOf("Кобзар"), rows.map { it.title })
    }

    @Test
    fun `a snapshot only fills missing carrier details and preserves the proven edition`() = runBlocking {
        val repository = catalog()
        val page = "https://sound-books.net/fiction/1-book.html"
        val cover = "https://sound-books.net/cover.jpg"
        val work = repository.writeWorkEdition(
            sourceId = "soundbooks", title = "Крила", author = "Ліна Костенко",
            narrator = "Читець", sourceUrl = page, language = "uk",
            coverImageUrl = cover, durationSeconds = 123L
        ).work
        val before = dao.getWorkSourcesForWorkSync(work.id).single()
        assertNotNull(before.editionId)
        dao.upsertWorkSource(before.copy(addedAt = 1234L))
        val rows = sequenceOf("soundbooks\t$page\tuk\t0\tКрила\tЛіна Костенко")
        repository.importSnapshot(rows, 0) {}
        val after = dao.getWorkSourcesForWorkSync(work.id).single()
        assertEquals(cover, after.coverImageUrl)
        assertEquals(123L, after.durationSeconds)
        assertEquals(before.editionId, after.editionId)
        assertEquals(1234L, after.addedAt)
    }

    @Test
    fun `pending remote import resumes before the next daily update check`() {
        val checked = 100_000_000L
        assertTrue(CatalogSnapshot.shouldCheckForUpdate(checked + 1, checked, installed = 10, pending = 11))
        assertEquals(false, CatalogSnapshot.shouldCheckForUpdate(checked + 1, checked, installed = 11, pending = 0))
        assertTrue(CatalogSnapshot.shouldCheckForUpdate(checked + 86_400_000L, checked, installed = 11, pending = 0))
    }

    @Test
    fun `a rejected existing work rolls back the batch and retries from the last checkpoint`() = runBlocking {
        val failing = object : AudiobookDao by dao {
            override suspend fun safeUpsertWorkSource(workSource: WorkSourceEntity) = false
        }
        fun repository(target: AudiobookDao) = SourceCatalog(
            target, emptyList(), LibraryImport(target, context, emptyList()),
            writeBatchRunner = { block -> db.withTransaction { block() } }
        )
        val healthy = repository(dao)
        val first = "librivox\thttps://archive.org/details/one\ten\t100\tOne\tAuthor"
        val second = "librivox\thttps://archive.org/details/two\ten\t123\tTwo\tAuthor"
        healthy.importSnapshot(sequenceOf(second), 0) {}
        var checkpoint = 0
        val rows = sequenceOf(first, second)
        val failure = runCatching {
            repository(failing).importSnapshot(rows, checkpoint) { checkpoint = it }
        }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertEquals(0, checkpoint)
        assertEquals(1, dao.countWorkSources())
        healthy.importSnapshot(rows, checkpoint) { checkpoint = it }
        assertEquals(2, checkpoint)
        assertEquals(2, dao.countWorkSources())
        assertEquals(2, dao.workSearchRowCount())
    }

    @Test
    fun `catalogue resumes at a committed row and preserves alternative sources`() = runBlocking {
        val repository = catalog()
        val rows = sequenceOf("librivox\thttps://archive.org/details/a\ten\t100\tOne\tAuthor", "librivox\thttps://archive.org/details/b\ten\t123\tTwo\tAuthor")
        var checkpoint = 0
        repository.importSnapshot(rows, 1) { checkpoint = it }
        assertEquals(2, checkpoint)
        assertEquals(1, dao.countWorks())
        repository.importSnapshot(rows, 0) {}
        repository.importSnapshot(rows, 0) {}
        assertEquals(2, dao.countWorks())
        assertEquals(2, dao.workSearchRowCount())
        assertEquals(2, dao.countWorkSources())
        val key = MergeKey.keyFor("Two", "Author")
        assertEquals("https://archive.org/details/b", dao.getWorkSourcesForWorkSync(key).single().sourceUrl)
    }

    @Test
    fun `a full first source cannot displace the next sources search and genre links`() = runBlocking {
        val first = object : FakeAdapter("soundbooks", emptyList()) {
            override suspend fun search(query: String) = (1..21).map { book("Book $it", "Author", sourceId) }
        }
        val second = object : FakeAdapter("lihtar", emptyList()) {
            override suspend fun search(query: String) = listOf(book("Book 1", "Author", sourceId))
            override suspend fun fetchGenrePage(genrePath: String, cursor: String?, limit: Int) =
                com.slukhayka.audiobooks.data.source.GenrePage(listOf(book("Novel", "Author", sourceId)))
        }
        val repository = catalog(first, second)
        repository.searchAllSources("Book")
        assertEquals(2, dao.getWorkSourcesForWorkSync(MergeKey.keyFor("Book 1", "Author")).size)
        repository.collectiveGenreBlockFetch("lihtar", "/genre/")
        assertNotNull(dao.findWorkByMergeKey(MergeKey.keyFor("Novel", "Author")))
    }

    @Test
    fun `bundled catalogue has over ten thousand searchable works with source pages`() = runBlocking {
        val repository = SourceCatalog(dao, emptyList(), LibraryImport(dao, context, emptyList()),
            writeBatchRunner = { block -> db.withTransaction { block() } })
        val file = generateSequence(java.io.File(System.getProperty("user.dir"))) { it.parentFile }
            .map { java.io.File(it, "app/src/main/assets/catalog-v1.tsv") }.first { it.isFile }
        var committed = 0
        val text = file.readText()
        assertTrue(runCatching { CatalogSnapshot.parse(text.replaceFirst("Monte Cristo", "Tampered")) }.isFailure)
        val snapshot = CatalogSnapshot.parse(text)
        val digest = snapshot.prefixDigest(25)
        assertEquals(25, snapshot.unchangedPrefix(25, digest))
        assertEquals(0, snapshot.unchangedPrefix(26, digest))
        assertEquals(0, snapshot.unchangedPrefix(snapshot.rows.size + 1, digest))
        val books = snapshot.rows.map { CatalogSnapshot.book(it) }
        assertEquals(books.map { it.language }.distinct(), snapshot.languages())
        val ukrainian = books.filter { it.language == "uk" }
        val works = ukrainian.map { MergeKey.keyFor(it.title, it.author) }.toSet()
        println("Ukrainian links=" + ukrainian.size + " keys=" + works.size)
        assertTrue(ukrainian.size > 10000)
        assertTrue(works.size > 7000)
        repository.importSnapshot(snapshot.rows.asSequence(), 0) { committed = it }
        val visible = dao.observeCatalogWorkCount().first()
        println("Imported $committed links, $visible visible works, " + dao.workSearchRowCount() + " indexed")
        val languages = dao.observeCatalogLanguages().first()
        val ukCount = languages.single { it.code == "uk" }.workCount
        println("Ukrainian in language filter=" + ukCount)
        assertTrue(ukCount > 7000)
        assertTrue(languages.none { it.code == "ru" })
        assertTrue(visible > 10000)
        assertEquals(visible, dao.workSearchRowCount())
        assertEquals(committed, dao.countWorkSources())
        assertTrue(repository.searchAllSources("Monte Cristo").any { it.title == "Count of Monte Cristo" })
    }

    @Test
    fun `search genre cannot recreate a deleted Work from its key`() = runBlocking {
        val key = MergeKey.keyFor("Кобзар", "Тарас Шевченко")
        dao.insertTombstone(TombstoneEntity(bookId = key))
        val adapter = object : FakeAdapter("soundbooks", emptyList()) {
            override suspend fun search(query: String) = listOf(
                book("Кобзар", "Тарас Шевченко", sourceId).copy(genre = "Поезія"),
                book("Кобзар інший", "Автор", sourceId).copy(genre = "Поезія")
            )
        }
        catalog(adapter).searchAllSources("Кобзар")
        assertEquals(null, dao.findWorkByMergeKey(key))
        assertNotNull(dao.findWorkByMergeKey(MergeKey.keyFor("Кобзар інший", "Автор")))
    }

    @Test
    fun `a failed live source write stops before edition enrichment`() = runBlocking {
        catalog().writeWorkEdition("soundbooks", "Кобзар", "Тарас Шевченко", "", "https://sound-books.net/1")
        val failing = object : AudiobookDao by dao {
            override suspend fun safeUpsertWorkSource(workSource: WorkSourceEntity) = false
        }
        val repository = SourceCatalog(failing, emptyList(), LibraryImport(failing, context, emptyList()))
        val failure = runCatching {
            repository.writeWorkEdition("lihtar", "Кобзар", "Тарас Шевченко", "Голос", "https://lihtar/2", language = "uk")
        }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertTrue(dao.observeEditions().first().isEmpty())
    }
}
