package com.slukhayka.audiobooks.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.test.core.app.ApplicationProvider
import android.content.Context
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.ui.library.LibrarySort
import com.slukhayka.audiobooks.ui.library.filterAndSortLibrary
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.slukhayka.audiobooks.testing.TestDataFactory
import com.slukhayka.audiobooks.ui.library.buildLibraryBooks
import com.slukhayka.audiobooks.ui.library.LibraryFilter
import com.slukhayka.audiobooks.ui.screens.LibraryResultsSummary
import com.slukhayka.audiobooks.ui.screens.LibrarySearchField
import com.slukhayka.audiobooks.ui.screens.LibraryContinueCard
import com.slukhayka.audiobooks.ui.screens.LibrarySearchAndFilters
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import com.slukhayka.audiobooks.ui.theme.PaperInkThemedContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "uk")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LibraryUxTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun ownLibrarySearchNamesItsScopeWithoutEllipsis() {
        var opened = 0
        var grid by mutableStateOf(true)
        compose.setContent {
            AudiobookTheme {
                PaperInkThemedContent {
                    Box(Modifier.width(411.dp)) {
                        LibrarySearchAndFilters("", {}, LibraryFilter.ALL, remember { FocusRequester() }, grid, { grid = it }) { opened++ }
                    }
                }
            }
        }
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("Мої книги").performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
            it(results)
        }
        assertFalse(results.single().isLineEllipsized(0))
        compose.onNodeWithTag("library_tab_books").assertDoesNotExist()
        val search = compose.onNodeWithTag("library_search_zone").getUnclippedBoundsInRoot()
        val filter = compose.onNodeWithTag("library_filter_button").assertIsDisplayed()
        val bounds = filter.getUnclippedBoundsInRoot()
        assertTrue(search.right <= bounds.left && bounds.right - bounds.left >= 48.dp && bounds.bottom - bounds.top >= 48.dp)
        val toggle = compose.onNodeWithTag("library_toggle_layout").assertIsDisplayed()
        toggle.performClick()
        compose.runOnIdle { assertFalse(grid) }
        toggle.performClick()
        compose.runOnIdle { assertTrue(grid) }
        filter.performClick()
        assertEquals(1, opened)
    }

    @Test
    fun resumeCardLeavesRoomForTheLibraryAndKeepsTwoDistinctActions() {
        val books = TestDataFactory.dataBooks().take(1)
        val book = buildLibraryBooks(
            books,
            TestDataFactory.seedPlaybackProgress(books, chapterIndex = 1, positionSeconds = 300L),
            TestDataFactory.dataChapters(books).groupBy { it.bookId }
        ).first()
        var opened = 0
        var resumed = 0
        compose.setContent {
            AudiobookTheme {
                PaperInkThemedContent {
                    Box(Modifier.width(360.dp)) {
                        LibraryContinueCard(book, { opened++ }, { resumed++ })
                    }
                }
            }
        }
        compose.onNodeWithText("Залишилось", substring = true, useUnmergedTree = true).assertIsDisplayed()
        val card = compose.onNodeWithTag("library_continue_card").getUnclippedBoundsInRoot()
        assertTrue("resume should fit into 220 dp, was ${card.bottom - card.top}", card.bottom - card.top <= 220.dp)
        compose.onNodeWithTag("library_book_item_${book.book.id}").performClick()
        compose.onNodeWithTag("library_continue_play").performClick()
        assertEquals(1, opened)
        assertEquals(1, resumed)
    }

    @Test
    fun emptyFilteredResultResetClearsSearchAndReturnsEveryBook() {
        val books = buildLibraryBooks(TestDataFactory.dataBooks().take(3), emptyList(), emptyMap())
        var filter by mutableStateOf(LibraryFilter.LISTENING)
        var query by mutableStateOf("Гібсон")
        var resetCount = 0
        compose.setContent {
            AudiobookTheme {
                PaperInkThemedContent {
                    Column(Modifier.width(360.dp)) {
                        val shown = filterAndSortLibrary(books, filter, LibrarySort.TITLE, query)
                        LibrarySearchField(query, { query = it })
                        LibraryResultsSummary(filter, shown.size, query) {
                            filter = LibraryFilter.ALL
                            query = ""
                            resetCount++
                        }
                        shown.forEach { Text(it.book.title) }
                    }
                }
            }
        }
        compose.onNodeWithText("Слухаю · 0 книжок").assertIsDisplayed()
        val summary = compose.onNodeWithTag("library_results_summary").fetchSemanticsNode()
        assertTrue(summary.config.getOrNull(SemanticsActions.CustomActions).isNullOrEmpty())
        compose.onNodeWithTag("library_reset_filter").performClick()
        books.forEach { compose.onNodeWithText(it.book.title).assertIsDisplayed() }
        compose.runOnIdle {
            assertEquals(LibraryFilter.ALL, filter)
            assertEquals("", query)
            assertEquals(1, resetCount)
        }
    }

    @Test
    fun queryOnlyEmptyResultOffersSemanticResetWithoutAnotherVisibleButton() {
        val books = buildLibraryBooks(TestDataFactory.dataBooks().take(3), emptyList(), emptyMap())
        var query by mutableStateOf("zzzzzz-no-match")
        var resetCount = 0
        compose.setContent {
            AudiobookTheme {
                PaperInkThemedContent {
                    Column(Modifier.width(360.dp)) {
                        val shown = filterAndSortLibrary(books, LibraryFilter.ALL, LibrarySort.TITLE, query)
                        LibrarySearchField(query, { query = it })
                        LibraryResultsSummary(LibraryFilter.ALL, shown.size, query) {
                            query = ""
                            resetCount++
                        }
                        shown.forEach { Text(it.book.title) }
                    }
                }
            }
        }
        compose.onNodeWithTag("library_reset_filter").assertDoesNotExist()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val actions = compose.onNodeWithTag("library_results_summary").fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertEquals(context.getString(R.string.a11y_library_clear_search), actions.single().label)
        compose.runOnIdle { assertTrue(actions.single().action()) }
        books.forEach { compose.onNodeWithText(it.book.title).assertIsDisplayed() }
        compose.runOnIdle { assertEquals("", query); assertEquals(1, resetCount) }
        assertTrue(compose.onNodeWithTag("library_results_summary").fetchSemanticsNode().config
            .getOrNull(SemanticsActions.CustomActions).isNullOrEmpty())
    }

    @Test
    fun largeTextKeepsResumeProgressAndPlayVisible() {
        val books = TestDataFactory.dataBooks().take(1)
        val book = buildLibraryBooks(
            books,
            TestDataFactory.seedPlaybackProgress(books, chapterIndex = 1, positionSeconds = 300L),
            TestDataFactory.dataChapters(books).groupBy { it.bookId }
        ).first()
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                AudiobookTheme {
                    PaperInkThemedContent {
                        Box(Modifier.width(360.dp)) { LibraryContinueCard(book, {}, {}) }
                    }
                }
            }
        }
        compose.onNodeWithText("Прослухано 45%", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Залишилось", substring = true, useUnmergedTree = true).assertIsDisplayed()
        val play = compose.onNodeWithTag("library_continue_play").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(play.bottom - play.top >= 48.dp)
    }
}
