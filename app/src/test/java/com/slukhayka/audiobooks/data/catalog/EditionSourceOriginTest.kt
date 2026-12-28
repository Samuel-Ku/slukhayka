package com.slukhayka.audiobooks.data.catalog

import android.content.Context
import com.slukhayka.audiobooks.data.imports.EditionSourceWriter
import com.slukhayka.audiobooks.data.db.SourceEntity
import com.slukhayka.audiobooks.data.db.EditionEntity
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.data.db.AudiobookDao
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.imports.LibraryImport
import com.slukhayka.audiobooks.data.metadata.SourceContentAssessment
import com.slukhayka.audiobooks.data.metadata.SourceContentAssessmentLookup
import com.slukhayka.audiobooks.data.metadata.SourceContentConfidence
import com.slukhayka.audiobooks.data.metadata.SourceContentFinding
import com.slukhayka.audiobooks.data.source.SourceAdapter
import com.slukhayka.audiobooks.data.source.SourceBook
import com.slukhayka.audiobooks.data.source.SourceBookDetail
import com.slukhayka.audiobooks.data.source.SourceChapter
import com.slukhayka.audiobooks.data.source.streamOnlyFor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #1283 — preparing a chapter-less Edition stores the origin of its OWN
 * Source. When a listener opens such an Edition, the allowed Source adapter
 * fetches its page and the prepared Chapter / SourceTrack rows keep that
 * page's provenance. The regression goes through the callers' own interface
 * ([SourceCatalog.getPlayableChapters]) and checks the actually stored rows:
 * a foreign page must never be filed under the literal `4read`, a foreign
 * refusal must not hide the own-source tracks, the own source's refusal keeps
 * the existing contract, and a refused write leaves no partial links.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class EditionSourceOriginTest {

    private lateinit var context: Context
    private lateinit var db: AudiobookDatabase
    private lateinit var dao: AudiobookDao
    private lateinit var refusal: MutableStateFlow<Set<String>>

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AudiobookDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.audiobookDao()
        refusal = MutableStateFlow(emptySet())
    }

    @After
    fun tearDown() {
        db.close()
    }

    private class FakeSourceAdapter(
        override val sourceId: String,
        private val detail: SourceBookDetail
    ) : SourceAdapter {
        var fetchCalls = 0
        override suspend fun search(query: String): List<SourceBook> = emptyList()
        override suspend fun fetchBookPage(url: String): SourceBookDetail {
            fetchCalls++
            return detail
        }
        override suspend fun fetchNew(limit: Int): List<SourceBook> = emptyList()
    }

    private val normalRunner: suspend (suspend () -> Unit) -> Unit =
        { block -> db.withTransaction { block() } }

    private fun imports(vararg adapters: SourceAdapter) =
        LibraryImport(dao, context, adapters.toList(), writeBatchRunner = normalRunner)

    private fun catalog(
        adapters: List<SourceAdapter>,
        imports: LibraryImport,
        runner: suspend (suspend () -> Unit) -> Unit = normalRunner
    ) = SourceCatalog(
        dao = dao,
        sourceAdapters = adapters,
        libraryImport = imports,
        writeBatchRunner = runner,
        sourceAudioRefusal = refusal
    )

    private fun detail(url: String, vararg streamUrls: String) = SourceBookDetail(
        title = "Кобзар",
        author = "Тарас Шевченко",
        url = url,
        chapters = streamUrls.mapIndexed { index, stream ->
            SourceChapter("Розділ ${index + 1}", stream, (index + 1) * 100L)
        },
        totalDurationSeconds = streamUrls.size * 100L,
        language = "uk"
    )

    /**
     * A page of the SAME narration (matching narrator + language) so an
     * explicit re-import merges into the already-stored Edition card.
     */
    private fun mergeDetail(url: String, vararg streamUrls: String) = SourceBookDetail(
        title = "Кобзар",
        author = "Тарас Шевченко",
        narrator = "Спільний диктор",
        url = url,
        chapters = streamUrls.mapIndexed { index, stream ->
            SourceChapter("Розділ ${index + 1}", stream, (index + 1) * 100L)
        },
        totalDurationSeconds = streamUrls.size * 100L,
        language = "uk"
    )

    private suspend fun seedChapterlessBook(bookId: String, sourceUrl: String) {
        dao.insertAudiobooks(
            listOf(
                AudiobookEntity(
                    id = bookId,
                    title = "Кобзар",
                    author = "Тарас Шевченко",
                    narrator = "",
                    description = "",
                    coverDrawableRes = 0,
                    sourceUrl = sourceUrl,
                    genre = ""
                )
            )
        )
    }

    @Test
    fun `resolved import links only the carrier whose page supplied the rendition`() = runBlocking {
        val page = "https://sound-books.net/kobzar.html"
        val adapter = FakeSourceAdapter("soundbooks", mergeDetail(page, "https://audio.test/1.mp3"))
        val cat = catalog(listOf(adapter), imports(adapter))
        val work = cat.writeWorkEdition("soundbooks", "Кобзар", "Тарас Шевченко", "", page).work
        cat.writeWorkEdition("other", "Кобзар", "Тарас Шевченко", "", "https://other.test/kobzar")
        val book = imports(adapter).importBookFromSource(
            "soundbooks", mergeDetail(page, "https://audio.test/1.mp3"), writeBackProfile = false
        )
        val edition = dao.getEditionForWork(book.id)!!
        val claims = dao.getWorkSourcesForWorkSync(work.id).associateBy { it.sourceId }
        assertEquals(edition.id, claims.getValue("soundbooks").editionId)
        assertEquals("Спільний диктор", dao.getEditionById(claims.getValue("soundbooks").editionId!!)!!.narrator)
        assertNull(claims.getValue("other").editionId)
    }

    @Test
    fun `confirmed mismatch removes playback and stored fallback only for its own Edition`() = runBlocking {
        val page = "https://sound-books.net/kobzar.html"
        val adapter = FakeSourceAdapter("soundbooks", detail(page, "https://arch.sound-books.net/1.mp3"))
        var finding: SourceContentAssessment? = null
        val cat = SourceCatalog(
            dao, listOf(adapter), imports(adapter), writeBatchRunner = normalRunner,
            contentAssessments = SourceContentAssessmentLookup { _, _ -> finding }
        )
        val book = "reviewed-book"
        seedChapterlessBook(book, page)
        assertTrue(cat.getPlayableChapters(book).single().track != null)
        val edition = requireNotNull(dao.getEditionForWork(book)).id
        val mismatch = SourceContentAssessment(
            "soundbooks", edition, SourceContentFinding.WRONG_WORK,
            SourceContentConfidence.CONFIRMED, 1000L, "Different recording verified"
        )
        for (unrelated in listOf(
            mismatch.copy(sourceId = "4read"), mismatch.copy(editionId = "other"),
            mismatch.copy(confidence = SourceContentConfidence.SUSPECTED)
        )) {
            finding = unrelated
            assertTrue(cat.getPlayableChapters(book).single().track != null)
            assertTrue(cat.storedEditionSources(book).single().single().track != null)
        }
        for (reason in listOf(SourceContentFinding.WRONG_WORK, SourceContentFinding.ADVERTISEMENT)) {
            finding = mismatch.copy(finding = reason)
            assertNull(cat.getPlayableChapters(book).single().track)
            assertTrue(cat.storedEditionSources(book).isEmpty())
        }
        val primary = dao.getSourcesForBookSync(book).single()
        val alternate = primary.copy(id = "another-upload", url = "https://sound-books.net/alternate.html")
        dao.insertSources(listOf(alternate))
        val track = dao.getTracksForSourceSync(primary.id).single().copy(
            id = "another-track", sourceId = alternate.id, url = "https://arch.sound-books.net/alternate.mp3"
        )
        dao.insertTracks(listOf(track))
        assertEquals(track.id, cat.getPlayableChapters(book).single().track?.id)
        assertEquals(track.id, cat.storedEditionSources(book).single().single().track?.id)
        finding = mismatch.copy(sourceId = alternate.id)
        assertEquals(primary.id, cat.getPlayableChapters(book).single().track?.sourceId)
        assertEquals(primary.id, cat.storedEditionSources(book).single().single().track?.sourceId)
        finding = mismatch.copy(finding = SourceContentFinding.FULL_TEXT, checkedAtMillis = 2000L)
        assertTrue(cat.getPlayableChapters(book).single().track != null)
        assertEquals(1, adapter.fetchCalls)
    }

    @Test
    fun `a prepared Edition's Source keeps the page's own type`() = runBlocking {
        val adapter = FakeSourceAdapter(
            "soundbooks",
            detail(
                "https://sound-books.net/kobzar.html",
                "https://arch.sound-books.net/kobzar/1.mp3",
                "https://arch.sound-books.net/kobzar/2.mp3"
            )
        )
        val cat = catalog(listOf(adapter), imports(adapter))
        seedChapterlessBook("book-soundbooks", "https://sound-books.net/kobzar.html")

        val playable = cat.getPlayableChapters("book-soundbooks")

        val source = dao.getSourcesForBookSync("book-soundbooks").single()
        assertEquals("the Source type is the page's adapter, never the 4read literal", "soundbooks", source.type)
        assertEquals("soundbooks-${source.editionId}", source.id)
        assertEquals("https://sound-books.net/kobzar.html", source.url)
        assertEquals(streamOnlyFor("soundbooks"), source.streamOnly)
        assertEquals(2, playable.size)
        playable.forEachIndexed { index, pair ->
            assertEquals("soundbooks", pair.sourceId)
            assertEquals(source.id, pair.track?.sourceId)
            assertEquals("https://arch.sound-books.net/kobzar/${index + 1}.mp3", pair.track?.url)
        }
        // The prepared Edition is opened through the same stored-sources read.
        val stored = cat.storedEditionSources("book-soundbooks").single()
        assertEquals(playable.map { it.chapter.id }, stored.map { it.chapter.id })
        assertEquals(playable.map { it.track?.url }, stored.map { it.track?.url })
        // The logical Chapter rows are the Edition's, materialized once.
        assertEquals(2, dao.getChaptersListForBook("book-soundbooks").size)
    }

    @Test
    fun `a second Source's page gets its own identity too`() = runBlocking {
        val adapter = FakeSourceAdapter(
            "lihtar",
            detail(
                "https://lihtar.in.ua/book/kobzar",
                "https://lihtar.in.ua/audio/1.mp3"
            )
        )
        val cat = catalog(listOf(adapter), imports(adapter))
        seedChapterlessBook("book-lihtar", "https://lihtar.in.ua/book/kobzar")

        val playable = cat.getPlayableChapters("book-lihtar")

        val source = dao.getSourcesForBookSync("book-lihtar").single()
        assertEquals("lihtar", source.type)
        assertEquals("lihtar-${source.editionId}", source.id)
        assertEquals(streamOnlyFor("lihtar"), source.streamOnly)
        assertEquals("lihtar", playable.single().sourceId)
        assertEquals(source.id, playable.single().track?.sourceId)
    }

    @Test
    fun `a foreign refusal never hides the own-source tracks`() = runBlocking {
        val adapter = FakeSourceAdapter(
            "soundbooks",
            detail("https://sound-books.net/kobzar.html", "https://arch.sound-books.net/kobzar/1.mp3")
        )
        val cat = catalog(listOf(adapter), imports(adapter))
        seedChapterlessBook("book-foreign-refusal", "https://sound-books.net/kobzar.html")
        refusal.value = setOf("4read")

        val playable = cat.getPlayableChapters("book-foreign-refusal")

        assertEquals(1, playable.size)
        assertEquals("soundbooks", playable.single().sourceId)
        assertTrue("the own-source track stays paired", playable.single().track != null)
        assertEquals(1, adapter.fetchCalls)
    }

    @Test
    fun `the own source's refusal keeps the existing contract - no page fetch`() = runBlocking {
        val adapter = FakeSourceAdapter(
            "soundbooks",
            detail("https://sound-books.net/kobzar.html", "https://arch.sound-books.net/kobzar/1.mp3")
        )
        val cat = catalog(listOf(adapter), imports(adapter))
        seedChapterlessBook("book-own-refusal", "https://sound-books.net/kobzar.html")
        refusal.value = setOf("soundbooks")

        val playable = cat.getPlayableChapters("book-own-refusal")

        assertTrue("a refused source is never fetched for materialization", playable.isEmpty())
        assertEquals(0, adapter.fetchCalls)
        assertTrue(dao.getSourcesForBookSync("book-own-refusal").isEmpty())
        assertTrue(dao.getChaptersListForBook("book-own-refusal").isEmpty())
    }

    @Test
    fun `a failed write leaves no partial links of the materialization`() = runBlocking {
        val adapter = FakeSourceAdapter(
            "soundbooks",
            detail(
                "https://sound-books.net/kobzar.html",
                "https://arch.sound-books.net/kobzar/1.mp3",
                "https://arch.sound-books.net/kobzar/2.mp3"
            )
        )
        val failingRunner: suspend (suspend () -> Unit) -> Unit = { block ->
            db.withTransaction {
                block()
                throw IllegalStateException("injected materialization failure")
            }
        }
        val cat = catalog(listOf(adapter), imports(adapter), runner = failingRunner)
        seedChapterlessBook("book-failed", "https://sound-books.net/kobzar.html")

        val outcome = runCatching { cat.getPlayableChapters("book-failed") }

        assertTrue("the write refusal reaches the caller", outcome.isFailure)
        assertNull("no Edition", dao.getEditionForWork("book-failed"))
        assertTrue("no Chapters", dao.getChaptersListForBook("book-failed").isEmpty())
        assertTrue("no Source", dao.getSourcesForBookSync("book-failed").isEmpty())
        assertTrue("no SourceTrack", dao.getTracksForBookSync("book-failed").isEmpty())
    }

    @Test
    fun `attaching a physical Source keeps the Edition's logical chapters`() = runBlocking {
        val soundbooks = FakeSourceAdapter(
            "soundbooks",
            mergeDetail(
                "https://sound-books.net/kobzar.html",
                "https://arch.sound-books.net/kobzar/1.mp3",
                "https://arch.sound-books.net/kobzar/2.mp3"
            )
        )
        val lihtar = FakeSourceAdapter(
            "lihtar",
            mergeDetail("https://lihtar.in.ua/book/kobzar", "https://lihtar.in.ua/audio/9.mp3")
        )
        val imp = imports(soundbooks, lihtar)
        val first = imp.importBookFromSource(
            "soundbooks",
            mergeDetail(
                "https://sound-books.net/kobzar.html",
                "https://arch.sound-books.net/kobzar/1.mp3",
                "https://arch.sound-books.net/kobzar/2.mp3"
            )
        )!!
        val before = dao.getChaptersListForBook(first.id)
        assertEquals(2, before.size)

        val attached = imp.importBookFromSource(
            "lihtar",
            mergeDetail("https://lihtar.in.ua/book/kobzar", "https://lihtar.in.ua/audio/9.mp3")
        )

        assertEquals("the same narration merges into one card", first.id, attached!!.id)
        assertEquals("the logical chapter list is untouched", before, dao.getChaptersListForBook(first.id))
        val source = dao.getSourcesForBookSync(first.id).single { it.type == "lihtar" }
        assertEquals("lihtar", source.type)
        assertEquals(1, dao.getTracksForSourceSync(source.id).size)
    }
    @Test
    fun `first import materializes the catalogue edition without changing discovery time`() = runBlocking {
        val page = mergeDetail("https://sound-books.net/kobzar.html", "https://arch.sound-books.net/1.mp3")
        val adapter = FakeSourceAdapter("soundbooks", page)
        val importer = imports(adapter)
        catalog(listOf(adapter), importer).writeWorkEdition(
            "soundbooks", page.title, page.author, "Спільний диктор", page.url, language = "uk"
        )
        val key = com.slukhayka.audiobooks.data.merge.MergeKey.keyFor(page.title, page.author)
        val before = requireNotNull(dao.getEditionForWork(key))
        val book = requireNotNull(importer.importBookFromSource("soundbooks", page))
        val edition = requireNotNull(dao.getEditionById(before.id))
        assertEquals(book.id, edition.workId)
        assertEquals(before.addedAt, edition.addedAt)
        assertEquals(book.id, dao.getSourcesForEditionSync(before.id).single().bookId)
    }

    private suspend fun seedWriterEdition(): EditionEntity {
        seedChapterlessBook("writer-book", "https://sound-books.net/writer")
        val edition = EditionEntity(
            id = "writer-edition", workId = "writer-book", narrator = "Before", addedAt = 10L
        )
        dao.insertEdition(edition)
        return edition
    }

    private suspend fun writePage(
        edition: EditionEntity,
        runner: suspend (suspend () -> Unit) -> Unit = normalRunner
    ) = EditionSourceWriter(dao, runner).writeResolvedPage(
        bookId = "writer-book", bookTitle = "Кобзар", sourceId = "soundbooks",
        pageUrl = "https://sound-books.net/writer",
        detail = detail("https://sound-books.net/writer", "https://arch.sound-books.net/1.mp3"),
        existingEdition = edition, draftEdition = edition
    )

    @Test
    fun `page refresh preserves opaque source identity and reads current edition inside transaction`() = runBlocking {
        val edition = seedWriterEdition()
        val source = SourceEntity(
            id = "opaque-source", bookId = "writer-book", editionId = edition.id,
            type = "soundbooks", url = "https://sound-books.net/writer", addedAt = 7L,
            lastScanFingerprint = "remembered-scan"
        )
        dao.insertSources(listOf(source))
        val current = edition.copy(narrator = "Current", totalDurationSeconds = 700L)
        val written = writePage(edition) { block ->
            db.withTransaction {
                dao.insertEdition(current)
                block()
            }
        }
        assertEquals(current, written.edition)
        assertEquals(source.id, written.source.id)
        assertEquals(7L, written.source.addedAt)
        assertEquals("remembered-scan", written.source.lastScanFingerprint)
        assertEquals(listOf(written.source), dao.getSourcesForBookSync("writer-book"))
        assertTrue(written.tracks.all { it.sourceId == source.id })
        assertEquals(written.tracks, dao.getTracksForSourceSync(source.id))
    }

    @Test
    fun `a deleted edition cannot receive its first source`() = runBlocking {
        val edition = seedWriterEdition()
        dao.deleteEditionById(edition.id)
        try {
            writePage(edition)
            throw AssertionError("a stale Edition must not be used")
        } catch (_: IllegalArgumentException) {
            assertTrue(dao.getSourcesForBookSync("writer-book").isEmpty())
            assertTrue(dao.getChaptersListForBook("writer-book").isEmpty())
        }
    }

    @Test
    fun `first source uses the current edition and refresh preserves its downloaded track`() = runBlocking {
        val edition = seedWriterEdition()
        val current = edition.copy(narrator = "Current")
        dao.insertEdition(current)
        val written = writePage(edition)
        assertEquals(current, written.edition)
        val track = written.tracks.single()
        dao.updateTrackDownloadState(track.id, true, "/offline/chapter.mp3")
        writePage(edition)
        assertEquals(track.copy(isDownloaded = true, localFilePath = "/offline/chapter.mp3"),
            dao.getTracksForSourceSync(written.source.id).single())
    }

    @Test
    fun `deterministic source collision refuses before modifying any stored graph`() = runBlocking {
        val edition = seedWriterEdition()
        seedChapterlessBook("foreign-book", "https://sound-books.net/foreign")
        val occupied = SourceEntity(
            id = "soundbooks-" + edition.id, bookId = "foreign-book", editionId = edition.id,
            type = "soundbooks", url = "https://sound-books.net/foreign", addedAt = 7L
        )
        dao.insertSources(listOf(occupied))
        try {
            writePage(edition)
            throw AssertionError("foreign ownership must be refused")
        } catch (_: IllegalArgumentException) {
            assertEquals(occupied, dao.getSourceById(occupied.id))
            assertTrue(dao.getChaptersListForBook("writer-book").isEmpty())
            assertTrue(dao.getTracksForSourceSync(occupied.id).isEmpty())
        }
    }

    @Test
    fun `two sources for the same page refuse ambiguous identity without materialization`() = runBlocking {
        val edition = seedWriterEdition()
        val source = SourceEntity(
            id = "opaque-a", bookId = "writer-book", editionId = edition.id,
            type = "soundbooks", url = "https://sound-books.net/writer", addedAt = 7L
        )
        val before = listOf(source, source.copy(id = "opaque-b"))
        dao.insertSources(before)
        try {
            writePage(edition)
            throw AssertionError("ambiguous identity must be refused")
        } catch (_: IllegalArgumentException) {
            assertEquals(before.toSet(), dao.getSourcesForBookSync("writer-book").toSet())
            assertTrue(dao.getChaptersListForBook("writer-book").isEmpty())
            assertTrue(dao.getTracksForSourceSync(source.id).isEmpty())
        }
    }

}
