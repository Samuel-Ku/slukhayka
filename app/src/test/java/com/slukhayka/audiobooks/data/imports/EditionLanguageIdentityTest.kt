package com.slukhayka.audiobooks.data.imports

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.data.db.AudiobookDao
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.source.SourceAdapter
import com.slukhayka.audiobooks.data.source.SourceBook
import com.slukhayka.audiobooks.data.source.SourceBookDetail
import com.slukhayka.audiobooks.data.source.SourceChapter
import com.slukhayka.audiobooks.data.search.repairWorkSearchIndex
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Spec-45 T1 (#489) — the content-language facet write-through.
 *
 * The Edition id formula carries the language (ADR-0010 + #405), so an en and
 * a uk rendition of the SAME Work must land as two Editions of one Work (never
 * merged, never duplicated). Books imported before the facet existed carried
 * ""-language ids; a re-import must still resolve to that card (legacy lookup),
 * not fork a duplicate.
 */
@RunWith(RobolectricTestRunner::class)
// sdk 36 matches the other Room tests; API 36 requires the JDK 21 toolchain
// (CONTRIBUTING.md — run via scripts/test-changed.sh or SLUKHAYKA_JAVA_HOME).
@Config(sdk = [36], application = android.app.Application::class)
class EditionLanguageIdentityTest {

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

    /** A 4read-shaped adapter; [contentLanguage] is the source's declared language. */
    private fun adapter(contentLanguage: String): SourceAdapter = object : SourceAdapter {
        override val sourceId: String = "4read"
        override val contentLanguage: String = contentLanguage
        override suspend fun search(query: String): List<SourceBook> = emptyList()
        override suspend fun fetchBookPage(url: String): SourceBookDetail =
            throw IllegalStateException("not used in this test")
        override suspend fun fetchNew(limit: Int): List<SourceBook> = emptyList()
    }

    private fun detail(
        title: String = "Пані Боварі",
        author: String = "Гюстав Флобер",
        narrator: String = "Іван Франко",
        url: String,
        language: String = ""
    ) = SourceBookDetail(
        title = title,
        author = author,
        narrator = narrator,
        url = url,
        language = language,
        coverImageUrl = "https://4read.org/uploads/$title.jpg",
        chapters = listOf(SourceChapter("Розділ 1", "$url/ch1.mp3"))
    )

    private fun importsFor(contentLanguage: String) = LibraryImport(dao, context, listOf(adapter(contentLanguage)))

    @Test
    fun confirmedSeriesVolumesUseTheSameIdentityInCatalogAndImport() = runBlocking {
        val imports = importsFor("uk")
        val catalog = com.slukhayka.audiobooks.data.catalog.SourceCatalog(dao, emptyList(), imports)
        val series = "Хроніки Корума"
        val books = listOf("Меч", "Світ", "Доля", "Браслет").mapIndexed { index, volume ->
            val page = detail(title = "$series: $volume", author = "Майкл Муркок",
                narrator = "Голос", url = "https://4read.org/corum-$index").copy(
                series = com.slukhayka.audiobooks.data.source.SeriesRef(series, index + 1)
            )
            val card = catalog.writeWorkEdition("4read", page.title, page.author, page.narrator,
                page.url, seriesTitle = series, seriesIndex = index + 1, language = "uk")
            imports.importBookFromSource("4read", page).also { book ->
                assertEquals(card.work.id, book.workId)
                assertEquals(card.work.mergeKey, book.mergeKey)
                assertEquals(book.id, imports.importBookFromSource("4read", page).id)
            }
        }
        assertEquals(4, books.map { it.workId }.distinct().size)
        assertEquals(4, books.map { dao.getEditionForWork(it.id)!!.id }.distinct().size)
    }

    @Test
    fun legacyKnownVolumeRepairPreservesEditionListeningStateAndUnidentifiedClaims() = runBlocking {
        val imports = importsFor("uk")
        val series = "Сторожі"
        val page = detail(title = "$series: Світанок", author = "Автор",
            narrator = "Голос", url = "https://4read.org/dawn")
        val original = imports.importBookFromSource("4read", page)
        val legacy = dao.getWorkById(original.workId!!)!!
        dao.upsertWork(legacy.copy(seriesTitle = series))
        val known = com.slukhayka.audiobooks.data.db.WorkSourceEntity(
            "legacy-known", legacy.id, "4read", page.url
        )
        val unidentified = known.copy(id = "legacy-unidentified", sourceUrl = "https://4read.org/lost-title")
        dao.safeUpsertWorkSource(known)
        dao.safeUpsertWorkSource(unidentified)
        val edition = dao.getEditionForWork(original.id)!!
        val chapters = dao.getChaptersListForBook(original.id)
        val tracks = dao.getTracksForBookSync(original.id)
        val entry = dao.libraryEntryById(original.id)!!
        val progress = com.slukhayka.audiobooks.data.db.PlaybackProgressEntity(
            edition.id, original.id, 0, 123L, 99L
        )
        val bookmark = com.slukhayka.audiobooks.data.db.BookmarkEntity(
            456L, original.id, edition.id, 0, "Розділ 1", 100L, "Нотатка", 88L
        )
        dao.savePlaybackProgress(progress)
        dao.insertBookmark(bookmark)
        var after = ""
        do {
            val ids = dao.repairWorkSearchPage(after, 100)
            after = ids.lastOrNull() ?: after
        } while (ids.isNotEmpty())
        val key = com.slukhayka.audiobooks.data.merge.MergeKey.catalogKeyFor(page.title, page.author, series)
        assertEquals(key, dao.getAudiobookById(original.id)!!.workId)
        assertEquals(entry.copy(workId = key), dao.libraryEntryById(original.id))
        assertEquals(edition, dao.getEditionForWork(original.id))
        assertEquals(chapters, dao.getChaptersListForBook(original.id))
        assertEquals(tracks, dao.getTracksForBookSync(original.id))
        assertEquals(progress, dao.getPlaybackProgressSync(original.id))
        assertEquals(bookmark, dao.getBookmarkById(bookmark.id))
        assertEquals(listOf(unidentified), dao.getWorkSourcesForWorkSync(legacy.id))
        assertEquals(listOf(page.url), dao.getWorkSourcesForWorkSync(key).map { it.sourceUrl })
        val reimported = imports.importBookFromSource("4read", page.copy(
            series = com.slukhayka.audiobooks.data.source.SeriesRef(series, 1)
        ))
        assertEquals(original.id, reimported.id)
        assertEquals(edition.id, dao.getEditionForWork(reimported.id)!!.id)
        assertEquals(progress, dao.getPlaybackProgressSync(original.id))
        assertEquals(bookmark, dao.getBookmarkById(bookmark.id))
        val catalog = com.slukhayka.audiobooks.data.catalog.SourceCatalog(dao, emptyList(), imports)
        val observed = catalog.writeWorkEdition("4read", "$series: Ніч", "Автор", "Голос",
            unidentified.sourceUrl, seriesTitle = series, seriesIndex = 2, language = "uk")
        assertEquals(listOf(unidentified.sourceUrl), dao.getWorkSourcesForWorkSync(observed.work.id).map { it.sourceUrl })
        assertEquals(emptyList<com.slukhayka.audiobooks.data.db.WorkSourceEntity>(), dao.getWorkSourcesForWorkSync(legacy.id))
        assertEquals(progress, dao.getPlaybackProgressSync(original.id))
        assertEquals(bookmark, dao.getBookmarkById(bookmark.id))
    }

    @Test
    fun repairSplitsTwoSavedVolumesWithoutChangingEitherEditionOrListeningState() = runBlocking {
        val imports = importsFor("uk")
        val series = "Сторожі"
        val pages = listOf("Світанок", "Сутінки").mapIndexed { index, volume ->
            // Legacy imports had full saved titles but no series claim. Different
            // voices let both Editions survive the old, fused Work identity.
            detail(title = "$series: $volume", author = "Автор", narrator = "Голос $index",
                url = "https://4read.org/saved-volume-$index")
        }
        val saved = pages.map { imports.importBookFromSource("4read", it) }
        val legacyId = saved.first().workId!!
        assertEquals(1, saved.map { it.workId }.distinct().size)
        assertEquals(2, saved.map { it.id }.distinct().size)
        val legacy = dao.getWorkById(legacyId)!!
        dao.upsertWork(legacy.copy(seriesTitle = series))
        val editions = saved.map { dao.getEditionForWork(it.id)!! }
        assertEquals(2, editions.map { it.id }.distinct().size)
        val entries = saved.map { dao.libraryEntryById(it.id)!! }
        val chapters = saved.map { dao.getChaptersListForBook(it.id) }
        val tracks = saved.map { dao.getTracksForBookSync(it.id) }
        val progress = saved.mapIndexed { index, book ->
            com.slukhayka.audiobooks.data.db.PlaybackProgressEntity(
                editionId = editions[index].id, bookId = book.id,
                currentChapterIndex = 0, currentPositionSeconds = 120L + index * 30L,
                lastListenedAt = 90L + index, lastPausedAtEpochMs = 80L + index,
                preferredSpeed = 1.25f + index * 0.25f
            ).also { dao.savePlaybackProgress(it) }
        }
        val bookmarks = saved.mapIndexed { index, book ->
            com.slukhayka.audiobooks.data.db.BookmarkEntity(
                id = 2000L + index, bookId = book.id, editionId = editions[index].id,
                chapterIndex = 0, chapterTitle = "Розділ 1", timestampSeconds = 60L + index,
                note = "Том $index", createdAt = 70L + index
            ).also { dao.insertBookmark(it) }
        }
        pages.forEachIndexed { index, page ->
            dao.safeUpsertWorkSource(com.slukhayka.audiobooks.data.db.WorkSourceEntity(
                id = "legacy-volume-$index", workId = legacyId, sourceId = "4read", sourceUrl = page.url
            ))
        }
        val keys = pages.map {
            com.slukhayka.audiobooks.data.merge.MergeKey.catalogKeyFor(it.title, it.author, series)
        }
        assertEquals(2, keys.distinct().size)
        suspend fun assertPreserved() {
            for (index in saved.indices) {
                val book = saved[index]
                assertEquals(keys[index], dao.getAudiobookById(book.id)!!.workId)
                assertEquals(pages[index].title, dao.getWorkById(keys[index])!!.title)
                assertEquals(listOf(book.id), dao.narrationsForWork(keys[index]).map { it.id })
                assertEquals(entries[index].copy(workId = keys[index]), dao.libraryEntryById(book.id))
                assertEquals(editions[index], dao.getEditionForWork(book.id))
                assertEquals(chapters[index], dao.getChaptersListForBook(book.id))
                assertEquals(tracks[index], dao.getTracksForBookSync(book.id))
                assertEquals(progress[index], dao.getPlaybackProgressSync(book.id))
                assertEquals(bookmarks[index], dao.getBookmarkById(bookmarks[index].id))
                assertEquals(listOf(pages[index].url), dao.getWorkSourcesForWorkSync(keys[index]).map { it.sourceUrl })
            }
            assertEquals(emptyList<com.slukhayka.audiobooks.data.db.WorkSourceEntity>(), dao.getWorkSourcesForWorkSync(legacyId))
            assertEquals(emptyList<com.slukhayka.audiobooks.data.db.AudiobookEntity>(), dao.narrationsForWork(legacyId))
        }
        repeat(2) {
            var version = 0
            dao.repairWorkSearchIndex(0) { version = it }
            assertEquals(com.slukhayka.audiobooks.data.search.WORK_SEARCH_PROJECTION_VERSION, version)
            assertPreserved()
        }
    }

    @Test
    fun sameWorkDifferentLanguagesAreTwoEditionsOfOneWork() = runBlocking {
        val imports = importsFor(contentLanguage = "uk")

        // The uk rendition: the source declares "uk", the detail claims none.
        val ukBook = imports.importBookFromSource("4read", detail(url = "https://4read.org/bovari-uk"))
        // The en rendition of the SAME work: the detail's per-book claim wins
        // over the source's "uk". Same narrator on purpose — only the language
        // may split the Editions.
        val enBook = imports.importBookFromSource(
            "4read",
            detail(url = "https://4read.org/bovari-en", language = "en")
        )

        // One Work, two rendition cards.
        assertEquals(ukBook.workId, enBook.workId)
        assertNotEquals(ukBook.id, enBook.id)

        // Each rendition carried its language into the Edition row.
        val ukEdition = dao.getEditionForWork(ukBook.id)
        val enEdition = dao.getEditionForWork(enBook.id)
        assertNotNull(ukEdition)
        assertNotNull(enEdition)
        assertEquals("uk", ukEdition!!.language)
        assertEquals("en", enEdition!!.language)
        assertNotEquals(ukEdition.id, enEdition.id)
    }

    @Test
    fun reimportMergesIntoSameLanguageScopedCard() = runBlocking {
        val imports = importsFor(contentLanguage = "uk")
        val first = imports.importBookFromSource("4read", detail(url = "https://4read.org/bovari-uk"))
        val second = imports.importBookFromSource("4read", detail(url = "https://4read.org/bovari-uk"))

        assertEquals(first.id, second.id)
        assertEquals("uk", dao.getEditionForWork(first.id)!!.language)
        // One Edition, one Source — no fork.
        assertEquals(1, dao.getSourcesForBookSync(first.id).size)
    }

    @Test
    fun legacyBlankLanguageBookStillMergesAfterLanguageWriteThrough() = runBlocking {
        // A book imported BEFORE #489: its adapter declared no language, so its
        // Edition id and row carry "".
        val legacyImports = importsFor(contentLanguage = "")
        val legacy = legacyImports.importBookFromSource("4read", detail(url = "https://4read.org/bovari-uk"))
        assertNull(dao.getEditionForWork(legacy.id)!!.language.orEmpty().takeIf { it.isNotBlank() })

        // The same narration re-imported NOW (the adapter declares "uk"): the
        // language-scoped lookup misses, the legacy "" lookup must hit — the
        // card merges instead of forking a duplicate.
        val nowImports = importsFor(contentLanguage = "uk")
        val reimported = nowImports.importBookFromSource("4read", detail(url = "https://4read.org/bovari-uk"))

        assertEquals(legacy.id, reimported.id)
        assertEquals("", dao.getEditionForWork(reimported.id)!!.language)
        assertEquals(1, dao.getSourcesForBookSync(reimported.id).size)
    }
}