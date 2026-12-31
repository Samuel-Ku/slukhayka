package com.slukhayka.audiobooks.ui

import android.os.Looper
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.App
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.SourceEntity
import com.slukhayka.audiobooks.data.db.SourceTrackEntity
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MainViewModelDownloadedIndicesTest {

    @Test
    fun `removable downloaded indices exclude local own tracks and keep remote copies`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<App>()
        val dao = app.audiobookDao
        val bookId = "download-guard-book"
        dao.deleteTracksForBook(bookId)
        dao.deleteSourcesForBook(bookId)
        dao.deleteAudiobook(bookId)
        val book = AudiobookEntity(
            id = bookId,
            title = "Змішаний твір",
            author = "Автор",
            narrator = "Читець",
            description = "",
            coverDrawableRes = 0,
            genre = "",
            sourceUrl = "",
            isDownloaded = true
        )
        dao.insertAudiobooks(listOf(book))
        dao.insertSources(
            listOf(
                SourceEntity(
                    id = "download-local-source",
                    bookId = bookId,
                    type = "local",
                    url = "content://tree/books"
                ),
                SourceEntity(
                    id = "download-remote-source",
                    bookId = bookId,
                    type = "web",
                    url = "https://fixtures.invalid/book"
                )
            )
        )
        dao.insertTracks(
            listOf(
                SourceTrackEntity(
                    id = "download-local-tr",
                    sourceId = "download-local-source",
                    trackIndex = 0,
                    url = "content://tree/books/01.mp3",
                    localFilePath = null,
                    contentHash = "localhash",
                    isDownloaded = true
                ),
                SourceTrackEntity(
                    id = "download-remote-tr",
                    sourceId = "download-remote-source",
                    trackIndex = 1,
                    url = "https://fixtures.invalid/01.mp3",
                    localFilePath = "/files/01.mp3",
                    contentHash = "remotehash",
                    isDownloaded = true
                ),
                SourceTrackEntity(
                    id = "download-missing-tr",
                    sourceId = "download-remote-source",
                    trackIndex = 2,
                    url = "https://fixtures.invalid/02.mp3",
                    isDownloaded = false
                )
            )
        )
        val viewModel = MainViewModel(app)
        val collector = viewModel.viewModelScope.launch { viewModel.selectedBookDownloadedIndices.collect {} }
        try {
            viewModel.selectBook(bookId)
            val deadline = System.nanoTime() + 5_000_000_000L
            while (System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                if (viewModel.selectedBookDownloadedIndices.value == setOf(1)) break
                Thread.sleep(10)
            }
            assertEquals(
                "local own track is not a removable download; downloaded remote copy stays",
                setOf(1),
                viewModel.selectedBookDownloadedIndices.value
            )
        } finally {
            viewModel.selectBook(null)
            collector.cancel()
            viewModel.viewModelScope.cancel()
            dao.deleteTracksForBook(bookId)
            dao.deleteSourcesForBook(bookId)
            dao.deleteAudiobook(bookId)
        }
    }
}
