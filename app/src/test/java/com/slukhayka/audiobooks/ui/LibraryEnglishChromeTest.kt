package com.slukhayka.audiobooks.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.PlaybackProgressEntity
import com.slukhayka.audiobooks.testing.EnglishChromeWalk
import com.slukhayka.audiobooks.ui.library.LibraryFilter
import com.slukhayka.audiobooks.ui.library.LibrarySort
import com.slukhayka.audiobooks.ui.library.LibraryTotals
import com.slukhayka.audiobooks.ui.library.buildLibraryBooks
import com.slukhayka.audiobooks.ui.screens.LibraryBookCard
import com.slukhayka.audiobooks.ui.screens.LibraryEmptyState
import com.slukhayka.audiobooks.ui.screens.LibraryFilterSheetContent
import com.slukhayka.audiobooks.ui.screens.LibraryImportSheetContent
import com.slukhayka.audiobooks.ui.screens.LibraryStatusRow
import com.slukhayka.audiobooks.ui.screens.ListeningStatsCard
import com.slukhayka.audiobooks.ui.screens.librarySizeLabel
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * spec-46 T08 (#569) — the EN run of the Медіатека chrome must be clean.
 *
 * The ticket's third acceptance criterion is «UK-хром Медіатеки повністю з
 * ресурсів; EN-прогін чистий». Asserting a handful of English labels would
 * still pass with one hardcoded Ukrainian string left in a corner, so the test
 * walks the WHOLE semantics tree and fails on any Cyrillic in the chrome. The
 * row fixture uses Latin-only data, so a failure can only come from chrome the
 * app itself produced, never from a title.
 *
 * #986 — the walk itself is the shared [EnglishChromeWalk], so it reads every
 * root and PaneTitle too; this slice used to keep a narrower private copy.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, qualifiers = "en-rUS", sdk = [36])
class LibraryEnglishChromeTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun filterSheetStatusRowAndImportSheetSpeakEnglish() {
        composeTestRule.setContent {
            AudiobookTheme(darkTheme = true) {
                Surface(color = MaterialTheme.colorScheme.background) {
                    Column {
                        LibraryStatusRow(selected = LibraryFilter.ALL, onSelect = {})
                        LibraryFilterSheetContent(
                            filter = LibraryFilter.LOCAL,
                            sort = LibrarySort.TITLE,
                            gridMode = false,
                            onFilterChange = {},
                            onSortChange = {},
                            onGridModeChange = {}
                        )
                        LibraryImportSheetContent(onImportFile = {}, onImportFolder = {})
                        LibraryEmptyState(onImportClick = {}, onBrowseClick = {})
                    }
                }
            }
        }

        assertChromeHasNoCyrillic()
        // The key labels really resolve to EN resources. `assertExists`, not
        // `assertIsDisplayed`: the sheet content is taller than the test
        // window, and a node scrolled past the fold is still EN chrome.
        composeTestRule.onNodeWithText("Filter").assertExists()
        composeTestRule.onNodeWithText("Sorting").assertExists()
        composeTestRule.onNodeWithText("List").assertExists()
        composeTestRule.onNodeWithText("Grid").assertExists()
        composeTestRule.onNodeWithText("Add audio").assertExists()
        composeTestRule.onNodeWithText("All").assertExists()
    }

    @Test
    fun theDenseRowChromeSpeaksEnglish() {
        composeTestRule.setContent {
            AudiobookTheme(darkTheme = true) {
                Surface(color = MaterialTheme.colorScheme.background) {
                    LibraryBookCard(
                        book = englishRow,
                        grid = false,
                        onClick = {}
                    )
                }
            }
        }

        assertChromeHasNoCyrillic()
        // The series volume word is chrome: «Книга 2» must read «Book 2» in EN.
        // The row's text column clears its own semantics, so the label only
        // exists in the unmerged tree.
        composeTestRule
            .onNodeWithText("Saga · Book 2", substring = true, useUnmergedTree = true)
            .assertExists()
    }

    @Test
    fun headerAndStatisticsShareWorkCountAndOnlyTheHeaderShowsADurationBound() {
        fun row(id: String, key: String, seconds: Long) = englishRow.copy(
            book = englishRow.book.copy(id = id, narrator = id).apply { mergeKey = key },
            progress = null,
            totalDurationSeconds = seconds,
            cumulativePositionSeconds = 0L
        )
        val unknown = row("local", "", 0L)
        val totals = LibraryTotals(listOf(row("a", "k", 7200L), row("b", "k", 3600L), unknown))
        composeTestRule.setContent {
            AudiobookTheme(darkTheme = true) {
                Column {
                    Text(librarySizeLabel(totals))
                    Text(librarySizeLabel(LibraryTotals(listOf(unknown))))
                    Text(librarySizeLabel(LibraryTotals(listOf(row("short", "s", 20L), unknown))))
                    ListeningStatsCard(listeningStats = emptyList(), totalBooks = totals.bookCount)
                }
            }
        }
        composeTestRule.onNodeWithText("2 books · at least 2 h").assertExists()
        composeTestRule.onNodeWithText("2 books").assertExists()
        composeTestRule.onNodeWithText("1 book").assertExists()
        composeTestRule.onNodeWithText("2 books · at least 20 sec").assertExists()
    }

    private fun assertChromeHasNoCyrillic() {
        // #986 — one shared walk, every root, PaneTitle included.
        EnglishChromeWalk.assertNoCyrillic(composeTestRule, "library")
    }

    /** Latin-only data: any Cyrillic left in the tree is chrome, not content. */
    private val englishRow = run {
        val entity = AudiobookEntity(
            id = "en-row",
            title = "Dune",
            author = "Frank Herbert",
            narrator = "A Narrator",
            description = "",
            coverDrawableRes = 0,
            genre = "fiction",
            sourceUrl = "",
            totalDurationSeconds = 36_000L,
            totalChapters = 0
        ).apply {
            seriesTitle = "Saga"
            seriesIndex = 2
        }
        buildLibraryBooks(
            books = listOf(entity),
            progressList = listOf(
                PlaybackProgressEntity(
                    editionId = "edition-en-row",
                    bookId = "en-row",
                    currentChapterIndex = 0,
                    currentPositionSeconds = 1_800L,
                    lastListenedAt = 1L,
                    isCompleted = false
                )
            ),
            chaptersByBook = emptyMap()
        ).single()
    }
}
