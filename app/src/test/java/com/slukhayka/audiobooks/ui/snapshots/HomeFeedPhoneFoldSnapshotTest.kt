package com.slukhayka.audiobooks.ui.snapshots

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.paging.PagingData
import androidx.paging.compose.collectAsLazyPagingItems
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import com.slukhayka.audiobooks.data.catalog.CatalogBook
import com.slukhayka.audiobooks.data.db.GenreFacetOption
import com.slukhayka.audiobooks.data.catalog.CatalogSection
import com.slukhayka.audiobooks.data.catalog.CatalogSectionId
import com.slukhayka.audiobooks.data.catalog.CatalogSeries
import com.slukhayka.audiobooks.data.collections.CollectionMatcher
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.WorkFeedRow
import com.slukhayka.audiobooks.data.entries.LibraryNewArrival
import com.slukhayka.audiobooks.data.recommend.RecommendationEngine
import com.slukhayka.audiobooks.data.source.GlobalSearchResult
import com.slukhayka.audiobooks.data.source.GlobalSearchSource
import com.slukhayka.audiobooks.ui.screens.HomeHeader
import com.slukhayka.audiobooks.ui.screens.homeFeedContent
import com.slukhayka.audiobooks.ui.theme.PaperInkTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Phone-size acceptance for spec-42 T1 (#302). The first screen starts with
 * search and quick transitions, curated groups lead into the endless feed,
 * and the compact controls pin once the feed is reached.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "uk-rUA-" + RobolectricDeviceQualifiers.Pixel8, sdk = [36])
class HomeFeedPhoneFoldSnapshotTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    /** Pixel 8 viewport height — the phone fold line. */
    private val foldBottom: Dp = 914.dp

    private val results = listOf(
        GlobalSearchResult(
            title = "Вкради мене... Зараз!",
            author = "Сергій Оріанець",
            mergeKey = "вкради-мене-зараз|сергій-оріанець",
            coverImageUrl = null,
            sources = listOf(GlobalSearchSource("4read", "4read", "https://4read.org/7611.html"))
        ),
        GlobalSearchResult(
            title = "Темна матерія",
            author = "Блейк Крауч",
            mergeKey = "темна-матерія|блейк-крауч",
            coverImageUrl = null,
            sources = listOf(GlobalSearchSource("soundbooks", "Sound-Books", "https://sound-books.net/temna"))
        )
    )

    /** ADR-0041 / #733 — the «Новинки» rail is the library's newest imports. */
    private val libraryArrivals = listOf(
        libraryArrival("a1", "Вкради мене... Зараз!", "Сергій Оріанець", "4read", 2_000L),
        libraryArrival("a2", "Темна матерія", "Блейк Крауч", "Sound-Books", 1_000L)
    )

    private fun libraryArrival(
        id: String,
        title: String,
        author: String,
        sourceName: String,
        addedAt: Long
    ): LibraryNewArrival = LibraryNewArrival(
        workKey = "work-$id",
        book = AudiobookEntity(
            id = id,
            title = title,
            author = author,
            narrator = "",
            description = "",
            coverDrawableRes = 0,
            genre = "",
            sourceUrl = ""
        ).also { it.createdAt = addedAt },
        sourceName = sourceName,
        addedAt = addedAt
    )

    private val books = listOf(
        CatalogBook(
            id = "b1", title = "Старий і море", author = "Ернест Гемінґвей",
            url = "https://4read.org/b1", coverImageUrl = null
        ),
        CatalogBook(
            id = "b2", title = "Сто років самотності", author = "Габрієль Гарсія Маркес",
            url = "https://4read.org/b2", coverImageUrl = null
        )
    )

    private val sections = listOf(
        // A «Новинки»-titled section is SKIPPED by typed id (#197) — the
        // cross-source rail is the only place 4read's new arrivals render.
        CatalogSection(title = "Новинки", books = books, id = CatalogSectionId.NEW_ARRIVALS),
        CatalogSection(title = "Популярне", books = books, id = CatalogSectionId.POPULAR),
        CatalogSection(
            title = "Цикли",
            series = listOf(CatalogSeries(title = "Кіберпанк", url = "https://4read.org/cyber", coverImageUrl = null)),
            id = CatalogSectionId.SERIES
        )
    )

    private val collections = listOf(
        CollectionMatcher.MatchedCollection(id = "c1", name = "Нобелівські лауреати", sourceNote = "", books = results),
        CollectionMatcher.MatchedCollection(id = "c2", name = "Букер", sourceNote = "", books = listOf(results.first()))
    )

    private val recommendations = listOf(
        RecommendationEngine.Recommendation(
            candidate = RecommendationEngine.Candidate(
                id = "r1", title = "Хроніки Нарнії", author = "Клайв Стейплз Льюїс",
                genre = "Фантастика"
            ),
            score = 0.8,
            reasonTitle = "Старий і море"
        ),
        RecommendationEngine.Recommendation(
            candidate = RecommendationEngine.Candidate(
                id = "r2", title = "451° за Фаренгейтом", author = "Рей Бредбері",
                genre = "Антиутопія"
            ),
            score = 0.7,
            reasonTitle = "Темна матерія"
        )
    )

    private val feedRows = listOf(
        WorkFeedRow(
            workId = "w1", mergeKey = "mk1", title = "Місто", author = "Валер'ян Підмогильний",
            coverImageUrl = null, addedAt = 1L, sourceCount = 1
        ),
        WorkFeedRow(
            workId = "w2", mergeKey = "mk2", title = "Тигролови", author = "Іван Багряний",
            coverImageUrl = null, addedAt = 2L, sourceCount = 2
        )
    ) + (3..15).map { index ->
        WorkFeedRow(
            workId = "w$index",
            mergeKey = "mk$index",
            title = "Книга $index",
            author = "Автор $index",
            coverImageUrl = null,
            addedAt = index.toLong(),
            sourceCount = 1
        )
    }

    @Test
    fun first_screen_is_curated_not_the_endless_feed() {
        composeTestRule.setContent { renderHomeFeed() }
        composeTestRule.waitForIdle()

        fun topOf(text: String): Dp =
            composeTestRule.onNodeWithText(text, ignoreCase = true).getBoundsInRoot().top

        assertTrue("the navigation chips should be above the fold", topOf("Рейтинг") < foldBottom)
        assertTrue(
            "the first curated shelf should begin above the fold",
            topOf("Рекомендовано для вас") < foldBottom
        )
        // F5/F19 — the migration's whole point: the first curated card sits
        // near the top of the phone (≈280–320 dp), not at ≈703 dp, and the old
        // GROUP captions («Швидкі переходи», «Для вас», «Відкрити нове») are gone.
        assertTrue(
            "the first poster should be within the 350 dp target",
            composeTestRule.onNodeWithTag("recommended_r1").getBoundsInRoot().top < 350.dp
        )
        composeTestRule.onNodeWithText("Швидкі переходи").assertDoesNotExist()
        composeTestRule.onNodeWithText("Для вас").assertDoesNotExist()
        composeTestRule.onNodeWithText("Відкрити нове").assertDoesNotExist()
        composeTestRule.onNodeWithText("Жанри", ignoreCase = true).assertDoesNotExist()
        composeTestRule.onNodeWithText("Весь каталог", ignoreCase = true).assertDoesNotExist()

        composeTestRule.onRoot().captureRoboImage(
            filePath = "src/test/snapshots/home_feed_phone_fold.png"
        )
    }

    @Test
    fun personal_group_states_are_quiet_and_the_empty_one_is_absent() {
        var recommendationsReady by mutableStateOf(false)
        composeTestRule.setContent {
            renderHomeFeed(
                recommendedBooks = emptyList(),
                recommendationsReady = recommendationsReady
            )
        }
        composeTestRule.waitForIdle()

        // F19: the empty «Для вас» group no longer renders a GROUP heading, and
        // once the personal layer is ready with nothing to show it renders
        // nothing at all (the header + «поки немає» line was pure chrome).
        composeTestRule.onNodeWithText("Для вас").assertDoesNotExist()
        composeTestRule.onNodeWithText("Готуємо персональні добірки…").assertExists()
        composeTestRule.onNodeWithText("Персональних добірок поки немає.").assertDoesNotExist()

        composeTestRule.runOnIdle { recommendationsReady = true }
        composeTestRule.onNodeWithText("Готуємо персональні добірки…").assertDoesNotExist()
        composeTestRule.onNodeWithText("Для вас").assertDoesNotExist()
        composeTestRule.onNodeWithText("Персональних добірок поки немає.").assertDoesNotExist()
    }

    @Test
    fun scrolling_reaches_the_feed_as_the_last_element() {
        composeTestRule.setContent { renderHomeFeed() }
        composeTestRule.waitForIdle()

        // Reach the feed controls, then continue through enough Paging rows
        // to prove that the same toolbar stays pinned at the viewport top.
        composeTestRule.onNodeWithTag("home_feed")
            .performScrollToNode(hasTestTag("work_feed_toolbar"))
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("home_feed")
            .performScrollToNode(hasTestTag("work_feed_w12"))
        composeTestRule.waitForIdle()

        assertTrue(
            "feed toolbar should be pinned at the viewport top",
            composeTestRule.onNodeWithTag("work_feed_toolbar").getBoundsInRoot().top <= 1.dp
        )
        composeTestRule.onNodeWithTag("feed_sort").assertIsDisplayed()
            .assertContentDescriptionEquals("Нещодавно додані")
        composeTestRule.onNodeWithTag("feed_filters").assertIsDisplayed()
            .assertContentDescriptionEquals("Фільтри")

        composeTestRule.onRoot().captureRoboImage(
            filePath = "src/test/snapshots/home_feed_phone_feed.png"
        )
    }

    /** The real Огляд first screen: the permanent search header + feed body. */
    @Composable
    private fun renderHomeFeed(
        recommendedBooks: List<RecommendationEngine.Recommendation> = recommendations,
        recommendationsReady: Boolean = true
    ) {
        PaperInkTheme(darkTheme = true) {
            Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                val feedFlow = remember { MutableStateFlow(PagingData.from(feedRows)) }
                val feedItems = feedFlow.collectAsLazyPagingItems()
                LazyColumn(modifier = Modifier.fillMaxSize().testTag("home_feed")) {
                    item {
                        HomeHeader(
                            searchQuery = "",
                            onRefresh = {},
                            onSearchQueryChange = {}
                        )
                    }
                    homeFeedContent(
                        isCatalogLoading = false,
                        hasLibraryBooks = true,
                        sections = sections,
                        genreFacetOptions = listOf(
                            GenreFacetOption("science-fiction", "Фантастика", 1),
                            GenreFacetOption("detective", "Детективи", 1)
                        ),
                        collections = collections,
                        newArrivals = libraryArrivals,
                        recommendedBooks = recommendedBooks,
                        recommendationsReady = recommendationsReady,
                        personalCycles = emptyList(),
                        shortBooks = books,
                        longBooks = books,
                        workFeedItems = feedItems,
                        feedGenreFilters = emptySet(),
                        feedSortByTitle = false,
                        onRefreshCatalog = {},
                        onGoToLibrary = {},
                        onOpenTop100 = {},
                        onOpenPeople = {},
                        onOpenSeriesIndex = {},
                        onOpenCollectionsIndex = {},
                        onOpenSeries = { _, _ -> },
                        onOpenRecommendedBook = {},
                        onOpenWorkFeedRow = {},
                        onBookClick = {},
                        onSetFeedGenreFilters = {},
                        onSetFeedSortByTitle = {},
                        onOpenWebSource = {}
                    )
                }
            }
        }
    }
}
