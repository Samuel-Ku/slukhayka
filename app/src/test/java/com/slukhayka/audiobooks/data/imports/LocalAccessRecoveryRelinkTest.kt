package com.slukhayka.audiobooks.data.imports

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.data.contentHashOf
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
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream

/**
 * #2062 — narrow JVM regression proof for local-access recovery without a
 * duplicate card or a Listening State move.
 *
 * The exact persisted-SAF-grant-loss/recovery journey needs a device, a real
 * DocumentsUI grant and a QA-only target; the standard isolated runner has no
 * test-only DocumentsProvider/picker harness. This pins the write path the
 * existing file picker feeds: only exact stored bytes relink the existing
 * local track in place, and a mismatch writes nothing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class LocalAccessRecoveryRelinkTest {

    private lateinit var context: Context
    private lateinit var db: AudiobookDatabase
    private lateinit var dao: AudiobookDao
    private lateinit var libraryImport: LibraryImport

    private val mergeKey = MergeKey.keyFor("Кобзар", "Тарас Шевченко")
    private val bookId = "local-recovery-book"
    private val sourceId = "local-recovery-source"
    private val editionId = "local-recovery-edition"
    private val treeUri = "content://tree/local-recovery-old"
    private val oldDocumentUri = "$treeUri/document/01.mp3"
    private val pickedDocumentUri = "content://slukhayka.test.saf/document/recovered.mp3"
    private val audioBytes = ByteArray(48) { 3 }
    private val audioHash = contentHashOf(audioBytes.inputStream())

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AudiobookDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.audiobookDao()
        libraryImport = LibraryImport(
            dao,
            context,
            emptyList(),
            writeBatchRunner = { block -> db.withTransaction { block() } }
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun seed() {
        val book = AudiobookEntity(
            id = bookId,
            title = "Кобзар",
            author = "Тарас Шевченко",
            narrator = "Тестовий читець",
            description = "",
            coverDrawableRes = 0,
            genre = "Класика",
            sourceUrl = "",
            isDownloaded = true,
            totalDurationSeconds = 120L,
            totalChapters = 1,
            sourceTreeUri = treeUri
        )
        dao.insertAudiobooks(listOf(book))
        dao.upsertWork(
            WorkEntity(
                id = mergeKey,
                mergeKey = mergeKey,
                title = book.title,
                author = book.author,
                addedAt = 1L
            )
        )
        dao.upsertLibraryEntry(
            id = bookId,
            workId = mergeKey,
            isFavorite = true,
            createdAt = 2L,
            downloadProgress = 1f
        )
        dao.insertEdition(
            EditionEntity(
                id = editionId,
                workId = bookId,
                language = "uk",
                narrator = book.narrator,
                totalChapters = 1,
                totalDurationSeconds = 120L,
                addedAt = 3L
            )
        )
        dao.insertChapters(
            listOf(
                ChapterEntity(
                    id = "local-recovery-chapter",
                    bookId = bookId,
                    editionId = editionId,
                    chapterIndex = 0,
                    title = "Розділ 1",
                    durationSeconds = 120L
                )
            )
        )
        dao.insertSources(
            listOf(
                SourceEntity(
                    id = sourceId,
                    bookId = bookId,
                    editionId = editionId,
                    type = "local",
                    url = treeUri,
                    addedAt = 4L
                )
            )
        )
        dao.insertTracks(
            listOf(
                SourceTrackEntity(
                    id = "local-recovery-track",
                    sourceId = sourceId,
                    trackIndex = 0,
                    url = oldDocumentUri,
                    localFilePath = null,
                    contentHash = audioHash,
                    isDownloaded = true
                )
            )
        )
        dao.savePlaybackProgress(
            PlaybackProgressEntity(
                editionId = editionId,
                bookId = bookId,
                currentChapterIndex = 0,
                currentPositionSeconds = 57L,
                lastListenedAt = 9L
            )
        )
    }

    @Test
    fun `file recovery relinks the existing track without a duplicate or position loss`() = runBlocking {
        seed()
        val bookBefore = dao.getAudiobookById(bookId)
        val chaptersBefore = dao.getChaptersListForBook(bookId)
        val editionBefore = dao.getEditionById(editionId)
        val entryBefore = dao.libraryEntryById(bookId)
        val progressBefore = dao.getPlaybackProgressSync(bookId)
        val sourcesBefore = dao.getSourcesForBookSync(bookId)
        shadowOf(context.contentResolver)
            .registerInputStream(Uri.parse(pickedDocumentUri), ByteArrayInputStream(audioBytes))

        val report = libraryImport.recoverLocalAccessWithFile(bookId, Uri.parse(pickedDocumentUri))

        assertTrue("exact stored bytes prove identity", report.identityProven)
        assertEquals(1, report.relinkedTracks)
        assertEquals(0, report.unprovenFiles)
        assertEquals(0, report.skippedFiles)

        assertEquals("one card, never a second book", 1, dao.getAllAudiobooksOnce().size)
        assertEquals(bookId, dao.getAllAudiobooksOnce().single().id)
        assertEquals(bookBefore, dao.getAudiobookById(bookId))
        assertEquals(chaptersBefore, dao.getChaptersListForBook(bookId))
        assertEquals(editionBefore, dao.getEditionById(editionId))
        assertEquals(entryBefore, dao.libraryEntryById(bookId))
        assertEquals("Listening State stays exactly where it was", progressBefore, dao.getPlaybackProgressSync(bookId))
        assertEquals(57L, dao.getPlaybackProgressSync(bookId)!!.currentPositionSeconds)
        assertEquals(sourcesBefore.map { it.id }, dao.getSourcesForBookSync(bookId).map { it.id })
        assertEquals(treeUri, dao.getSourcesForBookSync(bookId).single().url)

        val tracks = dao.getTracksForSourceSync(sourceId)
        assertEquals("the same single track row, not a new chapter/source", 1, tracks.size)
        val track = tracks.single()
        assertEquals("local-recovery-track", track.id)
        assertEquals(0, track.trackIndex)
        assertEquals(pickedDocumentUri, track.url)
        assertNull("the relinked track is by-reference again, no private copy", track.localFilePath)
        assertEquals(audioHash, track.contentHash)
        assertTrue(track.isDownloaded)
    }

    @Test
    fun `a mismatched picked file writes nothing and keeps the book and position`() = runBlocking {
        seed()
        val bookBefore = dao.getAudiobookById(bookId)
        val chaptersBefore = dao.getChaptersListForBook(bookId)
        val editionBefore = dao.getEditionById(editionId)
        val entryBefore = dao.libraryEntryById(bookId)
        val progressBefore = dao.getPlaybackProgressSync(bookId)
        val sourcesBefore = dao.getSourcesForBookSync(bookId)
        val tracksBefore = dao.getTracksForSourceSync(sourceId)
        val otherBytes = ByteArray(48) { 9 }
        shadowOf(context.contentResolver)
            .registerInputStream(Uri.parse(pickedDocumentUri), ByteArrayInputStream(otherBytes))

        val report = libraryImport.recoverLocalAccessWithFile(bookId, Uri.parse(pickedDocumentUri))

        assertFalse(report.identityProven)
        assertEquals(0, report.relinkedTracks)
        assertEquals(1, report.unprovenFiles)
        assertEquals(0, report.skippedFiles)
        assertEquals(1, dao.getAllAudiobooksOnce().size)
        assertEquals(bookBefore, dao.getAudiobookById(bookId))
        assertEquals(chaptersBefore, dao.getChaptersListForBook(bookId))
        assertEquals(editionBefore, dao.getEditionById(editionId))
        assertEquals(entryBefore, dao.libraryEntryById(bookId))
        assertEquals(progressBefore, dao.getPlaybackProgressSync(bookId))
        assertEquals(sourcesBefore, dao.getSourcesForBookSync(bookId))
        assertEquals(tracksBefore, dao.getTracksForSourceSync(sourceId))
    }
}
