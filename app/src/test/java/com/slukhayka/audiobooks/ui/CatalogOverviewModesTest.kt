package com.slukhayka.audiobooks.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithText
import com.slukhayka.audiobooks.ui.screens.WorkFeedFilters
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "uk-rUA-w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CatalogOverviewModesTest {
    @get:Rule val compose = createComposeRule()
    @Test fun recentlyAddedOrderingDoesNotPretendBooksAreNewReleases() {
        compose.setContent {
            AudiobookTheme {
                WorkFeedFilters(selectedGenreIds = emptySet(), sortByTitle = false,
                    genres = emptyList(), onGenresChange = {}, onSortChange = {})
            }
        }
        compose.onNodeWithTag("feed_sort").performClick()
        compose.onNodeWithText("Нещодавно додані").assertExists()
    }
}
