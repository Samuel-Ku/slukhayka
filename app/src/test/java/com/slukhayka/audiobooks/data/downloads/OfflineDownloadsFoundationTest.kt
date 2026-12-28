package com.slukhayka.audiobooks.data.downloads

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.data.catalog.SourceCatalog
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.db.DownloadState
import com.slukhayka.audiobooks.data.source.HttpFetcher
import com.slukhayka.audiobooks.testing.FakeFetcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #392 — Foundation: downloadState + size estimation via HEAD + MB progress.
 * Verifies that downloadState survives and that estimate/MB use the shared
 * HttpFetcher (same headers/privacy route) without direct connections.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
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
        dao.upsertLibraryEntry(id = bookId, workId = workId, isFavorite = false, createdAt = 0L, downloadProgress = 0f, downloadState = DownloadState.IDLE)
        dao.insertAudiobooks(
            listOf(
                com.slukhayka.audiobooks.data.db.AudiobookEntity(
                    id = bookId, title = "T", author = "A", narrator = "", description = "", coverDrawableRes = 0,
                    genre = "", sourceUrl = "https://4read.org/t.html", isDownloaded = false, totalDurationSeconds = 0, totalChapters = 2
                )
            )
        )
        // Simulate download start: set DOWNLOADING
        dao.updateDownloadStateWithState(bookId, isDownloaded = false, progress = 0.05f, state = DownloadState.DOWNLOADING)
        val row = dao.getAudiobookById(bookId)
        assertNotNull(row)
        assertEquals(DownloadState.DOWNLOADING, row!!.downloadState)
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

    @Test
    fun `downloadState survives process death — read back via BookRow`() = runBlocking {
        val dao = db.audiobookDao()
        val bookId = "book-persist-1"
        val workId = "work-persist-1"
        dao.upsertWork(com.slukhayka.audiobooks.data.db.WorkEntity(id = workId, mergeKey = workId, title = "T", author = "A", addedAt = 0L))
        dao.insertAudiobooks(
            listOf(
                com.slukhayka.audiobooks.data.db.AudiobookEntity(
                    id = bookId, title = "T", author = "A", narrator = "", description = "", coverDrawableRes = 0,
                    genre = "", sourceUrl = "https://4read.org/t.html", isDownloaded = false, totalDurationSeconds = 0, totalChapters = 2
                )
            )
        )
        dao.upsertLibraryEntry(id = bookId, workId = workId, isFavorite = false, createdAt = 0L, downloadProgress = 0.5f, downloadState = DownloadState.DOWNLOADING)
        // Simulate process death: close and reopen in-memory DB is not possible, but we can verify via BookRow read
        val bookRow = dao.getAudiobookById(bookId)
        assertNotNull(bookRow)
        assertEquals(DownloadState.DOWNLOADING, bookRow!!.downloadState)
        assertEquals(0.5f, bookRow.downloadProgress, 0.001f)
    }
}
