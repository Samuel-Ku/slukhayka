package com.slukhayka.audiobooks.data.downloads

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.data.catalog.SourceCatalog
import com.slukhayka.audiobooks.data.db.AudiobookDao
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.ChapterEntity
import com.slukhayka.audiobooks.data.db.DownloadState
import com.slukhayka.audiobooks.data.db.EditionEntity
import com.slukhayka.audiobooks.data.db.SourceEntity
import com.slukhayka.audiobooks.data.db.SourceTrackEntity
import com.slukhayka.audiobooks.data.db.WorkEntity
import com.slukhayka.audiobooks.data.imports.LibraryImport
import com.slukhayka.audiobooks.data.privacy.PacingParams
import com.slukhayka.audiobooks.data.privacy.PacingPolicy
import com.slukhayka.audiobooks.data.source.DownloadPermissionRecord
import com.slukhayka.audiobooks.data.source.DownloadPermissionVerdict
import com.slukhayka.audiobooks.data.source.HttpFetcher
import com.slukhayka.audiobooks.data.source.SourceDownloadPermissionStore
import com.slukhayka.audiobooks.testing.FakeFetcher
import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #2062 — voluntary next-chapter download over Wi-Fi: only the next chapter,
 * opt-in at the trigger, rechecked at actual start, source policy honored,
 * manual queues untouched, dedup/retry/cancel preserved.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NextChapterAutoDownloadTest {

    private lateinit var context: Context
    private lateinit var db: AudiobookDatabase
    private lateinit var dao: AudiobookDao
    private lateinit var audioDir: File
    private lateinit var refusal: MutableStateFlow<Set<String>>
    private lateinit var permissionFile: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        audioDir = File(context.filesDir, OfflineDownloads.OFFLINE_AUDIO_DIR)
        audioDir.deleteRecursively()
        db = Room.inMemoryDatabaseBuilder(context, AudiobookDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.audiobookDao()
        refusal = MutableStateFlow(emptySet())
        permissionFile = File(context.cacheDir, "next-chapter-permissions-${System.nanoTime()}.tsv")
        permissionFile.delete()
    }

    @After
    fun tearDown() {
        audioDir.deleteRecursively()
        permissionFile.delete()
        db.close()
    }

    private fun downloads(
        fetcher: HttpFetcher,
        pauseFor: suspend (Long) -> Unit = {},
        permissions: SourceDownloadPermissionStore = SourceDownloadPermissionStore(permissionFile),
        nowMillis: () -> Long = { 1_000_000L }
    ): OfflineDownloads {
        val catalog = SourceCatalog(
            dao,
            emptyList(),
            LibraryImport(dao, context, emptyList()),
            sourceAudioRefusal = refusal
        )
        return OfflineDownloads(
            dao,
            context,
            catalog,
            fetcher = fetcher,
            pacing = PacingPolicy(PacingParams(minPauseMillis = 0, maxPauseMillis = 0)),
            pauseFor = pauseFor,
            sourceAudioRefusal = refusal,
            downloadPermissions = permissions,
            nowMillis = nowMillis
        )
    }

    private suspend fun seedBook(
        bookId: String,
        sourceType: String = "soundbooks",
        count: Int = 3,
        urlFor: (Int) -> String = { "https://fixtures.invalid/$bookId/chapter-$it.mp3" }
    ): List<ChapterEntity> {
        val editionId = "ed-$bookId"
        val sourceId = "$sourceType-$bookId"
        val workId = "work-$bookId"
        dao.upsertWork(WorkEntity(id = workId, mergeKey = "merge-$bookId", title = "Book $bookId", author = "Author"))
        dao.insertAudiobooks(
            listOf(
                AudiobookEntity(
                    id = bookId,
                    title = "Book $bookId",
                    author = "Author",
                    narrator = "Narrator",
                    description = "",
                    coverDrawableRes = 0,
                    genre = "",
                    sourceUrl = "https://sound-books.net/book/$bookId",
                    totalChapters = count
                )
            )
        )
        dao.upsertLibraryEntry(bookId, workId, false, 0L, 0f, DownloadState.IDLE)
        dao.insertEdition(
            EditionEntity(id = editionId, workId = workId, narrator = "Narrator", totalChapters = count)
        )
        dao.insertSources(
            listOf(
                SourceEntity(
                    id = sourceId,
                    bookId = bookId,
                    editionId = editionId,
                    type = sourceType,
                    url = "https://sound-books.net/book/$bookId"
                )
            )
        )
        val chapters = (0 until count).map { index ->
            ChapterEntity(
                id = "$bookId-ch-$index",
                bookId = bookId,
                chapterIndex = index,
                title = "Chapter ${index + 1}",
                durationSeconds = 60L,
                editionId = editionId
            )
        }
        dao.insertChapters(chapters)
        dao.insertTracks(
            (0 until count).map { index ->
                SourceTrackEntity(
                    id = "$bookId-tr-$index",
                    sourceId = sourceId,
                    trackIndex = index,
                    url = urlFor(index)
                )
            }
        )
        return chapters
    }

    private suspend fun book(bookId: String) = requireNotNull(dao.getAudiobookById(bookId))

    private suspend fun track(bookId: String, index: Int) =
        dao.getTracksForBookSync(bookId).first { it.trackIndex == index }

    private fun audioBytes(seed: Int = 0x42) = ByteArray(2048) { (seed + it).toByte() }

    @Test
    fun `downloaded next chapter only and leaves the manual queue state untouched`() = runBlocking {
        val chapters = seedBook("book-a")
        val urls = (0..2).map { "https://fixtures.invalid/book-a/chapter-$it.mp3" }
        val fetcher = FakeFetcher(
            sizedStreamResponses = urls.associateWith { audioBytes() to 2048L }
        )
        val downloads = downloads(fetcher)

        val job = downloads.triggerNextChapterAutoDownload("book-a", chapters[1].id, this) { true }
        assertNotNull(job)
        job!!.join()

        assertEquals(listOf(urls[1]), fetcher.sizedStreamRequests.toList())
        assertTrue(track("book-a", 1).isDownloaded)
        assertTrue(File(requireNotNull(track("book-a", 1).localFilePath)).length() > 100)
        assertFalse(track("book-a", 0).isDownloaded)
        assertFalse(track("book-a", 2).isDownloaded)
        assertEquals(DownloadState.IDLE, book("book-a").downloadState)
        assertEquals(1f / 3f, book("book-a").downloadProgress, 0.001f)
        assertFalse(book("book-a").isDownloaded)
        assertTrue("auto download must not invent UI byte progress", downloads.downloadBytesProgress.value.isEmpty())
        assertFalse("auto download must release its active slot", downloads.hasActiveDownload())
    }

    @Test
    fun `opt in off never starts a download`() = runBlocking {
        val chapters = seedBook("book-off")
        val url = "https://fixtures.invalid/book-off/chapter-1.mp3"
        val fetcher = FakeFetcher(sizedStreamResponses = mapOf(url to (audioBytes() to 2048L)))
        val downloads = downloads(fetcher)

        assertNull(downloads.triggerNextChapterAutoDownload("book-off", chapters[1].id, this) { false })

        assertTrue(fetcher.sizedStreamRequests.isEmpty())
        assertFalse(track("book-off", 1).isDownloaded)
        assertFalse(File(audioDir, "${chapters[1].id}.mp3").exists())
        assertEquals(DownloadState.IDLE, book("book-off").downloadState)
        assertEquals(0f, book("book-off").downloadProgress, 0.0f)
    }

    @Test
    fun `eligibility is rechecked at actual start`() = runBlocking {
        val chapters = seedBook("book-start")
        val url = "https://fixtures.invalid/book-start/chapter-1.mp3"
        val fetcher = FakeFetcher(sizedStreamResponses = mapOf(url to (audioBytes() to 2048L)))
        val downloads = downloads(fetcher)
        var calls = 0

        val job = downloads.triggerNextChapterAutoDownload("book-start", chapters[1].id, this) {
            calls++
            calls == 1
        }!!
        job.join()

        assertTrue("actual start must recheck eligibility", calls >= 2)
        assertTrue(fetcher.sizedStreamRequests.isEmpty())
        assertFalse(track("book-start", 1).isDownloaded)
        assertEquals(DownloadState.IDLE, book("book-start").downloadState)
    }

    @Test
    fun `losing eligibility during pacing prevents the network request`() = runBlocking {
        val chapters = seedBook("book-pacing")
        val url = "https://fixtures.invalid/book-pacing/chapter-1.mp3"
        val fetcher = FakeFetcher(sizedStreamResponses = mapOf(url to (audioBytes() to 2048L)))
        var allowed = true
        val downloads = downloads(fetcher, pauseFor = { allowed = false })

        val job = downloads.triggerNextChapterAutoDownload("book-pacing", chapters[1].id, this) { allowed }!!
        job.join()

        assertTrue(fetcher.sizedStreamRequests.isEmpty())
        assertFalse(track("book-pacing", 1).isDownloaded)
        assertEquals(DownloadState.IDLE, book("book-pacing").downloadState)
    }

    @Test
    fun `stream only source is never fetched or saved`() = runBlocking {
        val chapters = seedBook("book-stream", sourceType = "lihtar")
        val url = "https://fixtures.invalid/book-stream/chapter-1.mp3"
        val fetcher = FakeFetcher(sizedStreamResponses = mapOf(url to (audioBytes() to 2048L)))
        val downloads = downloads(fetcher)

        downloads.triggerNextChapterAutoDownload("book-stream", chapters[1].id, this) { true }!!.join()

        assertTrue(fetcher.sizedStreamRequests.isEmpty())
        assertFalse(track("book-stream", 1).isDownloaded)
        assertNull(track("book-stream", 1).localFilePath)
        assertEquals(DownloadState.IDLE, book("book-stream").downloadState)
        assertEquals(0f, book("book-stream").downloadProgress, 0.0f)
    }

    @Test
    fun `live download permission is required and a fresh allow permits the chapter`() = runBlocking {
        val chapters = seedBook("book-live", sourceType = "audiobookmp3")
        val url = "https://fixtures.invalid/book-live/chapter-1.mp3"
        val fetcher = FakeFetcher(sizedStreamResponses = mapOf(url to (audioBytes() to 2048L)))
        val permissions = SourceDownloadPermissionStore(permissionFile)
        permissions.record(DownloadPermissionRecord(DownloadPermissionVerdict.DENIED, 1_000_000L), "audiobookmp3")
        val downloads = downloads(fetcher, permissions = permissions)

        downloads.triggerNextChapterAutoDownload("book-live", chapters[1].id, this) { true }!!.join()
        assertTrue("denied permission must not fetch", fetcher.sizedStreamRequests.isEmpty())
        assertFalse(track("book-live", 1).isDownloaded)

        permissions.record(DownloadPermissionRecord(DownloadPermissionVerdict.ALLOWED, 1_000_000L), "audiobookmp3")
        downloads.triggerNextChapterAutoDownload("book-live", chapters[1].id, this) { true }!!.join()
        assertEquals(listOf(url), fetcher.sizedStreamRequests.toList())
        assertTrue(track("book-live", 1).isDownloaded)
    }

    @Test
    fun `refused source is never fetched or saved`() = runBlocking {
        val chapters = seedBook("book-refused")
        val url = "https://fixtures.invalid/book-refused/chapter-1.mp3"
        val fetcher = FakeFetcher(sizedStreamResponses = mapOf(url to (audioBytes() to 2048L)))
        refusal.value = setOf("soundbooks")
        val downloads = downloads(fetcher)

        downloads.triggerNextChapterAutoDownload("book-refused", chapters[1].id, this) { true }!!.join()

        assertTrue(fetcher.sizedStreamRequests.isEmpty())
        assertFalse(track("book-refused", 1).isDownloaded)
        assertNull(track("book-refused", 1).localFilePath)
        assertEquals(DownloadState.IDLE, book("book-refused").downloadState)
    }

    @Test
    fun `manual paused queue state is not touched or resumed by auto`() = runBlocking {
        val chapters = seedBook("book-paused")
        val url = "https://fixtures.invalid/book-paused/chapter-1.mp3"
        val fetcher = FakeFetcher(sizedStreamResponses = mapOf(url to (audioBytes() to 2048L)))
        dao.updateDownloadStateWithState("book-paused", isDownloaded = false, progress = 0.5f, state = DownloadState.PAUSED)
        val downloads = downloads(fetcher)

        downloads.triggerNextChapterAutoDownload("book-paused", chapters[1].id, this) { true }!!.join()

        assertTrue(fetcher.sizedStreamRequests.isEmpty())
        assertFalse(track("book-paused", 1).isDownloaded)
        assertEquals(DownloadState.PAUSED, book("book-paused").downloadState)
        assertEquals(0.5f, book("book-paused").downloadProgress, 0.001f)
    }

    @Test
    fun `an active manual job blocks auto without cancelling it`() = runBlocking {
        val chapters = seedBook("book-active")
        val url = "https://fixtures.invalid/book-active/chapter-1.mp3"
        val fetcher = FakeFetcher(sizedStreamResponses = mapOf(url to (audioBytes() to 2048L)))
        val downloads = downloads(fetcher)
        val manualJob: Job = launch { awaitCancellation() }
        downloads.registerDownloadJob("book-active", manualJob)
        try {
            downloads.triggerNextChapterAutoDownload("book-active", chapters[1].id, this) { true }!!.join()
            assertTrue(fetcher.sizedStreamRequests.isEmpty())
            assertFalse(track("book-active", 1).isDownloaded)
            assertTrue("manual job must stay untouched", manualJob.isActive)
        } finally {
            manualJob.cancel()
            downloads.unregisterDownloadJob("book-active", manualJob)
        }
    }

    @Test
    fun `url dedup reuses an already downloaded copy without a new request`() = runBlocking {
        val sharedUrl = "https://fixtures.invalid/shared/chapter.mp3"
        seedBook("book-owner", count = 1) { sharedUrl }
        val targetChapters = seedBook("book-target", count = 2) { index ->
            if (index == 1) sharedUrl else "https://fixtures.invalid/book-target/chapter-0.mp3"
        }
        val fetcher = FakeFetcher(sizedStreamResponses = mapOf(sharedUrl to (audioBytes() to 2048L)))
        val downloads = downloads(fetcher)
        downloads.downloadAudiobookOffline("book-owner")
        val ownerPath = requireNotNull(track("book-owner", 0).localFilePath)

        downloads.triggerNextChapterAutoDownload("book-target", targetChapters[1].id, this) { true }!!.join()

        assertEquals(listOf(sharedUrl), fetcher.sizedStreamRequests.toList())
        val shared = track("book-target", 1)
        assertTrue(shared.isDownloaded)
        assertEquals(ownerPath, shared.localFilePath)
        assertEquals(DownloadState.IDLE, book("book-target").downloadState)
        assertEquals(0.5f, book("book-target").downloadProgress, 0.001f)
    }

    @Test
    fun `failed chapter leaves no ready audio and a later trigger retries it`() = runBlocking {
        val chapters = seedBook("book-retry")
        var calls = 0
        val fetcher = object : HttpFetcher() {
            override fun getSizedStreamResult(url: String, extraHeaders: Map<String, String>): SizedStreamResult {
                calls++
                return if (calls == 1) {
                    SizedStreamResult(200, SizedStream(ByteArrayInputStream(ByteArray(2048) { 1 }), 4096L))
                } else {
                    SizedStreamResult(200, SizedStream(ByteArrayInputStream(audioBytes()), 2048L))
                }
            }
        }
        val downloads = downloads(fetcher)

        downloads.triggerNextChapterAutoDownload("book-retry", chapters[1].id, this) { true }!!.join()
        assertFalse(track("book-retry", 1).isDownloaded)
        assertFalse(File(audioDir, "${chapters[1].id}.mp3").exists())
        assertEquals(DownloadState.IDLE, book("book-retry").downloadState)

        downloads.triggerNextChapterAutoDownload("book-retry", chapters[1].id, this) { true }!!.join()
        assertEquals(2, calls)
        assertTrue(track("book-retry", 1).isDownloaded)
        assertTrue(File(audioDir, "${chapters[1].id}.mp3").length() > 100)
    }

    @Test
    fun `cancel stops the auto attempt without turning it into a manual queue item`() = runBlocking {
        val chapters = seedBook("book-cancel")
        val url = "https://fixtures.invalid/book-cancel/chapter-1.mp3"
        val fetcher = FakeFetcher(sizedStreamResponses = mapOf(url to (audioBytes() to 2048L)))
        val entered = CompletableDeferred<Unit>()
        val downloads = downloads(fetcher, pauseFor = {
            entered.complete(Unit)
            awaitCancellation()
        })

        val job = downloads.triggerNextChapterAutoDownload("book-cancel", chapters[1].id, this) { true }!!
        withTimeout(5_000) { entered.await() }
        downloads.cancelDownload("book-cancel")
        job.join()

        assertFalse(job.isActive)
        assertTrue(fetcher.sizedStreamRequests.isEmpty())
        assertFalse(track("book-cancel", 1).isDownloaded)
        assertEquals(DownloadState.IDLE, book("book-cancel").downloadState)
        assertEquals(0f, book("book-cancel").downloadProgress, 0.0f)
    }

    @Test
    fun `manual whole book download still completes after an auto next chapter`() = runBlocking {
        val chapters = seedBook("book-manual")
        val urls = (0..2).map { "https://fixtures.invalid/book-manual/chapter-$it.mp3" }
        val fetcher = FakeFetcher(
            sizedStreamResponses = urls.associateWith { audioBytes() to 2048L }
        )
        val downloads = downloads(fetcher)
        downloads.triggerNextChapterAutoDownload("book-manual", chapters[1].id, this) { true }!!.join()

        downloads.downloadAudiobookOffline("book-manual")

        assertEquals(setOf(urls[0], urls[1], urls[2]), fetcher.sizedStreamRequests.toSet())
        assertTrue(dao.getTracksForBookSync("book-manual").all { it.isDownloaded })
        assertTrue(book("book-manual").isDownloaded)
        assertEquals(1f, book("book-manual").downloadProgress, 0.001f)
        assertEquals(DownloadState.IDLE, book("book-manual").downloadState)
    }
}
