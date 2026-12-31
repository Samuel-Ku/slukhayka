package com.slukhayka.audiobooks.data.facets

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.data.EditionId
import com.slukhayka.audiobooks.data.db.AudiobookDao
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.ChapterEntity
import com.slukhayka.audiobooks.data.db.EditionEntity
import com.slukhayka.audiobooks.data.db.PlaybackProgressEntity
import com.slukhayka.audiobooks.data.db.SourceEntity
import com.slukhayka.audiobooks.data.db.SourceTrackEntity
import com.slukhayka.audiobooks.data.db.WorkEntity
import com.slukhayka.audiobooks.data.merge.MergeKey
import com.slukhayka.audiobooks.data.metadata.MetadataAssertions
import com.slukhayka.audiobooks.data.metadata.SharedTombstone
import com.slukhayka.audiobooks.data.metadata.SubmissionAccessMode
import com.slukhayka.audiobooks.data.metadata.SubmissionChapter
import com.slukhayka.audiobooks.data.metadata.SubmissionPublication
import com.slukhayka.audiobooks.data.metadata.TombstoneTargetKind
import kotlinx.coroutines.CancellationException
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
 * ADR-0035 / #607 — the LOCAL enforcement of curator Shared Tombstones
 * against an in-memory Room database: on a consumer install the source's
 * catalog claim disappears and future materialization is blocked; on an
 * install that owns the local copy (the submitter's), the tombstone lands as
 * a marker alone — the Library row, the downloaded files and the Listening
 * State survive untouched; a SOURCE tombstone removes exactly that source.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class RoomTombstoneProjectionWriterTest {

    private lateinit var context: Context
    private lateinit var db: AudiobookDatabase
    private lateinit var dao: AudiobookDao
    private lateinit var writer: RoomTombstoneProjectionWriter
    private lateinit var submissionWriter: RoomSubmissionProjectionWriter

    private val mergeKey = MergeKey.keyFor("Острів Дума", "Стівен Кінг")

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AudiobookDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.audiobookDao()
        writer = RoomTombstoneProjectionWriter(dao) { block -> db.withTransaction { block() } }
        submissionWriter = RoomSubmissionProjectionWriter(dao)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun publication(url: String) = SubmissionPublication(
        sourceUrl = url,
        accessMode = SubmissionAccessMode.YOUTUBE,
        title = "Острів Дума",
        author = "Стівен Кінг",
        narrator = "Сергій Філатов",
        chapters = listOf(
            SubmissionChapter("Розділ 1", "https://www.youtube.com/watch?v=6XIPkMFZf-0"),
            SubmissionChapter("Розділ 2", "https://www.youtube.com/watch?v=biwxkjI06KA")
        ),
        verifiedAt = 900,
        submittedAt = 1_000,
        submitterId = "device-1"
    )

    private fun workTombstone() = SharedTombstone(
        targetKind = TombstoneTargetKind.WORK,
        mergeKey = mergeKey,
        placedAt = 2_000,
        curatorId = "curator-7"
    )

    private fun sourceTombstone(url: String) = SharedTombstone(
        targetKind = TombstoneTargetKind.SOURCE,
        sourceUrl = url,
        placedAt = 2_000,
        curatorId = "curator-7"
    )

    /** The submitter's door-shaped rows: a real library copy with a downloaded file and Listening State. */
    private suspend fun seedSubmitterCopy(url: String): Pair<String, String> {
        val bookId = "book-1"
        val editionId = EditionId.forBook(mergeKey, bookId, "Сергій Філатов")
        dao.upsertWork(
            WorkEntity(
                id = mergeKey, mergeKey = mergeKey, title = "Острів Дума",
                author = "Стівен Кінг", addedAt = 1_000
            )
        )
        dao.insertEdition(
            EditionEntity(
                id = editionId, workId = mergeKey, narrator = "Сергій Філатов",
                totalChapters = 2, addedAt = 1_000
            )
        )
        dao.insertChapters(
            listOf(
                ChapterEntity(id = "$bookId-ch1", bookId = bookId, chapterIndex = 0, title = "Розділ 1", durationSeconds = 0L, editionId = editionId),
                ChapterEntity(id = "$bookId-ch2", bookId = bookId, chapterIndex = 1, title = "Розділ 2", durationSeconds = 0L, editionId = editionId)
            )
        )
        dao.insertAudiobooks(
            listOf(
                AudiobookEntity(
                    id = bookId, title = "Острів Дума", author = "Стівен Кінг",
                    narrator = "Сергій Філатов", description = "Надіслано посиланням: $url",
                    coverDrawableRes = 0, genre = "local", sourceUrl = url
                )
            )
        )
        dao.upsertLibraryEntry(
            id = bookId, workId = mergeKey, isFavorite = false,
            createdAt = 1_000, downloadProgress = 1f
        )
        val sourceId = "youtube-$editionId-${Integer.toHexString(url.hashCode())}"
        dao.insertSources(
            listOf(
                SourceEntity(
                    id = sourceId, bookId = bookId, editionId = editionId,
                    type = "youtube", url = url, addedAt = 1_000
                )
            )
        )
        dao.insertTracks(
            listOf(
                SourceTrackEntity(
                    id = MetadataAssertions.trackId(sourceId, 0), sourceId = sourceId,
                    trackIndex = 0, url = "https://www.youtube.com/watch?v=6XIPkMFZf-0",
                    localFilePath = "/data/local/ostriv-1.mp3", isDownloaded = true
                ),
                SourceTrackEntity(
                    id = MetadataAssertions.trackId(sourceId, 1), sourceId = sourceId,
                    trackIndex = 1, url = "https://www.youtube.com/watch?v=biwxkjI06KA",
                    localFilePath = "/data/local/ostriv-2.mp3", isDownloaded = true
                )
            )
        )
        dao.savePlaybackProgress(
            PlaybackProgressEntity(
                editionId = editionId, bookId = bookId,
                currentChapterIndex = 1, currentPositionSeconds = 123L, lastListenedAt = 500
            )
        )
        return bookId to sourceId
    }

    @Test
    fun `copy check agrees with the full projection as interrupted writes resume`() = runBlocking {
        val url = "https://www.youtube.com/playlist?list=PLking1"
        submissionWriter.apply(listOf(publication(url)))
        val workId = dao.findWorkByMergeKey(mergeKey)!!.id
        val bookId = "local-1"
        suspend fun checkCopy(id: String, expected: Boolean) {
            assertEquals(expected, dao.getAllAudiobooksOnce().any { it.workId == id })
            assertEquals(expected, dao.hasLibraryCopy(id))
        }

        dao.upsertLibraryEntry("orphan", workId, false, 1_000, 0f)
        checkCopy(workId, false)
        dao.insertAudiobooks(listOf(AudiobookEntity(
            id = bookId, title = "Острів Дума", author = "Стівен Кінг", narrator = "",
            description = "", coverDrawableRes = 0, genre = "local", sourceUrl = url
        )))
        checkCopy(workId, false)
        dao.upsertLibraryEntry(bookId, "missing-work", false, 1_000, 0f, origin = "TECHNICAL_OPEN")
        checkCopy("missing-work", false)
        checkCopy(workId, false)

        dao.upsertLibraryEntry(bookId, workId, false, 1_000, 0f, origin = "TECHNICAL_OPEN")
        checkCopy(workId, true)
        checkCopy(bookId, false)
        writer.apply(listOf(workTombstone()))
        assertTrue(dao.isBookTombstoned(workId))
        assertEquals(url, dao.getSourcesForBookSync(workId).single().url)
    }

    // --- WORK tombstone ----------------------------------------------------

    @Test
    fun `work tombstone hides the source on a consumer install and blocks re-materialization`() = runBlocking {
        submissionWriter.apply(listOf(publication("https://www.youtube.com/playlist?list=PLking1")))
        val workId = dao.findWorkByMergeKey(mergeKey)!!.id

        writer.apply(listOf(workTombstone()))

        assertTrue("the local tombstone marker landed", dao.isBookTombstoned(workId))
        assertTrue("the source's catalog claim is gone", dao.getWorkSourcesForWorkSync(workId).isEmpty())
        assertTrue("no sources remain", dao.getSourcesForBookSync(workId).isEmpty())
        assertTrue("no tracks remain", dao.getTracksForBookSync(workId).isEmpty())
        assertTrue("no chapters remain", dao.getChaptersListForBook(workId).isEmpty())

        // The same publication re-arriving must NOT resurrect anything.
        submissionWriter.apply(listOf(publication("https://www.youtube.com/playlist?list=PLking1")))
        assertTrue(dao.getWorkSourcesForWorkSync(workId).isEmpty())
        assertTrue(dao.getSourcesForBookSync(workId).isEmpty())
    }

    @Test
    fun `work tombstone spares the library copy and the listening state`() = runBlocking {
        val url = "https://www.youtube.com/playlist?list=PLking1"
        val (bookId, sourceId) = seedSubmitterCopy(url)

        writer.apply(listOf(workTombstone()))

        assertTrue(dao.isBookTombstoned(mergeKey))
        assertNotNull("the library row survives", dao.getAudiobookById(bookId))
        assertEquals("the source survives - it owns the local copy", 1, dao.getSourcesForBookSync(bookId).size)
        val tracks = dao.getTracksForSourceSync(sourceId)
        assertEquals(2, tracks.size)
        assertTrue(
            "the downloaded files survive",
            tracks.all { it.isDownloaded && it.localFilePath != null }
        )
        assertNotNull("the Listening State survives", dao.getPlaybackProgressSync(bookId))
        assertEquals("chapters stay playable", 2, dao.getChaptersListForBook(bookId).size)
    }

    // --- SOURCE tombstone --------------------------------------------------

    @Test
    fun `source tombstone removes exactly the targeted source`() = runBlocking {
        val urlA = "https://www.youtube.com/playlist?list=PLking1"
        val urlB = "https://www.youtube.com/playlist?list=PLking1-variant"
        submissionWriter.apply(listOf(publication(urlA), publication(urlB)))
        val workId = dao.findWorkByMergeKey(mergeKey)!!.id

        writer.apply(listOf(sourceTombstone(urlA)))

        assertEquals("only the targeted source's claim is gone", 1, dao.getWorkSourcesForWorkSync(workId).size)
        assertEquals(urlB, dao.getWorkSourcesForWorkSync(workId).single().sourceUrl)
        val remaining = dao.getSourcesForBookSync(workId).single()
        assertEquals(urlB, remaining.url)
        assertEquals("chapters are shared - they stay", 2, dao.getChaptersListForBook(workId).size)
    }

    @Test
    fun `source tombstone spares the install that owns the local copy`() = runBlocking {
        val url = "https://www.youtube.com/playlist?list=PLking1"
        val (bookId, _) = seedSubmitterCopy(url)

        writer.apply(listOf(sourceTombstone(url)))

        assertTrue(dao.isBookTombstoned(mergeKey))
        assertNotNull("the library row survives", dao.getAudiobookById(bookId))
        assertEquals("the source rows survive - they own the copy", 1, dao.getSourcesForBookSync(bookId).size)
        assertNotNull("the Listening State survives", dao.getPlaybackProgressSync(bookId))
    }

    @Test
    fun `a failed source delete rolls back its marker and tracks`() = runBlocking {
        val url = "https://www.youtube.com/playlist?list=PLking1"
        submissionWriter.apply(listOf(publication(url)))
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER reject_source BEFORE DELETE ON sources BEGIN SELECT RAISE(ABORT, 'stop'); END"
        )

        val failure = runCatching { writer.apply(listOf(sourceTombstone(url))) }.exceptionOrNull()

        assertTrue(failure?.message.orEmpty().contains("stop"))
        assertTrue(dao.getTombstoneBookIds().isEmpty())
        assertEquals(2, dao.getTracksForBookSync(mergeKey).size)
        assertEquals(url, dao.getWorkSourcesForWorkSync(mergeKey).single().sourceUrl)
    }

    @Test
    fun `cancellation rolls back only the current target`() = runBlocking {
        val first = "https://www.youtube.com/playlist?list=PLking1"
        val second = "$first-variant"
        submissionWriter.apply(listOf(publication(first), publication(second)))
        val cancelled = CancellationException("before commit")
        var count = 0
        val interrupted = RoomTombstoneProjectionWriter(dao) { block ->
            db.withTransaction {
                block()
                if (++count == 2) throw cancelled
            }
        }

        val failure = runCatching {
            interrupted.apply(listOf(sourceTombstone(first), workTombstone()))
        }.exceptionOrNull()

        assertTrue(failure is CancellationException)
        assertTrue(dao.isBookTombstoned(mergeKey))
        assertEquals(second, dao.getWorkSourcesForWorkSync(mergeKey).single().sourceUrl)
        assertEquals(second, dao.getSourcesForBookSync(mergeKey).single().url)
        assertEquals(2, dao.getTracksForBookSync(mergeKey).size)
        assertEquals(2, dao.getChaptersListForBook(mergeKey).size)
    }

    @Test
    fun `work cleanup cannot delete the tracks of another work sharing its id`() = runBlocking {
        val (bookId, sourceId) = seedSubmitterCopy("https://www.youtube.com/playlist?list=PLking1")
        val otherKey = "інший твір|автор"
        dao.upsertWork(WorkEntity(id = bookId, mergeKey = otherKey, title = "Інший твір", author = "Автор", addedAt = 2))

        writer.apply(listOf(workTombstone().copy(mergeKey = otherKey)))

        assertEquals(setOf(bookId), dao.getTombstoneBookIds().toSet())
        assertEquals(mergeKey, dao.getAudiobookById(bookId)?.workId)
        assertEquals(sourceId, dao.getSourcesForBookSync(bookId).single().id)
        assertEquals(2, dao.getTracksForSourceSync(sourceId).count { it.isDownloaded })
        assertEquals(2, dao.getChaptersListForBook(bookId).size)
    }

    @Test
    fun `a save finishing after cleanup still has its downloaded tracks`() = runBlocking {
        val url = "https://www.youtube.com/playlist?list=PLking1"
        submissionWriter.apply(listOf(publication(url)))
        dao.insertAudiobooks(listOf(AudiobookEntity(
            id = mergeKey, title = "Острів Дума", author = "Стівен Кінг", narrator = "",
            description = "", coverDrawableRes = 0, genre = "local", sourceUrl = url
        )))
        val track = dao.getTracksForBookSync(mergeKey).first()
        dao.updateTrackDownloadState(track.id, true, "/data/local/ostriv-1.mp3")

        writer.apply(listOf(workTombstone()))
        dao.upsertLibraryEntry(mergeKey, mergeKey, false, 1_000, 0.5f)

        assertTrue(dao.isBookTombstoned(mergeKey))
        assertTrue(dao.getWorkSourcesForWorkSync(mergeKey).isEmpty())
        assertEquals("/data/local/ostriv-1.mp3", dao.getTrackLocalFilePath(mergeKey, track.id))
        assertEquals(2, dao.getChaptersListForBook(mergeKey).size)
    }

    @Test
    fun `a dangling link does not protect catalog claims`() = runBlocking {
        submissionWriter.apply(listOf(publication("https://www.youtube.com/playlist?list=PLking1")))
        dao.upsertLibraryEntry(mergeKey, mergeKey, false, 1_000, 0f)

        writer.apply(listOf(workTombstone()))

        assertTrue(dao.getWorkSourcesForWorkSync(mergeKey).isEmpty())
        assertTrue(dao.getSourcesForBookSync(mergeKey).isEmpty())
        assertTrue(dao.getTracksForBookSync(mergeKey).isEmpty())
        assertTrue(dao.getChaptersListForBook(mergeKey).isEmpty())
    }

    @Test
    fun `a work tombstone arriving before its submission prevents materialization`() = runBlocking {
        writer.apply(listOf(workTombstone()))
        submissionWriter.apply(listOf(publication("https://www.youtube.com/playlist?list=PLking1")))
        assertTrue(dao.isBookTombstoned(mergeKey))
        assertNull(dao.findWorkByMergeKey(mergeKey))
    }

    @Test
    fun `an unknown source URL has no work to mark`() = runBlocking {
        writer.apply(listOf(sourceTombstone("https://www.youtube.com/watch?v=never-submitted")))
        assertTrue(dao.getTombstoneBookIds().isEmpty())
    }

    @Test
    fun `a source tombstone removes a metadata-only claim and blocks later replay`() = runBlocking {
        val url = "https://t.me/preview/101"
        val claim = publication(url).copy(accessMode = SubmissionAccessMode.TG_PREVIEW, chapters = emptyList())
        submissionWriter.apply(listOf(claim))
        assertNull(dao.getSourceByUrl(url))
        assertEquals(1, dao.getWorkSourcesForWorkSync(mergeKey).size)
        writer.apply(listOf(sourceTombstone(url)))
        submissionWriter.apply(listOf(claim))
        assertTrue(dao.isBookTombstoned(mergeKey))
        assertTrue(dao.getWorkSourcesForWorkSync(mergeKey).isEmpty())
    }

    @Test
    fun `re-applying the same tombstone is idempotent`() = runBlocking {
        submissionWriter.apply(listOf(publication("https://www.youtube.com/playlist?list=PLking1")))
        writer.apply(listOf(workTombstone()))
        writer.apply(listOf(workTombstone()))
        val workId = dao.findWorkByMergeKey(mergeKey)!!.id
        assertTrue(dao.isBookTombstoned(workId))
        assertEquals("one marker, one work", 1, dao.getTombstoneBookIds().size)
    }
}