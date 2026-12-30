package com.slukhayka.audiobooks.player

import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.data.catalog.SourceCatalog
import com.slukhayka.audiobooks.data.listening.ListeningStateStore
import com.slukhayka.audiobooks.testing.FakeAudiobookDao
import com.slukhayka.audiobooks.testing.TestDataFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PlaybackServiceTransportTest {
    @Test
    fun `session pause cancels buffering autoplay and session play can restore it`() =
        exerciseTransport { it.pause() }

    @Test
    fun `session playWhenReady false cancels buffering autoplay and true can restore it`() =
        exerciseTransport { it.playWhenReady = false }

    @Test
    fun `media session offers chapter navigation even with only one engine item`() {
        val engine = ExoPlayer.Builder(ApplicationProvider.getApplicationContext()).build()
        try {
            var previous = 0
            var next = 0
            val transport = sessionTransportPlayer(
                engine, {}, {},
                previousChapter = { previous++ },
                nextChapter = { next++ },
            )

            assertTrue(transport.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS))
            assertTrue(transport.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT))
            transport.seekToPrevious()
            transport.seekToPreviousMediaItem()
            transport.seekToNext()
            transport.seekToNextMediaItem()
            assertEquals(2, previous)
            assertEquals(2, next)
        } finally {
            engine.release()
        }
    }

    @Test
    fun `media card subtitle includes the reader of the playing edition when known`() {
        val book = TestDataFactory.dataBooks().first().copy(author = "Мейсон Койл", narrator = "Олександр")
        assertEquals("Мейсон Койл · Олександр", book.mediaSessionArtist())
        assertEquals("Мейсон Койл", book.copy(narrator = "").mediaSessionArtist())
        assertEquals("Мейсон Койл", book.copy(narrator = "audiobookcoua narrator").mediaSessionArtist())
    }

    private fun exerciseTransport(pause: (Player) -> Unit) {
        val dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
        try {
            runTest(dispatcher) {
                val dao = FakeAudiobookDao(
                    books = TestDataFactory.dataBooks(),
                    chapters = TestDataFactory.dataChapters()
                )
                val book = TestDataFactory.dataBooks()[1]
                val chapters = TestDataFactory.chaptersFor(book)
                val playable = chapters.mapIndexed { index, chapter ->
                    SourceCatalog.PlayableChapter(chapter, TestDataFactory.tracksFor(book, "4read")[index])
                }
                val factory = RecordingPlayerFactory()
                val manager = AudioPlayerManager(
                    ApplicationProvider.getApplicationContext(),
                    ListeningStateStore(dao, dispatcher),
                    { playable },
                    injectedPlayerFactory = factory,
                    ioDispatcher = dispatcher,
                    widgetSyncEnabled = false
                )
                try {
                    manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = true)
                    val engine = factory.current
                    val transport = sessionTransportPlayer(manager.player, { manager.play() }, manager::pause)
                    val pauses = engine.pauseCount
                    pause(transport)
                    assertEquals(pauses + 1, engine.pauseCount)
                    assertFalse(manager.playerState.value.isPlaying)
                    val plays = engine.playCount
                    engine.simulateReady(90_000L)
                    assertEquals(plays, engine.playCount)
                    assertFalse(engine.isPlaying)

                    transport.play()
                    assertEquals(plays + 1, engine.playCount)
                    assertTrue(manager.playerState.value.isPlaying)
                    transport.playWhenReady = false
                    val resumedPlays = engine.playCount
                    transport.playWhenReady = true
                    assertEquals(resumedPlays + 1, engine.playCount)
                    assertTrue(engine.isPlaying)
                } finally {
                    manager.release()
                }
            }
        } finally {
            Dispatchers.resetMain()
        }
    }
}
