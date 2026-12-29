package com.slukhayka.audiobooks.player

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.data.catalog.SourceCatalog
import com.slukhayka.audiobooks.data.listening.ListeningStateStore
import com.slukhayka.audiobooks.testing.FakeAudiobookDao
import com.slukhayka.audiobooks.testing.TestDataFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #1750 / #1752 — the cast/player hand-off seam.
 *
 * There is no Cast device in CI and [CastPlaybackController] still owns the
 * Google Cast types, so these tests drive the manager side of the seam:
 * [AudioPlayerManager.activateCastTakeover] is the exact call the controller
 * makes in `beginCasting`, and [AudioPlayerManager.finishCastHandback] is the
 * exact call it makes in `endCasting`. The fake [CastEngineHook] and
 * [FakePlayerEngine] replace the receiver and ExoPlayer respectively.
 *
 * This proves the local-engine invariants, not a live receiver session.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class CastTakeoverSeamTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `cast activation stops the local engine and late READY ENDED cannot revive or advance it`() =
        runTest(dispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val book = TestDataFactory.dataBooks().first()
            val chapters = TestDataFactory.dataChapters().filter { it.bookId == book.id }
            val playable = playable(book, chapters)
            val factory = RecordingPlayerFactory()
            val manager = AudioPlayerManager(
                context,
                ListeningStateStore(
                    FakeAudiobookDao(TestDataFactory.dataBooks(), TestDataFactory.dataChapters()),
                    dispatcher
                ),
                { playable },
                injectedPlayerFactory = factory,
                ioDispatcher = dispatcher,
                widgetSyncEnabled = false
            )
            try {
                manager.loadAndPlayBook(book, chapters, playable, autoPlay = true)
                runCurrent()
                val engine = factory.current
                engine.simulateReady(chapters.first().durationSeconds * 1000L)
                runCurrent()
                assertTrue("precondition: the phone engine is really playing", engine.isPlaying)

                val receiver = FakeCastHook()
                manager.attachCastHook(receiver)
                manager.activateCastTakeover()

                assertFalse("the takeover must pause the local engine", engine.isPlaying)
                assertFalse("the phone must not claim playback after takeover", manager.playerState.value.isPlaying)
                val playsBefore = engine.playCount

                // A stale local READY arrives after the CastPlayer became active.
                engine.simulateReady(chapters.first().durationSeconds * 1000L)
                runCurrent()
                assertFalse("a late READY must not resurrect the local engine", engine.isPlaying)
                assertEquals("a late READY must not call play()", playsBefore, engine.playCount)

                // A stale local ENDED must not advance the shared chapter index.
                val chapterBefore = manager.playerState.value.currentChapterIndex
                engine.simulateEnded()
                runCurrent()
                assertEquals(
                    "a late local ENDED must not advance the chapter",
                    chapterBefore,
                    manager.playerState.value.currentChapterIndex
                )
                assertEquals("the receiver received no local advance", 0, receiver.prepareCalls)

                manager.mirrorCastState { it.copy(isPlaying = true, isBuffering = false) }
                val remoteState = manager.playerState.value
                engine.simulateNetworkError()
                runCurrent()
                assertEquals("a late local failure cannot interrupt Cast", remoteState, manager.playerState.value)
            } finally {
                manager.release()
            }
        }

    @Test
    fun `a buffering receiver gets the seek and stops when the book is removed`() =
        withActiveCast { manager, receiver, factory ->
            manager.mirrorCastState { it.copy(isBuffering = true, durationMs = 60_000L) }
            val prepares = factory.current.prepareCount
            manager.seekTo(24_000L)
            assertEquals(listOf(24_000L), receiver.seeks)
            manager.stopAndClear()
            runCurrent()
            assertFalse(manager.isCasting)
            assertNull(manager.playerState.value.currentBook)
            assertEquals("no local handback after removal", prepares, factory.current.prepareCount)
        }

    @Test
    fun `reordering the book leaves the receiver before preparing the same chapter locally`() =
        withActiveCast { manager, receiver, factory ->
            val state = manager.playerState.value
            val book = state.currentBook!!
            val queue = manager.playableTracksForCast()
            val current = queue[state.currentChapterIndex]
            val reversed = queue.map { it.chapter.id }.reversed()
            manager.commitChapterOrder(book.id, reversed)
            runCurrent()

            assertFalse(manager.isCasting)
            assertEquals(0, receiver.prepareCalls)
            assertEquals(reversed.indexOf(current.chapter.id), manager.playerState.value.currentChapterIndex)
            assertEquals(current.track!!.url, factory.current.lastMediaItemUri)
        }

    @Test
    fun `a replaced stream invalidates the receiver playlist even with unchanged chapter ids`() =
        withActiveCast { manager, receiver, factory ->
            val state = manager.playerState.value
            val queue = manager.playableTracksForCast()
            val replacement = "https://example.org/new-stream.mp3"
            val fresh = queue.mapIndexed { i, item ->
                if (i == 0) item.copy(track = item.track!!.copy(url = replacement)) else item
            }
            manager.loadAndPlayBook(state.currentBook!!, state.chapters, fresh, autoPlay = false)
            runCurrent()

            assertFalse(manager.isCasting)
            assertEquals(0, receiver.prepareCalls)
            assertEquals(replacement, factory.current.lastMediaItemUri)
        }

    private fun withActiveCast(
        check: suspend TestScope.(AudioPlayerManager, FakeCastHook, RecordingPlayerFactory) -> Unit
    ) =
        runTest(dispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val book = TestDataFactory.dataBooks().first()
            val chapters = TestDataFactory.dataChapters().filter { it.bookId == book.id }
            val playable = playable(book, chapters)
            val factory = RecordingPlayerFactory()
            val manager = AudioPlayerManager(
                context,
                ListeningStateStore(
                    FakeAudiobookDao(TestDataFactory.dataBooks(), TestDataFactory.dataChapters()),
                    dispatcher
                ),
                { playable },
                injectedPlayerFactory = factory,
                ioDispatcher = dispatcher,
                widgetSyncEnabled = false
            )
            try {
                manager.loadAndPlayBook(book, chapters, playable, autoPlay = false)
                runCurrent()
                val receiver = FakeCastHook()
                manager.attachCastHook(receiver)
                manager.activateCastTakeover()
                check(manager, receiver, factory)
            } finally {
                manager.release()
            }
        }

    @Test
    fun `receiver automatic transition consumes chapter timer`() =
        withActiveCast { manager, _, _ ->
            manager.setSleepTimer(-1)
            manager.onCastAutoTransition()
            assertFalse(manager.playerState.value.isSleepTimerEndOfChapter)
            assertFalse(manager.playerState.value.isPlaying)
        }

    @Test
    fun `progress tracker ignores the local engine while the receiver is active`() =
        switchCastBook(freshSeek = false)

    @Test
    fun `switch preserves an explicit backward Cast seek`() =
        switchCastBook(freshSeek = true)

    @Test
    fun `a stale receiver report after reconnect cannot undo the saved mirror`() =
        switchCastBook(freshSeek = false, reconnect = true)

    private fun switchCastBook(freshSeek: Boolean, reconnect: Boolean = false) = runTest(dispatcher) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val book = TestDataFactory.dataBooks().first()
        val chapters = TestDataFactory.dataChapters().filter { it.bookId == book.id }
        val playable = playable(book, chapters)
        val dao = FakeAudiobookDao(TestDataFactory.dataBooks(), TestDataFactory.dataChapters())
        val listening = ListeningStateStore(dao, dispatcher)
        val factory = RecordingPlayerFactory()
        val manager = AudioPlayerManager(
            context,
            listening,
            { playable },
            injectedPlayerFactory = factory,
            ioDispatcher = dispatcher,
            widgetSyncEnabled = false
        )
        try {
            manager.loadAndPlayBook(book, chapters, playable, autoPlay = false)
            runCurrent()
            val engine = factory.current
            engine.simulateReady(chapters.first().durationSeconds * 1000L)
            runCurrent()

            manager.attachCastHook(FakeCastHook())
            manager.activateCastTakeover()
            manager.mirrorCastState {
                it.copy(
                    isPlaying = true,
                    isBuffering = false,
                    currentPositionMs = 5_000L,
                    durationMs = chapters.first().durationSeconds * 1000L
                )
            }

            manager.reportActualCastPlayback(true, false, book.id, 0, 3_000L)
            // The receiver says 5 s; a stale/local engine claims 125 s. A
            // tracker that reads the local engine would persist 125 s.
            engine.simulatePlayback(125_000L)
            advanceTimeBy(1_001L)
            runCurrent()

            assertEquals(5_000L, manager.playerState.value.currentPositionMs)
            assertEquals(
                "the database must follow the receiver mirror, not the stopped local engine",
                5L,
                listening.getProgressSync(book.id)?.currentPositionSeconds
            )
            if (reconnect) manager.resumeActualCastReceiverObservation()
            if (freshSeek) {
                manager.seekTo(2_000L)
                manager.reportActualCastPlayback(true, false, book.id, 0, 2_000L)
            } else {
                manager.reportActualCastPlayback(true, false, book.id, 0, if (reconnect) 4_000L else 3_000L)
            }
            val next = book.copy(id = book.id + "-next")
            manager.loadAndPlayBook(next, chapters, playable, autoPlay = false)
            runCurrent()
            assertFalse("a different book cannot reuse the original Cast playlist", manager.isCasting)
            assertEquals(if (freshSeek) 2L else 5L, listening.getProgressSync(book.id)?.currentPositionSeconds)
        } finally {
            manager.release()
        }
    }

    @Test
    fun `cast hand-back outcomes are distinguishable and survive the local prepare`() = runTest(dispatcher) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val book = TestDataFactory.dataBooks().first()
        val chapters = TestDataFactory.dataChapters().filter { it.bookId == book.id }
        val playable = playable(book, chapters)
        val factory = RecordingPlayerFactory()
        val manager = AudioPlayerManager(
            context,
            ListeningStateStore(
                FakeAudiobookDao(TestDataFactory.dataBooks(), TestDataFactory.dataChapters()),
                dispatcher
            ),
            { playable },
            injectedPlayerFactory = factory,
            ioDispatcher = dispatcher,
            widgetSyncEnabled = false
        )
        try {
            manager.loadAndPlayBook(book, chapters, playable, autoPlay = false)
            runCurrent()
            manager.mirrorCastState {
                it.copy(lastErrorMsg = "stale cast failure", errorKind = PlaybackErrorKind.TRANSIENT)
            }

            manager.finishCastHandback(CastSessionOutcome.LOST, 1, 42_000L, 1.25f)
            runCurrent()
            val lost = manager.playerState.value
            assertEquals(CastSessionOutcome.LOST, lost.castSessionOutcome)
            assertEquals(
                "prepareChapter clears lastErrorMsg; the cast outcome must be written after it",
                "",
                lost.lastErrorMsg
            )
            assertEquals(1, lost.currentChapterIndex)
            assertEquals(42_000L, lost.currentPositionMs)

            manager.finishCastHandback(CastSessionOutcome.ENDED, 0, 0L, 1.0f)
            runCurrent()
            val ended = manager.playerState.value
            assertEquals(CastSessionOutcome.ENDED, ended.castSessionOutcome)
            assertNotEquals(
                "a deliberate end must not read as a loss",
                CastSessionOutcome.LOST,
                ended.castSessionOutcome
            )

            manager.play()
            assertNull("resuming is the listener acknowledging the hand-back", manager.playerState.value.castSessionOutcome)
        } finally {
            manager.release()
        }
    }

    @Test
    fun `cast receiver error is a distinct outcome and hands playback back to the phone`() =
        runTest(dispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val book = TestDataFactory.dataBooks().first()
            val chapters = TestDataFactory.dataChapters().filter { it.bookId == book.id }
            val playable = playable(book, chapters)
            val factory = RecordingPlayerFactory()
            val manager = AudioPlayerManager(
                context,
                ListeningStateStore(
                    FakeAudiobookDao(TestDataFactory.dataBooks(), TestDataFactory.dataChapters()),
                    dispatcher
                ),
                { playable },
                injectedPlayerFactory = factory,
                ioDispatcher = dispatcher,
                widgetSyncEnabled = false
            )
            try {
                manager.loadAndPlayBook(book, chapters, playable, autoPlay = false)
                runCurrent()
                val receiver = FakeCastHook()
                manager.attachCastHook(receiver)
                manager.activateCastTakeover()
                val engine = factory.current
                val preparesBefore = engine.prepareCount

                // endCasting clears the CastPlayer BEFORE finishCastHandback, so
                // the hook is inactive by the time the local prepare runs.
                receiver.isActive = false
                manager.finishCastHandback(CastSessionOutcome.ERROR, 0, 12_000L, 1.0f)
                runCurrent()

                val state = manager.playerState.value
                assertEquals(CastSessionOutcome.ERROR, state.castSessionOutcome)
                assertNotEquals(
                    "a receiver that cannot play is not a dropped connection",
                    CastSessionOutcome.LOST,
                    state.castSessionOutcome
                )
                assertFalse("the error must not claim playback", state.isPlaying)
                assertEquals(12_000L, state.currentPositionMs)
                assertTrue(
                    "the phone engine must be prepared again for the hand-back",
                    engine.prepareCount > preparesBefore
                )
            } finally {
                manager.release()
            }
        }

    @Test
    fun `cast session error code separates deliberate disconnect from loss`() {
        assertEquals(CastSessionOutcome.ENDED, castSessionOutcomeFor(0))
        assertEquals(CastSessionOutcome.LOST, castSessionOutcomeFor(13))
    }

    @Test
    fun `paused cast forward skip and undo checkpoint only confirmed receiver positions`() =
        pausedCastCheckpoint(forward = true)

    @Test
    fun `paused cast backward skip and undo checkpoint only confirmed receiver positions`() =
        pausedCastCheckpoint(forward = false)

    private fun pausedCastCheckpoint(forward: Boolean) = runTest(dispatcher) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val book = TestDataFactory.dataBooks().first()
        val chapters = TestDataFactory.dataChapters().filter { it.bookId == book.id }
        val playable = playable(book, chapters)
        val backing = FakeAudiobookDao(TestDataFactory.dataBooks(), TestDataFactory.dataChapters())
        var writes = 0
        val dao = object : com.slukhayka.audiobooks.data.db.AudiobookDao by backing {
            override suspend fun savePlaybackProgress(progress: com.slukhayka.audiobooks.data.db.PlaybackProgressEntity) {
                writes++
                backing.savePlaybackProgress(progress)
            }
        }
        val listening = ListeningStateStore(dao, dispatcher)
        val factory = RecordingPlayerFactory()
        val manager = AudioPlayerManager(context, listening, { playable },
            injectedPlayerFactory = factory, ioDispatcher = dispatcher, widgetSyncEnabled = false)
        try {
            manager.loadAndPlayBook(book, chapters, playable, autoPlay = false)
            runCurrent()
            val engine = factory.current
            engine.simulateReady(chapters.first().durationSeconds * 1000L)
            runCurrent()
            manager.attachCastHook(FakeCastHook())
            manager.activateCastTakeover()
            val originChapter = if (forward) 0 else 1
            val targetChapter = if (forward) 1 else 0
            val originPosition = if (forward) chapters[0].durationSeconds * 1000L - 10_000L else 10_000L
            manager.mirrorCastState { it.copy(currentChapterIndex = originChapter,
                currentPositionMs = originPosition, durationMs = chapters[originChapter].durationSeconds * 1000L,
                isPlaying = false, isBuffering = false) }
            val before = writes
            if (forward) manager.skipForward(30) else manager.skipBackward(30)
            runCurrent()
            assertEquals(targetChapter, manager.playerState.value.currentChapterIndex)
            assertEquals(before, writes)
            engine.simulateReady(chapters.first().durationSeconds * 1000L)
            manager.reportActualCastPlayback(false, false) // Ads expose no owned position.
            manager.reportActualCastPlayback(false, false, "another-book", targetChapter, 22_000L)
            manager.mirrorCastState { it.copy(currentChapterIndex = originChapter, currentPositionMs = originPosition) }
            manager.reportActualCastPlayback(false, false, book.id, originChapter, originPosition)
            manager.reportActualCastPlayback(false, true, book.id, targetChapter, 22_000L)
            runCurrent()
            assertEquals(before, writes)
            // The raw receiver position deliberately differs from the optimistic mirror.
            manager.reportActualCastPlayback(false, false, book.id, targetChapter, 22_000L)
            runCurrent()
            assertEquals(before + 1, writes)
            assertEquals(targetChapter, listening.getProgressSync(book.id)?.currentChapterIndex)
            assertEquals(22L, listening.getProgressSync(book.id)?.currentPositionSeconds)
            manager.reportActualCastPlayback(false, false, book.id, targetChapter, 24_000L)
            runCurrent()
            assertEquals(before + 1, writes)
            manager.mirrorCastState { it.copy(currentChapterIndex = targetChapter, currentPositionMs = 22_000L) }

            manager.undoLastSeek()
            runCurrent()
            assertEquals(originChapter, manager.playerState.value.currentChapterIndex)
            engine.simulateReady(chapters.first().durationSeconds * 1000L)
            manager.reportActualCastPlayback(false, false, book.id, targetChapter, 25_000L)
            runCurrent()
            assertEquals(before + 1, writes)
            manager.reportActualCastPlayback(false, false, book.id, originChapter, originPosition)
            runCurrent()
            assertEquals(before + 2, writes)
            assertEquals(originChapter, listening.getProgressSync(book.id)?.currentChapterIndex)
            assertEquals(originPosition / 1000L, listening.getProgressSync(book.id)?.currentPositionSeconds)
            manager.reportActualCastPlayback(false, false, book.id, originChapter, originPosition)
            runCurrent()
            assertEquals(before + 2, writes)

            // Supersede an unconfirmed skip with its undo before the receiver answers.
            if (forward) manager.skipForward(30) else manager.skipBackward(30)
            manager.undoLastSeek()
            manager.reportActualCastPlayback(false, false, book.id, targetChapter, 20_000L)
            runCurrent()
            assertEquals(before + 2, writes)
            manager.reportActualCastPlayback(false, false, book.id, originChapter, originPosition)
            runCurrent()
            assertEquals(before + 3, writes)
        } finally {
            manager.release()
        }
    }

    private fun playable(book: com.slukhayka.audiobooks.data.db.AudiobookEntity,
        chapters: List<com.slukhayka.audiobooks.data.db.ChapterEntity>): List<SourceCatalog.PlayableChapter> {
        val tracks = TestDataFactory.tracksFor(book, "4read")
        return chapters.mapIndexed { index, chapter ->
            SourceCatalog.PlayableChapter(chapter, tracks[index])
        }
    }

    private class FakeCastHook : CastEngineHook {
        override var isActive: Boolean = true
        var prepareCalls: Int = 0
            private set

        override fun play() = Unit
        override fun pause() = Unit
        val seeks = mutableListOf<Long>()
        override fun seekTo(positionMs: Long) { seeks += positionMs }
        override fun stopAndClear() { isActive = false }
        override fun prepareChapter(chapterIndex: Int, startPositionMs: Long, autoPlay: Boolean) {
            prepareCalls++
        }
        override fun setPlaybackSpeed(speed: Float) = Unit
        override fun setVolume(volume: Float) = Unit
    }
}
