package com.slukhayka.audiobooks.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.App
import com.slukhayka.audiobooks.data.catalog.SourceCatalog
import com.slukhayka.audiobooks.data.collective.PrefsColdStartSeedFlag
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.source.GateOutcome
import com.slukhayka.audiobooks.data.source.SourceAdapter
import com.slukhayka.audiobooks.data.source.SourceBook
import com.slukhayka.audiobooks.data.source.SourceBookDetail
import com.slukhayka.audiobooks.data.source.SourceRequestStatus
import com.slukhayka.audiobooks.ui.screens.HomeScreen
import com.slukhayka.audiobooks.ui.theme.PaperInkTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #2038 — a catalog walk deferred by the politeness gate must be visible on
 * HomeScreen with a retry action, including when no book arrived yet. A real
 * successful empty catalog stays an honest empty result with no partial
 * status or retry.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "uk-rUA-w411dp-h891dp-normal-long-notround-any-420dpi-keyshidden-nonav")
class HomeCatalogPartialStatusTest {

    @get:Rule
    val compose = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<App>()

    private class CatalogAdapter(private val cached: List<SourceBook> = emptyList()) : SourceAdapter {
        override val sourceId: String = "sluhayua"
        val releaseFailure = CompletableDeferred<Unit>()
        var deferred = false
        var catalogCalls = 0
        var returnBooks: List<SourceBook> = cached

        override suspend fun search(query: String): List<SourceBook> = emptyList()

        override suspend fun fetchBookPage(url: String): SourceBookDetail =
            SourceBookDetail("", "", url = url, chapters = emptyList())

        override suspend fun fetchNew(limit: Int): List<SourceBook> = emptyList()

        override suspend fun fetchCatalog(limit: Int): List<SourceBook> {
            catalogCalls++
            if (deferred) {
                releaseFailure.await()
                SourceRequestStatus.record(GateOutcome.Deferred(1000L))
                return emptyList()
            }
            return returnBooks
        }
    }

    @After
    fun tearDown() {
        runBlocking(Dispatchers.IO) { AudiobookDatabase.getDatabase(app).clearAllTables() }
    }

    private fun render(adapter: CatalogAdapter): Pair<MainViewModel, SourceCatalog> {
        PrefsColdStartSeedFlag(app).markDone()
        runBlocking(Dispatchers.IO) { AudiobookDatabase.getDatabase(app).clearAllTables() }
        val viewModel = MainViewModel(app, collectiveSources = { emptyList() })
        val catalog = SourceCatalog(app.audiobookDao, listOf(adapter), viewModel.libraryImport)
        viewModel.setCatalogOverviewMode(true)
        compose.setContent {
            PaperInkTheme {
                Surface(Modifier.fillMaxSize()) {
                    HomeScreen(
                        viewModel, viewModel.libraryEntries, catalog, viewModel.personBookmarks,
                        viewModel.durationEnrichment, viewModel.chapterDurationProbe, viewModel.updateChecker,
                        onBookClick = {}, onPlayClick = {}
                    )
                }
            }
        }
        return viewModel to catalog
    }

    @Test
    fun deferredZeroHitCatalogShowsVisiblePartialStatusAndRetryThatCompletes() {
        val adapter = CatalogAdapter().apply { deferred = true }
        val (_, catalog) = render(adapter)

        // The failure arrives after the list has anchored its first visible item.
        try {
            compose.onNodeWithTag("catalog_browse_genres").assertIsDisplayed()
        } finally {
            adapter.releaseFailure.complete(Unit)
        }
        compose.waitUntil(15_000) {
            adapter.catalogCalls >= 1 && catalog.unifiedCatalogHasSourceFailures.value
        }
        compose.waitUntil(15_000) {
            compose.onAllNodesWithText("Результати неповні").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Результати неповні").assertIsDisplayed()
        adapter.deferred = false
        compose.onNodeWithTag("catalog_retry").assertIsDisplayed().performClick()
        compose.waitUntil(15_000) { adapter.catalogCalls >= 2 && !catalog.unifiedCatalogHasSourceFailures.value }
        compose.waitUntil(15_000) {
            compose.onAllNodesWithText("Результати неповні").fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithTag("catalog_retry").assertDoesNotExist()
        assertTrue(adapter.catalogCalls >= 2)
    }

    @Test
    fun honestEmptyCatalogSuccessShowsNoPartialStatusOrRetry() {
        val adapter = CatalogAdapter().apply { deferred = false }
        val (_, catalog) = render(adapter)

        compose.waitUntil(15_000) {
            adapter.catalogCalls >= 1 && !catalog.isUnifiedCatalogLoading.value
        }
        assertEquals(1, adapter.catalogCalls)
        assertFalse(catalog.unifiedCatalogHasSourceFailures.value)
        compose.onNodeWithText("Результати неповні").assertDoesNotExist()
        compose.onNodeWithTag("catalog_retry").assertDoesNotExist()
    }
}
