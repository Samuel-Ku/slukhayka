package com.slukhayka.audiobooks.ui

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.slukhayka.audiobooks.data.catalog.CatalogSeries
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.GenreFacetOption
import com.slukhayka.audiobooks.data.entries.LibraryNewArrival
import com.slukhayka.audiobooks.data.recommend.RecommendationEngine
import com.slukhayka.audiobooks.data.source.GlobalSearchResult
import com.slukhayka.audiobooks.data.source.GlobalSearchSource
import com.slukhayka.audiobooks.testing.TestDataFactory
import com.slukhayka.audiobooks.ui.components.AppSectionHeader
import com.slukhayka.audiobooks.ui.components.BookRow
import com.slukhayka.audiobooks.ui.components.CycleCard
import com.slukhayka.audiobooks.ui.components.PosterCard
import com.slukhayka.audiobooks.ui.screens.GlobalSearchStatus
import com.slukhayka.audiobooks.ui.screens.HomeHeader
import com.slukhayka.audiobooks.ui.screens.NewArrivalsRail
import com.slukhayka.audiobooks.ui.screens.RecommendedBookCard
import com.slukhayka.audiobooks.ui.screens.RecommendationDisclosureDialog
import com.slukhayka.audiobooks.ui.screens.WorkFeedFilters
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import com.slukhayka.audiobooks.ui.components.accessibilityModalBackground
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExploreAccessibilityTest {

    @get:Rule
    val compose = createComposeRule()

    private val result = GlobalSearchResult(
        title = "Темна матерія",
        author = "Блейк Крауч",
        mergeKey = "темна матерія|блейк крауч",
        coverImageUrl = null,
        sources = listOf(
            GlobalSearchSource("soundbooks", "Sound-Books", "https://example.invalid/temna")
        )
    )

    /**
     * IA §4 «Огляд» / expressive «Основні екрани»: «Постійно видимий пошук».
     * The field renders with no prior action — the old magnifier toggle that
     * revealed it is gone.
     */
    @Test
    fun searchFieldIsPermanentlyVisibleWithoutAnyRevealingAction() {
        compose.setContent {
            AudiobookTheme(darkTheme = true) {
                HomeHeader(
                    searchQuery = "",
                    onRefresh = {},
                    onSearchQueryChange = {}
                )
            }
        }

        compose.onNodeWithTag("home_search_input")
            .assertTextContains("Пошук книги або автора")
            .assertIsDisplayed()
        compose.onNodeWithTag("home_search_toggle").assertDoesNotExist()
    }

    /** ✕ empties the query; the field itself never leaves the screen. */
    @Test
    fun typedQueryKeepsTheFieldAndClearOnlyEmptiesIt() {
        var query by mutableStateOf("Шевченко")
        compose.setContent {
            AudiobookTheme(darkTheme = true) {
                HomeHeader(
                    searchQuery = query,
                    onRefresh = {},
                    onSearchQueryChange = { query = it }
                )
            }
        }

        compose.onNodeWithTag("home_search_input").assertTextContains("Шевченко")
        compose.onNodeWithTag("home_refresh").assertDoesNotExist()
        compose.onNodeWithContentDescription("Очистити пошук")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(24.dp)
            .performClick()
        compose.onNodeWithTag("home_refresh").assertIsDisplayed()
        compose.onNodeWithTag("home_search_input").assertIsDisplayed()
        compose.onNodeWithTag("home_search_input")
            .assertTextContains("Пошук книги або автора")
    }

    /**
     * ADR-0033 amended 2026-09-18: the system Back clears a typed query first
     * and only then leaves the root; the shared [RootSearchField] owns that
     * handler for both roots.
     */
    @Test
    fun systemBackClearsATypedQueryWithoutLeavingTheField() {
        var query by mutableStateOf("Шевченко")
        val dispatcher = OnBackPressedDispatcher()
        compose.setContent {
            val lifecycleOwner = LocalLifecycleOwner.current
            CompositionLocalProvider(
                LocalOnBackPressedDispatcherOwner provides remember(dispatcher) {
                    object : OnBackPressedDispatcherOwner {
                        override val onBackPressedDispatcher: OnBackPressedDispatcher = dispatcher
                        override val lifecycle: Lifecycle = lifecycleOwner.lifecycle
                    }
                }
            ) {
                AudiobookTheme(darkTheme = true) {
                    HomeHeader(
                        searchQuery = query,
                        onRefresh = {},
                        onSearchQueryChange = { query = it }
                    )
                }
            }
        }

        compose.runOnIdle { dispatcher.onBackPressed() }

        compose.onNodeWithTag("home_search_input").assertIsDisplayed()
        compose.onNodeWithTag("home_search_clear").assertDoesNotExist()
        compose.onNodeWithTag("home_search_input")
            .assertTextContains("Пошук книги або автора")
    }

    @Test
    fun emptyQueryLeavesBackToTheNavigationContract() {
        var query by mutableStateOf("")
        var clears = 0
        val dispatcher = OnBackPressedDispatcher()
        compose.setContent {
            val lifecycleOwner = LocalLifecycleOwner.current
            CompositionLocalProvider(
                LocalOnBackPressedDispatcherOwner provides remember(dispatcher) {
                    object : OnBackPressedDispatcherOwner {
                        override val onBackPressedDispatcher: OnBackPressedDispatcher = dispatcher
                        override val lifecycle: Lifecycle = lifecycleOwner.lifecycle
                    }
                }
            ) {
                AudiobookTheme(darkTheme = true) {
                    HomeHeader(
                        searchQuery = query,
                        onRefresh = {},
                        onSearchQueryChange = {
                            clears++
                            query = it
                        }
                    )
                }
            }
        }

        compose.runOnIdle { dispatcher.onBackPressed() }

        assertEquals("an empty field never consumes Back", 0, clears)
    }

    @Test
    fun catalogueSectionTitleIsAHeading() {
        compose.setContent {
            AudiobookTheme(darkTheme = true) {
                AppSectionHeader("Новинки")
            }
        }

        compose.onNodeWithText("Новинки")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Heading, Unit))
    }

    /**
     * ADR-0041 / #733: the «Новинки» rail is the listener's own library —
     * every card opens an owned book (no source resolution, no preflight) and
     * carries the source badge it was imported from.
     */
    @Test
    fun libraryNewArrivalsRailOpensTheOwnedBookAndShowsTheSourceBadge() {
        val arrivals = listOf(
            LibraryNewArrival(
                workKey = "work-a1",
                book = AudiobookEntity(
                    id = "a1",
                    title = "Темна матерія",
                    author = "Блейк Крауч",
                    narrator = "",
                    description = "",
                    coverDrawableRes = 0,
                    genre = "",
                    sourceUrl = "https://sound-books.net/temna"
                ),
                sourceName = "Sound-Books",
                addedAt = 1_000L
            )
        )
        var opened: String? = null
        compose.setContent {
            AudiobookTheme(darkTheme = true) {
                Box(Modifier.width(420.dp).height(600.dp)) {
                    NewArrivalsRail(arrivals = arrivals, onBookClick = { opened = it.id })
                }
            }
        }

        compose.waitForIdle()
        compose.onNodeWithTag("new_arrivals_rail").assertIsDisplayed()
        compose.onNodeWithText("Sound-Books").assertIsDisplayed()
        compose.onNodeWithTag("compact_book_a1").performClick()
        org.junit.Assert.assertEquals("a1", opened)
    }

    @Test
    fun catalogueCardKeepsDownloadAsASeparateContextualAction() {
        compose.setContent {
            AudiobookTheme(darkTheme = true) {
                PosterCard(
                    result = result,
                    onClick = {},
                    isDownloaded = false,
                    onDownload = {}
                )
            }
        }

        compose.onNodeWithTag("unified_catalog_${result.key}")
            .assertTextContains(result.title)
            .assertTextContains(result.author)
        compose.onNodeWithContentDescription("Завантажити: ${result.title}")
            .assertHeightIsAtLeast(24.dp)
        compose.onNodeWithContentDescription(result.title, useUnmergedTree = true)
            .assertDoesNotExist()
    }

    @Test
    fun localSearchCardIsOneWorkNodeWithASeparateContextualPlayAction() {
        val book = TestDataFactory.dataBooks().first()
        compose.setContent {
            AudiobookTheme(darkTheme = true) {
                BookRow(book = book, onClick = {}, onPlayClick = {})
            }
        }

        compose.onNodeWithTag("book_item_${book.id}")
            .assertTextContains(book.title)
            .assertTextContains(book.author)
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.StateDescription,
                    "Доступно офлайн"
                )
            )
        compose.onNodeWithContentDescription("Відтворити: ${book.title}")
            .assertHeightIsAtLeast(24.dp)
        compose.onNodeWithContentDescription(book.title, useUnmergedTree = true)
            .assertDoesNotExist()
    }

    @Test
    fun localSearchCardAlwaysAnnouncesWhenAConnectionIsRequired() {
        val streamingBook = TestDataFactory.dataBooks().first().copy(isDownloaded = false)
        compose.setContent {
            AudiobookTheme(darkTheme = true) {
                BookRow(book = streamingBook, onClick = {}, onPlayClick = {})
            }
        }

        compose.onNodeWithTag("book_item_${streamingBook.id}")
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.StateDescription,
                    "Для прослуховування потрібне підключення до інтернету"
                )
            )
    }

    @Test
    fun failedGlobalSearchIsAVisiblePoliteStatusInsteadOfAnEmptyResult() {
        compose.setContent {
            AudiobookTheme(darkTheme = true) {
                GlobalSearchStatus(
                    isLoading = false,
                    hasError = true,
                    resultsEmpty = true
                )
            }
        }

        compose.onAllNodesWithTag("global_search_status").assertCountEquals(1)
        compose.onNodeWithTag("global_search_status")
            .assertIsDisplayed()
            .assertTextEquals("Результати неповні")
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.LiveRegion,
                    LiveRegionMode.Polite
                )
            )
        compose.onNodeWithText("За цим запитом нічого не знайдено")
            .assertDoesNotExist()
    }

    @Test
    fun globalSearchLoadingHasOneReadableStatus() {
        compose.setContent {
            AudiobookTheme(darkTheme = true) {
                GlobalSearchStatus(
                    isLoading = true,
                    hasError = false,
                    resultsEmpty = true
                )
            }
        }

        compose.onAllNodesWithTag("global_search_status").assertCountEquals(1)
        compose.onNodeWithTag("global_search_status")
            .assertIsDisplayed()
            .assertTextEquals("Ще шукаємо")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun globalSearchEmptyStateIsHonestAndReadable() {
        compose.setContent {
            AudiobookTheme(darkTheme = true) {
                GlobalSearchStatus(
                    isLoading = false,
                    hasError = false,
                    resultsEmpty = true
                )
            }
        }

        compose.onAllNodesWithTag("global_search_status").assertCountEquals(1)
        compose.onNodeWithTag("global_search_status")
            .assertIsDisplayed()
            .assertTextEquals("За цим запитом нічого не знайдено")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun retainedCardNeedsAnotherSecondOnTheUpdatedShelf() {
        var ids by mutableStateOf(listOf("a", "b"))
        val seen = mutableListOf<List<String>>()
        val card = RecommendationEngine.Recommendation(
            RecommendationEngine.Candidate("a", result.title, result.author), .8, ""
        )
        compose.setContent {
            AudiobookTheme(darkTheme = true) {
                val shelf = ids
                RecommendedBookCard(rec = card, onClick = {}, shelfIds = shelf, onShown = { seen.add(shelf) })
            }
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1200)
        compose.runOnIdle {
            assertEquals(listOf(listOf("a", "b")), seen)
            ids = listOf("a", "c")
        }
        // Start measuring the new shelf only after Compose has applied the ID change.
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(500)
        compose.runOnIdle { assertEquals(1, seen.size) }
        compose.mainClock.advanceTimeBy(700)
        compose.runOnIdle { assertEquals(listOf(listOf("a", "b"), listOf("a", "c")), seen) }
    }

    @Test
    fun recommendationMenuNamesItsWorkAndMeetsTheTouchTarget() {
        val recommendation = RecommendationEngine.Recommendation(
            candidate = RecommendationEngine.Candidate(
                id = "dark-matter",
                title = result.title,
                author = result.author
            ),
            score = 0.8,
            reasonTitle = "Рекурсія"
        )
        compose.setContent {
            AudiobookTheme(darkTheme = true) {
                RecommendedBookCard(rec = recommendation, onClick = {})
            }
        }

        compose.onNodeWithContentDescription("Дії з рекомендацією: ${result.title}")
            .assertHeightIsAtLeast(24.dp)
            .performClick()
        compose.onNodeWithText("Не рекомендувати…").performClick()
        compose.onNodeWithText("Не рекомендувати: ${result.title}")
            .assertIsDisplayed()
        compose.onNodeWithText("Менше схожих на: ${result.title}")
            .assertIsDisplayed()
        compose.onNodeWithText("Не рекомендувати автора: ${result.author}")
            .assertIsDisplayed()
    }

    @Test
    fun workFeedFiltersExposeTheirSelectedState() {
        compose.setContent {
            AudiobookTheme(darkTheme = true) {
                WorkFeedFilters(
                    selectedGenreIds = setOf("fantasy"),
                    sortByTitle = true,
                    genres = listOf(GenreFacetOption("fantasy", "Фантастика", 1)),
                    onGenresChange = {},
                    onSortChange = {}
                )
            }
        }

        compose.onNodeWithTag("feed_filters").assertIsSelected().performClick()
        compose.onNodeWithTag("feed_genre_fantasy").assertIsSelected()
    }

    @Test
    fun searchControlsRemainReachableAtTwoHundredPercentFontScale() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = 2f)
            ) {
                AudiobookTheme(darkTheme = true) {
                    HomeHeader(
                        searchQuery = "Шевченко",
                        onRefresh = {},
                        onSearchQueryChange = {}
                    )
                }
            }
        }

        compose.onNodeWithTag("home_search_input").assertIsDisplayed()
        compose.onNodeWithContentDescription("Очистити пошук")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(24.dp)
    }

    @Test
    fun sharedHomeCardsStayOneContextualTargetAtTwoHundredPercentFontScale() {
        val book = TestDataFactory.dataBooks().first()
        val series = CatalogSeries(
            title = "Темна вежа",
            url = "https://example.invalid/series/dark-tower",
            coverImageUrl = null
        )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = 2f)
            ) {
                AudiobookTheme(darkTheme = true) {
                    // The canonical v1.4 cards are taller than the old twins,
                    // so at 200% font scale the trio scrolls — this test pins
                    // the a11y contract, not layout density.
                    androidx.compose.foundation.layout.Column(
                        Modifier
                            .width(320.dp)
                            .height(800.dp)
                            .verticalScroll(rememberScrollState())
                            .testTag("shared_cards_column")
                    ) {
                        BookRow(book = book, onClick = {}, onPlayClick = {})
                        CycleCard(
                            title = series.title,
                            coverUrl = series.coverImageUrl,
                            onClick = {},
                            testTag = "catalog_series_${series.url.hashCode()}"
                        )
                        PosterCard(
                            result = result,
                            onClick = {},
                            testTag = "collection_book_${result.key.hashCode()}"
                        )
                    }
                }
            }
        }

        compose.onNodeWithTag("shared_cards_column")
            .performScrollToNode(hasTestTag("book_item_${book.id}"))
        compose.onNodeWithTag("book_item_${book.id}")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(24.dp)
            .assert(
                SemanticsMatcher("opens the named Work") { node ->
                    node.config.getOrNull(SemanticsActions.OnClick)?.label ==
                        "Відкрити книгу: ${book.title}"
                }
            )
        compose.onNodeWithTag("shared_cards_column")
            .performScrollToNode(hasTestTag("catalog_series_${series.url.hashCode()}"))
        compose.onNodeWithTag("catalog_series_${series.url.hashCode()}")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(24.dp)
            .assert(
                SemanticsMatcher("opens the named Series") { node ->
                    node.config.getOrNull(SemanticsActions.OnClick)?.label ==
                        "Відкрити серію: ${series.title}"
                }
            )
        compose.onNodeWithTag("shared_cards_column")
            .performScrollToNode(hasTestTag("collection_book_${result.key.hashCode()}"))
        compose.onNodeWithTag("collection_book_${result.key.hashCode()}")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(24.dp)
            .assert(
                SemanticsMatcher("opens the named collection Work") { node ->
                    node.config.getOrNull(SemanticsActions.OnClick)?.label ==
                        "Відкрити книгу: ${result.title}"
                }
            )
        compose.onNodeWithContentDescription(book.title, useUnmergedTree = true)
            .assertDoesNotExist()
        compose.onNodeWithContentDescription(series.title, useUnmergedTree = true)
            .assertDoesNotExist()
        compose.onNodeWithContentDescription(result.title, useUnmergedTree = true)
            .assertDoesNotExist()
    }

    @Test
    fun recommendationDisclosureOwnsTheModalFocusRoundTrip() {
        var accepted = 0
        var declined = 0
        compose.setContent {
            var visible by remember { mutableStateOf(false) }
            val triggerFocusRequester = remember { FocusRequester() }
            AudiobookTheme(darkTheme = true) {
                Box {
                    Column(
                        Modifier
                            .testTag("recommendation_disclosure_background")
                            .accessibilityModalBackground(visible)
                    ) {
                        Button(
                            onClick = { visible = true },
                            modifier = Modifier
                                .focusRequester(triggerFocusRequester)
                                .testTag("recommendation_disclosure_trigger")
                        ) {
                            Text("Докладніше")
                        }
                    }
                    RecommendationDisclosureDialog(
                        visible = visible,
                        returnFocusRequester = triggerFocusRequester,
                        onAgree = {
                            accepted++
                            visible = false
                        },
                        onDecline = {
                            declined++
                            visible = false
                        },
                        onDismiss = { visible = false }
                    )
                }
            }
        }

        compose.onNodeWithTag("recommendation_disclosure_trigger")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused()
            .performClick()
        compose.onNodeWithTag("recommendation_disclosure_heading")
            .assertIsFocused()
        compose.onAllNodes(
            SemanticsMatcher.expectValue(
                SemanticsProperties.PaneTitle,
                "Спільне покращення рекомендацій"
            ),
            useUnmergedTree = true
        ).assertCountEquals(1)
        compose.onNodeWithTag("recommendation_disclosure_background", useUnmergedTree = true)
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.HideFromAccessibility,
                    Unit
                )
            )
        compose.onNodeWithTag("recommendation_disclosure_decline")
            .performClick()
        org.junit.Assert.assertEquals(1, declined)
        org.junit.Assert.assertEquals(0, accepted)
        compose.onNodeWithTag("recommendation_disclosure_trigger")
            .assertIsFocused()

        compose.onNodeWithTag("recommendation_disclosure_trigger")
            .performClick()
        compose.onNodeWithTag("recommendation_disclosure_heading")
            .assertIsFocused()
        compose.onNodeWithTag("recommendation_disclosure_agree")
            .performClick()
        compose.onNodeWithTag("recommendation_disclosure_trigger")
            .assertIsFocused()

        org.junit.Assert.assertEquals(1, declined)
        org.junit.Assert.assertEquals(1, accepted)
    }
}
