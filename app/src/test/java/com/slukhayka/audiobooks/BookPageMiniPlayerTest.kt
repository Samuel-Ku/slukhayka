package com.slukhayka.audiobooks

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertDoesNotExist
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.lifecycle.ViewModelProvider
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.ui.MainViewModel
import com.slukhayka.audiobooks.ui.SelectedTab
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** #1857 — the mini player never rides the book page, whichever tab opened it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = App::class, qualifiers = "w411dp-h891dp")
class BookPageMiniPlayerTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun `a book page hides the mini player and leaving it restores the bar`() {
        val app = App.instance
        app.firstLanguageChoice.keepAll()
        app.crashReporting.denyTriggeringReport()
        val vm = compose.runOnIdle { ViewModelProvider(compose.activity)[MainViewModel::class.java] }
        val book = AudiobookEntity(
            id = "book-page-mini-player",
            title = "Book page",
            author = "Author",
            narrator = "Narrator",
            description = "",
            coverDrawableRes = 0,
            genre = "",
            sourceUrl = "",
            totalDurationSeconds = 60L,
            totalChapters = 1,
        )

        compose.runOnIdle {
            vm.selectTab(SelectedTab.LIBRARY)
            app.playerManager.mirrorCastState { it.copy(currentBook = book) }
            vm.selectBook(book.id)
        }
        compose.waitForIdle()
        compose.onNodeWithTag("mini_player_bar", useUnmergedTree = true).assertDoesNotExist()

        compose.runOnIdle { vm.selectBook(null) }
        compose.waitForIdle()
        compose.onNodeWithTag("mini_player_bar", useUnmergedTree = true).assertIsDisplayed()
    }
}
