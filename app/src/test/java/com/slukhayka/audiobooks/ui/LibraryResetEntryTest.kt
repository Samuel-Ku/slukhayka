package com.slukhayka.audiobooks.ui

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.App
import com.slukhayka.audiobooks.AudiobookApp
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.data.EditionId
import com.slukhayka.audiobooks.data.collective.PrefsColdStartSeedFlag
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.ChapterEntity
import com.slukhayka.audiobooks.data.db.PlaybackProgressEntity
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * #1979 — the results summary's visible reset is checked through the real
 * composition root ([AudiobookApp]) so the screen's own query/filter state and
 * reset callback are exercised, not only a test-local copy of [LibraryResultsSummary].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "uk-rUA-w411dp-h891dp-420dpi", sdk = [36])
class LibraryResetEntryTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val app: App = ApplicationProvider.getApplicationContext()

    private val firstBook = AudiobookEntity(
        id = "reset-entry-neuromancer",
        title = "Нейромант",
        author = "Вільям Гібсон",
        narrator = "Читець",
        description = "",
        coverDrawableRes = 0,
        genre = "Кіберпанк",
        sourceUrl = "https://fixtures.4read.org/neuromancer.html",
        isDownloaded = false,
        totalDurationSeconds = 3_600L,
        totalChapters = 1
    )
    private val secondBook = AudiobookEntity(
        id = "reset-entry-1984",
        title = "1984",
        author = "Джордж Орвелл",
        narrator = "Читець",
        description = "",
        coverDrawableRes = 0,
        genre = "Антиутопія",
        sourceUrl = "https://fixtures.4read.org/1984.html",
        isDownloaded = false,
        totalDurationSeconds = 3_600L,
        totalChapters = 1
    )
    private val noMatch = "zzzz-no-match"

    @Before
    fun seedLibrary() {
        PrefsColdStartSeedFlag(app).markDone()
        runBlocking(Dispatchers.IO) {
            val database = AudiobookDatabase.getDatabase(app)
            database.clearAllTables()
            val dao = database.audiobookDao()
            dao.insertAudiobooks(listOf(firstBook, secondBook))
            dao.insertChapters(
                listOf(
                    ChapterEntity(
                        id = "${firstBook.id}-chapter-0",
                        bookId = firstBook.id,
                        chapterIndex = 0,
                        title = "Розділ 1",
                        durationSeconds = 3_600L
                    ),
                    ChapterEntity(
                        id = "${secondBook.id}-chapter-0",
                        bookId = secondBook.id,
                        chapterIndex = 0,
                        title = "Розділ 1",
                        durationSeconds = 3_600L
                    )
                )
            )
            dao.upsertLibraryEntry(firstBook.id, firstBook.id, false, 1L, 0f)
            dao.upsertLibraryEntry(secondBook.id, secondBook.id, false, 2L, 0f)
            dao.savePlaybackProgress(
                PlaybackProgressEntity(
                    editionId = EditionId.forBook(firstBook.mergeKey, firstBook.id, firstBook.narrator),
                    bookId = firstBook.id,
                    currentChapterIndex = 0,
                    currentPositionSeconds = 10L,
                    lastListenedAt = 1L
                )
            )
        }
    }

    @After
    fun clearLibrary() {
        runBlocking(Dispatchers.IO) {
            AudiobookDatabase.getDatabase(app).clearAllTables()
        }
    }

    @Test
    fun searchOnlyEmptyResultShowsVisibleResetAndRestoresEveryBook() {
        composeLibrary()
        composeTestRule.onNodeWithTag("library_search").performTextInput(noMatch)
        awaitTag("library_results_summary")
        awaitGone("library_book_item_${firstBook.id}")
        awaitGone("library_book_item_${secondBook.id}")
        composeTestRule.onNodeWithTag("library_reset_filter")
            .assertIsDisplayed()
            .assertTextEquals(app.getString(R.string.lib_reset_search))
            .performClick()
        awaitTag("library_book_item_${firstBook.id}")
        awaitTag("library_book_item_${secondBook.id}")
        awaitGone("library_results_summary")
        composeTestRule.onNodeWithTag("library_search_clear").assertDoesNotExist()
    }

    @Test
    fun searchOnlyEmptyResultUsesCanonicalGlyphFreePanelAndOneVisibleReset() {
        composeLibrary()
        composeTestRule.onNodeWithTag("library_search").performTextInput(noMatch)
        awaitTag("library_results_summary")
        awaitGone("library_book_item_${firstBook.id}")
        awaitGone("library_book_item_${secondBook.id}")

        composeTestRule.onNodeWithTag("empty_state_panel").assertIsDisplayed()
        composeTestRule.onNodeWithText(app.getString(R.string.lib_no_results_title))
            .assertIsDisplayed()
        composeTestRule.onNodeWithText(app.getString(R.string.lib_no_results_body))
            .assertIsDisplayed()
        composeTestRule.onNodeWithTag("empty_state_icon", useUnmergedTree = true)
            .assertDoesNotExist()
        // #1890 — the summary counts the filtered projection: zero here.
        composeTestRule.onNodeWithTag("library_results_summary")
            .assertIsDisplayed()
            .assertTextEquals("Усі · 0 книжок")
        // #1979 — the visible reset stays the one clear path, not duplicated
        // inside the empty panel.
        composeTestRule.onAllNodesWithTag("library_reset_filter").assertCountEquals(1)
        composeTestRule.onNodeWithTag("library_reset_filter")
            .assertIsDisplayed()
            .assertTextEquals(app.getString(R.string.lib_reset_search))
        composeTestRule.onNode(
            hasClickAction() and hasAnyAncestor(hasTestTag("empty_state_panel")),
            useUnmergedTree = true
        ).assertDoesNotExist()

        composeTestRule.onNodeWithTag("library_reset_filter").performClick()
        awaitTag("library_book_item_${firstBook.id}")
        awaitTag("library_book_item_${secondBook.id}")
        composeTestRule.onNodeWithTag("empty_state_panel").assertDoesNotExist()
    }

    @Test
    fun filterAndSearchResetClearsBothConditionsAndRestoresEveryBook() {
        composeLibrary()
        composeTestRule.onNodeWithTag("library_status_listening").performClick()
        awaitGone("library_book_item_${secondBook.id}")
        composeTestRule.onNodeWithTag("library_book_item_${firstBook.id}").assertIsDisplayed()
        composeTestRule.onNodeWithTag("library_search").performTextInput(noMatch)
        awaitGone("library_book_item_${firstBook.id}")
        composeTestRule.onNodeWithTag("library_reset_filter")
            .assertIsDisplayed()
            .assertTextEquals(app.getString(R.string.lib_reset_search_and_filter))
            .performClick()
        awaitTag("library_book_item_${firstBook.id}")
        awaitTag("library_book_item_${secondBook.id}")
        awaitGone("library_results_summary")
        composeTestRule.onNodeWithTag("library_status_all").assertIsSelected()
        composeTestRule.onNodeWithTag("library_search_clear").assertDoesNotExist()
    }

    private fun composeLibrary() {
        val viewModel = MainViewModel(app, collectiveSources = { emptyList() })
        val backDispatcher = OnBackPressedDispatcher()
        composeTestRule.setContent {
            val lifecycleOwner = LocalLifecycleOwner.current
            CompositionLocalProvider(
                LocalOnBackPressedDispatcherOwner provides remember(backDispatcher) {
                    object : OnBackPressedDispatcherOwner {
                        override val onBackPressedDispatcher: OnBackPressedDispatcher = backDispatcher
                        override val lifecycle: Lifecycle = lifecycleOwner.lifecycle
                    }
                }
            ) {
                AudiobookTheme(darkTheme = true) {
                    AudiobookApp(viewModel = viewModel)
                }
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.runOnIdle { viewModel.selectTab(SelectedTab.LIBRARY) }
        awaitTag("library_screen")
        awaitTag("library_book_item_${firstBook.id}")
    }

    private fun awaitTag(tag: String) {
        composeTestRule.waitUntil(20_000) {
            runCatching {
                composeTestRule.onAllNodesWithTag(tag, useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }.getOrDefault(false)
        }
    }

    private fun awaitGone(tag: String) {
        composeTestRule.waitUntil(20_000) {
            runCatching {
                composeTestRule.onAllNodesWithTag(tag, useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .isEmpty()
            }.getOrDefault(false)
        }
    }
}
