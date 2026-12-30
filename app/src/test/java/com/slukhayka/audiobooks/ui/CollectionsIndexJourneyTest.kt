package com.slukhayka.audiobooks.ui

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.data.collections.CollectionMatcher
import com.slukhayka.audiobooks.data.source.GlobalSearchResult
import com.slukhayka.audiobooks.ui.screens.CollectionsIndexContent
import com.slukhayka.audiobooks.ui.screens.DiscoveryCollectionBook
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, qualifiers = "uk-rUA-w1000dp-h800dp", sdk = [36])
class CollectionsIndexJourneyTest {
    @get:Rule val rule = createComposeRule()
    @Before @After fun resetHideChoice() {
        ApplicationProvider.getApplicationContext<Context>()
            .getSharedPreferences("catalog_overview", Context.MODE_PRIVATE).edit().remove("hide_finished").commit()
    }
    private fun left(tag: String) = rule.onNode(hasTestTag(tag) and hasAnyAncestor(hasTestTag("left_pane")))
    private fun right(tag: String) = rule.onNode(hasTestTag(tag) and hasAnyAncestor(hasTestTag("right_pane")))

    @Test fun `see all restores full collection search and shared hide updates an active neighbouring pane`() {
        val books = (1..50).map { GlobalSearchResult(title = "Роман $it", author = "Автор",
            mergeKey = "book$it", sources = emptyList()) }
        var opened: String? = null
        rule.setContent {
            AudiobookTheme(darkTheme = false) {
                Row(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f).testTag("left_pane")) {
                        CollectionsIndexContent(
                            collections = listOf(CollectionMatcher.MatchedCollection("classics", "Класика", "", books)),
                            catalogueBooksByKey = mapOf("book50" to DiscoveryCollectionBook(books.last(), completed = true)),
                            onBookClick = { opened = it.key }, onRefreshCatalog = {}, onSearchAll = {},
                            collectionScopeId = "left",
                        )
                    }
                    Box(Modifier.weight(1f).testTag("right_pane")) {
                        CollectionsIndexContent(
                            collections = listOf(CollectionMatcher.MatchedCollection("other", "Сучасне", "", listOf(books.first()))),
                            onBookClick = {}, onRefreshCatalog = {}, onSearchAll = {}, collectionScopeId = "right",
                        )
                    }
                }
            }
        }
        val context = ApplicationProvider.getApplicationContext<Context>()
        rule.onNodeWithText(context.resources.getQuantityString(R.plurals.collection_book_count, 50, 50)).assertIsDisplayed()
        rule.onNodeWithTag("collection_see_all_classics").performClick()
        left("discovery_collection_search").performTextInput("роман 50")
        rule.onNodeWithText("Роман 50").assertIsDisplayed().performClick()
        assertEquals("book50", opened)
        rule.onAllNodes(hasText("Роман 1", substring = false) and hasAnyAncestor(hasTestTag("left_pane"))).assertCountEquals(0)
        val back = ApplicationProvider.getApplicationContext<Context>().getString(R.string.secondary_action_back)
        rule.onNode(hasContentDescription(back) and hasAnyAncestor(hasTestTag("left_pane"))).performClick()
        rule.onNodeWithTag("collection_see_all_classics").performClick()
        left("discovery_collection_search").assertTextContains("роман 50")
        rule.onNodeWithText("Роман 50").assertIsDisplayed()
        rule.onNodeWithTag("collection_see_all_other").performClick()
        right("discovery_collection_filters").performClick()
        rule.onNodeWithTag("collection_filter_hide_completed").performScrollTo().performClick()
        rule.onNodeWithTag("collection_filter_done").performClick()
        rule.onNodeWithText("Роман 50").assertDoesNotExist()
        left("collection_filter_reset").performClick()
        rule.onNodeWithText("Роман 50").assertIsDisplayed()
        left("discovery_collection_search").assertTextContains("роман 50")
    }
}
