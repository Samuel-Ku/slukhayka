package com.slukhayka.audiobooks.ui.snapshots

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import com.slukhayka.audiobooks.ui.screens.ChapterBottomSheet
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.unit.dp
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.BookmarkEntity
import com.slukhayka.audiobooks.data.db.ChapterEntity
import com.slukhayka.audiobooks.player.PlayerState
import com.slukhayka.audiobooks.ui.screens.PlayerScreenContent
import com.slukhayka.audiobooks.ui.screens.calculatePlayerProgress
import com.slukhayka.audiobooks.ui.screens.lastCreatedBookmark
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "uk-rUA-" + RobolectricDeviceQualifiers.Pixel8, sdk = [36])
class PlayerScreenSnapshotTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    private val book = AudiobookEntity(
        id = "player-snapshot-book",
        title = "Нейромант",
        author = "Вільям Гібсон",
        narrator = "Олександр Завальський",
        description = "",
        coverDrawableRes = 0,
        genre = "Кіберпанк",
        sourceUrl = "https://example.invalid/book",
        isDownloaded = true,
        totalDurationSeconds = 1_980,
        totalChapters = 3
    ).also { it.isFavorite = true }
    private val chapters = listOf(600L, 660L, 720L).mapIndexed { index, duration ->
        ChapterEntity(
            id = "chapter-$index",
            bookId = book.id,
            chapterIndex = index,
            title = "Розділ ${index + 1}. Зустріч у Чіба-сіті",
            durationSeconds = duration
        )
    }
    private val bookmark = BookmarkEntity(
        id = 1,
        bookId = book.id,
        chapterIndex = 1,
        chapterTitle = chapters[1].title,
        timestampSeconds = 120,
        note = "Ключова сцена",
        createdAt = 1_700_000_000_000L
    )
    private val state = PlayerState(
        currentBook = book,
        chapters = chapters,
        currentChapterIndex = 1,
        isPlaying = true,
        currentPositionMs = 320_000,
        durationMs = chapters[1].durationSeconds * 1_000,
        playbackSpeed = 1.25f,
        isOfflineMode = true
    )
    private val progress = calculatePlayerProgress(
        chapters,
        state.currentChapterIndex,
        state.currentPositionMs,
        state.durationMs,
        listOf(bookmark)
    )

    @Test
    fun full_player_dark() {
        setPlayerContent()
        val identity = composeTestRule.onNodeWithTag("player_context").fetchSemanticsNode().boundsInRoot
        val bookmark = composeTestRule.onNodeWithTag("add_bookmark_chip").fetchSemanticsNode().boundsInRoot
        assertTrue("bookmark belongs beside the book", bookmark.left >= identity.right &&
            bookmark.center.y in identity.top..identity.bottom)
        composeTestRule.onNodeWithTag("player_chapter_picker").assertIsDisplayed()
        // Spec-24 T7 (#168): the fixture narrator is a real name, so the
        // «Читає …» line renders — self-verifying on top of the image.
        composeTestRule.onNodeWithTag("player_context").assertContentDescriptionEquals(
            "Нейромант. Автор: Вільям Гібсон. Начитка: Олександр Завальський. Поточний розділ: Розділ 2. Зустріч у Чіба-сіті"
        )
        composeTestRule.onRoot().captureRoboImage(filePath = "src/test/snapshots/player_redesign_dark.png")
    }

    // Spec-24 T7 (#168): the player never renders a fabricated narrator. The
    // seeded «4read Voice Narrator» placeholder is scrubbed by displayNarrator
    // (same rule as the book page), so no «Читає …» line exists until the book
    // page fetch back-fills a real narrator.
    @Test
    fun fabricated_narrator_renders_no_reader_line() {
        setPlayerContent(narrator = "4read Voice Narrator")
        composeTestRule.onNodeWithTag("player_context").assertContentDescriptionEquals(
            "Нейромант. Автор: Вільям Гібсон. Начитка: виконавця не вказано. Поточний розділ: Розділ 2. Зустріч у Чіба-сіті"
        )
        // Self-verifying on top of the image: no «Читає …» line anywhere.
        composeTestRule.onNodeWithText("Читає ", substring = true).assertDoesNotExist()
        composeTestRule.onRoot().captureRoboImage(
            filePath = "src/test/snapshots/player_no_narrator.png"
        )
    }

    // F7 (аудит 2026-10-28, вимога власника): обкладинку НЕ зменшувати —
    // на телефоні 411×905 вона мусить бути спеко-розміру 272×408, а не
    // затиснуті висотою 198. До фіксу цей тест падає (≈198), після — проходить.
    @Test
    fun player_cover_keeps_the_spec_272_dp_on_a_phone() {
        setPlayerContent()
        val cover = composeTestRule.onNodeWithTag("player_cover").fetchSemanticsNode().boundsInRoot
        val widthDp = with(composeTestRule.density) { cover.width.toDp() }
        val heightDp = with(composeTestRule.density) { cover.height.toDp() }
        assertEquals("cover width was ${widthDp.value} dp", 272f, widthDp.value, 2f)
        assertEquals("cover height was ${heightDp.value} dp", 408f, heightDp.value, 2f)
    }

    // Spec-24 T6 (#167): the player fits ONE screen. In a viewport far shorter
    // than the Pixel-8 device there is no scrollable column, every control is
    // still visible, and the cover shrinks while keeping its 2:3 aspect ratio.
    @Test
    fun player_fits_one_screen_in_a_tight_viewport() {
        composeTestRule.setContent {
            AudiobookTheme(darkTheme = true) {
                Surface(modifier = Modifier, color = MaterialTheme.colorScheme.background) {
                    Box(modifier = Modifier.requiredSize(411.dp, 720.dp)) {
                        PlayerContent()
                    }
                }
            }
        }

        // No scrollable content column remains.
        composeTestRule.onNode(hasScrollAction()).assertDoesNotExist()
        // Every control is visible in the tight viewport without scrolling.
        composeTestRule.onNodeWithContentDescription(
            "Наступний розділ після «Розділ 2. Зустріч у Чіба-сіті». Нейромант"
        ).assertIsDisplayed()
        composeTestRule.onNodeWithTag("player_play_pause_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("speed_chip").assertIsDisplayed()
        composeTestRule.onNodeWithTag("sleep_timer_chip").assertIsDisplayed()
        composeTestRule.onNodeWithTag("add_bookmark_chip").assertIsDisplayed()
        composeTestRule.onNodeWithTag("chapters_chip").assertIsDisplayed()
        // The cover shrinks gracefully and keeps its aspect ratio.
        val cover = composeTestRule.onNodeWithTag("player_cover").fetchSemanticsNode().boundsInRoot
        assertEquals(2f / 3f, cover.width / cover.height, 0.05f)
        // …and sits well below the roomy Pixel-8 cap (336 dp).
        val coverMaxPx = with(composeTestRule.density) { 336.dp.toPx() }
        assertTrue("cover must shrink in a tight viewport", cover.height < coverMaxPx)

        composeTestRule.onRoot().captureRoboImage(
            filePath = "src/test/snapshots/player_tight_viewport.png"
        )
    }

    @Test
    fun transport_and_quick_tools_are_accessible_and_wired() {
        var playClicks = 0
        var speedClicks = 0
        setPlayerContent(onPlayPause = { playClicks++ }, onSpeed = { speedClicks++ })

        composeTestRule.onNodeWithContentDescription(
            "Попередній розділ перед «Розділ 2. Зустріч у Чіба-сіті». Нейромант"
        ).assertIsDisplayed().assertHeightIsAtLeast(24.dp)
        composeTestRule.onNodeWithContentDescription(
            "Назад на 15 секунд. Нейромант, Розділ 2. Зустріч у Чіба-сіті"
        ).assertIsDisplayed().assertHeightIsAtLeast(24.dp)
        composeTestRule.onNodeWithTag("player_play_pause_button").assertIsDisplayed()
            .assertWidthIsEqualTo(74.dp).assertHeightIsEqualTo(74.dp).performClick()
        composeTestRule.onNodeWithContentDescription(
            "Вперед на 30 секунд. Нейромант, Розділ 2. Зустріч у Чіба-сіті"
        ).assertIsDisplayed().assertHeightIsAtLeast(24.dp)
        composeTestRule.onNodeWithContentDescription(
            "Наступний розділ після «Розділ 2. Зустріч у Чіба-сіті». Нейромант"
        ).assertIsDisplayed().assertHeightIsAtLeast(24.dp)
        composeTestRule.onNodeWithTag("speed_chip").assertIsDisplayed().assertHeightIsAtLeast(24.dp).performClick()
        composeTestRule.onNodeWithTag("sleep_timer_chip").assertIsDisplayed().assertHeightIsAtLeast(24.dp)
        composeTestRule.onNodeWithTag("add_bookmark_chip").assertIsDisplayed().assertHeightIsAtLeast(24.dp)
        composeTestRule.onNodeWithTag("chapters_chip").assertIsDisplayed().assertHeightIsAtLeast(24.dp)

        assertEquals(1, playClicks)
        assertEquals(1, speedClicks)
    }

    @Test
    fun jump_to_last_bookmark_button_is_shown_and_jumps() {
        var jumpedId: Long? = null
        setPlayerContent(onJumpToBookmark = { jumpedId = it.id })

        composeTestRule.onNodeWithContentDescription("Повернутися до закладки на 02:00")
            .performSemanticsAction(SemanticsActions.OnClick)

        assertEquals(bookmark.id, jumpedId)
    }

    @Test
    fun long_press_on_jump_button_opens_the_all_bookmarks_sheet() {
        var opened = 0
        setPlayerContent(onShowAllBookmarks = { opened++ })

        composeTestRule.onNodeWithContentDescription("Повернутися до закладки на 02:00")
            .performSemanticsAction(SemanticsActions.OnLongClick)

        assertEquals(1, opened)
    }

    @Test
    fun no_bookmarks_renders_no_jump_button() {
        setPlayerContent(bookmarks = emptyList())

        composeTestRule.onNodeWithTag("jump_to_last_bookmark").assertDoesNotExist()
    }

    @Test
    fun chapterPickerAboveCurrentPlayer() {
        composeTestRule.setContent {
            AudiobookTheme(darkTheme = true) {
                Surface(color = MaterialTheme.colorScheme.background) {
                    PlayerContent()
                    ChapterBottomSheet(chapters, state.currentChapterIndex, {}, {})
                }
            }
        }
        composeTestRule.onNodeWithTag("chapter_option_1").assertIsSelected()
        composeTestRule.onNodeWithTag("chapter_sheet").captureRoboImage("src/test/snapshots/route_chapters.png")
    }

    private fun setPlayerContent(
        narrator: String = book.narrator,
        onPlayPause: () -> Unit = {},
        onSpeed: () -> Unit = {},
        bookmarks: List<BookmarkEntity> = listOf(bookmark),
        onJumpToBookmark: (BookmarkEntity) -> Unit = {},
        onShowAllBookmarks: () -> Unit = {}
    ) {
        composeTestRule.setContent {
            AudiobookTheme(darkTheme = true) {
                Surface(modifier = Modifier, color = MaterialTheme.colorScheme.background) {
                    PlayerContent(
                        narrator = narrator,
                        onPlayPause = onPlayPause,
                        onSpeed = onSpeed,
                        bookmarks = bookmarks,
                        onJumpToBookmark = onJumpToBookmark,
                        onShowAllBookmarks = onShowAllBookmarks
                    )
                }
            }
        }
    }

    /** The pure player surface with the fixed snapshot fixture. */
    @Composable
    private fun PlayerContent(
        narrator: String = book.narrator,
        onPlayPause: () -> Unit = {},
        onSpeed: () -> Unit = {},
        bookmarks: List<BookmarkEntity> = listOf(bookmark),
        onJumpToBookmark: (BookmarkEntity) -> Unit = {},
        onShowAllBookmarks: () -> Unit = {}
    ) {
        val fixtureBook = if (narrator == book.narrator) book else book.copy(narrator = narrator)
        PlayerScreenContent(
            playerState = if (fixtureBook === book) state else state.copy(currentBook = fixtureBook),
            book = fixtureBook,
            currentChapterTitle = chapters[1].title,
            progress = calculatePlayerProgress(
                chapters,
                state.currentChapterIndex,
                state.currentPositionMs,
                state.durationMs,
                bookmarks
            ),
            // Simulates the muted tint emitted after a real cover loads.
            artworkAccent = androidx.compose.ui.graphics.Color(0xFF355D67),
            onArtworkLoaded = {},
            onDismiss = {},
            onToggleFavorite = {},
            onToggleDebug = {},
            onSeek = {},
            onBookSeek = {},
            onPreviousChapter = {},
            onBack = {},
            onPlayPause = onPlayPause,
            onForward = {},
            onNextChapter = {},
            onUndoSeek = {},
            onSpeed = onSpeed,
            onTimer = {},
            onBookmark = {},
            onChapters = {},
            lastBookmarkTarget = lastCreatedBookmark(bookmarks),
            onJumpToBookmark = onJumpToBookmark,
            onShowAllBookmarks = onShowAllBookmarks
        )
    }
}
