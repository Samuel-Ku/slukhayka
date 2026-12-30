package com.slukhayka.audiobooks.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.itemContentType
import androidx.paging.compose.itemKey
import com.slukhayka.audiobooks.data.LanguageCode
import com.slukhayka.audiobooks.data.catalog.CatalogBook
import com.slukhayka.audiobooks.data.catalog.CatalogSection
import com.slukhayka.audiobooks.data.catalog.CatalogSectionId
import com.slukhayka.audiobooks.data.collections.CollectionMatcher
import com.slukhayka.audiobooks.data.db.GenreFacetOption
import com.slukhayka.audiobooks.data.db.WorkFeedRow
import com.slukhayka.audiobooks.data.entries.LibraryNewArrival
import com.slukhayka.audiobooks.data.metadata.EditionDurationPolicy
import com.slukhayka.audiobooks.data.metadata.EditionDurationSummary
import com.slukhayka.audiobooks.data.recommend.RecommendationEngine
import com.slukhayka.audiobooks.data.personbookmarks.PersonNewArrivals
import com.slukhayka.audiobooks.data.source.GlobalSearchResult
import com.slukhayka.audiobooks.data.source.visibleInContentLanguages
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.ui.PeopleKind
import com.slukhayka.audiobooks.ui.MainViewModel
import com.slukhayka.audiobooks.ui.catalog.CatalogCardAction
import com.slukhayka.audiobooks.ui.catalog.CatalogCardActionState
import com.slukhayka.audiobooks.ui.catalog.CatalogCardFailure
import com.slukhayka.audiobooks.ui.components.AppSectionHeader
import com.slukhayka.audiobooks.ui.components.BookRow
import com.slukhayka.audiobooks.ui.components.CycleCard
import com.slukhayka.audiobooks.ui.components.EmptyState
import com.slukhayka.audiobooks.ui.components.MetadataChip
import com.slukhayka.audiobooks.ui.components.NavigationChip
import com.slukhayka.audiobooks.ui.components.OpenWebSourceRow
import com.slukhayka.audiobooks.ui.components.PosterCard
import com.slukhayka.audiobooks.ui.icons.PaperInkIconSizes
import com.slukhayka.audiobooks.ui.icons.PaperInkIcons
import com.slukhayka.audiobooks.ui.theme.AppDimens
import com.slukhayka.audiobooks.ui.theme.LocalPaperInkDesign
import com.slukhayka.audiobooks.ui.theme.PaperInkDimens
import com.slukhayka.audiobooks.ui.theme.PaperInkType
import kotlinx.coroutines.launch

/**
 * spec-28 (#203) — the Огляд feed body, extracted from HomeScreen as a
 * stateless `LazyListScope` emitter so the block order (spec-28 lines
 * 150-153, amended by spec-39) is testable and snapshot-pinned:
 *
 * search → quick navigation → «Для вас» → «Відкрити нове» → sticky controls
 * → endless Work feed. The two group headings carry more visual weight than
 * their individual shelf headings; curated content stays above the feed.
 * Curated content sits above the endless feed; the feed is the final
 * element of the screen. The inline «Колекції» blocks (ADR-0017 closing
 * pass, #203) sit AFTER the 4read sections: they now have a dedicated index
 * screen (US-12, #190), so they must not occupy the marquee position and
 * push the first curated shelf below the fold. The spec-39 shelf takes the
 * position right after the genres — the most personal content leads — and
 * the editorial 4read «Цикли» row hides while it does (a recorded amendment
 * of the spec-28 order line, spec-39 Р1/Р7).
 */
@OptIn(ExperimentalFoundationApi::class)
fun LazyListScope.homeFeedContent(
    isCatalogLoading: Boolean,
    hasLibraryBooks: Boolean,
    sections: List<CatalogSection>,
    genreFacetOptions: List<GenreFacetOption>,
    collections: List<CollectionMatcher.MatchedCollection>,
    newArrivals: List<LibraryNewArrival>,
    // #523 — collective source blocks; empty until a block is observed.
    collectiveBlocks: List<com.slukhayka.audiobooks.data.collective.CollectiveFeedBlock> = emptyList(),
    onOpenCollectiveCard: (com.slukhayka.audiobooks.data.collective.CollectiveBlockCard) -> Unit = {},
    peopleNewArrivals: PersonNewArrivals.CatalogProjection = PersonNewArrivals.CatalogProjection(emptyList(), emptySet()),
    recommendedBooks: List<RecommendationEngine.Recommendation>,
    recommendationsReady: Boolean = true,
    personalCycles: List<com.slukhayka.audiobooks.ui.library.PersonalCycle>,
    similarCycles: List<com.slukhayka.audiobooks.ui.library.SimilarCycle> = emptyList(),
    shortBooks: List<CatalogBook>,
    longBooks: List<CatalogBook>,
    workFeedItems: LazyPagingItems<WorkFeedRow>,
    feedGenreFilters: Set<String>,
    feedSortByTitle: Boolean,
    contentLanguages: Set<String>? = null,
    onOpenContentLanguages: () -> Unit = {},
    onRefreshCatalog: () -> Unit,
    onGoToLibrary: () -> Unit,
    onOpenTop100: () -> Unit,
    onOpenPeople: (PeopleKind) -> Unit,
    onOpenSeriesIndex: () -> Unit,
    onOpenCollectionsIndex: () -> Unit,
    onOpenSeries: (title: String, url: String) -> Unit,
    onMarkPeopleNewArrivalsSeen: () -> Unit = {},
    onOpenRecommendedBook: (candidateId: String) -> Unit,
    onOpenWorkFeedRow: (WorkFeedRow) -> Unit,
    onBookClick: (String) -> Unit,
    onSetFeedGenreFilters: (Set<String>) -> Unit,
    onSetFeedSortByTitle: (Boolean) -> Unit,
    feedSharedLibraryOnly: Boolean = false,
    onSetFeedSharedLibraryOnly: (Boolean) -> Unit = {},
    feedDurationFilters: Set<String> = emptySet(),
    onSetFeedDurationFilters: (Set<String>) -> Unit = {},
    onOpenFeedFilters: (() -> Unit)? = null,
    feedFilterTriggerModifier: Modifier = Modifier,
    onOpenWebSource: (() -> Unit)? = null,
    // Spec-51 (#1507): the «Добірки слухачів» rail is curated content, so it
    // must render BEFORE the endless feed. The slot keeps its placement in
    // this file (and therefore in the order test) while HomeScreen supplies
    // the rail's data and callbacks.
    publicCollectionsRail: (@Composable () -> Unit)? = null,
    onRecommendationFeedback: (RecommendationEngine.Recommendation, String) -> Unit = { _, _ -> },
    showRecommendationConsent: Boolean = false,
    onOpenRecommendationConsent: () -> Unit = {},
    onDeclineRecommendationConsent: () -> Unit = {},
    recommendationDisclosureTriggerModifier: Modifier = Modifier,
    onPlayWorkFeedRow: (WorkFeedRow) -> Unit = onOpenWorkFeedRow,
    catalogCardActionState: CatalogCardActionState = CatalogCardActionState.Idle,
    onCancelCatalogCardAction: () -> Unit = {},
    onOpenCatalogBrowser: () -> Unit = {},
    onPreflightGlobalSearchResult: (GlobalSearchResult) -> Unit = {},
    onPreflightCatalogBook: (CatalogBook) -> Unit = {},
    onRecommendationShown: (String) -> Unit = {},
    onPreflightWorkFeedRow: (WorkFeedRow) -> Unit = {},
    onOpenGlobalSearchResult: (GlobalSearchResult) -> Unit = { result -> onBookClick(result.key) },
    onOpenCatalogBook: (CatalogBook) -> Unit = { onBookClick(it.id) },
    // F5 — the rare «update available» row is supplied by the screen and
    // emitted below the first curated shelf, never above the search row.
    updateBanner: (@Composable () -> Unit)? = null,
    showCollections: Boolean = true,
    navigationPinned: Boolean = false,
    showCatalog: Boolean = true,
    catalogLanguages: Set<String> = emptySet(),
    hideFinished: Boolean = false,
    includeUnknown: Boolean = false,
    onResetAllFilters: (() -> Unit)? = null,
    completedWorkKeys: Set<String> = emptySet(),
    previewLanguages: Set<String> = emptySet(),
    onOpenDiscoveryCollection: ((String, List<DiscoveryCollectionBook>, (DiscoveryCollectionBook) -> Unit) -> Unit)? = null,
    onOpenCycleCollection: ((String, List<com.slukhayka.audiobooks.data.catalog.CatalogSeries>) -> Unit)? = null
) {
    // Loading spinner while the catalogue syncs on a fresh start.
    if (isCatalogLoading && !hasLibraryBooks && sections.isEmpty() && workFeedItems.itemCount == 0) {
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(48.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.semantics(mergeDescendants = true) {
                        liveRegion = LiveRegionMode.Polite
                    }
                ) {
                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = stringResource(R.string.a11y_catalogue_loading),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }

    // #1509 / #1624 — the feed's own terminal states read these two; they are
    // declared here because the empty-catalogue gate below needs them too (see
    // WHY THE CATALOGUE STATE IS CONDITIONAL).
    val feedRefresh = workFeedItems.loadState.refresh
    val feedFiltersActive = feedGenreFilters.isNotEmpty() ||
        feedDurationFilters.isNotEmpty() || feedSharedLibraryOnly || catalogLanguages.isNotEmpty() || hideFinished

    // Empty catalogue (first run, no network): actionable state.
    //
    // #1766 REVIEW REGRESSION — "the catalogue is empty" may only be claimed
    // when there is genuinely NOTHING to show. `sections.isEmpty() &&
    // !hasLibraryBooks` is NOT that condition: the endless work feed is a
    // separate pager over the union catalogue, so it can hold rows while the
    // curated sections are empty and the listener owns no books. Emitting a
    // viewport-sized state in front of those rows pushed the sticky
    // `WorkFeedFilters` toolbar (and every feed row) out of the first screen —
    // the toolbar was never composed, so a tap could not find it
    // (`WorkFeedFilterWiringTest`; CI leg «Room native SDK 36»).
    //
    // So the state is emitted only when the feed is RESTING-EMPTY as well, and
    // it is NOT emitted while the feed is loading, failed, or emptied by a
    // filter: those are the feed's own terminal states (spinner / refresh-error
    // / «filter matched nothing»), not evidence of an empty catalogue. When the
    // state IS genuine it is the only content, so giving it the viewport is
    // honest; the nav row below stays reachable by scrolling.
    //
    // NAMED LIMIT: the item starts BELOW the PRECEDING HomeHeader, so its centre
    // sits one header below the window's centre (unlike Listen/Friends, which
    // centre in a page Column under their header). It is also not the feed's
    // last content — the catalogue nav row (and the feed's own terminal state)
    // follow — so the empty page scrolls with them, it does not own the screen.
    val catalogGenuinelyEmpty = feedRefresh is LoadState.NotLoading &&
        workFeedItems.itemCount == 0 &&
        !feedFiltersActive
    if (!isCatalogLoading && sections.isEmpty() && !hasLibraryBooks && catalogGenuinelyEmpty) {
        item {
            // #1766 — the state is handed a whole viewport, so it centres
            // instead of leaving the bottom two thirds of the page dead.
            EmptyCatalogState(
                onRefreshClick = onRefreshCatalog,
                onImportClick = onGoToLibrary,
                modifier = Modifier.fillParentMaxSize(),
            )
        }
    }

    // F5 — the update banner is a rare action, so it rides BELOW the first
    // curated shelf instead of above the search row (spec §4: a rare action
    // never stands first). Emitted once, at the first shelf that renders; the
    // caller passes null when everything is current.
    var updateBannerEmitted = false
    fun emitUpdateBanner() {
        if (updateBannerEmitted) return
        updateBannerEmitted = true
        updateBanner?.let { banner ->
            item(key = "app_update_banner") { banner() }
        }
    }

    // Connect legacy shelf aliases only through explicit, unambiguous Work ownership.
    val identityClaims = mutableMapOf<String, MutableSet<String>>()
    fun claimIdentity(result: GlobalSearchResult) {
        val workId = result.catalogWorkId?.takeIf(String::isNotBlank) ?: return
        (listOf(workId, result.mergeKey) + result.sources.map { it.url })
            .filter(String::isNotBlank).forEach { alias -> identityClaims.getOrPut(alias) { mutableSetOf() }.add(workId) }
    }
    collections.flatMap { it.books }.forEach(::claimIdentity)
    peopleNewArrivals.results.forEach(::claimIdentity)
    newArrivals.forEach { claimIdentity(it.book.discoveryResult()) }
    (sections.flatMap { it.books } + shortBooks + longBooks).forEach { claimIdentity(it.discoveryResult()) }
    val canonicalIdentities = identityClaims.mapNotNull { (alias, owners) ->
        owners.singleOrNull()?.let { alias to it }
    }.toMap()
    fun previewIdentity(key: String) = canonicalIdentities[key] ?: key
    fun eligible(key: String) = !hideFinished ||
        (key !in completedWorkKeys && previewIdentity(key) !in completedWorkKeys)
    val previewedWorks = mutableSetOf<String>()
    fun <T> preview(books: List<T>, key: (T) -> String): List<T> {
        val eligible = books.asSequence().filter { eligible(key(it)) }
        val unseen = eligible.filter { previewedWorks.add(previewIdentity(key(it))) }.take(12).toList()
        return if (onOpenDiscoveryCollection == null) unseen.ifEmpty { eligible.take(3).toList() } else unseen
    }
    fun <T> hasEligible(books: List<T>, key: (T) -> String): Boolean =
        books.any { eligible(key(it)) }
    if (showCollections) {
    // Catalogue navigation — the site's header menu: Рейтинг,
    // Виконавці (narrators) and Автори (authors), plus the spec-28
    // «Серії» (#189) and «Колекції» (#190) indexes. ADR-0018: these
    // NAVIGATE, so they are NavigationChips (filled, no outline) —
    // never filter-shaped chips. They follow the search row directly: a
    // separate «Швидкі переходи» caption above five self-describing chips was
    // pure chrome (F5), so it is gone.
    if (!navigationPinned) item {
        CatalogNavRow(
            onTop100Click = onOpenTop100,
            onPeopleClick = onOpenPeople,
            onSeriesClick = onOpenSeriesIndex,
            onCollectionsClick = onOpenCollectionsIndex
        )
    }

    // F19 — one heading level: screen → section → card. The old GROUP headers
    // («Для вас», «Відкрити нове») repeated that level without adding
    // information (and «Відкрити нове» stood right above «Новинки» with no
    // element between them), so only real shelves are headings now. An empty
    // group renders nothing at all; while the personal shelves are still being
    // computed, one quiet line says so.
    val hasForYouContent = personalCycles.isNotEmpty() ||
        similarCycles.isNotEmpty() || recommendedBooks.isNotEmpty() || showRecommendationConsent
    if (!hasForYouContent && !recommendationsReady) {
        item {
            Text(
                text = stringResource(R.string.home_personal_picks_loading),
                style = PaperInkType.Meta,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(
                    horizontal = PaperInkDimens.SpacePage,
                    vertical = PaperInkDimens.SpaceSm,
                )
            )
        }
    }

    // Spec-39 T1 (#261): «Ваші цикли» — the listener's own cycles, built
    // purely from the local base (no network, no loading states). It starts
    // the «Для вас» group; while it renders, the editorial 4read «Цикли»
    // shelf below is skipped (gradual replacement, spec-39 Р1).
    if (personalCycles.isNotEmpty()) {
        item {
            val title = stringResource(R.string.feed_your_cycles)
            OverviewShelfHeader(title, onOpenCycleCollection?.let { open -> { open(title, personalCycles.map { com.slukhayka.audiobooks.data.catalog.CatalogSeries(it.title, it.url, it.coverImageUrl) }) } } ?: onOpenSeriesIndex)
        }
        item {
            LazyRow(
                contentPadding = PaddingValues(horizontal = PaperInkDimens.SpacePage),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(personalCycles, key = { it.url }) { cycle ->
                    // v1.4 C2 (ADR-0033): the card IS the canonical CycleCard.
                    // The subtitle slot carries the honest «Прослухано X із Y»
                    // line — only real numbers (ADR-0014) — or the engine's
                    // reason chip for the similar tier.
                    CycleCard(
                        title = cycle.title,
                        coverUrl = cycle.coverImageUrl,
                        onClick = { onOpenSeries(cycle.title, cycle.url) },
                        subtitle = when {
                            cycle.reasonTitle != null -> stringResource(R.string.home_cycle_similar, cycle.reasonTitle)
                            cycle.totalCount > 0 -> stringResource(R.string.home_cycle_progress, cycle.listenedCount, cycle.totalCount)
                            else -> null
                        },
                        subtitleIsReason = cycle.reasonTitle != null,
                        testTag = "personal_cycle_${cycle.url.hashCode()}"
                    )
                }
            }
        }
        emitUpdateBanner()
    }

    // Spec-39 T2 (#262): «схожі цикли» — the recommendation engine's top
    // picks lifted to serial identity, own cycles excluded. Same card form
    // as «Ваші цикли», the magnet line is the reason chip («схоже на X»).
    // Best-effort: an empty tier renders nothing at all.
    if (similarCycles.isNotEmpty()) {
        item {
            val title = stringResource(R.string.feed_similar_cycles)
            OverviewShelfHeader(title, onOpenCycleCollection?.let { open -> { open(title, similarCycles.map { com.slukhayka.audiobooks.data.catalog.CatalogSeries(it.title, it.url, it.coverImageUrl) }) } } ?: onOpenSeriesIndex)
        }
        item {
            LazyRow(
                contentPadding = PaddingValues(horizontal = PaperInkDimens.SpacePage),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(similarCycles, key = { it.url }) { cycle ->
                    // v1.4 C2 (ADR-0033): the same canonical CycleCard; the
                    // magnet line is the engine's reason chip («схоже на X»)
                    // instead of a progress count (ADR-0014: only real data).
                    CycleCard(
                        title = cycle.title,
                        coverUrl = cycle.coverImageUrl,
                        onClick = { onOpenSeries(cycle.title, cycle.url) },
                        subtitle = stringResource(R.string.home_cycle_similar, cycle.reasonTitle),
                        subtitleIsReason = true,
                        testTag = "similar_cycle_" + cycle.url.hashCode()
                    )
                }
            }
        }
        emitUpdateBanner()
    }

    // Spec-19 Track A: «Рекомендовано для вас» — on-device, local
    // only. Each card carries a reason chip («схоже на X»); tapping
    // opens the book page through the same identity resolution as
    // any other Огляд row (import the Work, then the native page).
    val recommendedPreview = preview(recommendedBooks) { com.slukhayka.audiobooks.data.merge.MergeKey.keyFor(it.candidate.title, it.candidate.author).ifBlank { it.candidate.id } }
    if (hasEligible(recommendedBooks) { com.slukhayka.audiobooks.data.merge.MergeKey.keyFor(it.candidate.title, it.candidate.author).ifBlank { it.candidate.id } }) {
        item {
            val title = stringResource(R.string.feed_recommended_for_you)
            OverviewShelfHeader(title, onOpenDiscoveryCollection?.let { open -> {
                open(title, recommendedBooks.map { rec -> DiscoveryCollectionBook(
                    GlobalSearchResult(title = rec.candidate.title, author = rec.candidate.author,
                        mergeKey = com.slukhayka.audiobooks.data.merge.MergeKey.keyFor(rec.candidate.title, rec.candidate.author), coverImageUrl = rec.candidate.coverImageUrl, sources = emptyList()),
                    memberKey = rec.candidate.id,
                    genres = rec.candidate.genre.split(" · ", ",", ";").filter { it.isNotBlank() }.toSet())
                }) { member -> onOpenRecommendedBook(member.key) }
            } }, collapsedCount = recommendedBooks.size.takeIf { recommendedPreview.isEmpty() })
        }
        if (recommendedPreview.isNotEmpty()) item {
            // One featured recommendation at a time. Leave the leading edge of
            // the next jacket visible to signal horizontal navigation.
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val inset = PaperInkDimens.SpacePage
                val shelfIds = recommendedBooks.map { it.candidate.id }
                val peek = if (recommendedPreview.size > 1 && maxWidth >= 350.dp) 28.dp else 0.dp
                val width = (maxWidth - inset * 2 - peek).coerceIn(1.dp, 420.dp)
                val rail = androidx.compose.foundation.lazy.rememberLazyListState()
                LazyRow(
                    state = rail,
                    flingBehavior = androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior(
                        lazyListState = rail,
                        snapPosition = androidx.compose.foundation.gestures.snapping.SnapPosition.Start,
                    ),
                    contentPadding = PaddingValues(horizontal = inset),
                    horizontalArrangement = Arrangement.spacedBy(PaperInkDimens.SpaceLg),
                ) {
                    items(recommendedPreview, key = { it.candidate.id }) { rec ->
                        RecommendedBookCard(
                            rec = rec,
                            modifier = Modifier.width(width),
                            onClick = { onOpenRecommendedBook(rec.candidate.id) },
                            actionState = catalogCardActionState,
                            onOpenBrowser = onOpenCatalogBrowser,
                            shelfIds = shelfIds,
                            onShown = { onRecommendationShown(rec.candidate.id) },
                            onFeedback = { kind -> onRecommendationFeedback(rec, kind) }
                        )
                    }
                }
            }
        }
        emitUpdateBanner()
    }
    if (showRecommendationConsent) {
        item(key = "recommendation_consent_card") {
            // F6 — no generic M3 `ElevatedCard` on the paper root: the consent
            // prompt is the same quiet page surface as every other paper card.
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = PaperInkDimens.SpacePage),
                shape = RoundedCornerShape(PaperInkDimens.RadiusMedium),
                color = MaterialTheme.colorScheme.surface,
            ) {
                Column(Modifier.padding(PaperInkDimens.SpaceLg)) {
                    Text(
                        stringResource(R.string.feed_help_recommendations),
                        style = PaperInkType.RowTitle,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        stringResource(R.string.feed_recommendation_consent_body),
                        style = PaperInkType.Meta,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = onDeclineRecommendationConsent) {
                            Text(
                                stringResource(R.string.recommendation_disclosure_decline),
                                style = PaperInkType.Label,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(
                            onClick = onOpenRecommendationConsent,
                            modifier = recommendationDisclosureTriggerModifier
                        ) {
                            Text(
                                stringResource(R.string.feed_more),
                                style = PaperInkType.Label,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        }
        emitUpdateBanner()
    }

    val peoplePreview = preview(peopleNewArrivals.results) { it.key }
    if (hasEligible(peopleNewArrivals.results) { it.key }) {
        item {
            PeopleNewArrivalsRail(
                results = peoplePreview,
                newCount = peopleNewArrivals.count,
                onBookClick = onOpenGlobalSearchResult,
                onMarkSeen = onMarkPeopleNewArrivalsSeen,
                onShowAll = onOpenDiscoveryCollection?.let { open ->
                    val title = stringResource(R.string.home_people_new_arrivals);
                    { open(title, peopleNewArrivals.results.map { DiscoveryCollectionBook(it) }, { member -> onOpenGlobalSearchResult(member.result) }) }
                }
            )
        }
        emitUpdateBanner()
    }

    // ADR-0041 / #733: «Новинки» — the one library-first new-arrivals rail:
    // the Медіатека's newest imports, one card per Work with the source badge
    // it was imported from. Tapping opens the book the listener already owns;
    // no live source is rendered here (the «Новинки» catalogue section below
    // is still skipped so nothing duplicates the rail).
    val arrivalsPreview = preview(newArrivals) { it.book.discoveryResult().key }
    if (hasEligible(newArrivals) { it.book.discoveryResult().key }) {
        item {
            NewArrivalsRail(
                arrivals = arrivalsPreview,
                totalCount = newArrivals.size,
                onBookClick = { book -> onBookClick(book.id) },
                onShowAll = onOpenDiscoveryCollection?.let { open ->
                    val title = stringResource(R.string.home_new_arrivals);
                    { open(title, newArrivals.map { DiscoveryCollectionBook(it.book.discoveryResult(), memberKey = it.book.id, genres = it.book.genre.split(" · ", ",", ";").filter(String::isNotBlank).toSet()) }) { member ->
                        newArrivals.firstOrNull { it.book.id == member.key }?.let { onBookClick(it.book.id) }
                    } }
                }
            )
        }
        emitUpdateBanner()
    }

    // #523 — collective blocks: a locally persisted source snapshot rendered
    // with its provenance, refreshed stale-while-revalidate (one lease owner,
    // one page; everyone else reads the last good snapshot).
    collectiveBlocks.forEach { block ->
        val blockPreview = preview(block.cards) { com.slukhayka.audiobooks.data.merge.MergeKey.keyFor(it.title, it.author).ifBlank { it.sourceUrl } }
        if (!hasEligible(block.cards) { com.slukhayka.audiobooks.data.merge.MergeKey.keyFor(it.title, it.author).ifBlank { it.sourceUrl } }) return@forEach
        item(key = "collective_block_${block.blockKey}") {
            CollectiveBlockRail(block = block.copy(cards = blockPreview), totalCount = block.cards.size, onCardClick = onOpenCollectiveCard,
                onShowAll = onOpenDiscoveryCollection?.let { open -> {
                    open(block.name, block.cards.map { card -> DiscoveryCollectionBook(GlobalSearchResult(
                        title = card.title, author = card.author,
                        mergeKey = com.slukhayka.audiobooks.data.merge.MergeKey.keyFor(card.title, card.author),
                        coverImageUrl = card.coverUrl,
                        sources = listOf(com.slukhayka.audiobooks.data.source.GlobalSearchSource(card.sourceId,
                            com.slukhayka.audiobooks.data.source.sourceDisplayName(card.sourceId), card.sourceUrl))
                    )) }, { member -> onOpenGlobalSearchResult(member.result) })
                } })
        }
        emitUpdateBanner()
    }

    // spec-18 T3: «За тривалістю» — «Короткі» and «Довгі» cover rows
    // fed by the bucketed duration rows. Hidden entirely when no book
    // has a known duration yet; the rows grow as durations arrive.
    val shortPreview = preview(shortBooks) { it.discoveryResult().key }
    val longPreview = preview(longBooks) { it.discoveryResult().key }
    val hasShort = hasEligible(shortBooks) { it.discoveryResult().key }
    val hasLong = hasEligible(longBooks) { it.discoveryResult().key }
    if (hasShort || hasLong) item {
        DurationSection(
            shortBooks = if (hasShort) shortBooks else emptyList(),
            longBooks = if (hasLong) longBooks else emptyList(),
            shortPreview = shortPreview,
            longPreview = longPreview,
            onBookClick = onBookClick,
            onOpenClick = onOpenCatalogBook,
            actionState = catalogCardActionState,
            onOpenBrowser = onOpenCatalogBrowser,
            onPreflight = onPreflightCatalogBook,
            onShowAll = onOpenDiscoveryCollection?.let { open -> { title, books ->
                open(title, books.map { DiscoveryCollectionBook(it.discoveryResult()) }, { member -> onOpenGlobalSearchResult(member.result) })
            } }
        )
    }
    emitUpdateBanner()

    // Catalogue rows parsed from the 4read.org homepage. Spec-9: the
    // Continue-Listening card moved to the Слухати tab. Spec-28
    // (#192): the «Новинки» section is superseded by the cross-source
    // rail above — 4read's new arrivals must appear exactly once.
    sections.forEach { section ->
        // Spec-28 (#197): the skip matches the typed section id — a
        // rename of the section title in the parser can never render
        // 4read's new arrivals twice (rail + section row).
        if (section.id == CatalogSectionId.NEW_ARRIVALS) return@forEach
        // Spec-39 Р1: while «Ваші цикли» renders above, the editorial
        // 4read «Цикли» row is noise — skipped by typed id, same doctrine.
        if (section.id == CatalogSectionId.SERIES && personalCycles.isNotEmpty()) return@forEach
        val sectionPreview = preview(section.books) { it.discoveryResult().key }
        if (hasEligible(section.books) { it.discoveryResult().key }) {
            item {
                OverviewShelfHeader(section.title, onOpenDiscoveryCollection?.let { open -> {
                    open(section.title, section.books.map { DiscoveryCollectionBook(it.discoveryResult()) }, { member -> onOpenGlobalSearchResult(member.result) })
                } }, collapsedCount = section.books.size.takeIf { sectionPreview.isEmpty() })
            }
            if (sectionPreview.isNotEmpty()) item {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = PaperInkDimens.SpacePage),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(sectionPreview, key = { it.id.ifBlank { it.url } }) { book ->
                        // v1.4 C2 (ADR-0033): the canonical PosterCard with the
                        // per-surface action host.
                        PosterCard(
                            title = book.title,
                            author = book.author.takeIf { it.isNotBlank() },
                            coverUrl = book.coverImageUrl,
                            onClick = { onOpenCatalogBook(book) },
                            duration = if (book.totalDurationSeconds > 0L) {
                                MainViewModel.formatTime(book.totalDurationSeconds)
                            } else {
                                null
                            },
                            preflightKey = book.id,
                            onPreflight = { onPreflightCatalogBook(book) },
                            testTag = "catalog_book_${book.id}",
                            actionHost = { CatalogCardStatus(book.id, catalogCardActionState, onOpenCatalogBrowser) }
                        )
                    }
                }
            }
            emitUpdateBanner()
        }
        if (section.series.isNotEmpty()) {
            item {
                OverviewShelfHeader(section.title, onOpenCycleCollection?.let { open -> { open(section.title, section.series) } } ?: onOpenSeriesIndex)
            }
            item {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = PaperInkDimens.SpacePage),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(section.series, key = { it.url }) { series ->
                        // v1.4 C2 (ADR-0033): the canonical CycleCard.
                        CycleCard(
                            title = series.title,
                            coverUrl = series.coverImageUrl,
                            onClick = { onOpenSeries(series.title, series.url) },
                            testTag = "catalog_series_${series.url.hashCode()}"
                        )
                    }
                }
            }
            emitUpdateBanner()
        }
    }

    // Spec-16: «Колекції» — one horizontal cover row per matched curated
    // collection (Нобелівські лауреати, Шевченківська премія, Букер),
    // reusing the uniform cover-card look of the other Огляд rows. Tapping
    // a card resolves the Work like any other global-search card
    // (import-and-play). ADR-0017 closing pass (#203): these blocks render
    // AFTER the 4read sections — the «Колекції» chip in the nav row opens
    // the dedicated index (US-12), and the marquee «Рекомендовано для вас»
    // must be the first curated shelf per the spec order line. Empty
    // collections are already absent from the flow; when all are empty the
    // whole block disappears.
    if (collections.isNotEmpty()) {
        collections.forEach { collection ->
            val eligibleBooks = collection.books.visibleInContentLanguages(previewLanguages)
            val collectionPreview = preview(eligibleBooks) { it.key }
            if (!hasEligible(eligibleBooks) { it.key }) return@forEach
            item {
                OverviewShelfHeader(collection.name, onOpenDiscoveryCollection?.let { open -> {
                    open(collection.name, collection.books.map { DiscoveryCollectionBook(it) }, { member -> onOpenGlobalSearchResult(member.result) })
                } }, collapsedCount = collection.books.size.takeIf { collectionPreview.isEmpty() })
            }
            if (collectionPreview.isNotEmpty()) item {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = PaperInkDimens.SpacePage),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(collectionPreview, key = { it.key }) { result ->
                        // v1.4 C2 (ADR-0033): the canonical PosterCard with the
                        // per-surface action host.
                        PosterCard(
                            result = result,
                            onClick = { onOpenGlobalSearchResult(result) },
                            preflightKey = result.key,
                            onPreflight = { onPreflightGlobalSearchResult(result) },
                            testTag = "collection_book_${result.key.hashCode()}",
                            actionHost = { CatalogCardStatus(result.key, catalogCardActionState, onOpenCatalogBrowser) }
                        )
                    }
                }
            }
            emitUpdateBanner()
        }
    }

    // spec-28 (#192): «Більше книг на Sluhay» moved from Слухати to
    // Огляд as a compact exit CTA, not a content shelf. Debug builds
    // open the in-app browser surface; release hides the row (the
    // same debug-gating as on Listen, spec-13 T3/T2).
    if (onOpenWebSource != null) {
        item {
            OpenWebSourceRow(
                displayName = "Sluhay",
                onClick = onOpenWebSource
            )
        }
    }

    // Spec-51 (#1507): the public-collections rail is the last curated block;
    // it used to be emitted by HomeScreen AFTER this function, i.e. after the
    // whole endless feed, and was unreachable until the listener scrolled the
    // entire catalogue. The feed remains the last element.
    if (publicCollectionsRail != null) {
        item(key = "public_collections_rail") { publicCollectionsRail() }
        emitUpdateBanner()
    }

    // F5 fallback: a screen with no curated shelf at all still shows the
    // compact update row once, right above the endless feed.
    emitUpdateBanner()

    }
    if (!showCatalog) return

    // spec-42 T1 (#302): compact controls are the one home for feed sort and
    // genre. The persisted, Room-backed Work Pager remains the LAST element
    // of Огляд, so the curated shelves above never drown in the endless list.
    stickyHeader(key = "work_feed_controls") {
        WorkFeedFilters(
            selectedCatalogLanguages = catalogLanguages,
            hideFinished = hideFinished,
            includeUnknown = includeUnknown,
            onResetAll = onResetAllFilters,
            selectedGenreIds = feedGenreFilters,
            selectedDurationBucketIds = feedDurationFilters,
            sortByTitle = feedSortByTitle,
            genres = genreFacetOptions,
            onGenresChange = onSetFeedGenreFilters,
            onDurationBucketsChange = onSetFeedDurationFilters,
            onSortChange = onSetFeedSortByTitle,
            sharedLibraryOnly = feedSharedLibraryOnly,
            onSharedLibraryOnlyChange = onSetFeedSharedLibraryOnly,
            onOpenFilters = onOpenFeedFilters,
            filterTriggerModifier = feedFilterTriggerModifier,
            contentLanguages = contentLanguages,
            onOpenContentLanguages = onOpenContentLanguages
        )
    }
    // #1509: the feed must account for every terminal state, not only the
    // first-page spinner. An empty pager under the toolbar read as "nothing
    // here" even when the refresh had failed; and a filter that matched
    // nothing was indistinguishable from an empty catalogue. Loading keeps
    // its old spinner (AC3).
    //
    // #1624 (F17/F33): these three are ABSENCES, and the 2026 direction states
    // an absence in type (Literata 20 + Meta) without a placeholder glyph. The
    // M3 icons that used to stand here (`CloudOff`, `FilterOff`, `Book`) were
    // the last of the audit's «іконка-заглушка» cases on «Огляд».
    if (workFeedItems.itemCount == 0 && feedRefresh is LoadState.Loading) {
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
            }
        }
    } else if (workFeedItems.itemCount == 0 && feedRefresh is LoadState.Error) {
        item {
            EmptyState(
                title = stringResource(R.string.feed_refresh_error_title),
                body = stringResource(R.string.feed_refresh_error_empty_body),
                modifier = Modifier.testTag("feed_refresh_error")
            ) {
                FeedRefreshButton(
                    tag = "feed_refresh_retry",
                    label = stringResource(R.string.feed_refresh_retry),
                    items = workFeedItems,
                    retry = true
                )
            }
        }
    } else if (workFeedItems.itemCount == 0 && feedFiltersActive) {
        item {
            EmptyState(
                title = stringResource(R.string.feed_filters_empty_title),
                body = stringResource(R.string.feed_filters_empty_body),
                modifier = Modifier.testTag("feed_filters_empty")
            ) {
                Button(
                    onClick = {
                        if (onResetAllFilters != null) onResetAllFilters() else {
                        onSetFeedGenreFilters(emptySet())
                        onSetFeedDurationFilters(emptySet())
                        onSetFeedSharedLibraryOnly(false)
                        }
                    },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("feed_filters_reset")
                ) {
                    Text(stringResource(R.string.feed_reset_all))
                }
            }
        }
    } else if (workFeedItems.itemCount == 0) {
        item {
            EmptyState(
                title = stringResource(R.string.feed_empty_title),
                body = stringResource(R.string.feed_empty_body),
                modifier = Modifier.testTag("feed_empty")
            ) {
                FeedRefreshButton(
                    tag = "feed_empty_refresh",
                    label = stringResource(R.string.feed_empty_refresh),
                    items = workFeedItems,
                    retry = false
                )
            }
        }
    }
    // A refresh can also fail while rows are already on screen: say so and
    // keep the rows (AC2) instead of replacing them with an error.
    if (workFeedItems.itemCount > 0 && feedRefresh is LoadState.Error) {
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = PaperInkDimens.SpacePage, vertical = 8.dp)
                    .testTag("feed_refresh_error_banner"),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.feed_refresh_error_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                )
                TextButton(
                    onClick = { workFeedItems.retry() },
                    modifier = Modifier.testTag("feed_refresh_error_banner_retry")
                ) {
                    Text(stringResource(R.string.feed_refresh_retry))
                }
            }
        }
    }
    // Paging-compose 3.3 removed LazyListScope.items(LazyPagingItems);
    // iterate the paged index with the official itemKey/itemContentType
    // helpers (placeholders disabled, so rows are non-null).
    items(
        count = workFeedItems.itemCount,
        key = workFeedItems.itemKey { it.workId },
        contentType = workFeedItems.itemContentType { "WorkFeedRow" }
    ) { index ->
        workFeedItems[index]?.let { row ->
            // #567 v1.4 C3 (ADR-0033): the feed row IS the canonical BookRow,
            // built here directly — the named wrapper that used to carry this
            // row (a dialect of its own) is gone. Language chips ride the
            // badges slot; the action status stays under the row via the
            // footnote slot, so the honest action progress is not lost.
            LaunchedEffect(row.workId, row.matchingEditionId) { onPreflightWorkFeedRow(row) }
            val rowState = catalogCardActionState.takeIf { state ->
                when (state) {
                    is CatalogCardActionState.Checking -> state.target.cardKey == row.workId && state.target.selectedEditionId == row.matchingEditionId
                    is CatalogCardActionState.Completed -> state.target.cardKey == row.workId && state.target.selectedEditionId == row.matchingEditionId
                    is CatalogCardActionState.BrowserRequired -> state.target.cardKey == row.workId && state.target.selectedEditionId == row.matchingEditionId
                    is CatalogCardActionState.Failed -> state.target.cardKey == row.workId && state.target.selectedEditionId == row.matchingEditionId
                    is CatalogCardActionState.Cancelled -> state.target.cardKey == row.workId && state.target.selectedEditionId == row.matchingEditionId
                    CatalogCardActionState.Idle -> false
                }
            }
            val checking = rowState is CatalogCardActionState.Checking
            val openDescription = stringResource(R.string.a11y_open_work, row.title)
            val listenDescription = stringResource(R.string.a11y_catalog_card_listen, row.title)
            val onRowClick: (() -> Unit)? = if (checking) null else { { onOpenWorkFeedRow(row) } }

            BookRow(
                title = row.title,
                coverUrl = row.coverImageUrl,
                author = row.author.takeIf { it.isNotBlank() },
                genre = row.genre,
                stats = EditionDurationPolicy.summarize(
                    listOfNotNull(row.durationSeconds, row.durationMaxSeconds)
                )?.let { feedDuration ->
                    when (feedDuration) {
                        is EditionDurationSummary.Single ->
                            MainViewModel.formatTime(feedDuration.seconds)
                        is EditionDurationSummary.Range ->
                            "${MainViewModel.formatTime(feedDuration.shortestSeconds)}–" +
                                MainViewModel.formatTime(feedDuration.longestSeconds)
                    }
                },
                badges = {
                    // #831 AC2 — the provenance chip rides the SAME canonical
                    // `MetadataChip` slot as the language chips (ADR-0033: one
                    // vocabulary, no second badge component). It states a FACT
                    // of origin, never a quality rank: «Зі спільної бібліотеки»
                    // means the audio came from the registered community group,
                    // which is all it claims.
                    //
                    // Only the shared-library half can be shown today: the
                    // listener half needs a PERSISTED playback verdict, and
                    // that write-back is #605 (`SubmissionVerification` is
                    // in-memory per process). An entry that is not from the
                    // group therefore renders NO origin chip rather than a
                    // guessed one — ADR-0035 forbids inventing the claim.
                    //
                    // The flag is resolved in the page query, so this costs
                    // no extra read per row (AC5).
                    if (row.fromSharedLibrary) {
                        MetadataChip(text = stringResource(R.string.feed_origin_shared_library))
                        Spacer(modifier = Modifier.width(4.dp))
                    }
                    // Spec-45 (#405) T7 (#495): the rendition's known
                    // languages — one EN/UA chip per language, sorted; unknown
                    // renders nothing (US3).
                    row.languages
                        .split(',')
                        .mapNotNull { LanguageCode.normalize(it.trim()) }
                        .distinct()
                        .sorted()
                        .forEach { lang ->
                            MetadataChip(language = lang)
                            Spacer(modifier = Modifier.width(4.dp))
                        }
                },
                trailing = {
                    if (checking) {
                        IconButton(
                            onClick = onCancelCatalogCardAction,
                            modifier = Modifier.size(AppDimens.TouchTarget)
                        ) {
                            Icon(
                                imageVector = PaperInkIcons.Close,
                                contentDescription = stringResource(R.string.catalog_card_cancel),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        IconButton(
                            onClick = { onPlayWorkFeedRow(row) },
                            modifier = Modifier.size(AppDimens.TouchTarget)
                        ) {
                            Icon(
                                imageVector = PaperInkIcons.Play,
                                contentDescription = listenDescription,
                                tint = if (LocalPaperInkDesign.current) {
                                    MaterialTheme.colorScheme.tertiary
                                } else {
                                    MaterialTheme.colorScheme.primary
                                },
                                modifier = Modifier.size(
                                    if (LocalPaperInkDesign.current) {
                                        PaperInkIconSizes.Chrome
                                    } else {
                                        PaperInkIconSizes.Transport
                                    }
                                )
                            )
                        }
                    }
                },
                contentDescription = openDescription,
                onClick = onRowClick,
                testTag = "work_feed_${row.workId}",
                footnote = {
                    val statusText = when (val state = rowState) {
                        is CatalogCardActionState.Checking -> stringResource(R.string.catalog_card_checking)
                        is CatalogCardActionState.BrowserRequired -> stringResource(R.string.catalog_card_browser_required)
                        is CatalogCardActionState.Failed -> stringResource(
                            when {
                                state.reason == CatalogCardFailure.AUDIO_REFUSED -> R.string.catalog_card_audio_refused
                                state.action == CatalogCardAction.OPEN -> R.string.catalog_card_open_error
                                else -> R.string.catalog_card_play_error
                            }
                        )
                        is CatalogCardActionState.Cancelled -> stringResource(R.string.catalog_card_cancelled)
                        else -> null
                    }
                    if (statusText != null) {
                        Column(
                            modifier = Modifier
                                .padding(start = 68.dp, bottom = 4.dp)
                                .semantics { liveRegion = LiveRegionMode.Polite }
                        ) {
                            Text(
                                text = statusText,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (rowState is CatalogCardActionState.Failed) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                            if (rowState is CatalogCardActionState.BrowserRequired) {
                                TextButton(
                                    onClick = onOpenCatalogBrowser,
                                    modifier = catalogBrowserReturnFocusModifier(row.workId)
                                        .testTag("catalog_card_open_browser_${row.workId}")
                                ) {
                                    Text(stringResource(R.string.catalog_card_open_browser))
                                }
                            }
                        }
                    }
                }
            )
        }
    }
    when (val append = workFeedItems.loadState.append) {
        is LoadState.Loading -> item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(28.dp),
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
        is LoadState.Error -> item {
            Text(
                text = stringResource(R.string.a11y_catalogue_page_error),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .padding(16.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
        else -> Unit
    }
}

/** Retry/refresh action shared by the feed's empty and error states (#1509). */
@Composable
private fun FeedRefreshButton(
    tag: String,
    label: String,
    items: LazyPagingItems<WorkFeedRow>,
    retry: Boolean
) {
    val scope = rememberCoroutineScope()
    Button(
        onClick = {
            if (retry) {
                items.retry()
            } else {
                scope.launch { items.refresh() }
            }
        },
        modifier = Modifier.heightIn(min = 48.dp).testTag(tag)
    ) {
        Icon(imageVector = PaperInkIcons.Refresh, contentDescription = null, modifier = Modifier.size(PaperInkIconSizes.CompactAction))
        Spacer(modifier = Modifier.width(6.dp))
        Text(label)
    }
}
