package com.slukhayka.audiobooks.player

import android.content.Context
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.data.catalog.SourceCatalog
import com.slukhayka.audiobooks.data.listening.ListeningStateStore
import com.slukhayka.audiobooks.testing.FakeAudiobookDao
import com.slukhayka.audiobooks.testing.TestDataFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.resetMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [36])
class EditionAudioEffectsTest {
    private val dispatcher = StandardTestDispatcher()
    private lateinit var context: Context
    private val book = TestDataFactory.dataBooks()[2]
    private val chapters = TestDataFactory.chaptersFor(book).map { it.copy(editionId = "effects-a") }
    private val playable = chapters.zip(TestDataFactory.tracksFor(book, "effects-source")) { chapter, track ->
        SourceCatalog.PlayableChapter(chapter, track)
    }

    @Before fun before() {
        Dispatchers.setMain(dispatcher)
        context = ApplicationProvider.getApplicationContext()
        PlaybackSettings(context).clearEditionAudioEffects()
    }
    @After fun after() { Dispatchers.resetMain() }

    private class Effects : PlaybackAudioEffects {
        val applied = mutableListOf<EditionAudioEffects>()
        var releases = 0
        var fail = false
        override fun apply(player: Player, settings: EditionAudioEffects): AppliedAudioEffects {
            if (fail) error("unavailable effect")
            applied += settings
            return AppliedAudioEffects(settings.volumeBoost, settings.skipSilence)
        }
        override fun release() { releases++; if (fail) error("already released") }
    }

    private fun check(
        effects: PlaybackAudioEffects = Effects(),
        body: suspend TestScope.(AudioPlayerManager, RecordingPlayerFactory) -> Unit
    ) = runTest(dispatcher) {
        val dao = FakeAudiobookDao(books = TestDataFactory.dataBooks(), chapters = TestDataFactory.dataChapters())
        val factory = RecordingPlayerFactory()
        val manager = AudioPlayerManager(context, ListeningStateStore(dao, dispatcher), { playable },
            injectedPlayerFactory = factory, widgetSyncEnabled = false, ioDispatcher = dispatcher,
            audioEffectsController = effects)
        try { body(manager, factory) } finally { manager.release() }
    }

    @Test fun `effects default off and Editions restore separate explicit choices after reopening`() = check { manager, factory ->
        manager.setVolumeBoostEnabled(true) // No current Edition cannot opt a later book in.
        manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = false)
        factory.current.simulateReady(60_000L)
        assertEquals(EditionAudioEffects(), manager.playerState.value.audioEffects)
        manager.setVolumeBoostEnabled(true)
        manager.setSilenceSkipEnabled(true)
        assertEquals(AppliedAudioEffects(true, true), manager.playerState.value.appliedAudioEffects)
        val other = book.copy(id = "other-voice", narrator = "Інший голос")
        val otherPlayable = playable.map { it.copy(chapter = it.chapter.copy(bookId = other.id, editionId = "effects-b")) }
        manager.loadAndPlayBook(other, otherPlayable.map { it.chapter }, playable = otherPlayable, autoPlay = false)
        assertEquals(EditionAudioEffects(), manager.playerState.value.audioEffects)
        manager.setSilenceSkipEnabled(true)
        manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = false)
        assertEquals(EditionAudioEffects(true, true), manager.playerState.value.audioEffects)
        val reopened = PlaybackSettings(context)
        assertEquals(EditionAudioEffects(true, true), reopened.audioEffects("effects-a"))
        assertEquals(EditionAudioEffects(false, true), reopened.audioEffects("effects-b"))
        assertEquals(1.0f, reopened.defaultSpeed)
    }

    @Test fun `changing physical source does not lose settings and explicit cleanup disables them`() = check { manager, _ ->
        manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = false)
        manager.setVolumeBoostEnabled(true)
        manager.loadAndPlayBook(book, chapters, playable = playable.map { it.copy(sourceId = "another-source") }, autoPlay = false)
        assertTrue(manager.playerState.value.audioEffects.volumeBoost)
        manager.clearEditionAudioEffects()
        assertEquals(EditionAudioEffects(), manager.playerState.value.audioEffects)
        assertEquals(AppliedAudioEffects(), manager.playerState.value.appliedAudioEffects)
        assertEquals(EditionAudioEffects(), PlaybackSettings(context).audioEffects("effects-a"))
    }

    @Test fun `unsupported output retains opt in without claiming effects and empty load cannot alter previous Edition`() =
        check(LocalPlaybackAudioEffects()) { manager, _ ->
            manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = false)
            manager.setVolumeBoostEnabled(true)
            manager.setSilenceSkipEnabled(true)
            assertEquals(EditionAudioEffects(true, true), manager.playerState.value.audioEffects)
            assertEquals(AppliedAudioEffects(), manager.playerState.value.appliedAudioEffects)
            manager.loadAndPlayBook(book.copy(id = "missing"), emptyList(), autoPlay = false)
            manager.setVolumeBoostEnabled(false)
            assertEquals(EditionAudioEffects(true, true), PlaybackSettings(context).audioEffects("effects-a"))
            manager.stopAndClear()
            manager.setSilenceSkipEnabled(false)
            assertEquals(EditionAudioEffects(true, true), PlaybackSettings(context).audioEffects("effects-a"))
        }

    @Test fun `legacy books cannot borrow another voice effects and mixed Edition queues cannot opt in`() = check { manager, _ ->
        val legacy = playable.map { it.copy(chapter = it.chapter.copy(editionId = null)) }
        manager.loadAndPlayBook(book, legacy.map { it.chapter }, playable = legacy, autoPlay = false)
        manager.setVolumeBoostEnabled(true)
        val other = book.copy(id = "legacy-other-voice", narrator = "Інша начитка")
        val otherPlayable = legacy.map { it.copy(chapter = it.chapter.copy(bookId = other.id)) }
        manager.loadAndPlayBook(other, otherPlayable.map { it.chapter }, playable = otherPlayable, autoPlay = false)
        assertEquals(EditionAudioEffects(), manager.playerState.value.audioEffects)
        val mixed = playable.mapIndexed { index, item ->
            item.copy(chapter = item.chapter.copy(editionId = if (index == 0) "effects-a" else "effects-b"))
        }
        manager.loadAndPlayBook(book, mixed.map { it.chapter }, playable = mixed, autoPlay = false)
        manager.setVolumeBoostEnabled(true)
        assertEquals(EditionAudioEffects(), manager.playerState.value.audioEffects)
        val partlyUnknown = playable.mapIndexed { index, item ->
            item.copy(chapter = item.chapter.copy(editionId = if (index == 0) "effects-a" else null))
        }
        manager.loadAndPlayBook(book, partlyUnknown.map { it.chapter }, playable = partlyUnknown, autoPlay = false)
        manager.setSilenceSkipEnabled(true)
        assertEquals(EditionAudioEffects(), manager.playerState.value.audioEffects)
        val blank = playable.map { it.copy(chapter = it.chapter.copy(editionId = "")) }
        manager.loadAndPlayBook(book, blank.map { it.chapter }, playable = blank, autoPlay = false)
        manager.setSilenceSkipEnabled(true)
        assertTrue(manager.playerState.value.audioEffects.skipSilence)
    }

    @Test fun `release relinquishes effects and late engine READY cannot reapply`() {
        val effects = Effects()
        check(effects) { manager, factory ->
            manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = false)
            manager.setVolumeBoostEnabled(true)
            val appliedCount = effects.applied.size
            val releases = effects.releases
            manager.release()
            assertTrue(effects.releases > releases)
            factory.current.simulateReady(60_000L)
            assertEquals(appliedCount, effects.applied.size)
            assertEquals(AppliedAudioEffects(), manager.playerState.value.appliedAudioEffects)
        }
    }

    @Test fun `effect failures do not break book switches or release`() {
        val effects = Effects()
        check(effects) { manager, _ ->
            manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = false)
            effects.fail = true
            manager.setVolumeBoostEnabled(true)
            assertEquals(AppliedAudioEffects(), manager.playerState.value.appliedAudioEffects)
            manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = false)
            manager.stopAndClear()
            assertNull(manager.playerState.value.currentBook)
        }
    }

    @Test fun `Cast does not apply local effects and local READY restores opt in`() = check { manager, factory ->
        manager.loadAndPlayBook(book, chapters, playable = playable, autoPlay = false)
        factory.current.simulateReady(60_000L)
        manager.setVolumeBoostEnabled(true)
        val cast = object : CastEngineHook {
            override var isActive = true
            override fun play() {}
            override fun stopAndClear() { isActive = false }
            override fun pause() {}
            override fun seekTo(positionMs: Long) {}
            override fun prepareChapter(chapterIndex: Int, startPositionMs: Long, autoPlay: Boolean) {}
            override fun setPlaybackSpeed(speed: Float) {}
            override fun setVolume(volume: Float) {}
        }
        manager.attachCastHook(cast)
        manager.activateCastTakeover()
        manager.setSilenceSkipEnabled(true)
        assertEquals(AppliedAudioEffects(), manager.playerState.value.appliedAudioEffects)
        assertEquals(EditionAudioEffects(true, true), manager.playerState.value.audioEffects)
        cast.isActive = false
        manager.finishCastHandback(null, 0, 0L, 1f)
        factory.current.simulateReady(60_000L)
        assertEquals(AppliedAudioEffects(true, true), manager.playerState.value.appliedAudioEffects)
    }
}
