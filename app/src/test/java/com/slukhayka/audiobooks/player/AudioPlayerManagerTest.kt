package com.slukhayka.audiobooks.player

import android.content.Context
import androidx.core.net.toUri
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.data.catalog.SourceCatalog
import com.slukhayka.audiobooks.data.catalog.PlaybackFallbackResolver
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.AudiobookDao
import com.slukhayka.audiobooks.data.db.PlaybackProgressEntity
import com.slukhayka.audiobooks.data.db.ChapterEntity
import com.slukhayka.audiobooks.data.db.PlaybackEventKind
import com.slukhayka.audiobooks.data.listening.ListeningStateStore
import com.slukhayka.audiobooks.testing.FakeAudiobookDao
import com.slukhayka.audiobooks.testing.TestDataFactory
import kotlinx.coroutines.CompletableDeferred
import com.slukhayka.audiobooks.data.db.ChapterOrderRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import androidx.media3.common.Player
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * JVM unit tests for [AudioPlayerManager] driven by [FakePlayerEngine]
 * (GitHub issues #4 and #6).
 *
 * No ExoPlayer, no audio device, no network, no wall clock: the player is
 * injected through the [PlayerFactory] seam, the data comes from
 * [TestDataFactory], and the 45s prepare timeout is advanced virtually via the
 * injected [StandardTestDispatcher].
 *
 * Robolectric is still required because `AudioPlayerManager` touches `Uri`,
 * `Log` and `Build.VERSION` -- but nothing here reaches a real media pipeline.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [36])
class AudioPlayerManagerTest {

    private val dispatcher = StandardTestDispatcher()

    private lateinit var context: Context
    private lateinit var dao: FakeAudiobookDao
    private lateinit var listeningState: ListeningStateStore

    private val book: AudiobookEntity = TestDataFactory.dataBooks()[STREAMING_BOOK_INDEX]
    private val chapters: List<ChapterEntity> = TestDataFactory.chaptersFor(book)

    // ADR-0007: the player resolves chapter → track 1:1 by index — the
    // physical stream URLs live on the Source tracks, not the chapter rows.
    private val playable: List<SourceCatalog.PlayableChapter> =
        chapters.mapIndexed { index, chapter ->
            SourceCatalog.PlayableChapter(
                chapter = chapter,
                track = TestDataFactory.tracksFor(book, "4read")[index]
            )
        }

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        context = ApplicationProvider.getApplicationContext()
        dao = FakeAudiobookDao(
            books = TestDataFactory.dataBooks(),
            chapters = TestDataFactory.dataChapters()
        )
        // ADR-0002: the player runs on the store + a chapter fetcher — no
        // repository graph. The fake DAO is the in-memory persistence.
        listeningState = ListeningStateStore(dao, dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    // ---------------------------------------------------------------------
    // Ticket #4 representative cases
    // ---------------------------------------------------------------------

    @Test
    fun `selecting current chapter keeps pause and position while another starts at zero`() = playerTest { manager, factory ->
        manager.loadAndPlayBook(book, chapters, playable = playable, initialChapterIndex = 0, autoPlay = false)
        val engine = factory.current
        engine.simulateReady(90_000L)
        manager.seekTo(42_000L)
        val paused = manager.playerState.value
        assertEquals(42_000L, paused.currentPositionMs)
        assertFalse(paused.isPlaying)
        manager.selectChapter(0)
        assertEquals(paused, manager.playerState.value)
        assertEquals(1, engine.prepareCount)
        manager.selectChapter(1)
        factory.current.simulateReady()
        assertEquals(1, manager.playerState.value.currentChapterIndex)
        assertEquals(0L, manager.playerState.value.currentPositionMs)
        assertTrue(factory.current.isPlaying)
    }

    @Test
    fun `unknown duration keeps local playback on the chapter until the engine ends it`() = playerTest { manager, factory ->
        val untimed = chapters.map { it.copy(durationSeconds = 0L) }
        val tracks = playable.mapIndexed { index, item -> item.copy(chapter = untimed[index]) }
        manager.loadAndPlayBook(book, untimed, playable = tracks, autoPlay = true)
        val engine = factory.current
        engine.simulateReady(0L)
        engine.simulatePlayback(1_000L)
        advanceTimeBy(1_000L)
        runCurrent()

        assertEquals(0, manager.playerState.value.currentChapterIndex)
        assertEquals(1_000L, manager.playerState.value.currentPositionMs)
        assertTrue(manager.playerState.value.isPlaying)

        engine.simulateEnded()
        runCurrent()
        assertEquals(1, manager.playerState.value.currentChapterIndex)
    }

    @Test
    fun `local progress at a known duration advances without waiting for engine ended`() = playerTest { manager, factory ->
        manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = true)
        val engine = factory.current
        engine.simulateReady(90_000L)
        engine.simulatePlayback(90_000L)
        advanceTimeBy(1_000L)
        runCurrent()

        assertEquals(1, manager.playerState.value.currentChapterIndex)
        assertEquals(0L, manager.playerState.value.currentPositionMs)
    }

    @Test
    fun `fast playback saves even when ticks skip five second boundaries`() = playerTest { manager, factory ->
        manager.loadAndPlayBook(book, chapters, playable = playable, initialChapterIndex = 0, autoPlay = true)
        val engine = factory.current
        engine.simulateReady(90_000L)
        manager.setPlaybackSpeed(3f)
        for (second in 3L..12L step 3) {
            engine.simulatePlayback(second * 1000)
            advanceTimeBy(1000)
            runCurrent()
            assertEquals(second, dao.savedProgress.single().currentPositionSeconds)
        }
    }

    @Test
    fun `selecting the playing chapter is a no op including engine and persisted anchor`() = playerTest { manager, factory ->
        manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = true)
        val engine = factory.current
        engine.simulateReady(90_000L)
        engine.simulatePlayback(18_000L)
        advanceTimeBy(1000)
        runCurrent()
        val before = manager.playerState.value
        val progress = dao.savedProgress.single()
        val prepares = engine.prepareCount
        manager.selectChapter(before.currentChapterIndex)
        manager.selectChapter(-1)
        manager.selectChapter(chapters.size)
        runCurrent()
        assertEquals(before, manager.playerState.value)
        assertEquals(prepares, engine.prepareCount)
        assertTrue(engine.isPlaying)
        assertEquals(progress, dao.savedProgress.single())
    }

    @Test
    fun `new chapter preparation and failure preserve the last successful anchor`() = playerTest { manager, factory ->
        manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = true)
        val engine = factory.current
        engine.simulateReady(90_000L)
        engine.simulatePlayback(27_000L)
        advanceTimeBy(1000)
        runCurrent()
        val saved = dao.savedProgress.single()
        manager.selectChapter(1)
        advanceTimeBy(1000)
        runCurrent()
        assertEquals("buffering is not a successful new listening position", saved, dao.savedProgress.single())
        engine.simulateError(PlaybackException("decoder failed", null, PlaybackException.ERROR_CODE_DECODING_FAILED))
        advanceTimeBy(1000)
        runCurrent()
        assertEquals("failed chapter never replaces the successful anchor", saved, dao.savedProgress.single())
        engine.simulateReady(90_000L)
        runCurrent()
        assertEquals("late READY after failure cannot revive the manual checkpoint", saved, dao.savedProgress.single())
    }

    @Test
    fun `selecting the pending bookmark chapter preserves its nonzero seek and pause`() = playerTest { manager, factory ->
        manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = false)
        val engine = factory.current
        engine.simulateReady(90_000L)
        manager.seekTo(7_000L)
        runCurrent()
        val saved = dao.savedProgress.single()
        manager.prepareChapter(1, startPositionMs = 42_000L, autoPlay = false)
        val preparing = manager.playerState.value
        val prepares = engine.prepareCount
        manager.selectChapter(1)
        runCurrent()
        assertEquals(preparing, manager.playerState.value)
        assertEquals(prepares, engine.prepareCount)
        assertEquals(saved, dao.savedProgress.single())
        engine.simulateReady(90_000L)
        assertEquals(42_000L, engine.currentPosition)
        assertFalse(engine.isPlaying)
        assertEquals(42_000L, manager.playerState.value.currentPositionMs)
    }

    @Test
    fun `tracker saves a new chapter even when its second equals the old chapter`() = playerTest { manager, factory ->
        manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = true)
        val engine = factory.current
        engine.simulateReady(90_000L)
        engine.simulatePlayback(3_000L)
        advanceTimeBy(1000)
        runCurrent()
        assertEquals(0, dao.savedProgress.single().currentChapterIndex)
        manager.selectChapter(1)
        engine.simulateReady(90_000L)
        engine.simulatePlayback(3_000L)
        advanceTimeBy(1000)
        runCurrent()
        val saved = dao.savedProgress.single()
        assertEquals(1, saved.currentChapterIndex)
        assertEquals(3L, saved.currentPositionSeconds)
    }

    @Test
    fun `tracker keeps the five second loss budget at fractional and maximum speeds`() = playerTest { manager, factory ->
        manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = true)
        val engine = factory.current
        engine.simulateReady(90_000L)
        for (speed in listOf(0.5f, 1f, 1.25f, 1.5f, 2f, 2.5f, 3f)) {
            manager.seekTo(0L)
            manager.setPlaybackSpeed(speed)
            runCurrent()
            for (tick in 1..12) {
                val position = (tick * speed * 1000).toLong()
                engine.simulatePlayback(position)
                advanceTimeBy(1000)
                runCurrent()
                val savedMillis = dao.savedProgress.single().currentPositionSeconds * 1000
                assertTrue("saved position cannot exceed the engine at $speed", savedMillis <= position)
                assertTrue(
                    "loss before the next heartbeat must stay within 5s at $speed, tick $tick",
                    position - savedMillis + (speed * 1000).toLong() <= 5000L
                )
            }
        }
    }

    @Test
    fun `late periodic anchor cannot overwrite newer backward seek and pause`() {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var blockNextAnchor = false
        val delayedDao = object : AudiobookDao by dao {
            override suspend fun getChapterOrderRows(bookId: String): List<ChapterOrderRow> {
                if (blockNextAnchor) {
                    blockNextAnchor = false
                    entered.complete(Unit)
                    release.await()
                }
                return dao.getChapterOrderRows(bookId)
            }
        }
        listeningState = ListeningStateStore(delayedDao, dispatcher)
        playerTest { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = true)
            val engine = factory.current
            engine.simulateReady(90_000L)
            runCurrent()
            blockNextAnchor = true
            engine.simulatePlayback(9_000L)
            advanceTimeBy(1000)
            runCurrent()
            assertTrue("periodic snapshot is suspended before the store mutation lock", entered.isCompleted)
            try {
                manager.seekTo(42_000L)
                manager.seekTo(1_000L)
                manager.pause()
                runCurrent()
            } finally {
                release.complete(Unit)
            }
            runCurrent()
            val saved = dao.savedProgress.single { it.bookId == book.id }
            assertEquals(0, saved.currentChapterIndex)
            assertEquals("the old 9s snapshot must not overwrite the explicit rewind", 1L, saved.currentPositionSeconds)
            assertNotNull("pause marker survives the progress writes", saved.lastPausedAtEpochMs)
            assertFalse(manager.playerState.value.isPlaying)
        }
    }

    @Test
    fun `late periodic anchor cannot overwrite a confirmed chapter transition`() {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var blockNextAnchor = false
        val delayedDao = object : AudiobookDao by dao {
            override suspend fun getChapterOrderRows(bookId: String): List<ChapterOrderRow> {
                if (blockNextAnchor) {
                    blockNextAnchor = false
                    entered.complete(Unit)
                    release.await()
                }
                return dao.getChapterOrderRows(bookId)
            }
        }
        listeningState = ListeningStateStore(delayedDao, dispatcher)
        playerTest { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = true)
            factory.current.simulateReady(90_000L)
            runCurrent()
            blockNextAnchor = true
            factory.current.simulatePlayback(9_000L)
            advanceTimeBy(1000)
            runCurrent()
            assertTrue(entered.isCompleted)
            try {
                manager.nextChapter()
                factory.current.simulateReady(90_000L)
                manager.pause()
                runCurrent()
            } finally {
                release.complete(Unit)
            }
            runCurrent()
            val saved = dao.savedProgress.single { it.bookId == book.id }
            assertEquals("old chapter snapshot must not replace the ready landing", 1, saved.currentChapterIndex)
            assertEquals(0L, saved.currentPositionSeconds)
            assertNotNull(saved.lastPausedAtEpochMs)
            assertFalse(manager.playerState.value.isPlaying)
        }
    }

    @Test
    fun `failed local save does not stop a later explicit checkpoint`() {
        var failNext = false
        val attempted = mutableListOf<Long>()
        val failingDao = object : AudiobookDao by dao {
            override suspend fun savePlaybackProgress(progress: PlaybackProgressEntity) {
                attempted += progress.currentPositionSeconds
                if (failNext) {
                    failNext = false
                    throw IllegalStateException("controlled first checkpoint failure")
                }
                dao.savePlaybackProgress(progress)
            }
        }
        listeningState = ListeningStateStore(failingDao, dispatcher)
        playerTest { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = false)
            factory.current.simulateReady(90_000L)
            runCurrent()
            attempted.clear()
            failNext = true
            manager.seekTo(42_000L)
            runCurrent()
            manager.seekTo(1_000L)
            runCurrent()
            assertEquals(listOf(42L, 1L), attempted)
            val saved = dao.savedProgress.single { it.bookId == book.id }
            assertEquals(1L, saved.currentPositionSeconds)
            assertEquals(0, saved.currentChapterIndex)
        }
    }

    @Test
    fun `pending periodic saves coalesce without consuming a manual rewind barrier`() {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var blockNext = false
        val committed = mutableListOf<Long>()
        val blockedDao = object : AudiobookDao by dao {
            override suspend fun savePlaybackProgress(progress: PlaybackProgressEntity) {
                if (blockNext) {
                    blockNext = false
                    entered.complete(Unit)
                    release.await()
                }
                dao.savePlaybackProgress(progress)
                committed += progress.currentPositionSeconds
            }
        }
        listeningState = ListeningStateStore(blockedDao, dispatcher)
        playerTest { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = true)
            val engine = factory.current
            engine.simulateReady(90_000L)
            runCurrent()
            committed.clear()
            blockNext = true
            suspend fun heartbeat(seconds: Long) {
                engine.simulatePlayback(seconds * 1000L)
                advanceTimeBy(1000)
                runCurrent()
            }
            heartbeat(9)
            assertTrue("first save must be active before filling the queue", entered.isCompleted)
            try {
                heartbeat(18)
                heartbeat(27)
                manager.seekTo(1_000L)
                runCurrent()
                heartbeat(10)
                heartbeat(19)
            } finally {
                release.complete(Unit)
            }
            runCurrent()
            assertEquals("keep active save, latest heartbeat on each side, and manual rewind",
                listOf(9L, 27L, 1L, 19L), committed)
            val saved = dao.savedProgress.single { it.bookId == book.id }
            assertEquals(19L, saved.currentPositionSeconds)
            assertEquals(0, saved.currentChapterIndex)
        }
    }

    @Test
    fun `forward and backward seeks stay persisted while periodic playback continues`() = playerTest { manager, factory ->
        manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = true)
        val engine = factory.current
        engine.simulateReady(90_000L)
        engine.simulatePlayback(9_000L)
        advanceTimeBy(1000)
        runCurrent()
        for (target in listOf(42_000L, 1_000L)) {
            manager.seekTo(target)
            runCurrent()
            assertEquals(target / 1000, dao.savedProgress.single().currentPositionSeconds)
            engine.simulatePlayback(target + 1000)
            advanceTimeBy(1000)
            runCurrent()
            assertEquals((target + 1000) / 1000, manager.playerState.value.currentPositionMs / 1000)
            assertTrue(dao.savedProgress.single().currentPositionSeconds >= target / 1000)
        }
    }

    @Test
    fun `prepareChapter prepares the engine and notifies ready`() = playerTest { manager, factory ->
        // Arrange
        val resolvedDurationMs = 90_000L

        // Act
        manager.loadAndPlayBook(book, chapters, playable = playable, initialChapterIndex = 0, autoPlay = false)
        val engine = factory.current

        // Assert -- buffering while the engine has not reported READY yet
        assertEquals(1, factory.engines.size)
        assertEquals(1, engine.prepareCount)
        assertEquals(playable[0].track!!.url, engine.lastMediaItemUri)
        assertTrue(manager.playerState.value.isBuffering)

        // Act -- the stream becomes playable
        engine.simulateReady(resolvedDurationMs)

        // Assert
        val state = manager.playerState.value
        assertFalse(state.isBuffering)
        assertEquals("4read Direct Stream", state.audioEngineMode)
        assertEquals(resolvedDurationMs, state.durationMs)
        assertEquals(playable[0].track!!.url, state.currentStreamUrl)
        assertFalse("autoPlay was false", state.isPlaying)
        assertEquals(0, engine.playCount)
    }

    @Test
    fun `suspiciousBody speaks only for the opening request of the current chapter`() =
        playerTest { manager, _ ->
            // #528 — instrumentation only: it reports the CDN substitution and
            // does not refuse anything, because the expectation it compares
            // against is the very duration the substitution poisons.
            manager.loadAndPlayBook(
                book, chapters, playable = playable, initialChapterIndex = 0, autoPlay = false
            )
            val state = manager.playerState.value
            val uri = state.currentStreamUrl.toUri()
            val stored = state.chapters[state.currentChapterIndex].durationSeconds
            val honestBytes = stored * 16_000L
            val adBytes = honestBytes / 32L

            // The CDN hands back the ad for the chapter we already know.
            assertNotNull(manager.suspiciousBody(dataSpecAt(uri, 0L), adBytes))
            // The honest body is never suspicious.
            assertNull(manager.suspiciousBody(dataSpecAt(uri, 0L), honestBytes))
            // A seek gets a remainder, not the whole file — never cry wolf.
            assertNull(manager.suspiciousBody(dataSpecAt(uri, 60_000L), adBytes))
            // Another stream is not this chapter.
            assertNull(
                manager.suspiciousBody(dataSpecAt("https://example.org/other.mp3".toUri(), 0L), adBytes)
            )
        }

    private fun dataSpecAt(uri: android.net.Uri, position: Long) =
        DataSpec.Builder().setUri(uri).setPosition(position).build()

    @Test
    fun `playbackStarted waits for the factual engine callback and identifies the media`() =
        playerTest { manager, factory ->
            val install = Any()
            val started = async(start = CoroutineStart.UNDISPATCHED) {
                manager.playbackStarted.first()
            }
            manager.loadAndPlayBook(
                book,
                chapters,
                playable = playable,
                initialChapterIndex = 0,
                catalogInstall = install,
                autoPlay = true
            )
            val engine = factory.current

            engine.simulateReady(chapters[0].durationSeconds * MILLIS_PER_SECOND)
            assertFalse("a play command is not yet a factual start", started.isCompleted)

            engine.notifyIsPlayingChanged(true)
            val event = started.await()
            assertEquals(book.id, event.bookId)
            assertEquals(0, event.chapterIndex)
            assertEquals(playable[0].track!!.sourceId, event.sourceId)
            assertTrue(event.catalogInstall === install)
            assertTrue(manager.ownsPlayback(event))
            val ownsRetry = manager.captureRetryOwnership()
            assertTrue(ownsRetry())
            assertEquals(playable[0].track!!.url, event.mediaUrl)
            manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = false)
            assertFalse(manager.ownsPlayback(event))
            assertFalse(ownsRetry())
        }

    @Test
    fun `playback timeout flips audioEngineMode to the error state`() = playerTest { manager, factory ->
        // Arrange -- a stream that buffers forever and never reaches READY
        manager.loadAndPlayBook(book, chapters, playable = playable, initialChapterIndex = 0, autoPlay = true)
        val engine = factory.current
        engine.simulateTimeout()
        assertTrue(manager.playerState.value.isBuffering)

        // Act -- burn through the 45s prepare timeout in virtual time
        advanceTimeBy(FakePlayerEngine.PREPARE_TIMEOUT_MS + 1L)

        // Assert
        val state = manager.playerState.value
        assertEquals("Playback error", state.audioEngineMode)
        assertFalse(state.isBuffering)
        assertFalse(state.isPlaying)
        assertEquals("", state.currentStreamUrl)
        assertTrue("user-facing error must be set", state.lastErrorMsg.isNotBlank())
        // Background-playback refactor: the single shared engine is kept alive
        // after a failure so the MediaSession keeps wrapping a live player and
        // a later play() re-prepares it.
        assertFalse("the engine must survive the failure", engine.isReleased)

        // wayfinder #52: synthetic codes are observable too.
        assertEquals(1, manager.playbackMetrics.failures())
        assertTrue(manager.playbackMetrics.failureByCode().containsKey("PREPARE_TIMEOUT"))
        assertTrue(manager.playbackEventLog.export().contains("FAIL PREPARE_TIMEOUT"))
        awaitLedgerRows(1)
        assertEquals(1, dao.savedFailures.size)
        assertEquals("PREPARE_TIMEOUT", dao.savedFailures.first().errorCodeName)
        // wayfinder #61 Q1: the synthetic code maps to its own category.
        assertEquals("START_FAILED", dao.savedFailures.first().category)
    }

    @Test
    fun `retry resume buffering after READY has a bounded wait`() = playerTest { manager, factory ->
        manager.loadAndPlayBook(
            book, chapters, playable = playable, initialChapterIndex = 0,
            initialPositionSeconds = 452L, autoPlay = true
        )
        val engine = factory.current
        engine.simulateError(PlaybackException("source failed", null, PlaybackException.ERROR_CODE_IO_UNSPECIFIED))
        manager.play()
        engine.simulateReady(chapters[0].durationSeconds * MILLIS_PER_SECOND)
        assertEquals(listOf(452_000L), engine.seekTargetsMs)

        engine.simulateTimeout()
        assertTrue(manager.playerState.value.isBuffering)
        advanceTimeBy(FakePlayerEngine.PREPARE_TIMEOUT_MS / 2)
        // A duplicate callback must not buy another 45 seconds.
        engine.simulateTimeout()
        advanceTimeBy(FakePlayerEngine.PREPARE_TIMEOUT_MS / 2 + 1L)

        assertFalse(manager.playerState.value.isBuffering)
        assertFalse(manager.playerState.value.isPlaying)
        assertEquals("Playback error", manager.playerState.value.audioEngineMode)
        assertTrue(manager.playerState.value.lastErrorMsg.isNotBlank())
        assertEquals(452_000L, manager.playerState.value.currentPositionMs)
        assertTrue(manager.playbackMetrics.failureByCode().containsKey("PREPARE_TIMEOUT"))
        assertEquals(Player.STATE_IDLE, engine.getPlaybackState())
    }

    @Test
    fun `rebuffer READY cancels its deadline and a later rebuffer gets a new one`() = playerTest { manager, factory ->
        manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = true)
        val engine = factory.current
        engine.simulateReady(chapters[0].durationSeconds * MILLIS_PER_SECOND)
        engine.simulateTimeout()
        advanceTimeBy(FakePlayerEngine.PREPARE_TIMEOUT_MS / 2)
        engine.simulateReady(chapters[0].durationSeconds * MILLIS_PER_SECOND)
        advanceTimeBy(FakePlayerEngine.PREPARE_TIMEOUT_MS + 1L)
        assertEquals(0, manager.playbackMetrics.failures())
        assertFalse(manager.playerState.value.isBuffering)

        engine.simulateTimeout()
        advanceTimeBy(FakePlayerEngine.PREPARE_TIMEOUT_MS + 1L)
        assertEquals(1, manager.playbackMetrics.failures())
        assertFalse(manager.playerState.value.isBuffering)
    }

    @Test
    fun `automatic recovery replaces the error with bounded loading state`() = playerTest { manager, factory ->
        manager.loadAndPlayBook(
            book,
            chapters,
            playable = playable,
            initialChapterIndex = 0,
            autoPlay = true
        )
        factory.current.simulateTimeout()
        advanceTimeBy(FakePlayerEngine.PREPARE_TIMEOUT_MS + 1L)
        assertTrue(manager.playerState.value.lastErrorMsg.isNotBlank())

        manager.beginAutomaticRecovery()

        val state = manager.playerState.value
        assertTrue(state.isBuffering)
        assertEquals("", state.lastErrorMsg)
        assertEquals(PlaybackErrorKind.NONE, state.errorKind)
    }

    @Test
    fun `new playback attempt clears the previous failure without pretending to buffer`() = playerTest { manager, factory ->
        manager.loadAndPlayBook(
            book,
            chapters,
            playable = playable,
            initialChapterIndex = 0,
            autoPlay = true
        )
        factory.current.simulateTimeout()
        advanceTimeBy(FakePlayerEngine.PREPARE_TIMEOUT_MS + 1L)
        assertTrue(manager.playerState.value.lastErrorMsg.isNotBlank())

        manager.clearPlaybackFailureForNewAttempt()

        val state = manager.playerState.value
        assertFalse(state.isBuffering)
        assertEquals("", state.lastErrorMsg)
        assertEquals(PlaybackErrorKind.NONE, state.errorKind)
    }

    @Test
    fun `chapter timer consumes engine completion before automatic advance`() = playerTest { manager, factory ->
        manager.loadAndPlayBook(book, chapters, playable = playable, initialChapterIndex = 0, autoPlay = true)
        val engine = factory.current
        engine.simulateReady(chapters[0].durationSeconds * MILLIS_PER_SECOND)
        manager.setSleepTimer(-1)
        engine.simulateEnded()
        val state = manager.playerState.value
        assertFalse(state.isPlaying)
        assertFalse(state.isSleepTimerEndOfChapter)
        assertEquals(0, state.currentChapterIndex)
        assertEquals(state.durationMs, state.currentPositionMs)
        assertEquals(1, engine.prepareCount)
    }

    @Test
    fun `chapter completion advances to the next chapter`() = playerTest { manager, factory ->
        // Arrange
        manager.loadAndPlayBook(book, chapters, playable = playable, initialChapterIndex = 0, autoPlay = true)
        val firstEngine = factory.current
        firstEngine.simulateReady(chapters[0].durationSeconds * MILLIS_PER_SECOND)
        assertEquals(0, manager.playerState.value.currentChapterIndex)

        // Act
        firstEngine.simulateEnded()

        // Assert -- the same long-lived engine is re-prepared for chapter 2
        // (background-playback refactor: one player per manager lifetime).
        val state = manager.playerState.value
        assertEquals(1, state.currentChapterIndex)
        assertEquals(playable[1].track!!.url, state.currentStreamUrl)
        assertEquals(1, factory.engines.size)
        assertFalse("the finished engine must be reused, not released", firstEngine.isReleased)
        assertEquals(2, firstEngine.prepareCount)
        assertEquals(playable[1].track!!.url, firstEngine.lastMediaItemUri)
    }

    // ---------------------------------------------------------------------
    // Resume-seek regression (2026-08-08, reproduced live on device): the
    // READY listener used to call mp.seekTo(currentPositionMs) on EVERY READY
    // transition. When resuming at a saved position > 0, currentPositionMs
    // never updates while the player is stuck in BUFFERING, so every READY
    // re-issued the same seek -> READY -> seek -> BUFFERING -> READY loop that
    // never settles (device logcat: buffered position kept resetting to the
    // resume position 452000 forever, position frozen). The resume seek must
    // be issued exactly once per prepare.
    // ---------------------------------------------------------------------

    @Test
    fun `resume position seeks the engine exactly once - no READY seek loop`() =
        playerTest { manager, factory ->
            // Arrange -- resume a book at chapter 2, 452s in.
            manager.loadAndPlayBook(
                book, chapters, playable = playable,
                initialChapterIndex = 1,
                initialPositionSeconds = 452L,
                autoPlay = true
            )
            val engine = factory.current

            // Act -- the chapter becomes ready; the listener must seek once to
            // the saved position (first READY after prepare).
            engine.simulateReady(chapters[1].durationSeconds * MILLIS_PER_SECOND)
            assertEquals(listOf(452_000L), engine.seekTargetsMs)
            assertEquals(452_000L, manager.playerState.value.currentPositionMs)

            // Act -- the seek settles and the engine reports READY again. The
            // listener must NOT re-issue the same seek (that is the loop).
            engine.simulateReady(chapters[1].durationSeconds * MILLIS_PER_SECOND)
            assertEquals(
                "the resume seek must be consumed after the first READY",
                listOf(452_000L),
                engine.seekTargetsMs
            )

            // Act -- a third READY (e.g. post-seek buffer drain) still no seek.
            engine.simulateReady(chapters[1].durationSeconds * MILLIS_PER_SECOND)
            assertEquals(listOf(452_000L), engine.seekTargetsMs)
        }

    @Test
    fun `resume at the resolved chapter end seeks once but a stale resume beyond it is ignored`() {
        for (positionSeconds in listOf(10L, 11L)) {
            playerTest { manager, factory ->
                manager.loadAndPlayBook(
                    book, chapters, playable = playable,
                    initialPositionSeconds = positionSeconds,
                    autoPlay = false
                )
                val engine = factory.current
                engine.simulateReady(10_000L)
                assertEquals(if (positionSeconds == 10L) 10_000L else 0L, engine.currentPosition)
                val expectedSeeks = if (positionSeconds == 10L) listOf(10_000L) else emptyList()
                assertEquals(expectedSeeks, engine.seekTargetsMs)
                engine.simulateReady(10_000L)
                assertEquals(expectedSeeks, engine.seekTargetsMs)
            }
        }
    }

    @Test
    fun `seekTo while buffering arms the one-shot seek for the next READY`() =
        playerTest { manager, factory ->
            // Arrange -- prepare starts, engine stays BUFFERING (slow stream).
            manager.loadAndPlayBook(
                book,
                chapters,
                playable = playable,
                initialChapterIndex = 0,
                autoPlay = true
            )
            val engine = factory.current
            assertTrue(manager.playerState.value.isBuffering)

            // Act -- user seeks while the engine cannot honour it yet.
            manager.seekTo(60_000L)
            // No engine call yet (engine is not READY).
            assertTrue(engine.seekTargetsMs.isEmpty())

            // Act -- the stream finally becomes ready: the one-shot fires once.
            engine.simulateReady(chapters[0].durationSeconds * MILLIS_PER_SECOND)
            assertEquals(listOf(60_000L), engine.seekTargetsMs)

            // Act -- a second READY (post-seek buffer drain) must not re-seek.
            engine.simulateReady(chapters[0].durationSeconds * MILLIS_PER_SECOND)
            assertEquals(listOf(60_000L), engine.seekTargetsMs)
        }

    @Test
    fun `pause while buffering cancels the pending auto play`() = playerTest { manager, factory ->
        manager.loadAndPlayBook(
            book,
            chapters,
            playable = playable,
            initialChapterIndex = 0,
            autoPlay = true
        )
        val engine = factory.current
        assertTrue(manager.playerState.value.isBuffering)

        manager.pause()
        engine.simulateReady(chapters[0].durationSeconds * MILLIS_PER_SECOND)

        assertFalse(manager.playerState.value.isPlaying)
        assertEquals(0, engine.playCount)
    }

    @Test
    fun `output interruption while buffering cancels ready auto play until explicit play`() = playerTest { manager, factory ->
        for (reason in listOf(
            Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY,
            Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS
        )) {
            manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = true)
            val engine = factory.current
            engine.emitPlayWhenReadyChanged(false, reason)
            engine.simulateReady(chapters[0].durationSeconds * MILLIS_PER_SECOND)
            assertFalse(manager.playerState.value.isPlaying)
            assertFalse(engine.isPlaying)
            manager.play()
            assertTrue(engine.isPlaying)
            manager.pause()
        }
    }

    /**
     * #2063 — a phone call suppresses Media3 playback while leaving
     * `playWhenReady` armed, so focus gain resumes an automatically
     * suppressed stream. That is the control for the manual-pause test below:
     * a fixture where focus gain could never resume anything would make the
     * "still paused" assertion vacuous.
     */
    @Test
    fun `automatic focus suppression resumes playback when audio focus returns`() = playerTest { manager, factory ->
        manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = true)
        val engine = factory.current
        engine.simulateReady(chapters[0].durationSeconds * MILLIS_PER_SECOND)
        assertTrue(manager.playerState.value.isPlaying)

        engine.simulateAudioFocusLoss()
        assertFalse(engine.isPlaying)
        assertFalse(manager.playerState.value.isPlaying)

        engine.simulateAudioFocusGain()
        assertTrue(engine.isPlaying)
    }

    /**
     * #2063 — a manual pause during a call disarms Media3's `playWhenReady`
     * even though `isPlaying` is already false under focus suppression.
     * Otherwise focus gain would resume the stream the listener paused.
     */
    @Test
    fun `manual pause during a call is not cancelled when audio focus returns`() = playerTest { manager, factory ->
        manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = true)
        val engine = factory.current
        engine.simulateReady(chapters[0].durationSeconds * MILLIS_PER_SECOND)
        assertTrue(manager.playerState.value.isPlaying)

        engine.simulateAudioFocusLoss()
        assertFalse(engine.isPlaying)
        assertFalse(manager.playerState.value.isPlaying)

        manager.pause()
        assertEquals("manual pause must reach the suppressed engine", 1, engine.pauseCount)
        assertFalse(manager.playerState.value.isPlaying)

        engine.simulateAudioFocusGain()
        assertFalse("focus return must not resurrect a manual pause", engine.isPlaying)
        assertFalse(manager.playerState.value.isPlaying)
    }

    @Test
    fun `pause during rebuffer disarms the engine before ready`() = playerTest { manager, factory ->
        manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = true)
        val engine = factory.current
        engine.simulateReady(chapters[0].durationSeconds * MILLIS_PER_SECOND)
        engine.simulateTimeout()
        manager.pause()
        assertFalse(engine.isPlaying)
        engine.simulateReady(chapters[0].durationSeconds * MILLIS_PER_SECOND)
        assertFalse(engine.isPlaying)
        assertFalse(manager.playerState.value.isPlaying)
    }

    @Test
    fun `pause then play resumes from the same position`() = playerTest { manager, factory ->
        // Arrange
        manager.loadAndPlayBook(
            book,
            chapters,
            playable = playable,
            initialChapterIndex = 0,
            autoPlay = true
        )
        val engine = factory.current
        engine.simulateReady(chapters[0].durationSeconds * MILLIS_PER_SECOND)
        assertTrue(manager.playerState.value.isPlaying)
        assertEquals(1, engine.playCount)

        val resumePositionMs = 60_000L
        manager.seekTo(resumePositionMs)

        // Act
        manager.togglePlayPause()
        val pausedState = manager.playerState.value

        manager.togglePlayPause()
        val resumedState = manager.playerState.value

        // Assert
        assertFalse(pausedState.isPlaying)
        assertEquals(1, engine.pauseCount)
        assertTrue(resumedState.isPlaying)
        assertEquals(2, engine.playCount)
        assertEquals(resumePositionMs, resumedState.currentPositionMs)
        assertEquals(resumePositionMs, engine.currentPosition)
        assertTrue(engine.seekTargetsMs.contains(resumePositionMs))
    }

    // ---------------------------------------------------------------------
    // Whole-book offline playback: every chapter of a downloaded book must be
    // prepared from its LOCAL file (file://), never from the network stream.
    // ---------------------------------------------------------------------

    @Test
    fun `fully downloaded multi-chapter book prepares EVERY chapter from its local file`() =
        playerTest { manager, factory ->
            // Arrange — a fully downloaded 3-chapter book: every TRACK points
            // at a real file on disk (length > 100 so the local path wins).
            // ADR-0007: download state lives on the tracks, never on chapters.
            val localTracks = playable.map { p ->
                val file = java.io.File(context.cacheDir, "downloaded-${p.chapter.id}.mp3")
                file.writeBytes(ByteArray(1024))
                p.track!!.copy(localFilePath = file.absolutePath, isDownloaded = true)
            }
            val offlineBook = book.copy(isDownloaded = true).also { it.downloadProgress = 1f }
            val offlinePlayable = chapters.mapIndexed { index, chapter ->
                SourceCatalog.PlayableChapter(chapter, localTracks[index])
            }

            // Act — play chapter 0, then auto-advance through ALL chapters.
            manager.loadAndPlayBook(offlineBook, chapters, playable = offlinePlayable, initialChapterIndex = 0, autoPlay = false)
            val engine = factory.current

            for (i in localTracks.indices) {
                if (i > 0) manager.nextChapter()
                val expectedUri = android.net.Uri.fromFile(java.io.File(localTracks[i].localFilePath!!)).toString()
                assertEquals("chapter ${i + 1} must resolve to its local file", expectedUri, engine.lastMediaItemUri)
                assertNotEquals("chapter ${i + 1} must NOT use the network stream", localTracks[i].url, engine.lastMediaItemUri)
                engine.simulateReady(chapters[i].durationSeconds * MILLIS_PER_SECOND)
                assertEquals("Offline Local File", manager.playerState.value.audioEngineMode)
            }
            assertEquals("one engine reused across all chapters", 1, factory.engines.size)
        }

    @Test
    fun `partially downloaded book mixes local files and stream fallback per chapter`() =
        playerTest { manager, factory ->
            // Arrange — chapter 0's track downloaded; chapter 1's track file was
            // deleted from disk (localFilePath stale); chapter 2's downloaded.
            val file0 = java.io.File(context.cacheDir, "partial-0.mp3").apply { writeBytes(ByteArray(1024)) }
            val file2 = java.io.File(context.cacheDir, "partial-2.mp3").apply { writeBytes(ByteArray(1024)) }
            val mixedTracks = playable.mapIndexed { index, p ->
                when (index) {
                    0 -> p.track!!.copy(localFilePath = file0.absolutePath, isDownloaded = true)
                    1 -> p.track!!.copy(localFilePath = "/nonexistent/missing.mp3", isDownloaded = true) // file gone
                    else -> p.track!!.copy(localFilePath = file2.absolutePath, isDownloaded = true)
                }
            }
            val offlineBook = book.copy(isDownloaded = true).also { it.downloadProgress = 1f }
            val mixedPlayable = chapters.mapIndexed { index, chapter ->
                SourceCatalog.PlayableChapter(chapter, mixedTracks[index])
            }

            manager.loadAndPlayBook(offlineBook, chapters, playable = mixedPlayable, initialChapterIndex = 0, autoPlay = false)
            val engine = factory.current

            // Chapter 0 — local file.
            assertEquals(
                android.net.Uri.fromFile(file0).toString(),
                engine.lastMediaItemUri
            )
            engine.simulateReady(chapters[0].durationSeconds * MILLIS_PER_SECOND)
            assertEquals("Offline Local File", manager.playerState.value.audioEngineMode)

            // Chapter 1 — localFilePath set but the file is GONE: fall back to
            // the network stream rather than preparing a dead file URI.
            manager.nextChapter()
            assertEquals(mixedTracks[1].url, engine.lastMediaItemUri)
            engine.simulateReady(chapters[1].durationSeconds * MILLIS_PER_SECOND)
            assertEquals("4read Direct Stream", manager.playerState.value.audioEngineMode)

            // Chapter 2 — local file again.
            manager.nextChapter()
            assertEquals(android.net.Uri.fromFile(file2).toString(), engine.lastMediaItemUri)
            engine.simulateReady(chapters[2].durationSeconds * MILLIS_PER_SECOND)
            assertEquals("Offline Local File", manager.playerState.value.audioEngineMode)
        }

    // ---------------------------------------------------------------------
    // Regression guards for the Phase 2.5 hotfix (audit CR-002 / SF-003)
    // ---------------------------------------------------------------------

    @Test
    fun `player error reports the failure instead of fabricating audio`() = playerTest { manager, factory ->
        // Arrange
        manager.loadAndPlayBook(book, chapters, playable = playable, initialChapterIndex = 0, autoPlay = true)
        val engine = factory.current

        // Act
        engine.simulateNetworkError()

        // Assert -- no silent switch to an unrelated sample stream
        val state = manager.playerState.value
        assertEquals("Playback error", state.audioEngineMode)
        assertEquals("", state.currentStreamUrl)
        assertFalse(state.isPlaying)
        assertTrue(state.lastErrorMsg.isNotBlank())
        // Technical evidence belongs in telemetry; listener-facing copy stays
        // understandable and never leaks raw Media3 codes or host names.
        assertEquals("Не вдалося відтворити аудіо з цього джерела.", state.lastErrorMsg)
        // The shared engine survives the failure (see timeout test above).
        assertFalse(engine.isReleased)
        assertEquals("no replacement engine may be built", 1, factory.engines.size)

        // wayfinder #52: telemetry and the durable ledger both caught it.
        assertEquals(1, manager.playbackMetrics.failures())
        assertTrue(manager.playbackMetrics.failureByCode().containsKey("ERROR_CODE_IO_NETWORK_CONNECTION_FAILED"))
        assertTrue(manager.playbackEventLog.export().contains("FAIL ERROR_CODE_IO_NETWORK_CONNECTION_FAILED"))
        // The ledger write hops through the real IO dispatcher, so drain with
        // a bounded real-time poll instead of advancing virtual time (the
        // progress tracker re-schedules forever; advanceUntilIdle never idles).
        awaitLedgerRows(1)
        assertEquals(1, dao.savedFailures.size)
        assertEquals("ERROR_CODE_IO_NETWORK_CONNECTION_FAILED", dao.savedFailures.first().errorCodeName)
        assertEquals(playable[0].track!!.url, dao.savedFailures.first().streamUrl)
        // wayfinder #61 Q1: the Media3 IO code classifies as SOURCE_LOST.
        assertEquals("SOURCE_LOST", dao.savedFailures.first().category)
    }

    @Test
    fun `completion on the final chapter stops instead of wrapping around`() = playerTest { manager, factory ->
        // Arrange
        val lastIndex = chapters.lastIndex
        manager.loadAndPlayBook(book, chapters, playable = playable, initialChapterIndex = lastIndex, autoPlay = true)
        val engine = factory.current
        val durationMs = chapters[lastIndex].durationSeconds * MILLIS_PER_SECOND
        engine.simulateReady(durationMs)

        // Act
        engine.simulateEnded()

        // Assert
        val state = manager.playerState.value
        assertEquals(lastIndex, state.currentChapterIndex)
        assertFalse(state.isPlaying)
        assertEquals(durationMs, state.currentPositionMs)
        assertEquals("no chapter after the last one", 1, factory.engines.size)
    }

    // ---------------------------------------------------------------------
    // #1187 — where a load starts is judged against a KNOWN book total, never
    // against the sum of the chapters that happened to be listened to. The old
    // rule compared the in-chapter position with that partial sum: a local book
    // with one played 45-second chapter was "45 seconds long", so a listener
    // 60 s into its third chapter was sent back to the beginning.
    // ---------------------------------------------------------------------

    /** A local import's chapters: measured ones carry seconds, the rest 0. */
    private fun fixtureChapters(id: String, durations: List<Long>): List<ChapterEntity> =
        durations.mapIndexed { index, duration ->
            ChapterEntity(
                id = "$id-ch$index",
                bookId = id,
                chapterIndex = index,
                title = "Розділ ${index + 1}",
                durationSeconds = duration
            )
        }

    @Test
    fun `a position in a later chapter of a partly measured local book is not a relisten`() =
        playerTest { manager, _ ->
            val local = book.copy(id = "local-1187", sourceUrl = "", totalDurationSeconds = 0L)
            val fixture = fixtureChapters(local.id, listOf(45L, 0L, 0L))

            manager.loadAndPlayBook(
                local,
                fixture,
                playable = fixture.map { SourceCatalog.PlayableChapter(it, null) },
                initialChapterIndex = 2,
                initialPositionSeconds = 60L,
                autoPlay = true
            )

            val state = manager.playerState.value
            assertEquals("the load starts where it was asked to", 2, state.currentChapterIndex)
            assertEquals(60L * MILLIS_PER_SECOND, state.currentPositionMs)
        }

    @Test
    fun `starting a fully measured local book at its end is a relisten`() = playerTest { manager, _ ->
        val local = book.copy(id = "local-1187-complete", sourceUrl = "", totalDurationSeconds = 0L)
        val fixture = fixtureChapters(local.id, listOf(45L, 45L, 45L))

        manager.loadAndPlayBook(
            local,
            fixture,
            playable = fixture.map { SourceCatalog.PlayableChapter(it, null) },
            initialChapterIndex = 2,
            initialPositionSeconds = 45L,
            autoPlay = true
        )

        val state = manager.playerState.value
        assertEquals("a finished book starts from the beginning", 0, state.currentChapterIndex)
        assertEquals(0L, state.currentPositionMs)
    }

    @Test
    fun `stopAndClear stops playback and resets the state`() = playerTest { manager, factory ->
        // Arrange -- a playing book
        manager.loadAndPlayBook(book, chapters, playable = playable, initialChapterIndex = 0, autoPlay = true)
        val engine = factory.current
        engine.simulateReady(chapters[0].durationSeconds * MILLIS_PER_SECOND)
        assertTrue(manager.playerState.value.isPlaying)

        // Act -- spec #8 ticket T3: deleting the playing book
        manager.stopAndClear()

        // Assert -- pristine state, engine stopped but kept alive
        val state = manager.playerState.value
        assertNull(state.currentBook)
        assertTrue(state.chapters.isEmpty())
        assertFalse(state.isPlaying)
        assertEquals(0L, state.currentPositionMs)
        assertEquals("", state.currentStreamUrl)
        assertTrue("the engine must be stopped", engine.stopCount >= 1)
        assertFalse("the engine survives for future books", engine.isReleased)
    }

    // ---------------------------------------------------------------------
    // Spec-13 T2 — per-source stream headers: the manager applies the book's
    // source Referer as default request properties BEFORE each chapter prepare
    // (the shared redirectto.cc CDN 403s without it), and resets to empty for
    // sources that serve plain GETs. No headers ever leak onto hosts that need
    // none (SEC-004).
    // ---------------------------------------------------------------------

    @Test
    fun `sluhay book applies the sluhay referer as the stream headers`() = playerTest { manager, _ ->
        // Arrange — a book whose primary source is sluhay.com.
        val sluhayBook = book.copy(
            sourceUrl = "https://sluhay.com/svitova-literatura/6150-dzho-aberkrombi-trohi-nenavisti.html"
        )

        // Act
        manager.loadAndPlayBook(sluhayBook, chapters, playable = playable, initialChapterIndex = 0, autoPlay = false)

        // Assert — the shared CDN gate is met per book, never globally.
        assertEquals(
            mapOf("Referer" to "https://sluhay.com/"),
            manager.lastAppliedStreamHeaders
        )
    }

    @Test
    fun `Soundbooks book on reasd keeps its own source referer`() = playerTest { manager, _ ->
        val soundbooks = book.copy(sourceUrl = "https://sound-books.net/zarubizhna-literatura/2841-doktor-son.html")
        val tracks = playable.mapIndexed { index, pair ->
            pair.copy(sourceId = "soundbooks", track = pair.track!!.copy(url = "https://reasd.org/4769/$index.mp3"))
        }
        manager.loadAndPlayBook(soundbooks, chapters, tracks, autoPlay = false)
        assertEquals(mapOf("Referer" to "https://sound-books.net/"), manager.lastAppliedStreamHeaders)
    }

    @Test
    fun `audiobookmp3 book applies its own referer on the same cdn family`() = playerTest { manager, _ ->
        val mp3Book = book.copy(
            sourceUrl = "https://audiobook-mp3.com/uk/1/2/3.html"
        )
        // #527 — the referer is a SCOPED registry fact: it rides to the media
        // CDN the source really uses (`*.redirectto.cc`), never anywhere else.
        val cdnPlayable = playable.mapIndexed { index, pair ->
            pair.copy(
                track = pair.track?.copy(
                    url = "https://9giiu0g54k8c.redirectto.cc/s05/1/2/3/track-$index.mp3"
                )
            )
        }

        manager.loadAndPlayBook(mp3Book, chapters, playable = cdnPlayable, initialChapterIndex = 0, autoPlay = false)

        assertEquals(
            mapOf("Referer" to "https://audiobook-mp3.com/uk"),
            manager.lastAppliedStreamHeaders
        )
    }

    @Test
    fun `audiobookmp3 referer never leaks onto a foreign stream host`() = playerTest { manager, _ ->
        val mp3Book = book.copy(
            sourceUrl = "https://audiobook-mp3.com/uk/1/2/3.html"
        )

        // The fixture tracks live on a host the source does not own: no
        // Referer at all (SEC-004).
        manager.loadAndPlayBook(mp3Book, chapters, playable = playable, initialChapterIndex = 0, autoPlay = false)

        assertEquals(emptyMap<String, String>(), manager.lastAppliedStreamHeaders)
    }

    @Test
    fun `4read book applies the source referer`() = playerTest { manager, _ ->
        val reasdPlayable = playable.mapIndexed { index, pair ->
            pair.copy(track = pair.track?.copy(url = "https://s1.reasd.org/5370/chapter-$index.mp3"))
        }
        manager.loadAndPlayBook(
            book,
            chapters,
            playable = reasdPlayable,
            initialChapterIndex = 0,
            autoPlay = false
        )

        assertEquals(
            mapOf("Referer" to "https://4read.org/"),
            manager.lastAppliedStreamHeaders
        )
    }

    @Test
    fun `playback speed reaches the engine`() = playerTest { manager, factory ->
        // Arrange
        manager.loadAndPlayBook(book, chapters, playable = playable, initialChapterIndex = 0, autoPlay = false)
        val engine = factory.current
        engine.simulateReady(chapters[0].durationSeconds * MILLIS_PER_SECOND)

        // Act
        manager.setPlaybackSpeed(FASTER_SPEED)

        // Assert
        assertEquals(FASTER_SPEED, engine.appliedSpeed, SPEED_TOLERANCE)
        assertEquals(FASTER_SPEED, manager.playerState.value.playbackSpeed, SPEED_TOLERANCE)
    }

    // ---------------------------------------------------------------------
    // Spec-16 T2: the playback event trail — captured through the repository
    // seam, with noise (ticks, sub-threshold seeks, quick toggles) filtered
    // ---------------------------------------------------------------------

    @Test
    fun `a listening session leaves the expected event trail`() {
        val clock = TestClock()
        playerTest(clock = clock) { manager, factory ->
            // Fresh autoplay start → RESUME at the beginning.
            manager.loadAndPlayBook(book, chapters, playable = playable, initialChapterIndex = 0, autoPlay = true)
            factory.current.simulateReady(chapters[0].durationSeconds * MILLIS_PER_SECOND)
            awaitEvents(1)
            assertEquals(listOf(PlaybackEventKind.RESUME), dao.savedPlaybackEvents.map { it.kind })
            assertEquals(0L, dao.savedPlaybackEvents.single().positionSeconds)

            // A 6-minute seek is a SEEK transition with from → to.
            manager.seekTo(6 * 60 * MILLIS_PER_SECOND)
            awaitEvents(2)
            val seek = dao.savedPlaybackEvents.first { it.kind == PlaybackEventKind.SEEK }
            assertEquals(0L, seek.fromPositionSeconds)
            assertEquals(360L, seek.positionSeconds)

            // Pause after a 61-second segment is recorded.
            clock.ms += 61_000L
            manager.pause()
            awaitEvents(3)
            assertTrue(dao.savedPlaybackEvents.any { it.kind == PlaybackEventKind.PAUSE })

            // Resume after a 61-second break is recorded (second RESUME).
            clock.ms += 61_000L
            manager.play()
            awaitEvents(4)
            assertEquals(2, dao.savedPlaybackEvents.count { it.kind == PlaybackEventKind.RESUME })

            // Deliberate chapter changes and the final completion.
            manager.nextChapter()
            factory.current.simulateReady(chapters[1].durationSeconds * MILLIS_PER_SECOND)
            awaitEvents(5)
            manager.nextChapter()
            factory.current.simulateReady(chapters[2].durationSeconds * MILLIS_PER_SECOND)
            awaitEvents(6)
            factory.current.simulateEnded()
            awaitEvents(7)

            val kinds = dao.savedPlaybackEvents.map { it.kind }
            assertEquals(
                listOf(
                    PlaybackEventKind.RESUME, PlaybackEventKind.SEEK, PlaybackEventKind.PAUSE,
                    PlaybackEventKind.RESUME, PlaybackEventKind.CHAPTER_CHANGE, PlaybackEventKind.CHAPTER_CHANGE,
                    PlaybackEventKind.COMPLETED
                ),
                kinds
            )
            val completed = dao.savedPlaybackEvents.first { it.kind == PlaybackEventKind.COMPLETED }
            assertEquals(chapters.lastIndex, completed.chapterIndex)
        }
    }

    @Test
    fun `sub-threshold seeks never land in the log`() {
        val clock = TestClock()
        playerTest(clock = clock) { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable, initialChapterIndex = 0, autoPlay = true)
            factory.current.simulateReady(chapters[0].durationSeconds * MILLIS_PER_SECOND)
            awaitEvents(1)

            manager.seekTo(30_000L)
            manager.seekTo(45_000L)

            assertEventCountStays(1)
            assertEquals(PlaybackEventKind.RESUME, dao.savedPlaybackEvents.single().kind)
        }
    }

    @Test
    fun `quick pause and resume toggles are noise`() {
        val clock = TestClock()
        playerTest(clock = clock) { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable, initialChapterIndex = 0, autoPlay = true)
            factory.current.simulateReady(chapters[0].durationSeconds * MILLIS_PER_SECOND)
            awaitEvents(1)

            clock.ms += 5_000L
            manager.pause()
            clock.ms += 5_000L
            manager.play()

            assertEventCountStays(1)
            assertEquals(PlaybackEventKind.RESUME, dao.savedPlaybackEvents.single().kind)
        }
    }

    @Test
    fun `loading the same book from another source keeps one listening identity`() {
        val clock = TestClock()
        playerTest(clock = clock) { manager, _ ->
            manager.loadAndPlayBook(book, chapters, playable = playable, initialChapterIndex = 0, autoPlay = true)
            awaitEvents(1)
            assertEquals(listOf(PlaybackEventKind.RESUME), dao.savedPlaybackEvents.map { it.kind })

            val soundBooksBook = book.copy(sourceUrl = "https://sound-books.net/books/kobzar.html")
            manager.loadAndPlayBook(soundBooksBook, chapters, playable = playable, initialChapterIndex = 0, autoPlay = true)
            awaitEvents(2)

            // ADR-0007: switching the source is NOT a listening-state
            // transition — progress is keyed by the Edition, so the second
            // load is just another RESUME, and every new row writes
            // sourceKey = "" (the column is history).
            val kinds = dao.savedPlaybackEvents.map { it.kind }
            assertEquals(listOf(PlaybackEventKind.RESUME, PlaybackEventKind.RESUME), kinds)
            assertTrue(
                "no SOURCE_SWITCH may be recorded",
                dao.savedPlaybackEvents.none { it.kind == PlaybackEventKind.SOURCE_SWITCH }
            )
            assertTrue(
                "new event rows write sourceKey = \"\"",
                dao.savedPlaybackEvents.all { it.sourceKey.isEmpty() }
            )
        }
    }

    @Test
    fun `reaching the end of the book records completion exactly once`() {
        val clock = TestClock()
        val prompts = mutableListOf<String>()
        playerTest(clock = clock, onBookCompleted = prompts::add) { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable, initialChapterIndex = chapters.lastIndex, autoPlay = true)
            factory.current.simulateReady(chapters.last().durationSeconds * MILLIS_PER_SECOND)
            awaitEvents(1)

            factory.current.simulateEnded()
            awaitEvents(2)
            // A duplicate ENDED observation must not re-record the completion.
            factory.current.simulateEnded()
            assertEventCountStays(2)
            assertEquals(listOf(book.id), prompts)

            assertEquals(
                listOf(PlaybackEventKind.RESUME, PlaybackEventKind.COMPLETED),
                dao.savedPlaybackEvents.map { it.kind }
            )
            val completed = dao.savedPlaybackEvents.first { it.kind == PlaybackEventKind.COMPLETED }
            assertEquals(chapters.lastIndex, completed.chapterIndex)
            assertEquals(chapters.last().durationSeconds, completed.positionSeconds)
        }
    }

    @Test
    fun `paused load cancels playback from the previous load`() = playerTest { manager, factory ->
        manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = true)
        factory.current.simulateReady(chapters[0].durationSeconds * MILLIS_PER_SECOND)
        assertTrue(factory.current.isPlaying)

        manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = false)
        assertFalse(factory.current.isPlaying)
        assertFalse(manager.playerState.value.isPlaying)
        factory.current.simulateReady(chapters[0].durationSeconds * MILLIS_PER_SECOND)
        assertFalse(factory.current.isPlaying)
        assertFalse(manager.playerState.value.isPlaying)
    }

    @Test
    fun `all skip intervals carry their remainder across chapters in both directions`() = playerTest { manager, factory ->
        val timedChapters = chapters.map { it.copy(durationSeconds = 120L) }
        val timedPlayable = playable.mapIndexed { index, item -> item.copy(chapter = timedChapters[index]) }
        for (seconds in listOf(10, 15, 30, 60)) {
            for (playing in listOf(false, true)) {
                manager.loadAndPlayBook(book, timedChapters, playable = timedPlayable,
                    initialChapterIndex = 0, initialPositionSeconds = 115L, autoPlay = playing)
                factory.current.simulateReady(120_000L)
                manager.skipForward(seconds)
                assertEquals(1, manager.playerState.value.currentChapterIndex)
                assertEquals((seconds - 5) * 1000L, manager.playerState.value.currentPositionMs)
                factory.current.simulateReady(120_000L)
                assertEquals(playing, factory.current.isPlaying)
                manager.undoLastSeek()
                assertEquals(0, manager.playerState.value.currentChapterIndex)
                assertEquals(115_000L, manager.playerState.value.currentPositionMs)
                assertFalse(manager.playerState.value.canUndoSeek)

                manager.loadAndPlayBook(book, timedChapters, playable = timedPlayable,
                    initialChapterIndex = 1, initialPositionSeconds = 5L, autoPlay = playing)
                factory.current.simulateReady(120_000L)
                manager.skipBackward(seconds)
                assertEquals(0, manager.playerState.value.currentChapterIndex)
                assertEquals((125 - seconds) * 1000L, manager.playerState.value.currentPositionMs)
                factory.current.simulateReady(120_000L)
                assertEquals(playing, factory.current.isPlaying)
                manager.undoLastSeek()
                assertEquals(1, manager.playerState.value.currentChapterIndex)
                assertEquals(5_000L, manager.playerState.value.currentPositionMs)
            }
        }
    }

    @Test
    fun `cross chapter skip saves the landing anchor after ready`() = playerTest { manager, factory ->
        val timedChapters = chapters.map { it.copy(durationSeconds = 120L) }
        val timedPlayable = playable.mapIndexed { index, item -> item.copy(chapter = timedChapters[index]) }
        manager.loadAndPlayBook(book, timedChapters, playable = timedPlayable,
            initialPositionSeconds = 115L, autoPlay = false)
        factory.current.simulateReady(120_000L)
        manager.skipForward(30)
        factory.current.simulateReady(120_000L)
        runCurrent()
        assertEquals(1, dao.savedProgress.single().currentChapterIndex)
        assertEquals(25L, dao.savedProgress.single().currentPositionSeconds)
        assertFalse(factory.current.isPlaying)
        manager.undoLastSeek()
        factory.current.simulateReady(120_000L)
        runCurrent()
        assertEquals(0, dao.savedProgress.single().currentChapterIndex)
        assertEquals(115L, dao.savedProgress.single().currentPositionSeconds)
        assertFalse(factory.current.isPlaying)
    }

    @Test
    fun `paused chapter navigation checkpoints once at ready and undo persists without play or pause`() {
        var writes = 0
        val recordingDao = object : AudiobookDao by dao {
            override suspend fun savePlaybackProgress(progress: PlaybackProgressEntity) {
                writes++
                dao.savePlaybackProgress(progress)
            }
        }
        listeningState = ListeningStateStore(recordingDao, dispatcher)
        playerTest { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = false)
            factory.current.simulateReady(90_000L)
            runCurrent()
            assertEquals("initial load is not a manual checkpoint", 0, writes)
            manager.seekTo(42_000L)
            runCurrent()
            assertEquals(1, writes)
            manager.nextChapter()
            runCurrent()
            assertEquals(1, writes)
            assertEquals(0, dao.savedProgress.single().currentChapterIndex)
            factory.current.simulateReady(90_000L)
            runCurrent()
            assertEquals(2, writes)
            assertEquals(1, dao.savedProgress.single().currentChapterIndex)
            assertEquals(0L, dao.savedProgress.single().currentPositionSeconds)
            factory.current.simulateReady(90_000L)
            runCurrent()
            assertEquals("repeated READY does not rewrite the checkpoint", 2, writes)
            manager.undoLastSeek()
            factory.current.simulateReady(90_000L)
            runCurrent()
            assertEquals(3, writes)
            assertEquals(0, dao.savedProgress.single().currentChapterIndex)
            assertEquals(42L, dao.savedProgress.single().currentPositionSeconds)
            manager.nextChapter()
            factory.current.simulateReady(90_000L)
            runCurrent()
            manager.previousChapter()
            factory.current.simulateReady(90_000L)
            runCurrent()
            assertEquals(5, writes)
            assertEquals(0, dao.savedProgress.single().currentChapterIndex)
            assertEquals(0L, dao.savedProgress.single().currentPositionSeconds)
            assertFalse(factory.current.isPlaying)
        }
    }

    @Test
    fun `replaced prepare and rejected seek cannot checkpoint a manual target`() = playerTest { manager, factory ->
        manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = false)
        factory.current.simulateReady(90_000L)
        manager.seekTo(42_000L)
        runCurrent()
        val saved = dao.savedProgress.single()
        manager.nextChapter()
        manager.prepareChapter(0, startPositionMs = 20_000L, autoPlay = false)
        factory.current.simulateReady(90_000L)
        runCurrent()
        assertEquals(saved, dao.savedProgress.single())
        manager.nextChapter()
        factory.current.simulateReady(90_000L)
        manager.prepareChapter(0, startPositionMs = 20_000L, autoPlay = false)
        factory.current.simulateReady(90_000L)
        runCurrent()
        assertEquals("a queued old checkpoint cannot save after its prepare was replaced", saved, dao.savedProgress.single())
        manager.nextChapter()
        factory.current.simulateReady(90_000L)
        runCurrent()
        manager.undoLastSeek()
        factory.current.simulateReady(10_000L)
        runCurrent()
        assertEquals("undo beyond resolved duration is not applied or persisted", 1,
            dao.savedProgress.single().currentChapterIndex)
        assertEquals(0L, dao.savedProgress.single().currentPositionSeconds)
    }

    @Test
    fun `skip with unknown current duration preserves the existing anchor`() = playerTest { manager, factory ->
        val timedChapters = chapters.map { it.copy(durationSeconds = 0L) }
        val timedPlayable = playable.mapIndexed { index, item -> item.copy(chapter = timedChapters[index]) }
        manager.loadAndPlayBook(book, timedChapters, playable = timedPlayable,
            initialPositionSeconds = 42L, autoPlay = false)
        factory.current.simulateReady(0L)
        manager.skipForward(30)
        manager.skipBackward(15)
        assertEquals(0, manager.playerState.value.currentChapterIndex)
        assertEquals(42_000L, manager.playerState.value.currentPositionMs)
    }

    @Test
    fun `skip traverses short chapters and clamps only at edition ends`() = playerTest { manager, factory ->
        val timedChapters = chapters.map { it.copy(durationSeconds = 10L) }
        val timedPlayable = playable.mapIndexed { index, item -> item.copy(chapter = timedChapters[index]) }
        manager.loadAndPlayBook(book, timedChapters, playable = timedPlayable, autoPlay = false)
        factory.current.simulateReady(10_000L)
        manager.skipForward(60)
        val expectedIndex = minOf(6, timedChapters.lastIndex)
        assertEquals(expectedIndex, manager.playerState.value.currentChapterIndex)
        assertEquals(if (timedChapters.size > 6) 0L else 10_000L,
            manager.playerState.value.currentPositionMs)
        factory.current.simulateReady(10_000L)
        assertEquals(10_000L, factory.current.currentPosition)
        manager.skipBackward(60)
        assertEquals(0, manager.playerState.value.currentChapterIndex)
        assertEquals(0L, manager.playerState.value.currentPositionMs)
        manager.skipBackward(10)
        assertEquals(0L, manager.playerState.value.currentPositionMs)
    }

    @Test
    fun `skip stops before unknown chapter durations and explicit seek stays chapter local`() = playerTest { manager, factory ->
        val timedChapters = chapters.mapIndexed { index, chapter ->
            chapter.copy(durationSeconds = if (index == 1) 0L else 120L)
        }
        val timedPlayable = playable.mapIndexed { index, item -> item.copy(chapter = timedChapters[index]) }
        manager.loadAndPlayBook(book, timedChapters, playable = timedPlayable,
            initialPositionSeconds = 115L, autoPlay = false)
        factory.current.simulateReady(120_000L)
        manager.skipForward(30)
        assertEquals(0, manager.playerState.value.currentChapterIndex)
        assertEquals(120_000L, manager.playerState.value.currentPositionMs)
        manager.seekTo(500_000L)
        assertEquals(0, manager.playerState.value.currentChapterIndex)
        assertEquals(120_000L, manager.playerState.value.currentPositionMs)
    }

    @Test
    fun `each manual chapter navigation can return to the original anchor once`() {
        playerTest { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable,
                initialChapterIndex = 0, initialPositionSeconds = 42L, autoPlay = false)
            factory.current.simulateReady(chapters[0].durationSeconds * MILLIS_PER_SECOND)
            manager.nextChapter()
            assertTrue(manager.playerState.value.canUndoSeek)
            assertEquals(42_000L, manager.playerState.value.undoFromPositionMs)
            manager.undoLastSeek()
            assertEquals(0, manager.playerState.value.currentChapterIndex)
            assertEquals(42_000L, manager.playerState.value.currentPositionMs)
            assertFalse(manager.playerState.value.canUndoSeek)

            manager.selectChapter(1)
            manager.previousChapter()
            assertTrue(manager.playerState.value.canUndoSeek)
            manager.undoLastSeek()
            assertEquals(1, manager.playerState.value.currentChapterIndex)
            assertEquals(0L, manager.playerState.value.currentPositionMs)
            assertFalse(manager.playerState.value.canUndoSeek)
            manager.undoLastSeek()
            assertEquals(1, manager.playerState.value.currentChapterIndex)
        }
    }

    @Test
    fun `automatic chapter advance does not offer a manual jump undo`() {
        playerTest { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = true)
            factory.current.simulateReady(chapters[0].durationSeconds * MILLIS_PER_SECOND)
            factory.current.simulateEnded()
            assertEquals(1, manager.playerState.value.currentChapterIndex)
            assertFalse(manager.playerState.value.canUndoSeek)
        }
    }

    @Test
    fun `manual seek during rewind preparation survives pause immediately after ready`() {
        val clock = TestClock().apply { ms = 6000L }
        playerTest(clock = clock) { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable, initialPositionSeconds = 30L,
                resumePausedAtEpochMs = 1000L, autoPlay = true)
            assertEquals(27_000L, manager.playerState.value.currentPositionMs)
            manager.seekTo(5000L)
            factory.current.simulateReady(90_000L)
            manager.pause()
            runCurrent()
            assertEquals(5000L, factory.current.currentPosition)
            assertEquals(5000L, manager.playerState.value.currentPositionMs)
            assertEquals(5L, dao.savedProgress.single().currentPositionSeconds)
            assertEquals(6000L, dao.savedProgress.single().lastPausedAtEpochMs)
        }
    }

    @Test
    fun `buffering seek to zero replaces the pending resume anchor`() {
        playerTest { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable,
                initialChapterIndex = 0, initialPositionSeconds = 42L, autoPlay = false)
            manager.seekTo(0L)
            factory.current.simulateReady(chapters[0].durationSeconds * MILLIS_PER_SECOND)
            assertEquals(0L, factory.current.currentPosition)
            assertEquals(0L, manager.playerState.value.currentPositionMs)
        }
    }

    // ---------------------------------------------------------------------
    // Spec-16 T3: persistent undo — the «Повернутися» offer survives a restart
    // (SeekHistory is a thin facade over the event log)
    // ---------------------------------------------------------------------

    @Test
    fun `the undo offer survives a restart via the event log`() {
        val clock = TestClock()
        // Session 1: a 9-minute seek leaves a SEEK candidate in the log
        // (a non-autoplay load records no RESUME).
        playerTest(clock = clock) { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable, initialChapterIndex = 0, initialPositionSeconds = 60L, autoPlay = false)
            factory.current.simulateReady(chapters[0].durationSeconds * MILLIS_PER_SECOND)
            manager.seekTo(600_000L)
            awaitEvents(1) // the SEEK
            assertEquals(60L, dao.savedPlaybackEvents.single().fromPositionSeconds)
            assertEquals(600L, dao.savedPlaybackEvents.single().positionSeconds)
        }
        // Session 2 (process death): same repository, listener still where the
        // jump landed → the pre-jump position is offered again. The restore
        // runs on the injected test scheduler (#101), so runCurrent() drains
        // it deterministically — no wall-clock budget to flake under load.
        playerTest(clock = clock) { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable, initialChapterIndex = 0, initialPositionSeconds = 600L, autoPlay = false)
            factory.current.simulateReady(chapters[0].durationSeconds * MILLIS_PER_SECOND)
            runCurrent()
            assertTrue("restart must re-offer the pre-jump position", manager.playerState.value.canUndoSeek)
            assertEquals(60_000L, manager.playerState.value.undoFromPositionMs)
        }
    }

    @Test
    fun `undo logs the jump back and a restart never re-offers it`() {
        val clock = TestClock()
        playerTest(clock = clock) { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable, initialChapterIndex = 0, initialPositionSeconds = 60L, autoPlay = false)
            factory.current.simulateReady(chapters[0].durationSeconds * MILLIS_PER_SECOND)
            manager.seekTo(600_000L)
            awaitEvents(1)
            assertTrue(manager.playerState.value.canUndoSeek)

            manager.undoLastSeek()
            assertFalse(manager.playerState.value.canUndoSeek)
            awaitEvents(2) // SEEK + the undo-back SEEK

            // The jump back is itself a SEEK, logged with its from-position
            // withheld so it can never become the next undo candidate.
            val undoBack = dao.savedPlaybackEvents.last { it.kind == PlaybackEventKind.SEEK }
            assertEquals(60L, undoBack.positionSeconds)
            assertNull("undo-back must not carry a from-position", undoBack.fromPositionSeconds)
        }
        // A restart at the undone position must NOT re-offer the consumed jump.
        playerTest(clock = clock) { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable, initialChapterIndex = 0, initialPositionSeconds = 60L, autoPlay = false)
            factory.current.simulateReady(chapters[0].durationSeconds * MILLIS_PER_SECOND)
            runCurrent()
            assertFalse("a consumed undo must never re-offer", manager.playerState.value.canUndoSeek)
        }
    }

    @Test
    fun `restart away from the landing position does not re-offer`() {
        val clock = TestClock()
        playerTest(clock = clock) { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable, initialChapterIndex = 0, initialPositionSeconds = 60L, autoPlay = false)
            factory.current.simulateReady(chapters[0].durationSeconds * MILLIS_PER_SECOND)
            manager.seekTo(600_000L)
            awaitEvents(1)
        }
        // The listener has moved on — far from the landing point, so the stale
        // candidate must stay silent.
        playerTest(clock = clock) { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable, initialChapterIndex = 0, initialPositionSeconds = 1_800L, autoPlay = false)
            factory.current.simulateReady(chapters[0].durationSeconds * MILLIS_PER_SECOND)
            runCurrent()
            assertFalse(manager.playerState.value.canUndoSeek)
        }
    }

    // ---------------------------------------------------------------------
    // Spec-16 T4: re-listen cycle — finishing logs COMPLETED once, starting a
    // finished book again resets to the beginning and logs RELISTEN
    // ---------------------------------------------------------------------

    @Test
    fun `finishing a book then starting it again logs the finish to relisten cycle`() {
        val clock = TestClock()
        // Session 1: play the last chapter to the very end → COMPLETED.
        playerTest(clock = clock) { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable, initialChapterIndex = chapters.lastIndex, autoPlay = true)
            factory.current.simulateReady(chapters.last().durationSeconds * MILLIS_PER_SECOND)
            awaitEvents(1) // RESUME
            factory.current.simulateEnded()
            awaitEvents(2) // + COMPLETED
            assertEquals(
                listOf(PlaybackEventKind.RESUME, PlaybackEventKind.COMPLETED),
                dao.savedPlaybackEvents.map { it.kind }
            )
        }
        // Session 2: starting the finished book again (its saved end position)
        // resets to chapter 0 / position 0 and logs RELISTEN — the history
        // now shows the honest finish → re-listen cycle.
        playerTest(clock = clock) { manager, factory ->
            val totalSeconds = chapters.sumOf { it.durationSeconds }
            manager.loadAndPlayBook(
                book, chapters, playable = playable,
                initialChapterIndex = chapters.lastIndex,
                initialPositionSeconds = totalSeconds,
                autoPlay = true
            )
            factory.current.simulateReady(chapters[0].durationSeconds * MILLIS_PER_SECOND)
            awaitEvents(3) // RESUME + COMPLETED + RELISTEN

            assertEquals(
                listOf(
                    PlaybackEventKind.RESUME, PlaybackEventKind.COMPLETED, PlaybackEventKind.RELISTEN
                ),
                dao.savedPlaybackEvents.map { it.kind }
            )
            assertEquals(0, manager.playerState.value.currentChapterIndex)
            assertEquals(0L, manager.playerState.value.currentPositionMs)
            assertEquals(playable[0].track!!.url, factory.current.lastMediaItemUri)
        }
    }

    @Test
    fun `an explicit chapter tap at position zero never relistens`() {
        val clock = TestClock()
        playerTest(clock = clock) { manager, factory ->
            // Deliberate navigation: an explicit chapter at position 0, even
            // though the book may be finished — the rule only fires for a
            // start at/after the very end of the book.
            manager.loadAndPlayBook(book, chapters, playable = playable, initialChapterIndex = 2, initialPositionSeconds = 0L, autoPlay = true)
            factory.current.simulateReady(chapters[2].durationSeconds * MILLIS_PER_SECOND)
            awaitEvents(1)

            assertEquals(listOf(PlaybackEventKind.RESUME), dao.savedPlaybackEvents.map { it.kind })
            assertEquals(2, manager.playerState.value.currentChapterIndex)
            assertEquals(0L, manager.playerState.value.currentPositionMs)
        }
    }

    @Test
    fun `resuming a nearly finished book keeps its position`() {
        val clock = TestClock()
        playerTest(clock = clock) { manager, factory ->
            // The stored player position is chapter-local. Resume 60 s before
            // the end of the selected final chapter: it is not finished, so
            // READY must seek there instead of resetting to 0 / RELISTEN.
            val resumePosition = chapters.last().durationSeconds - 60L
            manager.loadAndPlayBook(
                book, chapters, playable = playable,
                initialChapterIndex = chapters.lastIndex,
                initialPositionSeconds = resumePosition,
                autoPlay = true,
                forceRelisten = false
            )
            factory.current.simulateReady(chapters.last().durationSeconds * MILLIS_PER_SECOND)
            awaitEvents(1)

            assertEquals(listOf(PlaybackEventKind.RESUME), dao.savedPlaybackEvents.map { it.kind })
            assertEquals(chapters.lastIndex, manager.playerState.value.currentChapterIndex)
            assertEquals(resumePosition * 1000L, manager.playerState.value.currentPositionMs)
        }
    }

    @Test
    fun `opening a finished book without playing does not relisten`() {
        val clock = TestClock()
        playerTest(clock = clock) { manager, factory ->
            val totalSeconds = chapters.sumOf { it.durationSeconds }
            manager.loadAndPlayBook(
                book, chapters, playable = playable,
                initialChapterIndex = chapters.lastIndex,
                initialPositionSeconds = totalSeconds,
                autoPlay = false
            )
            factory.current.simulateReady(chapters.last().durationSeconds * MILLIS_PER_SECOND)
            settle()

            assertTrue("no playback started → no events at all", dao.savedPlaybackEvents.isEmpty())
            assertEquals(chapters.lastIndex, manager.playerState.value.currentChapterIndex)
            assertEquals(totalSeconds * 1000L, manager.playerState.value.currentPositionMs)
        }
    }

    @Test
    fun `forceRelisten resets a start that position alone would keep`() {
        val clock = TestClock()
        playerTest(clock = clock) { manager, factory ->
            // The gap #40 decision 1 covers: a saved position strictly below
            // the book total (last chapter, in-chapter seconds) — the
            // position-based rule would RESUME here, but «Почати спочатку»
            // must deterministically restart.
            val resumePosition = chapters.last().durationSeconds - 60L
            manager.loadAndPlayBook(
                book, chapters, playable = playable,
                initialChapterIndex = chapters.lastIndex,
                initialPositionSeconds = resumePosition,
                autoPlay = true,
                forceRelisten = true
            )
            factory.current.simulateReady(chapters[0].durationSeconds * MILLIS_PER_SECOND)
            awaitEvents(1) // RELISTEN replaces RESUME for the forced restart

            assertEquals(
                listOf(PlaybackEventKind.RELISTEN),
                dao.savedPlaybackEvents.map { it.kind }
            )
            assertEquals(0, manager.playerState.value.currentChapterIndex)
            assertEquals(0L, manager.playerState.value.currentPositionMs)
        }
    }

    /**
     * Builds a manager wired to a [RecordingPlayerFactory], runs [body] on the
     * shared test scheduler, and always releases the manager so its
     * progress-tracker loop cannot outlive the test.
     *
     * Spec-16 T2: [clock] injects the manager's wall clock so the event
     * capture filter (1-minute segments, 5-minute seeks) is deterministic.
     */
    // ---------------------------------------------------------------------
    // Spec-32 T4 (#234): self-healing stream URLs. A 404/403 stream failure
    // re-fetches the source page ONCE through the healer seam, re-prepares
    // with the fresh URL, and only surfaces the honest failure when the fresh
    // URL is dead too. The decision itself is the pure [StreamHealPolicy]
    // (JVM-tested in isolation); here we verify the wiring: exactly one heal,
    // no heal loops, honest state on exhaustion.
    // ---------------------------------------------------------------------

    /** A real-looking ExoPlayer HTTP failure with the given status. */
    private fun streamErrorOf(code: Int): PlaybackException {
        val cause = HttpDataSource.InvalidResponseCodeException(
            code,
            "HTTP $code",
            null,
            emptyMap(),
            DataSpec(android.net.Uri.parse(playable[0].track!!.url)),
            ByteArray(0)
        )
        return PlaybackException("HTTP $code", cause, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
    }

    @Test
    fun `late heal result cannot replace or stop a newly selected chapter`() {
        for (healedUrl in listOf(HEALED_URL, null)) {
            val result = kotlinx.coroutines.CompletableDeferred<String?>()
            playerTest(healer = HealerSeam { _, _, _ -> result.await() }) { manager, factory ->
                manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = true)
                val engine = factory.current
                engine.simulateError(streamErrorOf(404))
                runCurrent()
                manager.prepareChapter(1)
                engine.simulateReady()
                result.complete(healedUrl)
                runCurrent()
                assertEquals(1, manager.playerState.value.currentChapterIndex)
                assertEquals(playable[1].track!!.url, engine.lastMediaItemUri)
                assertTrue(engine.isPlaying)
                assertTrue(manager.playerState.value.lastErrorMsg.isBlank())
            }
        }
    }

    @Test
    fun `pause during heal is preserved when the replacement URL arrives`() {
        val result = kotlinx.coroutines.CompletableDeferred<String?>()
        playerTest(healer = HealerSeam { _, _, _ -> result.await() }) { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = true)
            val engine = factory.current
            engine.simulateError(streamErrorOf(404))
            runCurrent()
            manager.pause()
            result.complete(HEALED_URL)
            runCurrent()
            engine.simulateReady()
            assertEquals(HEALED_URL, engine.lastMediaItemUri)
            assertFalse(engine.isPlaying)
            assertFalse(manager.playerState.value.isPlaying)
        }
    }

    @Test
    fun `output interruption during heal keeps the replacement stream paused`() {
        for (reason in listOf(
            Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY,
            Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS
        )) {
            val result = kotlinx.coroutines.CompletableDeferred<String?>()
            playerTest(healer = HealerSeam { _, _, _ -> result.await() }) { manager, factory ->
                manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = true)
                val engine = factory.current
                engine.simulateError(streamErrorOf(404))
                runCurrent()
                engine.emitPlayWhenReadyChanged(false, reason)
                result.complete(HEALED_URL)
                runCurrent()
                engine.simulateReady()
                assertEquals(HEALED_URL, engine.lastMediaItemUri)
                assertFalse(engine.isPlaying)
                assertFalse(manager.playerState.value.isPlaying)
            }
        }
    }

    @Test
    fun `a 404 stream failure heals once - fresh URL re-prepares the same engine`() =
        playerTest(healer = HealerSeam { _, _, _ -> HEALED_URL }) { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable, initialChapterIndex = 0, autoPlay = true)
            val engine = factory.current

            engine.simulateError(streamErrorOf(404))
            runCurrent() // the heal runs on the test dispatcher

            assertEquals("one heal retry", 2, engine.prepareCount)
            assertEquals(HEALED_URL, engine.lastMediaItemUri)
            assertEquals(HEALED_URL, manager.playerState.value.currentStreamUrl)
            assertTrue(manager.playerState.value.isBuffering)
            assertEquals("a successful heal is not a failure", 0, manager.playbackMetrics.failures())

            engine.simulateReady(90_000L)
            assertTrue(manager.playerState.value.isPlaying)
            assertEquals(HEALED_URL, manager.playerState.value.currentStreamUrl)
        }

    @Test
    fun `a 403 stream failure heals like a 404`() =
        playerTest(healer = HealerSeam { _, _, _ -> HEALED_URL }) { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable, initialChapterIndex = 0, autoPlay = true)
            val engine = factory.current

            engine.simulateError(streamErrorOf(403))
            runCurrent()

            assertEquals(2, engine.prepareCount)
            assertEquals(HEALED_URL, engine.lastMediaItemUri)
            assertEquals(0, manager.playbackMetrics.failures())
        }

    @Test
    fun `a dead fresh URL surfaces the honest failure - the heal budget allows one retry only`() =
        playerTest(healer = HealerSeam { _, _, _ -> HEALED_URL }) { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable, initialChapterIndex = 0, autoPlay = true)
            val engine = factory.current

            engine.simulateError(streamErrorOf(404))
            runCurrent()
            assertEquals("the heal retry happened", 2, engine.prepareCount)

            // The fresh URL is dead too — the budget is spent, no second heal.
            engine.simulateError(streamErrorOf(404))
            runCurrent()

            assertEquals("no heal loop", 2, engine.prepareCount)
            assertEquals(1, manager.playbackMetrics.failures())
            val state = manager.playerState.value
            assertFalse(state.isBuffering)
            assertFalse(state.isPlaying)
            assertTrue("honest unavailable message, got: ${state.lastErrorMsg}", state.lastErrorMsg.contains("недоступн"))
            awaitLedgerRows(1)
            assertEquals("STREAM_HEAL_FAILED", dao.savedFailures.first().errorCodeName)
        }

    @Test
    fun `a server error never heals`() =
        playerTest(healer = HealerSeam { _, _, _ -> error("a 500 must never reach the healer") }) { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable, initialChapterIndex = 0, autoPlay = true)
            val engine = factory.current

            engine.simulateError(streamErrorOf(500))
            runCurrent()

            assertEquals("no heal retry", 1, engine.prepareCount)
            assertEquals(1, manager.playbackMetrics.failures())
            // Issue #381: the failure text is a Ukrainian resource now —
            // the typed kind is the stable contract, not the wording.
            assertEquals(
                PlaybackErrorKind.TRANSIENT,
                manager.playerState.value.errorKind
            )
            assertTrue(manager.playerState.value.lastErrorMsg.isNotBlank())
        }

    @Test
    fun `a heal that yields nothing surfaces the honest failure`() =
        playerTest(healer = HealerSeam { _, _, _ -> null }) { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable, initialChapterIndex = 0, autoPlay = true)
            val engine = factory.current

            engine.simulateError(streamErrorOf(404))
            runCurrent()

            assertEquals("no retry without a fresh URL", 1, engine.prepareCount)
            val state = manager.playerState.value
            assertFalse(state.isBuffering)
            assertTrue("honest unavailable message, got: ${state.lastErrorMsg}", state.lastErrorMsg.contains("недоступн"))
            assertEquals(1, manager.playbackMetrics.failures())
            awaitLedgerRows(1)
        }

    /**
     * #701 (US45) — «Відновлювач» is written from the ONE point where the heal
     * turns into a remedy, so this callback IS the stream half's write door: if
     * it fired on a heal that produced nothing, the award would claim a rescue
     * that never happened (ADR-0014); if it stopped firing on a real remedy,
     * the award would silently become unreachable and nothing else would
     * notice.
     *
     * Every refusal the manager itself makes is a case here: no fresh URL, the
     * SAME URL, audio the app blocks — plus the 403, which heals exactly like
     * the 404.
     */
    @Test
    fun `the stream heal reports a rescue once and only for a real fresh URL`() {
        val cases = listOf(
            "a 404 with a fresh URL" to Triple(HealerSeam { _, _, _ -> HEALED_URL }, 404, 1),
            "a 403 with a fresh URL" to Triple(HealerSeam { _, _, _ -> HEALED_URL }, 403, 1),
            "a heal that yields nothing" to Triple(HealerSeam { _, _, _ -> null }, 404, 0),
            "a heal that returns the same URL" to Triple(HealerSeam { _, _, failed -> failed }, 404, 0),
            "a heal that returns blocked audio" to Triple(HealerSeam { _, _, _ -> BLOCKED_URL }, 404, 0)
        )
        for ((name, case) in cases) {
            val (healer, status, expected) = case
            var healed = 0
            playerTest(healer = healer, onStreamHealed = { healed++ }) { manager, factory ->
                manager.loadAndPlayBook(book, chapters, playable = playable, initialChapterIndex = 0, autoPlay = true)
                factory.current.simulateError(streamErrorOf(status))
                runCurrent()
                assertEquals(name, expected, healed)
            }
        }
    }

    /**
     * The heal budget is one retry per chapter prepare, so ONE rescue cannot be
     * reported twice: the fresh URL is dead too and the second failure never
     * reaches the healer at all.
     */
    @Test
    fun `a second failure in the same prepare is not a second rescue`() {
        var healed = 0
        playerTest(healer = HealerSeam { _, _, _ -> HEALED_URL }, onStreamHealed = { healed++ }) { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable, initialChapterIndex = 0, autoPlay = true)
            val engine = factory.current

            engine.simulateError(streamErrorOf(404))
            runCurrent()
            assertEquals("the first heal is a rescue", 1, healed)

            engine.simulateError(streamErrorOf(404))
            runCurrent()
            assertEquals("the budget is spent — no second rescue", 1, healed)
        }
    }

    /**
     * A YouTube watch URL never changes, so that branch only re-asks the
     * resolver: it cannot tell a rescue from a second failure, and recording it
     * would record an attempt as a success (ADR-0014). The award's stream door
     * therefore stays silent there.
     */
    @Test
    fun `a YouTube heal is not a rescue - nothing there proves a fresh URL`() {
        var healed = 0
        val youTubePlayable = playable.mapIndexed { index, chapter ->
            if (index == 0) chapter.copy(track = chapter.track!!.copy(url = YOUTUBE_WATCH_URL)) else chapter
        }
        playerTest(healer = HealerSeam { _, _, _ -> HEALED_URL }, onStreamHealed = { healed++ }) { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = youTubePlayable, initialChapterIndex = 0, autoPlay = true)
            factory.current.simulateError(streamErrorOf(404))
            runCurrent()

            assertEquals("watch-URL re-resolution proves no rescue", 0, healed)
        }
    }

    @Test
    fun `selecting a missing track stops old audio and retains requested chapter position`() = playerTest { manager, factory ->
        val incomplete = playable.mapIndexed { index, item ->
            if (index == 1) item.copy(track = null) else item
        }
        manager.loadAndPlayBook(book, chapters, playable = incomplete, autoPlay = true)
        val engine = factory.current
        engine.simulateReady()
        assertTrue(engine.isPlaying)

        manager.prepareChapter(1, startPositionMs = 42_000)

        assertFalse("Previous audio stops on a missing chapter", engine.isPlaying)
        assertTrue(engine.stopCount > 0)
        assertEquals(1, manager.playerState.value.currentChapterIndex)
        assertEquals(42_000L, manager.playerState.value.currentPositionMs)
        assertFalse(manager.playerState.value.isBuffering)
        assertTrue(manager.playerState.value.lastErrorMsg.isNotBlank())
        engine.simulateReady()
        assertFalse("A late READY cannot restart the old media", engine.isPlaying)
    }

    @Test
    fun `a book without chapters stops the engine and surfaces the honest unavailable state`() = playerTest { manager, factory ->
        // Arrange -- the PREVIOUS book is loaded and playing on the engine
        // (the 2026-08-26 device bug scene: «грає попередня книга»).
        manager.loadAndPlayBook(book, chapters, playable = playable, initialChapterIndex = 0, autoPlay = true)
        val engine = factory.current
        engine.simulateReady()
        assertTrue(engine.isPlaying)
        val previousPrepareCount = engine.prepareCount
        awaitEvents(1) // the healthy load records its RESUME event

        // Act -- the user opens a book whose chapters never resolved: the
        // source page carries no playerjs audio at all (0 chapters, 0 tracks).
        val chapterless = TestDataFactory.dataBooks().first { it.id != book.id }
        manager.loadAndPlayBook(chapterless, emptyList(), playable = emptyList(), autoPlay = true)

        // Assert -- the engine is stopped: the previous book's audio must not
        // keep playing under the new book's UI, and nothing is fabricated.
        assertTrue("the engine must be stopped", engine.stopCount > 0)
        assertFalse("no audio may keep playing", engine.isPlaying)
        assertEquals(
            "a chapterless book must never reach the engine",
            previousPrepareCount,
            engine.prepareCount
        )

        // Assert -- the honest state per ADR-0014/ADR-0019: the unavailable
        // book is surfaced with its «недоступна» message and NO fake
        // «00:01» duration placeholder.
        val state = manager.playerState.value
        assertEquals(chapterless.id, state.currentBook?.id)
        assertTrue(state.chapters.isEmpty())
        assertEquals("no fabricated 1s duration", 0L, state.durationMs)
        assertFalse(state.isBuffering)
        assertTrue(
            "the honest unavailable state must surface",
            state.lastErrorMsg.contains("недоступна", ignoreCase = true)
        )

        // Assert -- no fabricated RESUME event for a book that never played.
        assertEventCountStays(1)
    }

    @Test
    fun `downloaded youtube chapter plays offline without resolving the watch URL`() {
        var resolutions = 0
        playerTest(resolver = { resolutions++; null }) { manager, factory ->
            val file = java.io.File.createTempFile("youtube", ".mp3", context.cacheDir)
            try {
                file.writeBytes(ByteArray(1024))
                val track = playable[0].track!!.copy(
                    url = YOUTUBE_WATCH_URL, localFilePath = file.absolutePath, isDownloaded = true
                )
                manager.loadAndPlayBook(
                    book, chapters, playable = listOf(playable[0].copy(track = track)), autoPlay = true
                )
                runCurrent()
                assertEquals(0, resolutions)
                assertEquals(1, factory.current.prepareCount)
                assertEquals(android.net.Uri.fromFile(file).toString(), factory.current.lastMediaItemUri)
            } finally {
                file.delete()
            }
        }
    }

    @Test
    fun `a youtube track resolves per use and prepares the engine with the resolved url`() = playerTest(
        resolver = { "https://cdn.example.org/fresh-audio.m4a" }
    ) { manager, factory ->
        // Arrange -- the persisted track locator is a YouTube watch URL
        // (spec 2026-08-26: an audio-less 4read page persists the embed's
        // watch URL; the signed stream URL never is).
        val ytTrack = playable[0].track!!.copy(url = "https://www.youtube.com/watch?v=ozaZXk5Qcwc")
        manager.loadAndPlayBook(
            book,
            chapters,
            playable = listOf(playable[0].copy(track = ytTrack)),
            autoPlay = true
        )
        runCurrent() // the resolution launch rides the test scheduler

        // Assert -- the engine prepared the RESOLVED url, never the watch URL
        val engine = factory.current
        assertEquals(1, engine.prepareCount)
        assertEquals("https://cdn.example.org/fresh-audio.m4a", engine.lastMediaItemUri)
    }

    @Test
    fun `a failed youtube resolution reports the honest failure and never prepares the engine`() = playerTest(
        resolver = { null }
    ) { manager, factory ->
        val ytTrack = playable[0].track!!.copy(url = "https://www.youtube.com/watch?v=ozaZXk5Qcwc")
        manager.loadAndPlayBook(
            book,
            chapters,
            playable = listOf(playable[0].copy(track = ytTrack)),
            autoPlay = true
        )
        runCurrent()

        assertEquals("no fabricated audio", 0, factory.current.prepareCount)
        val state = manager.playerState.value
        assertFalse(state.isBuffering)
        assertTrue(
            "the honest unavailable state must surface",
            state.lastErrorMsg.contains("недоступна", ignoreCase = true)
        )
    }

    @Test
    fun `the smart retry unavailability surfaces the honest UNAVAILABLE state`() = playerTest { manager, _ ->
        // Arrange — a book is loaded (the remote died before this; the smart
        // retry's re-resolve chain found nothing and the memo is exhausted).
        manager.loadAndPlayBook(book, chapters, playable = playable, initialChapterIndex = 0, autoPlay = true)

        // Act — #471: the bounded retry reports «Книга недоступна» instead of
        // knocking on the dead remote again (no fabricated retry, CR-002).
        manager.reportRetryUnavailable()

        // Assert — title-only UNAVAILABLE card: PlayerScreen shows the
        // explicit browser doors for any BROWSER source next to it.
        val state = manager.playerState.value
        assertEquals(PlaybackErrorKind.UNAVAILABLE, state.errorKind)
        assertFalse(state.isBuffering)
        assertFalse(state.isPlaying)
        assertTrue(
            "the honest unavailable state must surface",
            state.lastErrorMsg.contains("недоступна", ignoreCase = true)
        )
        assertEquals(1, manager.playbackMetrics.failureByCode()["SMART_RETRY_UNAVAILABLE"])
    }

    @Test
    fun `a user-initiated prepare resets the heal budget`() {
        var healCalls = 0
        playerTest(healer = HealerSeam { _, _, _ -> if (++healCalls == 1) HEALED_URL else HEALED_URL_2 }) { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable, initialChapterIndex = 0, autoPlay = true)
            val engine = factory.current

            engine.simulateError(streamErrorOf(404))
            runCurrent() // heal 1: budget 0 -> 1
            assertEquals(2, engine.prepareCount)
            engine.simulateReady(90_000L)

            manager.prepareChapter(0) // user-initiated: budget resets
            engine.simulateError(streamErrorOf(404))
            runCurrent() // heal 2 again: budget 0 -> 1

            assertEquals("prepare + heal + user prepare + heal", 4, engine.prepareCount)
            assertEquals(HEALED_URL_2, engine.lastMediaItemUri)
            assertEquals(0, manager.playbackMetrics.failures())
        }
    }

    // ---------------------------------------------------------------------
    // #504: playback fallback to a direct source of the same narration. A
    // proven-remote 403/404 swaps the SAME chapter from a VERIFIED sibling
    // (same real narrator, same chapter count) automatically, once per
    // chapter prepare. The pure pieces ([PlaybackFallbackPolicy], the
    // sibling [PlaybackFallbackResolver]) are JVM-tested in isolation; here
    // we verify the wiring: the swap, the budget, the honest miss, and that
    // Listening State never forks.
    // ---------------------------------------------------------------------

    private fun soundbooks1972() = book.copy(
        sourceUrl = "https://sound-books.net/zarubizhna-literatura/1972-model.html",
        narrator = "Читач"
    ).also { it.mergeKey = "soundbooks-recovery-1972"; it.language = "uk" }

    private fun recovery1972Tracks(durations: List<Long>, sourceId: String, host: String) = durations.mapIndexed { index, duration ->
        SourceCatalog.PlayableChapter(
            chapters.first().copy(id = "$sourceId-1972-$index", bookId = book.id,
                chapterIndex = index, durationSeconds = duration),
            playable.first().track!!.copy(id = "$sourceId-1972-track-$index", sourceId = sourceId,
                trackIndex = index, url = "https://$host/audio/1972-$index.mp3"),
            sourceId
        )
    }

    private fun recovery1972Row(narrator: String = "Читач", count: Int = 2) =
        com.slukhayka.audiobooks.data.db.BookRow(
            id = "mirror-1972", title = book.title, author = book.author, narrator = narrator,
            description = "", coverDrawableRes = 0, genre = "",
            sourceUrl = "https://sluhay.com.ua/book/1972", totalChapters = count,
            mergeKey = "soundbooks-recovery-1972", language = "uk"
        )

    @Test
    fun `Soundbooks expired URL refresh resumes the same chapter at 34 minutes 15 seconds`() =
        playerTest(healer = HealerSeam { _, index, _ -> assertEquals(0, index); HEALED_URL }) { manager, factory ->
            val tracks = recovery1972Tracks(listOf(2400L, 1200L), "soundbooks", "arch.sound-books.net")
            manager.loadAndPlayBook(soundbooks1972(), tracks.map { it.chapter }, tracks, initialPositionSeconds = 2055L)
            factory.current.simulateError(streamErrorOf(403))
            runCurrent()
            assertEquals(HEALED_URL, factory.current.lastMediaItemUri)
            factory.current.simulateReady(2_400_000L)
            assertEquals(2_055_000L, factory.current.currentPosition)
            assertEquals(2_055_000L, manager.playerState.value.currentPositionMs)
            assertEquals(book.id, manager.playerState.value.currentBook!!.id)
            assertEquals(0, manager.playerState.value.currentChapterIndex)
            assertTrue(manager.playerState.value.isPlaying)
            assertFalse(manager.playerState.value.isBuffering)
        }

    @Test
    fun `Soundbooks compatible alternate resumes at 34 minutes 15 seconds after source refresh fails`() {
        var resolutions = 0
        val mirror = recovery1972Tracks(listOf(2400L, 1200L), "sluhayua", "sluhay.com.ua")
        val resolver = PlaybackFallbackResolver(siblingsFor = { _, _ -> listOf(recovery1972Row()) },
            chaptersFor = { resolutions++; mirror })
        playerTest(healer = HealerSeam { _, _, _ -> null },
            fallback = FallbackSeam { current, count, index, failed -> resolver.resolve(current, count, index, failed) }) { manager, factory ->
            val tracks = recovery1972Tracks(listOf(2400L, 1200L), "soundbooks", "arch.sound-books.net")
            manager.loadAndPlayBook(soundbooks1972(), tracks.map { it.chapter }, tracks, initialPositionSeconds = 2055L)
            factory.current.simulateError(streamErrorOf(404))
            runCurrent()
            assertEquals(1, resolutions)
            assertEquals(2, factory.current.prepareCount)
            assertEquals(mirror.first().track!!.url, factory.current.lastMediaItemUri)
            factory.current.simulateReady(2_400_000L)
            assertTrue(manager.playerState.value.isPlaying)
            assertEquals(2_055_000L, factory.current.currentPosition)
            assertEquals(2_055_000L, manager.playerState.value.currentPositionMs)
            assertEquals(book.id, manager.playerState.value.currentBook!!.id)
            assertEquals(tracks.map { it.chapter }, manager.playerState.value.chapters)
        }
    }

    @Test
    fun `Soundbooks recovery never reuses 34 minutes 15 seconds on unproved alternatives`() {
        for (case in listOf("different-boundaries", "unknown-duration", "different-count", "different-voice", "unavailable")) {
            var resolutions = 0
            val durations = when (case) {
                "different-boundaries" -> listOf(2100L, 1500L) // Same count and total; different cuts.
                "unknown-duration" -> listOf(0L, 1200L)
                "different-count" -> listOf(1200L, 1200L, 1200L)
                else -> listOf(2400L, 1200L)
            }
            val row = recovery1972Row(narrator = if (case == "different-voice") "Інший читач" else "Читач", count = durations.size)
            val mirror = recovery1972Tracks(durations, "sluhayua", "sluhay.com.ua")
            val resolver = PlaybackFallbackResolver(siblingsFor = { _, _ -> listOf(row) }, chaptersFor = {
                resolutions++
                if (case == "unavailable") throw java.io.IOException("mirror unavailable")
                mirror
            })
            playerTest(healer = HealerSeam { _, _, _ -> null },
                fallback = FallbackSeam { current, count, index, failed -> resolver.resolve(current, count, index, failed) }) { manager, factory ->
                val tracks = recovery1972Tracks(listOf(2400L, 1200L), "soundbooks", "arch.sound-books.net")
                manager.loadAndPlayBook(soundbooks1972(), tracks.map { it.chapter }, tracks, initialPositionSeconds = 2055L)
                factory.current.simulateError(streamErrorOf(403))
                runCurrent()
                assertEquals("case=$case never prepares the unproved alternate", 1, factory.current.prepareCount)
                assertEquals("case=$case", if (case in listOf("different-count", "different-voice")) 0 else 1, resolutions)
                assertEquals(2_055_000L, manager.playerState.value.currentPositionMs)
                assertEquals(book.id, manager.playerState.value.currentBook!!.id)
                assertEquals(PlaybackErrorKind.UNAVAILABLE, manager.playerState.value.errorKind)
                assertTrue(manager.playerState.value.lastErrorMsg.isNotBlank())
                assertFalse(manager.playerState.value.isBuffering)
                assertFalse(manager.playerState.value.isPlaying)
            }
        }
    }

    @Test
    fun `Soundbooks retry at 34 minutes 15 seconds cannot buffer forever after network loss`() = playerTest { manager, factory ->
        val tracks = recovery1972Tracks(listOf(2400L, 1200L), "soundbooks", "arch.sound-books.net")
        manager.loadAndPlayBook(soundbooks1972(), tracks.map { it.chapter }, tracks, initialPositionSeconds = 2055L)
        factory.current.simulateError(PlaybackException("network lost", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
        manager.play()
        factory.current.simulateTimeout()
        advanceTimeBy(FakePlayerEngine.PREPARE_TIMEOUT_MS / 2)
        factory.current.simulateTimeout()
        advanceTimeBy(FakePlayerEngine.PREPARE_TIMEOUT_MS / 2 + 1L)
        runCurrent()
        assertEquals(2_055_000L, manager.playerState.value.currentPositionMs)
        assertFalse(manager.playerState.value.isBuffering)
        assertFalse(manager.playerState.value.isPlaying)
        assertTrue(manager.playerState.value.lastErrorMsg.isNotBlank())
        assertTrue(manager.playbackMetrics.failureByCode().containsKey("PREPARE_TIMEOUT"))
    }

    private fun fallbackSeam(
        url: String? = FALLBACK_URL,
        sourceId: String = "soundbooks",
        seen: MutableList<Triple<Int, String?, String?>>? = null,
    ) = FallbackSeam { _, chapterCount, chapterIndex, failedSourceId ->
        seen?.add(Triple(chapterCount, failedSourceId, url))
        url?.let { PlaybackFallbackResolver.FallbackChapter(url = it, sourceId = sourceId) }
    }

    private fun noticeError() = PlaybackException(
        "Source error",
        java.io.IOException(com.slukhayka.audiobooks.data.privacy.BlockedAudioNoticeException()),
        PlaybackException.ERROR_CODE_IO_UNSPECIFIED
    )

    @Test
    fun `a Soundbooks notice from an expired URL refreshes its page before changing source`() {
        var heals = 0
        playerTest(
            healer = HealerSeam { _, _, _ -> heals++; HEALED_URL },
            fallback = FallbackSeam { _, _, _, _ -> error("Fresh source URL is available") }
        ) { manager, factory ->
            val soundbooks = book.copy(sourceUrl = "https://sound-books.net/zarubizhna-literatura/2851-temna-materiia.html")
            val tracks = playable.take(1).map { it.copy(sourceId = "soundbooks", track = it.track!!.copy(url = "https://arch.sound-books.net/4111/book-01.mp3?expires=1&md5=old")) }
            manager.loadAndPlayBook(soundbooks, chapters.take(1), tracks, initialPositionSeconds = 20)
            val position = manager.playerState.value.currentPositionMs
            factory.current.simulateError(noticeError())
            runCurrent()
            assertEquals(1, heals)
            assertEquals(HEALED_URL, factory.current.lastMediaItemUri)
            assertEquals(position, manager.playerState.value.currentPositionMs)
            assertEquals(soundbooks.id, manager.playerState.value.currentBook?.id)
        }
    }

    @Test
    fun `an unavailable refresh after a notice continues to a permitted fallback`() {
        var heals = 0
        playerTest(
            healer = HealerSeam { _, _, _ -> heals++; null },
            fallback = fallbackSeam(sourceId = "sluhayua")
        ) { manager, factory ->
            val soundbooks = book.copy(sourceUrl = "https://sound-books.net/book.html")
            val tracks = playable.take(1).map { it.copy(sourceId = "soundbooks", track = it.track!!.copy(url = "https://arch.sound-books.net/book.mp3")) }
            manager.loadAndPlayBook(soundbooks, chapters.take(1), tracks)
            factory.current.simulateError(noticeError())
            runCurrent()
            assertEquals(1, heals)
            assertEquals(FALLBACK_URL, factory.current.lastMediaItemUri)
        }
    }

    @Test
    fun `a stalled notice refresh times out before the permitted fallback`() =
        playerTest(
            healer = HealerSeam { _, _, _ -> delay(60_000); HEALED_URL },
            fallback = fallbackSeam(sourceId = "sluhayua")
        ) { manager, factory ->
            val tracks = playable.take(1).map { it.copy(sourceId = "soundbooks", track = it.track!!.copy(url = "https://arch.sound-books.net/book.mp3")) }
            manager.loadAndPlayBook(book.copy(sourceUrl = "https://sound-books.net/book.html"), chapters.take(1), tracks)
            factory.current.simulateError(noticeError())
            runCurrent()
            assertTrue(manager.playerState.value.isBuffering)
            advanceTimeBy(45_001)
            runCurrent()
            assertEquals(FALLBACK_URL, factory.current.lastMediaItemUri)
            advanceTimeBy(20_000)
            runCurrent()
            assertEquals("timed-out refresh cannot replace the fallback", FALLBACK_URL, factory.current.lastMediaItemUri)
        }

    @Test
    fun `notice in a single chapter goes straight to another source preserving position`() =
        playerTest(
            healer = HealerSeam { _, _, _ -> throw AssertionError("Do not retry the notice source") },
            fallback = fallbackSeam(sourceId = "sluhayua"),
        ) { manager, factory ->
            manager.loadAndPlayBook(book, chapters.take(1), playable.take(1), initialPositionSeconds = 20)
            val engine = factory.current
            val position = manager.playerState.value.currentPositionMs
            engine.simulateError(noticeError())
            runCurrent()
            assertEquals(2, engine.prepareCount)
            assertEquals(FALLBACK_URL, engine.lastMediaItemUri)
            assertEquals(book.id, manager.playerState.value.currentBook?.id)
            assertEquals(position, manager.playerState.value.currentPositionMs)
            assertEquals(0, manager.playbackMetrics.failures())

            engine.simulateError(noticeError())
            runCurrent()
            assertEquals("a second notice must not loop", 2, engine.prepareCount)
            assertEquals(PlaybackErrorKind.UNAVAILABLE, manager.playerState.value.errorKind)
            assertFalse(manager.playerState.value.isPlaying)
            assertFalse(manager.playerState.value.isBuffering)
        }

    @Test
    fun `notice without a replacement reports blocked content instead of playing it`() =
        playerTest(fallback = fallbackSeam(url = null)) { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable)
            factory.current.simulateError(noticeError())
            runCurrent()
            assertEquals(1, factory.current.prepareCount)
            assertEquals(PlaybackErrorKind.UNAVAILABLE, manager.playerState.value.errorKind)
            assertTrue(manager.playerState.value.lastErrorMsg.contains("Аудіо заблоковано"))
            assertFalse(manager.playerState.value.isPlaying)
            assertFalse(manager.playerState.value.isBuffering)
        }

    @Test
    fun `a late notice recovery cannot restart a dismissed player`() =
        playerTest(fallback = FallbackSeam { _, _, _, _ ->
            delay(1000)
            PlaybackFallbackResolver.FallbackChapter(FALLBACK_URL, "sluhayua")
        }) { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable)
            val engine = factory.current
            engine.simulateError(noticeError())
            runCurrent()
            manager.stopAndClear()
            advanceTimeBy(1001)
            runCurrent()
            assertNull(manager.playerState.value.currentBook)
            assertEquals(1, engine.prepareCount)
        }

    @Test
    fun `notice recovery has a bounded wait`() =
        playerTest(fallback = FallbackSeam { _, _, _, _ ->
            delay(60_000)
            PlaybackFallbackResolver.FallbackChapter(FALLBACK_URL, "sluhayua")
        }) { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable)
            factory.current.simulateError(noticeError())
            runCurrent()
            assertTrue(manager.playerState.value.isBuffering)
            advanceTimeBy(15_001)
            runCurrent()
            assertEquals(PlaybackErrorKind.UNAVAILABLE, manager.playerState.value.errorKind)
            assertFalse(manager.playerState.value.isBuffering)
            assertEquals(1, factory.current.prepareCount)
        }

    @Test
    fun `pause during notice recovery remains paused when replacement is ready`() =
        playerTest(fallback = FallbackSeam { _, _, _, _ ->
            delay(1000)
            PlaybackFallbackResolver.FallbackChapter(FALLBACK_URL, "sluhayua")
        }) { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable)
            factory.current.simulateError(noticeError())
            runCurrent()
            manager.pause()
            advanceTimeBy(1001)
            runCurrent()
            factory.current.simulateReady(90_000L)
            assertEquals(FALLBACK_URL, manager.playerState.value.currentStreamUrl)
            assertFalse(manager.playerState.value.isPlaying)
        }

    @Test
    fun `a 403 swaps the same chapter from the verified direct sibling`() =
        playerTest(fallback = fallbackSeam()) { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable, initialChapterIndex = 0, autoPlay = true)
            val engine = factory.current

            engine.simulateReady(90_000L)
            engine.simulatePlayback(27_000L)
            advanceTimeBy(1000)
            runCurrent()
            val positionBeforeFailure = manager.playerState.value.currentPositionMs
            assertEquals(27_000L, positionBeforeFailure)

            engine.simulateError(streamErrorOf(403))
            runCurrent() // the fallback runs on the test dispatcher

            assertEquals("one fallback swap", 2, engine.prepareCount)
            assertEquals(FALLBACK_URL, engine.lastMediaItemUri)
            assertEquals(FALLBACK_URL, manager.playerState.value.currentStreamUrl)
            // ADR-0007: the same book, the same logical chapter — Listening
            // State keeps its Edition and index, nothing forks.
            assertEquals(book.id, manager.playerState.value.currentBook?.id)
            assertEquals(0, manager.playerState.value.currentChapterIndex)
            assertEquals(chapters.size, manager.playerState.value.chapters.size)
            assertTrue(manager.playerState.value.isBuffering)
            assertEquals("a recovered chapter is not a failure", 0, manager.playbackMetrics.failures())
            assertTrue(
                "the swap leaves a signed trail, got: ${manager.playbackEventLog.export()}",
                manager.playbackEventLog.export().contains("FALLBACK 403")
            )

            engine.simulateReady(90_000L)
            assertTrue(manager.playerState.value.isPlaying)
            assertEquals(positionBeforeFailure, engine.currentPosition)
            assertEquals(book, manager.playerState.value.currentBook)
            assertEquals(chapters, manager.playerState.value.chapters)
            assertEquals(FALLBACK_URL, manager.playerState.value.currentStreamUrl)
        }

    @Test
    fun `late fallback success or miss cannot replace or stop another book`() {
        for (replacement in listOf(PlaybackFallbackResolver.FallbackChapter(FALLBACK_URL, "sluhayua"), null)) {
            val result = kotlinx.coroutines.CompletableDeferred<PlaybackFallbackResolver.FallbackChapter?>()
            playerTest(fallback = FallbackSeam { _, _, _, _ -> result.await() }) { manager, factory ->
                manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = true)
                factory.current.simulateError(streamErrorOf(403))
                runCurrent()

                val nextBook = TestDataFactory.dataBooks().first { it.id != book.id }
                val nextChapters = TestDataFactory.chaptersFor(nextBook)
                val nextTracks = TestDataFactory.tracksFor(nextBook, "soundbooks")
                val nextPlayable = nextChapters.mapIndexed { index, chapter ->
                    SourceCatalog.PlayableChapter(chapter, nextTracks[index], "soundbooks")
                }
                manager.loadAndPlayBook(nextBook, nextChapters, playable = nextPlayable, autoPlay = true)
                val engine = factory.current
                engine.simulateReady(90_000L)
                val prepares = engine.prepareCount
                val uri = engine.lastMediaItemUri

                result.complete(replacement)
                runCurrent()

                assertEquals(nextBook, manager.playerState.value.currentBook)
                assertEquals(nextChapters, manager.playerState.value.chapters)
                assertEquals(0, manager.playerState.value.currentChapterIndex)
                assertEquals(prepares, engine.prepareCount)
                assertEquals(uri, engine.lastMediaItemUri)
                assertTrue(engine.isPlaying)
                assertEquals(PlaybackErrorKind.NONE, manager.playerState.value.errorKind)
                assertEquals(0, manager.playbackMetrics.failures())
            }
        }
    }

    @Test
    fun `a server error never reaches the fallback seam`() =
        playerTest(
            fallback = FallbackSeam { _, _, _, _ ->
                throw AssertionError("a 500 must never reach the fallback seam")
            },
        ) { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable, initialChapterIndex = 0, autoPlay = true)
            val engine = factory.current

            engine.simulateError(streamErrorOf(500))
            runCurrent()

            assertEquals("no swap on an unproven failure", 1, engine.prepareCount)
            assertEquals(1, manager.playbackMetrics.failures())
            assertEquals(PlaybackErrorKind.TRANSIENT, manager.playerState.value.errorKind)
        }

    @Test
    fun `a fallback miss keeps the honest failure`() =
        playerTest(fallback = fallbackSeam(url = null)) { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable, initialChapterIndex = 0, autoPlay = true)
            val engine = factory.current

            engine.simulateError(streamErrorOf(404))
            runCurrent()

            assertEquals("no retry without a verified sibling", 1, engine.prepareCount)
            val state = manager.playerState.value
            assertFalse(state.isBuffering)
            assertEquals(1, manager.playbackMetrics.failures())
            awaitLedgerRows(1)
        }

    @Test
    fun `a dead fallback URL does not loop - one swap per chapter prepare`() =
        playerTest(fallback = fallbackSeam()) { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable, initialChapterIndex = 0, autoPlay = true)
            val engine = factory.current

            engine.simulateError(streamErrorOf(404))
            runCurrent()
            assertEquals("the fallback swap happened", 2, engine.prepareCount)

            // The fallback URL is dead too — the spent budget forbids a
            // second swap; the honest failure surfaces instead.
            engine.simulateError(streamErrorOf(404))
            runCurrent()

            assertEquals("no fallback loop", 2, engine.prepareCount)
            assertEquals(1, manager.playbackMetrics.failures())
            assertFalse(manager.playerState.value.isBuffering)
            assertFalse(manager.playerState.value.isPlaying)
        }

    @Test
    fun `heal runs before fallback, then the honest unavailable state`() =
        playerTest(
            healer = HealerSeam { _, _, _ -> HEALED_URL },
            fallback = fallbackSeam(),
        ) { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable, initialChapterIndex = 0, autoPlay = true)
            val engine = factory.current

            // First 404: the same-source heal (cheaper, narration trivially kept).
            engine.simulateError(streamErrorOf(404))
            runCurrent()
            assertEquals("heal first", 2, engine.prepareCount)
            assertEquals(HEALED_URL, engine.lastMediaItemUri)

            // The fresh URL is dead too: the spent heal budget yields to the
            // verified direct sibling.
            engine.simulateError(streamErrorOf(404))
            runCurrent()
            assertEquals("fallback second", 3, engine.prepareCount)
            assertEquals(FALLBACK_URL, engine.lastMediaItemUri)
            assertEquals(0, manager.playbackMetrics.failures())

            // The fallback URL is dead as well: both budgets spent, no third
            // attempt — the honest unavailable state with the ledger row.
            engine.simulateError(streamErrorOf(404))
            runCurrent()
            assertEquals("no third attempt", 3, engine.prepareCount)
            assertEquals(1, manager.playbackMetrics.failures())
            assertFalse(manager.playerState.value.isBuffering)
            assertTrue(
                "honest unavailable message, got: ${manager.playerState.value.lastErrorMsg}",
                manager.playerState.value.lastErrorMsg.contains("недоступн")
            )
            awaitLedgerRows(1)
            assertEquals("STREAM_HEAL_FAILED", dao.savedFailures.first().errorCodeName)
        }

    private fun localDocumentPlayable(
        sourceId: String = "local",
        url: String = "content://revoked.test/books/01.mp3"
    ) = playable.mapIndexed { index, item ->
        if (index == 0) {
            item.copy(
                sourceId = sourceId,
                sourceUrl = "",
                track = item.track!!.copy(
                    url = url,
                    localFilePath = null,
                    isDownloaded = true
                )
            )
        } else item
    }

    @Test
    fun `a truly unreadable local document reports local access recovery without looping`() =
        playerTest(documentReadable = { false }) { manager, factory ->
            manager.loadAndPlayBook(
                book, chapters, playable = localDocumentPlayable(),
                initialChapterIndex = 0, autoPlay = true
            )
            val engine = factory.current
            engine.simulateReady(90_000L)
            engine.simulatePlayback(42_000L)
            advanceTimeBy(1_000L)
            runCurrent()
            val position = manager.playerState.value.currentPositionMs
            assertEquals(42_000L, position)

            engine.simulateError(
                PlaybackException(
                    "revoked document", null,
                    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND
                )
            )
            runCurrent()

            val state = manager.playerState.value
            assertEquals(PlaybackErrorKind.LOCAL_ACCESS, state.errorKind)
            assertEquals("the same book stays", book.id, state.currentBook?.id)
            assertEquals("the same chapter stays", 0, state.currentChapterIndex)
            assertEquals("the same position stays", position, state.currentPositionMs)
            assertEquals("the dead document is prepared once, never looped", 1, engine.prepareCount)
            assertEquals("no network heal on a local document", 1, engine.prepareCount)
        }

    @Test
    fun `a readable content document keeps the transient failure path`() =
        playerTest(documentReadable = { true }) { manager, factory ->
            manager.loadAndPlayBook(
                book, chapters, playable = localDocumentPlayable(),
                initialChapterIndex = 0, autoPlay = true
            )
            val engine = factory.current
            engine.simulateError(
                PlaybackException(
                    "document decode failed", null,
                    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND
                )
            )
            runCurrent()

            assertEquals(PlaybackErrorKind.TRANSIENT, manager.playerState.value.errorKind)
            assertEquals(1, engine.prepareCount)
        }

    @Test
    fun `a non-local content uri failure is never treated as a local import`() =
        playerTest(documentReadable = { error("non-local content uri must not be probed") }) { manager, factory ->
            manager.loadAndPlayBook(
                book, chapters,
                playable = localDocumentPlayable(
                    sourceId = "soundbooks",
                    url = "content://foreign.test/books/01.mp3"
                ),
                initialChapterIndex = 0, autoPlay = true
            )
            val engine = factory.current
            engine.simulateError(
                PlaybackException(
                    "foreign document failure", null,
                    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND
                )
            )
            runCurrent()

            assertEquals(PlaybackErrorKind.TRANSIENT, manager.playerState.value.errorKind)
            assertEquals(1, engine.prepareCount)
        }

    @Test
    fun `the local document access probe runs off the main thread`() =
        playerTest(
            documentReadable = {
                probedOffMain.set(
                    android.os.Looper.myLooper() != android.os.Looper.getMainLooper()
                )
                false
            },
            ioDispatcher = Dispatchers.IO
        ) { manager, factory ->
            probedOffMain.set(false)
            manager.loadAndPlayBook(
                book, chapters, playable = localDocumentPlayable(),
                initialChapterIndex = 0, autoPlay = true
            )
            factory.current.simulateError(
                PlaybackException(
                    "revoked document", null,
                    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND
                )
            )
            val deadline = System.currentTimeMillis() + 5_000
            while (manager.playerState.value.errorKind != PlaybackErrorKind.LOCAL_ACCESS &&
                System.currentTimeMillis() < deadline
            ) {
                runCurrent()
                realDelay(10)
            }
            assertEquals(PlaybackErrorKind.LOCAL_ACCESS, manager.playerState.value.errorKind)
            assertTrue("SAF probe must not run on the main looper", probedOffMain.get())
        }

    private val probedOffMain = java.util.concurrent.atomic.AtomicBoolean(false)

    @Test
    fun `local playback never falls back`() =
        playerTest(fallback = fallbackSeam()) { manager, factory ->
            val localFile = java.io.File.createTempFile("fallback-local", ".mp3", context.cacheDir)
                .also { it.writeBytes(ByteArray(256)) }
            try {
                val localPlayable = playable.mapIndexed { index, item ->
                    if (index == 0) {
                        item.copy(
                            track = item.track!!.copy(
                                url = "file://${localFile.absolutePath}",
                                localFilePath = localFile.absolutePath,
                            )
                        )
                    } else item
                }
                manager.loadAndPlayBook(book, chapters, playable = localPlayable, initialChapterIndex = 0, autoPlay = true)
                val engine = factory.current

                engine.simulateError(streamErrorOf(404))
                runCurrent()

                assertEquals("a local chapter never swaps sources", 1, engine.prepareCount)
                assertEquals(1, manager.playbackMetrics.failures())
            } finally {
                localFile.delete()
            }
        }

    /** Spec-32 T4 (#234): non-function-typed holder so the trailing lambda stays the body. */
    private class HealerSeam(val heal: (suspend (String, Int, String) -> String?)?)

    /** #504: the same holder shape for the fallback seam under test. */
    private class FallbackSeam(
        val resolve: (suspend (
            AudiobookEntity,
            Int,
            Int,
            String?,
        ) -> PlaybackFallbackResolver.FallbackChapter?)?,
    )

    private fun playerTest(
        clock: TestClock? = null,
        healer: HealerSeam? = null,
        // #504: the verified-sibling lookup under test. Null keeps the
        // honest failure exactly as before.
        fallback: FallbackSeam? = null,
        // Spec 2026-08-26: the per-use stream resolution seam (YouTube watch
        // URLs). Null keeps the identity resolver (plain URL pass-through).
        resolver: (suspend (String) -> String?)? = null,
        onBookCompleted: (String) -> Unit = {},
        // #701 (US45): the self-heal success door «Відновлювач» reads. Null
        // keeps the pre-award behaviour for every other test here.
        onStreamHealed: (() -> Unit)? = null,
        // #2062: the SAF readability probe injected into the player manager.
        documentReadable: ((String) -> Boolean)? = null,
        ioDispatcher: kotlinx.coroutines.CoroutineDispatcher = dispatcher,
        body: suspend TestScope.(AudioPlayerManager, RecordingPlayerFactory) -> Unit
    ) = runTest(dispatcher) {
        val factory = RecordingPlayerFactory()
        val manager = AudioPlayerManager(
            context, listeningState,
            // ADR-0007: the fetcher yields chapter→track pairs; the explicit
            // playable list below carries the real tracks for URI assertions.
            { dao.getChaptersListForBook(it).map { ch -> SourceCatalog.PlayableChapter(ch, null) } },
            injectedPlayerFactory = factory,
            now = { clock?.ms ?: System.currentTimeMillis() },
            // Spec-32 T4 (#234): the self-healing seam — production wires
            // LibraryImport.refreshStreamUrl here; tests inject a fake.
            streamUrlHealer = healer?.heal,
            chapterFallback = fallback?.resolve,
            // Spec 2026-08-26: the YouTube per-use resolution seam.
            streamUrlResolver = resolver ?: { url -> url },
            // Spec-16 T3 flake (#101): the undo-candidate restore runs on the
            // test scheduler, so runCurrent() observes it instead of a
            // wall-clock awaitTrue budget that flakes under full-suite load.
            ioDispatcher = ioDispatcher,
            // Spec-22 T4: widget sync is a forever-running sampled collector;
            // keep it off the test scheduler.
            widgetSyncEnabled = false,
            onBookCompleted = onBookCompleted,
            onStreamHealed = onStreamHealed,
            localDocumentReadable = documentReadable
        )
        try {
            body(manager, factory)
        } finally {
            manager.release()
        }
    }

    /**
     * Waits until the event log holds at least [expected] rows. The write
     * crosses the real IO dispatcher inside the repository, so a virtual-time
     * drain cannot observe it deterministically; this polls the in-memory fake
     * with a real-time budget (same pattern as [awaitLedgerRows]).
     */
    private suspend fun TestScope.awaitEvents(expected: Int) {
        val deadline = System.currentTimeMillis() + 10_000
        while (dao.savedPlaybackEvents.size < expected && System.currentTimeMillis() < deadline) {
            runCurrent()
            realDelay(20)
        }
        assertTrue(
            "event log must hold at least $expected rows, got ${dao.savedPlaybackEvents.size}",
            dao.savedPlaybackEvents.size >= expected
        )
    }

    /**
     * Proves a negative: after a bounded real-time settle, the event log still
     * holds exactly [expected] rows (no spurious transitions leaked in).
     */
    private suspend fun TestScope.assertEventCountStays(expected: Int, settleMs: Long = 400L) {
        val deadline = System.currentTimeMillis() + settleMs
        while (System.currentTimeMillis() < deadline) {
            runCurrent()
            realDelay(10)
        }
        assertEquals("event log must stay at $expected rows", expected, dao.savedPlaybackEvents.size)
    }

    /** Bounded real-time settle so a negative assertion sees the async IO land. */
    private suspend fun TestScope.settle(ms: Long = 500L) {
        val deadline = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < deadline) {
            runCurrent()
            realDelay(10)
        }
    }

    /**
     * Waits until the durable failure ledger holds at least [expected] rows.
     * The write crosses the real IO dispatcher inside the repository, so a
     * virtual-time drain cannot observe it deterministically; this polls the
     * in-memory fake with a real-time budget instead.
     */
    private suspend fun TestScope.awaitLedgerRows(expected: Int) {
        val deadline = System.currentTimeMillis() + 10_000
        while (dao.savedFailures.size < expected && System.currentTimeMillis() < deadline) {
            runCurrent()
            realDelay(20)
        }
        assertTrue("ledger must hold $expected rows, got ${dao.savedFailures.size}", dao.savedFailures.size >= expected)
    }

    /**
     * Real-time sleep for poll loops. [delay] inside `runTest` is virtual and
     * advances the test scheduler, so a poll loop built on it busy-spins and
     * starves the real IO thread that writes the fake DAO (a wall-clock flake
     * under CI load). Sleeping on a real dispatcher yields the CPU.
     */
    private suspend fun realDelay(ms: Long) = withContext(Dispatchers.Default) { delay(ms) }

    /** Mutable wall clock for the spec-16 T2 capture-filter tests. */
    private class TestClock {
        var ms: Long = 0L
    }

    private companion object {
        /** Fixture book that is not marked downloaded, so playback streams. */
        const val STREAMING_BOOK_INDEX = 1
        const val MILLIS_PER_SECOND = 1_000L
        const val FASTER_SPEED = 1.5f
        const val SPEED_TOLERANCE = 0.001f
        /** The URL the fake healer "finds" after a 404/403 (spec-32 T4). */
        const val HEALED_URL = "https://cdn.sound-books.net/kobzar/healed-1.mp3"
        const val HEALED_URL_2 = "https://cdn.sound-books.net/kobzar/healed-2.mp3"
        const val FALLBACK_URL = "https://sound-books.net/kobzar/fallback-1.mp3"

        /** #701 (US45): audio the app refuses — never a rescue. */
        const val BLOCKED_URL = "https://4read.org/m3u/blocked-1.mp3"

        /** #701 (US45): the watch URL whose branch only re-asks the resolver. */
        const val YOUTUBE_WATCH_URL = "https://www.youtube.com/watch?v=6XIPkMFZf-0"
    }

    /**
     * #1050 — a headset that walks out of range stops playback, and that stop
     * is NOT an absence.
     *
     * Media3 pauses by itself when the output device disappears
     * (`setHandleAudioBecomingNoisy(true)`) and **never routes that through
     * `pause()`** — which is why the app needs the listener at all: without it
     * `isPlaying` stayed `true` and the transport button showed "playing" over
     * silence, the most common daily defect in the report.
     *
     * The second half is the part that could silently regress. The app's Smart
     * Rewind answers "how long was I away", and a flat battery is not an
     * absence: rewinding for it would be a surprise, not a courtesy. So this
     * handler must set `isPlaying = false` and touch **nothing else** — no
     * pause marker, no PAUSE event. Both halves are asserted below, because a
     * fix that only flipped the flag would pass a one-line test while quietly
     * arming a rewind nobody asked for.
     */
    @Test
    fun `a disappearing output device stops playback WITHOUT arming smart rewind`() =
        playerTest { manager, factory ->
            manager.loadAndPlayBook(
                book, chapters, playable = playable, initialChapterIndex = 0, autoPlay = true
            )
            val engine = factory.current
            // The engine must reach READY before anything is "playing" — the
            // same two-step every other test in this file uses.
            engine.simulateReady(chapters[0].durationSeconds * MILLIS_PER_SECOND)
            engine.notifyIsPlayingChanged(true)
            // Advance playback so a `playback_progress` row EXISTS: `pause()`
            // persists through `UPDATE … WHERE bookId = ?`, which would match
            // zero rows (and write nothing) without a row to update.
            engine.simulatePlayback(30_000L)
            manager.seekTo(30_000L)
            assertTrue("передумова: книга грає", manager.playerState.value.isPlaying)

            // The pause marker BEFORE the disconnect, so we can prove the
            // handler did not write a new one. The event log is read the same
            // way — and note that STARTING playback legitimately records a
            // RESUME event, which is why the assertion below counts PAUSE
            // events rather than the whole log (an earlier version compared
            // raw sizes and blamed the handler for the test's own setup).
            val before = listeningState.getProgressSync(book.id)?.lastPausedAtEpochMs
            val pausesBefore = dao.getPlaybackEventsForBookSource(book.id, "")
                .count { it.kind == PlaybackEventKind.PAUSE }

            // Act — the device disappears. Media3 raises this itself.
            engine.emitPlayWhenReadyChanged(
                playWhenReady = false,
                reason = Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY
            )

            // It IS a stop: the transport must not claim to be playing.
            assertFalse(
                "після зникнення пристрою стан не має казати «грає»",
                manager.playerState.value.isPlaying
            )
            // …and it is NOT an absence: Smart Rewind must stay disarmed.
            //
            // The wait is what makes this assertion real. `persistPausedAt`
            // writes on the IO dispatcher, so a handler that DID arm the
            // rewind would still look innocent at the instant we checked —
            // the write simply had not landed yet. That is exactly how the
            // first version of this test passed against a mutated handler:
            // it compared too early and proved nothing. Waiting gives the
            // wrong implementation time to incriminate itself.
            var after = before
            val deadline = System.currentTimeMillis() + 2_000
            while (System.currentTimeMillis() < deadline) {
                after = listeningState.getProgressSync(book.id)?.lastPausedAtEpochMs
                if (after != before) break
                kotlinx.coroutines.delay(20)
            }
            assertEquals(
                "від'єднання гарнітури не має ставити мітку паузи",
                before,
                after
            )
            assertEquals(
                "від'єднання гарнітури не має писати подію PAUSE",
                pausesBefore,
                dao.getPlaybackEventsForBookSource(book.id, "")
                    .count { it.kind == PlaybackEventKind.PAUSE }
            )
        }

    /**
     * The contrast that gives the test above its meaning: an ORDINARY pause
     * DOES arm Smart Rewind. Without this, a handler that simply did nothing
     * would satisfy the assertions above.
     */
    @Test
    fun `an ordinary pause DOES arm smart rewind`() = playerTest { manager, factory ->
        manager.loadAndPlayBook(
            book, chapters, playable = playable, initialChapterIndex = 0, autoPlay = true
        )
        val engine = factory.current
        engine.simulateReady(chapters[0].durationSeconds * MILLIS_PER_SECOND)
        engine.notifyIsPlayingChanged(true)
        // Same session shape as the disconnect test, so the two differ ONLY in
        // what caused the stop.
        engine.simulatePlayback(30_000L)
        manager.seekTo(30_000L)

        manager.pause()

        // `persistPausedAt` launches the write on the IO dispatcher, so the
        // read must WAIT for it — asserting straight after `pause()` is a race
        // that passes or fails by timing, not by behaviour. (Same class of
        // mistake the earlier #1081 test made with `Dispatchers.IO`.)
        val deadline = System.currentTimeMillis() + 5_000
        var marker: Long? = null
        while (System.currentTimeMillis() < deadline) {
            marker = listeningState.getProgressSync(book.id)?.lastPausedAtEpochMs
            if (marker != null) break
            kotlinx.coroutines.delay(20)
        }
        assertNotNull(
            "звичайна пауза мусить поставити мітку — інакше Smart Rewind не працює взагалі",
            marker
        )
    }

    @Test
    fun `rewind landing motion confirms without a SEEK callback`() {
        val clock = TestClock().apply { ms = 1000L }
        playerTest(clock = clock) { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = true)
            val engine = factory.current
            engine.simulateReady(90_000L)
            manager.seekTo(30_000L)
            manager.pause()
            runCurrent()
            clock.ms = 6000L
            manager.play()
            runCurrent()
            engine.simulatePlayback(27_000L)
            advanceTimeBy(1000)
            runCurrent()
            engine.simulatePlayback(28_000L)
            advanceTimeBy(5000)
            runCurrent()
            assertEquals(28L, dao.savedProgress.single().currentPositionSeconds)
            assertNull(dao.savedProgress.single().lastPausedAtEpochMs)
        }
    }

    @Test
    fun `increasing active samples recover after an initial stale position`() {
        val clock = TestClock().apply { ms = 1000L }
        playerTest(clock = clock) { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = true)
            val engine = factory.current
            engine.simulateReady(90_000L)
            manager.seekTo(30_000L)
            manager.pause()
            runCurrent()
            clock.ms = 6000L
            manager.play()
            runCurrent()
            engine.simulatePlayback(30_000L)
            advanceTimeBy(1000)
            runCurrent()
            engine.simulatePlayback(31_000L)
            advanceTimeBy(5000)
            runCurrent()
            assertEquals(31L, dao.savedProgress.single().currentPositionSeconds)
            assertNull(dao.savedProgress.single().lastPausedAtEpochMs)
        }
    }

    @Test
    fun `resolved media URI can confirm rewind independently of track URL`() {
        val clock = TestClock().apply { ms = 1000L }
        playerTest(clock = clock) { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = true)
            val engine = factory.current
            engine.simulateReady(90_000L)
            manager.seekTo(30_000L)
            manager.pause()
            runCurrent()
            clock.ms = 6000L
            manager.play()
            runCurrent()
            engine.setMediaItem(androidx.media3.common.MediaItem.fromUri("https://resolved.example/audio.mp3"))
            engine.simulateSeekLanding(27_000L)
            engine.simulatePlayback(28_000L)
            advanceTimeBy(5000)
            runCurrent()
            assertEquals(28L, dao.savedProgress.single().currentPositionSeconds)
            assertNull(dao.savedProgress.single().lastPausedAtEpochMs)
        }
    }

    @Test
    fun `late rewind callback cannot replace the next chapter checkpoint`() {
        val clock = TestClock().apply { ms = 1000L }
        playerTest(clock = clock) { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = true)
            val engine = factory.current
            engine.simulateReady(90_000L)
            manager.seekTo(30_000L)
            manager.pause()
            runCurrent()
            clock.ms = 6000L
            manager.play()
            runCurrent()
            manager.nextChapter()
            engine.simulateReady(90_000L)
            runCurrent()
            engine.simulateSeekLanding(27_000L)
            runCurrent()
            val saved = dao.savedProgress.single()
            assertEquals(1, saved.currentChapterIndex)
            assertEquals(0L, saved.currentPositionSeconds)
        }
    }

    @Test
    fun `stale pre rewind engine position cannot consume the persisted pause`() {
        val clock = TestClock().apply { ms = 100_000L }
        playerTest(clock = clock) { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = true)
            val engine = factory.current
            engine.simulateReady(90_000L)
            runCurrent()
            manager.seekTo(60_000L)
            runCurrent()
            manager.pause()
            runCurrent()
            val pausedAt = dao.savedProgress.single { it.bookId == book.id }.lastPausedAtEpochMs
            assertNotNull(pausedAt)
            clock.ms += 5_000L
            manager.play()
            runCurrent()
            assertEquals(57_000L, engine.seekTargetsMs.last())
            engine.simulateSeekLanding(57_000L)
            // A delayed engine sample still carries the position before the accepted seek.
            engine.simulatePlayback(60_000L)
            advanceTimeBy(1_000L)
            runCurrent()
            val unconfirmed = dao.savedProgress.single { it.bookId == book.id }
            assertEquals("stale motion must retain the unconsumed pause", pausedAt, unconfirmed.lastPausedAtEpochMs)
            engine.simulatePlayback(57_000L)
            advanceTimeBy(1_000L)
            runCurrent()
            engine.simulatePlayback(58_000L)
            advanceTimeBy(5_000L)
            runCurrent()
            val confirmed = dao.savedProgress.single { it.bookId == book.id }
            assertNull("accepted rewind movement consumes the pause", confirmed.lastPausedAtEpochMs)
            assertEquals(58L, confirmed.currentPositionSeconds)
        }
    }

    @Test
    fun `local rewind is consumed only after actual playback motion`() {
        val clock = TestClock().apply { ms = 1000L }
        playerTest(clock = clock) { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = true)
            val engine = factory.current
            engine.simulateReady(90_000L)
            manager.seekTo(30_000L)
            manager.pause()
            runCurrent()
            assertEquals(30L, dao.savedProgress.single().currentPositionSeconds)
            assertEquals(1000L, dao.savedProgress.single().lastPausedAtEpochMs)
            clock.ms = 6000L
            manager.play()
            runCurrent()
            assertEquals(27_000L, engine.currentPosition)
            assertEquals("seek command alone is not durable confirmation", 30L,
                dao.savedProgress.single().currentPositionSeconds)
            assertEquals(1000L, dao.savedProgress.single().lastPausedAtEpochMs)
            engine.simulateSeekLanding(27_000L)
            engine.simulatePlayback(28_000L)
            advanceTimeBy(1000)
            runCurrent()
            assertEquals(28L, dao.savedProgress.single().currentPositionSeconds)
            assertNull(dao.savedProgress.single().lastPausedAtEpochMs)
            manager.play()
            runCurrent()
            assertEquals("consumed pause must not rewind again", 28_000L, engine.currentPosition)
        }
    }

    @Test
    fun `failed preparation retains seeded persisted position and pause marker`() {
        val clock = TestClock().apply { ms = 1000L }
        playerTest(clock = clock) { manager, factory ->
            listeningState.updateProgress(book.id, 0, 30L)
            listeningState.updatePausedAt(book.id, 1000L)
            manager.loadAndPlayBook(book, chapters, playable = playable,
                initialPositionSeconds = 30L, autoPlay = false)
            manager.pause()
            runCurrent()
            assertEquals(30L, dao.savedProgress.single().currentPositionSeconds)
            assertEquals(1000L, dao.savedProgress.single().lastPausedAtEpochMs)
            clock.ms = 6000L
            manager.play()
            runCurrent()
            assertEquals("pending prepare does not confirm the rewind", 30L,
                dao.savedProgress.single().currentPositionSeconds)
            assertEquals(1000L, dao.savedProgress.single().lastPausedAtEpochMs)
            factory.current.simulateError(streamErrorOf(404))
            runCurrent()
            assertEquals(30L, dao.savedProgress.single().currentPositionSeconds)
            assertEquals(1000L, dao.savedProgress.single().lastPausedAtEpochMs)
        }
    }

    @Test
    fun `a new pause survives an unconfirmed earlier rewind`() {
        val clock = TestClock().apply { ms = 1000L }
        playerTest(clock = clock) { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = true)
            val engine = factory.current
            engine.simulateReady(90_000L)
            manager.seekTo(30_000L)
            manager.pause()
            runCurrent()
            clock.ms = 6000L
            manager.play()
            runCurrent()
            clock.ms = 7000L
            manager.pause()
            runCurrent()
            assertEquals(30L, dao.savedProgress.single().currentPositionSeconds)
            assertEquals(30_000L, manager.playerState.value.currentPositionMs)
            assertEquals("old rewind must not clear the new pause", 7000L,
                dao.savedProgress.single().lastPausedAtEpochMs)
            advanceTimeBy(1000)
            runCurrent()
            assertEquals(7000L, dao.savedProgress.single().lastPausedAtEpochMs)
            assertFalse(manager.playerState.value.isPlaying)
        }
    }

    @Test
    fun `final chapter ending before the first rewind tick persists completion`() {
        val clock = TestClock().apply { ms = 1000L }
        playerTest(clock = clock) { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable,
                initialChapterIndex = chapters.lastIndex, autoPlay = true)
            val engine = factory.current
            engine.simulateReady(90_000L)
            manager.seekTo(30_000L)
            manager.pause()
            runCurrent()
            clock.ms = 6000L
            manager.play()
            engine.simulateEnded()
            runCurrent()
            assertEquals(90L, dao.savedProgress.single().currentPositionSeconds)
            assertNull(dao.savedProgress.single().lastPausedAtEpochMs)
        }
    }

    @Test
    fun `explicit manual seek supersedes an unconfirmed rewind target`() {
        val clock = TestClock().apply { ms = 1000L }
        playerTest(clock = clock) { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = true)
            val engine = factory.current
            engine.simulateReady(90_000L)
            manager.seekTo(30_000L)
            manager.pause()
            runCurrent()
            clock.ms = 6000L
            manager.play()
            runCurrent()
            manager.seekTo(5_000L)
            runCurrent()
            assertEquals(5L, dao.savedProgress.single().currentPositionSeconds)
            assertNull("accepted explicit seek consumes the old marker with its target",
                dao.savedProgress.single().lastPausedAtEpochMs)
            engine.simulatePlayback(6_000L)
            advanceTimeBy(1000)
            runCurrent()
            assertEquals(6_000L, manager.playerState.value.currentPositionMs)
            assertTrue("a later confirmation must not restore the old 27s target",
                dao.savedProgress.single().currentPositionSeconds in 5L..6L)
        }
    }
}
