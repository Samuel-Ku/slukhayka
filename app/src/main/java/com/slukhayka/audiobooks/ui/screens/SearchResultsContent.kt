package com.slukhayka.audiobooks.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics

import androidx.compose.ui.unit.dp
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.metadata.MetadataAssertions
import com.slukhayka.audiobooks.data.search.SearchIndexNormalize
import com.slukhayka.audiobooks.data.search.SearchMatch
import com.slukhayka.audiobooks.data.source.GlobalSearchResult
import com.slukhayka.audiobooks.ui.catalog.CatalogCardActionState
import com.slukhayka.audiobooks.ui.components.SectionHeaderLevel
import com.slukhayka.audiobooks.ui.components.AppSectionHeader
import com.slukhayka.audiobooks.ui.components.BookRow
import com.slukhayka.audiobooks.ui.components.EmptyState
import com.slukhayka.audiobooks.ui.components.MetadataChip
import com.slukhayka.audiobooks.ui.components.formatRowDuration
import com.slukhayka.audiobooks.ui.theme.AppDimens
import com.slukhayka.audiobooks.ui.theme.LocalPaperInkDesign
import com.slukhayka.audiobooks.ui.theme.PaperInkType

/** One query interpretation shared by the count and section grouping. */
internal fun groupSearchResults(
    results: List<GlobalSearchResult>,
    query: String
): Map<Pair<Int, String>, List<GlobalSearchResult>> {
    val emptyQuery = SearchIndexNormalize.searchableTitleField(query).isBlank()
    val fieldMatches = mutableMapOf<Pair<String, Int>, Boolean>()
    fun matches(field: String, position: Int = 0): Boolean = field.isNotBlank() &&
        fieldMatches.getOrPut(field to position) {
            SearchMatch.match(query, if (position == 0) field else "", if (position == 1) field else "",
                if (position == 2) field else "", if (position == 3) field else "") != null
        }
    return results.groupBy { result ->
        val names = (result.narrators + result.narrator).filter(String::isNotBlank).distinct()
        when {
            result.correctedQuery != null -> R.string.search1826_correction to result.correctedQuery.orEmpty()
            emptyQuery || matches(result.title) -> 0 to ""
            matches(result.author, position = 1) -> R.string.search1826_author to result.author
            matches(result.seriesTitle, position = 2) -> R.string.search1826_series to result.seriesTitle
            names.any { matches(it, position = 3) } -> R.string.search1826_narrator to names.first { matches(it, position = 3) }
            result.indexedMatch || SearchMatch.match(query, result.title, result.author,
                result.seriesTitle, names.joinToString(" ")) != null -> 0 to ""
            else -> R.string.search1826_related to ""
        }
    }
}

/**
 * #737 / ADR-0041 — the search surface's two sections, extracted from
 * [HomeScreen] as a stateless `LazyListScope` emitter so their order and
 * their honest empty states are testable without a ViewModel:
 *
 * 1. «У вашій медіатеці» — the listener's own rows, always first, offline.
 * 2. «Знайдені книги» — the local index preview, supplemented by every source;
 *    this is the only surface that renders a live source card directly.
 *
 * A source hit is imported through the ordinary door on tap (the caller's
 * [onOpenGlobalResult] rides the catalog-card coordinator). The big
 * «Нічого не знайдено» state appears exactly once, and only when the whole
 * search is honestly empty — not under a local header while live results
 * are already on screen.
 */
fun LazyListScope.searchResultsContent(
    localBooks: List<AudiobookEntity>,
    globalResults: List<GlobalSearchResult>,
    liveSearchActive: Boolean,
    isGlobalLoading: Boolean,
    globalError: Boolean,
    onOpenLocalBook: (AudiobookEntity) -> Unit,
    onPlayLocalBook: (AudiobookEntity) -> Unit,
    onOpenGlobalResult: (GlobalSearchResult) -> Unit,
    catalogCardActionState: CatalogCardActionState,
    onOpenCatalogBrowser: () -> Unit,
    onPreflightGlobalResult: (GlobalSearchResult) -> Unit,
    onRetrySearch: (() -> Unit)? = null,
    searchQuery: String = "",
    resultGroups: Map<Pair<Int, String>, List<GlobalSearchResult>> = groupSearchResults(globalResults, searchQuery)
) {
    val directCount = resultGroups.filterKeys { it.first != R.string.search1826_related }.values.sumOf { it.size }
    val relatedCount = resultGroups.filterKeys { it.first == R.string.search1826_related }.values.sumOf { it.size }
    val onlyRelated = liveSearchActive && directCount == 0 && globalResults.isNotEmpty() &&
        !isGlobalLoading && !globalError && localBooks.isEmpty()
    val localEmpty = localBooks.isEmpty()
    // The live lane has settled on a real, honest zero (no spinner, no error).
    val liveSettledEmpty = liveSearchActive && globalResults.isEmpty() && !isGlobalLoading && !globalError
    // Nothing to show anywhere: without this the local and live empty states
    // would stack into two "nothing found" messages.
    val nothingAnywhere = localEmpty && (!liveSearchActive || liveSettledEmpty)

    if (nothingAnywhere || onlyRelated) {
        // F33 — one canonical empty state, not six blocks: no counted
        // «У вашій медіатеці (0)» / «Знайдені книги (0)» headers above a
        // second «нічого не знайдено», and no placeholder glyph — the
        // direction states an absence in type (Literata 20 + Meta), not with
        // an icon standing for something that is not there.
        item(key = "search_no_results") {
            EmptyState(
                title = stringResource(R.string.search1826_no_results),
                body = stringResource(R.string.search1826_no_results_hint),
                modifier = Modifier
                    .testTag("search_no_results")
                    .semantics(mergeDescendants = true) {
                        liveRegion = LiveRegionMode.Polite
                    }
            )
        }
        if (nothingAnywhere) return
    }

    if (!onlyRelated) {
        item(key = "library_results_header") {
            // #885 (wave 2) — one canonical header instead of a private twin.
            // A paper empty library renders no counted «(0)» header above the
            // honest empty line (the row itself is the absence, not a count).
            if (!localEmpty || !LocalPaperInkDesign.current) {
                AppSectionHeader(
                    title = stringResource(R.string.home_library_results, localBooks.size),
                    level = SectionHeaderLevel.SECTION,
                    modifier = Modifier.testTag("search_library_header")
                )
            }
        }
        if (localEmpty) {
            // `nothingAnywhere` already returned above, so this branch only runs
            // when live results or a live status exist beside an empty library.
            item(key = "library_results_empty") {
                Text(
                    text = stringResource(R.string.home_library_no_matches),
                    style = if (LocalPaperInkDesign.current) PaperInkType.Meta else MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .testTag("search_library_empty")
                )
            }
        } else {
            items(localBooks, key = { it.id }) { book ->
                BookRow(
                    book = book,
                    onClick = { onOpenLocalBook(book) },
                    onPlayClick = { onPlayLocalBook(book) }
                )
            }
        }

    }
    if (liveSearchActive) {
        // #1553 — the count is a FACT, never a progress hint: while the live
        // search is in flight the header would read «Знайдені книги (0)» right
        // next to «Шукаємо в усіх джерелах» (ADR-0014; web already waits for
        // settlement). The status and the results below must stay visible.
        // Mixed direct + related groups also omit the general counter: it
        // counts only direct matches while the list below includes «схожі».
        if (!isGlobalLoading && !onlyRelated && directCount > 0 && relatedCount == 0) {
            item(key = "all_sources_header") {
                AppSectionHeader(
                    title = stringResource(R.string.home_all_sources, directCount),
                    level = SectionHeaderLevel.SECTION,
                    modifier = Modifier.testTag("search_sources_header")
                )
            }
        }
        if (isGlobalLoading || globalError || globalResults.isEmpty()) {
            item(key = "all_sources_status") {
                GlobalSearchStatus(
                    isLoading = isGlobalLoading,
                    hasError = globalError,
                    resultsEmpty = globalResults.isEmpty()
                )
                if (globalError && onRetrySearch != null) {
                    TextButton(
                        onClick = onRetrySearch,
                        modifier = Modifier.padding(horizontal = 16.dp).testTag("search_retry")
                    ) { Text(stringResource(R.string.home_search_retry)) }
                }
            }
        }
        for ((group, results) in resultGroups) {
            if (group.first != 0) {
                item(key = "search_group_${group.first}_${group.second}") {
                    AppSectionHeader(
                        title = stringResource(group.first, group.second),
                        level = SectionHeaderLevel.SECTION,
                        modifier = Modifier.testTag("search_group_${group.first}_${group.second}").semantics {
                            if (group.first == R.string.search1826_related) stateDescription = results.size.toString()
                        }
                    )
                }
            }
            items(results, key = { "search_work_${it.key}" }) { result ->
                // #567 v1.4 C3/C4 (ADR-0033): the result row IS the canonical
                // BookRow, built here directly — the named wrapper that used to
                // carry this row (a sixth row style) is gone. Language and
                // provenance chips ride the badges slot; the honest action status
                // stays under the row through CatalogCardStatus.
                LaunchedEffect(result.key) { onPreflightGlobalResult(result) }
                val narrator = result.narrators.mapNotNull(MetadataAssertions::normalizeClaimedText)
                    .distinct().joinToString(", ").ifBlank {
                        MetadataAssertions.normalizeClaimedText(result.narrator).orEmpty()
                    }.takeIf { it.isNotBlank() }
                val knownLanguages = (listOf(result.language) + result.sources.map { it.language })
                    .filter { it.isNotBlank() }.distinct()
                val paperInk = LocalPaperInkDesign.current
                BookRow(
                    title = result.title,
                    coverUrl = result.coverImageUrl,
                    author = result.author.takeIf { it.isNotBlank() },
                    // Spec-30 T2 (#217): the resolved duration when one is known
                    // (the local database or the shared metadata cache).
                    stats = result.durationSeconds?.takeIf { it > 0L }?.let { formatRowDuration(it) },
                    badges = if (paperInk) null else {
                        {
                            // Spec-45 (#405) T7 (#495): the card's rendition language —
                            // one EN/UA chip; unknown renders nothing (US3).
                            knownLanguages.forEach { language ->
                                MetadataChip(language = language)
                                Spacer(modifier = Modifier.width(AppDimens.SpaceXs))
                            }
                            // Spec-10 T4: which source(s) carry a book.
                            result.sources.forEach { source ->
                                MetadataChip(source = source.sourceName)
                                Spacer(modifier = Modifier.width(AppDimens.SpaceXs))
                            }
                        }
                    },
                    rowVerticalAlignment = if (paperInk) Alignment.Top else Alignment.CenterVertically,
                    footnoteInColumn = true,
                    footnote = {
                        if (narrator != null) {
                            Text(
                                text = stringResource(
                                    R.string.book_detail_narrator_label,
                                    narrator
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (paperInk) {
                            FlowRow(
                                modifier = Modifier.fillMaxWidth().padding(top = AppDimens.SpaceXs),
                                horizontalArrangement = Arrangement.spacedBy(AppDimens.SpaceXs),
                                verticalArrangement = Arrangement.spacedBy(AppDimens.SpaceXs),
                            ) {
                                knownLanguages.forEach { language -> MetadataChip(language = language) }
                                result.sources.forEach { source -> MetadataChip(source = source.sourceName) }
                            }
                        }
                    },
                    contentDescription = stringResource(R.string.a11y_open_work, result.title),
                    onClick = { onOpenGlobalResult(result) },
                    testTag = "global_search_result_${result.key}"
                )
                CatalogCardStatus(result.key, catalogCardActionState, onOpenCatalogBrowser)
            }
        }
    }

}

