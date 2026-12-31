package com.slukhayka.audiobooks.data.downloads

import com.slukhayka.audiobooks.data.catalog.SourceCatalog
import com.slukhayka.audiobooks.data.db.SourceEntity
import com.slukhayka.audiobooks.data.db.SourceTrackEntity
import com.slukhayka.audiobooks.data.imports.LibraryImport
import com.slukhayka.audiobooks.testing.FakeAudiobookDao
import com.slukhayka.audiobooks.testing.TestDataFactory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * #397 — the partial-offline contract at the module seam: removing ONE
 * chapter's copy keeps the rest on disk, drops the book out of the full
 * "downloaded" state, and the aggregate reports the honest N/M.
 */
class OfflineDownloadsChapterRemovalTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun downloadsWith(dao: FakeAudiobookDao): OfflineDownloads {
        val import = LibraryImport(dao, context = null, sourceAdapters = emptyList())
        val catalog = SourceCatalog(dao, emptyList(), import)
        return OfflineDownloads(dao, context = null, catalog)
    }

    private suspend fun seed(dao: FakeAudiobookDao, bookId: String) {
        dao.insertSources(
            listOf(SourceEntity(id = "s-1", bookId = bookId, editionId = "e-1", type = "fake", url = ""))
        )
        dao.insertTracks(
            listOf(
                SourceTrackEntity("tr-0", "s-1", 0, "https://fixtures.invalid/0.mp3", localFilePath = "/files/0.mp3", isDownloaded = true),
                SourceTrackEntity("tr-1", "s-1", 1, "https://fixtures.invalid/1.mp3", localFilePath = "/files/1.mp3", isDownloaded = true),
                SourceTrackEntity("tr-2", "s-1", 2, "https://fixtures.invalid/2.mp3", localFilePath = "/files/2.mp3", isDownloaded = true)
            )
        )
    }

    @Test
    fun `removing one chapter copy keeps the others and leaves the book partial`() = runBlocking {
        val book = TestDataFactory.dataBooks().first().copy(isDownloaded = true)
        val dao = FakeAudiobookDao(books = listOf(book))
        seed(dao, book.id)

        downloadsWith(dao).removeChapterDownload(book.id, 1)

        val tracks = dao.getTracksForBookSync(book.id)
        val removed = tracks.first { it.trackIndex == 1 }
        assertFalse(removed.isDownloaded)
        assertNull(removed.localFilePath)
        assertTrue(tracks.first { it.trackIndex == 0 }.isDownloaded)
        assertTrue(tracks.first { it.trackIndex == 2 }.isDownloaded)
        // Partial → the book is no longer fully offline.
        assertFalse(dao.getAudiobookById(book.id)?.isDownloaded ?: true)
    }

    @Test
    fun `the aggregate reports downloaded out of total tracks`() = runBlocking {
        val book = TestDataFactory.dataBooks().first().copy(isDownloaded = true)
        val dao = FakeAudiobookDao(books = listOf(book))
        seed(dao, book.id)

        downloadsWith(dao).removeChapterDownload(book.id, 1)

        val count = dao.observeBookDownloadCounts().first().first { it.bookId == book.id }
        assertEquals(3, count.total)
        assertEquals(2, count.downloaded)
    }

    @Test
    fun `removing an already-absent chapter copy changes nothing`() = runBlocking {
        val book = TestDataFactory.dataBooks().first().copy(isDownloaded = true)
        val dao = FakeAudiobookDao(books = listOf(book))
        seed(dao, book.id)

        downloadsWith(dao).removeChapterDownload(book.id, 9)

        assertEquals(3, dao.getTracksForBookSync(book.id).count { it.isDownloaded })
    }

    private fun localTrack(
        id: String = "local-tr-0",
        sourceId: String = "local-1",
        trackIndex: Int = 0
    ) = SourceTrackEntity(
        id = id,
        sourceId = sourceId,
        trackIndex = trackIndex,
        url = "content://tree/books/01.mp3",
        localFilePath = null,
        contentHash = "localhash",
        isDownloaded = true
    )

    @Test
    fun `chapter removal leaves the listeners own local track untouched`() = runBlocking {
        val book = TestDataFactory.dataBooks().first().copy(isDownloaded = true)
        val dao = FakeAudiobookDao(books = listOf(book))
        dao.insertSources(
            listOf(SourceEntity(id = "local-1", bookId = book.id, editionId = "e-1", type = "local", url = "content://tree/books"))
        )
        val local = localTrack()
        dao.insertTracks(listOf(local))

        downloadsWith(dao).removeChapterDownload(book.id, 0)

        assertEquals(listOf(local), dao.getTracksForBookSync(book.id))
        assertTrue(dao.getAudiobookById(book.id)?.isDownloaded ?: false)
    }

    @Test
    fun `chapter removal in a mixed work keeps local track and removes the downloaded remote copy`() = runBlocking {
        val book = TestDataFactory.dataBooks().first().copy(isDownloaded = true)
        val dao = FakeAudiobookDao(books = listOf(book))
        dao.insertSources(
            listOf(
                SourceEntity(id = "local-1", bookId = book.id, editionId = "e-1", type = "local", url = "content://tree/books"),
                SourceEntity(id = "remote-1", bookId = book.id, editionId = "e-1", type = "fake", url = "https://fixtures.invalid/book")
            )
        )
        val local = localTrack()
        val remote = SourceTrackEntity(
            "remote-tr-0", "remote-1", 0,
            "https://fixtures.invalid/0.mp3",
            localFilePath = "/files/0.mp3",
            contentHash = "remotehash",
            isDownloaded = true
        )
        dao.insertTracks(listOf(local, remote))

        downloadsWith(dao).removeChapterDownload(book.id, 0)

        val after = dao.getTracksForBookSync(book.id).associateBy { it.id }
        assertEquals(local, after["local-tr-0"])
        val removed = after.getValue("remote-tr-0")
        assertFalse(removed.isDownloaded)
        assertNull(removed.localFilePath)
        assertNull(removed.contentHash)
    }

    @Test
    fun `whole-book removal leaves a local-only import and its hash intact`() = runBlocking {
        val book = TestDataFactory.dataBooks().first().copy(isDownloaded = true)
        val dao = FakeAudiobookDao(books = listOf(book))
        dao.insertSources(
            listOf(SourceEntity(id = "local-1", bookId = book.id, editionId = "e-1", type = "local", url = "content://tree/books"))
        )
        val local = localTrack()
        dao.insertTracks(listOf(local))

        downloadsWith(dao).removeOfflineDownload(book.id)

        assertEquals(listOf(local), dao.getTracksForBookSync(book.id))
        assertTrue(dao.getAudiobookById(book.id)?.isDownloaded ?: false)
    }

    @Test
    fun `whole-book removal in a mixed work deletes remote copies and keeps local tracks`() = runBlocking {
        val book = TestDataFactory.dataBooks().first().copy(isDownloaded = true)
        val dao = FakeAudiobookDao(books = listOf(book))
        dao.insertSources(
            listOf(
                SourceEntity(id = "local-1", bookId = book.id, editionId = "e-1", type = "local", url = "content://tree/books"),
                SourceEntity(id = "remote-1", bookId = book.id, editionId = "e-1", type = "fake", url = "https://fixtures.invalid/book")
            )
        )
        val file = File(folder.root, "remote-0.mp3").apply { writeBytes(ByteArray(256)) }
        val local = localTrack()
        val remote = SourceTrackEntity(
            "remote-tr-0", "remote-1", 0,
            "https://fixtures.invalid/0.mp3",
            localFilePath = file.absolutePath,
            contentHash = "remotehash",
            isDownloaded = true
        )
        dao.insertTracks(listOf(local, remote))

        downloadsWith(dao).removeOfflineDownload(book.id)

        assertFalse("the remote copy file is deleted", file.exists())
        val after = dao.getTracksForBookSync(book.id).associateBy { it.id }
        assertEquals(local, after["local-tr-0"])
        val removed = after.getValue("remote-tr-0")
        assertFalse(removed.isDownloaded)
        assertNull(removed.localFilePath)
        assertNull(removed.contentHash)
        assertFalse(dao.getAudiobookById(book.id)?.isDownloaded ?: true)
    }
}
