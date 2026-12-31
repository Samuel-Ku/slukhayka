package com.slukhayka.audiobooks.data.imports

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.data.EditionId
import com.slukhayka.audiobooks.data.db.AudiobookDao
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.imports.LibraryImport.SubmittedImportResult
import com.slukhayka.audiobooks.data.merge.MergeKey
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * ADR-0035 / #604 — the submitted-YouTube-link door against an in-memory
 * Room database (the `LibraryImportDirectPageTest` harness): a playlist
 * imports with chapters from its observed entries, a repeated identical
 * submit is a no-op, the SAME narration claimed with an identity lands as a
 * SECOND Source of the SAME Edition (ADR-0007/0035 — progress never forks),
 * and honest failures import nothing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class LibraryImportSubmissionTest {

    private lateinit var context: Context
    private lateinit var db: AudiobookDatabase
    private lateinit var dao: AudiobookDao
    private lateinit var libraryImport: LibraryImport

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AudiobookDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.audiobookDao()
        libraryImport = LibraryImport(dao, context, emptyList())
    }

    @After
    fun tearDown() {
        db.close()
    }

    private val playlistJson = """
        {
          "_type": "playlist",
          "id": "PLabcd1234",
          "title": "Гаррі Поттер 1 — АудіоКниги Українською",
          "entries": [
            {"_type": "url", "ie_key": "Youtube", "id": "6XIPkMFZf-0", "url": "https://www.youtube.com/watch?v=6XIPkMFZf-0", "title": "Гаррі Поттер 1. Розділ 1", "duration": 4285},
            {"_type": "url", "ie_key": "Youtube", "id": "biwxkjI06KA", "url": "https://www.youtube.com/watch?v=biwxkjI06KA", "title": "Гаррі Поттер 1. Розділ 2", "duration": 4075}
          ]
        }
    """.trimIndent()

    private val singleVideoJson = """
        {"id": "6XIPkMFZf-0", "title": "Гаррі Поттер 1 — АудіоКниги Українською", "formats": []}
    """.trimIndent()

    private val kingPlaylistJson = """
        {
          "_type": "playlist",
          "id": "PLking1",
          "title": "Стівен Кінг - Острів Дума",
          "entries": [
            {"_type": "url", "ie_key": "Youtube", "id": "6XIPkMFZf-0", "url": "https://www.youtube.com/watch?v=6XIPkMFZf-0", "title": "Острів Дума. Розділ 1"},
            {"_type": "url", "ie_key": "Youtube", "id": "biwxkjI06KA", "url": "https://www.youtube.com/watch?v=biwxkjI06KA", "title": "Острів Дума. Розділ 2"}
          ]
        }
    """.trimIndent()

    private val kingSingleJson = """
        {"id": "6XIPkMFZf-0", "title": "Стівен Кінг - Острів Дума", "formats": []}
    """.trimIndent()

    private val playlistUrl = "https://www.youtube.com/playlist?list=PLabcd1234"
    private val videoUrl = "https://www.youtube.com/watch?v=6XIPkMFZf-0"

    @Test
    fun `a later manual order waits for the submitted orders player publication`() = runBlocking {
        val first = libraryImport.importSubmittedYouTube(
            playlistUrl, playlistJson, "@youtube", titleOverride = "Кобзар",
            authorOverride = "Тарас Шевченко", narratorOverride = "Диктор"
        )
        val bookId = first.bookId!!
        val original = dao.getChaptersListForBook(bookId).map { it.id }
        val publicationEntered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val releasePublication = kotlinx.coroutines.CompletableDeferred<Unit>()
        val manualStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val published = java.util.concurrent.atomic.AtomicReference(original)
        var firstPublication = true
        val imports = LibraryImport(
            dao, context, emptyList(), writeBatchRunner = { block -> db.withTransaction { block() } },
            onChapterOrderCommitted = { id, ids ->
                assertEquals(bookId, id)
                if (firstPublication) {
                    firstPublication = false
                    publicationEntered.complete(Unit)
                    releasePublication.await()
                }
                published.set(ids)
            }
        )
        val submitted = async(kotlinx.coroutines.Dispatchers.IO) {
            imports.importSubmittedYouTube(
                "https://www.youtube.com/playlist?list=PLvariant", playlistJson, "@youtube",
                titleOverride = "Кобзар", authorOverride = "Тарас Шевченко", narratorOverride = "Диктор",
                explicitOrder = listOf("https://www.youtube.com/watch?v=biwxkjI06KA", "https://www.youtube.com/watch?v=6XIPkMFZf-0")
            )
        }
        kotlinx.coroutines.withTimeout(10_000) { publicationEntered.await() }
        assertEquals(original.reversed(), dao.getChaptersListForBook(bookId).map { it.id })
        val manual = async(kotlinx.coroutines.Dispatchers.IO) {
            manualStarted.complete(Unit)
            imports.reorderChapters(bookId, original.reversed(), original)
        }
        manualStarted.await()
        try {
            assertEquals("the newer commit must wait for the earlier publication", null,
                kotlinx.coroutines.withTimeoutOrNull(1_500) { manual.await() })
        } finally {
            releasePublication.complete(Unit)
        }
        assertEquals(SubmittedImportResult.IMPORTED, submitted.await().result)
        assertEquals(ChapterReorderResult.APPLIED, manual.await())
        assertEquals(original, dao.getChaptersListForBook(bookId).map { it.id })
        assertEquals(original, published.get())
    }

    @Test
    fun `repeated watch URLs retain their own titles when preview order is untouched`() = runBlocking {
        val metadata = """{"_type":"playlist","title":"Збірка","entries":[
            {"id":"6XIPkMFZf-0","title":"Перша","duration":10},
            {"id":"6XIPkMFZf-0","title":"Повтор","duration":20}
        ]}"""
        val result = libraryImport.importSubmittedYouTube(playlistUrl, metadata, "@youtube")
        assertEquals(SubmittedImportResult.IMPORTED, result.result)
        val chapters = dao.getChaptersListForBook(result.bookId!!)
        assertEquals(listOf("Перша", "Повтор"), chapters.map { it.title })
        assertEquals(listOf(10L, 20L), chapters.map { it.durationSeconds })
        assertEquals(2, dao.getTracksForSourceSync(result.sourceId!!).size)
    }

    @Test
    fun `a failed preview order correction rolls back the whole submitted edition`() = runBlocking {
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER reject_preview_order BEFORE INSERT ON corrections " +
                "WHEN NEW.mergeKey LIKE 'chapter-order:%' BEGIN SELECT RAISE(ABORT, 'preview-order-write'); END"
        )
        val atomicImports = LibraryImport(dao, context, emptyList(), writeBatchRunner = { block -> db.withTransaction { block() } })
        val failure = runCatching {
            atomicImports.importSubmittedYouTube(
                playlistUrl, playlistJson, "@youtube", titleOverride = "Кобзар", authorOverride = "Тарас Шевченко",
                narratorOverride = "Диктор",
                explicitOrder = listOf("https://www.youtube.com/watch?v=biwxkjI06KA", "https://www.youtube.com/watch?v=6XIPkMFZf-0")
            )
        }.exceptionOrNull()
        assertNotNull("the correction write was reached and refused", failure)
        assertTrue(dao.getAllAudiobooksOnce().isEmpty())
        assertTrue(dao.getSourcesByTypes(listOf("youtube")).isEmpty())
        assertEquals(null, dao.findWorkByMergeKey(MergeKey.keyFor("Кобзар", "Тарас Шевченко")))
    }

    @Test
    fun `preview order preserves provider anchors through a later reorder and second source`() = runBlocking {
        val observed = listOf("https://www.youtube.com/watch?v=6XIPkMFZf-0", "https://www.youtube.com/watch?v=biwxkjI06KA")
        val imported = libraryImport.importSubmittedYouTube(
            playlistUrl, playlistJson, "@youtube", titleOverride = "Кобзар",
            authorOverride = "Тарас Шевченко", narratorOverride = "Диктор", explicitOrder = observed.reversed()
        )
        val id = imported.bookId!!
        val originalIds = listOf("$id-ch1", "$id-ch2")
        assertEquals(originalIds.reversed(), dao.getChaptersListForBook(id).map { it.id })
        assertEquals(observed.reversed(), dao.getTracksForSourceSync(imported.sourceId!!).map { it.url })
        assertEquals(observed, dao.getChapterPlaybackSnapshot(id).providerPairs(imported.sourceId).map { it.second!!.url })
        val editionId = dao.getEditionForWork(id)!!.id
        val progress = com.slukhayka.audiobooks.data.db.PlaybackProgressEntity(
            editionId = editionId, bookId = id, currentChapterIndex = 0, currentPositionSeconds = 42L
        )
        dao.savePlaybackProgress(progress)
        assertEquals(1, ChapterOrder.anchorProgress(dao, progress).progress.currentChapterIndex)
        val second = libraryImport.importSubmittedYouTube(
            "https://www.youtube.com/playlist?list=PLvariant", playlistJson, "@youtube",
            titleOverride = "Кобзар", authorOverride = "Тарас Шевченко", narratorOverride = "Диктор"
        )
        assertEquals(id, second.bookId)
        assertEquals(observed.reversed(), dao.getTracksForSourceSync(second.sourceId!!).map { it.url })
        assertEquals(ChapterReorderResult.APPLIED, libraryImport.reorderChapters(id, originalIds.reversed(), originalIds))
        for (sourceId in listOf(imported.sourceId, second.sourceId)) {
            assertEquals(observed, dao.getTracksForSourceSync(sourceId).map { it.url })
            assertEquals(observed, dao.getChapterPlaybackSnapshot(id).providerPairs(sourceId).map { it.second!!.url })
        }
        assertEquals(progress, dao.getPlaybackProgressSyncByEdition(editionId))
        assertEquals(0, ChapterOrder.anchorProgress(dao, progress).progress.currentChapterIndex)
    }

    @Test
    fun `second YouTube source respects the existing listener order`() = runBlocking {
        val first = libraryImport.importSubmittedYouTube(playlistUrl, playlistJson, "@youtube", titleOverride = "Кобзар", authorOverride = "Тарас Шевченко", narratorOverride = "Диктор")
        val id = first.bookId!!
        val chapters = dao.getChaptersListForBook(id)
        assertEquals(ChapterReorderResult.APPLIED, libraryImport.reorderChapters(id, chapters.map { it.id }, chapters.reversed().map { it.id }))
        val second = libraryImport.importSubmittedYouTube("https://www.youtube.com/playlist?list=PLvariant", playlistJson, "@youtube", titleOverride = "Кобзар", authorOverride = "Тарас Шевченко", narratorOverride = "Диктор")
        assertEquals(id, second.bookId)
        val tracks = dao.getTracksForSourceSync(second.sourceId!!)
        assertEquals(listOf("https://www.youtube.com/watch?v=biwxkjI06KA", "https://www.youtube.com/watch?v=6XIPkMFZf-0"), tracks.map { it.url })
        assertEquals(chapters.reversed().map { it.id }, dao.getChaptersListForBook(id).map { it.id })
    }

    @Test
    fun `playlist imports a book with chapters from observed entries`() = runBlocking {
        val result = libraryImport.importSubmittedYouTube(playlistUrl, playlistJson, "@youtube")

        assertEquals(SubmittedImportResult.IMPORTED, result.result)
        val book = dao.getAllBookTitleRows().single()
        assertEquals("Гаррі Поттер 1", book.title)
        assertEquals(book.id, result.bookId)
        assertEquals(dao.getSourceByUrl(playlistUrl)?.id, result.sourceId)
        val tracks = dao.getTracksForBookSync(book.id)
        assertEquals(2, tracks.size)
        assertTrue("tracks carry watch URLs, never signed URLs", tracks.all { it.url.startsWith("https://www.youtube.com/watch?v=") })
        assertTrue("nothing is downloaded at submit time", tracks.all { !it.isDownloaded })
        // Spec-53 T2 — real entry durations ride the import.
        val chapters = dao.getChaptersListForBook(book.id)
        assertEquals(listOf(4285L, 4075L), chapters.map { it.durationSeconds })
    }

    // Spec-53 T9 follow-up — the real shape of a YouTube audiobook upload:
    // the author lives in the title, the engine supplies the cover and the
    // uploader, and the promo tail must not survive into the library.
    @Test
    fun `submitted video keeps the engine cover, reads the author and standardizes the description`() = runBlocking {
        val json = """
            {"title": "Звички невдах | Стівен Адамс | Аудіокнига українською повністю | Досить мислити як лузер",
             "thumbnail": "https://i.ytimg.com/vi/ozaZXk5Qcwc/maxresdefault.jpg?v=66294a0e",
             "uploader": "Корисні книги",
             "duration": 5000}
        """.trimIndent()
        val url = "https://www.youtube.com/watch?v=ozaZXk5Qcwc"

        val result = libraryImport.importSubmittedYouTube(url, json, "")

        assertEquals(SubmittedImportResult.IMPORTED, result.result)
        val book = dao.getAudiobookById(result.bookId!!)!!
        assertEquals("Звички невдах | Досить мислити як лузер", book.title)
        assertEquals("Стівен Адамс", book.author)
        assertEquals("https://i.ytimg.com/vi/ozaZXk5Qcwc/maxresdefault.jpg?v=66294a0e", book.coverImageUrl)
        assertEquals("Джерело: YouTube · Корисні книги. Додано з посилання.", book.description)
        assertNotNull(
            "a real author gives the Work an identity instead of a blank one",
            dao.findWorkByMergeKey(
                MergeKey.keyFor("Звички невдах | Досить мислити як лузер", "Стівен Адамс")
            )
        )
    }

    @Test
    fun `preview corrections land in the import - identity built corrected`() = runBlocking {        val result = libraryImport.importSubmittedYouTube(
            playlistUrl, playlistJson, "@youtube",
            titleOverride = "Виправлена назва",
            authorOverride = "Справжній автор"
        )

        assertEquals(SubmittedImportResult.IMPORTED, result.result)
        val book = dao.getAudiobookById(result.bookId!!)!!
        assertEquals("Виправлена назва", book.title)
        assertEquals("Справжній автор", book.author)
        assertNotNull(
            "the Work identity is built from the corrected claims",
            dao.findWorkByMergeKey(MergeKey.keyFor("Виправлена назва", "Справжній автор"))
        )
    }

    @Test
    fun `blank title override keeps the engine title`() = runBlocking {
        val result = libraryImport.importSubmittedYouTube(
            playlistUrl, playlistJson, "@youtube", titleOverride = "   "
        )

        assertEquals(SubmittedImportResult.IMPORTED, result.result)
        assertEquals("Гаррі Поттер 1", dao.getAllBookTitleRows().single().title)
    }

    @Test
    fun `a picked subset imports only those entries`() = runBlocking {
        val picked = setOf("https://www.youtube.com/watch?v=biwxkjI06KA")

        val result = libraryImport.importSubmittedYouTube(
            playlistUrl, playlistJson, "@youtube", selectedWatchUrls = picked
        )

        assertEquals(SubmittedImportResult.IMPORTED, result.result)
        val tracks = dao.getTracksForBookSync(result.bookId!!)
        assertEquals("only the picked position becomes a track", 1, tracks.size)
        assertEquals("https://www.youtube.com/watch?v=biwxkjI06KA", tracks.single().url)
    }

    @Test
    fun `an empty selection imports nothing at all`() = runBlocking {
        val result = libraryImport.importSubmittedYouTube(
            playlistUrl, playlistJson, "@youtube", selectedWatchUrls = emptySet()
        )

        assertEquals(SubmittedImportResult.NO_PLAYABLE_TRACKS, result.result)
        assertTrue("no book, no track", dao.getAllBookTitleRows().isEmpty())
    }

    @Test
    fun `the exact same submitted url is a no-op`() = runBlocking {
        libraryImport.importSubmittedYouTube(playlistUrl, playlistJson, "@youtube")

        val result = libraryImport.importSubmittedYouTube(playlistUrl, playlistJson, "@youtube")

        assertEquals(SubmittedImportResult.ALREADY_ADDED, result.result)
        assertEquals(1, dao.getAllBookTitleRows().size)
    }

    @Test
    fun `repeated submitted URL with a different known voice clears proof without changing the saved copy`() = runBlocking {
        libraryImport.importSubmittedYouTube(playlistUrl, playlistJson, "@youtube",
            titleOverride = "Кобзар", authorOverride = "Тарас Шевченко", narratorOverride = "Голос один")
        val source = dao.getSourceByUrl(playlistUrl)!!
        val edition = dao.getEditionById(source.editionId!!)!!
        val work = dao.findWorkByMergeKey(MergeKey.keyFor("Кобзар", "Тарас Шевченко"))!!
        val claim = com.slukhayka.audiobooks.data.db.WorkSourceEntity(
            "youtube-claim", work.id, "youtube", playlistUrl, editionId = edition.id
        )
        dao.upsertWorkSource(claim)
        val entry = dao.libraryEntryById(source.bookId)
        val chapters = dao.getChaptersListForEdition(edition.id)
        val tracks = dao.getTracksForSourceSync(source.id)
        val progress = com.slukhayka.audiobooks.data.db.PlaybackProgressEntity(
            edition.id, source.bookId, currentPositionSeconds = 123, lastListenedAt = 42, preferredSpeed = 1.5f
        )
        dao.savePlaybackProgress(progress)

        val result = libraryImport.importSubmittedYouTube(playlistUrl, playlistJson, "@youtube",
            titleOverride = "Кобзар", authorOverride = "Тарас Шевченко", narratorOverride = "Голос два")

        assertEquals(SubmittedImportResult.ALREADY_ADDED, result.result)
        assertEquals(claim.copy(editionId = null, editionEvidenceConflict = true), dao.getWorkSourcesForWorkSync(work.id).single())
        assertEquals(source, dao.getSourceByUrl(playlistUrl))
        assertEquals(edition, dao.getEditionById(edition.id))
        assertEquals(entry, dao.libraryEntryById(source.bookId))
        assertEquals(chapters, dao.getChaptersListForEdition(edition.id))
        assertEquals(tracks, dao.getTracksForSourceSync(source.id))
        assertEquals(progress, dao.getPlaybackProgressSyncByEdition(edition.id))
    }

    @Test
    fun `same claimed narration as a different variant lands in the same edition - a second source`() = runBlocking {
        libraryImport.importSubmittedYouTube("https://www.youtube.com/playlist?list=PLking1", kingPlaylistJson, "@stivenkingua")
        val firstBookId = dao.getAllBookTitleRows().single().id

        // The single-file variant of the SAME narration with the SAME claimed
        // identity («Стівен Кінг - Острів Дума» → Острів Дума | Стівен Кінг):
        // same mergeKey → same Edition id → a SECOND Source, NO second card.
        val result = libraryImport.importSubmittedYouTube(videoUrl, kingSingleJson, "@stivenkingua")

        assertEquals(SubmittedImportResult.IMPORTED, result.result)
        assertEquals(1, dao.getAllBookTitleRows().size)
        assertEquals(firstBookId, dao.getAllBookTitleRows().single().id)
        val mergeKey = MergeKey.keyFor("Острів Дума", "Стівен Кінг")
        val editionId = EditionId.forBook(mergeKey, firstBookId, "YouTube")
        listOf(
            "youtube-$editionId-${Integer.toHexString("https://www.youtube.com/playlist?list=PLking1".hashCode())}",
            "youtube-$editionId-${Integer.toHexString(videoUrl.hashCode())}"
        ).forEach { assertNotNull("both variants are Sources of the SAME edition", dao.getSourceById(it)) }
    }

    @Test
    fun `broken metadata imports nothing`() = runBlocking {
        assertEquals(SubmittedImportResult.METADATA_FAILED, libraryImport.importSubmittedYouTube(playlistUrl, "not json", "@youtube").result)
        assertTrue(dao.getAllBookTitleRows().isEmpty())
    }

    @Test
    fun `metadata without playable tracks imports nothing`() = runBlocking {
        // A non-YouTube URL with no id and no entries yields no watch URL —
        // the honest NO_PLAYABLE_TRACKS case (a youtu.be/video URL with an id
        // IS derivable, so it imports).
        assertEquals(
            SubmittedImportResult.NO_PLAYABLE_TRACKS,
            libraryImport.importSubmittedYouTube("https://example.com/not-a-video", """{"title":"Книга"}""", "@youtube").result
        )
        assertTrue(dao.getAllBookTitleRows().isEmpty())
    }

    @Test
    fun `a new variant restores only the matching narrator card`() = runBlocking {
        suspend fun submit(url: String, voice: String, json: String) =
            libraryImport.importSubmittedYouTube(url, json, "@youtube",
                titleOverride = "Кобзар", authorOverride = "Тарас Шевченко", narratorOverride = voice)
        val first = requireNotNull(submit(videoUrl, "Перший", kingSingleJson).bookId)
        val second = requireNotNull(submit("https://www.youtube.com/watch?v=biwxkjI06KA", "Другий", kingSingleJson).bookId)
        assertTrue(first != second)
        val work = requireNotNull(dao.libraryEntryById(second)).workId
        for (id in listOf(second, work)) {
            dao.insertTombstone(com.slukhayka.audiobooks.data.db.TombstoneEntity(bookId = id))
        }

        assertEquals(second, submit(playlistUrl, "Другий", kingPlaylistJson).bookId)
        assertEquals(second, dao.getSourceByUrl(playlistUrl)?.bookId)
        assertEquals(1, dao.getChaptersListForBook(first).size)
        assertEquals(2, dao.getChaptersListForBook(second).size)
        assertEquals(listOf(work), dao.getTombstoneBookIds())
    }
}
