package com.slukhayka.audiobooks.ui

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasTestTag
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.source.GlobalSearchResult
import com.slukhayka.audiobooks.data.source.GlobalSearchSource
import com.slukhayka.audiobooks.ui.screens.DiscoveryCollectionBook
import com.slukhayka.audiobooks.ui.screens.DiscoveryCollectionEdition
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.data.collections.PublishedCollection
import com.slukhayka.audiobooks.data.collections.PublishedCollectionItem
import com.slukhayka.audiobooks.ui.screens.collections.PublicCollectionContent
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Spec-51 (#692) — reading someone else's collection is read-only.
 *
 * spec-46 T14 (колекційний зріз): the count line is a resource now, so the
 * locale is explicit instead of inherited from the host.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, qualifiers = "uk-rUA", sdk = [36])
class PublicCollectionContentTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val collection = PublishedCollection(
        authorId = "a".repeat(64),
        collectionId = "c1",
        pseudonym = "Слухач",
        title = "Магія",
        description = "про зорі",
        bookIds = listOf("a", "b", "c"),
        publishedAt = 1L
    )

    private fun scrollToTag(tag: String): androidx.compose.ui.test.SemanticsNodeInteraction {
        composeTestRule.onNodeWithTag("discovery_collection_list").performScrollToNode(hasTestTag(tag))
        return composeTestRule.onNodeWithTag(tag).performScrollTo()
    }

    private fun setContent(
        available: Boolean,
        onSave: () -> Unit = {},
        isOwn: Boolean = false,
        myStars: Int? = null,
        onVote: (Int) -> Unit = {},
        onReport: (() -> Unit)? = null,
        onDelete: (() -> Unit)? = null,
        published: PublishedCollection = collection
    ) {
        composeTestRule.setContent {
            AudiobookTheme(darkTheme = true) {
                PublicCollectionContent(
                    collection = published,
                    originalAvailableLocally = available,
                    onSaveForYou = onSave,
                    myStars = myStars,
                    isOwn = isOwn,
                    onVote = onVote,
                    onReport = onReport,
                    onDelete = onDelete
                )
            }
        }
    }

    @Test
    fun `the reader sees the title, the curator pseudonym and the real count`() {
        setContent(available = true)

        composeTestRule.onNodeWithTag("public_collection_title").assertIsDisplayed()
        composeTestRule.onNodeWithText("Магія").assertIsDisplayed()
        composeTestRule.onNodeWithText("добірка слухача Слухач").assertIsDisplayed()
        // UK few: «Книги у добірці: 3» — the noun inflects, so it is a plural.
        composeTestRule
            .onNodeWithText(
                context.resources.getQuantityString(R.plurals.collection_book_count, 3, 3)
            )
            .assertIsDisplayed()
    }

    @Test
    fun `the raw author id is never shown to the reader`() {
        setContent(available = true)
        // The hash may exist in the model, but it must not be on screen.
        composeTestRule.onNodeWithText("a".repeat(64)).assertDoesNotExist()
    }

    @Test
    fun `saving is offered but gated when the original is not local`() {
        setContent(available = false)
        scrollToTag("save_collection_for_you")
            .assertIsDisplayed()
            .assertIsNotEnabled()
    }

    @Test
    fun `saving works when the original is local`() {
        var saved = 0
        setContent(available = true, onSave = { saved++ })
        scrollToTag("save_collection_for_you")
            .assertIsEnabled()
            .performClick()
        assertEquals(1, saved)
    }
    @Test
    fun `a collection without votes shows the honest empty line and no stars`() {
        setContent(available = true)

        scrollToTag("public_collection_no_ratings").assertIsDisplayed()
        composeTestRule.onNodeWithTag("public_collection_average").assertDoesNotExist()
    }

    @Test
    fun `the real average and its vote count are shown once people vote`() {
        composeTestRule.setContent {
            AudiobookTheme(darkTheme = true) {
                PublicCollectionContent(
                    collection = collection.copy(ratingSum = 9, ratingCount = 2),
                    originalAvailableLocally = true,
                    onSaveForYou = {}
                )
            }
        }

        scrollToTag("public_collection_average").assertIsDisplayed()
        composeTestRule.onNodeWithText("4.5 · 2 оцінки").assertIsDisplayed()
        composeTestRule.onNodeWithTag("public_collection_no_ratings").assertDoesNotExist()
    }

    @Test
    fun `the composition renders the curator's order with reasons and honest unknowns`() {
        setContent(
            available = true,
            published = collection.copy(
                items = listOf(
                    com.slukhayka.audiobooks.data.collections.PublishedCollectionItem(
                        "book-a", "Магія природи", "Автор", null, "бо атмосферно"
                    ),
                    com.slukhayka.audiobooks.data.collections.PublishedCollectionItem(
                        "book-b", "", "", null, "бо друге"
                    ),
                    com.slukhayka.audiobooks.data.collections.PublishedCollectionItem(
                        "book-c", "Третя", "Автор", "https://c/3.jpg", ""
                    )
                )
            )
        )

        composeTestRule.onNodeWithText("Магія природи").assertIsDisplayed()
        composeTestRule.onNodeWithText("бо атмосферно").assertIsDisplayed()
        composeTestRule.onNodeWithText("Книга поза локальною бібліотекою").assertIsDisplayed()
        composeTestRule.onNodeWithText("бо друге").assertIsDisplayed()
        // #692 — a real cover snapshot draws; a missing one draws nothing.
        scrollToTag("public_collection_item_2").assertIsDisplayed()
        composeTestRule.onNodeWithTag("public_collection_item_cover_2").assertExists()
        composeTestRule.onNodeWithTag("public_collection_item_cover_0").assertDoesNotExist()
    }

    @Test
    fun `a reader gets the report action and it fires`() {
        var reported = 0
        setContent(available = true, onReport = { reported++ })

        scrollToTag("public_collection_report").assertIsDisplayed().performClick()

        assertEquals(1, reported)
    }

    @Test
    fun `the author never sees the report action`() {
        setContent(available = true, isOwn = true, onReport = {})
        composeTestRule.onNodeWithTag("public_collection_report").assertDoesNotExist()
    }

    @Test
    fun `the author of a hidden collection sees the state and only delete`() {
        var deleted = 0
        setContent(
            available = true,
            isOwn = true,
            onDelete = { deleted++ },
            published = collection.copy(hidden = true, reportCount = 3)
        )

        scrollToTag("public_collection_hidden_notice").assertIsDisplayed()
        composeTestRule.onNodeWithTag("save_collection_for_you").assertDoesNotExist()
        scrollToTag("public_collection_delete").assertIsDisplayed().performClick()
        assertEquals(1, deleted)
    }

    @Test
    fun `the author never sees the self-rating control`() {
        setContent(available = true, isOwn = true)

        composeTestRule.onNodeWithTag("public_collection_your_rating").assertDoesNotExist()
        composeTestRule.onNodeWithTag("rating_star_1").assertDoesNotExist()
    }

    @Test
    fun `a reader can rate the collection and the choice is reported`() {
        var voted = 0
        setContent(available = true, isOwn = false, onVote = { voted = it })

        scrollToTag("rating_star_4").performClick()

        assertEquals(4, voted)
    }

    @Test
    fun `a 50-book collection scrolls to its last book and the save action`() {
        val items = (0 until 50).map { index ->
            PublishedCollectionItem(
                bookId = "book-$index",
                title = "Книга $index",
                author = "Автор",
                coverUrl = null,
                reason = ""
            )
        }
        composeTestRule.setContent {
            AudiobookTheme(darkTheme = true) {
                Box(Modifier.height(320.dp)) {
                    PublicCollectionContent(
                        collection = collection.copy(
                            bookIds = items.map { it.bookId },
                            items = items
                        ),
                        originalAvailableLocally = true,
                        onSaveForYou = {}
                    )
                }
            }
        }

        scrollToTag("public_collection_count")
            .assertIsDisplayed()
        scrollToTag("public_collection_item_49")
            .assertIsDisplayed()
        scrollToTag("public_collection_no_ratings")
            .assertIsDisplayed()
        scrollToTag("save_collection_for_you")
            .assertIsDisplayed()
    }

    @Test
    fun `a 50-book collection at 200 percent font scrolls to the last book and save action`() {
        val items = (0 until 50).map { index ->
            PublishedCollectionItem(
                bookId = "book-$index",
                title = "Книга $index",
                author = "Автор",
                coverUrl = null,
                reason = ""
            )
        }
        composeTestRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = 2f)
            ) {
                AudiobookTheme(darkTheme = true) {
                    Box(Modifier.height(320.dp)) {
                        PublicCollectionContent(
                            collection = collection.copy(
                                bookIds = items.map { it.bookId },
                                items = items
                            ),
                            originalAvailableLocally = true,
                            onSaveForYou = {}
                        )
                    }
                }
            }
        }

        scrollToTag("public_collection_item_49")
            .assertIsDisplayed()
        scrollToTag("save_collection_for_you")
            .assertIsDisplayed()
    }
    @Test fun `public full collection searches metadata filters correlated editions and opens the actual member`() {
        var opened: String? = null
        var edition: String? = null
        var selectedResult: GlobalSearchResult? = null
        val city = AudiobookEntity(id = "a", title = "Місто", author = "Валер’ян Підмогильний",
            narrator = "Читач", description = "", coverDrawableRes = 0, genre = "Романи",
            sourceUrl = "https://example.invalid/city")
        val cards = mapOf(
            "a" to DiscoveryCollectionBook(
                GlobalSearchResult(title = "Місто", author = "Валер’ян Підмогильний", narrator = "English voice",
                    language = "en", durationSeconds = 72000L, mergeKey = "місто|підмогильний", catalogWorkId = "work-city",
                    sources = listOf(GlobalSearchSource("soundbooks", "Sound-Books", "https://sound-books.net/fixtures/city"))),
                editions = listOf(DiscoveryCollectionEdition("city-uk", "uk", 3600L, "Читач"),
                    DiscoveryCollectionEdition("city-en", "en", 72000L, "English voice")),
            ),
            "b" to DiscoveryCollectionBook(
                GlobalSearchResult(title = "Місто і люди", author = "Валер’ян Підмогильний",
                    mergeKey = "містоілюди|підмогильний", catalogWorkId = "work-other", language = "uk", durationSeconds = 3600L,
                    sources = listOf(
                        GlobalSearchSource("soundbooks", "Sound-Books", "https://sound-books.net/fixtures/merged", language = "uk"),
                        GlobalSearchSource("sluhayua", "Sluhay UA", "https://sluhay.com.ua/fixtures/merged", language = ""),
                    )),
            ),
        )
        composeTestRule.setContent {
            AudiobookTheme(darkTheme = false) {
                PublicCollectionContent(collection = collection, originalAvailableLocally = true,
                    onSaveForYou = {}, availableBooks = listOf(city), completedWorkKeys = setOf("work-city", "містоілюди|підмогильний"),
                    catalogueBooksById = cards, onSearchAll = {},
                    onOpenMember = { card, selectedEdition ->
                        opened = card.libraryBook?.id
                        edition = selectedEdition
                        selectedResult = card.result
                    })
            }
        }
        scrollToTag("save_collection_for_you").assertIsDisplayed()
        composeTestRule.onNodeWithTag("discovery_collection_search").performTextInput("місто підмогильний")
        composeTestRule.onNodeWithTag("discovery_collection_filters").performClick()
        composeTestRule.onNodeWithTag("collection_filter_language_uk").performClick()
        composeTestRule.onNodeWithTag("collection_filter_duration_under_5h").performClick()
        composeTestRule.onNodeWithTag("collection_filter_done").performClick()
        composeTestRule.onNodeWithText("Показано 1 із 3").assertIsDisplayed()
        composeTestRule.onNodeWithText("Місто").assertIsDisplayed()
        composeTestRule.onNodeWithText("Прослухано").assertIsDisplayed()
        composeTestRule.onNodeWithTag("public_collection_item_1").assertDoesNotExist()
        composeTestRule.onNodeWithTag("discovery_collection_include_unknown").performClick()
        composeTestRule.onNodeWithTag("discovery_collection_list")
            .performScrollToNode(hasTestTag("public_collection_item_1"))
        composeTestRule.onNodeWithText("Місто і люди").assertIsDisplayed()
        composeTestRule.onNodeWithTag("public_collection_item_1")
            .assert(androidx.compose.ui.test.hasText("Прослухано").not())
        composeTestRule.onNodeWithTag("discovery_collection_list")
            .performScrollToNode(hasTestTag("public_collection_item_0"))
        composeTestRule.onNodeWithTag("public_collection_item_0").performClick()
        assertEquals("a", opened)
        assertEquals("city-uk", edition)
        assertEquals("Читач", selectedResult?.narrator)
        assertEquals(listOf("Читач"), selectedResult?.narrators)
        assertEquals("uk", selectedResult?.language)
        assertEquals(3600L, selectedResult?.durationSeconds)
        assertEquals("work-city", selectedResult?.catalogWorkId)
    }

    @Test fun `public member journey restores collection query on back from book`() {
        val city = AudiobookEntity(id = "a", title = "Місто", author = "Автор", narrator = "",
            description = "", coverDrawableRes = 0, genre = "", sourceUrl = "https://example.invalid/city").also { it.workId = "local-city-work" }
        composeTestRule.setContent {
            AudiobookTheme(darkTheme = false) {
                var selectedMember by rememberSaveable { mutableStateOf<String?>(null) }
                val holder = rememberSaveableStateHolder()
                if (selectedMember == null) holder.SaveableStateProvider("collection_page") {
                    PublicCollectionContent(collection = collection, originalAvailableLocally = true,
                        onSaveForYou = {}, availableBooks = listOf(city), completedWorkKeys = setOf("local-city-work"), onSearchAll = {},
                        onOpenMember = { card, _ -> selectedMember = card.key })
                } else {
                    TextButton(onClick = { selectedMember = null }) { Text("Назад до добірки") }
                }
            }
        }
        composeTestRule.onNodeWithTag("discovery_collection_search").performTextInput("місто")
        composeTestRule.onNodeWithTag("discovery_collection_list")
            .performScrollToNode(hasTestTag("public_collection_item_0"))
        composeTestRule.onNodeWithText("Прослухано").assertIsDisplayed()
        composeTestRule.onNodeWithTag("public_collection_item_0").performClick()
        composeTestRule.onNodeWithText("Назад до добірки").performClick()
        composeTestRule.onNodeWithTag("discovery_collection_search").assertTextContains("місто")
        composeTestRule.onNodeWithText("Місто").assertIsDisplayed()
        composeTestRule.onNodeWithTag("public_collection_item_1").assertDoesNotExist()
    }

}
