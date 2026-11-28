package com.slukhayka.audiobooks.ui.snapshots

import androidx.compose.material3.Surface
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import com.slukhayka.audiobooks.App
import com.slukhayka.audiobooks.ui.MainViewModel
import com.slukhayka.audiobooks.ui.screens.HomeScreen
import com.slukhayka.audiobooks.ui.theme.PaperInkTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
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
        val viewModel = MainViewModel(app)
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
        content(false)
        compose.waitUntil(15000) { compose.onAllNodesWithText("Переглянути всі").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("overview_mode_catalog").assertIsDisplayed()
        compose.onAllNodesWithText("Переглянути всі").onFirst().assertIsDisplayed()
        compose.onAllNodesWithText("Маруся Чурай").onFirst().assertIsDisplayed()
        compose.onRoot().captureRoboImage("src/test/snapshots/catalog_overview_collections_phone.png")
    }
    @Test fun catalogKeepsSearchAndModeVisibleAfterScrollingBooks() {
        content(true, extraBooks = 30)
        compose.onNodeWithTag("home_screen").performScrollToNode(hasText("Книжка 20"))
        compose.onNodeWithTag("home_search_input").assertIsDisplayed()
        compose.onNodeWithTag("overview_mode_catalog").assertIsDisplayed()
        compose.onRoot().captureRoboImage("src/test/snapshots/catalog_overview_scrolled_phone.png")
    }

    @Test fun fullyOverlappingGenreShelfKeepsItsCompleteListDoor() {
        val workId = content(false)
        compose.onAllNodesWithTag("discovery_collection_list").assertCountEquals(0)
        val tag = "overview_see_all_Історична проза"
        compose.waitUntil(15000) { compose.onAllNodesWithText("Переглянути всі").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("home_screen").performScrollToNode(hasTestTag(tag))
        compose.onNodeWithTag(tag).assertIsDisplayed().performClick()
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
