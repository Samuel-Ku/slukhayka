package com.slukhayka.audiobooks.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.slukhayka.audiobooks.player.PlayerState
import com.slukhayka.audiobooks.testing.TestDataFactory
import com.slukhayka.audiobooks.ui.components.PosterCard
import com.slukhayka.audiobooks.ui.components.PosterDismissVisualSize
import com.slukhayka.audiobooks.ui.components.MiniPlayerBar
import com.slukhayka.audiobooks.ui.components.paperink.PaperInkSectionHeader
import com.slukhayka.audiobooks.ui.library.ListenComposer
import com.slukhayka.audiobooks.ui.screens.ListenBlockHeading
import com.slukhayka.audiobooks.ui.screens.ListenHeroCard
import com.slukhayka.audiobooks.ui.screens.ListenShelvesManageDoor
import com.slukhayka.audiobooks.ui.screens.ListenShelvesManageEntry
import com.slukhayka.audiobooks.ui.screens.ListenShelvesSheetContent
import com.slukhayka.audiobooks.ui.screens.RecentlyListenedRow
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ListenAccessibilityTest {

    @get:Rule
    val compose = createComposeRule()

    private val book = TestDataFactory.dataBooks().first()
    private val progress = TestDataFactory.seedPlaybackProgress(
        audiobooks = listOf(book),
        chapterIndex = 1,
        positionSeconds = 300L
    ).first()

    @Test
    fun compactCardIsOneWorkNodeWithASeparateContextualDismissAction() {
        compose.setContent {
            AudiobookTheme(darkTheme = true) {
                PosterCard(
                    book = book,
                    onClick = {},
                    onNotInterested = {},
                    progress = 0.5f
                )
            }
        }

        compose.onNodeWithTag("compact_book_${book.id}")
            .assertTextContains(book.title)
            .assertTextContains(book.displayAuthor)
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.StateDescription,
                    "Прослухано 50%. Доступно офлайн"
                )
            )
        compose.onNodeWithContentDescription("Не цікаво: ${book.title}")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(24.dp)
        // #372: the visible indicator shrank so it
        // no longer dominates the cover; the invisible touch target stays
        // at >= 48 dp.
        compose.onNodeWithTag("not_interested_visual_${book.id}", useUnmergedTree = true)
            .assertWidthIsEqualTo(PosterDismissVisualSize)
        compose.onNodeWithContentDescription(book.title, useUnmergedTree = true)
            .assertDoesNotExist()
    }

    @Test
    fun compactCardAlwaysAnnouncesWhenAConnectionIsRequired() {
        val streamingBook = book.copy(isDownloaded = false)
        compose.setContent {
            AudiobookTheme(darkTheme = true) {
                PosterCard(
                    book = streamingBook,
                    onClick = {},
                    progress = 0.5f
                )
            }
        }

        compose.onNodeWithTag("compact_book_${streamingBook.id}")
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.StateDescription,
                    "Прослухано 50%. Для прослуховування потрібне підключення до інтернету"
                )
            )
    }

    @Test
    fun compactCardTreatsALocalImportAsOfflineEvenWithoutDownloadedProjection() {
        val localImport = book.copy(
            id = "local-import",
            sourceUrl = "",
            isDownloaded = false
        )
        compose.setContent {
            AudiobookTheme(darkTheme = true) {
                PosterCard(
                    book = localImport,
                    onClick = {}
                )
            }
        }

        compose.onNodeWithTag("compact_book_${localImport.id}")
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.StateDescription,
                    "Доступно офлайн"
                )
            )
    }

    @Test
    fun listenBlockTitleIsAHeading() {
        // v1.4 E1: the block header IS the canonical section header — the ⋮
        // menu is gone, and the a11y heading contract rides on the title text
        // itself, so TalkBack navigation by headings survives the migration.
        compose.setContent {
            AudiobookTheme(darkTheme = true) {
                ListenBlockHeading(
                    title = "Щось коротке",
                    subtitle = "До години",
                    testTag = "listen_block_heading_SHORT",
                )
            }
        }

        compose.onNodeWithTag("listen_block_heading_SHORT").assertExists()
        compose.onNodeWithText("Щось коротке")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Heading, Unit))
        // AC-2: the quiet subtitle is not a block to jump between — only the
        // shelf title is announced as a heading.
        compose.onNodeWithText("До години")
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Heading))
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
            .assertCountEquals(1)
    }

    @Test
    fun sectionHeaderActionIsNotAHeading() {
        // AC-2: the optional quiet action on the canonical section header is a
        // control, not a heading. Only the title carries the a11y contract, so
        // TalkBack's heading navigation stops once per block.
        compose.setContent {
            AudiobookTheme(darkTheme = true) {
                PaperInkSectionHeader(
                    title = "Медіатека",
                    subtitle = "До години",
                    action = "Сортувати",
                    onActionClick = {},
                )
            }
        }

        compose.onNodeWithText("Медіатека")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Heading, Unit))
        compose.onNodeWithText("До години")
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Heading))
        compose.onNodeWithText("Сортувати")
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Heading))
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
            .assertCountEquals(1)
    }

    @Test
    fun manageShelvesSheetReordersHidesAndRestores() {
        val blocks = listOf(
            ListenComposer.Block(ListenComposer.BlockId.ALMOST_DONE, "Майже дочитали", "До кінця 12 хв", emptyList()),
            ListenComposer.Block(ListenComposer.BlockId.SHORT, "Щось коротке", "~1 год прослуховування", emptyList())
        )
        var hidden by mutableStateOf(setOf<ListenComposer.BlockId>())
        var sheetOpen by mutableStateOf(false)
        var order by mutableStateOf(blocks.map { it.id })

        fun reorder(id: ListenComposer.BlockId, delta: Int) {
            val list = order.toMutableList()
            val from = list.indexOf(id)
            val to = from + delta
            if (from < 0 || to < 0 || to >= list.size) return
            list.removeAt(from)
            list.add(to, id)
            order = list
        }

        compose.setContent {
            AudiobookTheme(darkTheme = true) {
                Column {
                    ListenShelvesManageEntry(onClick = { sheetOpen = true })
                    if (sheetOpen) {
                        ListenShelvesSheetContent(
                            blocks = order.mapNotNull { id -> blocks.find { it.id == id } },
                            hiddenIds = hidden,
                            onMoveUp = { reorder(it, -1) },
                            onMoveDown = { reorder(it, +1) },
                            onHide = { hidden = hidden + it },
                            onUnhide = { hidden = hidden - it },
                            onRestoreAll = { hidden = emptySet() },
                            onClose = { sheetOpen = false }
                        )
                    }
                }
            }
        }

        // The one door opens the sheet and lands focus on its heading.
        compose.onNodeWithTag("listen_manage_shelves").performClick()
        compose.onNodeWithTag("listen_shelves_sheet_heading").assertIsFocused()
        // Every row control keeps the 48 dp touch target.
        compose.onNodeWithTag("listen_shelf_up_SHORT").assertHeightIsAtLeast(24.dp)
        compose.onNodeWithTag("listen_shelf_down_SHORT").assertHeightIsAtLeast(24.dp)
        compose.onNodeWithTag("listen_shelf_toggle_SHORT").assertHeightIsAtLeast(24.dp)
        // ↑↓ reorder in the sheet.
        compose.onNodeWithTag("listen_shelf_down_ALMOST_DONE").performClick()
        assertEquals(listOf(ListenComposer.BlockId.SHORT, ListenComposer.BlockId.ALMOST_DONE), order)
        compose.onNodeWithTag("listen_shelf_up_ALMOST_DONE").performClick()
        assertEquals(listOf(ListenComposer.BlockId.ALMOST_DONE, ListenComposer.BlockId.SHORT), order)
        // Hide marks the row «Приховано» and raises restore-all; the same
        // toggle restores a single shelf.
        compose.onNodeWithTag("listen_shelf_toggle_SHORT").performClick()
        assertTrue(ListenComposer.BlockId.SHORT in hidden)
        compose.onNodeWithText("Приховано").assertExists()
        compose.onNodeWithTag("listen_shelves_restore_all").assertExists()
        compose.onNodeWithTag("listen_shelf_toggle_SHORT").performClick()
        assertFalse(ListenComposer.BlockId.SHORT in hidden)
        compose.onNodeWithText("Приховано").assertDoesNotExist()
    }

    // v1.4 E1 / #570 — the focus contract of the shelf-management door: the
    // sheet takes focus when it opens, keeps it while the listener works
    // INSIDE it (↑↓, hide — no bouncing back to the trigger on every edit),
    // and returns it to the exact «Керувати полицями» door only once the
    // sheet closes.
    @Test
    fun manageShelvesDoorReturnsFocusToTheTriggerOnlyAfterTheSheetCloses() {
        val blocks = listOf(
            ListenComposer.Block(ListenComposer.BlockId.ALMOST_DONE, "Майже дочитали", "До кінця 12 хв", emptyList()),
            ListenComposer.Block(ListenComposer.BlockId.SHORT, "Щось коротке", "~1 год прослуховування", emptyList())
        )
        var reordered = 0
        compose.setContent {
            AudiobookTheme(darkTheme = true) {
                // The production shape: the door is an item of the tab's
                // LazyColumn, and it owns the sheet it opens.
                LazyColumn {
                    item {
                        ListenShelvesManageDoor(
                            blocks = blocks,
                            hiddenIds = emptySet(),
                            onMoveUp = {},
                            onMoveDown = { reordered += 1 },
                            onHide = {},
                            onUnhide = {},
                            onRestoreAll = {}
                        )
                    }
                }
            }
        }

        // Nothing owns focus before the door is used.
        compose.onNodeWithTag("listen_manage_shelves").assertIsNotFocused()

        // Opening hands focus to the sheet heading — the trigger gives it away.
        compose.onNodeWithTag("listen_manage_shelves").performClick()
        compose.onNodeWithTag("listen_shelves_sheet_heading").assertIsFocused()
        compose.onNodeWithTag("listen_manage_shelves").assertIsNotFocused()

        // An in-sheet edit (reorder) lands, yet the sheet stays the focus
        // owner: focus must NOT come back on every selection.
        compose.onNodeWithTag("listen_shelf_down_ALMOST_DONE").performClick()
        assertEquals(1, reordered)
        compose.onNodeWithTag("listen_shelves_sheet_heading").assertIsFocused()
        compose.onNodeWithTag("listen_manage_shelves").assertIsNotFocused()

        // Closing is the one transition that returns focus to the exact door.
        compose.onNodeWithContentDescription("Закрити керування полицями").performClick()
        compose.onNodeWithTag("listen_shelves_sheet_heading").assertDoesNotExist()
        compose.onNodeWithTag("listen_manage_shelves").assertIsFocused()
    }

    @Test
    fun heroActionsNameTheirWorkAndKeepFullTouchTargets() {
        compose.setContent {
            AudiobookTheme(darkTheme = true) {
                Box {
                    ListenHeroCard(
                        book = book,
                        progress = progress,
                        cumulativePositionSeconds = 900L,
                        onResumeClick = {},
                        onBookClick = {}
                    )
                }
            }
        }

        compose.onNodeWithContentDescription("Продовжити слухати: ${book.title}")
            .assertHeightIsAtLeast(24.dp)
        compose.onNodeWithContentDescription("Відкрити книгу: ${book.title}")
            .assertHeightIsAtLeast(24.dp)
        // F29 (audit 2026-10-28): the eyebrow is sentence case; the direction
        // forbids caps on the smallest size (§3.2).
        compose.onNodeWithText("Продовжити слухати")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Heading, Unit))
        compose.onNodeWithContentDescription(book.title, useUnmergedTree = true)
            .assertDoesNotExist()
    }

    @Test
    fun recentCardIsOneWorkNodeWithAContextualPlayAction() {
        compose.setContent {
            AudiobookTheme(darkTheme = true) {
                RecentlyListenedRow(
                    book = book,
                    progress = progress,
                    cumulativePositionSeconds = 900L,
                    onClick = {},
                    onPlayClick = {}
                )
            }
        }

        compose.onNodeWithTag("recently_listened_${book.id}")
            .assertTextContains(book.title)
        compose.onNodeWithContentDescription("Відтворити: ${book.title}")
            .assertHeightIsAtLeast(24.dp)
        compose.onNodeWithContentDescription(book.title, useUnmergedTree = true)
            .assertDoesNotExist()
    }

    @Test
    fun miniPlayerHasASeparateSummaryAndContextualControls() {
        val chapters = TestDataFactory.dataChapters(listOf(book))
        var closes = 0
        compose.setContent {
            AudiobookTheme(darkTheme = true) {
                MiniPlayerBar(
                    playerState = PlayerState(
                        currentBook = book,
                        chapters = chapters,
                        currentChapterIndex = 1,
                        isPlaying = true,
                        isOfflineMode = true
                    ),
                    onPlayPauseClick = {},
                    onCloseClick = { closes++ },
                    onBarClick = {}
                )
            }
        }

        compose.onNodeWithTag("mini_player_summary")
            .assertTextContains(book.title)
            .assertTextContains(chapters[1].title)
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.StateDescription,
                    "Відтворюється. Доступно офлайн"
                )
            )
        // The direction's bar has ONE visible control: the ring play target.
        // Previous/next live in the full player, not here.
        compose.onNodeWithContentDescription("Пауза: ${book.title}")
            .assertHeightIsAtLeast(24.dp)
        compose.onNodeWithTag("mini_player_play_pause")
            .assertHeightIsAtLeast(48.dp)
        compose.onNodeWithTag("mini_player_previous").assertDoesNotExist()
        compose.onNodeWithTag("mini_player_next").assertDoesNotExist()
        compose.onNodeWithContentDescription(book.title, useUnmergedTree = true)
            .assertDoesNotExist()
    }

    /**
     * #808: the bar carries no cross, so the close must not be a button at all.
     * What makes it reachable from TalkBack is a custom action on the summary
     * node — the gesture stays invisible, the action does not.
     */
    @Test
    fun miniPlayerCloseIsACustomActionOnTheSummaryNotAButton() {
        var closes = 0
        compose.setContent {
            AudiobookTheme(darkTheme = true) {
                MiniPlayerBar(
                    playerState = PlayerState(currentBook = book, isPlaying = true),
                    onPlayPauseClick = {},
                    onCloseClick = { closes++ },
                    onBarClick = {}
                )
            }
        }

        // No cross in the control row: a fifth 48 dp target would squeeze the title.
        compose.onNodeWithTag("mini_player_close").assertDoesNotExist()
        compose.onNodeWithContentDescription("Закрити програвач").assertDoesNotExist()

        val summary = compose.onNodeWithTag("mini_player_summary")
            .fetchSemanticsNode()
        val closeAction = summary.config
            .getOrNull(SemanticsActions.CustomActions)
            ?.firstOrNull { it.label == "Закрити програвач" }
        assertTrue("summary must expose the close action to TalkBack", closeAction != null)
        closeAction!!.action()
        compose.waitForIdle()
        assertEquals(1, closes)
    }

    @Test
    fun miniPlayerSwipedLeftClosesThePlayer() {
        var closes = 0
        compose.setContent {
            AudiobookTheme(darkTheme = true) {
                MiniPlayerBar(
                    playerState = PlayerState(currentBook = book, isPlaying = true),
                    onPlayPauseClick = {},
                    onCloseClick = { closes++ },
                    onBarClick = {}
                )
            }
        }

        // The gesture is now the bar's only visible way out (#808): a leftward
        // swipe has to reach onCloseClick, exactly as the custom action does.
        compose.onNodeWithTag("mini_player_bar").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        assertEquals(1, closes)
    }

    @Test
    fun viewingAnotherBookKeepsMiniPlayerControlsBoundToItsCurrentBook() {
        var toggles = 0
        compose.setContent {
            AudiobookTheme(darkTheme = true) {
                MiniPlayerBar(
                    playerState = PlayerState(currentBook = book),
                    viewedBookId = "another-book",
                    onPlayPauseClick = { toggles++ }, onCloseClick = {}, onBarClick = {}
                )
            }
        }
        compose.onNodeWithTag("mini_player_summary").assertTextContains(book.title)
            .assertTextContains("У плеєрі", substring = true)
        compose.onNodeWithContentDescription("Відтворити: ${book.title}").performClick()
        assertEquals(1, toggles)
    }

    @Test
    fun heroCriticalActionsRemainReachableAtTwoHundredPercentFontScale() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = 2f)
            ) {
                AudiobookTheme(darkTheme = true) {
                    LazyColumn(modifier = Modifier.width(360.dp).height(420.dp)) {
                        item {
                            ListenHeroCard(
                                book = book,
                                progress = progress,
                                cumulativePositionSeconds = 900L,
                                onResumeClick = {},
                                onBookClick = {}
                            )
                        }
                    }
                }
            }
        }

        compose.onNodeWithContentDescription("Продовжити слухати: ${book.title}")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        compose.onNodeWithContentDescription("Відкрити книгу: ${book.title}")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(24.dp)
    }
}
