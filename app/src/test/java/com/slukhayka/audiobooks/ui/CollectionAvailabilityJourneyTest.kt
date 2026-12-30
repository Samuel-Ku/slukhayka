package com.slukhayka.audiobooks.ui

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.data.collections.ListenerCollection
import com.slukhayka.audiobooks.data.collections.ListenerCollectionItem
import com.slukhayka.audiobooks.data.collections.PublishedCollection
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.SourceEntity
import com.slukhayka.audiobooks.data.source.GlobalSearchResult
import com.slukhayka.audiobooks.ui.catalog.CatalogCardAction
import com.slukhayka.audiobooks.ui.catalog.CatalogCardActionState
import com.slukhayka.audiobooks.ui.catalog.CatalogCardTarget
import com.slukhayka.audiobooks.ui.screens.DiscoveryCollectionBook
import com.slukhayka.audiobooks.ui.screens.DiscoveryCollectionEdition
import com.slukhayka.audiobooks.ui.screens.DiscoveryCollectionScreen
import com.slukhayka.audiobooks.ui.screens.collections.CollectionDetailContent
import com.slukhayka.audiobooks.ui.screens.collections.PublicCollectionContent
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, qualifiers = "uk-rUA-w1200dp-h1000dp", sdk = [36])
class CollectionAvailabilityJourneyTest {
    @get:Rule val rule = createComposeRule()

    @Test fun `all collection types show known offline state and only observed browser recovery`() {
        val cached = AudiobookEntity(id = "a", title = "Місто", author = "Автор", narrator = "",
            description = "", coverDrawableRes = 0, genre = "", sourceUrl = "", isDownloaded = true, totalDurationSeconds = 3600L).also { it.language = "uk" }
        val result = GlobalSearchResult(title = cached.title, author = cached.author, mergeKey = "cached", sources = emptyList())
        val unknown = GlobalSearchResult(title = "Інша книга", author = "Автор", mergeKey = "unknown", sources = emptyList())
        var openedBrowser = 0
        rule.setContent {
            AudiobookTheme(darkTheme = false) {
                Row(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f).testTag("availability_catalogue")) {
                        DiscoveryCollectionScreen(title = "Каталожна добірка",
                            books = listOf(DiscoveryCollectionBook(result, libraryBook = cached, editions = listOf(
                                DiscoveryCollectionEdition("cached-uk", "uk", 3600L),
                                DiscoveryCollectionEdition("online-en", "en", 3600L))), DiscoveryCollectionBook(unknown)),
                            onBackClick = {}, onBookClick = {}, onSearchAll = {},
                            actionState = CatalogCardActionState.BrowserRequired(
                                CatalogCardTarget(workId = unknown.key, title = unknown.title), CatalogCardAction.OPEN,
                                SourceEntity(id = "browser", bookId = "unknown", editionId = "browser-edition",
                                    type = "sluhay", url = "https://sluhay.com/fixture", streamOnly = true)),
                            onOpenBrowser = { openedBrowser++ })
                    }
                    Box(Modifier.weight(1f)) {
                        PublicCollectionContent(collection = PublishedCollection(authorId = "a".repeat(64), collectionId = "public",
                            pseudonym = "Слухач", title = "Публічна добірка", description = "", bookIds = listOf("a", "b"), publishedAt = 1L),
                            originalAvailableLocally = false, onSaveForYou = {}, availableBooks = listOf(cached))
                    }
                    Box(Modifier.weight(1f)) {
                        CollectionDetailContent(collection = ListenerCollection(id = "own", title = "Моя добірка", description = "", createdAt = 1L,
                            items = listOf(ListenerCollectionItem("a", "", 1L), ListenerCollectionItem("b", "", 2L))),
                            onRemoveBook = {}, onDelete = {}, booksById = mapOf("a" to cached))
                    }
                }
            }
        }
        val context = ApplicationProvider.getApplicationContext<Context>()
        rule.onAllNodesWithText(context.getString(R.string.a11y_available_offline)).assertCountEquals(3)
        rule.onAllNodesWithText(context.getString(R.string.catalog_card_browser_required)).assertCountEquals(1)
        rule.onNodeWithTag("catalog_card_open_browser_unknown").performClick()
        assertEquals(1, openedBrowser)
        rule.onNode(hasTestTag("discovery_collection_filters") and
            hasAnyAncestor(hasTestTag("availability_catalogue"))).performClick()
        rule.onNodeWithTag("collection_filter_language_en").performClick()
        rule.onNodeWithTag("collection_filter_duration_under_5h").performClick()
        rule.onNodeWithTag("collection_filter_done").performClick()
        // The cached UK rendition cannot label the filtered English rendition offline.
        rule.onAllNodesWithText(context.getString(R.string.a11y_available_offline)).assertCountEquals(2)
    }
}
