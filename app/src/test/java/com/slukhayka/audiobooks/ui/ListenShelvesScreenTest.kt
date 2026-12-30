package com.slukhayka.audiobooks.ui

import android.app.Application
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.testing.TestDataFactory
import com.slukhayka.audiobooks.ui.library.LibraryBook
import com.slukhayka.audiobooks.ui.library.ListenPrefsStore
import com.slukhayka.audiobooks.ui.library.ListenShelvesModule
import com.slukhayka.audiobooks.ui.library.ResourceListenCopy
import com.slukhayka.audiobooks.ui.library.buildLibraryBooks
import com.slukhayka.audiobooks.ui.screens.ListenScreen
import com.slukhayka.audiobooks.ui.theme.PaperInkTheme
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [36], qualifiers = "w411dp-h891dp")
class ListenShelvesScreenTest {
    @get:Rule val compose = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val books = MutableSharedFlow<List<LibraryBook>>(replay = 1)
    private val book = TestDataFactory.dataBooks().first().copy(isDownloaded = true, totalDurationSeconds = 3600L).apply {
        isFavorite = false
        createdAt = TestDataFactory.FIXED_CLOCK_MS
    }
    private val now = book.createdAt + 30L * 24 * 3600 * 1000
    private val heroIds = mutableListOf<String?>()
    private var browseClicks = 0

    private fun showScreen(
        playingBookId: String? = null,
        onPlay: (String) -> Unit = {},
        onPause: () -> Unit = {},
    ) {
        compose.setContent {
            val scope = rememberCoroutineScope()
            val shelves = remember(scope) {
                ListenShelvesModule(
                    scope = scope,
                    composedBooks = books,
                    nextInSeries = flowOf(null),
                    finishedWorkIds = flowOf(emptySet()),
                    prefs = ListenPrefsStore(app),
                    copyForApp = { ResourceListenCopy.forApp(app) },
                    now = { now },
                )
            }
            PaperInkTheme(darkTheme = true) {
                ListenScreen(
                    shelves = shelves,
                    onHeroChanged = { heroIds.add(it?.id) },
                    onBookClick = {},
                    playingBookId = playingBookId,
                    onHeroPause = { onPause() },
                    onPlayClick = { onPlay(it.id) },
                    onBrowseClick = { browseClicks++ },
                    onImportClick = {},
                    onDismissBook = shelves::dismissBook,
                )
            }
        }
    }

    private fun publish(library: List<LibraryBook>) = compose.runOnIdle { check(books.tryEmit(library)) }
    private fun click(tag: String) = compose.onNodeWithTag(tag).performClick()
    private fun openSheet() = click("listen_manage_shelves")
    private fun closeSheet() = compose.onNodeWithContentDescription(app.getString(R.string.a11y_listen_shelves_close)).performClick()

    @Test
    fun `shelf controls change the rendered winner while both raw rows remain manageable`() {
        showScreen()
        publish(buildLibraryBooks(listOf(book), emptyList(), emptyMap()))

        fun assertWinner(visible: String, absent: String) {
            compose.onNodeWithTag("listen_block_heading_$visible").assertIsDisplayed()
            compose.onNodeWithTag("listen_block_heading_$absent").assertDoesNotExist()
            compose.onNodeWithTag("compact_book_${book.id}", useUnmergedTree = true).assertIsDisplayed()
        }
        assertWinner("TRAVEL", "SHORT")
        openSheet()
        compose.onNodeWithTag("listen_shelf_row_TRAVEL").assertIsDisplayed()
        compose.onNodeWithTag("listen_shelf_row_SHORT").assertIsDisplayed()
        click("listen_shelf_toggle_TRAVEL")
        closeSheet()
        assertWinner("SHORT", "TRAVEL")

        openSheet()
        click("listen_shelves_restore_all")
        closeSheet()
        assertWinner("TRAVEL", "SHORT")
        openSheet()
        click("listen_shelf_up_SHORT")
        closeSheet()
        assertWinner("SHORT", "TRAVEL")

        openSheet()
        click("listen_shelf_toggle_SHORT")
        click("listen_shelf_toggle_TRAVEL")
        closeSheet()
        compose.onNodeWithText(app.getString(R.string.listen_all_shelves_hidden_title)).assertIsDisplayed()
        compose.onNodeWithTag("compact_book_${book.id}", useUnmergedTree = true).assertDoesNotExist()
        openSheet()
        click("listen_shelves_restore_all")
        closeSheet()
        assertWinner("SHORT", "TRAVEL")
    }

    @Test
    fun `hero stays first while ordinary shelves can still swap both ways`() {
        showScreen()
        val progress = TestDataFactory.seedPlaybackProgress(listOf(book)).single().copy(lastListenedAt = now)
        publish(listOf(LibraryBook(book, progress, cumulativePositionSeconds = 30L, totalDurationSeconds = 3600L)))
        openSheet()
        compose.onNodeWithTag("listen_shelf_up_HERO").assertIsNotEnabled()
        compose.onNodeWithTag("listen_shelf_down_SHORT").assertIsNotEnabled()
        compose.onNodeWithTag("listen_shelf_down_HERO").assertIsNotEnabled()
        compose.onNodeWithTag("listen_shelf_up_TRAVEL").assertIsNotEnabled()
        click("listen_shelf_down_TRAVEL")
        compose.onNodeWithTag("listen_shelf_up_SHORT").assertIsNotEnabled()
        click("listen_shelf_up_TRAVEL")
        compose.onNodeWithTag("listen_shelf_up_TRAVEL").assertIsNotEnabled()
        closeSheet()
        compose.onNodeWithTag("listen_hero_panel", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun `playing another book keeps resume on the hero`() {
        var resumed: String? = null
        var pauses = 0
        showScreen(playingBookId = "other-${book.id}", onPlay = { resumed = it }, onPause = { pauses++ })
        val progress = TestDataFactory.seedPlaybackProgress(listOf(book)).single().copy(lastListenedAt = now)
        publish(listOf(LibraryBook(book, progress, cumulativePositionSeconds = 30L, totalDurationSeconds = 3600L)))
        compose.onNodeWithTag("hero_play")
            .assertContentDescriptionEquals(app.getString(R.string.a11y_resume_work, book.title))
            .performClick()
        compose.runOnIdle {
            assertEquals(book.id, resumed)
            assertEquals(0, pauses)
        }
    }

    @Test
    fun `no matching shelf is an honest state with a browse action`() {
        showScreen()
        val ineligible = book.copy(
            isDownloaded = false,
            totalDurationSeconds = 4L * 3600,
        ).apply {
            isFavorite = false
            createdAt = now - 40L * 24 * 3600 * 1000
        }
        publish(buildLibraryBooks(listOf(ineligible), emptyList(), emptyMap()))

        compose.onNodeWithText(app.getString(R.string.listen_no_matching_shelves_title))
            .assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.listen_no_matching_shelves_body))
            .assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.listen_all_shelves_hidden_title))
            .assertDoesNotExist()
        compose.onNodeWithTag("listen_manage_shelves").assertIsDisplayed()
        // #1858 / AC-5: the management sheet stays reachable, and with nothing
        // hidden and no shelf composed it offers no restore-all — there is
        // nothing to restore.
        openSheet()
        compose.onNodeWithTag("listen_shelves_sheet_heading").assertIsDisplayed()
        compose.onNodeWithTag("listen_shelves_restore_all").assertDoesNotExist()
        closeSheet()
        compose.onNodeWithTag("listen_no_matching_shelves_action").performClick()
        compose.runOnIdle { assertEquals(1, browseClicks) }
    }

    @Test
    fun `hidden shelves that no longer compose are no matching shelves, not all hidden`() {
        showScreen()
        publish(buildLibraryBooks(listOf(book), emptyList(), emptyMap()))

        // Hide every shelf the library composes: the all-hidden message is true.
        openSheet()
        click("listen_shelf_toggle_TRAVEL")
        click("listen_shelf_toggle_SHORT")
        closeSheet()
        compose.onNodeWithText(app.getString(R.string.listen_all_shelves_hidden_title))
            .assertIsDisplayed()

        // The library changes so nothing composes any more; the hidden ids
        // persist in prefs, but the sheet has no composed row to restore.
        val ineligible = book.copy(
            isDownloaded = false,
            totalDurationSeconds = 4L * 3600,
        ).apply {
            isFavorite = false
            createdAt = now - 40L * 24 * 3600 * 1000
        }
        publish(buildLibraryBooks(listOf(ineligible), emptyList(), emptyMap()))

        compose.onNodeWithText(app.getString(R.string.listen_no_matching_shelves_title))
            .assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.listen_all_shelves_hidden_title))
            .assertDoesNotExist()
        compose.onNodeWithTag("listen_manage_shelves").assertIsDisplayed()
        openSheet()
        compose.onNodeWithTag("listen_shelves_sheet_heading").assertIsDisplayed()
        compose.onNodeWithTag("listen_shelf_row_TRAVEL").assertDoesNotExist()
        // #1858 / AC-5: the stale hidden ids have no composed row to restore,
        // so the sheet must not offer a restore-all that restores nothing the
        // listener can see — the sheet shows only true facts.
        compose.onNodeWithTag("listen_shelves_restore_all").assertDoesNotExist()
        closeSheet()
    }

    @Test
    fun `series lookup follows the raw hero id across progress and visibility changes`() {
        showScreen()
        fun assertLookups(vararg ids: String?) = compose.runOnIdle { assertEquals(ids.toList(), heroIds) }
        assertLookups(null)
        val progress = TestDataFactory.seedPlaybackProgress(listOf(book)).single().copy(lastListenedAt = now)
        val hero = LibraryBook(book, progress, cumulativePositionSeconds = 30L, totalDurationSeconds = 3600L)
        publish(listOf(hero))
        compose.onNodeWithTag("listen_hero_panel", useUnmergedTree = true).assertIsDisplayed()
        assertLookups(null, book.id)

        openSheet()
        click("listen_shelf_toggle_HERO")
        closeSheet()
        compose.onNodeWithTag("listen_hero_panel", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("compact_book_${book.id}", useUnmergedTree = true).assertIsDisplayed()
        publish(listOf(hero.copy(cumulativePositionSeconds = 60L)))
        assertLookups(null, book.id)

        publish(emptyList())
        compose.onNodeWithText(app.getString(R.string.listen_empty_title)).assertIsDisplayed()
        assertLookups(null, book.id, null)
    }
}
