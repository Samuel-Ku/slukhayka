package com.slukhayka.audiobooks.data.downloads

import android.content.Context
import android.net.Uri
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
import com.slukhayka.audiobooks.data.listening.ListeningStateStore
import com.slukhayka.audiobooks.data.privacy.PacingParams
import com.slukhayka.audiobooks.data.privacy.PacingPolicy
import com.slukhayka.audiobooks.data.source.HttpFetcher
import com.slukhayka.audiobooks.player.AudioPlayerManager
import com.slukhayka.audiobooks.player.RecordingPlayerFactory
import com.slukhayka.audiobooks.testing.FakeFetcher
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #2062 — production-path regression: the player loads its chapter→track
 * queue while every track is still remote, the next chapter's local copy
 * appears after playback started, the network is gone, and next/seek must
 * still resolve the fresh local file without reopening the book or replacing
 * the player engine.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [36])
class NextChapterOfflineQueueTest {

    private val dispatcher = StandardTestDispatcher()

    private lateinit var context: Context
    private lateinit var db: AudiobookDatabase
    private lateinit var dao: AudiobookDao
    private lateinit var catalog: SourceCatalog
    private lateinit var listeningState: ListeningStateStore
    private lateinit var audioDir: File
    private val refusal = MutableStateFlow<Set<String>>(emptySet())

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        context = ApplicationProvider.getApplicationContext()
        audioDir = File(context.filesDir, OfflineDownloads.OFFLINE_AUDIO_DIR)
        audioDir.deleteRecursively()
        db = Room.inMemoryDatabaseBuilder(context, AudiobookDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.audiobookDao()
        catalog = SourceCatalog(
            dao,
            emptyList(),
            LibraryImport(dao, context, emptyList()),
            sourceAudioRefusal = refusal
        )
        listeningState = ListeningStateStore(dao, dispatcher)
    }

    @After
    fun tearDown() {
        audioDir.deleteRecursively()
        db.close()
        Dispatchers.resetMain()
    }

    private fun downloads(fetcher: HttpFetcher): OfflineDownloads = OfflineDownloads(
        dao,
        context,
        catalog,
        fetcher = fetcher,
        pacing = PacingPolicy(PacingParams(minPauseMillis = 0, maxPauseMillis = 0)),
        pauseFor = {},
        sourceAudioRefusal = refusal,
        nowMillis = { 1_000_000L }
    )

    private fun manager(factory: RecordingPlayerFactory): AudioPlayerManager = AudioPlayerManager(
        context,
        listeningState,
        catalog::getPlayableChapters,
        injectedPlayerFactory = factory,
        ioDispatcher = dispatcher,
        widgetSyncEnabled = false,
        now = { 1_000_000L }
    )

    private suspend fun seedBook(bookId: String, count: Int = 3): List<ChapterEntity> {
        val editionId = "ed-$bookId"
        val sourceId = "soundbooks-$bookId"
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
                    type = "soundbooks",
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
                    url = "https://fixtures.invalid/$bookId/chapter-$index.mp3"
                )
            }
        )
        return chapters
    }

    private fun audioBytes() = ByteArray(2048) { (0x42 + it).toByte() }

    private suspend fun kotlinx.coroutines.test.TestScope.loadRemotePlayback(
        bookId: String,
        factory: RecordingPlayerFactory,
        manager: AudioPlayerManager
    ) {
        val playable = catalog.getPlayableChapters(bookId)
        assertTrue("all tracks start remote", playable.all { it.track?.localFilePath == null })
        manager.loadAndPlayBook(
            requireNotNull(dao.getAudiobookById(bookId)).toAudiobookEntity(),
            playable.map { it.chapter },
            playable = playable,
            initialChapterIndex = 0,
            autoPlay = true
        )
        val engine = factory.current
        assertEquals("https://fixtures.invalid/$bookId/chapter-0.mp3", engine.lastMediaItemUri)
        engine.simulateReady(60_000L)
        engine.simulatePlayback(9_000L)
        advanceTimeBy(1_000L)
        runCurrent()
        assertTrue(manager.playerState.value.isPlaying)
        assertEquals(0, manager.playerState.value.currentChapterIndex)
    }

    @Test
    fun `next chapter after auto download plays the local copy with network gone`() = runTest(dispatcher) {
        val bookId = "book-next-offline"
        val chapters = seedBook(bookId)
        val nextUrl = "https://fixtures.invalid/$bookId/chapter-1.mp3"
        val fetcher = FakeFetcher(sizedStreamResponses = mapOf(nextUrl to (audioBytes() to 2048L)))
        val downloads = downloads(fetcher)
        val factory = RecordingPlayerFactory()
        val manager = manager(factory)
        try {
            loadRemotePlayback(bookId, factory, manager)
            val engine = factory.current

            val job = downloads.triggerNextChapterAutoDownload(bookId, chapters[1].id, this) { true }
            assertNotNull("auto-download must start", job)
            job!!.join()

            val localPath = requireNotNull(
                dao.getTracksForBookSync(bookId).first { it.trackIndex == 1 }.localFilePath
            )
            assertTrue(File(localPath).isFile)
            assertEquals(listOf(nextUrl), fetcher.sizedStreamRequests.toList())
            assertEquals("download must not restart the open player", 0, manager.playerState.value.currentChapterIndex)
            assertEquals("download must keep the same engine", 1, factory.engines.size)
            assertTrue(engine.isPlaying)

            // Network is gone: the next chapter must resolve the local copy.
            manager.nextChapter()
            runCurrent()
            val expectedUri = Uri.fromFile(File(localPath)).toString()
            assertEquals(expectedUri, engine.lastMediaItemUri)
            assertNotEquals(nextUrl, engine.lastMediaItemUri)
            assertEquals(1, manager.playerState.value.currentChapterIndex)
            assertEquals(1, factory.engines.size)
            assertEquals("no remote request is made for the next chapter", listOf(nextUrl), fetcher.sizedStreamRequests.toList())

            engine.simulateReady(60_000L)
            assertEquals("Offline Local File", manager.playerState.value.audioEngineMode)
            assertTrue(manager.playerState.value.isPlaying)
        } finally {
            manager.release()
        }
    }

    @Test
    fun `paused seek into the next chapter uses the local copy and keeps pause and position`() =
        runTest(dispatcher) {
            val bookId = "book-seek-offline"
            val chapters = seedBook(bookId)
            val nextUrl = "https://fixtures.invalid/$bookId/chapter-1.mp3"
            val fetcher = FakeFetcher(sizedStreamResponses = mapOf(nextUrl to (audioBytes() to 2048L)))
            val downloads = downloads(fetcher)
            val factory = RecordingPlayerFactory()
            val manager = manager(factory)
            try {
                loadRemotePlayback(bookId, factory, manager)
                val engine = factory.current
                manager.pause()
                runCurrent()
                assertFalse(manager.playerState.value.isPlaying)

                downloads.triggerNextChapterAutoDownload(bookId, chapters[1].id, this) { true }!!.join()
                val localPath = requireNotNull(
                    dao.getTracksForBookSync(bookId).first { it.trackIndex == 1 }.localFilePath
                )
                val expectedUri = Uri.fromFile(File(localPath)).toString()

                manager.seekTo(59_000L)
                runCurrent()
                manager.skipForward(30)
                runCurrent()
                assertEquals(expectedUri, engine.lastMediaItemUri)
                assertNotEquals(nextUrl, engine.lastMediaItemUri)
                assertEquals(1, manager.playerState.value.currentChapterIndex)
                assertEquals(29_000L, manager.playerState.value.currentPositionMs)
                assertFalse("pause survives the seek into the next chapter", manager.playerState.value.isPlaying)

                engine.simulateReady(60_000L)
                runCurrent()
                assertEquals("Offline Local File", manager.playerState.value.audioEngineMode)
                assertFalse(manager.playerState.value.isPlaying)
                assertEquals(29_000L, engine.currentPosition)

                manager.play()
                runCurrent()
                assertTrue(manager.playerState.value.isPlaying)
                assertEquals(expectedUri, engine.lastMediaItemUri)
                assertEquals(1, factory.engines.size)
            } finally {
                manager.release()
            }
        }

    @Test
    fun `shared local copy is not replayed after its owner removes the chapter and reprepare`() =
        runTest(dispatcher) {
            val bookId = "book-shared-refreshed"
            val otherBookId = "book-shared-refreshed-owner"
            val chapters = seedBook(bookId, count = 2)
            seedBook(otherBookId, count = 1)
            val shared = File(audioDir, "${chapters[1].id}.mp3")
            audioDir.mkdirs()
            shared.writeBytes(audioBytes())
            val otherTrack = dao.getTracksForBookSync(otherBookId).single()
            dao.updateTrackDownloadState(otherTrack.id, isDownloaded = true, filePath = shared.absolutePath)

            val nextUrl = "https://fixtures.invalid/$bookId/chapter-1.mp3"
            val downloads = downloads(FakeFetcher())
            val factory = RecordingPlayerFactory()
            val manager = manager(factory)
            try {
                loadRemotePlayback(bookId, factory, manager)
                val engine = factory.current
                downloads.triggerNextChapterAutoDownload(bookId, chapters[1].id, this) { true }!!.join()
                assertEquals(
                    shared.absolutePath,
                    dao.getTracksForBookSync(bookId).first { it.trackIndex == 1 }.localFilePath
                )

                manager.nextChapter()
                runCurrent()
                val sharedUri = Uri.fromFile(shared).toString()
                assertEquals("prepare picks the fresh local copy", sharedUri, engine.lastMediaItemUri)
                assertEquals(1, manager.playerState.value.currentChapterIndex)
                val queuedAfterPrepare = manager.playableTracksForCast().first { it.chapter.id == chapters[1].id }
                assertNull("prepare must not rewrite the load-time queue snapshot", queuedAfterPrepare.track?.localFilePath)

                downloads.removeChapterDownload(bookId, 1)
                val removed = dao.getTracksForBookSync(bookId).first { it.trackIndex == 1 }
                assertFalse("removed owner no longer has a local copy", removed.isDownloaded)
                assertNull(removed.localFilePath)
                assertTrue("the other book still owns the shared file", shared.isFile)
                assertTrue(dao.getTracksForBookSync(otherBookId).single().isDownloaded)

                manager.prepareChapter(1, startPositionMs = 0L, autoPlay = false)
                runCurrent()
                assertNotEquals(
                    "a removed shared copy must not be replayed",
                    sharedUri,
                    engine.lastMediaItemUri
                )
                assertEquals(nextUrl, engine.lastMediaItemUri)
            } finally {
                manager.release()
            }
        }

    @Test
    fun `already local snapshot stops using a shared copy after its owner removes it`() =
        runTest(dispatcher) {
            val bookId = "book-shared-snapshot"
            val otherBookId = "book-shared-snapshot-owner"
            val chapters = seedBook(bookId, count = 1)
            seedBook(otherBookId, count = 1)
            val shared = File(audioDir, "${chapters[0].id}.mp3")
            audioDir.mkdirs()
            shared.writeBytes(audioBytes())
            val ownTrack = dao.getTracksForBookSync(bookId).single()
            dao.updateTrackDownloadState(ownTrack.id, isDownloaded = true, filePath = shared.absolutePath)
            val otherTrack = dao.getTracksForBookSync(otherBookId).single()
            dao.updateTrackDownloadState(otherTrack.id, isDownloaded = true, filePath = shared.absolutePath)

            val downloads = downloads(FakeFetcher())
            val factory = RecordingPlayerFactory()
            val manager = manager(factory)
            try {
                val playable = catalog.getPlayableChapters(bookId)
                assertEquals(shared.absolutePath, playable.single().track?.localFilePath)
                manager.loadAndPlayBook(
                    requireNotNull(dao.getAudiobookById(bookId)).toAudiobookEntity(),
                    playable.map { it.chapter },
                    playable = playable,
                    initialChapterIndex = 0,
                    autoPlay = true
                )
                val engine = factory.current
                val sharedUri = Uri.fromFile(shared).toString()
                assertEquals(sharedUri, engine.lastMediaItemUri)
                engine.simulateReady(60_000L)
                engine.simulatePlayback(9_000L)
                advanceTimeBy(1_000L)
                runCurrent()

                downloads.removeChapterDownload(bookId, 0)
                assertFalse(dao.getTracksForBookSync(bookId).single().isDownloaded)
                assertTrue("the other book still owns the shared file", shared.isFile)
                assertTrue(dao.getTracksForBookSync(otherBookId).single().isDownloaded)

                manager.prepareChapter(0, startPositionMs = 0L, autoPlay = false)
                runCurrent()
                assertNotEquals(
                    "a removed shared copy must not be replayed from the snapshot",
                    sharedUri,
                    engine.lastMediaItemUri
                )
                assertEquals("https://fixtures.invalid/$bookId/chapter-0.mp3", engine.lastMediaItemUri)
            } finally {
                manager.release()
            }
        }
}
