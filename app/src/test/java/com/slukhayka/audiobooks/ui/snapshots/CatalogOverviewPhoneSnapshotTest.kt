package com.slukhayka.audiobooks.ui.snapshots

import androidx.compose.material3.Surface
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import com.slukhayka.audiobooks.App
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.ui.MainViewModel
import com.slukhayka.audiobooks.ui.screens.HomeScreen
import com.slukhayka.audiobooks.ui.theme.PaperInkTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "uk-rUA-w411dp-h891dp-normal-long-notround-any-420dpi-keyshidden-nonav")
class CatalogOverviewPhoneSnapshotTest {
    @get:Rule val compose = createComposeRule()

    private fun content(isCatalog: Boolean, extraBooks: Int = 0): String {
        val app = ApplicationProvider.getApplicationContext<App>()
        app.getSharedPreferences("catalog_overview", android.content.Context.MODE_PRIVATE).edit().clear().commit()
        // The fixed corpus is installed below; avoid adding the bundled cold-start corpus mid-capture.
        com.slukhayka.audiobooks.data.collective.PrefsColdStartSeedFlag(app).markDone()
        // HomeScreen reads library arrivals from Room independently of the catalog.
        // Books left by another snapshot push the genre rows below the fold.
        runBlocking(Dispatchers.IO) { AudiobookDatabase.getDatabase(app).clearAllTables() }
        val viewModel = MainViewModel(app, collectiveSources = { emptyList() })
        val catalog = com.slukhayka.audiobooks.data.catalog.SourceCatalog(app.audiobookDao, emptyList(), viewModel.libraryImport,
            collectionLists = listOf(com.slukhayka.audiobooks.data.collections.CollectionList("fixture-classics", "Класика",
                entries = listOf(com.slukhayka.audiobooks.data.collections.CollectionEntry("Ліна Костенко")))))
        val workId = runBlocking(Dispatchers.IO) {
            val written = catalog.writeWorkEdition("local", "Маруся Чурай", "Ліна Костенко", "",
                "file:///snapshot-marusya.wav", language = "uk", durationSeconds = 10800,
                genreTexts = listOf("Роман", "Історична проза"))
            (1..extraBooks).forEach { index ->
                catalog.writeWorkEdition("local", "Книжка ${index.toString().padStart(2, '0')}", "Автор прокручування", "",
                    "file:///snapshot-scroll-$index.wav", language = "uk", durationSeconds = 10800)
            }
            catalog.refreshCuratedCollections()
            if (!isCatalog) {
                // Room publishes the count independently of the curated and genre shelves.
                // Render the fixture only once both overlapping shelves have their book.
                withTimeout(15_000) {
                    catalog.discoveryCollections.first { shelves ->
                        listOf("Класика", "Історична проза", "Роман").all { name ->
                            shelves.any { it.name == name && it.books.any { book -> book.catalogWorkId == written.work.id } }
                        }
                    }
                }
            }
            written.work.id
        }
        viewModel.setCatalogOverviewMode(isCatalog)
        compose.setContent {
            PaperInkTheme {
                Surface(Modifier.fillMaxSize()) {
                    HomeScreen(viewModel, viewModel.libraryEntries, catalog,
                        viewModel.personBookmarks, viewModel.durationEnrichment,
                        viewModel.chapterDurationProbe, viewModel.updateChecker, onBookClick = {}, onPlayClick = {})
                }
            }
        }
        compose.waitUntil(15000) { compose.onAllNodesWithText("Усі книжки · ${extraBooks + 1}").fetchSemanticsNodes().isNotEmpty() }
        return workId
    }

    @Test fun catalogHasRoutesAndFirstBookOnPhoneFold() {
        content(true)
        compose.waitUntil(15000) { compose.onAllNodesWithText("Маруся Чурай").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("overview_mode_catalog").assertIsDisplayed()
        compose.onNodeWithTag("catalog_browse_genres").assertIsDisplayed()
        compose.onNodeWithText("Маруся Чурай").assertIsDisplayed()
        compose.onRoot().captureRoboImage("src/test/snapshots/catalog_overview_all_phone.png")
    }

    @Test fun mixedCollectionsKeepCatalogEntryVisible() {
        // A personalised shelf can read the same Room rows independently of the fixture catalog.
        val preferences = ApplicationProvider.getApplicationContext<App>().recommendationPreferences
        val enabled = preferences.settings.value.localPersonalizationEnabled
        try {
            preferences.setLocalEnabled(false)
            captureMixedCollections()
        } finally {
            preferences.setLocalEnabled(enabled)
        }
    }

    private fun captureMixedCollections() {
        val workId = content(false)
        // The title also occurs on other shelves. Wait for the curated card
        // and both collapsed genre rows in the same composition.
        val card = compose.onNodeWithTag("collection_book_${workId.hashCode()}")
        val classics = compose.onNodeWithTag("overview_see_all_Класика")
        val genres = listOf("Історична проза", "Роман").map { compose.onNodeWithTag("overview_see_all_$it") }
        try {
            compose.waitUntil(15_000) {
                classics.isDisplayed() && card.isDisplayed() && genres.all { it.isDisplayed() }
            }
        } catch (e: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError(compose.onRoot().printToString(), e)
        }
        compose.onNodeWithTag("overview_mode_catalog").assertIsDisplayed()
        classics.assertContentDescriptionEquals("Переглянути всі")
        genres.forEach { it.assertTextContains("1 книга") }
        compose.onNodeWithText("Маруся Чурай").assertIsDisplayed()
        val search = compose.onNodeWithTag("home_search_surface").getUnclippedBoundsInRoot()
        val modes = compose.onNodeWithTag("overview_mode_catalog").getUnclippedBoundsInRoot()
        val routes = compose.onNodeWithTag("navigation_chip_Рейтинг").getUnclippedBoundsInRoot()
        org.junit.Assert.assertTrue("The chips must clear the search field", modes.top >= search.bottom + 8.dp)
        org.junit.Assert.assertEquals("Mode and navigation share one rail", modes.top, routes.top)
        compose.onRoot().captureRoboImage("src/test/snapshots/catalog_overview_collections_phone.png")
    }
    @Test fun catalogKeepsSearchAndModeVisibleAfterScrollingBooks() {
        content(true, extraBooks = 30)
        val searchBefore = compose.onNodeWithTag("home_search_surface").fetchSemanticsNode().boundsInRoot
        val modeBefore = compose.onNodeWithTag("overview_mode_catalog").fetchSemanticsNode().boundsInRoot
        val list = compose.onNodeWithTag("home_screen")
        list.performScrollToNode(hasText("Книжка 20"))
        fun scrollRange() = list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        val range = scrollRange()
        val beforeSwipe = range.value()
        org.junit.Assert.assertTrue("The list must have room to scroll", beforeSwipe < range.maxValue())
        list.performTouchInput { swipeUp() }
        org.junit.Assert.assertTrue("The ordinary list gesture must scroll books", scrollRange().value() > beforeSwipe)
        compose.onNodeWithTag("home_search_surface").assertIsDisplayed().assertHeightIsEqualTo(52.dp)
        org.junit.Assert.assertEquals(searchBefore, compose.onNodeWithTag("home_search_surface").fetchSemanticsNode().boundsInRoot)
        org.junit.Assert.assertEquals(modeBefore, compose.onNodeWithTag("overview_mode_catalog").fetchSemanticsNode().boundsInRoot)
        compose.onNodeWithTag("home_search_input").assertIsDisplayed()
        compose.onNodeWithTag("overview_mode_catalog").assertIsDisplayed()
        compose.onRoot().captureRoboImage("src/test/snapshots/catalog_overview_scrolled_phone.png")
    }

    @Test fun catalogSheetResetClearsItsExplicitLanguageDurationAndSharedHideChoice() {
        content(true)
        compose.onNodeWithTag("feed_filters").performClick()
        compose.onNodeWithTag("catalog_language_uk").performClick().assertIsSelected()
        compose.onNodeWithTag("feed_duration_under_5h").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithTag("catalog_hide_finished").performScrollTo().performClick().assertIsOn()
        compose.onNodeWithTag("feed_origin_only_shared").performScrollTo().performClick().assertIsOn()
        compose.onNodeWithTag("feed_filter_reset").performScrollTo().performClick()
        compose.onNodeWithTag("catalog_language_uk").assertIsNotSelected()
        compose.onNodeWithTag("feed_duration_under_5h").assertIsNotSelected()
        compose.onNodeWithTag("catalog_hide_finished").assertIsOff()
        compose.onNodeWithTag("feed_origin_only_shared").assertIsOff()
    }

    @Test fun fullyOverlappingGenreShelfKeepsItsCompleteListDoor() {
        val workId = content(false)
        compose.onAllNodesWithTag("discovery_collection_list").assertCountEquals(0)
        val tag = "overview_see_all_Історична проза"
        // The second shelf header is a lazy item and may not exist until we scroll.
        val cardTag = "collection_book_${workId.hashCode()}"
        compose.waitUntil(15000) { compose.onAllNodesWithContentDescription("Переглянути всі").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("home_screen").performScrollToNode(hasTestTag(cardTag))
        compose.onAllNodesWithTag(cardTag).assertCountEquals(1)
        compose.onNodeWithTag("home_screen").performScrollToNode(hasTestTag(tag))
        // A whole shelf can be composed while its last row is still below the viewport.
        compose.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp).assertTextContains("1 книга").performClick()
        compose.waitUntil(15000) { compose.onAllNodesWithTag("discovery_collection_list").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("discovery_collection_list").assertIsDisplayed()
        compose.onNodeWithTag("discovery_collection_book_$workId").assertIsDisplayed().assertTextContains("Маруся Чурай")
    }

    @Test
    @Config(qualifiers = "uk-rUA-w320dp-h470dp-normal-long-notround-any-420dpi-keyshidden-nonav")
    fun compactPhoneKeepsCatalogRoutesAndFirstBookVisible() {
        content(true)
        compose.waitUntil(15000) { compose.onAllNodesWithText("Маруся Чурай").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("overview_mode_catalog").assertIsDisplayed()
        compose.onNodeWithTag("catalog_browse_genres").assertIsDisplayed()
        compose.onNodeWithText("Маруся Чурай").assertIsDisplayed()
        compose.onRoot().captureRoboImage("src/test/snapshots/catalog_overview_all_compact_phone.png")
    }

}
