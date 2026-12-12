package com.slukhayka.audiobooks.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.ChapterEntity
import com.slukhayka.audiobooks.player.PlayerState
import com.slukhayka.audiobooks.player.SeekSession
import com.slukhayka.audiobooks.ui.screens.PlayerProgressUi
import com.slukhayka.audiobooks.ui.screens.PlayerScreenContent
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * slk-20261129-538f06 (#1769) — the player's ONE progress bar is the book ruler
 * AND the only seek.
 *
 * Before this ticket the main surface drew two affordances for one action: a
 * read-only 2 dp book ruler with the chapter/bookmark marks, and a separate
 * rounded chapter slider that was the only thing a finger could move. The
 * playback time was printed twice as well — the visible «chapter / duration ·
 * Розділ» row and the read-only ruler's TalkBack state.
 *
 * These tests pin the merged contract: one adjustable progress control, on the
 * book's honest scale, previewing the BOOK clock under the finger and committing
 * exactly one book seek on release; a cancelled drag commits nothing; an
 * assistive `SetProgress` commits once; an unknown book total offers no seek at
 * all (#1187's honesty, kept).
 *
 * The finger-down assertions leave the finger DOWN for the duration of the
 * test: `performTouchInput` batches one gesture per call and a fresh call cannot
 * resume it, so the preview is read after the move events and before the
 * release.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PlayerScrubCommitTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val book = AudiobookEntity(
        id = "scrub-player",
        title = "Нейромант",
        author = "Вільям Гібсон",
        narrator = "Олександр Завальський",
        description = "",
        coverDrawableRes = 0,
        genre = "Кіберпанк",
        sourceUrl = "https://example.invalid/player",
        totalDurationSeconds = 1_980,
        totalChapters = 3
    )
    private val chapters = listOf(600L, 660L, 720L).mapIndexed { index, duration ->
        ChapterEntity(
            id = "scrub-chapter-$index",
            bookId = book.id,
            chapterIndex = index,
            title = "Розділ ${index + 1}",
            durationSeconds = duration
        )
    }
    private val state = PlayerState(
        currentBook = book,
        chapters = chapters,
        currentChapterIndex = 1,
        isPlaying = true,
        currentPositionMs = 320_000,
        durationMs = 660_000
    )
    private val progress = PlayerProgressUi(
        chapterFraction = 320f / 660f,
        bookFraction = 920f / 1_980f,
        bookPositionSeconds = 920,
        bookDurationSeconds = 1_980,
        chapterMarkers = listOf(600f / 1_980f, 1_260f / 1_980f),
        bookmarkMarkers = listOf(800f / 1_980f)
    )

    // The pre-drag position is 320 s of a 660 s chapter, i.e. 920 s of a 1 980 s
    // book. The merged bar speaks the BOOK clock, so "15:20 / 33:00" is the one
    // visible time and the chapter clock ("05:20 / 11:00") must be gone.
    private val chapterTime = "05:20"
    private val bookTime = "15:20"

    @Test
    fun theBookProgressBarIsTheOnlySeekAndCommitsOneBookSeekOnRelease() {
        val bookSeeks = mutableListOf<Float>()
        setPlayerContent(onBookSeek = { bookSeeks += it })

        composeTestRule.onNodeWithTag("player_progress_slider").performTouchInput {
            down(center)
            moveBy(Offset(width * 0.15f, 0f))
            moveBy(Offset(width * 0.15f, 0f))
            up()
        }
        composeTestRule.waitForIdle()

        assertEquals(
            "the one bar must commit a BOOK seek exactly once, on release; " +
                "got ${bookSeeks.size}: $bookSeeks",
            1,
            bookSeeks.size
        )
        // The merged surface has ONE adjustable progress control, and the
        // former read-only ruler node is gone — the bar itself is the seek.
        composeTestRule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
            .assertCountEquals(1)
        composeTestRule.onNodeWithTag("book_progress_line").assertDoesNotExist()
    }

    @Test
    fun fingerDownPreviewsTheBookTimeTheReleaseCommitsAgainst() {
        val bookSeeks = mutableListOf<Float>()
        setPlayerContent(onBookSeek = { bookSeeks += it })

        composeTestRule.onNodeWithTag("player_progress_slider").performTouchInput {
            down(center)
            moveBy(Offset(width * 0.2f, 0f))
            moveBy(Offset(width * 0.2f, 0f))
        }
        composeTestRule.waitForIdle()

        // Read the fraction the finger is at from the slider itself, then demand
        // that the rendered time is the BOOK second at that fraction — the same
        // scale the release commits against (#1571's discipline, book scale).
        val fingerFraction = composeTestRule.onNodeWithTag("player_progress_slider")
            .fetchSemanticsNode()
            .config[SemanticsProperties.ProgressBarRangeInfo]
            .current
        val expectedSeconds = SeekSession.previewSeconds(
            fingerFraction,
            progress.bookDurationSeconds * 1_000L
        )
        composeTestRule.onNodeWithText(
            MainViewModel.formatTime(expectedSeconds),
            useUnmergedTree = true
        ).assertExists(
            "finger fraction $fingerFraction of ${progress.bookDurationSeconds} s must preview " +
                MainViewModel.formatTime(expectedSeconds)
        )
        assertTrue(
            "a finger-down preview must not seek; got seeks=$bookSeeks",
            bookSeeks.isEmpty()
        )
        // The chapter clock is gone: one clock, on the bar's scale.
        composeTestRule.onAllNodesWithText(chapterTime, useUnmergedTree = true)
            .assertCountEquals(0)
    }

    @Test
    fun cancelledDragCommitsNothingAndRestoresTheBookTime() {
        val bookSeeks = mutableListOf<Float>()
        setPlayerContent(onBookSeek = { bookSeeks += it })

        composeTestRule.onNodeWithTag("player_progress_slider").performTouchInput {
            down(center)
            moveBy(Offset(width * 0.2f, 0f))
            moveBy(Offset(width * 0.2f, 0f))
            cancel()
        }
        composeTestRule.waitForIdle()

        assertEquals(
            "a cancelled drag must not move the player; got seeks=$bookSeeks",
            0,
            bookSeeks.size
        )
        composeTestRule.onNodeWithText(bookTime, useUnmergedTree = true).assertExists()
    }

    @Test
    fun assistiveTechnologySetProgressCommitsExactlyOneBookSeek() {
        val bookSeeks = mutableListOf<Float>()
        setPlayerContent(onBookSeek = { bookSeeks += it })

        composeTestRule.onNodeWithTag("player_progress_slider")
            .performSemanticsAction(SemanticsActions.SetProgress) { it(0.25f) }
        composeTestRule.waitForIdle()

        assertEquals(
            "SetProgress must land as one BOOK seek; got seeks=$bookSeeks",
            1,
            bookSeeks.size
        )
        assertEquals(0.25f, bookSeeks.single(), 0.001f)
    }

    @Test
    fun unknownBookDurationOffersNoSeekAtAll() {
        val unknown = progress.copy(
            bookFraction = 0f,
            bookPositionSeconds = 0,
            bookDurationSeconds = 0,
            bookmarkMarkers = emptyList()
        )
        val bookSeeks = mutableListOf<Float>()
        setPlayerContent(
            playerState = state.copy(currentPositionMs = 0, durationMs = 0),
            progressUi = unknown,
            onBookSeek = { bookSeeks += it }
        )

        // No proven book length → no adjustable control, an honest unknown
        // state, and no fabricated scale (the markers are not drawn at all).
        composeTestRule.onNodeWithTag("player_progress_slider")
            .assertIsNotEnabled()
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.StateDescription,
                    "Тривалість невідома"
                )
            )
        composeTestRule.onNodeWithTag("player_progress_markers", useUnmergedTree = true)
            .assertDoesNotExist()

        composeTestRule.onNodeWithTag("player_progress_slider").performTouchInput {
            down(center)
            moveBy(Offset(width * 0.3f, 0f))
            up()
        }
        composeTestRule.waitForIdle()

        assertTrue(
            "without a proven book total the bar must offer no seek; got seeks=$bookSeeks",
            bookSeeks.isEmpty()
        )
    }

    private fun setPlayerContent(
        playerState: PlayerState = state,
        progressUi: PlayerProgressUi = progress,
        onBookSeek: (Float) -> Unit = {}
    ) {
        composeTestRule.setContent {
            AudiobookTheme(darkTheme = true) {
                Surface(color = MaterialTheme.colorScheme.background) {
                    PlayerContent(
                        playerState = playerState,
                        progressUi = progressUi,
                        onBookSeek = onBookSeek
                    )
                }
            }
        }
    }

    @Composable
    private fun PlayerContent(
        playerState: PlayerState = state,
        progressUi: PlayerProgressUi = progress,
        onBookSeek: (Float) -> Unit = {}
    ) {
        Box(Modifier.fillMaxSize()) {
            PlayerScreenContent(
                playerState = playerState,
                book = book,
                currentChapterTitle = chapters[1].title,
                progress = progressUi,
                artworkAccent = Color(0xFF355D67),
                onArtworkLoaded = {},
                onDismiss = {},
                onToggleFavorite = {},
                onToggleDebug = {},
                onBookSeek = onBookSeek,
                onPreviousChapter = {},
                onBack = {},
                onPlayPause = {},
                onForward = {},
                onNextChapter = {},
                onUndoSeek = {},
                onSpeed = {},
                onTimer = {},
                onBookmark = {},
                onChapters = {},
            )
        }
    }
}
