package com.slukhayka.audiobooks.ui.screens

import androidx.activity.compose.BackHandler
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.slukhayka.audiobooks.data.entries.LibrarySearchCache
import com.slukhayka.audiobooks.ui.components.paperink.LocalDockContentInset
import com.slukhayka.audiobooks.ui.components.CycleCard
import com.slukhayka.audiobooks.ui.components.MetadataChip
import com.slukhayka.audiobooks.ui.components.PosterCard
import com.slukhayka.audiobooks.ui.components.RootSearchField
import com.slukhayka.audiobooks.ui.components.applySourceCoverHeaders
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.ui.icons.PaperInkIconSizes
import com.slukhayka.audiobooks.ui.icons.PaperInkIcons
import com.slukhayka.audiobooks.App
import com.slukhayka.audiobooks.data.collections.withCoverFallback
import com.slukhayka.audiobooks.data.catalog.CatalogBook
import com.slukhayka.audiobooks.data.catalog.CatalogSeries
import com.slukhayka.audiobooks.data.catalog.SourceCatalog
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.GenreFacetOption
import com.slukhayka.audiobooks.data.duration.ChapterDurationProbe
import com.slukhayka.audiobooks.data.duration.DurationEnrichment
import com.slukhayka.audiobooks.data.entries.LibraryEntries
import com.slukhayka.audiobooks.data.entries.LibraryNewArrival
import com.slukhayka.audiobooks.data.entries.LibraryNewArrivals
import com.slukhayka.audiobooks.data.entries.matchingLibraryQuery
import com.slukhayka.audiobooks.data.personbookmarks.PersonBookmarks
import com.slukhayka.audiobooks.data.metadata.EditionDurationPolicy
import com.slukhayka.audiobooks.data.metadata.FacetDurationBucket
import com.slukhayka.audiobooks.data.source.GlobalSearchResult
import com.slukhayka.audiobooks.data.update.UpdateChecker
import com.slukhayka.audiobooks.ui.MainViewModel
import com.slukhayka.audiobooks.ui.components.AppSectionHeader
import com.slukhayka.audiobooks.ui.components.paperink.PaperInkTabHeader
import com.slukhayka.audiobooks.ui.components.EmptyStatePanel
import com.slukhayka.audiobooks.ui.components.EmptyStatePrimaryAction
import com.slukhayka.audiobooks.ui.components.EmptyStateQuietAction
import com.slukhayka.audiobooks.ui.components.SectionHeaderLevel
import com.slukhayka.audiobooks.ui.components.AppTabHeader
import com.slukhayka.audiobooks.ui.components.BookCoverSemantics
import com.slukhayka.audiobooks.ui.components.CatalogCoverImage
import com.slukhayka.audiobooks.ui.components.NavigationChip
import com.slukhayka.audiobooks.ui.components.UpdateBanner
import com.slukhayka.audiobooks.ui.components.accessibilityModalBackground
import com.slukhayka.audiobooks.ui.components.accessibilityPane
import com.slukhayka.audiobooks.ui.components.RestoreFocusAfterModal
import com.slukhayka.audiobooks.ui.displayAuthor
import com.slukhayka.audiobooks.ui.screens.collections.PublicCollectionActionFeedback
import com.slukhayka.audiobooks.ui.catalog.CatalogCardActionState
import com.slukhayka.audiobooks.ui.theme.*

/**
 * Огляд tab (spec #8 tickets T6/T1, spec-9 T2): a Netflix-style feed of
 * horizontal rows parsed from the 4read.org homepage ("Новинки" book row,
 * "Цикли" series row) plus search and genre filters. The Continue-Listening
 * card and the full local library moved to the Слухати/Медіатека tabs
 * (spec-9). While the catalogue syncs on a fresh install a spinner is shown;
 * if nothing arrives the user gets an actionable empty state (retry / import)
 * instead of mocks.
 */
@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(
    viewModel: MainViewModel,
    // ADR-0008 batches 2 + contract (#156, #160): the screen receives the
    // modules it reads from as parameters, wired from the composition root —
    // the injection idiom settled by #154. Search, the feed, recommendations
    // and navigation orchestration stay on the ViewModel.
    libraryEntries: LibraryEntries,
    sourceCatalog: SourceCatalog,
    personBookmarks: PersonBookmarks,
    durationEnrichment: DurationEnrichment,
    // spec-24 T8 (#169): the throttled chapter-duration probing pass.
    chapterDurationProbe: ChapterDurationProbe,
    // Spec-36 T1 (#244): the app-release check — the screen reads the
    // module's flow directly (ADR-0008) and renders the update banner.
    updateChecker: UpdateChecker,
    onBookClick: (String) -> Unit,
    onPlayClick: (AudiobookEntity) -> Unit,
    // spec-28 (#192): the «Більше книг на Sluhay» exit CTA — wired from the
    // composition root exactly like on Listen (debug-only, spec-13 T3/T2).
    onOpenWebSource: (() -> Unit)? = null,
    /** ADR-0049 / #860 — the gear opens Settings from THIS root. */
    onOpenSettings: () -> Unit = {}
) {
    // ADR-0008: module flows are read directly — no forwarding StateFlow on
    // the ViewModel. Cold flows need an initial value; the catalogue StateFlows
    // carry their own.
    val allBooks by libraryEntries.allBooks.collectAsState(initial = emptyList())
    val listenerProfile by viewModel.listenerIdentity.collectAsState()
    val searchQuery by viewModel.searchQuery.collectAsState()
    val sections by sourceCatalog.catalogSections.collectAsState()
    val isCatalogLoading by sourceCatalog.isCatalogLoading.collectAsState()
    val genreFacetOptions by sourceCatalog.catalogGenreFacetOptions.collectAsState(initial = emptyList())
    // Spec-10 T4: aggregated global search across all verified sources.
    val globalResults by viewModel.globalSearchResults.collectAsState()
    val isGlobalSearchLoading by viewModel.isGlobalSearchLoading.collectAsState()
    val authorResults by viewModel.authorSearchResults.collectAsState()
    val globalSearchError by viewModel.globalSearchError.collectAsState()
    val searchResultGroups = remember(globalResults, searchQuery) { groupSearchResults(globalResults, searchQuery) }
    // Spec-23 T4: the endless merged feed (Paging 3) over the persisted
    // Works/Editions catalogue — pages through the whole catalogue, one card
    // per Work, dedup inherited from merge-on-write. Filter/sort states live
    // in the ViewModel (they rebuild the Pager); the feed is collected here.
    val workFeedItems = viewModel.workFeed.collectAsLazyPagingItems()
    val feedGenreFilters by viewModel.feedGenreFilters.collectAsState()
    val feedDurationFilters by viewModel.feedDurationFilters.collectAsState()
    val feedSortByTitle by viewModel.feedSortByTitle.collectAsState()
    val catalogMode by viewModel.catalogOverviewMode.collectAsState()
    val catalogCount by sourceCatalog.catalogWorkCount.collectAsState(initial = null)
    val catalogLanguageOptions by sourceCatalog.catalogLanguages.collectAsState(initial = emptyList())
    val filteredCount by viewModel.filteredCatalogWorkCount.collectAsState(initial = null)
    val unknownCount by viewModel.unknownCatalogWorkCount.collectAsState(initial = 0)
    val catalogLanguages by viewModel.feedCatalogLanguages.collectAsState()
    val hideFinished by viewModel.feedHideFinished.collectAsState()
    val includeUnknown by viewModel.feedIncludeUnknown.collectAsState()
    val collectionListState = androidx.compose.foundation.lazy.rememberLazyListState()
    val catalogListState = androidx.compose.foundation.lazy.rememberLazyListState()
    val searchListState = androidx.compose.foundation.lazy.rememberLazyListState()
    // #831 AC3 — «Лише зі спільної бібліотеки» narrows the SAME feed.
    val feedSharedLibraryOnly by viewModel.feedSharedLibraryOnly.collectAsState()
    val hasCatalogFilters = feedGenreFilters.isNotEmpty() || feedDurationFilters.isNotEmpty() ||
        catalogLanguages.isNotEmpty() || hideFinished || feedSharedLibraryOnly
    // Spec-45 (#405) T6 (#494): the «Мова» chip state — both on = «Усі»;
    // a single-language selection renders as that language and marks the
    // chip selected (the filter is active).
    val contentLanguages by viewModel.contentLanguages.collectAsState()
    val catalogCardActionState by viewModel.catalogCardActionState.collectAsState()
    val discoveryCollection by viewModel.overviewCollectionRoute.collectAsState()
    var discoveryRequest by remember { mutableIntStateOf(0) }
    val completedWorkKeys by sourceCatalog.finishedCatalogueKeys.collectAsState(initial = emptySet())
    val completedPreviewKeys = remember(completedWorkKeys, allBooks) {
        completedWorkKeys + allBooks.filter { book -> book.workId?.let { it in completedWorkKeys } == true }.map { it.id }
    }
    // Spec-19 Track A: the on-device «Рекомендовано для вас» row — semantic
    // similarity of catalogue descriptions to favourite/completed/recent
    // signals, computed locally, with a per-card reason chip.
    val recommendedBooks by viewModel.recommendedBooks.collectAsStateWithLifecycle()
    val recommendationsReady by viewModel.recommendationsReady.collectAsState()
    val recommendationSettings by viewModel.recommendationSettings.collectAsState()
    val graphLifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    if (recommendationSettings.localPersonalizationEnabled && graphLifecycle == androidx.lifecycle.Lifecycle.State.RESUMED) {
        LaunchedEffect(viewModel) { viewModel.refreshRecommendationGraph() }
    }
    var showRecommendationDisclosure by rememberSaveable { mutableStateOf(false) }
    val recommendationDisclosureTriggerFocusRequester = remember { FocusRequester() }
    var showWorkFeedFilters by rememberSaveable { mutableStateOf(false) }
    val workFeedFilterTriggerFocusRequester = remember { FocusRequester() }

    RestoreFocusAfterModal(
        modalVisible = showWorkFeedFilters,
        returnFocusRequester = workFeedFilterTriggerFocusRequester
    )

    // #1743 — the catalogue projections that do not depend on scroll now run
    // in the ViewModel on Dispatchers.Default; the screen draws the already
    // projected lists, so a catalogue refresh cannot recompute them on the
    // composition thread during the first scroll. While a new projection is
    // computed the previous one stays on screen (no blank shelf, no spinner).
    val peopleNewArrivals by viewModel.peopleNewArrivals.collectAsState()

    // Spec-16 T2: the «Колекції» block — curated lists matched against the
    // union, recomputed on every union refresh (same trigger). The flow
    // already excludes empty collections; the block itself hides when all are
    // empty.
    val collections by sourceCatalog.discoveryCollections.collectAsState()

    // ADR-0041 / #733: the «Новинки» rail is the Медіатека's newest imports —
    // one card per Work, newest first, with the source badge it was imported
    // from. No live Source Catalog, so the rail is offline-readable and moves
    // on the exact tick an entry is imported or removed.
    val newArrivals = remember(allBooks) { LibraryNewArrivals.project(allBooks, limit = Int.MAX_VALUE) }

    // #523 — the collective Огляд blocks, read from the persisted snapshot
    // (one lease owner refreshes a stale block through ONE source page).
    val collectiveBlocks by viewModel.collectiveBlocks.collectAsState()
    // Spec-51 (#693) — the public «Добірки слухачів» rail and the curator
    // profile. Both are honest absences without a shared store.
    val publicCollectionsRail by viewModel.publicCollectionsRail.collectAsState()
    val openedPublicCollection by viewModel.openedPublicCollection.collectAsState()
    val curatorProfilePseudonym by viewModel.curatorProfilePseudonym.collectAsState()
    val curatorProfileCollections by viewModel.curatorProfileCollections.collectAsState()
    val publicCollectionRailRows = remember(publicCollectionsRail) {
        publicCollectionsRail.map { published -> published.toRailRow() }
    }
    val curatorProfileRows = remember(curatorProfileCollections) {
        curatorProfileCollections.map { published -> published.toRailRow() }
    }
    // #705 (T7) — the showcase is the same on every collection that carries one,
    // because publishing it writes to all of them. A collection published AFTER
    // the last showcase write carries none, so the profile reads the first that
    // has one rather than trusting the list's order. No collections at all means
    // no showcase: there is no profile for it to appear on.
    val curatorProfileShowcase = remember(curatorProfileCollections) {
        curatorProfileCollections.firstOrNull { it.showcase.isNotEmpty() }?.showcase.orEmpty()
    }
    LaunchedEffect(Unit) { viewModel.loadPublicCollectionsRail() }

    // Spec-36 T1 (#244): an available app release, resolved by the module's
    // own throttled check — null means everything is current.
    val availableRelease by updateChecker.available.collectAsState()

    // Spec-15 T1: refresh the ephemeral union once per Огляд composition —
    // the ViewModel still needs it for the recommendation enrichment, even
    // though the browse surface is now the spec-23 T4 persisted feed.
    // spec-28 (#192): the feeds refresh on the same trigger — the rail's
    // other-source half lives there, so the move never loses a feed.
    // ADR-0008: the module call is made directly from the composition scope;
    // the embedding pass stays orchestrated by the ViewModel (single-flight).
    val scope = rememberCoroutineScope()
    val incompleteCatalog by sourceCatalog.unifiedCatalogHasSourceFailures.collectAsState()
    val refreshingUnion by sourceCatalog.isUnifiedCatalogLoading.collectAsState()
    val incompleteLabel = stringResource(R.string.search1826_partial_failure)
    val retryLabel = stringResource(R.string.home_search_retry)
    val refreshCatalog: () -> Unit = {
        scope.launch {
            if (sourceCatalog.unifiedCatalogHasSourceFailures.value) {
                if (!sourceCatalog.isUnifiedCatalogLoading.value) sourceCatalog.refreshUnifiedCatalog()
            } else {
                sourceCatalog.fetchCatalogSections(forceRefresh = true)
            }
        }
    }
    val recommendationSnackbar = remember { SnackbarHostState() }
    // #1822 — the vote/report outcome arrives on a replay-less event flow, so
    // this screen needs its own host for that answer: the feed snackbar above
    // sits UNDER the full-screen collection page, and the undo of a local hide
    // has to outlive the page it closes.
    val collectionFeedbackSnackbar = remember { SnackbarHostState() }
    val openLabel = stringResource(R.string.home_open)
    val recommendationUpdated = stringResource(R.string.home_recommendation_updated)
    val cancelLabel = stringResource(R.string.download_action_cancel)
    LaunchedEffect(Unit) {
        // One cancellable delta chain for this active Огляд session. Filters,
        // cards and recompositions only read Room; none of them touch Firestore.
        // #532 — seed the cold start FIRST, so a clean install's first «Огляд»
        // already shows local content (no Firestore, no Source request).
        App.instance.coldStartSeed.runOnce()
        App.instance.chapterDurationRepair.runOnce()
        launch { sourceCatalog.syncSharedFacets() }
        launch { sourceCatalog.syncSharedSubmissions() }
        launch { sourceCatalog.syncSharedTombstones() }
        // #522 — one bounded cursor delta of the collective catalogue: cards
        // other installs verified land in the local mirror, no source request.
        launch { App.instance.collectiveDeltaSync.syncOnce() }
        // #523 — collective blocks: instant from the persisted snapshot, then
        // one leased stale-while-revalidate pass per source.
        launch { viewModel.refreshCollectiveBlocks() }
        // #527 — blocks other installs observed land locally, so this install
        // never repeats the genre/catalogue request for them.
        launch { App.instance.collectiveBlockSync.syncOnce() }
        // #527 — the download gate's live rules check (one robots request per
        // declared source per week); downloads stay OFF until it confirms.
        launch { App.instance.sourceDownloadPermissionRefresh.refreshOnce() }
        sourceCatalog.refreshUnifiedCatalog()
        com.slukhayka.audiobooks.data.personbookmarks.PeopleNewArrivalWorker.notifyIfNeeded(App.instance)
        sourceCatalog.refreshSourceFeeds()
        // spec-18 T2: one throttled, bounded duration-enrichment pass is
        // detached so it never delays browsing or catalogue completion. The
        // module's own atomic throttle collapses overlapping triggers.
        durationEnrichment.enrichUnknownDurations()
        // spec-24 T8 (#169): one throttled, bounded chapter-duration probing
        // pass, same detached idiom — fills unknown chapter durations from
        // the provider streams (HEAD + ranged GET, CBR only, never a guess).
        chapterDurationProbe.probeUnknownChapters()
        // Spec-45 (#405) T8 (#496): this sync may have written the first
        // English rendition — re-evaluate the one-time bilingual prompt
        // (idempotent; fires at most once ever).
        viewModel.onCatalogueSynced()
    }

    // spec-18 T3 + Spec-39 T1/T2 (#261/#262): the duration rows and both
    // «Ваші цикли» tiers are projected in the ViewModel on Dispatchers.Default
    // (#1743); the screen only draws the already-projected lists.
    val durationBooks by viewModel.homeDurationBooks.collectAsState()
    val cycleShelves by viewModel.homeCycleShelves.collectAsStateWithLifecycle()

    // IA §4 «Огляд» / expressive «Основні екрани»: the search is permanently
    // visible — finding new content belongs to this tab — so there is no
    // collapsed/expanded state and no toggle to hide it. ✕ and Back only clear
    // the query.
    val context = androidx.compose.ui.platform.LocalContext.current

    val searchCache = if (searchQuery.isBlank()) null else remember(allBooks) { LibrarySearchCache() }
    val filteredBooks = remember(allBooks, searchQuery) { allBooks.matchingLibraryQuery(searchQuery, searchCache) }

    // Text-search mode: genre filtering has one home in the feed sheet.
    val inSearchMode = searchQuery.isNotBlank()
    val openPeople: (com.slukhayka.audiobooks.ui.PeopleKind) -> Unit = { kind ->
        if (kind.type == com.slukhayka.audiobooks.ui.PeopleKindType.AUTHORS) {
            viewModel.openCatalogAuthorsIndex()
        } else {
            viewModel.openPeople(kind)
        }
    }

    // F5 — the rare «update available» action is a compact paper row emitted
    // below the curated shelves (never the first thing on the screen). The
    // download hands off to the browser on the release's direct apk link.
    val updateBannerSlot: (@Composable () -> Unit)? = availableRelease?.let { release ->
        {
            UpdateBanner(
                update = release,
                onDownload = {
                    context.startActivity(
                        Intent(Intent.ACTION_VIEW, Uri.parse(release.apkUrl))
                    )
                },
                onDismiss = updateChecker::dismiss
            )
        }
    }

    HomeModalUnderlay(
        modalVisible = showRecommendationDisclosure || showWorkFeedFilters || discoveryCollection != null,
        modifier = Modifier.fillMaxSize()
    ) {
        Column(Modifier.fillMaxSize().horizonBackground(
            if (inSearchMode) MaterialTheme.colorScheme.primary else PaperInkPalette.CatalogGlow
        )) {
            Surface(color = Color.Transparent, contentColor = MaterialTheme.colorScheme.onBackground) {
                Column {
                    HomeHeader(
                        onOpenSettings = onOpenSettings,
                        searchQuery = searchQuery,
                        onRefresh = refreshCatalog,
                        onSearchQueryChange = { query -> viewModel.updateSearchQuery(query) }
                    )
                    if (!inSearchMode) {
                        if (catalogMode) {
                            CatalogOverviewModeBar(true, catalogCount, viewModel::setCatalogOverviewMode)
                        } else {
                            CatalogNavRow(
                                onTop100Click = { viewModel.openTop100() },
                                onPeopleClick = openPeople,
                                onSeriesClick = { viewModel.openCatalogSeriesIndex() },
                                onCollectionsClick = { viewModel.openCatalogCollectionsIndex() },
                                leadingModes = {
                                    CatalogOverviewModeBar(false, catalogCount, viewModel::setCatalogOverviewMode, inRail = true)
                                },
                            )
                        }
                    }
                }
            }
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .testTag("home_screen")
                    .semantics {
                        if (!inSearchMode && incompleteCatalog) {
                            stateDescription = incompleteLabel
                            if (!refreshingUnion) {
                                customActions = listOf(CustomAccessibilityAction(retryLabel) {
                                    refreshCatalog()
                                    true
                                })
                            }
                        }
                    },
                state = if (inSearchMode) searchListState else if (catalogMode) catalogListState else collectionListState,
                contentPadding = PaddingValues(bottom = AppDimens.SpaceAboveMiniPlayer + LocalDockContentInset.current)
            ) {

            if (inSearchMode) {
                // ---- Search / genre result list -------------------------------
                // Canonical authors are local and appear first, before both book
                // result sections. The compact block is capped at five.
                if (authorResults.isNotEmpty()) {
                    item(key = "author_search_results") {
                        AuthorSearchResults(
                            authors = authorResults,
                            onAuthorClick = { author -> viewModel.openAuthorPage(author) },
                            onShowAll = viewModel::openAllAuthorSearchResults
                        )
                    }
                }

                // #737 / ADR-0041: the two search sections — the listener's own
                // Медіатека first (offline, instant), the live Source Catalog
                // below. Extracted to a stateless emitter so order and empty
                // states are pinned without a ViewModel.
                searchResultsContent(
                    localBooks = filteredBooks,
                    globalResults = globalResults,
                    liveSearchActive = searchQuery.trim().length >= 2,
                    isGlobalLoading = isGlobalSearchLoading,
                    globalError = globalSearchError,
                    onOpenLocalBook = { onBookClick(it.id) },
                    onPlayLocalBook = { onPlayClick(it) },
                    onOpenGlobalResult = { viewModel.openGlobalSearchResult(it) },
                    catalogCardActionState = catalogCardActionState,
                    onOpenCatalogBrowser = viewModel::openCatalogBrowserRequired,
                    onPreflightGlobalResult = { viewModel.preflightGlobalSearchResult(it) },
                    onRetrySearch = { viewModel.updateSearchQuery(searchQuery) },
                    searchQuery = searchQuery,
                    resultGroups = searchResultGroups
                )
            } else {
                // Keep the first catalog item anchored when a late source failure
                // arrives. Prepending a separate row hides it above the viewport.
                if (catalogMode || incompleteCatalog) {
                    item(key = "catalog_map") {
                        if (incompleteCatalog) {
                            GlobalSearchStatus(
                                isLoading = refreshingUnion,
                                hasError = true,
                                resultsEmpty = false
                            )
                            if (!refreshingUnion) {
                                TextButton(
                                    onClick = refreshCatalog,
                                    modifier = Modifier.padding(horizontal = 16.dp).testTag("catalog_retry")
                                ) { Text(retryLabel) }
                            }
                        }
                        if (catalogMode) {
                            CatalogBrowseMap(
                                onGenres = { showWorkFeedFilters = true },
                                onAuthors = viewModel::openCatalogAuthorsIndex,
                                onSeries = viewModel::openCatalogSeriesIndex,
                                onLanguages = { showWorkFeedFilters = true }
                            )
                        }
                    }
                }

                // ---- Netflix feed ---------------------------------------------
                // spec-42 T1 (#302): one hierarchy keeps curated content above the
                // final endless feed, pinned by HomeFeedOrderSnapshotTest. The body lives in
                // [homeFeedContent] so the order is stateless and testable.

                // Spec-36 T1 (#244) + F5: the update banner is a RARE action, so
                // it no longer stands above the first shelf — it rides the feed
                // body as a compact row emitted below the curated shelves.
                if (catalogMode) {
                    if (hasCatalogFilters || unknownCount > 0 || catalogCount == null) item(key = "catalog_count") {
                        Column(Modifier.padding(horizontal = PaperInkDimens.SpacePage, vertical = 8.dp)) {
                            if (catalogCount == null) Text(stringResource(R.string.catalog1826_growing), style = PaperInkType.Meta, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (hasCatalogFilters) filteredCount?.let { Text(stringResource(R.string.catalog1826_result_count, it), style = PaperInkType.Meta, modifier = Modifier.testTag("catalog_result_count")) }
                            if (unknownCount > 0) {
                                Text(stringResource(R.string.catalog1826_unknown_count, unknownCount), style = PaperInkType.Meta)
                                FilterChip(shape = RoundedCornerShape(AppDimens.RadiusPill), selected = includeUnknown, onClick = { viewModel.setFeedIncludeUnknown(!includeUnknown) },
                                    label = { Text(stringResource(R.string.catalog1826_include_unknown), maxLines = 1, overflow = TextOverflow.Ellipsis) }, modifier = Modifier.heightIn(min = 48.dp))
                            }
                        }
                    }
                }
                homeFeedContent(
                    showCollections = !catalogMode,
                    showCatalog = catalogMode,
                    onOpenCycleCollection = viewModel::openSeriesShelf,
                    onOpenDiscoveryCollection = { title, books, onOpen ->
                        val completedKeys = completedWorkKeys
                        val request = ++discoveryRequest
                        scope.launch {
                            val keys = books.map { it.key }
                            val workIds = sourceCatalog.collectionWorkIds(keys)
                            val metadataKeys = (keys + workIds.values).distinct()
                            val genres = sourceCatalog.genresForCollection(metadataKeys)
                            val editions = sourceCatalog.collectionEditionMetadata(metadataKeys)
                            val canonicalCards = sourceCatalog.collectionCards(keys)
                            val enriched = withContext(kotlinx.coroutines.Dispatchers.Default) {
                              val editionsByWork = editions.groupBy { it.workId }
                              val editionsByMergeKey = editions.groupBy { it.mergeKey }
                              books.map { book ->
                                val workId = workIds[book.key] ?: book.result.key
                                val ownEditions = editionsByWork[workId] ?: editionsByMergeKey[book.result.mergeKey].orEmpty()
                                val provenWorkId = workIds[book.key]
                                val result = canonicalCards[book.key]?.withCoverFallback(book.result.coverImageUrl)
                                    ?: provenWorkId?.let { book.result.copy(catalogWorkId = it) } ?: book.result
                                book.copy(result = result,
                                    completed = if (provenWorkId != null) provenWorkId in completedKeys else book.result.key in completedKeys,
                                    genres = if (provenWorkId != null) genres[workId].orEmpty() else book.genres,
                                    languages = if (provenWorkId != null) ownEditions.mapNotNull { row -> row.language?.takeIf(String::isNotBlank) }.toSet() else book.languages,
                                    editions = ownEditions.map { row -> DiscoveryCollectionEdition(row.editionId, row.language, row.durationSeconds, row.narrator) })
                              }
                            }
                            if (request == discoveryRequest) viewModel.openOverviewCollection(OverviewCollectionRoute(title, enriched, onOpen, workIds))
                        }
                    },
                    catalogLanguages = catalogLanguages,
                    hideFinished = hideFinished,
                    includeUnknown = includeUnknown,
                    onResetAllFilters = viewModel::resetCatalogFilters,
                    completedWorkKeys = completedPreviewKeys,
                    previewLanguages = contentLanguages,
                    updateBanner = updateBannerSlot,
                    isCatalogLoading = isCatalogLoading,
                    hasLibraryBooks = allBooks.isNotEmpty(),
                    sections = sections,
                    genreFacetOptions = genreFacetOptions,
                    collections = collections,
                    newArrivals = newArrivals,
                    // #523 — the collective source blocks (stale-while-revalidate).
                    collectiveBlocks = collectiveBlocks,
                    onOpenCollectiveCard = viewModel::openCollectiveCard,
                    peopleNewArrivals = peopleNewArrivals,
                    recommendedBooks = recommendedBooks,
                    recommendationsReady = recommendationsReady,
                    personalCycles = cycleShelves.personal,
                    similarCycles = cycleShelves.similar,
                    shortBooks = durationBooks.short.map { it.asCatalogBook() },
                    longBooks = durationBooks.long.map { it.asCatalogBook() },
                    workFeedItems = workFeedItems,
                    feedGenreFilters = feedGenreFilters,
                    feedDurationFilters = feedDurationFilters,
                    feedSortByTitle = feedSortByTitle,
                    feedSharedLibraryOnly = feedSharedLibraryOnly,
                    // Spec-45 (#405) T6 (#494): the «Мова» chip mirrors the ONE
                    // persisted preference (both on = «Усі»); one tap cycles it.
                    contentLanguages = null,
                    onOpenContentLanguages = viewModel::openContentLanguages,
                    onRefreshCatalog = refreshCatalog,
                    onGoToLibrary = { viewModel.selectTab(com.slukhayka.audiobooks.ui.SelectedTab.LIBRARY) },
                    onOpenTop100 = { viewModel.openTop100() },
                    onOpenPeople = openPeople,
                    navigationPinned = true,
                    onOpenSeriesIndex = { viewModel.openCatalogSeriesIndex() },
                    onOpenCollectionsIndex = { viewModel.openCatalogCollectionsIndex() },
                    onOpenSeries = { title, url -> viewModel.openSeries(title, url) },
                    onOpenGlobalSearchResult = { viewModel.openGlobalSearchResult(it) },
                    onMarkPeopleNewArrivalsSeen = {
                        scope.launch {
                            peopleNewArrivals.bookmarkKeys.forEach { personBookmarks.markSeen(it) }
                        }
                    },
                    onOpenRecommendedBook = { viewModel.openRecommendedBook(it) },
                    onOpenCatalogBook = { viewModel.openCatalogBook(it) },
                    onOpenWorkFeedRow = { viewModel.openWorkFeedRow(it) },
                    onPlayWorkFeedRow = { viewModel.playWorkFeedRow(it) },
                    catalogCardActionState = catalogCardActionState,
                    onCancelCatalogCardAction = viewModel::cancelCatalogCardAction,
                    onOpenCatalogBrowser = viewModel::openCatalogBrowserRequired,
                    onPreflightGlobalSearchResult = viewModel::preflightGlobalSearchResult,
                    onPreflightCatalogBook = viewModel::preflightCatalogBook,
                    onRecommendationShown = viewModel::recommendationShown,
                    onPreflightWorkFeedRow = viewModel::preflightWorkFeedRow,
                    onBookClick = onBookClick,
                    onSetFeedGenreFilters = { viewModel.setFeedGenreFilters(it) },
                    onSetFeedDurationFilters = { viewModel.setFeedDurationFilters(it) },
                    onSetFeedSortByTitle = { viewModel.setFeedSortByTitle(it) },
                    onSetFeedSharedLibraryOnly = { viewModel.setFeedSharedLibraryOnly(it) },
                    onOpenFeedFilters = { showWorkFeedFilters = true },
                    feedFilterTriggerModifier = Modifier.focusRequester(workFeedFilterTriggerFocusRequester),
                    onOpenWebSource = onOpenWebSource,
                    // Spec-51 (#693) — «Добірки слухачів»: the top public
                    // collections, ranked by the same rule as the book-page block.
                    // #1507: rendered inside homeFeedContent, BEFORE the feed.
                    publicCollectionsRail = {
                        com.slukhayka.audiobooks.ui.screens.collections.PublicCollectionsRail(
                            rows = publicCollectionRailRows,
                            onOpen = { viewModel.openPublicCollection(it) },
                            onOpenCurator = { authorId ->
                                val pseudonym = publicCollectionRailRows
                                    .firstOrNull { it.authorId == authorId }?.pseudonym.orEmpty()
                                viewModel.openCuratorProfile(authorId, pseudonym)
                            }
                        )
                    },
                    onRecommendationFeedback = { rec, kind ->
                        scope.launch {
                            val token = withContext(kotlinx.coroutines.Dispatchers.IO) {
                                viewModel.recommendationPersonalization.applyFeedback(
                                    rec.candidate.id,
                                    rec.candidate.author,
                                    kind
                                )
                            } ?: return@launch
                            val result = recommendationSnackbar.showSnackbar(
                                message = recommendationUpdated,
                                actionLabel = cancelLabel,
                                withDismissAction = true
                            )
                            if (result == SnackbarResult.ActionPerformed) {
                                withContext(kotlinx.coroutines.Dispatchers.IO) {
                                    viewModel.recommendationPersonalization.undo(token)
                                }
                            }
                        }
                    },
                    showRecommendationConsent = com.slukhayka.audiobooks.data.recommend.PrivateRecommendationLearning.PRODUCTION_UPLOAD_ENABLED &&
                        recommendationSettings.shouldOfferSharedLearning(System.currentTimeMillis()),
                    onOpenRecommendationConsent = { showRecommendationDisclosure = true },
                    onDeclineRecommendationConsent = viewModel.recommendationPersonalization::declineSharedLearning,
                    recommendationDisclosureTriggerModifier = Modifier
                        .focusRequester(recommendationDisclosureTriggerFocusRequester)
                        .testTag("recommendation_disclosure_trigger")
                )

                // Spec-9: the full library list lives in Медіатека (Library tab),
                // not at the bottom of Огляд.
            }
            }
        }
        SnackbarHost(
            hostState = recommendationSnackbar,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 80.dp)
        )
    }
    BackHandler(enabled = discoveryCollection != null) { viewModel.closeOverviewCollection() }
    discoveryCollection?.let { open ->
        val refreshedBooks = rememberCatalogueCollectionBooks(sourceCatalog, open.books.map { it.key })
        DiscoveryCollectionScreen(
            title = open.title,
            books = remember(open.books, refreshedBooks, completedWorkKeys) { open.books.map { book ->
                val metadata = refreshedBooks[book.key]
                val canonicalWorkId = metadata?.result?.catalogWorkId ?: book.result.catalogWorkId ?: open.workIds[book.key]
                book.copy(result = metadata?.result ?: book.result,
                    genres = metadata?.genres ?: book.genres, languages = metadata?.languages ?: book.languages,
                    editions = metadata?.editions ?: book.editions,
                    libraryBook = metadata?.libraryBook ?: book.libraryBook,
                    completed = canonicalWorkId?.let { it in completedWorkKeys } ?: (book.result.key in completedWorkKeys))
            } },
            actionState = catalogCardActionState,
            onOpenBrowser = viewModel::openCatalogBrowserRequired,
            onBackClick = viewModel::closeOverviewCollection,
            onBookClick = viewModel::openGlobalSearchResult,
            onOpenMember = { member, editionId ->
                if (editionId != null) viewModel.openCollectionEdition(member.result, editionId) else open.onOpen(member)
            },
            onOpenEdition = viewModel::openCollectionEdition,
            onHideCompletedChange = viewModel::setFeedHideFinished,
            onSearchAll = { query -> viewModel.closeOverviewCollection(); viewModel.updateSearchQuery(query) }
        )
    }
    // Spec-51 (#693) — reading a collection / a curator straight from Слухати.
    //
    // #1822 — the page and the answer to its report share ONE owner. The
    // answer arrives on a replay-less event flow, so it is collected while
    // this screen is on screen, and its snackbar is drawn ABOVE the
    // full-screen page (the feed host is covered by it) while outliving the
    // page a stored report closes — that is where the undo of the local hide is
    // offered.
    PublicCollectionActionFeedback(
        reportResults = viewModel.collectionReportResults,
        snackbarHostState = collectionFeedbackSnackbar,
        onReported = viewModel::closePublicCollection,
        onUndoLocalHide = viewModel::unhideReportedCollection
    )
    Box(modifier = Modifier.fillMaxSize()) {
        openedPublicCollection?.let { open ->
            val publicCatalogueBooks = rememberCatalogueCollectionBooks(sourceCatalog, open.bookIds)
            // #1821 — the author state of this sheet: no self-rating, no
            // report; a hidden own collection keeps only its delete (US25,
            // US34). The rule is the book page's, so both surfaces agree.
            val authorActions = publicCollectionAuthorActions(open.authorId, listenerProfile?.uid)
            val vote = com.slukhayka.audiobooks.ui.screens.collections.collectionVoteControls(
                viewModel.collectionVotes, open, listenerProfile?.uid,
            )
            com.slukhayka.audiobooks.ui.screens.collections.CollectionPage(
                title = open.title,
                onClose = { viewModel.closePublicCollection() },
                testTag = "public_collection_page"
            ) {
                com.slukhayka.audiobooks.ui.screens.collections.PublicCollectionContent(
                    collection = open,
                    availableBooks = allBooks,
                    completedWorkKeys = completedWorkKeys,
                    catalogueBooksById = publicCatalogueBooks,
                    onHideCompletedChange = viewModel::setFeedHideFinished,
                    onOpenEdition = viewModel::openCollectionEdition,
                    actionState = catalogCardActionState,
                    onOpenBrowser = viewModel::openCatalogBrowserRequired,
                    onOpenMember = { member, editionId ->
                        scope.launch {
                            val local = withContext(kotlinx.coroutines.Dispatchers.IO) {
                                libraryEntries.getBookSync(member.key)
                                    ?: member.libraryBook?.takeIf { member.result.sources.isEmpty() }
                            }
                            when {
                                editionId != null -> viewModel.openCollectionEdition(member.result, editionId)
                                local != null -> onBookClick(local.id)
                                member.result.sources.isNotEmpty() -> viewModel.openGlobalSearchResult(member.result)
                            }
                        }
                    },
                    onSearchAll = { query ->
                        viewModel.closePublicCollection()
                        viewModel.closeCuratorProfile()
                        viewModel.closeOverviewCollection()
                        viewModel.updateSearchQuery(query)
                    },

                    originalAvailableLocally = allBooks.any { it.id in open.bookIds },
                    onSaveForYou = {
                        viewModel.saveForkOfPublished(open.documentId)
                        viewModel.closePublicCollection()
                    },
                    myStars = vote.stars,
                    isOwn = authorActions.isOwn,
                    onVote = if (authorActions.isOwn) ({ _: Int -> }) else vote.onVote,
                    onReport = if (authorActions.canReport) {
                        {
                            viewModel.reportCollection(
                                open.bookIds.firstOrNull().orEmpty(),
                                open.documentId,
                                open.collectionId
                            )
                        }
                    } else {
                        null
                    },
                    // #696/#1821 — the author's only action on a hidden own
                    // collection is the delete already owned by the ViewModel.
                    onDelete = if (authorActions.canDelete) {
                        { viewModel.deleteOwnPublishedCollection(open.documentId) }
                    } else {
                        null
                    }
                )
            }
        }
        curatorProfilePseudonym?.let { pseudonym ->
            com.slukhayka.audiobooks.ui.screens.collections.CollectionPage(
                title = pseudonym,
                onClose = { viewModel.closeCuratorProfile() },
                testTag = "curator_profile_page"
            ) {
                com.slukhayka.audiobooks.ui.screens.collections.CuratorProfileContent(
                    pseudonym = pseudonym,
                    rows = curatorProfileRows,
                    showcase = curatorProfileShowcase,
                    onOpen = { documentId ->
                        viewModel.closeCuratorProfile()
                        viewModel.openPublicCollection(documentId)
                    }
                )
            }
        }
        SnackbarHost(
            hostState = collectionFeedbackSnackbar,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 80.dp)
                // ADR-0014 — the refusal is spoken, not merely drawn; the book
                // page marks its host the same way.
                .semantics { liveRegion = LiveRegionMode.Polite }
        )
    }
    if (showWorkFeedFilters) {
        WorkFeedFilterSheet(
            selectedGenreIds = feedGenreFilters,
            genres = genreFacetOptions,
            onGenresChange = { viewModel.setFeedGenreFilters(it) },
            onDismiss = { showWorkFeedFilters = false },
            selectedDurationBucketIds = feedDurationFilters,
            onDurationBucketsChange = { viewModel.setFeedDurationFilters(it) },
            sharedLibraryOnly = feedSharedLibraryOnly,
            onSharedLibraryOnlyChange = viewModel::setFeedSharedLibraryOnly,
            selectedCatalogLanguages = catalogLanguages,
            catalogLanguageOptions = catalogLanguageOptions,
            onCatalogLanguagesChange = viewModel::setFeedCatalogLanguages,
            hideFinished = hideFinished,
            onHideFinishedChange = viewModel::setFeedHideFinished,
            onResetAll = viewModel::resetCatalogFilters
        )
    }
    RecommendationDisclosureDialog(
        visible = showRecommendationDisclosure,
        returnFocusRequester = recommendationDisclosureTriggerFocusRequester,
        onAgree = {
            viewModel.recommendationPersonalization.setSharedLearningConsent(true)
            showRecommendationDisclosure = false
        },
        onDecline = {
            viewModel.recommendationPersonalization.declineSharedLearning()
            showRecommendationDisclosure = false
        },
        onDismiss = { showRecommendationDisclosure = false }
    )
}

/** The complete non-modal Огляд layer, including its Snackbar feedback. */
@Composable
internal fun HomeModalUnderlay(
    modalVisible: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    Box(
        modifier = modifier
            .testTag("home_modal_underlay")
            .accessibilityModalBackground(modalVisible),
        content = content
    )
}

@Composable
fun RecommendationDisclosureDialog(
    visible: Boolean,
    returnFocusRequester: FocusRequester,
    onAgree: () -> Unit,
    onDecline: () -> Unit,
    onDismiss: () -> Unit
) {
    val title = stringResource(R.string.recommendation_disclosure_title)
    val headingFocusRequester = remember { FocusRequester() }
    var restoreFocusAfterClose by remember { mutableStateOf(false) }

    LaunchedEffect(visible) {
        if (visible) {
            restoreFocusAfterClose = true
        } else if (restoreFocusAfterClose) {
            withFrameNanos { }
            runCatching { returnFocusRequester.requestFocus() }
            restoreFocusAfterClose = false
        }
    }

    if (!visible) return

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier
            .testTag("recommendation_disclosure_dialog")
            .accessibilityPane(title),
        title = {
            LaunchedEffect(Unit) {
                withFrameNanos { }
                headingFocusRequester.requestFocus()
            }
            Text(
                text = title,
                modifier = Modifier
                    .focusRequester(headingFocusRequester)
                    .focusable()
                    .semantics { heading() }
                    .testTag("recommendation_disclosure_heading")
            )
        },
        text = { Text(stringResource(R.string.recommendation_disclosure_body)) },
        confirmButton = {
            TextButton(
                onClick = onAgree,
                modifier = Modifier.testTag("recommendation_disclosure_agree")
            ) { Text(stringResource(R.string.recommendation_disclosure_agree)) }
        },
        dismissButton = {
            TextButton(
                onClick = onDecline,
                modifier = Modifier.testTag("recommendation_disclosure_decline")
            ) { Text(stringResource(R.string.recommendation_disclosure_decline)) }
        }
    )
}

/** Honest, one-shot visible state for the cross-source search. */
@Composable
fun GlobalSearchStatus(
    isLoading: Boolean,
    hasError: Boolean,
    resultsEmpty: Boolean,
    modifier: Modifier = Modifier
) {
    if (!resultsEmpty && !isLoading && !hasError) return
    val message = when {
        isLoading -> stringResource(R.string.search1826_loading)
        hasError -> stringResource(R.string.search1826_partial_failure)
        else -> stringResource(R.string.search1826_no_results)
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = PaperInkDimens.SpacePage, vertical = PaperInkDimens.SpaceMd)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
            .testTag("global_search_status"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (isLoading) {
            CircularProgressIndicator(
                modifier = Modifier
                    .size(28.dp)
                    .clearAndSetSemantics { },
                color = MaterialTheme.colorScheme.primary
            )
        }
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = if (hasError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * Огляд header (IA §4 «Огляд»; expressive «Основні екрани»): brand row with
 * the gear + [🔄] refresh, and the permanently visible search field the tab
 * owns. Finding new content belongs to «Огляд», so the field is never hidden
 * behind an action: it renders above every shelf, and ✕ clears the query in
 * place — the field itself never leaves the screen («Постійно видимий
 * пошук»). State is hoisted so snapshot tests pin the empty and the typed
 * field without a ViewModel; the system Back clears a typed query too.
 * Genre filtering lives only in the feed sheet.
 *
 * v1.4 C5 (ADR-0033): the brand lockup renders through the canonical
 * [AppTabHeader] — one tab-header model across all four tabs.
 */
@Composable
fun HomeHeader(
    searchQuery: String,
    onRefresh: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    /** ADR-0049 / #860 — the gear opens Settings from THIS root. */
    onOpenSettings: () -> Unit = {}
) {
    val searchFieldLabel = stringResource(R.string.a11y_search_books)
    val refreshDescription = stringResource(R.string.a11y_refresh_catalogue)

    // The screen's chrome takes the direction's theme before the un-migrated
    // rails below do: a root can be migrated in pieces exactly like «Слухати».
    PaperInkThemedContent {
        Column(modifier = modifier.fillMaxWidth()) {
            PaperInkTabHeader(
                title = stringResource(if (searchQuery.isNotBlank()) R.string.lib_search_section_title else R.string.nav_explore),
                onBackClick = if (searchQuery.isNotBlank()) ({ onSearchQueryChange("") }) else null,
                compact = searchQuery.isNotBlank(),
                onSettingsClick = if (searchQuery.isBlank()) onOpenSettings else null,
                actions = {
                    if (searchQuery.isBlank()) {
                        // F15/F34 class: this was the ONE header action below the
                        // 48 dp floor (a bare 44 dp circle) while every other
                        // root's action/gear is 48 dp. It stays quiet — no tonal
                        // disc — but the target is the canonical TouchTarget.
                        Box(
                            modifier = Modifier
                                .size(PaperInkDimens.TouchTarget)
                                .clip(CircleShape)
                                .clickable(onClick = onRefresh)
                                .testTag("home_refresh")
                                .semantics {
                                    contentDescription = refreshDescription
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = PaperInkIcons.Refresh,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(PaperInkIconSizes.Chrome),
                            )
                        }
                    }
                },
            )

            Spacer(modifier = Modifier.height(PaperInkDimens.SpaceSm))

            RootSearchField(
                query = searchQuery,
                onQueryChange = onSearchQueryChange,
                hint = searchFieldLabel,
                label = searchFieldLabel,
                clearContentDescription = stringResource(R.string.a11y_clear_search),
                inputTag = "home_search_input",
                surfaceTag = "home_search_surface",
                clearTag = "home_search_clear",
                modifier = Modifier.padding(horizontal = PaperInkDimens.SpacePage),
            )
        }
    }
}

/**
 * spec-18 T3 (#114) — the Огляд «За тривалістю» section: two horizontal
 * cover rows — «Короткі — до 5 годин» (under 5 h) and «Довгі — від 10 годин»
 * (10 h and up). The bucketing itself is the pure
 * [com.slukhayka.audiobooks.data.duration.DurationBuckets] module; this
 * composable only renders what it is handed, so the snapshot seam pins it
 * from fixture data. Hidden entirely when both rows are empty.
 * Cards are the same cover-first canonical [PosterCard] as every Огляд row;
 * tapping opens the book page.
 *
 * spec-28 (#195): the headers are human-named shelves, not filter labels
 * (US-15) — the numbers state the REAL bucket bounds (DurationBuckets:
 * short < 5 h, long >= 10 h), so the label never lies about the content
 * (ADR-0014).
 */
@Composable
fun DurationSection(
    shortBooks: List<CatalogBook>,
    longBooks: List<CatalogBook>,
    onBookClick: (String) -> Unit,
    onOpenClick: (CatalogBook) -> Unit = { onBookClick(it.id) },
    actionState: CatalogCardActionState = CatalogCardActionState.Idle,
    onOpenBrowser: () -> Unit = {},
    onPreflight: (CatalogBook) -> Unit = {},
    onShowAll: ((String, List<CatalogBook>) -> Unit)? = null,
    shortPreview: List<CatalogBook>? = null,
    longPreview: List<CatalogBook>? = null,
    modifier: Modifier = Modifier
) {
    if (shortBooks.isEmpty() && longBooks.isEmpty()) return
    Column(modifier = modifier.testTag("duration_section")) {
        if (shortBooks.isNotEmpty()) {
            val shortTitle = stringResource(R.string.home_short_books)
            OverviewShelfHeader(shortTitle, onShowAll?.let { { it(shortTitle, shortBooks) } },
                collapsedCount = shortBooks.size.takeIf { shortPreview?.isEmpty() == true })
            if (shortPreview?.isEmpty() != true) LazyRow(
                contentPadding = PaddingValues(horizontal = PaperInkDimens.SpacePage),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.testTag("duration_short_row")
            ) {
                items(shortPreview ?: shortBooks, key = { it.id }) { book ->
                    PosterCard(
                        title = book.title,
                        coverUrl = book.coverImageUrl,
                        author = book.author,
                        onClick = { onOpenClick(book) },
                        duration = if (book.totalDurationSeconds > 0L) {
                            MainViewModel.formatTime(book.totalDurationSeconds)
                        } else {
                            null
                        },
                        preflightKey = book.id,
                        onPreflight = { onPreflight(book) },
                        testTag = "catalog_book_${book.id}",
                        actionHost = { CatalogCardStatus(book.id, actionState, onOpenBrowser) }
                    )
                }
            }
        }
        if (longBooks.isNotEmpty()) {
            val longTitle = stringResource(R.string.home_long_books)
            OverviewShelfHeader(longTitle, onShowAll?.let { { it(longTitle, longBooks) } },
                collapsedCount = longBooks.size.takeIf { longPreview?.isEmpty() == true })
            if (longPreview?.isEmpty() != true) LazyRow(
                contentPadding = PaddingValues(horizontal = PaperInkDimens.SpacePage),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.testTag("duration_long_row")
            ) {
                items(longPreview ?: longBooks, key = { it.id }) { book ->
                    PosterCard(
                        title = book.title,
                        coverUrl = book.coverImageUrl,
                        author = book.author,
                        onClick = { onOpenClick(book) },
                        duration = if (book.totalDurationSeconds > 0L) {
                            MainViewModel.formatTime(book.totalDurationSeconds)
                        } else {
                            null
                        },
                        preflightKey = book.id,
                        onPreflight = { onPreflight(book) },
                        testTag = "catalog_book_${book.id}",
                        actionHost = { CatalogCardStatus(book.id, actionState, onOpenBrowser) }
                    )
                }
            }
        }
    }
}

/**
 * ADR-0041 / #733 — the library-first «Новинки» rail: one card per recently
 * imported Work, newest first, with the badge of the source it was imported
 * from. It reads the Медіатека only (never a live Source Catalog), so it
 * stays readable offline and changes the instant an entry is imported or
 * removed. Public and stateless (pure `@Composable` inputs) so the snapshot
 * seam can pin the rail from fixture data.
 */
@Composable
fun NewArrivalsRail(
    arrivals: List<LibraryNewArrival>,
    onBookClick: (AudiobookEntity) -> Unit,
    onShowAll: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    totalCount: Int = arrivals.size,
) {
    Column(modifier = modifier.testTag("new_arrivals_rail")) {
        OverviewShelfHeader(stringResource(R.string.home_new_arrivals), onShowAll,
            collapsedCount = totalCount.takeIf { arrivals.isEmpty() })
        if (arrivals.isNotEmpty()) LazyRow(
            contentPadding = PaddingValues(horizontal = PaperInkDimens.SpacePage),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(arrivals.take(20), key = { it.workKey }) { arrival ->
                // Sized by the card itself: legacy 120 dp, paper shelf 132 dp.
                // A fixed `width(PosterWidth)` here squeezed the paper cover to
                // 120×198 (a stretched 2:3) — see #1546.
                Column {
                    PosterCard(book = arrival.book, onClick = { onBookClick(arrival.book) })
                    if (arrival.sourceName.isNotBlank()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        MetadataChip(source = arrival.sourceName)
                    }
                }
            }
        }
    }
}

/** #402 — personal, locally-derived shelf above the general discovery feed. */
@Composable
fun PeopleNewArrivalsRail(
    results: List<GlobalSearchResult>,
    newCount: Int,
    onBookClick: (GlobalSearchResult) -> Unit,
    onMarkSeen: () -> Unit,
    onShowAll: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.testTag("people_new_arrivals_rail")) {
        // #562 C1 (ADR-0033): the rail now renders through the canonical
        // header — the count is the header's subtitle, not a free-standing
        // badge row (R10), and marking seen rides the header's action slot.
        AppSectionHeader(
            title = stringResource(R.string.home_people_new_arrivals),
            topPadding = if (results.isEmpty()) AppDimens.SpaceSm else AppDimens.SpaceSection,
            count = pluralStringResource(R.plurals.home_people_new_count, newCount, newCount),
            action = {
                onShowAll?.let { TextButton(onClick = it) { Text(stringResource(R.string.catalog1826_see_all), maxLines = 1, overflow = TextOverflow.Ellipsis) } }
                IconButton(
                    onClick = onMarkSeen,
                    modifier = Modifier.testTag("people_new_arrivals_badge")
                ) {
                    Icon(
                        imageVector = PaperInkIcons.Check,
                        contentDescription = stringResource(R.string.a11y_people_new_mark_seen)
                    )
                }
            }
        )
        if (results.isNotEmpty()) LazyRow(
            contentPadding = PaddingValues(horizontal = PaperInkDimens.SpacePage),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(results, key = { it.key }) { result ->
                PosterCard(result = result, onClick = { onBookClick(result) })
            }
        }
    }
}

/** The first recommended shelf gives the title, author and reason their own column. */
@Composable
fun RecommendedBookCard(
    rec: com.slukhayka.audiobooks.data.recommend.RecommendationEngine.Recommendation,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    actionState: CatalogCardActionState = CatalogCardActionState.Idle,
    onOpenBrowser: () -> Unit = {},
    onShown: () -> Unit = {},
    onFeedback: (String) -> Unit = {},
    shelfIds: List<String> = emptyList()
) {
    var visible by remember(rec.candidate.id) { mutableStateOf(false) }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val shown by rememberUpdatedState(onShown)
    if (visible && lifecycle == androidx.lifecycle.Lifecycle.State.RESUMED) {
        LaunchedEffect(rec.candidate.id, shelfIds) {
            kotlinx.coroutines.delay(1000)
            shown()
        }
    }
    val reasonLine = if (rec.isExploration && rec.sourceLabel != null) {
        stringResource(R.string.home_recommendation_source_badge, rec.sourceLabel)
    } else if (rec.reasonTitle.isNotBlank()) {
        stringResource(R.string.home_cycle_similar, rec.reasonTitle)
    } else {
        null
    }
    val book = rec.candidate
    Column(modifier = modifier.widthIn(max = 420.dp).fillMaxWidth()) {
        BoxWithConstraints(
            Modifier
                .fillMaxWidth()
                .onGloballyPositioned { coordinates ->
                    val bounds = coordinates.boundsInWindow()
                    val area = coordinates.size.width.toFloat() * coordinates.size.height
                    visible = area > 0 && bounds.width * bounds.height >= area / 2
                }
                .testTag("recommended_${book.id}")
                .clickable(
                    role = Role.Button,
                    onClickLabel = stringResource(R.string.a11y_open_work, book.title),
                    onClick = onClick,
                )
        ) {
            val stacked = maxWidth < 260.dp ||
                androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.4f
            val jacketWidth = (maxWidth * if (stacked) 0.6f else 0.39f).coerceAtMost(148.dp)
            @Composable
            fun Jacket() {
                Box {
                    CatalogCoverImage(
                        coverImageUrl = book.coverImageUrl,
                        title = book.title,
                        genre = book.genre,
                        semantics = BookCoverSemantics.Decorative,
                        modifier = Modifier.width(jacketWidth).aspectRatio(2f / 3f)
                            .clip(RoundedCornerShape(PaperInkDimens.RadiusSmall)),
                    )
                    Box(Modifier.align(Alignment.BottomEnd)) {
                        RecommendationMenu(rec, onFeedback)
                    }
                }
            }
            @Composable
            fun Details() {
                Column(verticalArrangement = Arrangement.spacedBy(PaperInkDimens.SpaceXs)) {
                    Text(book.title, style = PaperInkType.SectionTitle, maxLines = 4,
                        overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurface)
                    if (book.author.isNotBlank()) {
                        Text(book.author, style = PaperInkType.Body, maxLines = 2,
                            overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (reasonLine != null) {
                        Spacer(Modifier.height(PaperInkDimens.SpaceSm))
                        Text(reasonLine, style = PaperInkType.Meta, maxLines = 3,
                            overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.tertiary)
                    }
                }
            }
            if (stacked) {
                Column(verticalArrangement = Arrangement.spacedBy(PaperInkDimens.SpaceMd)) {
                    Jacket()
                    Details()
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(PaperInkDimens.SpaceLg)) {
                    Jacket()
                    Details()
                }
            }
        }
        CatalogCardStatus(book.id, actionState, onOpenBrowser)
    }
}

@Composable
private fun RecommendationMenu(
    rec: com.slukhayka.audiobooks.data.recommend.RecommendationEngine.Recommendation,
    onFeedback: (String) -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    var feedbackExpanded by remember { mutableStateOf(false) }
    IconButton(
        onClick = { menuExpanded = true },
        colors = IconButtonDefaults.iconButtonColors(
            containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
        modifier = Modifier
            .size(AppDimens.TouchTarget)
            .testTag("recommendation_menu_${rec.candidate.id}")
    ) {
        Icon(
            PaperInkIcons.More,
            contentDescription = stringResource(
                R.string.a11y_recommendation_actions,
                rec.candidate.title
            )
        )
    }
    DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.home_not_recommend)) },
            onClick = {
                menuExpanded = false
                feedbackExpanded = true
            }
        )
    }
    DropdownMenu(expanded = feedbackExpanded, onDismissRequest = { feedbackExpanded = false }) {
        FeedbackMenuItem(
            stringResource(R.string.a11y_hide_recommended_work, rec.candidate.title)
        ) {
            onFeedback(com.slukhayka.audiobooks.data.db.RecommendationPreferenceEntity.HIDE_WORK)
            feedbackExpanded = false
        }
        FeedbackMenuItem(
            stringResource(R.string.a11y_reduce_similar_recommendations, rec.candidate.title)
        ) {
            onFeedback(com.slukhayka.audiobooks.data.db.RecommendationPreferenceEntity.REDUCE_SIMILAR)
            feedbackExpanded = false
        }
        if (rec.candidate.author.isNotBlank()) {
            FeedbackMenuItem(
                stringResource(R.string.a11y_hide_recommended_author, rec.candidate.author)
            ) {
                onFeedback(com.slukhayka.audiobooks.data.db.RecommendationPreferenceEntity.HIDE_AUTHOR)
                feedbackExpanded = false
            }
        }
    }
}

@Composable
private fun FeedbackMenuItem(label: String, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text(label) }, onClick = onClick)
}

/**
 * spec-28 (#198) — the Огляд five-chip navigation row (Рейтинг / Виконавці /
 * Автори / Серії / Колекції), as [NavigationChip]s per ADR-0018: filled,
 * outline-free — the «перейти» form, never the filter form. Public and
 * stateless (pure callbacks) so the snapshot seam pins the real row.
 */
@Composable
fun CatalogNavRow(
    onTop100Click: () -> Unit,
    onPeopleClick: (com.slukhayka.audiobooks.ui.PeopleKind) -> Unit,
    onSeriesClick: () -> Unit,
    onCollectionsClick: () -> Unit,
    leadingModes: (@Composable () -> Unit)? = null,
) {
    // spec-46 T16 (#577): every chip label is chrome and comes from the
    // resources; the people chips carry a stable PeopleKindType, never the
    // localized title, so an English run opens the same index.
    //
    // F26/F6: 20 dp page padding (the direction's grid, not the legacy 16) and
    // a right-edge fade that appears only while the row can still scroll, so
    // the last chip never looks cut off without a hint that the row moves.
    val chipsState = androidx.compose.foundation.lazy.rememberLazyListState()
    val showScrollHint by remember {
        derivedStateOf { chipsState.canScrollForward }
    }
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = PaperInkDimens.SpaceMd, bottom = PaperInkDimens.SpaceXs)
            .then(if (showScrollHint) Modifier.testTag("home_chips_scroll_hint") else Modifier)
    ) {
        val availableWidth = (maxWidth - PaperInkDimens.SpacePage * 2).coerceAtLeast(1.dp)
        LazyRow(
            verticalAlignment = Alignment.CenterVertically,
            state = chipsState,
            modifier = Modifier.testTag("home_chips_row").then(
                if (!showScrollHint) Modifier else Modifier
                    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                    .drawWithCache {
                        val mask = Brush.horizontalGradient(
                            colors = listOf(Color.Black, Color.Transparent),
                            startX = size.width - 24.dp.toPx(),
                            endX = size.width,
                        )
                        onDrawWithContent {
                            drawContent()
                            drawRect(mask, blendMode = BlendMode.DstIn)
                        }
                    }
            ),
            contentPadding = PaddingValues(horizontal = PaperInkDimens.SpacePage),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (leadingModes != null) {
                item(key = "overview_modes") {
                    Box(Modifier.widthIn(max = availableWidth)) { leadingModes() }
                }
            }
            item {
                NavigationChip(title = stringResource(R.string.catalog_nav_rating), onClick = onTop100Click)
            }
            item {
                NavigationChip(
                    title = stringResource(R.string.people_narrators_title),
                    onClick = {
                        // #736 — the narrator index is local (the Медіатека), so a
                        // PeopleKind carries no provider URL anymore.
                        onPeopleClick(
                            com.slukhayka.audiobooks.ui.PeopleKind(
                                com.slukhayka.audiobooks.ui.PeopleKindType.NARRATORS,
                                url = ""
                            )
                        )
                    }
                )
            }
            item {
                NavigationChip(
                    title = stringResource(R.string.author_index_title),
                    onClick = {
                        onPeopleClick(
                            com.slukhayka.audiobooks.ui.PeopleKind(
                                com.slukhayka.audiobooks.ui.PeopleKindType.AUTHORS,
                                url = ""
                            )
                        )
                    }
                )
            }
            // spec-28 (#189): «Серії» — a pushed index of every series aggregated
            // from the catalogue sections (the «Цикли» row), deduplicated by URL.
            // Tapping a series opens the existing series page.
            item {
                NavigationChip(
                    title = stringResource(R.string.series_index_title),
                    onClick = onSeriesClick
                )
            }
            // spec-28 (#190): «Колекції» — a pushed index of every matched smart
            // collection; tapping a book resolves-and-plays exactly like the
            // inline collection cards.
            item {
                NavigationChip(
                    title = stringResource(R.string.collections_index_title),
                    onClick = onCollectionsClick
                )
            }
        }
    }
}

/**
 * First-run empty catalogue: no mocks, just clear actions (spec #8 T1/T6).
 *
 * spec-46 T16 (#577) made it a thin facade over the canonical empty state; #1766
 * moved that state to [EmptyStatePanel] so «Огляд» matches the other five
 * surfaces: Literata title, one short line, ONE primary action and a quiet link.
 */
@Composable
fun EmptyCatalogState(
    onRefreshClick: () -> Unit,
    onImportClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    // #1766 (audit U9/U13): the canonical paper empty state — one Literata
    // title, one short line, ONE primary action (refresh) and the import path
    // as a quiet link. The caller (`homeFeedContent`) hands it the viewport.
    EmptyStatePanel(
        title = stringResource(R.string.home_empty_catalog_title),
        body = stringResource(R.string.home_empty_catalog_body),
        modifier = modifier,
        action = {
            // #1775 (unslop U1) — the shared primary CTA. This surface used to
            // draw the same invitation at 14 dp while «Слухати» drew a full pill
            // and «Медіатека» 12 dp; one role now has one form.
            EmptyStatePrimaryAction(
                text = stringResource(R.string.a11y_refresh_catalogue),
                onClick = onRefreshClick,
                icon = PaperInkIcons.Refresh,
                testTag = "catalog_empty_refresh",
            )
        },
        quietAction = {
            // #1775 — the shared quiet action (16 dp radius, 48 dp target).
            EmptyStateQuietAction(
                text = stringResource(R.string.home_import_file),
                onClick = onImportClick,
                testTag = "catalog_empty_import",
            )
        },
    )
}

/**
 * spec-42 T1 (#302) — the endless feed's compact sticky toolbar. It exposes
 * one current-value sort control and one selected/unselected filter control.
 * Genre ids are committed immediately as an OR-set through the local facet
 * seam; the sheet has no draft state and repeated taps toggle one value.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun WorkFeedFilters(
    selectedGenreIds: Set<String>,
    sortByTitle: Boolean,
    genres: List<GenreFacetOption>,
    onGenresChange: (Set<String>) -> Unit,
    onSortChange: (Boolean) -> Unit,
    selectedDurationBucketIds: Set<String> = emptySet(),
    onDurationBucketsChange: (Set<String>) -> Unit = {},
    // #831 AC3 — the origin narrowing, IN this sheet rather than a rail of
    // its own (ADR-0015: no second shelf, «Слухати» untouched).
    sharedLibraryOnly: Boolean = false,
    onSharedLibraryOnlyChange: (Boolean) -> Unit = {},
    onOpenFilters: (() -> Unit)? = null,
    filterTriggerModifier: Modifier = Modifier,
    // Spec-45 (#405) T6 (#494): the «Мова» chip — one tap cycles the
    // content-language preference (US8); the chip reads the current state.
    contentLanguages: Set<String>? = null,
    onOpenContentLanguages: () -> Unit = {},
    selectedCatalogLanguages: Set<String> = emptySet(),
    hideFinished: Boolean = false,
    includeUnknown: Boolean = false,
    onResetAll: (() -> Unit)? = null
) {
    var sortExpanded by remember { mutableStateOf(false) }
    var showFilterSheet by rememberSaveable { mutableStateOf(false) }

    val paperInk = LocalPaperInkDesign.current
    val catalogLanguageLabels = ArrayList<String>(selectedCatalogLanguages.size)
    for (lang in selectedCatalogLanguages.sorted()) {
        catalogLanguageLabels.add(catalogLanguageLabel(lang))
    }
    val activeFilterLabels = buildList {
        if (selectedGenreIds.isNotEmpty()) {
            val names = genres.filter { it.id in selectedGenreIds }.map { it.label }
            add(
                if (names.size == selectedGenreIds.size) names.joinToString(", ")
                else stringResource(R.string.discovery_selected_genres, selectedGenreIds.size)
            )
        }
        if (selectedDurationBucketIds.isNotEmpty()) {
            val buckets = EditionDurationPolicy.buckets.filter { it.wireName in selectedDurationBucketIds }
            add(
                if (buckets.isNotEmpty()) buckets.map { discoveryDurationLabel(it) }.joinToString(", ")
                else stringResource(R.string.feed_duration)
            )
        }
        if (catalogLanguageLabels.isNotEmpty()) add(catalogLanguageLabels.joinToString(", "))
        if (hideFinished) add(stringResource(R.string.catalog1826_hide_finished))
        if (includeUnknown && (selectedGenreIds.isNotEmpty() || selectedDurationBucketIds.isNotEmpty() || selectedCatalogLanguages.isNotEmpty())) add(stringResource(R.string.catalog1826_include_unknown))
        if (sharedLibraryOnly) add(stringResource(R.string.feed_origin_only_shared))
    }
    // Only the pinned toolbar needs a solid backdrop to keep moving book text out.
    var pinned by remember { mutableStateOf(false) }
    BoxWithConstraints(Modifier.onPlaced { pinned = it.positionInParent().y <= 0f }) {
        val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale
        val compact = maxWidth < 400.dp * fontScale.coerceAtLeast(1f) || fontScale > 1.3f
        val sortLabel = stringResource(if (sortByTitle) R.string.feed_sort_title else R.string.catalog1826_recently_added)
        val filtersLabel = stringResource(R.string.feed_filters)
        Surface(
            color = when {
                !paperInk -> MaterialTheme.colorScheme.surface
                pinned -> MaterialTheme.colorScheme.surfaceContainerHigh
                else -> Color.Transparent
            },
            contentColor = MaterialTheme.colorScheme.onSurface,
            tonalElevation = if (paperInk) 0.dp else 2.dp,
            modifier = Modifier.fillMaxWidth().testTag("work_feed_toolbar")
        ) {
            Column {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            horizontal = if (paperInk) PaperInkDimens.SpacePage else 16.dp,
                            vertical = if (paperInk) 8.dp else 8.dp,
                        )
                ) {
                    Box {
                        OutlinedButton(
                            onClick = { sortExpanded = true },
                            contentPadding = PaddingValues(horizontal = 12.dp),
                            shape = RoundedCornerShape(percent = 50),
                            border = androidx.compose.foundation.BorderStroke(
                                1.dp,
                                MaterialTheme.colorScheme.outlineVariant,
                            ),
                            modifier = Modifier
                                .height(if (paperInk) 36.dp else 48.dp)
                                .then(if (compact) Modifier.width(56.dp) else Modifier)
                                .semantics { contentDescription = sortLabel }
                                .testTag("feed_sort")
                        ) {
                            if (compact) {
                                Icon(PaperInkIcons.Sort, contentDescription = null)
                            } else {
                                Text(
                                    sortLabel,
                                    style = if (paperInk) PaperInkType.Label else LocalTextStyle.current,
                                    maxLines = 1,
                                    modifier = Modifier.clearAndSetSemantics { }
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Icon(PaperInkIcons.ChevronDown, contentDescription = null)
                            }
                        }
                        DropdownMenu(
                            expanded = sortExpanded,
                            onDismissRequest = { sortExpanded = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.catalog1826_recently_added)) },
                                onClick = {
                                    if (sortByTitle) onSortChange(false)
                                    sortExpanded = false
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.feed_sort_title)) },
                                onClick = {
                                    if (!sortByTitle) onSortChange(true)
                                    sortExpanded = false
                                }
                            )
                        }
                    }
                    FilterChip(
                        // #885 (wave 3) — same pill as the other chips; this
                        // trigger sits in the same row and had the same M3 8 dp
                        // default, so leaving it would have made the row disagree
                        // with itself.
                        shape = RoundedCornerShape(AppDimens.RadiusPill),
                        selected = activeFilterLabels.isNotEmpty(),
                        onClick = {
                            if (onOpenFilters != null) onOpenFilters() else showFilterSheet = true
                        },
                        label = {
                            if (compact) {
                                Icon(PaperInkIcons.Filter, null, Modifier.size(if (paperInk) PaperInkIconSizes.CompactAction else PaperInkIconSizes.Header))
                            } else {
                                Text(
                                    filtersLabel,
                                    style = if (paperInk) PaperInkType.Label else LocalTextStyle.current,
                                    maxLines = 1,
                                    modifier = Modifier.clearAndSetSemantics { }
                                )
                            }
                        },
                        leadingIcon = if (compact) null else { {
                            Icon(
                                imageVector = PaperInkIcons.Filter,
                                contentDescription = null,
                                modifier = Modifier.size(
                                    if (paperInk) PaperInkIconSizes.CompactAction else FilterChipDefaults.IconSize
                                )
                            )
                        } },
                        modifier = filterTriggerModifier
                            .height(if (paperInk) 36.dp else 48.dp)
                            .then(if (compact) Modifier.width(56.dp) else Modifier)
                            .semantics { contentDescription = filtersLabel }
                            .testTag("feed_filters")
                    )
                    contentLanguages?.let { languages ->
                        ContentLanguageChip(languages, onOpenContentLanguages)
                    }
                }
                if (activeFilterLabels.isNotEmpty()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = if (paperInk) PaperInkDimens.SpacePage else 16.dp)
                    ) {
                        Text(
                            text = activeFilterLabels.joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).testTag("feed_active_filters")
                        )
                        TextButton(
                            onClick = {
                                if (onResetAll != null) onResetAll() else {
                                onGenresChange(emptySet())
                                onDurationBucketsChange(emptySet())
                                onSharedLibraryOnlyChange(false)
                                }
                            },
                            modifier = Modifier.heightIn(min = 48.dp).testTag("feed_active_filters_reset")
                        ) { Text(stringResource(R.string.feed_reset_all), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                }
            }
        }
    }

    if (showFilterSheet) {
        WorkFeedFilterSheet(
            selectedGenreIds = selectedGenreIds,
            genres = genres,
            onGenresChange = onGenresChange,
            onDismiss = { showFilterSheet = false },
            selectedDurationBucketIds = selectedDurationBucketIds,
            onDurationBucketsChange = onDurationBucketsChange,
            sharedLibraryOnly = sharedLibraryOnly,
            onSharedLibraryOnlyChange = onSharedLibraryOnlyChange
        )
    }
}

@Composable
private fun discoveryDurationLabel(bucket: FacetDurationBucket): String =
    stringResource(
        when (bucket) {
            FacetDurationBucket.UNDER_FIVE_HOURS -> R.string.discovery_duration_under_five
            FacetDurationBucket.FIVE_TO_TEN_HOURS -> R.string.discovery_duration_five_ten
            FacetDurationBucket.TEN_TO_TWENTY_HOURS -> R.string.discovery_duration_ten_twenty
            FacetDurationBucket.TWENTY_HOURS_OR_MORE -> R.string.discovery_duration_over_twenty
        }
    )

/** Modal catalogue-facet surface, kept outside the Home underlay by its owner. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun WorkFeedFilterSheet(
    selectedGenreIds: Set<String>,
    genres: List<GenreFacetOption>,
    onGenresChange: (Set<String>) -> Unit,
    onDismiss: () -> Unit,
    selectedDurationBucketIds: Set<String> = emptySet(),
    onDurationBucketsChange: (Set<String>) -> Unit = {},
    // #831 AC3 — «Лише зі спільної бібліотеки».
    sharedLibraryOnly: Boolean = false,
    onSharedLibraryOnlyChange: (Boolean) -> Unit = {},
    selectedCatalogLanguages: Set<String> = emptySet(),
    catalogLanguageOptions: List<com.slukhayka.audiobooks.data.db.CatalogLanguageOption> = emptyList(),
    onCatalogLanguagesChange: ((Set<String>) -> Unit)? = null,
    hideFinished: Boolean = false,
    onHideFinishedChange: ((Boolean) -> Unit)? = null,
    onResetAll: (() -> Unit)? = null
) {
    val paneTitle = stringResource(R.string.a11y_work_feed_filter_pane)
    val headingFocusRequester = remember { FocusRequester() }
    val filterSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    LaunchedEffect(filterSheetState) {
        snapshotFlow { filterSheetState.currentValue }
            .first { it == SheetValue.Expanded }
        withFrameNanos { }
        headingFocusRequester.requestFocus()
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = filterSheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .testTag("work_feed_filter_sheet")
            .accessibilityPane(paneTitle)
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val genreListMaxHeight = maxHeight * 0.55f
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    // #831 AC6 — the sheet body scrolls. At 200% font scale the
                    // sections no longer fit the sheet's height, and without
                    // this the LAST one is not merely off-screen: it is
                    // measured as a clipped 18 dp row, i.e. a control below
                    // even the dense-chrome floor (ADR-0044) and unreachable
                    // by scrolling. The genre list keeps its own inner scroll
                    // cap, so a long genre list cannot push the rest away.
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = AppDimens.PageSides)
                    .navigationBarsPadding()
            ) {
                Text(
                    text = stringResource(R.string.feed_filters),
                    // Unslop audit 2026-11-01 (U6): a sheet heading is UI, so
                    // it takes the ladder's third step. Before this it borrowed
                    // `headlineSmall`, which in paper is the Literata book
                    // title — a book face on chrome, i.e. exactly the blurred
                    // serif/UI boundary the direction forbids.
                    style = PaperInkType.Heading.Sub,
                    modifier = Modifier
                        .focusRequester(headingFocusRequester)
                        .focusable()
                        .testTag("work_feed_filter_heading")
                        .semantics { heading() }
                )
                Spacer(modifier = Modifier.height(20.dp))
                onCatalogLanguagesChange?.let { changeLanguages ->
                    Text(stringResource(R.string.catalog1826_book_language), style = MaterialTheme.typography.titleMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(shape = RoundedCornerShape(AppDimens.RadiusPill), selected = selectedCatalogLanguages.isEmpty(), onClick = { changeLanguages(emptySet()) },
                            label = { Text(stringResource(R.string.catalog1826_all_languages), maxLines = 1, overflow = TextOverflow.Ellipsis) }, modifier = Modifier.heightIn(min = 48.dp))
                        catalogLanguageOptions.forEach { option ->
                            val language = option.code
                            FilterChip(shape = RoundedCornerShape(AppDimens.RadiusPill), selected = language in selectedCatalogLanguages,
                                enabled = language in selectedCatalogLanguages || selectedCatalogLanguages.size < com.slukhayka.audiobooks.data.facets.WorkFacetFilter.MAX_VALUES_PER_DIMENSION,
                                onClick = { changeLanguages(if (language in selectedCatalogLanguages) selectedCatalogLanguages - language else selectedCatalogLanguages + language) },
                                label = { Text("${catalogLanguageLabel(language)} · ${option.workCount}", maxLines = 1, overflow = TextOverflow.Ellipsis) }, modifier = Modifier.heightIn(min = 48.dp).testTag("catalog_language_$language"))
                        }
                    }
                }
                onHideFinishedChange?.let { changeHide ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(value = hideFinished, role = Role.Switch, onValueChange = changeHide)
                        .testTag("catalog_hide_finished"), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.catalog1826_hide_finished), modifier = Modifier.weight(1f))
                        Switch(checked = hideFinished, onCheckedChange = null)
                    }
                    Spacer(Modifier.height(12.dp))
                }
                Text(text = stringResource(R.string.feed_genres), style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(12.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .heightIn(max = genreListMaxHeight)
                        .verticalScroll(rememberScrollState())
                ) {
                    FilterChip(
                        // #885 (wave 3) — the prototype's chips are PILLS
                        // (`.sl-chip`, :1134-1135, radius 999). M3's default
                        // 8 dp was the only reason these read as a different
                        // control from every other chip in the app.
                        shape = RoundedCornerShape(AppDimens.RadiusPill),
                        selected = selectedGenreIds.isEmpty(),
                        onClick = { onGenresChange(emptySet()) },
                        label = { Text(stringResource(R.string.feed_all_genres), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("feed_genre_all")
                    )
                    genres.forEach { genre ->
                        FilterChip(
                        // #885 (wave 3) — the prototype's chips are PILLS
                        // (`.sl-chip`, :1134-1135, radius 999). M3's default
                        // 8 dp was the only reason these read as a different
                        // control from every other chip in the app.
                        shape = RoundedCornerShape(AppDimens.RadiusPill),
                            selected = genre.id in selectedGenreIds,
                            enabled = genre.id in selectedGenreIds || selectedGenreIds.size < com.slukhayka.audiobooks.data.facets.WorkFacetFilter.MAX_VALUES_PER_DIMENSION,
                            onClick = {
                                onGenresChange(
                                    if (genre.id in selectedGenreIds) selectedGenreIds - genre.id
                                    else selectedGenreIds + genre.id
                                )
                            },
                            label = { Text("${genre.label} · ${genre.workCount}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("feed_genre_${genre.id}")
                        )
                    }
                }
                Spacer(modifier = Modifier.height(20.dp))
                // #831 AC3 — provenance is a FILTER of the same feed, not a
                // second rail: the ticket forbids another shelf and ADR-0015
                // keeps «Слухати» untouched. It is a single switch rather than
                // a chip echoed into the toolbar, because a sticky narrowing is
                // easy to forget — it says so in words above the switch.
                Text(
                    text = stringResource(R.string.feed_origin_filter_heading),
                    style = MaterialTheme.typography.titleMedium,
                    // #831 AC6 — a section heading is a heading for a screen
                    // reader too, the same contract the «Жанри» title follows.
                    modifier = Modifier.semantics { heading() }
                )
                Spacer(modifier = Modifier.height(12.dp))
                // The WHOLE row is the target, not the 18 dp switch inside it:
                // a Switch is a fixed-size M3 control and `heightIn` on it
                // grows the layout box without growing what the finger can
                // actually hit (ADR-0044). `toggleable` puts the label and the
                // switch on one target with one state and one role, which is
                // also what a screen reader should read out — a bare switch
                // with a label beside it would be two nodes.
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = AppDimens.TouchTarget)
                        .toggleable(
                            value = sharedLibraryOnly,
                            role = Role.Switch,
                            onValueChange = onSharedLibraryOnlyChange
                        )
                        .testTag("feed_origin_only_shared")
                ) {
                    Text(
                        text = stringResource(R.string.feed_origin_only_shared),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    // Presentational: the row above owns the state and the
                    // click, so this must not be a second target for either.
                    Switch(
                        checked = sharedLibraryOnly,
                        onCheckedChange = null
                    )
                }
                Spacer(modifier = Modifier.height(20.dp))
                Text(
                    text = stringResource(R.string.feed_duration),
                    style = MaterialTheme.typography.titleMedium,
                    // #831 AC6 — «Тривалість» was the one section title with
                    // no heading semantics; the origin section above it made
                    // the omission visible.
                    modifier = Modifier.semantics { heading() }
                )
                Spacer(modifier = Modifier.height(12.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    EditionDurationPolicy.buckets.forEach { bucket ->
                        FilterChip(
                        // #885 (wave 3) — the prototype's chips are PILLS
                        // (`.sl-chip`, :1134-1135, radius 999). M3's default
                        // 8 dp was the only reason these read as a different
                        // control from every other chip in the app.
                        shape = RoundedCornerShape(AppDimens.RadiusPill),
                            selected = bucket.wireName in selectedDurationBucketIds,
                            onClick = {
                                onDurationBucketsChange(
                                    if (bucket.wireName in selectedDurationBucketIds) {
                                        selectedDurationBucketIds - bucket.wireName
                                    } else {
                                        selectedDurationBucketIds + bucket.wireName
                                    }
                                )
                            },
                            label = { Text(discoveryDurationLabel(bucket), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("feed_duration_${bucket.wireName}")
                        )
                    }
                }
                Spacer(modifier = Modifier.height(24.dp))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TextButton(
                        onClick = {
                            if (onResetAll != null) onResetAll() else {
                                onGenresChange(emptySet())
                                onDurationBucketsChange(emptySet())
                                onSharedLibraryOnlyChange(false)
                                onCatalogLanguagesChange?.invoke(emptySet())
                                onHideFinishedChange?.invoke(false)
                            }
                        },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("feed_filter_reset")
                    ) { Text(stringResource(R.string.feed_reset_all), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    Button(
                        onClick = onDismiss,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("feed_filter_done")
                    ) { Text(stringResource(R.string.feed_done), maxLines = 1, softWrap = false) }
                }
                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }
}

/** The card shape the Огляд rows render for a real library book row. */
private fun AudiobookEntity.asCatalogBook() = CatalogBook(
    id = id,
    title = title,
    author = author,
    url = sourceUrl,
    coverImageUrl = coverImageUrl,
    totalDurationSeconds = totalDurationSeconds,
    workId = workId,
    mergeKey = mergeKey,
    narrator = narrator
)

/** #693 — one loaded published collection as a shelf row. */
private fun com.slukhayka.audiobooks.data.collections.PublishedCollection.toRailRow():
    com.slukhayka.audiobooks.ui.screens.collections.CollectionWithBookRow =
    com.slukhayka.audiobooks.ui.screens.collections.CollectionWithBookRow(
        documentId = documentId,
        title = title,
        pseudonym = pseudonym,
        average = com.slukhayka.audiobooks.data.collections.CollectionRating
            .average(ratingSum, ratingCount),
        ratingCount = ratingCount,
        authorId = authorId
    )

/** #1821 — the Listen collection page uses the same curator identity rule as Book Detail. */
internal fun isOwnPublicCollection(authorId: String, uid: String?): Boolean =
    !uid.isNullOrBlank() &&
        authorId == com.slukhayka.audiobooks.data.collections.CuratorIdentity.authorId(uid)

/**
 * #1821 — what the Listen collection sheet may offer the listener reading it.
 *
 * The sheet already knows how to draw every state; what it cannot know is who
 * is looking. These are the actions the Listen call site feeds it:
 *
 *  - the author gets no report — an author never rates or reports themselves
 *    (US25), and an honest average is the community's alone (ADR-0014);
 *  - the author keeps the delete, drawn only on a collection hidden by reports
 *    (US34) — the only action left to its owner;
 *  - everyone else keeps the report and never gets the delete.
 */
internal data class PublicCollectionAuthorActions(
    val isOwn: Boolean,
    val canReport: Boolean,
    val canDelete: Boolean
)

/** #1821 — the one authorship decision behind [PublicCollectionAuthorActions]. */
internal fun publicCollectionAuthorActions(
    authorId: String,
    uid: String?
): PublicCollectionAuthorActions {
    val isOwn = isOwnPublicCollection(authorId, uid)
    return PublicCollectionAuthorActions(
        isOwn = isOwn,
        canReport = !isOwn,
        canDelete = isOwn
    )
}
