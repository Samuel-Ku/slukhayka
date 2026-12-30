package com.slukhayka.audiobooks.ui

import android.content.Context
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.data.db.SourceEntity
import com.slukhayka.audiobooks.data.source.GlobalSearchResult
import com.slukhayka.audiobooks.ui.catalog.*
import com.slukhayka.audiobooks.ui.screens.*
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, qualifiers = "uk-rUA-w600dp-h800dp", sdk = [36])
class DiscoveryCollectionStatusJourneyTest {
    @get:Rule val rule = createComposeRule()
    @Test fun `browser result for English rendition does not label filtered Ukrainian rendition`() {
        val result = GlobalSearchResult(title = "Місто", author = "Автор", mergeKey = "city", sources = emptyList())
        val book = DiscoveryCollectionBook(result, editions = listOf(
            DiscoveryCollectionEdition("city-uk", "uk", 3600L, "Український голос"),
            DiscoveryCollectionEdition("city-en", "en", 7200L, "English voice"),
        ))
        rule.setContent {
            var action by remember { mutableStateOf<CatalogCardActionState>(CatalogCardActionState.Idle) }
            AudiobookTheme(darkTheme = false) {
                DiscoveryCollectionScreen(title = "Добірка", books = listOf(book), onBackClick = {},
                    onBookClick = {}, onSearchAll = {}, actionState = action,
                    onOpenMember = { selected, edition ->
                        action = CatalogCardActionState.BrowserRequired(
                            CatalogCardTarget(workId = selected.result.key, title = selected.result.title,
                                selectedEditionId = edition), CatalogCardAction.OPEN,
                            SourceEntity(id = "browser", bookId = selected.key, editionId = edition.orEmpty(),
                                type = "sluhay", url = "https://sluhay.com/fixture", streamOnly = true))
                    })
            }
        }
        rule.onNodeWithTag("discovery_collection_filters").performClick()
        rule.onNodeWithTag("collection_filter_language_en").performClick()
        rule.onNodeWithTag("collection_filter_duration_under_5h").performClick()
        rule.onNodeWithTag("collection_filter_done").performClick()
        rule.onNodeWithText("Місто").performClick()
        val message = ApplicationProvider.getApplicationContext<Context>().getString(R.string.catalog_card_browser_required)
        rule.onNodeWithText(message).assertIsDisplayed()
        rule.onNodeWithTag("discovery_collection_filters").performClick()
        rule.onNodeWithTag("collection_filter_language_en").performClick()
        rule.onNodeWithTag("collection_filter_language_uk").performClick()
        rule.onNodeWithTag("collection_filter_done").performClick()
        rule.onNodeWithText(message).assertDoesNotExist()
        rule.onNodeWithTag("catalog_card_open_browser_city").assertDoesNotExist()
        rule.onNodeWithText("Український голос · 1:00:00").assertIsDisplayed()
    }
}
