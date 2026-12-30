package com.slukhayka.audiobooks.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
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
@Config(application = android.app.Application::class, sdk = [36], qualifiers = "uk-rUA-w411dp-h891dp")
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
    @Test fun listenerCanReachTheWholeCatalogWithoutScrollingShelves() {
        compose.setContent {
            var catalog by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
            AudiobookTheme {
                com.slukhayka.audiobooks.ui.screens.CatalogOverviewModeBar(catalog, 12500, { catalog = it })
                if (catalog) androidx.compose.material3.Text("Каталог відкрито")
            }
        }
        compose.onNodeWithText("Усі книжки · 12500").assertExists()
        compose.onNodeWithTag("overview_mode_catalog").performClick()
        compose.onNodeWithText("Каталог відкрито").assertExists()
    }

}
