package com.slukhayka.audiobooks.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.semantics.SemanticsProperties
import com.slukhayka.audiobooks.R
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Dp
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.source.GlobalSearchResult
import com.slukhayka.audiobooks.data.source.GlobalSearchSource
import com.slukhayka.audiobooks.ui.catalog.CatalogCardActionState
import com.slukhayka.audiobooks.ui.screens.searchResultsContent
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #737 / ADR-0041 — the search surface's section order and honest empty
 * states, pinned through the stateless [searchResultsContent] emitter: the
 * listener's own library always sits above the live Source Catalog, a
 * source-less local section says so without shouting, and the big
 * «За цим запитом нічого не знайдено» state appears exactly once — never stacked.
 */
@RunWith(RobolectricTestRunner::class)
// uk-rUA + a tall viewport so both sections compose and are measurable.
@Config(application = android.app.Application::class, qualifiers = "uk-rUA-w411dp-h4000dp-normal-long-notround-any-420dpi-keyshidden-nonav", sdk = [36])
class SearchResultsContentTest {

    @get:Rule
    val compose = createComposeRule()

    private fun localBook(id: String, title: String, author: String) = AudiobookEntity(
        id = id,
        title = title,
        author = author,
        narrator = "",
        description = "",
        coverDrawableRes = 0,
        genre = "",
        sourceUrl = ""
    )

    private val localBook = localBook("local-1", "Темна матерія", "Блейк Крауч")

    private val sourceHit = GlobalSearchResult(
        title = "Пані Боварі",
        author = "Гюстав Флобер",
        mergeKey = "пані боварі|гюстав флобер",
        sources = listOf(GlobalSearchSource("soundbooks", "Sound-Books", "https://sound-books.net/bovari"))
    )

    private fun setSearchContent(
        localBooks: List<AudiobookEntity>,
        globalResults: List<GlobalSearchResult>,
        liveSearchActive: Boolean = true,
        isGlobalLoading: Boolean = false,
        globalError: Boolean = false,
        onRetrySearch: (() -> Unit)? = null,
        searchQuery: String = "",
        onOpenResult: (GlobalSearchResult) -> Unit = {}
    ) {
        compose.setContent {
            AudiobookTheme(darkTheme = true) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        searchResultsContent(
                            localBooks = localBooks,
                            globalResults = globalResults,
                            liveSearchActive = liveSearchActive,
                            isGlobalLoading = isGlobalLoading,
                            globalError = globalError,
                            onOpenLocalBook = {},
                            onPlayLocalBook = {},
                            onOpenGlobalResult = onOpenResult,
                            catalogCardActionState = CatalogCardActionState.Idle,
                            onOpenCatalogBrowser = {},
                            onPreflightGlobalResult = {},
                            onRetrySearch = onRetrySearch,
                            searchQuery = searchQuery
                        )
                    }
                }
            }
        }
    }

    private fun topOfTag(tag: String): Dp =
        compose.onNodeWithTag(tag).getBoundsInRoot().top

    @Test
    fun libraryMatchesRenderAboveLiveSourceResults() {
        setSearchContent(localBooks = listOf(localBook), globalResults = listOf(sourceHit))
        compose.waitForIdle()

        assertTrue(topOfTag("search_library_header") < topOfTag("search_sources_header"))
        assertTrue(topOfTag("book_item_local-1") < topOfTag("global_search_result_${sourceHit.key}"))
    }

    @Test
    fun anEmptyLibrarySectionSaysSoQuietlyWhileLiveResultsAreOnScreen() {
        setSearchContent(localBooks = emptyList(), globalResults = listOf(sourceHit))
        compose.waitForIdle()

        compose.onNodeWithTag("search_library_empty").assertExists()
        compose.onNodeWithTag("search_sources_header").assertExists()
        // The big "nothing found" state must not appear when a live hit does.
        assertEquals(0, compose.onAllNodesWithText("За цим запитом нічого не знайдено").fetchSemanticsNodes().size)
        compose.onNodeWithText("Знайдені книги (1)").assertExists()
    }

    @Test
    fun theBigEmptyStateAppearsExactlyOnceWhenNothingMatchesAnywhere() {
        setSearchContent(localBooks = emptyList(), globalResults = emptyList())
        compose.waitForIdle()

        assertEquals(1, compose.onAllNodesWithText("За цим запитом нічого не знайдено").fetchSemanticsNodes().size)
        // F33: ONE statement, not six blocks — no counted «(0)» headers, no
        // live status, and no placeholder glyph in the empty state.
        compose.onNodeWithTag("search_library_header").assertDoesNotExist()
        compose.onNodeWithTag("search_sources_header").assertDoesNotExist()
        compose.onNodeWithTag("global_search_status").assertDoesNotExist()
        compose.onNodeWithTag("search_no_results").assertExists()
        compose.onNodeWithTag("empty_state_icon", useUnmergedTree = true)
            .assertDoesNotExist()
    }

    @Test
    fun aLiveSearchInFlightShowsItsLoadingStatus_notTheEmptyState() {
        setSearchContent(localBooks = emptyList(), globalResults = emptyList(), isGlobalLoading = true)
        compose.waitForIdle()

        compose.onNodeWithTag("global_search_status").assertExists()
        assertEquals(0, compose.onAllNodesWithText("За цим запитом нічого не знайдено").fetchSemanticsNodes().size)
        // The loading status is the honest statement; a counted header would
        // contradict it with a «found 0» that is not a result yet (#1553).
        compose.onNodeWithTag("search_sources_header").assertDoesNotExist()
        assertEquals(0, compose.onAllNodesWithText("Знайдені книги (0)").fetchSemanticsNodes().size)
    }

    @Test
    fun aPreviousQueryCountIsNotShownAsTheCurrentResult() {
        setSearchContent(
            localBooks = emptyList(),
            globalResults = listOf(sourceHit),
            isGlobalLoading = true
        )
        compose.waitForIdle()

        compose.onNodeWithTag("search_sources_header").assertDoesNotExist()
        compose.onNodeWithText("Ще шукаємо").assertExists()
        compose.onNodeWithTag("global_search_result_${sourceHit.key}").assertExists()
        compose.onNodeWithText("За цим запитом нічого не знайдено").assertDoesNotExist()
    }

    @Test
    fun aShortQueryWithoutLiveSearchDoesNotClaimSourcesWereSearched() {
        setSearchContent(localBooks = emptyList(), globalResults = emptyList(), liveSearchActive = false)
        compose.waitForIdle()

        // No live section at all, and one honest empty state for the library.
        compose.onNodeWithTag("search_sources_header").assertDoesNotExist()
        assertEquals(1, compose.onAllNodesWithText("За цим запитом нічого не знайдено").fetchSemanticsNodes().size)
    }

    @Test
    fun honestEmptySearchShowsNoPartialStatusOrRetry() {
        setSearchContent(
            localBooks = emptyList(),
            globalResults = emptyList(),
            globalError = false,
            onRetrySearch = { error("an honest empty search must not offer retry") },
            searchQuery = "Кобзар"
        )
        compose.waitForIdle()

        compose.onNodeWithTag("search_no_results").assertExists()
        compose.onNodeWithTag("search_retry").assertDoesNotExist()
        compose.onNodeWithText("Результати неповні").assertDoesNotExist()
        assertEquals(1, compose.onAllNodesWithText("За цим запитом нічого не знайдено").fetchSemanticsNodes().size)
    }

    @Test
    fun honestEmptyLiveSearchBesideLocalMatchesOffersNoRetryOrPartialStatus() {
        setSearchContent(
            localBooks = listOf(localBook),
            globalResults = emptyList(),
            globalError = false,
            onRetrySearch = { error("an honest empty live search must not offer retry") },
            searchQuery = "Темна"
        )
        compose.waitForIdle()

        compose.onNodeWithTag("search_library_header").assertExists()
        compose.onNodeWithTag("global_search_status").assertExists()
        compose.onNodeWithTag("search_retry").assertDoesNotExist()
        compose.onNodeWithText("Результати неповні").assertDoesNotExist()
        compose.onNodeWithTag("search_no_results").assertDoesNotExist()
    }

    @Test
    fun deferredSourcesWithZeroHitsShowPartialStatusAndRetryNotHonestEmpty() {
        var retries = 0
        setSearchContent(
            localBooks = emptyList(),
            globalResults = emptyList(),
            globalError = true,
            onRetrySearch = { retries++ },
            searchQuery = "Кобзар"
        )
        compose.waitForIdle()

        compose.onNodeWithText("Результати неповні").assertExists()
        compose.onNodeWithTag("search_retry").assertExists().performClick()
        assertEquals(1, retries)
        compose.onNodeWithTag("search_sources_header").assertDoesNotExist()
        assertEquals(0, compose.onAllNodesWithText("Знайдені книги (0)").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithText("За цим запитом нічого не знайдено").fetchSemanticsNodes().size)
        compose.onNodeWithTag("search_no_results").assertDoesNotExist()
    }

    @Test
    fun sourceFailureKeepsCardsVisibleAndExplainsPartialResults() {
        var retries = 0
        setSearchContent(localBooks = emptyList(), globalResults = listOf(sourceHit), globalError = true,
            onRetrySearch = { retries++ })
        compose.waitForIdle()

        compose.onNodeWithText("Результати неповні").assertExists()
        compose.onNodeWithText("Спробувати ще раз").performClick()
        assertEquals(1, retries)
        compose.onNodeWithTag("global_search_result_${sourceHit.key}").assertExists()
        compose.onNodeWithText("За цим запитом нічого не знайдено").assertDoesNotExist()
    }

    @Test
    fun knownNarratorIsVisibleBeforeOpeningAWork() {
        setSearchContent(
            localBooks = emptyList(),
            globalResults = listOf(sourceHit.copy(narrator = "  Олена Коваленко  "))
        )

        compose.onNodeWithText("Озвучує: Олена Коваленко").assertExists()
    }

    @Test
    fun multipleNarrationsStayOnOneWorkWithTheirKnownLanguages() {
        val work = sourceHit.copy(
            narrator = "Олена Коваленко",
            sources = listOf(
                GlobalSearchSource("one", "Джерело А", "https://one/book", editionId = "uk-edition", language = "uk"),
                GlobalSearchSource("two", "Джерело Б", "https://two/book", editionId = "en-edition", language = "en")
            )
        )
        setSearchContent(localBooks = emptyList(), globalResults = listOf(work))

        compose.onNodeWithText("UA", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("EN", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Озвучує: Олена Коваленко").assertExists()
        assertEquals(1, compose.onAllNodesWithText("Пані Боварі").fetchSemanticsNodes().size)
        compose.onNodeWithTag("global_search_result_" + work.key).assertExists()
    }

    @Test
    fun unknownNarratorSourcesDoNotInventNarrationsOrNarrator() {
        val work = sourceHit.copy(
            narrator = "",
            sources = listOf(
                GlobalSearchSource("one", "Джерело А", "https://one/book", editionId = "unknown-one"),
                GlobalSearchSource("two", "Джерело Б", "https://two/book", editionId = "unknown-two")
            )
        )
        setSearchContent(localBooks = emptyList(), globalResults = listOf(work))

        compose.onNodeWithText("2 відомі начитки").assertDoesNotExist()
        compose.onNodeWithText("Озвучує:", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Серед читців", substring = true).assertDoesNotExist()
        assertEquals(1, compose.onAllNodesWithText("Пані Боварі").fetchSemanticsNodes().size)
        compose.onNodeWithTag("global_search_result_" + work.key).assertExists()
    }

    @Test
    fun sourcePlaceholderIsNotShownAsNarrator() {
        setSearchContent(
            localBooks = emptyList(),
            globalResults = listOf(sourceHit.copy(narrator = "4read.org"))
        )

        compose.onNodeWithText("Озвучує:", substring = true).assertDoesNotExist()
        compose.onNodeWithTag("global_search_result_" + sourceHit.key).assertExists()
    }

    @Test
    fun aSeriesMatchHasItsOwnNamedSectionAndOpensTheWork() {
        var opened: String? = null
        val result = sourceHit.copy(seriesTitle = "Українська класика")
        setSearchContent(emptyList(), listOf(result), searchQuery = "класика", onOpenResult = { opened = it.key })
        compose.onNodeWithText("Серія: Українська класика").assertExists()
        compose.onNodeWithTag("global_search_result_${result.key}").performClick()
        assertEquals(result.key, opened)
    }

    @Test
    fun aSecondNarratorIsShownAsAMatchedPersonWithoutChangingTheDefaultVoice() {
        val result = sourceHit.copy(narrator = "Іван Перший", narrators = listOf("Іван Перший", "Дмитро Другий"))
        setSearchContent(emptyList(), listOf(result), searchQuery = "другий")
        compose.onNodeWithText("Виконавець: Дмитро Другий").assertExists()
        compose.onNodeWithTag("global_search_result_${result.key}").assertExists()
    }

    @Test
    fun aCorrectionIsExplainedBesideTheMatchingWork() {
        val result = sourceHit.copy(title = "Кобзар", author = "Тарас Шевченко", correctedQuery = "кобзар")
        setSearchContent(emptyList(), listOf(result), searchQuery = "кобсар")
        compose.onNodeWithText("Можливо, ви шукали: кобзар").assertExists()
        compose.onNodeWithText("Кобзар").assertExists()
    }

    @Test
    fun unrelatedSuggestionsDoNotPretendTheQueryFoundAMatch() {
        setSearchContent(emptyList(), listOf(sourceHit), searchQuery = "unrelated query")
        compose.onNodeWithText("За цим запитом нічого не знайдено").assertExists()
        compose.onNodeWithText("Знайдені книги (1)").assertDoesNotExist()
        compose.onNodeWithText("Схожі результати").assertExists()
        compose.onNodeWithTag("global_search_result_${sourceHit.key}").assertExists()
    }

    @Test
    fun aConfirmedCompositeTitleAndAuthorQueryCountsAsFound() {
        val result = sourceHit.copy(title = "Кобзар", author = "Тарас Шевченко")
        setSearchContent(emptyList(), listOf(result), searchQuery = "Кобзар Шевченко")
        compose.onNodeWithText("Знайдені книги (1)").assertExists()
        compose.onNodeWithText("За цим запитом нічого не знайдено").assertDoesNotExist()
        compose.onNodeWithText("Схожі результати").assertDoesNotExist()
        compose.onNodeWithTag("global_search_result_${result.key}").assertExists()
    }


    @Test
    fun partialResultsKeepDirectAndRelatedCountsSeparate() {
        val hits = listOf("Острів скарбів", "Острів надії", "Море", "Берег", "Океан").mapIndexed { i, title ->
            sourceHit.copy(title = title, mergeKey = "work-$i", catalogWorkId = "work-$i")
        }
        var retries = 0
        setSearchContent(emptyList(), hits, globalError = true, searchQuery = "Острів", onRetrySearch = { retries++ })
        compose.waitForIdle()

        // 2 direct + 3 related rows with a deferred source: the general
        // «Знайдені книги (2)» header would read as the total while five rows
        // are visible, so mixed groups show no general counter.
        compose.onNodeWithTag("search_sources_header").assertDoesNotExist()
        compose.onNodeWithText("Знайдені книги (2)").assertDoesNotExist()
        compose.onNodeWithText("Знайдені книги (5)").assertDoesNotExist()
        hits.forEach { compose.onNodeWithTag("global_search_result_${it.key}").assertExists() }
        compose.onNodeWithText("Схожі результати").assertExists()
        val group = compose.onNodeWithTag("search_group_${R.string.search1826_related}_").fetchSemanticsNode()
        assertEquals("3", group.config[SemanticsProperties.StateDescription])
        // The partial status and retry stay visible for the deferred source.
        compose.onNodeWithText("Результати неповні").assertExists()
        compose.onNodeWithTag("search_retry").assertExists().performClick()
        assertEquals(1, retries)
        compose.onNodeWithText("За цим запитом нічого не знайдено").assertDoesNotExist()
    }

    @Test
    fun failureWithOnlySuggestionsDoesNotReportZeroAsASettledCount() {
        setSearchContent(emptyList(), listOf(sourceHit), globalError = true, searchQuery = "Острів")
        compose.onNodeWithText("Знайдені книги (0)").assertDoesNotExist()
        compose.onNodeWithText("Результати неповні").assertExists()
        compose.onNodeWithTag("global_search_result_${sourceHit.key}").assertExists()
    }
    @Test
    fun visibleSubstringCountsAsDirectWithoutIndexEvidenceOrRelatedGroup() {
        val card = sourceHit.copy(title = "Кобзар", author = "Тарас Шевченко", indexedMatch = false)
        setSearchContent(emptyList(), listOf(card), searchQuery = "обзар")
        compose.onNodeWithText("Знайдені книги (1)").assertExists()
        compose.onNodeWithTag("search_no_results").assertDoesNotExist()
        compose.onNodeWithTag("search_group_${R.string.search1826_related}_").assertDoesNotExist()
        compose.onNodeWithTag("global_search_result_${card.key}").assertExists()
    }

    @Test
    fun visibleAuthorSubstringUsesAuthorGroupAndDirectCountWithoutIndexEvidence() {
        val card = sourceHit.copy(title = "Кобзар", author = "Тарас Шевченко", indexedMatch = false)
        setSearchContent(emptyList(), listOf(card), searchQuery = "евчен")
        compose.onNodeWithText("Знайдені книги (1)").assertExists()
        compose.onNodeWithTag("search_group_${R.string.search1826_author}_${card.author}").assertExists()
        compose.onNodeWithTag("search_group_${R.string.search1826_related}_").assertDoesNotExist()
    }

}
