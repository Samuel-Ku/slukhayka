package com.slukhayka.audiobooks.data.downloads

import com.slukhayka.audiobooks.data.catalog.SourceCatalog
import com.slukhayka.audiobooks.data.contentHashOf
import com.slukhayka.audiobooks.data.db.AudiobookDao
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.ChapterEntity
import com.slukhayka.audiobooks.data.db.EditionEntity
import com.slukhayka.audiobooks.data.db.SourceEntity
import com.slukhayka.audiobooks.data.db.SourceTrackEntity
import com.slukhayka.audiobooks.data.imports.LibraryImport
import com.slukhayka.audiobooks.data.privacy.PacingParams
import com.slukhayka.audiobooks.data.privacy.PacingPolicy
import com.slukhayka.audiobooks.data.source.HttpFetcher
import com.slukhayka.audiobooks.testing.FakeAudiobookDao
import com.slukhayka.audiobooks.testing.FakeFetcher
import java.io.ByteArrayInputStream
import java.io.File
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * #2062 — the local-copy hint must be published inside the same ownership
 * transition that commits the track path, and removal must invalidate that
 * transition so a late publication can never resurrect a removed path.
 */
class LocalCopyFreshnessOwnershipTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class RacingDao(
        private val delegate: FakeAudiobookDao,
        private val scope: CoroutineScope,
        private val triggerTrackId: String,
        private val triggerPath: String,
        private val joinAtHash: Boolean,
        private val joinAtLookup: Boolean,
        private val onRemove: suspend () -> Unit
    ) : AudiobookDao by delegate {
        private var armed = true
        var removeJob: Job? = null

        override suspend fun updateTrackDownloadState(trackId: String, isDownloaded: Boolean, filePath: String?) {
            delegate.updateTrackDownloadState(trackId, isDownloaded, filePath)
            if (armed && trackId == triggerTrackId && isDownloaded && filePath == triggerPath) {
                armed = false
                removeJob = scope.launch(start = CoroutineStart.UNDISPATCHED) { onRemove() }
            }
        }

        override suspend fun updateTrackContentHash(trackId: String, hash: String?) {
            delegate.updateTrackContentHash(trackId, hash)
            if (joinAtHash && trackId == triggerTrackId && hash != null) {
                removeJob?.join()
            }
        }

        override suspend fun getTrackLocalFilePath(bookId: String, trackId: String): String? {
            val path = delegate.getTrackLocalFilePath(bookId, trackId)
            if (joinAtLookup && trackId == triggerTrackId && path != null) {
                removeJob?.join()
            }
            return path
        }
    }

    private fun audioBytes() = ByteArray(2048) { (0x42 + it).toByte() }

    private fun audioDir() = File(tempFolder.root, OfflineDownloads.OFFLINE_AUDIO_DIR)

    private suspend fun seedBook(
        dao: FakeAudiobookDao,
        bookId: String,
        chapterCount: Int = 1,
        baseUrl: String = "https://sound-books.net/$bookId"
    ) {
        dao.insertAudiobooks(
            listOf(
                AudiobookEntity(
                    id = bookId,
                    title = "Книга $bookId",
                    author = "Автор",
                    narrator = "Читець",
                    description = "",
                    coverDrawableRes = 0,
                    sourceUrl = baseUrl,
                    genre = ""
                )
            )
        )
        val editionId = "ed-$bookId"
        dao.insertEdition(
            EditionEntity(id = editionId, workId = bookId, narrator = "Читець", totalChapters = chapterCount)
        )
        dao.insertChapters(
            (0 until chapterCount).map { index ->
                ChapterEntity(
                    id = "$bookId-ch$index",
                    bookId = bookId,
                    chapterIndex = index,
                    title = "Розділ ${index + 1}",
                    durationSeconds = 60L,
                    editionId = editionId
                )
            }
        )
        dao.insertSources(
            listOf(
                SourceEntity(
                    id = "sb-$bookId",
                    bookId = bookId,
                    editionId = editionId,
                    type = "soundbooks",
                    url = baseUrl
                )
            )
        )
    }

    private suspend fun addTrack(
        dao: FakeAudiobookDao,
        bookId: String,
        index: Int,
        url: String,
        localFilePath: String? = null,
        isDownloaded: Boolean = false,
        contentHash: String? = null
    ): String {
        val trackId = "sb-$bookId-tr$index"
        dao.insertTracks(
            listOf(
                SourceTrackEntity(
                    id = trackId,
                    sourceId = "sb-$bookId",
                    trackIndex = index,
                    url = url,
                    localFilePath = localFilePath,
                    isDownloaded = isDownloaded,
                    contentHash = contentHash
                )
            )
        )
        return trackId
    }

    private fun downloads(dao: AudiobookDao, fetcher: HttpFetcher = FakeFetcher()): OfflineDownloads {
        val imports = LibraryImport(dao, null, emptyList())
        val catalog = SourceCatalog(dao, emptyList(), imports)
        return OfflineDownloads(
            dao = dao,
            context = null,
            sourceCatalog = catalog,
            fetcher = fetcher,
            pacing = PacingPolicy(PacingParams(0, 0, 1000, 60_000), Random(0)),
            pauseFor = {},
            downloadDispatcher = Dispatchers.Unconfined,
            filesDirOverride = tempFolder.root
        )
    }

    private suspend fun TestScope.finishRace(racing: RacingDao, downloads: OfflineDownloads, bookId: String) {
        downloads.downloadAudiobookOffline(bookId)
        racing.removeJob?.join()
    }

    private fun assertHintGone(bookId: String, trackId: String) {
        assertNull(
            "a removed copy must not leave a reusable local hint",
            LocalCopyFreshness.pathFor(bookId, trackId)
        )
    }

    @Test
    fun `fresh download publication cannot outlive a racing removal`() = runTest {
        val dao = FakeAudiobookDao()
        val bookId = "lc-normal-race"
        val base = "https://sound-books.net/$bookId"
        seedBook(dao, bookId, baseUrl = base)
        val trackId = addTrack(dao, bookId, 0, "$base/0.mp3")
        val target = File(audioDir(), "$bookId-ch0.mp3").absolutePath
        val url = "$base/0.mp3"
        val bytes = audioBytes()
        val fetcher = FakeFetcher(
            sizedStreamResponses = mapOf(url to (bytes to bytes.size.toLong()))
        )

        lateinit var downloads: OfflineDownloads
        val racing = RacingDao(
            delegate = dao,
            scope = this,
            triggerTrackId = trackId,
            triggerPath = target,
            joinAtHash = true,
            joinAtLookup = false,
            onRemove = { downloads.removeChapterDownload(bookId, 0) }
        )
        downloads = downloads(racing, fetcher)

        finishRace(racing, downloads, bookId)

        assertHintGone(bookId, trackId)
        val track = requireNotNull(dao.getTrackById(trackId))
        assertFalse(track.isDownloaded)
        assertNull(track.localFilePath)
    }

    @Test
    fun `url reuse publication cannot outlive a racing removal`() = runTest {
        val dao = FakeAudiobookDao()
        val bookId = "lc-reuse-race"
        val otherBookId = "lc-reuse-other"
        seedBook(dao, bookId)
        seedBook(dao, otherBookId)
        val shared = File(tempFolder.root, "shared-reuse.mp3")
        shared.writeBytes(audioBytes())
        val url = "https://sound-books.net/$bookId/0.mp3"
        addTrack(
            dao,
            otherBookId,
            0,
            url,
            localFilePath = shared.absolutePath,
            isDownloaded = true
        )
        val trackId = addTrack(dao, bookId, 0, url)

        lateinit var downloads: OfflineDownloads
        val racing = RacingDao(
            delegate = dao,
            scope = this,
            triggerTrackId = trackId,
            triggerPath = shared.absolutePath,
            joinAtHash = false,
            joinAtLookup = true,
            onRemove = { downloads.removeChapterDownload(bookId, 0) }
        )
        downloads = downloads(racing)

        finishRace(racing, downloads, bookId)

        assertHintGone(bookId, trackId)
        val track = requireNotNull(dao.getTrackById(trackId))
        assertFalse(track.isDownloaded)
        assertNull(track.localFilePath)
        assertTrue("the other owner keeps the shared file", shared.isFile)
        assertTrue(dao.getTrackById("sb-$otherBookId-tr0")?.isDownloaded == true)
    }

    @Test
    fun `hash sharing publication cannot outlive a racing removal`() = runTest {
        val dao = FakeAudiobookDao()
        val bookId = "lc-hash-race"
        val otherBookId = "lc-hash-other"
        seedBook(dao, bookId)
        seedBook(dao, otherBookId)
        val bytes = audioBytes()
        val hash = contentHashOf(ByteArrayInputStream(bytes))
        val shared = File(tempFolder.root, "shared-hash.mp3")
        shared.writeBytes(bytes)
        addTrack(
            dao,
            otherBookId,
            0,
            "https://sound-books.net/$otherBookId/0.mp3",
            localFilePath = shared.absolutePath,
            isDownloaded = true,
            contentHash = hash
        )
        val url = "https://sound-books.net/$bookId/0.mp3"
        val trackId = addTrack(dao, bookId, 0, url)
        val fetcher = FakeFetcher(
            sizedStreamResponses = mapOf(url to (bytes to bytes.size.toLong()))
        )

        lateinit var downloads: OfflineDownloads
        val racing = RacingDao(
            delegate = dao,
            scope = this,
            triggerTrackId = trackId,
            triggerPath = shared.absolutePath,
            joinAtHash = false,
            joinAtLookup = true,
            onRemove = { downloads.removeChapterDownload(bookId, 0) }
        )
        downloads = downloads(racing, fetcher)

        finishRace(racing, downloads, bookId)

        assertHintGone(bookId, trackId)
        val track = requireNotNull(dao.getTrackById(trackId))
        assertFalse(track.isDownloaded)
        assertNull(track.localFilePath)
        assertTrue("the other owner keeps the shared file", shared.isFile)
        assertTrue(dao.getTrackById("sb-$otherBookId-tr0")?.isDownloaded == true)
    }

    @Test
    fun `url reuse records the adopted local path`() = runTest {
        val dao = FakeAudiobookDao()
        val bookId = "lc-reuse-publish"
        val otherBookId = "lc-reuse-publish-other"
        seedBook(dao, bookId)
        seedBook(dao, otherBookId)
        val shared = File(tempFolder.root, "shared-reuse-publish.mp3")
        shared.writeBytes(audioBytes())
        val url = "https://sound-books.net/$bookId/0.mp3"
        addTrack(dao, otherBookId, 0, url, localFilePath = shared.absolutePath, isDownloaded = true)
        val trackId = addTrack(dao, bookId, 0, url)

        downloads(dao).downloadAudiobookOffline(bookId)

        assertEquals(shared.absolutePath, LocalCopyFreshness.pathFor(bookId, trackId))
    }

    @Test
    fun `hash sharing records the adopted local path`() = runTest {
        val dao = FakeAudiobookDao()
        val bookId = "lc-hash-publish"
        val otherBookId = "lc-hash-publish-other"
        seedBook(dao, bookId)
        seedBook(dao, otherBookId)
        val bytes = audioBytes()
        val hash = contentHashOf(ByteArrayInputStream(bytes))
        val shared = File(tempFolder.root, "shared-hash-publish.mp3")
        shared.writeBytes(bytes)
        addTrack(
            dao,
            otherBookId,
            0,
            "https://sound-books.net/$otherBookId/0.mp3",
            localFilePath = shared.absolutePath,
            isDownloaded = true,
            contentHash = hash
        )
        val url = "https://sound-books.net/$bookId/0.mp3"
        val trackId = addTrack(dao, bookId, 0, url)
        val fetcher = FakeFetcher(sizedStreamResponses = mapOf(url to (bytes to bytes.size.toLong())))

        downloads(dao, fetcher).downloadAudiobookOffline(bookId)

        assertEquals(shared.absolutePath, LocalCopyFreshness.pathFor(bookId, trackId))
    }

    @Test
    fun `post-book adoption records the adopted local path`() = runTest {
        val dao = FakeAudiobookDao()
        val bookId = "lc-postbook-publish"
        val otherBookId = "lc-postbook-publish-other"
        seedBook(dao, bookId)
        seedBook(dao, otherBookId)
        val bytes = audioBytes()
        val hash = contentHashOf(ByteArrayInputStream(bytes))
        val shared = File(tempFolder.root, "shared-postbook-publish.mp3")
        shared.writeBytes(bytes)
        audioDir().mkdirs()
        val target = File(audioDir(), "$bookId-ch0.mp3")
        target.writeBytes(bytes)
        addTrack(
            dao,
            otherBookId,
            0,
            "https://sound-books.net/$otherBookId/0.mp3",
            localFilePath = shared.absolutePath,
            isDownloaded = true,
            contentHash = hash
        )
        val trackId = addTrack(
            dao,
            bookId,
            0,
            "https://sound-books.net/$bookId/0.mp3",
            localFilePath = target.absolutePath,
            isDownloaded = true,
            contentHash = hash
        )

        downloads(dao).downloadAudiobookOffline(bookId)

        assertEquals(shared.absolutePath, LocalCopyFreshness.pathFor(bookId, trackId))
    }

    @Test
    fun `post-book adoption publication cannot outlive a racing removal`() = runTest {
        val dao = FakeAudiobookDao()
        val bookId = "lc-postbook-race"
        val otherBookId = "lc-postbook-other"
        seedBook(dao, bookId)
        seedBook(dao, otherBookId)
        val bytes = audioBytes()
        val hash = contentHashOf(ByteArrayInputStream(bytes))
        val shared = File(tempFolder.root, "shared-postbook.mp3")
        shared.writeBytes(bytes)
        val target = File(audioDir(), "$bookId-ch0.mp3")
        audioDir().mkdirs()
        target.writeBytes(bytes)
        // Fake DAO returns the first row with the hash; the other book is first
        // so the post-book loop adopts its file instead of itself.
        addTrack(
            dao,
            otherBookId,
            0,
            "https://sound-books.net/$otherBookId/0.mp3",
            localFilePath = shared.absolutePath,
            isDownloaded = true,
            contentHash = hash
        )
        val trackId = addTrack(
            dao,
            bookId,
            0,
            "https://sound-books.net/$bookId/0.mp3",
            localFilePath = target.absolutePath,
            isDownloaded = true,
            contentHash = hash
        )

        lateinit var downloads: OfflineDownloads
        val racing = RacingDao(
            delegate = dao,
            scope = this,
            triggerTrackId = trackId,
            triggerPath = shared.absolutePath,
            joinAtHash = false,
            joinAtLookup = true,
            onRemove = { downloads.removeChapterDownload(bookId, 0) }
        )
        downloads = downloads(racing)

        finishRace(racing, downloads, bookId)

        assertHintGone(bookId, trackId)
        val track = requireNotNull(dao.getTrackById(trackId))
        assertFalse(track.isDownloaded)
        assertNull(track.localFilePath)
        assertTrue("the other owner keeps the shared file", shared.isFile)
        assertTrue(dao.getTrackById("sb-$otherBookId-tr0")?.isDownloaded == true)
    }
}
