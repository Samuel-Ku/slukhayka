package com.slukhayka.audiobooks.data.downloads

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.db.DownloadState
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Room projections for download state before and after the library entry exists. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class OfflineDownloadsFoundationTest {

    private lateinit var context: Context
    private lateinit var db: AudiobookDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AudiobookDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `downloadState stored in library_entries and readable after write`() = runBlocking {
        val dao = db.audiobookDao()
        val bookId = "book-state-1"
        val workId = "work-state-1"
        // Insert a Work so FK for work_sources would pass, but we only test library_entries
        dao.upsertWork(com.slukhayka.audiobooks.data.db.WorkEntity(id = workId, mergeKey = workId, title = "T", author = "A", addedAt = 0L))
        dao.insertAudiobooks(
            listOf(
                com.slukhayka.audiobooks.data.db.AudiobookEntity(
                    id = bookId, title = "T", author = "A", narrator = "", description = "", coverDrawableRes = 0,
                    genre = "", sourceUrl = "https://4read.org/t.html", isDownloaded = false, totalDurationSeconds = 0, totalChapters = 2
                )
            )
        )
        dao.upsertLibraryEntry(id = bookId, workId = workId, isFavorite = false, createdAt = 0L,
            downloadProgress = 0.5f, downloadState = DownloadState.DOWNLOADING)
        val inserted = requireNotNull(dao.getAudiobookById(bookId))
        assertEquals(DownloadState.DOWNLOADING, inserted.downloadState)
        assertEquals(0.5f, inserted.downloadProgress, 0.001f)
        // Pause before resuming so the update has to change both fields.
        dao.updateDownloadStateWithState(bookId, false, 0.5f, DownloadState.PAUSED)
        assertEquals(DownloadState.PAUSED, dao.getAudiobookById(bookId)?.downloadState)
        dao.updateDownloadStateWithState(bookId, isDownloaded = false, progress = 0.05f, state = DownloadState.DOWNLOADING)
        val row = dao.getAudiobookById(bookId)
        assertNotNull(row)
        assertEquals(DownloadState.DOWNLOADING, row!!.downloadState)
        assertEquals(0.05f, row.downloadProgress, 0.001f)
        // Simulate finish: set IDLE
        dao.updateDownloadStateWithState(bookId, isDownloaded = true, progress = 1f, state = DownloadState.IDLE)
        val row2 = dao.getAudiobookById(bookId)
        assertEquals(DownloadState.IDLE, row2!!.downloadState)
        assertEquals(1f, row2.downloadProgress, 0.001f)
    }

    @Test
    fun `book observed before its Library Entry has an idle download state`() = runBlocking {
        val dao = db.audiobookDao()
        val bookId = "book-before-library-entry"
        dao.insertAudiobooks(
            listOf(
                com.slukhayka.audiobooks.data.db.AudiobookEntity(
                    id = bookId,
                    title = "T",
                    author = "A",
                    narrator = "",
                    description = "",
                    coverDrawableRes = 0,
                    genre = "",
                    sourceUrl = "",
                    isDownloaded = false
                )
            )
        )

        assertEquals(DownloadState.IDLE, dao.getAudiobookById(bookId)?.downloadState)
    }
}
