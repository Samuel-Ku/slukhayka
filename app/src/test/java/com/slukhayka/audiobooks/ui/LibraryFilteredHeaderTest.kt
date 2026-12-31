package com.slukhayka.audiobooks.ui

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.App
import com.slukhayka.audiobooks.AudiobookApp
import com.slukhayka.audiobooks.data.EditionId
import com.slukhayka.audiobooks.data.collective.PrefsColdStartSeedFlag
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.ChapterEntity
import com.slukhayka.audiobooks.data.db.PlaybackProgressEntity
import com.slukhayka.audiobooks.data.db.WorkEntity
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * #1890 — the Медіатека header summarises the SAME Work cards the list/grid
 * draw. Under a status filter it must count only the shown Works and sum the
 * selected primary narration, not the whole unfiltered library.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "uk-rUA-w411dp-h891dp-420dpi", sdk = [36])
class LibraryFilteredHeaderTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val app: App = ApplicationProvider.getApplicationContext()

    private fun book(id: String, title: String, narrator: String, duration: Long) = AudiobookEntity(
        id = id,
        title = title,
        author = "Тарас Шевченко",
        narrator = narrator,
        description = "",
        coverDrawableRes = 0,
        genre = "",
        sourceUrl = "https://fixtures.4read.org/$id.html",
        totalDurationSeconds = duration,
        totalChapters = 1
    )

    private val firstNarration = book("narr-a", "Кобзар", "Іван", 3_600L)
    private val secondNarration = book("narr-b", "Кобзар", "Петро", 7_200L)
    private val newWork = book("new-c", "Інший твір", "Оксана", 10_800L)

    @Before
    fun seedLibrary() {
        PrefsColdStartSeedFlag(app).markDone()
        runBlocking(Dispatchers.IO) {
            val database = AudiobookDatabase.getDatabase(app)
            database.clearAllTables()
            val dao = database.audiobookDao()
            dao.insertAudiobooks(listOf(firstNarration, secondNarration, newWork))
            dao.insertChapters(
                listOf(
                    ChapterEntity("${firstNarration.id}-ch0", firstNarration.id, 0, "Розділ 1", 3_600L),
                    ChapterEntity("${secondNarration.id}-ch0", secondNarration.id, 0, "Розділ 1", 7_200L),
                    ChapterEntity("${newWork.id}-ch0", newWork.id, 0, "Розділ 1", 10_800L)
                )
            )
            dao.upsertWork(
                WorkEntity(
                    id = "work-kobzar",
                    mergeKey = "work-kobzar",
                    title = firstNarration.title,
                    author = firstNarration.author,
                    addedAt = 1L
                )
            )
            dao.upsertLibraryEntry(firstNarration.id, "work-kobzar", false, 1L, 0f)
            dao.upsertLibraryEntry(secondNarration.id, "work-kobzar", false, 1L, 0f)
            dao.upsertLibraryEntry(newWork.id, newWork.id, false, 2L, 0f)
            dao.savePlaybackProgress(
                PlaybackProgressEntity(
                    editionId = EditionId.forBook("work-kobzar", firstNarration.id, firstNarration.narrator),
                    bookId = firstNarration.id,
                    currentPositionSeconds = 3_000L,
                    lastListenedAt = 2L
                )
            )
            dao.savePlaybackProgress(
                PlaybackProgressEntity(
                    editionId = EditionId.forBook("work-kobzar", secondNarration.id, secondNarration.narrator),
                    bookId = secondNarration.id,
                    currentPositionSeconds = 3_600L,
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
    fun filteredHeaderTotalsFollowShownWorkCardsInListAndGrid() {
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
        awaitTag("library_book_item_${firstNarration.id}")

        // ALL: two Works (both narrations share one card), primary narration A.
        assertHeader("2 книги · 4 год")
        assertCards(shown = setOf(firstNarration.id, newWork.id), hidden = setOf(secondNarration.id))
        toggleLayoutAndAssert(
            expectedHeader = "2 книги · 4 год",
            shown = setOf(firstNarration.id, newWork.id),
            hidden = setOf(secondNarration.id)
        )

        // LISTENING: only the Work with two narrations remains, still one card.
        composeTestRule.onNodeWithTag("library_status_listening").performClick()
        awaitTag("library_results_summary")
        awaitGone("library_book_item_${newWork.id}")
        assertHeader("1 книга · 1 год")
        assertCards(shown = setOf(firstNarration.id), hidden = setOf(secondNarration.id, newWork.id))
        composeTestRule.onNodeWithTag("library_results_summary")
            .assertTextEquals("Слухаю · 1 книжка")
        toggleLayoutAndAssert(
            expectedHeader = "1 книга · 1 год",
            shown = setOf(firstNarration.id),
            hidden = setOf(secondNarration.id, newWork.id)
        )
        composeTestRule.onNodeWithTag("library_results_summary")
            .assertTextEquals("Слухаю · 1 книжка")
    }

    private fun toggleLayoutAndAssert(
        expectedHeader: String,
        shown: Set<String>,
        hidden: Set<String>
    ) {
        val primary = firstNarration.id
        val listTag = "library_row_progress_$primary"
        val tileTag = "library_tile_progress_$primary"
        val showingList = hasTag(listTag)
        assertTrue(
            "the primary narration is drawn in one of the two layouts",
            showingList || hasTag(tileTag)
        )
        composeTestRule.onNodeWithTag("library_toggle_layout").performClick()
        if (showingList) {
            awaitTag(tileTag)
            awaitGone(listTag)
        } else {
            awaitTag(listTag)
            awaitGone(tileTag)
        }
        assertHeader(expectedHeader)
        assertCards(shown, hidden)
    }

    private fun assertHeader(text: String) {
        composeTestRule.onNodeWithTag("tab_header_subtitle", useUnmergedTree = true)
            .assertTextEquals(text)
    }

    private fun assertCards(shown: Set<String>, hidden: Set<String>) {
        shown.forEach { awaitTag("library_book_item_$it") }
        hidden.forEach { awaitGone("library_book_item_$it") }
    }

    private fun hasTag(tag: String): Boolean = runCatching {
        composeTestRule.onAllNodesWithTag(tag, useUnmergedTree = true)
            .fetchSemanticsNodes()
            .isNotEmpty()
    }.getOrDefault(false)

    private fun awaitTag(tag: String) {
        composeTestRule.waitUntil(20_000) { hasTag(tag) }
    }

    private fun awaitGone(tag: String) {
        composeTestRule.waitUntil(20_000) { !hasTag(tag) }
    }
}
