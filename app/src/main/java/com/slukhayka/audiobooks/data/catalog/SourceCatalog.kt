package com.slukhayka.audiobooks.data.catalog

import android.util.Log
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import androidx.paging.PagingSource
import com.slukhayka.audiobooks.data.authors.AuthorIndex
import com.slukhayka.audiobooks.data.authors.AuthorSummary
import com.slukhayka.audiobooks.data.authors.RoomAuthorIndex
import com.slukhayka.audiobooks.data.EditionId
import com.slukhayka.audiobooks.data.db.AudiobookDao
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.ChapterEntity
import com.slukhayka.audiobooks.data.db.EditionEntity
import com.slukhayka.audiobooks.data.db.SourceEntity
import com.slukhayka.audiobooks.data.db.SourceTrackEntity
import com.slukhayka.audiobooks.data.db.WorkEntity
import com.slukhayka.audiobooks.data.db.WorkFeedRow
import com.slukhayka.audiobooks.data.db.GenreAssertionProvenance
import com.slukhayka.audiobooks.data.db.WorkSourceEntity
import com.slukhayka.audiobooks.data.metadata.FacetPageLimits
import com.slukhayka.audiobooks.data.metadata.SharedTombstonePageLimits
import com.slukhayka.audiobooks.data.metadata.SubmissionPageLimits
import com.slukhayka.audiobooks.data.metadata.SharedBookMetaStore
import com.slukhayka.audiobooks.data.facets.FacetDeltaSync
import com.slukhayka.audiobooks.data.facets.FacetSyncCursorStore
import com.slukhayka.audiobooks.data.facets.RoomSubmissionProjectionWriter
import com.slukhayka.audiobooks.data.facets.RoomTombstoneProjectionWriter
import com.slukhayka.audiobooks.data.facets.SharedTombstoneDeltaSync
import com.slukhayka.audiobooks.data.facets.SharedTombstoneSyncCursorStore
import com.slukhayka.audiobooks.data.facets.SubmissionDeltaSync
import com.slukhayka.audiobooks.data.facets.SubmissionSyncCursorStore
import com.slukhayka.audiobooks.data.facets.GenreFacetAssertion
import com.slukhayka.audiobooks.data.facets.GenreSourceFacetReplacement
import com.slukhayka.audiobooks.data.facets.LocalFacetDelta
import com.slukhayka.audiobooks.data.facets.EditionFacetDelta
import com.slukhayka.audiobooks.data.facets.LocalFacetWriter
import com.slukhayka.audiobooks.data.facets.RoomLocalFacetWriter
import com.slukhayka.audiobooks.data.facets.WorkFacetDelta
import com.slukhayka.audiobooks.data.facets.WorkFacetFilter
import com.slukhayka.audiobooks.data.facets.applyEditionFacet
import com.slukhayka.audiobooks.data.imports.LibraryImport
import com.slukhayka.audiobooks.data.merge.MergeKey
import com.slukhayka.audiobooks.player.SmartRetryPolicy
import com.slukhayka.audiobooks.data.metadata.EditionDurationPolicy
import com.slukhayka.audiobooks.data.metadata.MetadataAssertions
import com.slukhayka.audiobooks.data.metadata.CoverOverride
import com.slukhayka.audiobooks.data.metadata.CoverOverrideStore
import com.slukhayka.audiobooks.data.metadata.SearchCoverResolver
import com.slukhayka.audiobooks.data.metadata.SearchDurationResolver
import com.slukhayka.audiobooks.data.search.GlobalSearchUpdate
import com.slukhayka.audiobooks.data.search.SearchCache
import com.slukhayka.audiobooks.data.search.SearchMatch
import com.slukhayka.audiobooks.data.search.SearchIndexNormalize
import com.slukhayka.audiobooks.data.source.FourReadAdapter
import com.slukhayka.audiobooks.data.source.GlobalSearchResult
import com.slukhayka.audiobooks.data.source.HttpFetcher
import com.slukhayka.audiobooks.data.source.headersFor
import com.slukhayka.audiobooks.data.source.SourceAdapter
import com.slukhayka.audiobooks.data.source.SourceBook
import com.slukhayka.audiobooks.data.source.SourceIds
import com.slukhayka.audiobooks.data.source.SourceAccessCandidate
import com.slukhayka.audiobooks.data.source.SourceAccessMode
import com.slukhayka.audiobooks.data.source.SourceAccessPolicy
import com.slukhayka.audiobooks.data.source.mergeGlobalSearchResults
import com.slukhayka.audiobooks.data.source.sourceDisplayName
import com.slukhayka.audiobooks.data.source.UNKNOWN_SOURCE_ID
import com.slukhayka.audiobooks.data.source.sourceIdForUrl
import com.slukhayka.audiobooks.data.source.SourceSelectionCoordinator
import com.slukhayka.audiobooks.data.source.SourceRegistry
import com.slukhayka.audiobooks.data.source.contentLanguageVisible
import com.slukhayka.audiobooks.data.source.streamOnlyFor
import com.slukhayka.audiobooks.data.source.visibleInContentLanguages
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * ADR-0002 — Source Catalog: the deep module that owns browse and sync —
 * sections, genres, series listings, top-100, people, source feeds, the
 * unified catalogue union, global search and catalogue hydration, plus every
 * cache behind them (new-feed TTL cache, per-adapter catalogue cache,
 * series/top-100/people caches).
 *
 * DAG edge (ticket #138): Source Catalog → [LibraryImport] — the catalogue
 * doors persist through the shared import path ([LibraryImport.upsertCatalogBook]
 * for browse-upserts, [LibraryImport.importBookFromSource] for hydration).
 * The union/feed enumerations additionally land in the local Catalog Mirror
 * through the merge-on-write door ([persistEnumerated], ADR-0041/#731).
 * Constructing the module performs NO network I/O — the composition root makes
 * one explicit sync call ([fetchCatalogSections] / [refreshUnifiedCatalog] /
 * [refreshSourceFeeds]) when the app wants sync.
 */

class SourceCatalog(
    private val dao: AudiobookDao,
    private val sourceAdapters: List<SourceAdapter>,
    private val libraryImport: LibraryImport,
    // The 4read transport/parser behind the Explore doors (homepage/series/
    // top-100/people). Same HttpFetcher the adapters use; the module owns no
    // HTTP client of its own. Injectable so the hydration tests serve canned
    // pages without network.
    private val fourReadFetcher: HttpFetcher = HttpFetcher(
        referer = "https://4read.org/",
        defaultRequestClass = com.slukhayka.audiobooks.data.source.SourceRequestClass.TTL_REFRESH,
        defaultCacheTtlMillis = FeedSnapshotPolicy.CATALOG_TTL_MS
    ),
    // #516 — availability probes of ANY source ride a NEUTRAL fetcher: the
    // per-source Referer comes from the headersFor seam per probe, and a
    // constructor default (like fourReadFetcher's) must never leak onto
    // foreign hosts (SEC-004).
    private val probeFetcher: HttpFetcher = HttpFetcher(),
    // Spec-16: the curated smart-collection lists. Production starts empty and
    // reads them from [collectionListsProvider] at match time (the startup
    // batch loads them on IO); tests may pass a fixed list. Empty is honest
    // when no list is loaded; a list asset is pure data — adding one is a JSON
    // file, never a code change.
    collectionLists: List<com.slukhayka.audiobooks.data.collections.CollectionList> = emptyList(),
    // Spec-16 follow-up: LIVE collection sources (bestsellers/trending)
    // fetched over the shared HTTP transport on the union refresh. Best-effort
    // per source — a failing source contributes no collection, never breaks
    // the refresh. Empty in tests that don't exercise live lists.
    private val liveCollectionSources: List<com.slukhayka.audiobooks.data.collections.LiveCollectionSource> = emptyList(),
    // Spec-30 T2 (#217): the client-first duration resolver for search cards
    // (local DB → shared Firestore cache, fill-the-gap + mirror). Null in
    // tests that don't exercise durations — search then behaves exactly as
    // before (no duration on cards).
    private val durationResolver: SearchDurationResolver? = null,
    // Spec-30 T3 (#218): the client-first COVER resolver for search cards
    // (local row cover → shared Firestore cache, fill-the-gap + mirror via
    // the existing cover write path). Null in tests that don't exercise
    // covers — search then behaves exactly as before.
    private val coverResolver: SearchCoverResolver? = null,
    // #1119: the shared result cache still receives resolved answers for
    // other consumers, but never suppresses this query's source volley.
    // HTTP/feed caches own transport freshness. Null without Firebase keys.
    private val searchCache: SearchCache? = null,
    // Catalogue-hydration batch seam: a crawl runs each page's merge-on-write
    // block through this runner so N upserts land as ONE Room transaction —
    // one invalidation of the endless feed's PagingSource instead of two per
    // row. Row-by-row invalidations starve every freshly-switched feed
    // generation, which is exactly why the feed's filters looked dead while
    // the catalogue kept syncing. Identity by default; the composition root
    // supplies the real Room withTransaction. Tombstone sync uses the same
    // runner to check ownership and clean up one target atomically.
    writeBatchRunner: (suspend (suspend () -> Unit) -> Unit)? = null,
    private val sharedFacetStore: SharedBookMetaStore? = null,
    private val facetSyncCursorStore: FacetSyncCursorStore? = null,
    private val facetSyncNowMillis: () -> Long = System::currentTimeMillis,
    // ADR-0035 / #605: the durable high-water mark of the shared-submission
    // lane. Null (or a null shared store) disables the lane entirely — the
    // app then behaves exactly as before.
    private val submissionSyncCursorStore: SubmissionSyncCursorStore? = null,
    // ADR-0035 / #607: the durable high-water mark of the shared-tombstone
    // lane (same disable rule).
    private val sharedTombstoneSyncCursorStore: SharedTombstoneSyncCursorStore? = null,
    // Spec #462 ID6 (#467): the persisted feed-snapshot store — the Огляд
    // feeds read `feed_snapshots` FIRST and hit the network ONLY after the
    // feed's TTL (новинки 6 h, каталог 24 h — FeedSnapshotPolicy) or on an
    // explicit user refresh. Null keeps the pre-#467 behaviour (network on
    // every cache miss); tests inject a store over an in-memory database.
    private val feedSnapshotStore: FeedSnapshotStore? = null,
    // Spec-620 (#622): the ONE clock behind the feed snapshots — the refresh
    // module stamps and expires memory and Room from this single source, so
    // the two halves of the cache can never disagree about a snapshot's age.
    private val feedNowMillis: () -> Long = System::currentTimeMillis,
    // #485 — the persistent source-signal store: every live-collection fetch
    // records provenance-bearing popularity assertions beneath the shelves.
    // Null in tests that don't exercise the layer — the shelves then behave
    // exactly as before.
    private val popularityAssertionStore: PopularityAssertionStore? = null,
    // Spec-45 (#405) T5 (#493): the VISIBLE content languages (BCP-47); an
    // EMPTY selection = «Усі» (both on) = inactive — every card shows (US6).
    // The ⚙️ «Мови контенту» destination and the Огляд chip (T6) write the
    // SAME persisted preference whose flow is injected here; every ephemeral
    // surface (union, collections, new arrivals, per-source feeds, search,
    // and the recommendation row built over the union) filters through this
    // ONE source of truth at publish/read time.
    private val contentLanguageSelection: StateFlow<Set<String>> = MutableStateFlow(emptySet()),
    // ADR-0037 (spec-49 T1): the personal Source Audio Refusal (by source
    // id). Metadata flows stay untouched — sections, «Новинки», union,
    // covers, duration enrichment — while PLAYABLE pairing (and the
    // legacy-page materialization it rides) excludes every refused source,
    // so nothing refused is ever probed, streamed or downloaded. Empty set
    // = no refusal = exactly the pre-ADR-0037 behaviour.
    private val sourceAudioRefusal: StateFlow<Set<String>> = MutableStateFlow(emptySet()),
    /**
     * #825 — liveness of one source's first-party session, mirroring the
     * replacement resolver's seam (same default, same meaning): a
     * session-backed index match is usable only while the session exists.
     * Wired in App to the cookie-backed session check; false in tests and
     * wherever no session can exist.
     */
    private val sessionAlive: (sourceId: String) -> Boolean = { false },
    /**
     * #1723 — where the curated lists come from when they are loaded after
     * this module was built (the startup batch on IO). Null keeps the
     * constructor/static-list behaviour tests and older callers rely on.
     */
    private val collectionListsProvider: (() -> List<com.slukhayka.audiobooks.data.collections.CollectionList>)? = null,
    private val contentAssessments: com.slukhayka.audiobooks.data.metadata.SourceContentAssessmentLookup =
        com.slukhayka.audiobooks.data.metadata.SourceContentAssessmentLookup { _, _ -> null },
) {
    private val transactionalBatches = writeBatchRunner != null
    private val writeBatchRunner: suspend (suspend () -> Unit) -> Unit = writeBatchRunner ?: { it() }

    /** Frozen local-write seam consumed by the later shared delta lane. */
    val facetWriter: LocalFacetWriter = RoomLocalFacetWriter(dao)

    // ADR-0004 + ADR-0007: the on-open preparation of a chapter-less Edition
    // stores its resolved page through the SAME write module the explicit
    // import uses — one provenance rule, one transaction, no door-local
    // source literal.
    private val editionSourceWriter =
        com.slukhayka.audiobooks.data.imports.EditionSourceWriter(dao, this.writeBatchRunner)

    /** ADR-0037 — the source ids whose AUDIO the listener has refused. */
    private fun refusedAudioSources(): Set<String> = sourceAudioRefusal.value

    private val lihtarRepair = com.slukhayka.audiobooks.data.imports.LihtarStoredAudioRepair(
        dao, sourceAdapters.firstOrNull { it.sourceId == "lihtar" }, { "lihtar" in refusedAudioSources() }
    )

    private fun audioTracks(tracks: List<SourceTrackEntity>): List<SourceTrackEntity> =
        tracks.filterNot {
            com.slukhayka.audiobooks.data.source.LihtarAudio.isNavigationAudio(it.url) ||
                it.url.toHttpUrlOrNull()?.let(com.slukhayka.audiobooks.data.privacy.AudioNoticePolicy::isBlockedAudio) == true
        }

    private val facetDeltaSync: FacetDeltaSync? =
        if (sharedFacetStore != null && facetSyncCursorStore != null) {
            FacetDeltaSync(sharedFacetStore, facetWriter, facetSyncCursorStore, facetSyncNowMillis)
        } else {
            null
        }

    private val submissionDeltaSync: SubmissionDeltaSync? =
        if (sharedFacetStore != null && submissionSyncCursorStore != null) {
            SubmissionDeltaSync(
                sharedFacetStore,
                RoomSubmissionProjectionWriter(dao),
                submissionSyncCursorStore
            )
        } else {
            null
        }

    private val sharedTombstoneDeltaSync: SharedTombstoneDeltaSync? =
        if (sharedFacetStore != null && sharedTombstoneSyncCursorStore != null) {
            SharedTombstoneDeltaSync(
                sharedFacetStore,
                RoomTombstoneProjectionWriter(dao, this.writeBatchRunner),
                sharedTombstoneSyncCursorStore
            )
        } else {
            null
        }

    /** One bounded chain per active Огляд composition; all interactions remain local. */
    suspend fun syncSharedFacets(
        pageSize: Int = FacetPageLimits.MAX_PAGE_SIZE,
        maxPages: Int = 20
    ): FacetDeltaSync.ChainResult =
        facetDeltaSync?.syncAvailablePages(pageSize, maxPages) ?: FacetDeltaSync.ChainResult(0, 0)

    /**
     * ADR-0035 / #605 — one bounded chain of the shared-submission lane: a
     * second install materializes published sources into the local catalog
     * projection. Degrades to a no-op without the shared store/cursor.
     */
    suspend fun syncSharedSubmissions(
        pageSize: Int = SubmissionPageLimits.MAX_PAGE_SIZE,
        maxPages: Int = 20
    ): SubmissionDeltaSync.ChainResult =
        submissionDeltaSync?.syncAvailablePages(pageSize, maxPages)
            ?: SubmissionDeltaSync.ChainResult(0, 0)

    /**
     * ADR-0035 / #607 — one bounded chain of the shared-tombstone lane:
     * curator blocks land in the local tombstone machinery. Degrades to a
     * no-op without the shared store/cursor.
     */
    suspend fun syncSharedTombstones(
        pageSize: Int = SharedTombstonePageLimits.MAX_PAGE_SIZE,
        maxPages: Int = 20
    ): SharedTombstoneDeltaSync.ChainResult =
        sharedTombstoneDeltaSync?.syncAvailablePages(pageSize, maxPages)
            ?: SharedTombstoneDeltaSync.ChainResult(0, 0)

    /** Bounded local options for the filter sheet; never a Work materialization. */
    val genreFacetOptions = dao.observeGenreFacetOptions()
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val catalogGenreFacetOptions = dao.observeCatalogGenreFacetOptions().distinctUntilChanged().flatMapLatest { options ->
        val present = options.mapTo(hashSetOf()) { it.id }
        // Direct counts suffice for singletons. Aliases share one union count, even
        // when their memberships change without changing any individual count.
        val groups = options.groupBy { option ->
            com.slukhayka.audiobooks.data.facets.GenreIdentity.queryIds(listOf(option.id)).toSet()
        }.filterKeys { ids -> ids.count { it in present } > 1 }.values
        if (groups.isEmpty()) kotlinx.coroutines.flow.flowOf(options)
        else combine(groups.map { group ->
            filteredWorkCount(WorkFacetFilter(genreIds = setOf(group.first().id))).map { count ->
                group.associate { it.id to count }
            }
        }) { counts ->
            val byId = buildMap<String, Int> { counts.forEach { putAll(it) } }
            options.map { option -> byId[option.id]?.let { option.copy(workCount = it) } ?: option }
        }
    }

    /** Canonical cross-Source author read model; provider people pages never own it. */
    private val authorIndex: AuthorIndex = RoomAuthorIndex(dao)

    /** #559 — індекс людей ще добудовується; екрани людей показують стан. */
    val authorIndexBackfillPending: Flow<Boolean> get() = authorIndex.backfillPending
    val authors = authorIndex.authors

    /**
     * #736 / ADR-0041 — the people index screen reads the Медіатека, not the
     * mirror: only authors with an owned Work. Author search keeps [authors]
     * and [searchAuthors] over the full index, so discovery still works.
     */
    val libraryAuthors = authorIndex.libraryAuthors
    val catalogAuthors = dao.observeCatalogAuthorIndex()
    suspend fun catalogueAuthorWorks(authorId: String) = withContext(Dispatchers.IO) { dao.catalogueWorksForAuthor(authorId) }
    suspend fun narrationsForWorks(workIds: List<String>) = withContext(Dispatchers.IO) {
        workIds.distinct().chunked(400).flatMap { dao.narrationsForWorks(it) }.groupBy { it.workId.orEmpty() }
            .mapValues { (_, rows) -> rows.map { it.toAudiobookEntity() } }
    }

    suspend fun searchAuthors(query: String, limit: Int = AuthorIndex.DEFAULT_SEARCH_LIMIT): List<AuthorSummary> =
        authorIndex.search(query, limit)

    suspend fun authorWorks(authorId: String): List<WorkEntity> = authorIndex.works(authorId)

    /** #736 — the owned Work ids of one author, for the person-page split. */
    suspend fun authorOwnedWorkIds(authorId: String): Set<String> = authorIndex.ownedWorkIds(authorId)

    /**
     * #736 / ADR-0041 — the «Виконавці» index reads the Медіатека: only the
     * narration of owned Editions, newest rows visible instantly, offline.
     */
    val libraryNarrators: Flow<List<com.slukhayka.audiobooks.data.people.NarratorSummary>> =
        dao.observeLibraryNarrators()

    /** #736 — the listener's owned books of one narrator. */
    suspend fun libraryBooksForNarrator(narrator: String): List<com.slukhayka.audiobooks.data.db.AudiobookEntity> =
        dao.libraryBooksForNarrator(narrator)

    suspend fun authorForWork(workId: String): AuthorSummary? = authorIndex.authorForWork(workId)

    private val fourReadAdapter: SourceAdapter =
        sourceAdapters.firstOrNull { it.sourceId == SourceIds.FOUR_READ } ?: FourReadAdapter()

    // ---------------------------------------------------------------------
    // Global search (spec-10 T4)
    // ---------------------------------------------------------------------

    // Per-source «new arrivals» feeds ride ONE refresh module (spec-620 #622)
    // that owns memory + Room + Source behind a single injected clock and the
    // six-hour TTL. Kept as a field, not rebuilt per call, so the in-memory
    // half survives within the session exactly as before.
    private val feedRefresh = FeedSnapshotRefresh(
        nowMillis = feedNowMillis,
        readPersisted = { sourceId, feedKey -> feedSnapshotStore?.snapshot(sourceId, feedKey) },
        writePersisted = { snapshot -> feedSnapshotStore?.saveSnapshot(snapshot) ?: false }
    )

    /** TTL of the in-memory live-collections cache (spec-10 T4 shape). */
    private val newFeedTtlMs = 15 * 60 * 1000L
    // #824 — MATCH cap per query (cards, before source fan-out) and the
    // bound on live hits mirrored per source in a search gap-fill.
    private val localSearchLimit = 50
    private val searchGapFillMax = 20

    /**
     * One «Нове з джерела» feed row (spec-10 T5): a source and its recent
     * books. For a session-bound source (spec-13 T4, WebView pattern) with no
     * live session the books stay empty and [sessionBound] is set — the UI
     * renders a «відкрити джерело, щоб оновити» CTA instead of dead data.
     */
    data class SourceNewFeed(
        val sourceId: String,
        val sourceName: String,
        val books: List<SourceBook>,
        val sessionBound: Boolean = false
    )

    // Spec-10 T5: per-source «Нове з кожного джерела» rows for the Listen
    // surface. 4read is excluded on purpose — its new-arrivals are already
    // rendered by the existing «Нове на 4read» rows (spec-9), which carry the
    // richer curated sections (incl. series) from the homepage parse.
    private val feedAdapters: List<SourceAdapter> = sourceAdapters.filterNot { it.sourceId == SourceIds.FOUR_READ }

    // Spec-15 T1: the unified catalogue union. 4read is excluded the same way
    // as the feeds — its full catalogue is natively browsed through the Огляд
    // sections (spec #8), so the union covers the other verified sources and
    // merges their catalogue enumeration into Work cards via MergeKey.
    private val catalogueAdapters: List<SourceAdapter> = feedAdapters

    // Spec-45 (#405) R6 (#513): the union keeps BOTH the selection-independent
    // merged corpus (what a later re-filter needs, so re-enabling a language
    // restores its cards) and the published visible projection. The injected
    // preference flow is collected below — an already-open Огляд re-filters
    // the moment the preference changes, no restart and no manual refresh.
    private val _unifiedCatalogMerged = MutableStateFlow<List<GlobalSearchResult>>(emptyList())
    private val _unifiedCatalog = MutableStateFlow<List<GlobalSearchResult>>(emptyList())
    val unifiedCatalog: StateFlow<List<GlobalSearchResult>> = _unifiedCatalog.asStateFlow()

    // Spec-16 T2: the matched smart collections — recomputed from the union
    // on every refreshUnifiedCatalog (the SAME trigger that recomputes the
    // union itself), so a newly enumerated book appears in its collection
    // after the next catalog refresh. Computed, never stored — no Room rows,
    // no schema change. Empty collections are absent from the flow.
    private val _smartCollections =
        MutableStateFlow<List<com.slukhayka.audiobooks.data.collections.CollectionMatcher.MatchedCollection>>(emptyList())
    val smartCollections: StateFlow<List<com.slukhayka.audiobooks.data.collections.CollectionMatcher.MatchedCollection>> =
        _smartCollections.asStateFlow()

    /**
     * #1723 — the curated lists are loaded by the startup batch on IO, after
     * this module may already have been constructed on main. [collectionLists]
     * is the test/legacy input; [collectionListsProvider] (production) is read
     * at match time, so no asset is opened while main is building the module.
     */
    @Volatile
    private var curatedCollectionLists: List<com.slukhayka.audiobooks.data.collections.CollectionList> =
        collectionLists

    // #1730 — one lock for the curated lists and the corpus they are matched
    // against. It is NOT held across a database read; it covers the snapshot
    // of both inputs and the resulting publish, so a re-match that runs after
    // the startup batch cannot be interleaved by an in-flight refresh still
    // holding the old (empty) lists, and the newer publication cannot be
    // overwritten by the older one.
    private val collectionsLock = Any()
    private val discoveryCuratedLists = MutableStateFlow(collectionLists)

    private fun currentCollectionLists(): List<com.slukhayka.audiobooks.data.collections.CollectionList> =
        synchronized(collectionsLock) {
            val provided = collectionListsProvider?.invoke()
            if (provided != null && provided != curatedCollectionLists) {
                curatedCollectionLists = provided
            }
            curatedCollectionLists
        }

    /**
     * #1723 — re-match the already-drawn shelves after the startup batch has
     * published the curated lists. Without this trigger a refresh that raced
     * the batch would keep empty collections until the next catalogue refresh.
     */
    fun refreshCuratedCollections() {
        recomputeCollections()
    }

    /**
     * #735 — the match corpus of the last collections recompute: the
     * Медіатека rows projected to one card per Work. Cached because the
     * content-language reprojection recomputes the collections without
     * re-reading Room, and collections no longer depend on the visible union.
     */
    @Volatile
    private var collectionsMatchCorpus: List<GlobalSearchResult> = emptyList()

    // Spec-39 T1 (#261): every locally known Work — the library ∪ synced
    // catalogue union rows. The honest Y of the «Ваші цикли» shelf counts
    // against this base; the flow is read-only, nothing here persists.
    val allWorks: kotlinx.coroutines.flow.Flow<List<WorkEntity>> = dao.observeWorks()
    val finishedCatalogueKeys = combine(dao.observeFinishedWorkIds(), allWorks, dao.observeCatalogWorkSources()) { finished, works, sources ->
        val ids = finished.toSet()
        val uniqueUrlOwners = sources.filter { it.sourceUrl.isNotBlank() }.groupBy { it.sourceUrl }.mapValues { (_, claims) -> claims.map { it.workId }.distinct().singleOrNull() }
        ids + works.filter { it.id in ids }.map { it.mergeKey }.filter(String::isNotBlank) + uniqueUrlOwners.filterValues { owner -> owner != null && owner in ids }.keys
    }.flowOn(Dispatchers.Default)

    /**
     * ADR-0041 — the discovery pool of the Mirror: every claimed Work, i.e.
     * one that still has at least one Source row in `work_sources`. Discovery
     * surfaces (recommendations, endless feed, the Home rails) publish only
     * these; a Work whose claims were all removed (scam purge, shared
     * tombstone) stays in [allWorks] as the merge anchor and library card but
     * is never offered as an openable card again. A Work that regains a claim
     * returns to this pool by itself.
     */
    val discoverableWorks: kotlinx.coroutines.flow.Flow<List<WorkEntity>> = dao.observeDiscoverableWorks()

    /**
     * Every materialized card→Work link, technical anchors included. Discovery
     * projections (person arrivals, source watch) use it to map a mirror Work
     * to an openable card; it is NOT the listener's shelf — that is
     * `LibraryEntries.allBooks` (ADR-0063).
     */
    val allLibraryEntries = dao.observeLibraryEntries()

    val allEditions: kotlinx.coroutines.flow.Flow<List<EditionEntity>> = dao.observeEditions()

    // Spec-16 follow-up: the last fetched LIVE collections (static + live are
    // matched together; this flow lets tests pin what a live source actually
    // contributed). TTL-cached per source like the feeds — repeated refreshes
    // within the TTL reuse the session's lists instead of re-fetching.
    private class CachedLiveList(val fetchedAt: Long, val lists: List<com.slukhayka.audiobooks.data.collections.CollectionList>)
    private val liveCollectionCache = java.util.concurrent.ConcurrentHashMap<String, CachedLiveList>()
    private val _liveCollections = MutableStateFlow<List<com.slukhayka.audiobooks.data.collections.CollectionList>>(emptyList())
    val liveCollections: StateFlow<List<com.slukhayka.audiobooks.data.collections.CollectionList>> =
        _liveCollections.asStateFlow()

    private val failedCatalogueSources = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val _unifiedCatalogHasSourceFailures = MutableStateFlow(false)
    val unifiedCatalogHasSourceFailures: StateFlow<Boolean> = _unifiedCatalogHasSourceFailures.asStateFlow()

    private val _isUnifiedCatalogLoading = MutableStateFlow(false)
    val isUnifiedCatalogLoading: StateFlow<Boolean> = _isUnifiedCatalogLoading.asStateFlow()

    /**
     * Spec-620 (#625) — the browser-session epoch of the session-bound
     * sources. A new session bumps it, so an older in-flight result can never
     * be published and the next refresh always bypasses the cache.
     */
    private val browserSessionGeneration = java.util.concurrent.atomic.AtomicLong(0L)

    /**
     * Spec-620 (#625) — the listener opened a new browser session for a
     * session-bound source. Called by the browser-recovery entry point.
     */
    fun noteBrowserSessionOpened() {
        browserSessionGeneration.incrementAndGet()
    }

    /**
     * Spec-15 T1 — the deduplicated «Увесь каталог» union: every verified
     * source's catalogue enumeration (category/genre pages) merged into one
     * Work card per book via [mergeGlobalSearchResults] (the same MergeKey
     * rule import and search use). Not an import — no Library Entry is created
     * until the user taps a card; the enumeration lands in the Catalog Mirror
     * (ADR-0041/#731). Per-adapter results are cached for the session like
     * the feeds; a session-bound adapter (WebView pattern) always re-enumerates
     * so a fresh challenge session surfaces in the union immediately — never
     * a stale empty cache.
     */
    suspend fun refreshUnifiedCatalog(
        limit: Int = 60,
        forceRefresh: Boolean = false
    ): List<GlobalSearchResult> =
        withContext(Dispatchers.IO) {
            _isUnifiedCatalogLoading.value = true
            try {
                val books = mutableListOf<SourceBook>()
                var incomplete = false
                for (adapter in catalogueAdapters) {
                    var sourceFailed = false
                    books += catalogueFor(adapter, limit,
                        forceRefresh = forceRefresh || adapter.sourceId in failedCatalogueSources,
                        onFailure = { sourceFailed = true })
                        .map { it.effectiveFor(adapter) }
                    if (sourceFailed) failedCatalogueSources.add(adapter.sourceId)
                    else failedCatalogueSources.remove(adapter.sourceId)
                    incomplete = incomplete || sourceFailed
                }
                _unifiedCatalogHasSourceFailures.value = incomplete
                // ADR-0041 (#731): the enumeration feeds the Catalog Mirror — every
                // mergeable card lands locally through the same merge-on-write door
                // as hydration, so discovery surfaces and the endless feed read the
                // mirror, never the live source.
                persistEnumerated(books)
                // Spec-45 (#405) T5 (#493): the content-language filter cuts
                // the union at publish — a hidden-language card never reaches
                // the flow, the collections (matched over the visible corpus),
                // or the recommendation row (candidates = the union). The
                // MERGED corpus is retained so a later selection change
                // re-filters live (R6 #513) without re-fetching.
                val merged = withLocalCovers(mergeGlobalSearchResults(books))
                _unifiedCatalogMerged.value = merged
                val visible = merged.visibleInContentLanguages(contentLanguageSelection.value)
                _unifiedCatalog.value = visible
                // Spec-16 T2 + follow-up, #735/ADR-0041: the collections ride
                // the same recompute, but their corpus is the Медіатека — the
                // listener's own rows — not the ephemeral union. A Work outside
                // the library never appears in a collection. Live sources stay
                // best-effort and TTL-cached; matchAll drops empty collections.
                _liveCollections.value = liveCollectionsFor()
                val corpus = com.slukhayka.audiobooks.data.collections.libraryMatchCorpus(
                    // ADR-0063 §5 — collections are the listener's own
                    // shelf; a technical anchor is not a collection member.
                    dao.getPersonalAudiobooksOnce().map { it.toAudiobookEntity() }
                )
                // #1730 — publish the corpus and the match over the curated
                // lists as ONE critical section: the startup batch's re-match
                // must see either this refresh's full inputs or the previous
                // ones, never a half-published pair.
                synchronized(collectionsLock) {
                    val curatedLists = currentCollectionLists()
                    discoveryCuratedLists.value = curatedLists
                    collectionsMatchCorpus = corpus
                    _smartCollections.value =
                        com.slukhayka.audiobooks.data.collections.CollectionMatcher.matchAll(
                            curatedLists + _liveCollections.value,
                            corpus
                        )
                }
                visible
            } finally {
                _isUnifiedCatalogLoading.value = false
            }
        }

    /**
     * Spec-620 (#625) — the catalogue enumeration now rides the SAME refresh
     * module as the new arrivals: one clock, the 24-hour catalog TTL, shared
     * in-flight work and the session generation. Session-bound sources always
     * bypass the cache, so a fresh challenge session surfaces immediately.
     *
     * The limit is part of the fetch identity: a snapshot written for one
     * limit never answers another request.
     */
    private suspend fun catalogueFor(
        adapter: SourceAdapter,
        limit: Int,
        forceRefresh: Boolean = false,
        onFailure: () -> Unit = {}
    ): List<SourceBook> {
        val generation = if (adapter.sessionBound) browserSessionGeneration.get() else 0L
        return when (
            val outcome = feedRefresh.refresh(
                sourceId = adapter.sourceId,
                feedKey = FeedSnapshotPolicy.FEED_CATALOG,
                parameters = "limit=$limit",
                sessionGeneration = generation,
                forceRefresh = forceRefresh,
                skipCache = adapter.sessionBound,
                fetch = { adapter.fetchCatalog(limit) }
            )
        ) {
            is FeedRefreshOutcome.Data -> {
                if (outcome.isPartial) onFailure()
                outcome.books
            }
            FeedRefreshOutcome.Empty -> emptyList()
            FeedRefreshOutcome.Failure -> {
                onFailure()
                emptyList()
            }
        }
    }

    /**
     * Spec-16 follow-up — fetches the live collections, best-effort per
     * source and TTL-cached for the session like the feeds (a live list is a
     * convenience, safe to serve stale for a refresh or two). A failing
     * source contributes nothing; the whole call never throws.
     */
    private suspend fun liveCollectionsFor(): List<com.slukhayka.audiobooks.data.collections.CollectionList> {
        if (liveCollectionSources.isEmpty()) return emptyList()
        val now = System.currentTimeMillis()
        val lists = mutableListOf<com.slukhayka.audiobooks.data.collections.CollectionList>()
        for (source in liveCollectionSources) {
            val cached = liveCollectionCache[source.sourceId]
            if (cached != null && now - cached.fetchedAt < newFeedTtlMs) {
                lists += cached.lists
                continue
            }
            val fetched = try {
                source.fetchLiveCollections()
            } catch (e: Exception) {
                emptyList()
            }
            liveCollectionCache[source.sourceId] = CachedLiveList(now, fetched)
            // #485: the fetch itself is the observation — each entry becomes
            // a provenance-bearing popularity assertion beneath the shelves
            // (best-effort; the shelves and this loop are untouched).
            if (fetched.isNotEmpty()) {
                popularityAssertionStore?.recordRankSignals(fetched, now)
            }
            lists += fetched
        }
        return lists
    }

    private val _sourceFeeds = MutableStateFlow<List<SourceNewFeed>>(emptyList())
    val sourceFeeds: StateFlow<List<SourceNewFeed>> = _sourceFeeds.asStateFlow()

    // spec-28 (#192): the cross-source «Новинки» rail — 4read's «Новинки»
    // section (the same homepage posters) plus every other source's new feed,
    // merged into ONE rail by Work with a source badge per card. Replaces
    // both the «Нове на 4read» rows and the per-source «Нове з кожного
    // джерела» rows; published on the SAME triggers as its inputs
    // ([refreshSourceFeeds] and [fetchCatalogSections]), so the rail always
    // reflects the freshest of the two.
    // Spec-45 (#405) R6 (#513): the rail retains the selection-independent
    // merged corpus next to the published visible projection, so an already
    // published rail re-filters live on a preference change (see
    // [reprojectContentLanguageSurfaces]).
    private val _newArrivalsMerged = MutableStateFlow<List<GlobalSearchResult>>(emptyList())
    private val _newArrivals = MutableStateFlow<List<GlobalSearchResult>>(emptyList())
    val newArrivals: StateFlow<List<GlobalSearchResult>> = _newArrivals.asStateFlow()

    // Spec-45 (#405) R6 (#513): the already-published ephemeral surfaces
    // re-project under the CURRENT selection on every preference change — an
    // open Огляд (union, collections, new-arrivals rail, the recommendation
    // row over the union) updates with no restart, no manual refresh and no
    // re-entered search. Search filters at READ time on every call (R5), so it
    // needs no re-run here; the persisted feed Pager already rebuilds on the
    // same flow (the ViewModel's combine).
    private val surfaceProjectionScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val discoveryInputs = combine(dao.observeCatalogWorks(), dao.observeCatalogWorkSources(), dao.observeCatalogEditionMetadata(), dao.observeCatalogGenreMemberships()) { works, sources, editions, genres -> Triple(works, sources, editions) to genres }
    val discoveryCollections = combine(
        discoveryInputs, discoveryCuratedLists, _liveCollections
    ) { inputs, curated, live ->
        val (facts, genreMemberships) = inputs
        val (works, sourceClaims, editions) = facts
        val editionsByWork = editions.groupBy { it.workId }
        val claimsByWork = sourceClaims.filterNot { SourceRegistry.isScam(it.sourceId) }.groupBy { it.workId }
        val cardsByWork = works.mapNotNull { work ->
            val claims = claimsByWork[work.id].orEmpty()
            if (claims.isEmpty()) null else work.id to GlobalSearchResult(
                title = work.title, author = work.author, mergeKey = work.mergeKey, catalogWorkId = work.id,
                coverImageUrl = work.coverImageUrl ?: claims.firstNotNullOfOrNull { it.coverImageUrl },
                durationSeconds = (claims.mapNotNull { it.durationSeconds } + editionsByWork[work.id].orEmpty().mapNotNull { it.durationSeconds }).filter { it > 0 }.minOrNull(),
                sources = claims.map { claim -> com.slukhayka.audiobooks.data.source.GlobalSearchSource(
                    claim.sourceId, sourceDisplayName(claim.sourceId), claim.sourceUrl,
                    language = SourceRegistry.contentLanguage(claim.sourceId)
                ) },
                editionLanguages = editionsByWork[work.id]?.map { it.language.orEmpty() }?.toSet()
            )
        }
        val corpus = cardsByWork.toMap()
        val curatedMatches = com.slukhayka.audiobooks.data.collections.CollectionMatcher.matchAll(curated + live, corpus.values.toList())
        val genreShelves = genreMemberships.flatMap { membership ->
            com.slukhayka.audiobooks.data.facets.GenreIdentity.fromSourceText(membership.label)
                .map { genre -> genre to membership.workId }
        }.groupBy { it.first.id }.mapNotNull { (_, memberships) ->
            val label = memberships.first().first.label
            val books = memberships.mapNotNull { corpus[it.second] }.distinctBy { it.key }
            books.takeIf { it.isNotEmpty() }?.let {
                com.slukhayka.audiobooks.data.collections.CollectionMatcher.MatchedCollection("genre:$label", label, "", it)
            }
        }.sortedWith(compareByDescending<com.slukhayka.audiobooks.data.collections.CollectionMatcher.MatchedCollection> { it.books.size }.thenBy { it.name }).take(4)
        curatedMatches + genreShelves
    }.flowOn(Dispatchers.Default).stateIn(surfaceProjectionScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    suspend fun collectionWorkIds(keys: List<String>): Map<String, String> = withContext(Dispatchers.IO) {
        val requested = keys.toSet()
        val rows = keys.distinct().chunked(200).flatMap { dao.catalogWorkLookup(it) }
        val explicit = rows.flatMap { row -> listOfNotNull(row.workId, row.mergeKey, row.libraryEntryId)
            .filter { it.isNotBlank() && it in requested }.map { it to row.workId } }
            .groupBy({ it.first }, { it.second })
        val urls = rows.filter { row -> !row.sourceUrl.isNullOrBlank() && row.sourceUrl in requested }.groupBy({ it.sourceUrl.orEmpty() }, { it.workId })
        requested.mapNotNull { key ->
            val matches = explicit[key] ?: urls[key].orEmpty()
            matches.distinct().singleOrNull()?.let { key to it }
        }.toMap()
    }

    suspend fun collectionCards(keys: List<String>): Map<String, GlobalSearchResult> = withContext(Dispatchers.IO) {
        val idsByKey = collectionWorkIds(keys)
        val ids = idsByKey.values.distinct()
        val works = ids.chunked(400).flatMap { dao.catalogueWorksByIds(it) }
        val sources = ids.chunked(400).flatMap { dao.catalogueSourcesByWorkIds(it) }
            .filterNot { SourceRegistry.isScam(it.sourceId) }.groupBy { it.workId }
        val editions = collectionEditionMetadata(ids).groupBy { it.workId }
        val cards = works.mapNotNull { work ->
            val claims = sources[work.id].orEmpty()
            if (claims.isEmpty()) null else work.id to GlobalSearchResult(
                title = work.title, author = work.author, mergeKey = work.mergeKey, catalogWorkId = work.id,
                coverImageUrl = work.coverImageUrl ?: claims.firstNotNullOfOrNull { it.coverImageUrl },
                narrator = editions[work.id].orEmpty().mapNotNull { it.narrator?.takeIf(String::isNotBlank) }.distinct().singleOrNull().orEmpty(),
                durationSeconds = (editions[work.id].orEmpty().mapNotNull { it.durationSeconds } + claims.mapNotNull { it.durationSeconds }).filter { it > 0 }.minOrNull(),
                sources = claims.map { claim -> com.slukhayka.audiobooks.data.source.GlobalSearchSource(claim.sourceId, sourceDisplayName(claim.sourceId), claim.sourceUrl) }
            )
        }.toMap()
        idsByKey.mapNotNull { (key, id) -> cards[id]?.let { key to it } }.toMap()
    }

    suspend fun collectionEditionMetadata(keys: List<String>) = withContext(Dispatchers.IO) {
        keys.distinct().chunked(400).flatMap { dao.catalogEditionMetadataForKeys(it) }.distinctBy { it.editionId }
    }

    suspend fun genresForCollection(keys: List<String>): Map<String, Set<String>> = withContext(Dispatchers.IO) {
        val rows = keys.distinct().chunked(400).flatMap { dao.catalogGenresForKeys(it) }
        buildMap<String, MutableSet<String>> {
            for (row in rows) {
                getOrPut(row.workId) { linkedSetOf() }.add(row.label)
                if (row.mergeKey.isNotBlank()) getOrPut(row.mergeKey) { linkedSetOf() }.add(row.label)
            }
        }
    }

    init {
        surfaceProjectionScope.launch {
            contentLanguageSelection.collect { reprojectContentLanguageSurfaces() }
        }
    }

    /**
     * Re-projects every already-published ephemeral surface under the current
     * selection from the retained merged corpora. Public as the deterministic
     * seam tests use; the flow collector above is the live wiring.
     */
    fun reprojectContentLanguageSurfaces() {
        val selection = contentLanguageSelection.value
        _unifiedCatalog.value = _unifiedCatalogMerged.value.visibleInContentLanguages(selection)
        _newArrivals.value = _newArrivalsMerged.value.visibleInContentLanguages(selection)
        recomputeCollections()
    }

    private fun recomputeCollections() {
        // #735 / ADR-0041: collections match the Медіатека corpus cached at
        // the last refresh — an owned Work shows in its collection regardless
        // of the content-language selection, and a Work the listener does not
        // own can never appear. Empty collections are absent from the flow.
        // #1730 — read both inputs and publish under the same lock the refresh
        // uses, so a re-match started before the startup batch cannot publish
        // its stale curated list after the newer one.
        synchronized(collectionsLock) {
            val curatedLists = currentCollectionLists()
            discoveryCuratedLists.value = curatedLists
            _smartCollections.value =
                com.slukhayka.audiobooks.data.collections.CollectionMatcher.matchAll(
                    curatedLists + _liveCollections.value,
                    collectionsMatchCorpus
                )
        }
    }

    private val _isFeedsLoading = MutableStateFlow(false)
    val isFeedsLoading: StateFlow<Boolean> = _isFeedsLoading.asStateFlow()

    /**
     * Spec-10 T5 — refreshes the per-source «Нове з кожного джерела» rows.
     * Best-effort per source: a failing source simply contributes no row,
     * never the whole surface. Reuses the same in-memory feed cache as the
     * global search, so repeated refreshes within the TTL are free.
     */
    suspend fun refreshSourceFeeds(forceRefresh: Boolean = false): List<SourceNewFeed> = withContext(Dispatchers.IO) {
        _isFeedsLoading.value = true
        try {
            val enumerated = mutableListOf<SourceBook>()
            val feeds = feedAdapters.mapNotNull { adapter ->
                // Session-bound sources re-hydrate on every refresh (skip the
                // TTL cache): a fresh challenge session must surface the row
                // immediately, never a stale empty cache.
                // Spec-45 (#405) T5 (#493): each book carries its effective
                // language (own claim, else the source's) and hidden-language
                // books drop — a listener who hid English sees no English
                // card in the per-source rows either (US21).
                val enumeratedBooks =
                    newFeedFor(adapter, skipCache = adapter.sessionBound, forceRefresh = forceRefresh)
                        .map { it.effectiveFor(adapter) }
                enumerated += enumeratedBooks
                val books = enumeratedBooks
                    .filter { contentLanguageVisible(it.language, contentLanguageSelection.value) }
                when {
                    books.isNotEmpty() ->
                        SourceNewFeed(adapter.sourceId, sourceDisplayName(adapter.sourceId), books)
                    adapter.sessionBound ->
                        // No live session (Cloudflare): the CTA row guides the
                        // user to open the source's browser surface.
                        SourceNewFeed(adapter.sourceId, sourceDisplayName(adapter.sourceId), emptyList(), sessionBound = true)
                    else -> null
                }
            }
            // ADR-0041 (#731): the feed enumeration feeds the Catalog Mirror too —
            // best-effort, bounded to the same cards the feed itself carries.
            persistEnumerated(enumerated)
            _sourceFeeds.value = feeds
            // The rail's own half is the feeds just computed; the section half
            // comes from the latest published catalogue (spec-28 #197: never a
            // re-read of a half this call did not produce — each caller passes
            // its own result).
            publishNewArrivals(catalogSections.value, feeds)
            feeds
        } finally {
            _isFeedsLoading.value = false
        }
    }

    /**
     * spec-28 (#192) — recomputes the cross-source «Новинки» rail from the
     * inputs handed in by the caller: 4read's «Новинки» section books (already
     * tombstone-filtered by the upsert pass) plus every other source's
     * new-feed books, merged by Work via [mergeGlobalSearchResults] — one card
     * per Work with a badge per source. Called at the end of both
     * [refreshSourceFeeds] and [fetchCatalogSections] so the rail tracks the
     * fresher of the two.
     *
     * spec-28 (#197): the inputs are PARAMETERS, not re-reads of the two
     * flows — each caller passes the half it just computed, so the rail is
     * always assembled from the update's own result and never from a stale
     * section/feed list read between updates. The 4read section is matched by
     * its typed [CatalogSectionId.NEW_ARRIVALS] id, never by title — a rename
     * in the parser cannot silently drop or duplicate 4read's new arrivals.
     */
    private suspend fun publishNewArrivals(sections: List<CatalogSection>, feeds: List<SourceNewFeed>) {
        val fourReadBooks = sections
            .firstOrNull { it.id == CatalogSectionId.NEW_ARRIVALS }
            ?.books.orEmpty()
            .map { it.toSourceBook() }
        val otherBooks = feeds.flatMap { it.books }
        // Spec-45 (#405) T5 (#493): the rail drops hidden-language cards at
        // publish, like the union; the merged corpus is retained for the R6
        // live re-filter.
        val merged = withLocalCovers(mergeGlobalSearchResults(fourReadBooks + otherBooks))
        _newArrivalsMerged.value = merged
        _newArrivals.value = merged.visibleInContentLanguages(contentLanguageSelection.value)
    }

    /** A saved Work cover takes precedence over a feed's thumbnail claim. */
    private suspend fun withLocalCovers(cards: List<GlobalSearchResult>): List<GlobalSearchResult> =
        cards.map { card ->
            val local = card.mergeKey.takeIf { it.isNotBlank() }?.let { key ->
                dao.findByMergeKey(key)?.coverImageUrl?.takeIf { it.isNotBlank() }
                    ?: dao.findWorkByMergeKey(key)?.coverImageUrl?.takeIf { it.isNotBlank() }
            }
            if (local != null) card.copy(coverImageUrl = local) else card
        }

    /**
     * #814 — обкладинка картки блоку «Огляду».
     *
     * Сторінки джерел віддають у статичному HTML лише ~10 плиток з
     * обкладинками з ~40 книжок — решту сайт підвантажує скриптом. Тому в
     * розібраних даних обкладинки просто немає. Беремо збережену локально
     * (той самий прийом, що й у [withLocalCovers]) за канонічним ключем твору.
     */
    private suspend fun collectiveCoverFor(book: SourceBook): String? {
        book.coverImageUrl?.takeIf { it.isNotBlank() }?.let { return it }
        val key = MergeKey.catalogKeyFor(book.title, book.author, book.seriesTitle).takeIf { it.isNotBlank() }
            ?: return null
        return runCatching {
            dao.findByMergeKey(key)?.coverImageUrl?.takeIf { it.isNotBlank() }
                ?: dao.findWorkByMergeKey(key)?.coverImageUrl?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    private fun CatalogBook.toSourceBook(): SourceBook = SourceBook(
        title = title,
        author = author,
        url = url,
        coverImageUrl = coverImageUrl,
        seriesTitle = seriesTitle,
        seriesIndex = seriesIndex,
        sourceId = SourceIds.FOUR_READ,
        // 4read is a Ukrainian-only source — the same claim its adapter owns.
        language = fourReadAdapter.contentLanguage
    )

    /**
     * A book's effective language: its own claim when set (a page/detail
     * claim, or a source that stamps per record like LibriVox), else its
     * source's [SourceAdapter.contentLanguage] — the exact fallback the
     * import write-through uses (spec-45 T1). Applied where the adapter is in
     * hand so every ephemeral card carries a truthful claim before merging.
     */
    private fun SourceBook.effectiveFor(adapter: SourceAdapter): SourceBook =
        if (language.isNotBlank()) this else copy(language = adapter.contentLanguage)

    /**
     * Spec-620 (#622) — the new-arrivals feed behind ONE refresh module. The
     * module owns memory, Room and Source from a single clock; a failure or a
     * cancellation here means an EMPTY row for this refresh, never a cached
     * fake-fresh empty that would blank the rail for the rest of the TTL.
     *
     * #812 — a scam source has no feed to serve: an empty row, never a fetch.
     */
    private suspend fun newFeedFor(
        adapter: SourceAdapter,
        skipCache: Boolean = false,
        forceRefresh: Boolean = false,
        onFailure: () -> Unit = {}
    ): List<SourceBook> {
        if (com.slukhayka.audiobooks.data.source.SourceRegistry.isScam(adapter.sourceId)) return emptyList()
        return when (
            val outcome = feedRefresh.refresh(
                sourceId = adapter.sourceId,
                feedKey = FeedSnapshotPolicy.FEED_NEW_ARRIVALS,
                forceRefresh = forceRefresh,
                skipCache = skipCache,
                fetch = { adapter.fetchNew() }
            )
        ) {
            is FeedRefreshOutcome.Data -> {
                if (outcome.isPartial) onFailure()
                outcome.books
            }
            FeedRefreshOutcome.Empty -> emptyList()
            FeedRefreshOutcome.Failure -> {
                onFailure()
                emptyList()
            }
        }
    }

    /**
     * #523 — opens AT MOST ONE page of one collective block and maps the
     * outcome honestly: a non-empty page becomes a candidate block (identity,
     * provenance and the source's own card order), an empty answer and a
     * thrown transport failure are distinct non-erasing outcomes. The caller
     * ([com.slukhayka.audiobooks.data.collective.CollectiveFeedRefresh]) owns
     * the lease, the time window and the last-good preservation.
     *
     * Only the new-arrivals kind is served here for now; the recommendations
     * and collections kinds ride the live-collection lane (a #523 follow-up)
     * and honestly report an empty attempt until then.
     */
    suspend fun collectiveBlockFetch(
        sourceId: String,
        kind: com.slukhayka.audiobooks.data.collective.CollectiveBlockKind
    ): com.slukhayka.audiobooks.data.collective.CollectiveRefreshOutcome = withContext(Dispatchers.IO) {
        if (kind != com.slukhayka.audiobooks.data.collective.CollectiveBlockKind.NEW_ARRIVALS) {
            return@withContext com.slukhayka.audiobooks.data.collective.CollectiveRefreshOutcome.Empty
        }
        val adapter = sourceAdapters.firstOrNull { it.sourceId == sourceId }
            ?: return@withContext com.slukhayka.audiobooks.data.collective.CollectiveRefreshOutcome.Failure(
                com.slukhayka.audiobooks.data.collective.CollectiveAttemptStatus.NOT_FOUND
            )
        val books = try {
            adapter.fetchNew()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            return@withContext com.slukhayka.audiobooks.data.collective.CollectiveRefreshOutcome.Failure(
                com.slukhayka.audiobooks.data.collective.classifyCollectiveFailure(e)
            )
        }
        if (books.isEmpty()) {
            return@withContext com.slukhayka.audiobooks.data.collective.CollectiveRefreshOutcome.Empty
        }
        com.slukhayka.audiobooks.data.collective.CollectiveRefreshOutcome.Success(
            com.slukhayka.audiobooks.data.collective.CollectiveFeedBlock(
                blockKey = com.slukhayka.audiobooks.data.collective.collectiveBlockKey(
                    sourceId,
                    kind,
                    SourceRegistry.facts(sourceId)?.homeUrl.orEmpty()
                ),
                sourceId = sourceId,
                kind = kind,
                name = sourceDisplayName(sourceId),
                provenanceUrl = SourceRegistry.facts(sourceId)?.homeUrl.orEmpty(),
                cards = books.map { book ->
                    com.slukhayka.audiobooks.data.collective.CollectiveBlockCard(
                        sourceId = book.sourceId.ifBlank { sourceId },
                        sourceUrl = book.url,
                        title = book.title,
                        author = book.author,
                        coverUrl = collectiveCoverFor(book)
                    )
                },
                fetchedAt = 0L,
                staleAfter = 0L,
                version = 0L,
                lastAttempt = com.slukhayka.audiobooks.data.collective.CollectiveAttempt(
                    0L,
                    com.slukhayka.audiobooks.data.collective.CollectiveAttemptStatus.SUCCESS
                )
            )
        )
    }

    /**
     * #527/#528 — the COLLECTIONS candidate of ONE listener-chosen genre page:
     * exactly one request through the adapter's [SourceAdapter.fetchGenrePage],
     * plus the CURSOR of the next page. The next page is a SEPARATE action
     * (`collectiveGenreBlockFetch(sourceId, genrePath, cursor)`), so a listener
     * tap never walks a source. The block carries the genre URL as its
     * provenance, so the rail names what the listener opened.
     */
    suspend fun collectiveGenreBlockFetch(
        sourceId: String,
        genrePath: String,
        cursor: String? = null
    ): com.slukhayka.audiobooks.data.collective.CollectiveGenreFetch = withContext(Dispatchers.IO) {
        val adapter = sourceAdapters.firstOrNull { it.sourceId == sourceId }
            ?: return@withContext com.slukhayka.audiobooks.data.collective.CollectiveGenreFetch(
                com.slukhayka.audiobooks.data.collective.CollectiveRefreshOutcome.Failure(
                    com.slukhayka.audiobooks.data.collective.CollectiveAttemptStatus.NOT_FOUND
                )
            )
        val page = try {
            adapter.fetchGenrePage(genrePath, cursor)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            return@withContext com.slukhayka.audiobooks.data.collective.CollectiveGenreFetch(
                com.slukhayka.audiobooks.data.collective.CollectiveRefreshOutcome.Failure(
                    com.slukhayka.audiobooks.data.collective.classifyCollectiveFailure(e)
                )
            )
        }
        if (page.books.isEmpty()) {
            return@withContext com.slukhayka.audiobooks.data.collective.CollectiveGenreFetch(
                com.slukhayka.audiobooks.data.collective.CollectiveRefreshOutcome.Empty,
                page.nextCursor
            )
        }
        persistEnumerated(page.books.map { it.effectiveFor(adapter) })
        val kind = com.slukhayka.audiobooks.data.collective.CollectiveBlockKind.COLLECTIONS
        // #1238 — the identity and the provenance name the COLLECTION PAGE,
        // never the page cursor: page 2 is still the same collection, while a
        // different genre path is a different related collection that must
        // coexist instead of replacing its sibling.
        val provenanceUrl = com.slukhayka.audiobooks.data.collective.genreProvenanceUrl(sourceId, genrePath)
        com.slukhayka.audiobooks.data.collective.CollectiveGenreFetch(
            outcome = com.slukhayka.audiobooks.data.collective.CollectiveRefreshOutcome.Success(
                com.slukhayka.audiobooks.data.collective.CollectiveFeedBlock(
                    blockKey = com.slukhayka.audiobooks.data.collective.collectiveGenreBlockKey(
                        sourceId,
                        genrePath
                    ),
                    sourceId = sourceId,
                    kind = kind,
                    name = sourceDisplayName(sourceId),
                    provenanceUrl = provenanceUrl,
                    cards = page.books.map { book ->
                        com.slukhayka.audiobooks.data.collective.CollectiveBlockCard(
                            sourceId = book.sourceId.ifBlank { sourceId },
                            sourceUrl = book.url,
                            title = book.title,
                            author = book.author,
                            coverUrl = collectiveCoverFor(book)
                        )
                    },
                    fetchedAt = 0L,
                    staleAfter = 0L,
                    version = 0L,
                    lastAttempt = com.slukhayka.audiobooks.data.collective.CollectiveAttempt(
                        0L,
                        com.slukhayka.audiobooks.data.collective.CollectiveAttemptStatus.SUCCESS
                    )
                )
            ),
            nextCursor = page.nextCursor
        )
    }

    /**
     * #526 — verifies ONE sitemap candidate page: a single book-page request
     * that must yield at least one chapter. False on any failure (a 404, a
     * challenge, an empty parse), so the resolver can spend its three-candidate
     * budget on the next URL — and never more.
     */
    suspend fun verifyIndexCandidate(sourceId: String, url: String): Boolean =
        withContext(Dispatchers.IO) {
            val adapter = sourceAdapters.firstOrNull { it.sourceId == sourceId }
                ?: return@withContext false
            val detail = runCatching { adapter.fetchBookPage(url) }.getOrNull()
                ?: return@withContext false
            detail.chapters.isNotEmpty()
        }

    /**
     * Spec-49 follow-up (#721) — one adapter's search with the
     * no-endpoint fallback the aggregated search always had: a source
     * without a query endpoint or with a clean tag-only miss uses its recent-arrivals
     * feed filtered by the query, enriched once when a feed entry has no
     * author. Public so the replacement resolver's volley consumes the SAME
     * semantics per direct source — an auto-map must never be weaker than
     * the global search the listener sees.
     */
    suspend fun searchSource(adapter: SourceAdapter, query: String): List<SourceBook> =
        searchSourceWithStatus(adapter, query).books

    private data class SourceSearchOutcome(val books: List<SourceBook>, val failed: Boolean)

    private class SearchAdapterIdentity(val adapter: SourceAdapter) {
        override fun equals(other: Any?): Boolean = other is SearchAdapterIdentity && adapter === other.adapter
        override fun hashCode(): Int = System.identityHashCode(adapter)
    }
    private data class SourceSearchRequest(
        val adapter: SearchAdapterIdentity,
        val query: String,
        val profiles: List<com.slukhayka.audiobooks.data.source.SourceRequestProfile>,
        val languages: Set<String>
    )
    private val sourceSearchRequests = SearchRequestsInFlight<SourceSearchRequest, SourceSearchOutcome>()

    private suspend fun searchSourceWithStatus(adapter: SourceAdapter, query: String): SourceSearchOutcome {
        // Account-backed adapters have no identity token at this boundary.
        // Share public requests only, so a new login cannot join an old account's work.
        if (adapter.sessionBound || adapter.accessMode != com.slukhayka.audiobooks.data.source.SourceAccessMode.DIRECT) {
            return fetchSourceSearchWithStatus(adapter, query)
        }
        val key = SourceSearchRequest(
            SearchAdapterIdentity(adapter), query.trim(),
            listOf(com.slukhayka.audiobooks.data.source.SourceEndpoint.SEARCH,
                com.slukhayka.audiobooks.data.source.SourceEndpoint.NEW_FEED,
                com.slukhayka.audiobooks.data.source.SourceEndpoint.BOOK_PAGE).map { adapter.requestProfile(it) },
            contentLanguageSelection.value.toSet()
        )
        return sourceSearchRequests.run(key) { fetchSourceSearchWithStatus(adapter, query) }
    }

    private suspend fun fetchSourceSearchWithStatus(adapter: SourceAdapter, query: String): SourceSearchOutcome {
        val clean = query.trim()
        if (clean.isBlank()) return SourceSearchOutcome(emptyList(), failed = false)
        var failed = false
        val direct = if (adapter.supportsSearch) {
            val directObservation = com.slukhayka.audiobooks.data.source.SourceRequestStatus.observe {
                try {
                    adapter.search(clean)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    failed = true
                    Log.w("SourceCatalog", "search source=${adapter.sourceId} endpoint failed=${failure.javaClass.simpleName}")
                    emptyList()
                }
            }
            failed = failed || directObservation.incomplete
            directObservation.value
        } else emptyList()
        val useFeed = !adapter.supportsSearch || (adapter.searchesTagsOnly && !failed && direct.isEmpty())
        val books = if (!useFeed) {
            direct.map { it.effectiveFor(adapter) }
        } else {
            newFeedFor(adapter, onFailure = { failed = true })
                .map { it.effectiveFor(adapter) }
                .filter { book ->
                    book.title.contains(clean, ignoreCase = true) ||
                        book.author.contains(clean, ignoreCase = true)
                }
                .map { book ->
                    if (book.author.isBlank()) enrichFeedMatch(adapter, book, onFailure = { failed = true }).effectiveFor(adapter) else book
                }
        }
        currentCoroutineContext().ensureActive()
        Log.d("SourceCatalog", "search source=${adapter.sourceId} path=${if (useFeed) "feed" else "endpoint"} matches=${books.size} failed=$failed")
        return SourceSearchOutcome(books, failed)
    }

    /**
     * #1119 — local cards publish first; EVERY query then consults all current
     * sources in one parallel volley. Neither the local count nor a shared
     * result cache can suppress that volley. HTTP/feed caches and the Source
     * Request Gate still own transport freshness and politeness.
     *
     * Live hits fill the bounded Catalog Mirror gap without importing a
     * Library Entry. [onUpdate] distinguishes the first local answer from the
     * settled source answer, which can be partial. Query text is never logged.
     */
    suspend fun searchAllSources(
        query: String,
        beforeSources: suspend () -> Unit = {},
        onUpdate: (GlobalSearchUpdate) -> Unit = {}
    ): List<GlobalSearchResult> = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        if (cleanQuery.isBlank()) return@withContext emptyList()

        val localSelection = contentLanguageSelection.value
        val localSearch = searchLocalBooks(cleanQuery, localSelection)
        val localBooks = localSearch.books
        fun withLiveClaims(liveBooks: List<SourceBook>): List<SourceBook> {
            fun key(book: SourceBook) = Triple(
                MergeKey.catalogKeyFor(book.title, book.author, book.seriesTitle), book.sourceId, book.url
            )
            val liveByLocator = liveBooks.groupBy(::key)
            // Preserve local-first order and distinct locators. A matching live
            // claim owns its language; preserve the adapter's first-claim order.
            return localBooks.map { local ->
                val live = liveByLocator[key(local)]?.firstOrNull()
                if (live == null) local else local.copy(language = live.language)
            } + liveBooks
        }
        fun rank(books: List<SourceBook>) =
            orderSearchResults(mergeGlobalSearchResults(books), cleanQuery, localSearch.narratorsByUrl)

        val localRanked = rank(localBooks)
        val localCards = localRanked.visibleInContentLanguages(localSelection)
        currentCoroutineContext().ensureActive()
        Log.d("SourceCatalog", "search path=local_pending local=${localBooks.size} visible=${localCards.size}")
        onUpdate(GlobalSearchUpdate(localCards, isSearchingSources = true))
        beforeSources()
        currentCoroutineContext().ensureActive()

        val updateMutex = Mutex()
        // A sparse search response must not erase the known volume identity
        // during preview, merge or either mirror write. Never infer it by URL alone.
        suspend fun retainSeries(books: List<SourceBook>): List<SourceBook> {
            val urls = books.map { it.url }.filter(String::isNotBlank).distinct()
            val claims = urls.chunked(400).flatMap { dao.getWorkSourcesForUrlsSync(it) }
            val ids = claims.map { it.workId }.distinct()
            val works = ids.chunked(400).flatMap { dao.catalogIdentityWorks(it) }.associateBy { it.id }
            val hidden = ids.chunked(400).flatMap { dao.catalogIdentityTombstones(it) }.toSet()
            val bySourceUrl = claims.groupBy { it.sourceId to it.sourceUrl }
            return books.mapNotNull { book ->
                val known = bySourceUrl[book.sourceId to book.url].orEmpty().mapNotNull { works[it.workId] }
                    .filter { work ->
                        SearchIndexNormalize.titleField(work.title) == SearchIndexNormalize.titleField(book.title) &&
                            SearchIndexNormalize.personField(work.author) == SearchIndexNormalize.personField(book.author)
                    }
                if (known.any { it.id in hidden }) return@mapNotNull null
                if (!book.seriesTitle.isNullOrBlank() || !isIndexUsableNow(book.sourceId)) return@mapNotNull book
                val series = known.mapNotNull { it.seriesTitle?.takeIf(String::isNotBlank) }.distinct().singleOrNull()
                    ?: return@mapNotNull book
                val canonical = known.filter { it.mergeKey == MergeKey.catalogKeyFor(book.title, book.author, series) }
                val numbers = canonical.ifEmpty { known }.mapNotNull { it.seriesIndex }.distinct()
                book.copy(seriesTitle = series, seriesIndex = book.seriesIndex ?: numbers.singleOrNull())
            }
        }
        // Guard all preview state with updateMutex. Empty replies still report progress and failures.
        val received = mutableListOf<SourceBook>()
        var hasFailures = false
        var ranked = localRanked
        var previewSelection = localSelection
        var preview = localCards
        val outcomes = sourceAdapters
            .filterNot { SourceRegistry.isScam(it.sourceId) }
            .map { adapter -> async {
                val response = searchSourceWithStatus(adapter, cleanQuery)
                val outcome = response.copy(books = retainSeries(response.books))
                updateMutex.withLock {
                    currentCoroutineContext().ensureActive()
                    hasFailures = hasFailures || outcome.failed
                    if (outcome.books.isNotEmpty()) {
                        received += outcome.books
                        ranked = rank(withLiveClaims(received))
                    }
                    val selection = contentLanguageSelection.value
                    if (outcome.books.isNotEmpty() || selection != previewSelection) {
                        preview = ranked.visibleInContentLanguages(selection)
                        previewSelection = selection
                    }
                    onUpdate(GlobalSearchUpdate(preview, isSearchingSources = true, hasSourceFailures = hasFailures))
                }
                outcome
            } }
            .awaitAll()
        val live = outcomes.flatMap { it.books }
        val failures = outcomes.count { it.failed }
        currentCoroutineContext().ensureActive()
        Log.d("SourceCatalog", "search path=live local=${localBooks.size} live=${live.size} sources=${outcomes.size} failed=$failures")
        try {
            persistSearchGapFill(live)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Log.w("SourceCatalog", "search gap-fill skipped", failure)
        }
        // ADR-0040 — search cards carrying a claimed genre land a
        // SEARCH-rank genre document through the one facet door (fill-gap;
        // an enumeration document always supersedes it by provenance rank,
        // never the other way). Best-effort and silent — facet
        // bookkeeping never breaks or delays search.
        try {
            persistSearchGenreAssertions(live)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            Log.w("SourceCatalog", "search genre assertions skipped", e)
        }
        // The first claim wins, so settle in adapter order, independent of preview arrival order.
        val ordered = if (live.isEmpty()) localRanked else rank(withLiveClaims(live))
        // Spec-30 T2 (#217) + T3 (#218): resolve the Edition-scoped duration
        // first, then the Work-level cover, and write that canonical shape to
        // the shared cache (ADR-0020). The replacement cache retains every
        // Source in each Work; a card whose Sources span several Editions has
        // no single duration yet, and the language filter may narrow it to one.
        val withDurations = durationResolver?.resolve(ordered) ?: ordered
        val resolved = coverResolver?.resolve(withDurations) ?: withDurations
        // Keep the cache useful to replacement mapping, but never let a
        // previous local-only document masquerade as an exhaustive answer.
        try {
            searchCache?.putResults(cleanQuery, resolved)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Log.w("SourceCatalog", "search cache write skipped", failure)
        }
        val selected = resolved.visibleInContentLanguages(contentLanguageSelection.value)
        // Re-resolve only the cards the filter narrowed. An unchanged card was
        // already resolved above (or stayed ambiguous); asking again would
        // repeat the shared read for no new Edition evidence.
        val selectedBeforeFilter = resolved.associate { it.key to it.sources }
        val narrowed = selected.filter { selectedBeforeFilter[it.key] != it.sources }
        val visible = if (durationResolver != null && narrowed.isNotEmpty()) {
            val reResolved = durationResolver.resolve(narrowed).associateBy { it.key }
            selected.map { reResolved[it.key] ?: it }
        } else {
            selected
        }
        currentCoroutineContext().ensureActive()
        Log.d("SourceCatalog", "search path=settled local=${localBooks.size} live=${live.size} merged=${ordered.size} visible=${visible.size} failed=$failures")
        onUpdate(GlobalSearchUpdate(visible, isSearchingSources = false, hasSourceFailures = failures > 0))
        visible
    }

    private fun orderSearchResults(
        cards: List<GlobalSearchResult>,
        query: String,
        claimsByUrl: Map<String, LocalNarratorClaim>
    ): List<GlobalSearchResult> = cards.map { card ->
        val claims = card.sources.mapNotNull { claimsByUrl[it.url] }
        val owners = claims.map { it.workId }.distinct()
        val localNames = if (owners.size == 1) claims.flatMap { it.names } else emptyList()
        val names = (listOf(card.narrator) + card.narrators + localNames).filter(String::isNotBlank).distinct()
        val visibleMatch = SearchMatch.match(query, card.title, card.author, card.seriesTitle, names.joinToString(" "))
        val indexed = claims.firstOrNull()?.hit?.takeIf { owners.size == 1 }
        val match = listOfNotNull(visibleMatch, indexed).minByOrNull { it.rank }
        (match?.rank ?: Int.MAX_VALUE) to card.copy(
            correctedQuery = match?.correction,
            narrators = names,
            indexedMatch = indexed != null && visibleMatch == null
        )
    }.sortedBy { it.first }.map { it.second }

    /**
     * #822/#824 — the local leg of aggregated search: folded MATCH over the
     * search index, hydrated into [SourceBook] rows from the mirror so the
     * whole downstream (merge → resolvers → cache → language filter) is
     * shared with the live leg. Zero network requests by construction — only
     * indexed Room reads.
     *
     * Ranking is exact folded title → title/author prefix → MATCH order
     * (stable); a Work without a source row never surfaces (the mirror rule
     * that an unclaimed Work is not discoverable). Local card
     * visibility is based on every persisted rendition, including unknown.
     * Rendition languages never become unproven Source-language claims.
     */
    private data class LocalNarratorClaim(val workId: String, val names: List<String>, val hit: SearchMatch.Result)
    private data class LocalSearchBooks(val books: List<SourceBook>, val narratorsByUrl: Map<String, LocalNarratorClaim>)

    private suspend fun searchLocalBooks(query: String, languageSelection: Set<String>): LocalSearchBooks {
        val match = SearchIndexNormalize.matchQuery(query) ?: return LocalSearchBooks(emptyList(), emptyMap())
        val queryTokens = SearchMatch.tokens(query)
        val alternate = SearchMatch.alternate(query)
        val alternateTokens = alternate?.let(SearchMatch::tokens)
        val expressions = listOfNotNull(match, alternate?.let { SearchIndexNormalize.matchQuery(it) }).distinct()
        val firstPages = expressions.associateWith { dao.matchWorkSearch(it, localSearchLimit) }
        val exactIds = dao.exactWorkSearch(SearchIndexNormalize.searchableTitleField(query), localSearchLimit)
        val directIds = (exactIds + firstPages.values.flatten()).distinct()
        val ranked = linkedMapOf<String, Int>()
        val retainedHits = mutableMapOf<String, SearchMatch.Result>()
        val retainedSources = mutableMapOf<String, List<WorkSourceEntity>>()
        val languagesByWork = mutableMapOf<String, Set<String>>()
        suspend fun consider(rows: List<com.slukhayka.audiobooks.data.db.WorkSearchFtsEntity>) {
            val matches = rows.mapNotNull { row ->
                val hit = SearchMatch.matchIndexed(queryTokens, row.title, row.author, row.series, row.narrator)
                    ?: alternateTokens?.let {
                        SearchMatch.alternativeMatch(it, listOf(row.title, row.author, row.series, SearchIndexNormalize.personField(row.narrator)))
                    }
                hit?.let { row.workId to it }
            }
            val sources = matches.map { it.first }.distinct().chunked(400)
                .flatMap { dao.getWorkSourcesForWorksSync(it) }
                .filter { it.sourceUrl.isNotBlank() && !SourceRegistry.isScam(it.sourceId) && isIndexUsableNow(it.sourceId) }
                .groupBy { it.workId }
            val missingLanguages = matches.map { it.first }.distinct().filterNot(languagesByWork::containsKey)
            for (page in missingLanguages.chunked(400)) {
                val metadata = dao.catalogEditionMetadataForKeys(page).groupBy { it.workId }
                page.forEach { id ->
                    languagesByWork[id] = metadata[id].orEmpty().map { it.language.orEmpty() }.toSet()
                }
            }
            for ((workId, hit) in matches) {
                val rank = hit.rank
                if ((ranked[workId] ?: Int.MAX_VALUE) <= rank) continue
                if (workId !in ranked && ranked.size >= localSearchLimit && rank >= ranked.values.max()) continue
                val eligible = sources[workId].orEmpty()
                if (eligible.isEmpty() || dao.isBookTombstoned(workId)) continue
                val languages = languagesByWork[workId].orEmpty()
                if (languages.isNotEmpty() && languages.none { contentLanguageVisible(it, languageSelection) }) continue
                if (languages.isEmpty() && eligible.none {
                        contentLanguageVisible(SourceRegistry.contentLanguage(it.sourceId), languageSelection)
                    }) continue
                ranked[workId] = rank
                retainedHits[workId] = hit
                retainedSources[workId] = eligible
            }
            val best = ranked.entries.sortedBy { it.value }.take(localSearchLimit).map { it.key to it.value }
            ranked.clear()
            ranked.putAll(best)
            retainedSources.keys.retainAll(ranked.keys)
            retainedHits.keys.retainAll(ranked.keys)
            languagesByWork.keys.retainAll(ranked.keys)
        }
        fun completeTitleWindow(): Boolean = ranked.size == localSearchLimit && ranked.values.all { it <= 1 } &&
            (exactIds.size < localSearchLimit || ranked.values.all { it == 0 })
        consider(dao.workSearchDocuments(directIds))
        // Raw LIKE anchors cannot recover Cyrillic MATCH rows for Latin input.
        for ((expression, firstPage) in firstPages) {
            var count = firstPage.size
            var offset = count
            while (count == localSearchLimit && !completeTitleWindow()) {
                currentCoroutineContext().ensureActive()
                val page = dao.matchWorkSearch(expression, localSearchLimit, offset)
                consider(dao.workSearchDocuments(page))
                count = page.size
                offset += count
            }
        }
        if (!completeTitleWindow() && queryTokens.size > 1) {
            // The inverse spelling may omit a silent letter. Use two long words
            // as retrieval hints only. consider() still verifies the entire phrase.
            val tokenExpressions = queryTokens.distinct()
                .filter { SearchMatch.latinTransliterationToken(it) }
                .sortedByDescending { it.length }
                .take(2)
                .filter { SearchMatch.cyrillicCandidates(it).isNotEmpty() }
                .mapNotNull { SearchIndexNormalize.matchQuery(it) }
                .distinct()
                .filterNot { it in firstPages }
            // These bounded first-page IDs were already evaluated from the same
            // documents. Later correction paths may add narrator text, so keep them separate.
            val alreadyRead = if (tokenExpressions.isEmpty()) emptySet() else directIds.toHashSet()
            for (expression in tokenExpressions) {
                var offset = 0
                do {
                    currentCoroutineContext().ensureActive()
                    val page = dao.matchWorkSearch(expression, localSearchLimit, offset)
                    val unseen = page.filterNot { it in alreadyRead }
                    if (unseen.isNotEmpty()) consider(dao.workSearchDocuments(unseen))
                    offset += page.size
                } while (page.size == localSearchLimit && !completeTitleWindow())
                if (completeTitleWindow()) break
            }
        }
        val anchors = SearchMatch.anchors(query) ?: queryTokens.firstOrNull()?.let { token -> List(3) { "%$token%" } }
        if (!completeTitleWindow() && anchors != null) {
            var afterRowId = 0L
            do {
                currentCoroutineContext().ensureActive()
                val page = dao.workSearchCorrectionCandidates(anchors[0], anchors[1], anchors[2], 500, afterRowId)
                consider(page.map { it.document() })
                afterRowId = page.lastOrNull()?.rowId ?: afterRowId
            } while (page.size == 500)
        }
        // Legacy owned Editions may have no facet (e.g. a long narrator claim),
        // and their workId is a Library Entry id. Read names in bounded pages;
        // only matching owners reach the existing index/hydration path.
        if (!completeTitleWindow()) {
            var afterRowId = 0L
            do {
                currentCoroutineContext().ensureActive()
                val page = dao.ownedNarratorSearchRows(afterRowId, 500)
                val matches = page.filter { SearchMatch.matchesAnyToken(queryTokens, it.narrator) }.groupBy { it.workId }
                val documents = matches.keys.toList().chunked(400).flatMap { dao.workSearchDocuments(it) }
                consider(documents.map { row -> row.copy(narrator =
                    row.narrator + " " + matches[row.workId].orEmpty().joinToString(" ") { it.narrator }) })
                afterRowId = page.lastOrNull()?.rowId ?: afterRowId
            } while (page.size == 500)
        }
        val ids = ranked.keys.toList()
        if (ids.isEmpty()) return LocalSearchBooks(emptyList(), emptyMap())
        val narratorClaims = mutableMapOf<String, LocalNarratorClaim>()
        val expectedOwners = mutableMapOf<String, MutableSet<String>>()
        data class LocalHit(val order: Int, val rank: Int, val books: List<SourceBook>)
        val coverOverrides = CoverOverrideStore(dao)
        val hits = ids.mapIndexedNotNull { order, workId ->
            val work = dao.getWorkById(workId) ?: return@mapIndexedNotNull null
            // ADR-0005: a tombstoned Work never resurfaces — including
            // through the index (same predicate as the enumeration guard).
            if (dao.isBookTombstoned(work.id)) return@mapIndexedNotNull null
            val sources = retainedSources[workId].orEmpty().filter { isIndexUsableNow(it.sourceId) }
            if (sources.isEmpty()) return@mapIndexedNotNull null
            narratorClaims[workId] = LocalNarratorClaim(workId, dao.workSearchNarrators(workId), retainedHits.getValue(workId))
            sources.forEach { expectedOwners.getOrPut(it.sourceUrl) { mutableSetOf() }.add(workId) }
            val narrator = dao.firstEditionNarrator(workId) ?: dao.firstFacetNarrator(workId).orEmpty()
            // Only unanimous renditions can supply a local card language.
            // A blank rendition alongside a known one is not agreement.
            val languages = languagesByWork[workId].orEmpty()
            val language = languages.singleOrNull().orEmpty()
            // Local preview must respect the listener's cover decision too,
            // including pinned absence, without consulting any shared store.
            val cover = CoverOverride.over(
                pinned = coverOverrides.pinned(work.mergeKey),
                local = work.coverImageUrl,
                claimed = sources.firstNotNullOfOrNull { it.coverImageUrl }
            )
            val books = sources.map { source ->
                SourceBook(
                    title = work.title,
                    author = work.author,
                    narrator = narrator,
                    url = source.sourceUrl,
                    coverImageUrl = cover,
                    seriesTitle = work.seriesTitle,
                    seriesIndex = work.seriesIndex,
                    sourceId = source.sourceId,
                    language = if (languages.isEmpty())
                        SourceRegistry.contentLanguage(source.sourceId) else language
                )
            }.filter { contentLanguageVisible(it.language, languageSelection) }
            val rank = ranked[workId] ?: 11
            LocalHit(order, rank, books)
        }
        val observedOwners = expectedOwners.keys.toList().chunked(400)
            .flatMap { dao.getWorkSourcesForUrlsSync(it) }
            .groupBy({ it.sourceUrl }, { it.workId })
        val claimsByUrl = expectedOwners.mapNotNull { (url, expected) ->
            val owner = expected.singleOrNull()
            if (owner == null || observedOwners[url].orEmpty().distinct().singleOrNull() != owner) null
            else narratorClaims[owner]?.let { url to it }
        }.toMap()
        return LocalSearchBooks(hits.sortedWith(compareBy({ it.rank }, { it.order })).flatMap { it.books }, claimsByUrl)
    }

    /**
     * #825 — the index-usability rule, mirroring the replacement resolver:
     * DIRECT/UNKNOWN rows are always usable (the live search shows them with
     * no session either); a session-backed (BROWSER/TELEGRAM) row only while
     * the listener's live first-party session exists. Without one the entry
     * is skipped — never a new browser door, never an implicit login.
     */
    private fun isIndexUsableNow(sourceId: String): Boolean {
        val mode = SourceAccessPolicy.modeFor(sourceId)
        if (mode == SourceAccessMode.DIRECT || mode == SourceAccessMode.UNKNOWN) return true
        return sessionAlive(sourceId)
    }

    /**
     * #824 — the search gap-fill: live hits land in the Catalog Mirror
     * through the merge-on-write door (which also refreshes their index
     * rows), so the next identical query answers locally. Guarded exactly
     * like an enumeration write — scam sources, identity-less cards and
     * tombstoned Works never materialize — but WITHOUT genre claims: genres
     * from search stay SEARCH-rank through [persistSearchGenreAssertions],
     * never promotion-by-persistence (ADR-0040). Bounded and best-effort.
     */
    private suspend fun persistSearchGapFill(books: List<SourceBook>) {
        // A prolific first source must not crowd every later source out of Room.
        books.groupBy { it.sourceId }.values.forEach { hits ->
            persistEnumerated(hits.asSequence()
                .filter { MergeKey.catalogKeyFor(it.title, it.author, it.seriesTitle).isNotBlank() }
                .distinctBy { it.url }
                .take(searchGapFillMax)
                .map { it.copy(genre = "") }
                .toList())
        }
    }

    /**
     * Spec-10 — replaces a weak feed entry (blank author, possibly a
     * transliterated title) with the metadata parsed from its own book page.
     * Best-effort: any failure keeps the original entry.
     */
    private suspend fun enrichFeedMatch(
        adapter: SourceAdapter,
        book: SourceBook,
        onFailure: () -> Unit
    ): SourceBook = try {
        val observation = com.slukhayka.audiobooks.data.source.SourceRequestStatus.observe {
            adapter.fetchBookPage(book.url)
        }
        if (observation.incomplete) onFailure()
        val detail = observation.value
        if (detail.title.isBlank() && detail.author.isBlank() && detail.narrator.isBlank()) {
            book
        } else {
            book.copy(
                title = detail.title.ifBlank { book.title },
                author = detail.author.ifBlank { book.author },
                narrator = detail.narrator.ifBlank { book.narrator },
                coverImageUrl = detail.coverImageUrl ?: book.coverImageUrl
            )
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        onFailure()
        Log.w("SourceCatalog", "search source=${adapter.sourceId} enrichment failed=${failure.javaClass.simpleName}")
        book
    }

    /**
     * ADR-0040 — a search card carrying a claimed genre lands a SEARCH-rank
     * genre document through the ONE facet door ([LocalFacetWriter]). The
     * Work is anchored through the same merge-on-write door as catalogue
     * enumeration ([writeWorkEdition] without a genre document), so a work
     * never enumerated still becomes genre-filterable; an enumeration
     * document that lands later always supersedes this one (provenance
     * rank, not observation time — a fuller catalogue set is never shrunk
     * by a single-genre search hit). Never guessed: a blank genre writes
     * nothing (ADR-0014). Tombstoned works are skipped — a search hit never
     * resurrects a tombstone (ADR-0005). Best-effort and silent.
     */
    private suspend fun persistSearchGenreAssertions(books: List<SourceBook>) {
        val observedAt = System.currentTimeMillis()
        // G (spec `2026-09-10-remove-4read-source`) — bounded: a search pass
        // must never write a row per matched result (the device stall).
        // The genre fill-gap is served by the first slice; a wider catalogue
        // enumeration supersedes it by rank anyway (ADR-0040).
        val maxWrites = 50
        for (book in books.take(maxWrites)) {
            val genre = book.genre.trim()
            if (genre.isBlank() || book.title.isBlank() || book.url.isBlank()) continue
            val mergeKey = MergeKey.catalogKeyFor(book.title, book.author, book.seriesTitle)
            val existing = if (mergeKey.isNotBlank()) dao.findWorkByMergeKey(mergeKey) else null
            if (existing != null && dao.isBookTombstoned(existing.id)) continue
            val write = writeWorkEdition(
                sourceId = book.sourceId,
                title = book.title,
                author = book.author,
                narrator = book.narrator,
                sourceUrl = book.url,
                streamOnly = streamOnlyFor(book.sourceId),
                coverImageUrl = book.coverImageUrl,
                durationSeconds = book.totalDurationSeconds.takeIf { it > 0 },
                seriesTitle = book.seriesTitle,
                seriesIndex = book.seriesIndex,
                language = book.language,
                description = book.description
            )
            facetWriter.apply(
                listOf(
                    LocalFacetDelta(
                        work = WorkFacetDelta(
                            workId = write.work.id,
                            genres = listOf(
                                GenreFacetAssertion(
                                    rawText = genre,
                                    sourceId = book.sourceId,
                                    observedAt = observedAt,
                                    provenance = GenreAssertionProvenance.SEARCH
                                )
                            ),
                            updatedAt = observedAt
                        )
                    )
                )
            )
        }
    }

    /**
     * Spec-15 T3 — the WebView catalogue hydration tool (debug-only by
     * construction: the browser surface that exposes it is debug-gated, T2).
     * Crawls a WebView-source's catalogue through the live session
     * ([SourceAdapter.fetchCatalog] — session cookies past Cloudflare),
     * fetches each book page with the same session and writes it into the
     * catalogue MIRROR (`works`/`editions`, merge-on-write — re-hydration adds
     * new Works without duplicating existing ones).
     *
     * ADR-0063 — one write only: the mirror. Hydration is an automatic pass,
     * so it creates NO Library Entry and never touches the listener's
     * personal library. Opening a hydrated card materializes it technically;
     * saving or playing it makes it personal.
     *
     * Best-effort per book: a failing book simply counts as failed, never
     * aborts the crawl.
     */
    suspend fun hydrateWebSourceCatalog(sourceId: String, limit: Int = 40): HydrationResult =
        withContext(Dispatchers.IO) {
            // A scam source is never hydrated (no page fetch, no mirror row).
            if (SourceRegistry.isScam(sourceId)) {
                return@withContext HydrationResult(sourceId, found = 0, imported = 0, merged = 0, failed = 0)
            }
            val adapter = sourceAdapters.firstOrNull { it.sourceId == sourceId }
                ?: return@withContext HydrationResult(sourceId, found = 0, imported = 0, merged = 0, failed = 0)
            val catalog = try {
                adapter.fetchCatalog(limit)
            } catch (e: Exception) {
                emptyList()
            }
            var imported = 0
            var merged = 0
            var failed = 0
            for (book in catalog) {
                try {
                    val detail = adapter.fetchBookPage(book.url)
                    if (detail.title.isBlank() && detail.chapters.isEmpty()) {
                        failed++
                        continue
                    }
                    // Spec-23 T3: the hydrated row lands in the persisted
                    // browse layer (works/editions) via merge-on-write — the
                    // endless feed's source of truth. Idempotent: the edition
                    // id is deterministic, so re-hydration never duplicates.
                    // The per-source policy rides along (stream-only flags),
                    // and playback already routes Referer/UA via headersFor.
                    var written: WorkWriteResult? = null
                    writeBatchRunner {
                        written = writeWorkEdition(
                            sourceId = sourceId,
                            title = detail.title,
                            author = detail.author,
                            narrator = detail.narrator,
                            sourceUrl = book.url,
                            streamOnly = streamOnlyFor(sourceId),
                            coverImageUrl = detail.coverImageUrl,
                            durationSeconds = detail.totalDurationSeconds,
                            seriesTitle = detail.series?.name,
                            seriesIndex = detail.series?.position,
                            description = detail.description.ifBlank { book.description },
                            genreTexts = detail.genres.ifEmpty { listOf(book.genre) }
                        )
                    }
                    // Count honestly: a Work that already existed is a merge
                    // (the new source was attached to the mirror card).
                    if (written?.workCreated == true) imported++ else merged++
                } catch (e: Exception) {
                    failed++
                }
            }
            HydrationResult(sourceId, found = catalog.size, imported = imported, merged = merged, failed = failed)
        }

    /**
     * Outcome of a [hydrateWebSourceCatalog] run: how many books the crawl
     * found, how many became NEW Works in the catalogue mirror, how many
     * merged into existing Works (same merge key — the new source was
     * attached, no duplicate), and how many failed to fetch/parse. Counts are
     * mirror rows only — hydration never writes the personal library
     * (ADR-0063). The UI surfaces these counts so the debug tool reports,
     * never silently no-ops.
     */
    data class HydrationResult(
        val sourceId: String,
        val found: Int,
        val imported: Int,
        val merged: Int = 0,
        val failed: Int,
        val pages: Int = 0
    )

    // ---------------------------------------------------------------------
    // Chapter materialisation (ADR-0002 #139): a catalogue-only Work's
    // chapters live on its source page and are materialised on demand.
    // A raw DAO read historically returned zero chapters for any book whose
    // page had never been opened/played (183 of 214 books on-device), and
    // callers that relied on it — the Download button — silently did nothing.
    // ---------------------------------------------------------------------

    /**
     * One logical chapter paired with the physical track of the book's
     * selected Source (ADR-0007). Chapter → track is 1:1 by index; a null
     * track means this source cannot play that chapter (a topology mismatch)
     * — the player surfaces the absence instead of fabricating audio.
     */
    data class PlayableChapter(
        val chapter: ChapterEntity,
        val track: SourceTrackEntity?,
        /** Source identity used for Referer/cookie policy at playback time. */
        val sourceId: String? = null,
        val sourceUrl: String? = null
    ) {
        // Selection context is not part of the chapter/track value's equality.
        internal var contentAssessmentIdentity: Pair<String, String>? = null
    }

    private fun confirmedMismatch(sourceId: String, editionId: String?): Boolean {
        if (sourceId == "local" || editionId == null) return false
        val assessment = contentAssessments.get(sourceId, editionId) ?: return false
        return assessment.sourceId == sourceId && assessment.editionId == editionId && assessment.confirmedMismatch
    }

    private fun contentAssessmentIdentity(source: SourceEntity, editionId: String?): Pair<String, String>? {
        if (source.type == "local" || editionId == null) return null
        // Primary Sources use the type key; additional physical copies stay separate.
        val key = if (source.id == "${source.type}-$editionId") source.type else source.id
        return key to editionId
    }

    private fun confirmedMismatch(source: SourceEntity, editionId: String?): Boolean =
        contentAssessmentIdentity(source, editionId)?.let { (key, edition) ->
            confirmedMismatch(key, edition)
        } ?: false

    /** Recheck the selected Source × Edition without another snapshot or request. */
    fun isDownloadContentAllowed(playable: PlayableChapter): Boolean =
        playable.contentAssessmentIdentity?.let { (key, edition) ->
            !confirmedMismatch(key, edition)
        } ?: true

    /** Local alternatives already bound to this Edition; no probing or re-import. */
    suspend fun storedEditionSources(bookId: String): List<List<PlayableChapter>> {
        val snapshot = dao.getChapterPlaybackSnapshot(bookId)
        val edition = snapshot.edition ?: return emptyList()
        val chapters = snapshot.editionChapters
        if (chapters.isEmpty()) return emptyList()
        return snapshot.sources.filter { it.editionId == edition.id }
            .filter { it.type !in refusedAudioSources() && !confirmedMismatch(it, edition.id) }
            .map { source ->
                val tracks = audioTracks(snapshot.tracks.filter { it.sourceId == source.id }).associateBy { it.trackIndex }
                chapters.map { chapter ->
                    PlayableChapter(chapter, tracks[chapter.chapterIndex], source.type, source.url).also {
                        it.contentAssessmentIdentity = contentAssessmentIdentity(source, edition.id)
                    }
                }
            }
    }

    /** #455 — persist only the Edition-level terminal verdict from a card action. */
    suspend fun recordBookAvailability(
        book: AudiobookEntity,
        available: Boolean,
        observedAtMillis: Long = System.currentTimeMillis()
    ) {
        val edition = dao.getEditionForWork(book.id) ?: return
        val domainWorkId = book.workId?.takeIf(String::isNotBlank) ?: book.id
        val ttlSeconds = if (available) {
            CatalogAvailabilityPolicy.POSITIVE_TTL_MS / 1_000L
        } else {
            CatalogAvailabilityPolicy.NEGATIVE_TTL_MS / 1_000L
        }
        facetWriter.apply(
            listOf(
                LocalFacetDelta(
                    work = WorkFacetDelta(
                        workId = domainWorkId,
                        updatedAt = observedAtMillis
                    ),
                    editions = listOf(
                        EditionFacetDelta(
                            editionId = edition.id,
                            workId = domainWorkId,
                            availabilityAvailable = available,
                            availabilityObservedAtMillis = observedAtMillis,
                            availabilityTtlSeconds = ttlSeconds,
                            updatedAt = observedAtMillis
                        )
                    )
                )
            )
        )
    }

    /**
     * Returns a book's chapters PAIRED with the best available Source. A
     * chapter-less 4read catalogue row does not trigger an implicit browser or
     * direct fetch; the listener must explicitly refresh the page in WebView.
     * This is the seam Offline Downloads and the playback stack route through
     * — never a raw Room read alone.
     */
    suspend fun getPlayableChapters(
        bookId: String,
        preferredSourceType: String? = null,
        preferredSourceUrl: String? = null,
        applyLocalLock: Boolean = true
    ): List<PlayableChapter> {
        lihtarRepair.repair(bookId)
        var chapters = dao.getChaptersListForBook(bookId)
        val book = dao.getAudiobookById(bookId)
        val sourceUrl = book?.sourceUrl ?: ""

        // Only fall back to the live 4read page when the book has NO chapters
        // at all. Previously the condition was `chapters.isEmpty() || any
        // contains archive.org` which treated the intentionally-seeded
        // LibriVox/archive.org chapters as placeholders and re-inserted the
        // live page's chapters on EVERY play/refresh -- observed on-device as
        // 54 chapter rows for one 6-chapter seed book, scrambled order, and
        // the player picking up reasd.org streams instead of the seeded ones.
        // The empty-chapter warning below must name the fallback only when the
        // book's OWN source fallback actually ran; a mirror work (e.g.
        // LibriVox) has no chapters yet for its own reasons — the mirror is
        // not an import.
        var attemptedOwnSourceFallback = false
        // #814 — матеріалізація з ВЛАСНОГО джерела книги, а не лише з 4read.
        //
        // Ця гілка — той самий «метод 4read», про який просив користувач:
        // коли в книжки немає розділів, взяти сторінку джерела й зберегти
        // розділи. Раніше умова була прив'язана до `sourceUrl.contains(
        // "4read.org")` і до `fourReadAdapter`, тож після вилучення 4read
        // книжки БЕЗ розділів не мали жодного шляху матеріалізації: вони
        // грали з каталогу, але тривалість ніде не зберігалась — звідси
        // неправильний час у плеєрі («Прохожалий»: файл 840 с, у базі 0).
        //
        // Запобіжники збережено: BROWSER-джерело не фетчимо, а відмовлене
        // джерело (ADR-0037) не фетчимо й тут — для 4read гілка лишається
        // мертвою, як і була.
        val bookSourceId = sourceIdForUrl(sourceUrl)
        val bookAdapter = sourceAdapters.firstOrNull { it.sourceId == bookSourceId }
        if (chapters.isEmpty() && sourceUrl.isNotBlank() && bookAdapter != null &&
            SourceAccessPolicy.modeFor(bookSourceId) != com.slukhayka.audiobooks.data.source.SourceAccessMode.BROWSER &&
            // ADR-0037: a refused source's page is never fetched for audio
            // materialization either — the refusal covers the fallback too.
            bookSourceId !in refusedAudioSources() &&
            !confirmedMismatch(bookSourceId, dao.getEditionForWork(bookId)?.id)
        ) {
            attemptedOwnSourceFallback = true
            // Spec-14 T5: the adapter owns the page parse; the catalog only
            // persists what the seam's SourceBookDetail carries.
            val detail = bookAdapter.fetchBookPage(sourceUrl)
            if (detail.chapters.isNotEmpty()) {
                // ADR-0004 + ADR-0007: materialization (one id format, one
                // title fallback, duration conventions; Edition chapters +
                // Source tracks) and the Source's provenance come from the
                // shared write module. The stored type is the page's OWN
                // adapter id — the fallback used to hard-code «4read» for any
                // allowed Direct Source, so a foreign page's tracks stopped
                // pairing under the wrong provenance.
                val edition = dao.getEditionForWork(bookId)
                // Spec-45 (#405) — the fallback-created Edition claims the
                // page's content language, and the id formula agrees with the
                // import write path so lookups match stored rows.
                val editionId = edition?.id
                    ?: EditionId.forBook(book?.mergeKey ?: "", bookId, book?.narrator ?: "", detail.language)
                val written = editionSourceWriter.writeResolvedPage(
                    bookId = bookId,
                    bookTitle = book?.title ?: bookSourceId,
                    sourceId = bookAdapter.sourceId,
                    pageUrl = sourceUrl,
                    detail = detail,
                    existingEdition = edition,
                    draftEdition = EditionEntity(
                        id = editionId,
                        workId = bookId,
                        narrator = book?.narrator ?: "",
                        language = detail.language,
                        totalChapters = detail.chapters.size,
                        totalDurationSeconds = detail.totalDurationSeconds ?: 0L
                    )
                )
                if (edition == null) {
                    // R1 (#508): the fallback-created Edition's facet projection
                    // lands through the same shared seam — the feed's language
                    // dimension sees a page-materialized rendition too.
                    facetWriter.applyEditionFacet(
                        editionId = editionId,
                        domainWorkId = book?.workId?.takeIf { it.isNotBlank() } ?: bookId,
                        narrator = book?.narrator ?: "",
                        language = detail.language,
                        chapterCount = written.chapters.size
                    )
                } else if (edition.language.isBlank() && detail.language.isNotBlank()) {
                    // R1 (#508): the Edition row predates the language claim —
                    // the page's per-book claim back-fills it through the same
                    // delta shape the shared sync lane materializes (the id
                    // stays the stored one; a re-import never relabels).
                    facetWriter.applyEditionFacet(
                        editionId = edition.id,
                        domainWorkId = book?.workId?.takeIf { it.isNotBlank() } ?: bookId,
                        narrator = edition.narrator,
                        language = detail.language,
                        chapterCount = written.chapters.size
                    )
                }
                // Back-fill the real chapter count, the site's own total
                // duration ("Триває:"), and the real author/narrator/genre/
                // rating/series now that we've fetched the book page — the
                // catalogue seed only ever had placeholders. All claim
                // normalization goes through the one module (ADR-0004).
                val knownDuration = MetadataAssertions.durationDelta(
                    book?.totalDurationSeconds ?: 0L,
                    detail.totalDurationSeconds
                )
                dao.updateBookStats(bookId, written.chapters.size, knownDuration)
                val author = MetadataAssertions.normalizeClaimedText(detail.author)
                val narrator = MetadataAssertions.normalizeClaimedText(detail.narrator)
                val genres = detail.genres.joinToString(" · ").ifBlank { null }
                val rating = detail.rating?.toFloat()
                val seriesTitle = detail.series?.name
                val seriesIndex = detail.series?.position
                val seriesUrl = detail.series?.url
                if (author != null || narrator != null || genres != null || rating != null) {
                    dao.updateBookMetadata(
                        bookId,
                        author = author,
                        narrator = narrator,
                        genre = genres,
                        rating = rating
                    )
                }
                // ADR-0009: series belongs to the Work — applied only when the
                // page claims the series URL (the membership signal), so an
                // absent claim never clears the stored series.
                if (seriesUrl != null) {
                    dao.updateSeriesFields(bookId, seriesTitle, seriesUrl, seriesIndex)
                }
                // Cover via a targeted UPDATE, not a REPLACE insert: the row
                // carries freshly back-filled metadata above, and a full-row
                // re-insert with the stale seed entity would clobber it back
                // to the placeholders ("4read.org" etc.). Only a non-blank
                // claim ever updates the cover (ADR-0004).
                MetadataAssertions.coverDelta(detail.coverImageUrl)?.let { cover ->
                    dao.updateCoverImageUrl(bookId, cover)
                }
                chapters = written.chapters
            }
        }

        // Phase 2.5 hotfix (CR-002 / SF-003 / SF-005 / SF-006): when the page
        // fetch returns no streams the previous code synthesised N chapters
        // pointing at unrelated archive.org MP3s (time_machine /
        // war_of_the_worlds) so that the chapter list was always populated.
        // Users heard 19th-century sci-fi while the UI showed their selected
        // book. We refuse to fabricate audio and surface an empty chapter list
        // — the player / UI sees the absence and shows a "no chapters
        // available" message instead.
        if (chapters.isEmpty() && attemptedOwnSourceFallback) {
            Log.w(
                "SourceCatalog",
                "No chapters for bookId=$bookId and the source page returned none; " +
                    "refusing to fabricate placeholder audio."
            )
        }

        // Pair each logical chapter with the best available Source according to
        // the static capability order. A local file wins when it really exists;
        // otherwise direct HTTP sources win, then legacy/unknown, and browser
        // sources are last. Browser-backed tracks are still usable after the
        // listener explicitly imported the page in WebView; the browser is not
        // opened as a side effect here.
        val snapshot = dao.getChapterPlaybackSnapshot(bookId)
        chapters = snapshot.chapters
        val editionId = snapshot.edition?.id
        val sources = snapshot.sources.filter { it.bookId == bookId }.filter { source ->
            // ADR-0037: audio of a refused source never pairs — its streams
            // and its downloads vanish from this Edition. The local
            // pseudo-source ("local", the listener's own files) is exempt
            // by the refusal store's normalization and stays playable.
            (editionId == null || source.editionId == null || source.editionId == editionId) &&
                source.type !in refusedAudioSources() &&
                !confirmedMismatch(source, editionId ?: source.editionId)
        }
        val tracksBySource = sources.associateWith { source -> audioTracks(snapshot.tracks.filter { it.sourceId == source.id }) }
        val orderedSources = SourceAccessPolicy.order(
            sources.map { source ->
                val tracks = tracksBySource[source].orEmpty()
                SourceAccessCandidate(
                    sourceId = source.type,
                    sourceName = sourceDisplayName(source.type),
                    url = source.url,
                    localAvailable = tracks.any { track ->
                        // #472: the ONE local-address verdict (#471, ADR-0061)
                        // — the same [SmartRetryPolicy.localAddressReady]
                        // buildMediaItem and the heal gate apply, so source
                        // ordering can never disagree with what the engine
                        // would actually play.
                        track.isDownloaded &&
                            SmartRetryPolicy.localAddressReady(track.localFilePath, track.url)
                    }
                )
            }
        )
        val orderedEntities = orderedSources
            .mapNotNull { candidate ->
                sources.firstOrNull { it.type == candidate.sourceId && it.url == candidate.url }
            }
        // A catalogue action has already selected this Source inside the
        // Edition. Keep that explicit choice ahead of the static policy for
        // this one playback attempt; ordinary playback still uses policy
        // order because both preferences are null.
        val preferred = orderedEntities.firstOrNull { source ->
            source.type == preferredSourceType && source.url == preferredSourceUrl
        }
        val playbackOrder = listOfNotNull(preferred) + orderedEntities.filterNot { it == preferred }
        // #472 (spec #462, Implementation Decision 9) — часткове завантаження.
        // When ANY source of the book carries a real local file (the ONE #471
        // threshold), the book plays from LOCAL: the downloaded chapters pair
        // with their local tracks and the REST are honestly unavailable
        // (per-chapter `track = null`) — never a silent switch to the remote
        // source, which may be dead (regression: «офлайн-скачана книга з
        // частковим покриттям розділів усе одно грає скачані розділи»).
        // Books with NO local files keep the full-remote selection below,
        // unchanged. An explicitly preferred Source (the listener's own pick)
        // still wins over the lock. The DOWNLOAD queue opts out
        // (applyLocalLock = false): it is the explicit listener action that
        // must still SEE the remote chapters — the browser-refresh resume
        // after a successful recovery would otherwise find nothing to
        // download once one chapter is already on disk.
        val localReadySource = if (applyLocalLock && preferred == null) {
            playbackOrder.firstOrNull { source ->
                tracksBySource[source].orEmpty().any { track ->
                    SmartRetryPolicy.localAddressReady(track.localFilePath, track.url)
                }
            }
        } else {
            null
        }
        val selectedSource = localReadySource
            ?: playbackOrder
                .firstOrNull { source ->
                    val tracks = tracksBySource[source].orEmpty()
                    tracks.count { it.trackIndex in chapters.indices } == chapters.size
                }
            ?: playbackOrder
                .firstOrNull { tracksBySource[it].orEmpty().isNotEmpty() }
            ?: sources.firstOrNull()
        // #505 (parent #397 — revises #472): a partially downloaded Edition
        // plays BOTH sides. Chapters with a real local copy pair with their
        // local track; chapters without one stream from a remote track of the
        // SAME locked source (its own http URL — the presence of local files
        // must not block streaming). Only a chapter with no http track
        // anywhere in this Edition stays honestly unavailable (track = null),
        // never an empty URI to the engine, never another narration or
        // source. The DOWNLOAD queue still opts out (applyLocalLock = false).
        val lockedTracks = localReadySource?.let { tracksBySource[it].orEmpty() }.orEmpty()
        val fallbackTracks = playbackOrder.flatMap { source ->
            tracksBySource[source].orEmpty().map { source to it }
        }
        fun resolveTrack(index: Int): Pair<SourceEntity?, SourceTrackEntity?> {
            lockedTracks.firstOrNull {
                it.trackIndex == index && SmartRetryPolicy.localAddressReady(it.localFilePath, it.url)
            }?.let { return localReadySource to it }
            lockedTracks.firstOrNull { it.trackIndex == index && it.url?.startsWith("http") == true }
                ?.let { return localReadySource to it }
            fallbackTracks.firstOrNull { (_, track) -> track.trackIndex == index && track.url?.startsWith("http") == true }
                ?.let { return it }
            return null to null
        }
        return chapters.mapIndexed { index, chapter ->
            val (owner, track) = if (localReadySource != null) {
                resolveTrack(index)
            } else {
                val t = selectedSource?.let { tracksBySource[it].orEmpty() }
                    ?.firstOrNull { it.trackIndex == index }
                selectedSource to t
            }
            PlayableChapter(
                chapter = chapter,
                track = track,
                sourceId = owner?.type ?: selectedSource?.type,
                sourceUrl = owner?.url ?: selectedSource?.url
            ).also { playable ->
                (owner ?: selectedSource)?.let { source ->
                    playable.contentAssessmentIdentity =
                        contentAssessmentIdentity(source, editionId ?: source.editionId)
                }
            }
        }
    }

    /**
     * The chapters of a book (logical list only) — the display read. The
     * playback/download paths use [getPlayableChapters] instead.
     */
    suspend fun getChaptersList(bookId: String): List<ChapterEntity> =
        getPlayableChapters(bookId).map { it.chapter }

    /**
     * The book's PRIMARY source row: the one matching its sourceUrl (a
     * "local" source when the URL is blank — local imports), falling back to
     * the first source when no type matches.
     *
     * #429: uses [SourceSelectionCoordinator] to pick the best available
     * source with proper priority (LOCAL → DIRECT → UNKNOWN → BROWSER).
     */
    private suspend fun primarySourceOf(bookId: String, book: com.slukhayka.audiobooks.data.db.BookRow?): SourceEntity? {
        // ADR-0037: a refused source is never the primary source — not via
        // the selection coordinator and not via the last-resort fallback
        // below (an empty filtered pool returns null honestly).
        val sources = dao.getSourcesForBookSync(bookId).filter { it.type !in refusedAudioSources() }
        if (sources.isEmpty()) return null

        val candidates = sources.map { source ->
            val adapter = sourceAdapters.firstOrNull { it.sourceId == source.type }
            val category = SourceSelectionCoordinator.SourceCategory.of(
                source,
                sessionBound = adapter?.sessionBound ?: false
            )
            SourceSelectionCoordinator.SourceCandidate(source, category)
        }

        val result = SourceSelectionCoordinator.select(
            operation = SourceSelectionCoordinator.OperationKind.PLAYBACK,
            candidates = candidates,
            probe = SourceSelectionCoordinator.SourceProbe { source, _ ->
                if (source.type == "local") {
                    SourceSelectionCoordinator.ProbeResult.Success
                } else {
                    // #516 — availability rides the SHARED transport (app DNS /
                    // DoH / privacy route / per-source Referer), not a raw
                    // HttpURLConnection on the system resolver. Browser cookies
                    // stay out of availability probes, exactly as before.
                    val headers = headersFor(source.type, source.url)
                    val reachable = probeFetcher.isReachable(source.url, headers)
                    if (reachable) {
                        SourceSelectionCoordinator.ProbeResult.Success
                    } else {
                        SourceSelectionCoordinator.ProbeResult.Failure
                    }
                }
            }
        )

        return when (result) {
            is SourceSelectionCoordinator.SelectionResult.Selected -> result.candidate.source
            is SourceSelectionCoordinator.SelectionResult.BrowserRequired,
            is SourceSelectionCoordinator.SelectionResult.Unavailable -> {
                val sourceUrl = book?.sourceUrl.orEmpty()
                val sourceId = if (sourceUrl.isBlank()) "local" else sourceIdForUrl(sourceUrl)
                sources.firstOrNull { it.type == sourceId } ?: sources.first()
            }
        }
    }

    // ---------------------------------------------------------------------
    // Persisted catalogue: Works + Editions, merge-on-write (spec-23 T1).
    // The browse layer is distinct from the listening/library `audiobooks`
    // row: a Work is one book identity (normalized MergeKey), an Edition is
    // one source carrying it. Any catalogue write merges here — writing the
    // same book from two sources yields one Work with two Editions, and
    // re-hydration never duplicates. Dedup is on the WRITE path, not at read
    // time: the ephemeral read-time union (refreshUnifiedCatalog) is
    // superseded by this persisted layer for the T4 endless feed.
    // ---------------------------------------------------------------------

    /** Deterministic, stable-per-URL id fragment (hex of String.hashCode — specified, cross-process stable). */
    private fun stableIdOf(url: String): String = Integer.toHexString(url.hashCode())

    /**
     * Outcome of one merge-on-write: the Work (existing or fresh), whether the
     * Work row itself was created, and whether a NEW Edition was attached.
     * Hydration uses these flags to report honest per-run counts (works added
     * vs editions merged) instead of guessing at read time.
     */
    data class WorkWriteResult(
        val work: WorkEntity,
        val workCreated: Boolean,
        val editionCreated: Boolean
    )

    /**
     * Merge-on-write: normalizes the identity via the validated [MergeKey]
     * (title+author+narrator), finds the Work by its merge key, and either
     * creates the Work + its first Edition or attaches a new Edition to the
     * existing Work. Idempotent: the Edition id is deterministic
     * (`<workId>|<sourceId>|<url-hash>`), so re-writing the same source row
     * REPLACE-no-ops instead of duplicating. Unmergeable rows (blank key —
     * no identity to merge on) get their own Work with a stable per-source
     * id; they never merge, by definition.
     */
    suspend fun writeWorkEdition(
        sourceId: String,
        title: String,
        author: String,
        narrator: String,
        sourceUrl: String,
        streamOnly: Boolean = false,
        coverImageUrl: String? = null,
        durationSeconds: Long? = null,
        seriesTitle: String? = null,
        seriesIndex: Int? = null,
        genreTexts: List<String>? = null,
        // Spec-45 (#405) R1 (#508): the catalogue write's Edition language —
        // the source's declared catalogue language (4read → uk) when the
        // crawl row has no per-book claim; blank = catalogue-only row with no
        // Edition yet (a book page fetch materializes it later).
        language: String = "",
        description: String = "",
        snapshotMissingIds: Set<String>? = null
    ): WorkWriteResult {
        val fromSnapshot = snapshotMissingIds != null
        // ADR-0010: the Work key is bibliographic (title|author) — the
        // narrator is a rendition (Edition) property, never part of the Work.
        val mergeKey = MergeKey.catalogKeyFor(title, author, seriesTitle)
        val existing = if (mergeKey.isNotBlank()) dao.findWorkByMergeKey(mergeKey) else null
        val work = existing ?: if (mergeKey.isNotBlank()) {
            WorkEntity(
                id = mergeKey,
                mergeKey = mergeKey,
                // Spec-24 T1: the Work row stores the scrubbed title — the
                // merge key keeps the RAW claim so stored identities never
                // churn under the SEO-suffix scrub.
                title = MetadataAssertions.normalizeTitle(title, author),
                // #964 follow-up: the Work row's author is what the author
                // facet identity derives from, so it goes through the ONE
                // claim-normalization seam too — a raw claim keeps its source
                // entity otherwise (and a second author facet is born).
                author = MetadataAssertions.normalizeClaimedText(author).orEmpty(),
                seriesTitle = seriesTitle,
                seriesIndex = seriesIndex,
                coverImageUrl = coverImageUrl,
                addedAt = System.currentTimeMillis()
            )
        } else {
            val id = "w-$sourceId-${stableIdOf(sourceUrl)}"
            WorkEntity(
                id = id,
                mergeKey = "",
                title = MetadataAssertions.normalizeTitle(title, author),
                author = MetadataAssertions.normalizeClaimedText(author).orEmpty(),
                seriesTitle = seriesTitle,
                seriesIndex = seriesIndex,
                coverImageUrl = coverImageUrl,
                addedAt = System.currentTimeMillis()
            )
        }
        val workSourceId = "${work.id}|$sourceId|${stableIdOf(sourceUrl)}"
        // Every persisted Work immediately participates in the canonical
        // cross-Source author index. This is idempotent and entirely local.
        authorIndex.indexWorks(listOf(work), sourceId)
        val previousSource = dao.getWorkSourceById(workSourceId)?.takeIf {
            it.workId == work.id && it.sourceId == sourceId && it.sourceUrl == sourceUrl
        }
        // A bulk snapshot can fill gaps, but its thumbnail and listing time
        // cannot replace details already known for this exact carrier.
        val known = previousSource.takeIf { fromSnapshot }
        val workSource = WorkSourceEntity(
            id = workSourceId,
            catalogDescription = MetadataAssertions.pickBestBlurb(listOf(description.take(8000)))
                ?.take(4000) ?: previousSource?.catalogDescription,
            workId = work.id,
            sourceId = sourceId,
            sourceUrl = sourceUrl,
            streamOnly = streamOnly,
            coverImageUrl = known?.coverImageUrl?.takeIf { it.isNotBlank() } ?: coverImageUrl,
            durationSeconds = known?.durationSeconds?.takeIf { it > 0 } ?: durationSeconds,
            addedAt = known?.addedAt ?: System.currentTimeMillis()
        )
        // #388 — use safe/transactional upsert. If the Work was just
        // created, both rows are written atomically; if it already
        // existed, a missing parent (race/tombstone) degrades gracefully.
        if (existing == null) {
            // A repeated key or a volume created earlier in this batch already
            // has a parent. Never reuse the initial absence for an existing Work.
            val absent = snapshotMissingIds?.contains(work.id) == true && dao.getWorkById(work.id) == null
            if (absent) dao.upsertUnindexedSnapshotWork(work, workSource)
            else dao.upsertWorkWithSource(work, workSource)
        } else {
            val stored = dao.safeUpsertWorkSource(workSource)
            check(stored || !fromSnapshot) { "Snapshot source not stored" }
        }
        dao.reconcileCatalogVolume(work, sourceId, sourceUrl)
        if (genreTexts != null) {
            val facetObservedAt = System.currentTimeMillis()
            facetWriter.apply(
                listOf(
                    LocalFacetDelta(
                        WorkFacetDelta(
                            workId = work.id,
                            genres = genreTexts.map { raw ->
                                GenreFacetAssertion(raw, sourceId, facetObservedAt)
                            },
                            genreSourceReplacements = if (genreTexts.isEmpty()) {
                                listOf(GenreSourceFacetReplacement(sourceId, facetObservedAt, emptyList()))
                            } else {
                                emptyList()
                            },
                            updatedAt = facetObservedAt
                        )
                    )
                )
            )
        }
        // R1 (#508): a catalogue write that KNOWS its rendition language
        // lands the Edition row (narrator unknown at catalogue depth) and its
        // facet projection through the shared seam, so the Work participates
        // in the feed's language dimension from the moment it is written.
        if (language.isNotBlank()) {
            val proven = dao.getWorkSourceById(workSourceId)?.takeIf {
                it.workId == work.id && it.sourceId == sourceId && it.sourceUrl == sourceUrl
            }?.editionId?.let { dao.getEditionForDomainWork(it, work.id) }
            val editionId = proven?.takeIf {
                (narrator.isBlank() || it.narrator == narrator) && it.language == language
            }?.id ?: EditionId.forBook(mergeKey, work.id, narrator, language)
            if (proven?.id != editionId && dao.getEditionById(editionId) == null) {
                dao.insertEdition(
                    EditionEntity(
                        id = editionId,
                        workId = work.id,
                        narrator = narrator,
                        language = language,
                        totalChapters = 0,
                        totalDurationSeconds = workSource.durationSeconds ?: 0L
                    )
                )
            }
            dao.linkWorkSourceEdition(work.id, sourceId, sourceUrl, editionId)
            val observedAt = System.currentTimeMillis()
            facetWriter.apply(listOf(LocalFacetDelta(
                work = WorkFacetDelta(workId = work.id, updatedAt = observedAt),
                editions = listOf(com.slukhayka.audiobooks.data.facets.EditionFacetDelta(
                    editionId = editionId, workId = work.id,
                    narratorId = narrator.takeIf { it.isNotBlank() && it.length <= 80 },
                    language = language.takeIf { it.length <= 24 },
                    durationSeconds = workSource.durationSeconds?.takeIf { it > 0 },
                    updatedAt = observedAt
                ))
            )))
        }
        return WorkWriteResult(work = work, workCreated = existing == null, editionCreated = previousSource == null)
    }

    /**
     * #522 — mirrors ONE accepted collective card into the local
     * Work/Edition/Source rows through the SAME merge-on-write seam every
     * catalogue write uses, so a card observed on another install surfaces on
     * «Огляд» without a source request and re-applying it is a no-op. An
     * out-of-bounds card is rejected whole (null): a malformed contribution is
     * never materialized as a half-fact.
     */
    suspend fun applyCollectiveCard(
        card: com.slukhayka.audiobooks.data.collective.CollectiveCardPublication
    ): WorkWriteResult? {
        if (!com.slukhayka.audiobooks.data.collective.CollectiveCardLimits.isPublishable(card)) return null
        return writeWorkEdition(
            sourceId = card.sourceId,
            title = card.title,
            author = card.author,
            narrator = card.narrator,
            sourceUrl = card.sourceUrl,
            // #529 — the source's OWN download policy, never a silent default:
            // with `streamOnly = false` a stream-only source (lihtar) was
            // persisted as downloadable, and the UI offered a download the
            // source forbids.
            streamOnly = streamOnlyFor(card.sourceId),
            coverImageUrl = card.coverUrl,
            durationSeconds = card.durationSeconds,
            seriesTitle = card.seriesTitle,
            seriesIndex = card.seriesIndex,
            language = card.language
        )
    }

    // Checkpoint only committed batches. Replaying a batch after process death is safe.
    internal suspend fun importSnapshot(
        rows: Sequence<String>, start: Int, checkpoint: (Int) -> Unit
    ) {
        var offset = start
        for (batch in rows.drop(start).chunked(100)) {
            val books = batch.map { CatalogSnapshot.book(it) }
            persistEnumerated(books, fromSnapshot = true)
            offset += batch.size
            checkpoint(offset)
            kotlinx.coroutines.yield()
        }
    }

    /**
     * ADR-0041 (#731) — the Catalog Mirror write-through: every enumerated
     * card that carries a Work identity (title, author, url) lands in the
     * local works/editions layer through the same merge-on-write door as
     * hydration. Tombstoned Works are never resurrected (ADR-0005); cards
     * without an identity are skipped instead of materializing a synthetic
     * blank-key Work that could never merge; a repeated enumeration is a
     * no-op write. The pass rides one [writeBatchRunner] transaction so the
     * endless feed is invalidated once, not per row; best-effort — a failing
     * card never aborts the refresh or the published list, and an empty
     * enumeration writes nothing.
     */
    private suspend fun persistEnumerated(books: List<SourceBook>, fromSnapshot: Boolean = false) {
        // A scam source never enters the Catalog Mirror: its audio is not the
        // book, and the mirror feeds every discovery surface.
        val mergeable = books.filter {
            !SourceRegistry.isScam(it.sourceId) &&
                it.title.isNotBlank() && it.author.isNotBlank() && it.url.isNotBlank()
        }
        if (mergeable.isEmpty()) return
        try {
            writeBatchRunner {
                var missingIds: Set<String>? = null
                for (book in mergeable) {
                    try {
                        val mergeKey = MergeKey.catalogKeyFor(book.title, book.author, book.seriesTitle)
                        if (mergeKey.isBlank()) continue
                        val existing = dao.findWorkByMergeKey(mergeKey)
                        if (dao.isBookTombstoned(existing?.id ?: mergeKey)) continue
                        // Wait for the first new Work so a replay needs no extra scan.
                        // A stale FTS row can outlive its Work. Check exact IDs once,
                        // inside the transaction that also writes this batch.
                        if (fromSnapshot && transactionalBatches && existing == null && missingIds == null) {
                            val ids = mergeable.mapTo(mutableSetOf()) {
                                MergeKey.catalogKeyFor(it.title, it.author, it.seriesTitle)
                            }
                            missingIds = ids - dao.workSearchDocuments(ids.toList()).map { it.workId }.toSet()
                        }
                        writeWorkEdition(
                            sourceId = book.sourceId,
                            title = book.title,
                            author = book.author,
                            narrator = book.narrator,
                            sourceUrl = book.url,
                            streamOnly = streamOnlyFor(book.sourceId),
                            coverImageUrl = book.coverImageUrl,
                            durationSeconds = book.totalDurationSeconds.takeIf { it > 0 },
                            seriesTitle = book.seriesTitle,
                            seriesIndex = book.seriesIndex,
                            genreTexts = book.genre.trim().takeIf { it.isNotBlank() }
                                ?.let { listOf(it) },
                            language = book.language,
                            description = book.description,
                            snapshotMissingIds = if (fromSnapshot) missingIds.orEmpty() else null
                        )
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        if (fromSnapshot) throw failure
                        Log.w("SourceCatalog", "catalog mirror write skipped", failure)
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (fromSnapshot) throw failure
            Log.w("SourceCatalog", "catalog mirror pass skipped", failure)
        }
    }

    // Spec-37 depth budget: a polite crawl deepens the catalogue across daily
    // runs instead of walking every listing page in one go.
    private val maxPagesPerListing = 5
    private val maxPagesPerRun = 40

    /**
     * Spec-23 T2 — hydrates 4read's full catalogue into the persisted
     * Works/Editions layer: the homepage (Новинки + Популярне posters), every
     * genre/category from the sidebar nav, and the homepage's series pages.
     * Every row lands merge-on-write ([writeWorkEdition]) with the source's
     * real policy (4read is downloadable — streamOnly = false), so added
     * Works are playable/downloadable and re-runs never duplicate. Best-effort
     * per page: a failing page counts as failed, never aborts the crawl.
     * The run reports honest counts — new Works (imported) vs writes into
     * already-known Works (merged) vs failed pages.
     *
     * Spec-37: category and series listings are PAGINATED on 4read (DLE
     * `/page/N/` blocks), so each listing is now followed page by page under
     * a double budget — at most [maxPagesPerListing] pages per listing
     * and [maxPagesPerRun] pages per run. A daily run therefore deepens
     * the catalogue gradually instead of hammering the source in one go;
     * merge-on-write keeps every run idempotent.
     */
    suspend fun hydrateFourReadCatalog(): HydrationResult = withContext(Dispatchers.IO) {
        val sourceId = SourceIds.FOUR_READ
        // A scam source is never crawled: this legacy door would only write
        // its 52-second artifact into the mirror and the library.
        if (SourceRegistry.isScam(sourceId)) {
            return@withContext HydrationResult(sourceId, found = 0, imported = 0, merged = 0, failed = 0)
        }
        val homepage = try {
            fourReadFetcher.getText("https://4read.org/")
        } catch (e: Exception) {
            ""
        }
        if (homepage.isBlank()) {
            return@withContext HydrationResult(sourceId, found = 0, imported = 0, merged = 0, failed = 0)
        }

        // Category pages to crawl: the sidebar genre nav (plus the series
        // pages advertised on the homepage) — the enumeration surface beyond
        // the single default page.
        val categoryUrls = mutableListOf<String>()
        val homepageBooks = mutableListOf<CatalogBook>()
        try {
            homepageBooks += CatalogParser.parseHomepage(homepage)
                .flatMap { section -> section.books }
            categoryUrls += CatalogParser.parseGenreNav(homepage).map { it.url }
            categoryUrls += CatalogParser.parseHomepage(homepage)
                .flatMap { it.series }
                .mapNotNull { it.url }
        } catch (e: Exception) {
            // Unparseable homepage degrades to an empty crawl.
        }

        var found = 0
        var imported = 0
        var merged = 0
        var failed = 0
        var pages = 0
        val seen = mutableSetOf<String>()

        suspend fun write(book: CatalogBook) {
            if (!seen.add(book.url)) return
            found++
            try {
                val result = writeWorkEdition(
                    sourceId = sourceId,
                    title = book.title,
                    author = book.author,
                    narrator = "",
                    sourceUrl = book.url,
                    streamOnly = false,
                    coverImageUrl = book.coverImageUrl,
                    seriesTitle = book.seriesTitle,
                    seriesIndex = book.seriesIndex,
                    // R1 (#508): the crawl row claims no per-book language —
                    // the source's declared catalogue language applies.
                    language = sourceAdapters
                        .firstOrNull { it.sourceId == sourceId }
                        ?.contentLanguage.orEmpty()
                )
                if (result.workCreated) imported++ else merged++
            } catch (e: Exception) {
                failed++
            }
        }

        writeBatchRunner { homepageBooks.forEach { write(it) } }

        for (url in categoryUrls) {
            // Follow the listing's own pagination until a budget stops us:
            // the run-wide cap keeps one crawl polite to the source; the
            // per-listing cap keeps one huge genre from eating the budget.
            var currentUrl: String? = url
            val visitedUrls = mutableSetOf(url)
            while (currentUrl != null && pages < maxPagesPerRun) {
                val html = try {
                    fourReadFetcher.getText(currentUrl)
                } catch (e: Exception) {
                    ""
                }
                if (html.isBlank()) {
                    failed++
                    break
                }
                pages++
                val books = try {
                    CatalogParser.parseSeriesPage(html)
                } catch (e: Exception) {
                    emptyList()
                }
                if (books.isEmpty()) {
                    failed++
                    break
                }
                writeBatchRunner { books.forEach { write(it) } }
                currentUrl = CatalogParser.parseNextPageUrl(html)?.takeIf { next ->
                    visitedUrls.add(next) && visitedUrls.size <= maxPagesPerListing
                }
            }
            if (pages >= maxPagesPerRun) break
        }

        HydrationResult(sourceId, found = found, imported = imported, merged = merged, failed = failed, pages = pages)
    }

    // ---------------------------------------------------------------------
    // Endless merged feed (spec-23 T4): Paging 3 over the persisted Works/
    // Editions catalogue. One row per Work (dedup inherited from
    // merge-on-write, never re-implemented at read time), filtered by local
    // indexed facet relations so filters compose with paging. Sort is
    // either newest-first or by title — two thin DAO queries, no in-memory
    // sorting of paged slices.
    // ---------------------------------------------------------------------

    /** Endless feed, newest Works first. */
    fun pagedWorkFeedRecent(
        filter: WorkFacetFilter = WorkFacetFilter()
    ): PagingSource<Int, WorkFeedRow> =
        dao.pagedWorksFeedRecent(
            com.slukhayka.audiobooks.data.facets.GenreIdentity.queryIds(filter.genreIds), if (filter.genreIds.isEmpty()) 0 else 1,
            filter.durationBucketIds.toList(), if (filter.durationBucketIds.isEmpty()) 0 else 1,
            filter.authorIds.toList(), if (filter.authorIds.isEmpty()) 0 else 1,
            filter.languages.toList(), if (filter.languages.isEmpty()) 0 else 1,
            if (filter.sharedLibraryOnly) 1 else 0,
            if (filter.hideFinished) 1 else 0,
            filter.catalogLanguages.toList(), if (filter.catalogLanguages.isEmpty()) 0 else 1,
            if (filter.includeUnknown) 1 else 0,
            if (filter.playableNow) 1 else 0, feedNowMillis(),
            filter.narratorIds.toList(), if (filter.narratorIds.isEmpty()) 0 else 1,
            if (filter.unabridgedOnly) 1 else 0, if (filter.unplayedOnly) 1 else 0,
            filter.sourceIds.toList(), if (filter.sourceIds.isEmpty()) 0 else 1
        )

    /** Endless feed, sorted by title (stable tiebreak: newest first). */
    fun pagedWorkFeedByTitle(
        filter: WorkFacetFilter = WorkFacetFilter()
    ): PagingSource<Int, WorkFeedRow> =
        dao.pagedWorksFeedByTitle(
            com.slukhayka.audiobooks.data.facets.GenreIdentity.queryIds(filter.genreIds), if (filter.genreIds.isEmpty()) 0 else 1,
            filter.durationBucketIds.toList(), if (filter.durationBucketIds.isEmpty()) 0 else 1,
            filter.authorIds.toList(), if (filter.authorIds.isEmpty()) 0 else 1,
            filter.languages.toList(), if (filter.languages.isEmpty()) 0 else 1,
            if (filter.sharedLibraryOnly) 1 else 0,
            if (filter.hideFinished) 1 else 0,
            filter.catalogLanguages.toList(), if (filter.catalogLanguages.isEmpty()) 0 else 1,
            if (filter.includeUnknown) 1 else 0,
            if (filter.playableNow) 1 else 0, feedNowMillis(),
            filter.narratorIds.toList(), if (filter.narratorIds.isEmpty()) 0 else 1,
            if (filter.unabridgedOnly) 1 else 0, if (filter.unplayedOnly) 1 else 0,
            filter.sourceIds.toList(), if (filter.sourceIds.isEmpty()) 0 else 1
        )

    val catalogWorkCount = dao.observeCatalogWorkCount()
    val catalogLanguages = dao.observeCatalogLanguages()
    fun genresForWork(workId: String) = combine(
        dao.observeWorkGenreFacets(workId), dao.observeGenreAssertionsForWork(workId)
    ) { memberships, assertions ->
        // Membership and navigation stay canonical; a source owns its display wording.
        val sourceLabels = linkedMapOf<String, String>()
        assertions.forEach { assertion ->
            assertion.rawText.split(Regex("[·,/;|]+")).forEach { raw ->
                com.slukhayka.audiobooks.data.facets.GenreIdentity.fromSourceText(raw)
                    .firstOrNull { it.id == assertion.genreId }?.let { genre ->
                        sourceLabels.putIfAbsent(genre.id, raw.trim())
                    }
            }
        }
        memberships.map { genre -> genre.copy(label = sourceLabels[genre.id] ?: genre.label) }
            .sortedWith(compareBy({ it.label }, { it.id }))
    }

    /** Local assertion boundaries only; no collector and no playable filter means no timer. */
    internal fun workFeedQueryTimes(filter: WorkFacetFilter): Flow<Long> =
        kotlinx.coroutines.flow.flow {
            if (filter.playableNow) emitAll(availabilityQueryClock(
                dao.observeAvailabilityBoundaries(
                    com.slukhayka.audiobooks.data.facets.GenreIdentity.queryIds(filter.genreIds), if (filter.genreIds.isEmpty()) 0 else 1,
                    filter.durationBucketIds.toList(), if (filter.durationBucketIds.isEmpty()) 0 else 1,
                    filter.authorIds.toList(), if (filter.authorIds.isEmpty()) 0 else 1,
                    filter.languages.toList(), if (filter.languages.isEmpty()) 0 else 1,
                    if (filter.sharedLibraryOnly) 1 else 0, if (filter.hideFinished) 1 else 0,
                    filter.catalogLanguages.toList(), if (filter.catalogLanguages.isEmpty()) 0 else 1,
                    if (filter.includeUnknown) 1 else 0, feedNowMillis(),
                    filter.narratorIds.toList(), if (filter.narratorIds.isEmpty()) 0 else 1,
                    if (filter.unabridgedOnly) 1 else 0, if (filter.unplayedOnly) 1 else 0,
                    filter.sourceIds.toList(), if (filter.sourceIds.isEmpty()) 0 else 1
                ).distinctUntilChanged(), feedNowMillis))
            else emit(feedNowMillis())
        }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun filteredWorkCount(filter: WorkFacetFilter): Flow<Int> =
        workFeedQueryTimes(filter).flatMapLatest { now -> filteredWorkCountAt(filter, now) }

    private fun filteredWorkCountAt(filter: WorkFacetFilter, now: Long) = dao.observeFilteredWorkCount(
        com.slukhayka.audiobooks.data.facets.GenreIdentity.queryIds(filter.genreIds), if (filter.genreIds.isEmpty()) 0 else 1,
        filter.durationBucketIds.toList(), if (filter.durationBucketIds.isEmpty()) 0 else 1,
        filter.authorIds.toList(), if (filter.authorIds.isEmpty()) 0 else 1,
        filter.languages.toList(), if (filter.languages.isEmpty()) 0 else 1,
        if (filter.sharedLibraryOnly) 1 else 0, if (filter.hideFinished) 1 else 0,
        filter.catalogLanguages.toList(), if (filter.catalogLanguages.isEmpty()) 0 else 1,
        if (filter.includeUnknown) 1 else 0,
        if (filter.playableNow) 1 else 0, now,
        filter.narratorIds.toList(), if (filter.narratorIds.isEmpty()) 0 else 1,
        if (filter.unabridgedOnly) 1 else 0, if (filter.unplayedOnly) 1 else 0,
        filter.sourceIds.toList(), if (filter.sourceIds.isEmpty()) 0 else 1
    )

    /** The Sources carrying one Work, in the shared capability order. */
    suspend fun workSourcesForWork(
        workId: String,
        preferredDurationBucketIds: Set<String> = emptySet(),
        selectedEditionId: String? = null
    ): List<WorkSourceEntity> {
        if (selectedEditionId != null && (selectedEditionId.isBlank() ||
                dao.getEditionForDomainWork(selectedEditionId, workId) == null)) return emptyList()
        val sources = dao.getWorkSourcesForWorkSync(workId).filter {
            selectedEditionId == null || (!it.editionEvidenceConflict && it.editionId == selectedEditionId)
        }
        val capabilityOrdered = SourceAccessPolicy.order(
            sources.map { SourceAccessCandidate(it.sourceId, sourceDisplayName(it.sourceId), it.sourceUrl) }
        ).mapNotNull { candidate ->
            sources.firstOrNull { it.sourceId == candidate.sourceId && it.sourceUrl == candidate.url }
        }
        if (preferredDurationBucketIds.isEmpty()) return capabilityOrdered
        // #376 — within the same capability rank a duration-matching Source
        // moves first (stable). Capability always wins across different ranks:
        // a browser Source never outranks a direct one for implicit playback.
        return capabilityOrdered
            .withIndex()
            .sortedWith(
                compareByDescending<IndexedValue<WorkSourceEntity>> { indexed ->
                    indexed.value.durationSeconds
                        ?.let(EditionDurationPolicy::bucketFor)
                        ?.wireName in preferredDurationBucketIds
                }.thenBy { it.index }
            )
            .map { it.value }
    }

    /** A page may fill a missing voice or language, changing its deterministic Edition id. */
    suspend fun confirmedCatalogImport(
        workId: String,
        selectedEditionId: String,
        source: SourceEntity,
        bookId: String
    ): Boolean {
        if (source.editionId != selectedEditionId || source.bookId != workId) return false
        val before = dao.getEditionForDomainWork(selectedEditionId, workId) ?: return false
        val after = dao.getEditionForWork(bookId) ?: return false
        if (dao.getAudiobookById(bookId)?.workId != workId) return false
        if (before.narrator.isNotBlank() && before.narrator != after.narrator) return false
        if (before.language.isNotBlank() && before.language != after.language) return false
        if (before.id != after.id && before.language == after.language && before.narrator == after.narrator) return false
        val claims = dao.getWorkSourcesForCarrier(workId, source.type, source.url)
        return claims.isNotEmpty() && claims.all { !it.editionEvidenceConflict && it.editionId == after.id } &&
            dao.getSourcesForEditionSync(after.id).any {
                it.bookId == bookId && it.type == source.type && it.url == source.url
            }
    }

    /** Resolves an already imported rendition without collapsing its sibling Editions. */
    suspend fun libraryBookForEdition(editionId: String?): AudiobookEntity? {
        val edition = editionId?.let { dao.getEditionById(it) } ?: return null
        return dao.getAudiobookById(edition.workId)?.toAudiobookEntity()
    }

    /** Physical Sources whose persisted provenance explicitly names one Edition. */
    suspend fun editionSources(editionId: String): List<SourceEntity> =
        dao.getSourcesForEditionSync(editionId)

    /**
     * The imported rendition this Work should resume. A real Listening State
     * wins; without one, the explicitly selected Edition wins; the stable id
     * tie-break is the final local fallback. Availability never changes this
     * choice, so playback cannot jump to another narration under the listener.
     */
    suspend fun resumableLibraryBookForWork(
        workId: String,
        preferredEditionId: String? = null,
        mergeKey: String = ""
    ): AudiobookEntity? {
        val books = dao.getResumeCandidates(workId, mergeKey.takeIf { it.isNotBlank() })
            .map { it.toAudiobookEntity() }
        if (books.isEmpty()) return null

        val resumed = books.mapNotNull { book ->
            dao.getPlaybackProgressSync(book.id)?.let { progress -> book to progress.lastListenedAt }
        }.sortedWith(
            compareByDescending<Pair<AudiobookEntity, Long>> { it.second }
                .thenBy { it.first.id }
        ).firstOrNull()
            ?.first
        if (resumed != null) return resumed

        val preferred = preferredEditionId?.let { libraryBookForEdition(it) }
        return preferred?.takeIf { it.workId == workId } ?: books.minBy { it.id }
    }

    /**
     * Spec-23 T5 — one source carrying a Work, for the book page's
     * «Джерела» section: display name, the Edition url and the source's
     * stream-only policy (from the persisted Edition row for post-merge
     * books; from the source policy for pre-merge library rows).
     */
    data class WorkSourceRow(
        val sourceId: String,
        val sourceName: String,
        val url: String,
        val streamOnly: Boolean,
        /** Exact Edition this carrier belongs to, when the row proves one. */
        val editionId: String? = null,
        /** The physical Source key used by content assessments and playback filters. */
        val assessmentSourceId: String? = null
    )

    /**
     * Spec-23 T5 — every source that carries [bookId]'s Work, resolved from
     * the persisted `editions` rows (merge-on-write output), never guessed at
     * read time. A library row that predates the merge (no workId / no
     * editions yet) falls back to its own single source — still honest, one
     * row. Dedup keeps the list stable when the same source+url appears on
     * multiple rows.
     */
    suspend fun sourcesForBook(bookId: String): List<WorkSourceRow> {
        val book = dao.getAudiobookById(bookId) ?: return emptyList()
        val workSources = book.workId?.let { dao.getWorkSourcesForWorkSync(it) }.orEmpty()
        val currentEditionId = dao.getEditionForWork(bookId)?.id
        val bookPhysicalSources = dao.getSourcesForBookSync(bookId)
        val physicalByEdition = mutableMapOf<String, List<SourceEntity>>()
        suspend fun physicalSources(editionId: String): List<SourceEntity> =
            physicalByEdition[editionId] ?: (
                dao.getSourcesForEditionSync(editionId) +
                    if (editionId == currentEditionId) bookPhysicalSources else emptyList()
                ).distinctBy { it.id }
                .also { physicalByEdition[editionId] = it }
        suspend fun contentAssessmentTarget(
            sourceType: String,
            url: String,
            editionId: String?
        ): Pair<String?, String?> {
            if (editionId == null || sourceType.isBlank() || url.isBlank()) return null to null
            val relevant = physicalSources(editionId)
            val exact = relevant.filter {
                it.type == sourceType && it.url == url && it.editionId == editionId
            }
            // Legacy current-book rows can lack an Edition column. Only the
            // runtime's canonical-primary id rule may stand in for an exact
            // physical match, and only on this book; anything else is unknown.
            val legacyCanonicalPrimary = if (editionId == currentEditionId) {
                relevant.filter {
                    it.editionId == null && it.bookId == bookId &&
                        it.type == sourceType && it.url == url &&
                        it.id == "${it.type}-$editionId"
                }
            } else {
                emptyList()
            }
            if (exact.size > 1 || exact.isNotEmpty() && legacyCanonicalPrimary.isNotEmpty()) {
                return null to null
            }
            val source = when {
                exact.size == 1 -> exact.single()
                legacyCanonicalPrimary.size == 1 -> legacyCanonicalPrimary.single()
                else -> return null to null
            }
            val key = contentAssessmentIdentity(source, editionId)?.first ?: return null to null
            return key to editionId
        }
        val rows = if (workSources.isNotEmpty()) {
            // #433 — the informational list follows the shared runtime policy
            // (LOCAL → DIRECT → UNKNOWN → BROWSER, tie-break by name/id/url),
            // so the book page's order matches playback's own selection order.
            workSourcesForWork(book.workId!!).map { source ->
                val editionId = source.editionId ?: currentEditionId?.takeIf {
                    source.sourceId == sourceIdForUrl(book.sourceUrl) && source.sourceUrl == book.sourceUrl
                }
                val (assessmentSourceId, provenEdition) =
                    contentAssessmentTarget(source.sourceId, source.sourceUrl, editionId)
                WorkSourceRow(
                    sourceId = source.sourceId,
                    sourceName = sourceDisplayName(source.sourceId),
                    url = source.sourceUrl,
                    streamOnly = source.streamOnly,
                    editionId = provenEdition,
                    assessmentSourceId = assessmentSourceId
                )
            }
        } else {
            val id = sourceIdForUrl(book.sourceUrl)
            val (assessmentSourceId, editionId) =
                contentAssessmentTarget(id, book.sourceUrl, currentEditionId)
            listOf(
                WorkSourceRow(
                    sourceId = id,
                    sourceName = sourceDisplayName(id),
                    url = book.sourceUrl,
                    streamOnly = streamOnlyFor(id),
                    editionId = editionId,
                    assessmentSourceId = assessmentSourceId
                )
            )
            // #741: a scam source (4read) never renders a source row/badge.
            // #1528: the internal `unknown` marker (a probed public page of a
            // host no source claims) is not a Source either — the library
            // already hides its provenance chip; the book page must not show
            // the raw marker as a name.
        }.filterNot { it.sourceId == UNKNOWN_SOURCE_ID || SourceRegistry.isScam(it.sourceId) }
        val downloadedBySource = dao.getSourcesForBookSync(bookId)
            .associate { source ->
                (source.type to source.url) to dao.getTracksForSourceSync(source.id).any { it.isDownloaded }
            }
        val candidateRows = rows.distinctBy { it.sourceId to it.url }.map { row ->
            row to SourceAccessCandidate(
                row.sourceId,
                row.sourceName,
                row.url,
                // A downloaded physical track is local regardless of the
                // remote source's name: an offline 4read copy must outrank
                // a fresh DIRECT source just like any other valid file.
                localAvailable = row.sourceId == "local" ||
                    downloadedBySource[row.sourceId to row.url] == true
            )
        }
        val remaining = candidateRows.toMutableList()
        return SourceAccessPolicy.order(candidateRows.map { it.second }).mapNotNull { candidate ->
            val match = remaining.indexOfFirst { it.second == candidate }
            if (match >= 0) remaining.removeAt(match).first else null
        }
    }

    // ---------------------------------------------------------------------
    // Catalogue sections (spec #8 tickets T5/T6): rows for the Explore
    // screen, parsed from the 4read.org homepage and cached in memory.
    // ---------------------------------------------------------------------

    private val _catalogSections = MutableStateFlow<List<CatalogSection>>(emptyList())
    val catalogSections: StateFlow<List<CatalogSection>> = _catalogSections.asStateFlow()

    // Genre navigation from the homepage sidebar ("Аудіокниги жанру:"):
    // chips that open a genre book list, mirroring the site's own navigation.
    private val _catalogGenres = MutableStateFlow<List<CatalogGenre>>(emptyList())
    val catalogGenres: StateFlow<List<CatalogGenre>> = _catalogGenres.asStateFlow()

    private val _isCatalogLoading = MutableStateFlow(false)
    val isCatalogLoading: StateFlow<Boolean> = _isCatalogLoading.asStateFlow()

    /**
     * Syncs the Explore catalogue from the live 4read.org homepage: parses the
     * sections, upserts every book into Room (so rows stay playable even if a
     * later parse fails) and publishes the sections to [catalogSections].
     * Never throws: network/parse failures degrade to an empty catalogue.
     * This is the explicit sync call the composition root invokes when the app
     * wants catalogue sync — constructing the module performs no network I/O.
     *
     * #467: the persisted homepage snapshot answers FIRST — the 4read homepage
     * is fetched ONLY after the 24-hour catalog TTL ([FeedSnapshotPolicy]) or
     * when [forceRefresh] marks an explicit user refresh (the «Оновити»
     * buttons). Even a snapshot-served pass still upserts every card through
     * [LibraryImport.upsertCatalogBook], so tombstones keep blocking reimport
     * and the published list is what actually landed.
     *
     * ADR-0005: tombstone enforcement lives in the persistence layer — the
     * upsert returns nothing for a tombstoned Work, so the published sections
     * are assembled from what actually landed; sections emptied by skips are
     * not published (matching today's behaviour).
     */
    /**
     * #812 — картки, чия адреса веде на скам-хости, не мають потрапляти в
     * домашню стрічку.
     *
     * Секції домашньої стрічки досі будуються з `https://4read.org/` — тому
     * саме звідти в застосунок потрапляли ті самі 48 порожніх книжок. `sourceId`
     * ні в `CatalogSection`, ні в `CatalogBook` немає, але `url` є, і він
     * однозначний. Секція, що спорожніла після відсіву, не публікується.
     */
    /**
     * #812 — картка власного потоку джерела у форму каталожної картки.
     *
     * Секції «Огляду» більше не приходять зі сторонньої сторінки: вони
     * складаються з потоків, які застосунок уже завантажив по джерелах.
     * `id` беремо з адреси — вона в межах джерела унікальна.
     */
    private fun SourceBook.toCatalogBook(adapter: SourceAdapter): CatalogBook = CatalogBook(
        // ADR-0007: один формат id на весь застосунок — його формує адаптер
        // джерела. Інакше надгробки й імпорт не збігалися б за ключем.
        // Порожній id неприпустимий: він стає ключем у Lazy-списку, і два
        // такі елементи валять екран («Key "" was already used»).
        id = adapter.bookId(url).takeIf { it.isNotBlank() } ?: url,
        title = title,
        author = author,
        url = url,
        coverImageUrl = coverImageUrl,
        seriesTitle = seriesTitle,
        seriesIndex = seriesIndex,
        totalDurationSeconds = totalDurationSeconds,
        narrator = narrator,
        // Канонічний ключ твору — той самий, що формує імпорт
        // (`MergeKey.keyFor`). Без нього картка не має Work, і перевірка
        // надгробка при вставці не спрацьовує: прибрана книжка повертається
        // в «Огляд».
        mergeKey = MergeKey.catalogKeyFor(title, author, seriesTitle)
    )

    private fun withoutScamHosts(sections: List<CatalogSection>): List<CatalogSection> =
        sections.mapNotNull { section ->
            val kept = section.books.filterNot { book ->
                book.url.contains("4read.org", ignoreCase = true) ||
                    book.url.contains("reasd.org", ignoreCase = true) ||
                    book.seriesUrl?.contains("4read.org", ignoreCase = true) == true ||
                    book.seriesUrl?.contains("reasd.org", ignoreCase = true) == true
            }
            if (kept.isEmpty()) null else section.copy(books = kept)
        }

    suspend fun fetchCatalogSections(forceRefresh: Boolean = false): List<CatalogSection> =
        withContext(Dispatchers.IO) {
            _isCatalogLoading.value = true
            try {
                // #467: a fresh snapshot serves the sections without any
                // network call — an empty snapshot falls through to the live
                // fetch below (never persists as a snapshot anyway).
                if (!forceRefresh) {
                    feedSnapshotStore?.freshHomepage()?.let { snapshot ->
                        if (snapshot.sections.isNotEmpty()) {
                            _catalogGenres.value = snapshot.genres
                            val sections = upsertAndFilterSections(withoutScamHosts(snapshot.sections))
                            _catalogSections.value = sections
                            publishNewArrivals(sections, _sourceFeeds.value)
                            return@withContext sections
                        }
                    }
                }
                // #812 — жодних запитів на 4read.org.
                //
                // Секції домашньої стрічки більше не будуються зі сторінки
                // шахрайського джерела. Вони приходять зі знімка (уже
                // відфільтрованого за хостом) і з колективних блоків; якщо
                // Секції складаємо з ВЛАСНИХ потоків застосунку — тих, що
                // вже завантажені по джерелах. Жодного запиту на сторонній
                // сайт: джерело секції — саме джерело книжки.
                // #812 — фiльтр надгробкiв i «publish only what landed»
                // живе в `upsertAndFilterSections`; без нього книжка, яку
                // слухач прибрав, повертається в «Огляд».
                val sections = upsertAndFilterSections(_sourceFeeds.value.mapNotNull { feed ->
                    val adapter = sourceAdapters.firstOrNull { it.sourceId == feed.sourceId }
                        ?: return@mapNotNull null
                    val books = feed.books.map { it.toCatalogBook(adapter) }
                    if (books.isEmpty()) null
                    else CatalogSection(
                        title = feed.sourceName,
                        books = books,
                        id = CatalogSectionId.POPULAR
                    )
                })
                _catalogSections.value = sections
                // #467: remember what the live homepage served so the next
                // read within the catalog TTL never touches the network.
                if (sections.isNotEmpty()) {
                    feedSnapshotStore?.saveHomepage(sections, _catalogGenres.value)
                }
                // The rail's own half is the sections just parsed; the feed
                // half comes from the latest published feeds (spec-28 #197).
                publishNewArrivals(sections, _sourceFeeds.value)
                sections
            } catch (e: Exception) {
                Log.w("SourceCatalog", "Catalogue sync failed", e)
                emptyList()
            } finally {
                _isCatalogLoading.value = false
            }
        }

    /**
     * The one homepage→Room pass (shared by the snapshot and live paths):
     * every card lands through [LibraryImport.upsertCatalogBook] — tombstoned
     * Works land nothing — and each section keeps only the books that did.
     */
    private suspend fun upsertAndFilterSections(sections: List<CatalogSection>): List<CatalogSection> =
        sections.mapNotNull { section ->
            val landed = section.books.mapNotNull { book -> libraryImport.upsertCatalogBook(book) }
            if (landed.isEmpty() && section.series.isEmpty()) return@mapNotNull null
            val landedIds = landed.map { it.id }.toSet()
            section.copy(books = section.books.filter { it.id in landedIds })
        }

    /**
     * Fetches the full book list of a series (cycle) page (spec #8 ticket T8)
     * and upserts the books into Room so they are playable. Returns the stored
     * DB entities. Results are cached per series URL for the session, so the
     * Слухати tab's "continue the series" block (spec-9 T4) can re-read a
     * series without a network round-trip on every recomposition.
     */
    suspend fun fetchSeriesBooksResult(
        seriesUrl: String
    ): CatalogFetchResult<List<AudiobookEntity>> =
        withContext(Dispatchers.IO) {
            seriesBooksCache[seriesUrl]?.let {
                return@withContext CatalogFetchResult.Success(it)
            }
            try {
                val html = fourReadFetcher.getText(seriesUrl)
                if (html.isBlank()) return@withContext CatalogFetchResult.Failure
                // ADR-0005: the upsert's persistence-layer guard drops tombstoned
                // Works — the published list is what actually landed.
                val books = CatalogParser.parseSeriesPage(html)
                    .mapNotNull { book -> libraryImport.upsertCatalogBook(book) }
                seriesBooksCache[seriesUrl] = books
                CatalogFetchResult.Success(books)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Log.w("SourceCatalog", "Series fetch failed for $seriesUrl", failure)
                CatalogFetchResult.Failure
            }
        }

    /** Backward-compatible best-effort list API for non-UI consumers. */
    suspend fun fetchSeriesBooks(seriesUrl: String): List<AudiobookEntity> =
        fetchSeriesBooksResult(seriesUrl).valueOrEmpty()

    /**
     * The next volume of the series a book belongs to (spec-9 T4). Returns
     * null when the book has no series, the series page cannot be loaded, or
     * the current book is the last volume — the UI then hides the block.
     * Network failures degrade to null, never to an exception.
     */
    suspend fun findNextInSeries(book: AudiobookEntity): AudiobookEntity? =
        withContext(Dispatchers.IO) {
            val url = book.seriesUrl ?: return@withContext null
            if (url.isBlank()) return@withContext null
            try {
                val seriesBooks = fetchSeriesBooks(url)
                nextInSeries(book.seriesIndex, book.id, seriesBooks)
            } catch (e: Exception) {
                Log.w("SourceCatalog", "Next-in-series lookup failed for ${book.id}", e)
                null
            }
        }

    /**
     * All books of a genre (category) page — `4read.org/<genre>/` — e.g.
     * `https://4read.org/fentezi/`. Genre pages reuse the poster markup of the
     * homepage, so the series-page parser and cache apply unchanged.
     */
    suspend fun fetchGenreBooks(genreUrl: String): List<AudiobookEntity> =
        fetchGenreBooksResult(genreUrl).valueOrEmpty()

    suspend fun fetchGenreBooksResult(
        genreUrl: String
    ): CatalogFetchResult<List<AudiobookEntity>> = fetchSeriesBooksResult(genreUrl)

    /** Виконавці/Автори index pages, cached per URL for the session. */
    private val peopleCache = java.util.concurrent.ConcurrentHashMap<String, List<CatalogPerson>>()
    suspend fun fetchPeopleResult(url: String): CatalogFetchResult<List<CatalogPerson>> =
        withContext(Dispatchers.IO) {
            peopleCache[url]?.let { return@withContext CatalogFetchResult.Success(it) }
            try {
                val html = fourReadFetcher.getText(url)
                if (html.isBlank()) return@withContext CatalogFetchResult.Failure
                val people = CatalogParser.parsePeopleList(html)
                peopleCache[url] = people
                CatalogFetchResult.Success(people)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Log.w("SourceCatalog", "People fetch failed for $url", failure)
                CatalogFetchResult.Failure
            }
        }

    suspend fun fetchPeople(url: String): List<CatalogPerson> =
        fetchPeopleResult(url).valueOrEmpty()

    /**
     * Books narrated/written by one person. The `/xfsearch/<kind>/<name>/`
     * page is a poster grid, so the series-page fetch applies unchanged.
     * The person's name is URL-encoded (the site serves raw Cyrillic paths).
     */
    suspend fun fetchPersonBooks(path: String): List<AudiobookEntity> {
        return fetchPersonBooksResult(path).valueOrEmpty()
    }

    suspend fun fetchPersonBooksResult(
        path: String
    ): CatalogFetchResult<List<AudiobookEntity>> {
        val encoded = "https://4read.org" + android.net.Uri.encode(path, "/")
        return fetchSeriesBooksResult(encoded)
    }

    /**
     * Related books from the book page's "Можливо, Тебе зацікавить:" section.
     * The posters are upserted into Room (like series/genre pages) so tapping
     * one opens its own detail screen and the book is playable.
     */
    suspend fun fetchRelatedBooks(bookId: String): List<AudiobookEntity> =
        withContext(Dispatchers.IO) {
            val book = dao.getAudiobookById(bookId) ?: return@withContext emptyList()
            val sourceUrl = book.sourceUrl
            if (!sourceUrl.contains("4read.org")) return@withContext emptyList()
            // Spec-14 T5: the module performs no 4read parsing or transport —
            // the adapter owns the page parse (incl. the related-book posters),
            // and the upsert shape is built from the seam's [RelatedBook] model.
            val detail = fourReadAdapter.fetchBookPage(sourceUrl)
            if (detail.related.isEmpty()) return@withContext emptyList()
            detail.related
                .map { related ->
                    CatalogBook(
                        id = fourReadAdapter.bookId(related.url),
                        title = related.title,
                        author = related.author,
                        url = related.url,
                        coverImageUrl = related.coverImageUrl
                    )
                }
                // ADR-0005: the upsert's persistence-layer guard drops
                // tombstoned Works — the published list is what actually landed.
                .mapNotNull { libraryImport.upsertCatalogBook(it) }
        }

    private val seriesBooksCache = java.util.concurrent.ConcurrentHashMap<String, List<AudiobookEntity>>()

    /**
     * #734 / ADR-0041 — the «Серії» index is the Медіатека: only cycles with
     * at least one owned book, from the Work's own series fields and resolved
     * memberships. An enumerated-only cycle never appears. A local row with no
     * provider URL is not a navigable card.
     */
    suspend fun localSeriesIndex(): List<CatalogSeries> = withContext(Dispatchers.IO) {
        dao.ownedSeriesIndexRows()
            .mapNotNull { row ->
                row.url?.takeIf(String::isNotBlank)?.let { url ->
                    CatalogSeries(title = row.title, url = url, coverImageUrl = null)
                }
            }
            .distinctBy { it.url }
            .sortedBy { it.title.lowercase() }
    }

    /** The catalogue index includes discoverable Works even before import. */
    suspend fun catalogSeriesIndex(): List<CatalogSeries> = withContext(Dispatchers.IO) {
        val works = dao.observeCatalogWorks().first().associateBy { it.id }
        val series = dao.getAllSeries().associateBy { it.id }
        data class Membership(val title: String, val url: String, val workId: String)
        val memberships = works.values.mapNotNull { work ->
            work.seriesTitle?.takeIf { it.isNotBlank() }?.let { Membership(it, work.seriesUrl.orEmpty(), work.id) }
        } + dao.getAllSeriesMembers().mapNotNull { member ->
            series[member.seriesId]?.takeIf { member.workId in works }?.let { Membership(it.title, it.url.orEmpty(), member.workId) }
        }
        memberships.groupBy { it.title }.map { (title, members) ->
            CatalogSeries(title, members.firstOrNull { it.url.isNotBlank() }?.url.orEmpty(),
                members.firstNotNullOfOrNull { works[it.workId]?.coverImageUrl }, members.map { it.workId }.distinct().size)
        }.sortedBy { it.title.lowercase() }
    }

    suspend fun catalogSeriesPositions(title: String): Map<String, Int> = withContext(Dispatchers.IO) {
        dao.seriesMembersForTitle(title).groupBy { it.workId }.mapValues { (_, memberships) -> memberships.first().position }
    }

    /** #734 — the listener's owned books of one series, read locally. */
    suspend fun libraryBooksForSeries(title: String): List<AudiobookEntity> =
        withContext(Dispatchers.IO) { dao.libraryBooksForSeries(title).map { it.toAudiobookEntity() } }

    /** #734 — the series' known but not-owned Works (Дзеркало neighbours). */
    suspend fun mirrorNeighboursForSeries(title: String, requireSource: Boolean = false): List<WorkEntity> =
        withContext(Dispatchers.IO) { dao.mirrorNeighboursForSeries(title, requireSource) }

    /**
     * #738 / ADR-0022 — the library rating read from LOCAL evidence only:
     * owned books plus the persisted source-rating assertions, ranked by the
     * honest combined average. A Work with no vote is absent, and the read
     * never touches the network (stable offline).
     */
    suspend fun libraryRatingRanking(): List<com.slukhayka.audiobooks.data.reviews.LibraryRating> =
        withContext(Dispatchers.IO) {
            // #739 — the shared listener reviews enter as the local aggregate
            // projection (no contributor identity), so the render needs no
            // network; absent or malformed rows contribute nothing.
            val listenerAggregates = dao.popularityAssertions(
                com.slukhayka.audiobooks.data.db.PopularityAssertionEntity.KIND_LISTENER_RATING
            ).mapNotNull { row ->
                com.slukhayka.audiobooks.data.metadata.PopularityAssertionPolicy
                    .listenerRatingValue(row.rawValue)
                    ?.let { (sum, count) ->
                        row.mergeKey to com.slukhayka.audiobooks.data.reviews.ListenerRatingAggregate(sum, count)
                    }
            }.toMap()
            com.slukhayka.audiobooks.data.reviews.LibraryRatingRanking.rank(
                com.slukhayka.audiobooks.data.reviews.libraryRatingEvidence(
                    books = dao.getAllAudiobooksOnce().map { it.toAudiobookEntity() },
                    ratingAssertions = dao.popularityAssertions(
                        com.slukhayka.audiobooks.data.db.PopularityAssertionEntity.KIND_RATING
                    ),
                    listenerAggregatesByWork = listenerAggregates
                )
            )
        }

    /**
     * Inserts the book if absent; otherwise returns the stored row. Series
     * metadata (spec-9 T1) is written on insert and back-filled on an existing
     * row when the parsed poster carries it, so a later homepage sync enriches
     * previously-known books without touching user state (favourite/download).
     * Delegates to the shared [LibraryImport.upsertCatalogBook] — the one
     * catalogue→Work write path.
     */
    /**
     * ADR-0005: nullable — a tombstoned Work lands nothing (null), so a
     * caller assembling a published list knows what actually arrived.
     */
    suspend fun upsertCatalogBook(book: CatalogBook): AudiobookEntity? =
        libraryImport.upsertCatalogBook(book)
}


/**
 * The next volume of a series, resolved from the series book list (spec-9 T4).
 * Known numbering takes precedence over page order and never skips a missing
 * volume. Page order is used when the next volume's number is unknown.
 */
internal fun nextInSeries(
    currentIndex: Int?,
    currentId: String,
    seriesBooks: List<AudiobookEntity>
): AudiobookEntity? {
    val position = seriesBooks.indexOfFirst { it.id == currentId }
    val knownIndex = currentIndex ?: seriesBooks.getOrNull(position)?.seriesIndex
    if (knownIndex != null) {
        seriesBooks.firstOrNull {
            it.id != currentId && it.seriesIndex?.toLong() == knownIndex.toLong() + 1
        }?.let { return it }
    }
    if (position < 0) return null
    return seriesBooks.drop(position + 1).firstOrNull { it.id != currentId }
        ?.takeIf { knownIndex == null || it.seriesIndex == null }
}
