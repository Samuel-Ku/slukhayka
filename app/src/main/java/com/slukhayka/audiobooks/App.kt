package com.slukhayka.audiobooks

import com.slukhayka.audiobooks.data.search.repairWorkSearchIndex
import android.app.Application
import android.util.Log
import androidx.room.withTransaction
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.slukhayka.audiobooks.data.privacy.TransportClients
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.recaptcha.RecaptchaAppCheckProviderFactory
import com.slukhayka.audiobooks.data.achievements.ListeningRhythm
import com.slukhayka.audiobooks.data.catalog.FeedSnapshotStore
import com.slukhayka.audiobooks.data.catalog.PlaybackFallbackResolver
import com.slukhayka.audiobooks.data.catalog.PopularityAssertionStore
import com.slukhayka.audiobooks.data.catalog.SourceCatalog
import com.slukhayka.audiobooks.data.catalog.CatalogSnapshot
import com.slukhayka.audiobooks.data.collections.OpenLibraryTrendingSource
import com.slukhayka.audiobooks.data.collections.SluhayuaPopularSource
import com.slukhayka.audiobooks.data.collections.SoundBooksTopSource
import com.slukhayka.audiobooks.data.db.AudiobookDao
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.db.SocialDao
import com.slukhayka.audiobooks.data.social.SocialStore
import com.slukhayka.audiobooks.data.notifications.NotificationPreferences
import com.slukhayka.audiobooks.data.downloads.AndroidAutoDownloadNetworkGate
import com.slukhayka.audiobooks.data.downloads.AutoDownloadNetworkGate
import com.slukhayka.audiobooks.data.downloads.DownloadNotificationActionCoordinator
import com.slukhayka.audiobooks.data.downloads.DownloadNotificationService
import com.slukhayka.audiobooks.data.downloads.NextChapterAutoDownloadPolicy
import com.slukhayka.audiobooks.data.downloads.NextChapterDownloadPrefs
import com.slukhayka.audiobooks.data.downloads.NotificationAction
import com.slukhayka.audiobooks.data.downloads.OfflineDownloads
import com.slukhayka.audiobooks.data.diagnostics.AndroidProcessExitHistory
import com.slukhayka.audiobooks.data.diagnostics.CrashDiagnosticLedger
import com.slukhayka.audiobooks.data.diagnostics.CrashContextTracker
import com.slukhayka.audiobooks.data.diagnostics.AndroidHistoricalProcessExitSource
import com.slukhayka.audiobooks.data.diagnostics.CrashReporting
import com.slukhayka.audiobooks.data.diagnostics.DiagnosticAudioOrigin
import com.slukhayka.audiobooks.data.diagnostics.DiagnosticPlaybackState
import com.slukhayka.audiobooks.data.diagnostics.FirebaseCrashReportSink
import com.slukhayka.audiobooks.data.diagnostics.PlaybackDiagnosticSnapshot
import com.slukhayka.audiobooks.data.diagnostics.UnexpectedPlaybackExitDetector
import com.slukhayka.audiobooks.data.diagnostics.SharedPreferencesCrashConsentStore
import com.slukhayka.audiobooks.data.diagnostics.SharedPreferencesProcessExitCursorStore
import com.slukhayka.audiobooks.data.diagnostics.UnexpectedExitReporter
import com.slukhayka.audiobooks.data.duration.ChapterDurationProbe
import com.slukhayka.audiobooks.data.duration.DurationEnrichment
import com.slukhayka.audiobooks.data.duration.HttpStreamProber
import com.slukhayka.audiobooks.data.facets.SharedPreferencesFacetSyncCursorStore
import com.slukhayka.audiobooks.data.facets.SharedPreferencesSharedTombstoneSyncCursorStore
import com.slukhayka.audiobooks.data.facets.SharedPreferencesSubmissionSyncCursorStore
import com.slukhayka.audiobooks.data.facets.FirstLanguageChoiceEngine
import com.slukhayka.audiobooks.data.facets.ContentLanguagePrefs
import com.slukhayka.audiobooks.data.entries.LibraryEntries
import com.slukhayka.audiobooks.data.imports.LibraryImport
import com.slukhayka.audiobooks.data.merge.MergeKey
import com.slukhayka.audiobooks.data.identity.FirebaseListenerIdentity
import com.slukhayka.audiobooks.data.identity.ListenerIdentity
import com.slukhayka.audiobooks.data.identity.LocalOnlyIdentity
import com.slukhayka.audiobooks.data.identity.SharedPreferencesLocalCredentialStore
import com.slukhayka.audiobooks.data.listening.FirestoreListenerProgressSyncStore
import com.slukhayka.audiobooks.data.listening.FirestoreWorkRelationshipsStore
import com.slukhayka.audiobooks.data.listening.WorkRelationshipsSync
import com.slukhayka.audiobooks.data.listening.ListeningStateStore
import com.slukhayka.audiobooks.data.listening.ProgressSyncController
import com.slukhayka.audiobooks.data.listening.ProgressSyncSettingsStore
import com.slukhayka.audiobooks.data.listening.SharedPreferencesProgressSyncLedger
import com.slukhayka.audiobooks.data.metadata.FirestoreBookMetaStore
import com.slukhayka.audiobooks.data.metadata.CuratedCoverAssets
import com.slukhayka.audiobooks.data.metadata.CuratedCoverSeed
import com.slukhayka.audiobooks.data.metadata.LibraryCoverResolver
import com.slukhayka.audiobooks.data.metadata.SearchCoverResolver
import com.slukhayka.audiobooks.data.metadata.SearchDurationResolver
import com.slukhayka.audiobooks.data.metadata.StoredMetadataScrub
import com.slukhayka.audiobooks.data.metadata.CleanProfileProbeVerdict
import com.slukhayka.audiobooks.data.metadata.CleanProfileProber
import com.slukhayka.audiobooks.data.metadata.VerifiedSourceProfilePublisher
import com.slukhayka.audiobooks.data.metadata.VerifiedSourceProfileReader
import com.slukhayka.audiobooks.data.personbookmarks.PersonBookmarks
import com.slukhayka.audiobooks.data.personbookmarks.PersonBookmarkSyncMutation
import com.slukhayka.audiobooks.data.personbookmarks.PeopleNewArrivalWorker
import com.slukhayka.audiobooks.data.personbookmarks.FirestorePersonBookmarksSyncStore
import com.slukhayka.audiobooks.data.personbookmarks.PersonBookmarksSyncController
import com.slukhayka.audiobooks.data.personbookmarks.SharedPreferencesPendingPersonBookmarkDeletes
import com.slukhayka.audiobooks.data.reviews.FirestoreListenerReviewsStore
import com.slukhayka.audiobooks.data.reviews.FirestoreNarrationRatingsStore
import com.slukhayka.audiobooks.data.recommend.RecommendationSettingsStore
import com.slukhayka.audiobooks.data.recommend.RecommendationPreferences
import com.slukhayka.audiobooks.data.search.FirestoreSearchCache
import com.slukhayka.audiobooks.data.merge.DuplicateWorkMerger
import com.slukhayka.audiobooks.data.privacy.BrowserIdentity
import com.slukhayka.audiobooks.data.privacy.PrivacyPrefs
import com.slukhayka.audiobooks.data.privacy.PrivacySettingsStore
import com.slukhayka.audiobooks.data.privacy.SharedPreferencesPrivacySettingsStore
import com.slukhayka.audiobooks.data.privacy.TransportPrivacy
import com.slukhayka.audiobooks.startup.AndroidStartupSource
import com.slukhayka.audiobooks.startup.StartupAppCheck
import com.slukhayka.audiobooks.startup.StartupReads
import com.slukhayka.audiobooks.startup.StartupValues
import com.slukhayka.audiobooks.data.source.AudiobookCoUaAdapter
import com.slukhayka.audiobooks.data.source.AudiobookMp3Adapter
import com.slukhayka.audiobooks.data.source.ChytayloAdapter
import com.slukhayka.audiobooks.data.source.ChitakaAdapter
import com.slukhayka.audiobooks.data.source.KnigiOnlineAdapter
import com.slukhayka.audiobooks.data.source.FourReadAdapter
import com.slukhayka.audiobooks.data.source.SourceAudioRefusal
import com.slukhayka.audiobooks.data.watch.SourceWatchStore
import com.slukhayka.audiobooks.data.source.NewPipeYouTubeExtractor
import com.slukhayka.audiobooks.data.source.YouTubeStreamResolver
import com.slukhayka.audiobooks.data.source.LihtarAdapter
import com.slukhayka.audiobooks.data.source.SharedPreferencesSourceGateBudgetStore
import com.slukhayka.audiobooks.data.source.SourceGateProvider
import com.slukhayka.audiobooks.data.source.SourceRequestGate
import com.slukhayka.audiobooks.data.source.LibriVoxAdapter
import com.slukhayka.audiobooks.data.source.SluhayAdapter
import com.slukhayka.audiobooks.data.source.SluhaySite
import com.slukhayka.audiobooks.data.source.SluhayuaAdapter
import com.slukhayka.audiobooks.data.source.SoundBooksAdapter
import com.slukhayka.audiobooks.data.source.TgPreviewSourceAdapter
import com.slukhayka.audiobooks.data.source.UkrainianaudiobooksAdapter
import com.slukhayka.audiobooks.data.source.HttpFetcher
import com.slukhayka.audiobooks.data.source.SourceAdapter
import com.slukhayka.audiobooks.data.source.headersFor

import com.slukhayka.audiobooks.data.update.SharedPreferencesUpdateCheckStore
import com.slukhayka.audiobooks.data.update.UpdateChecker
import com.slukhayka.audiobooks.data.universe.CuratedSeed
import com.slukhayka.audiobooks.data.universe.FirestoreUniverseStore
import com.slukhayka.audiobooks.data.universe.UniverseRefreshPass
import com.slukhayka.audiobooks.data.universe.MlKitTitleTranslator
import com.slukhayka.audiobooks.data.universe.SeriesUniverses
import com.slukhayka.audiobooks.data.universe.UniverseAssets
import com.slukhayka.audiobooks.data.universe.WikidataResponse
import com.slukhayka.audiobooks.data.universe.WikidataSeriesProvider
import com.slukhayka.audiobooks.player.AudioPlayerManager
import com.slukhayka.audiobooks.player.CastPlaybackController
import com.slukhayka.audiobooks.player.StreamCookieCache
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/**
 * Application-scoped dependency graph.
 *
 * ADR-0002 (#140), ADR-0008 and #399: the six deep modules compose here —
 * Listening State, Library Import, Source Catalog, Offline Downloads,
 * Library Entries and Person Bookmarks — and
 * are shared by MainViewModel, PlaybackService and the widgets. The god
 * repository is gone; every caller composes these modules directly.
 *
 * Previously [com.slukhayka.audiobooks.ui.MainViewModel] constructed the repository and
 * [AudioPlayerManager] and released the player in `onCleared()` — which meant
 * backgrounding the app and letting the system destroy the Activity (or the
 * ViewModel store) killed playback within minutes. The playback stack now
 * lives here, for the lifetime of the process, and is shared by:
 *
 *  - `MainViewModel` (UI state + playback commands)
 *  - `PlaybackService` (MediaSession + notification for background playback)
 *
 * AudioPlaybackEspressoTest reads `App.instance` through the activity's
 * `MainViewModel`, so the single instance is intentionally kept here rather
 * than duplicated.
 */
open class App : Application(), ImageLoaderFactory {
    // The playback service can use the shared cover cache before the first activity opens.
    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .allowHardware(false)
        .callFactory { TransportClients.calls }
        .build()

    private val database by lazy { AudiobookDatabase.getDatabase(this) }
    private val processExitHistory by lazy { AndroidHistoricalProcessExitSource(this) }

    /**
     * #1723 — the one IO scope and the one batch of startup reads. The batch is
     * started on first access in [onCreate] and every consumer awaits it, so
     * the reads (prefs + curated JSON) never run on main and are paid once.
     */
    private val startupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val startupReads by lazy { StartupReads(AndroidStartupSource(this)) }
    private val startupValues: Deferred<StartupValues> by lazy {
        startupScope.async { startupReads.load() }
    }

    /** The batch's result once it is safe for main-thread readers to consult. */
    private val _completedStartupValues = MutableStateFlow<StartupValues?>(null)

    /** Completed after [TransportPrivacy] has the persisted route installed. */
    private val privacyInstalled = CompletableDeferred<Unit>()

    /**
     * #1741 — the App Check install and the gate that keeps Firestore startup
     * work ordered behind it. The installer is the old synchronous call; it
     * now runs on [startupScope] (IO) and only the blocks that can open
     * Firestore wait for it — main never does.
     */
    private val startupAppCheck by lazy {
        StartupAppCheck(install = { installAppCheckIfConfigured() })
    }

    /**
     * Completed after the batch has PUBLISHED its values (not merely loaded
     * them): the first achievement refresh must not race the assignment of
     * [completedStartupValues] and match the curated lists as empty.
     */
    private val startupApplied = CompletableDeferred<Unit>()

    /**
     * The persisted privacy choice as soon as the startup batch has it. The
     * default (direct, DoH on) is exactly what [PrivacyPrefs] means before a
     * listener saves a route, so the screen can render immediately and update.
     */
    private val _privacyPrefs = MutableStateFlow(PrivacyPrefs())
    val privacyPrefs: StateFlow<PrivacyPrefs> = _privacyPrefs.asStateFlow()

    /** Publishes and installs an already-validated privacy choice. */
    fun applyPrivacyPrefs(prefs: PrivacyPrefs) {
        _privacyPrefs.value = prefs
        TransportPrivacy.install(prefs)
    }

    /**
     * The startup batch's values when it has already finished; null means the
     * caller must not block (main) and should use the documented default.
     */
    private fun completedStartupValues(): StartupValues? = _completedStartupValues.value

    /**
     * #1723 — a network-touching startup block waits for [TransportPrivacy] to
     * be installed. The previous code launched these on main and installed the
     * route later on the same thread, so a fast IO worker could reach the
     * network on the default DIRECT route; the order is now explicit.
     */
    private fun launchAfterPrivacy(block: suspend CoroutineScope.() -> Unit) {
        startupScope.launch {
            privacyInstalled.await()
            block()
        }
    }

    /**
     * #1741 — the Firestore door for startup. The shared metadata, search,
     * bookmarks and identity clients may open only after App Check is
     * installed; the old code installed it synchronously on main, so every
     * later block was ordered by construction. The install now runs on IO, so
     * the order is explicit here: persisted route first (as before), then the
     * attestation, then the block.
     */
    internal fun launchAfterAppCheck(block: suspend CoroutineScope.() -> Unit): Job =
        startupAppCheck.launchAfter(startupScope, privacyInstalled, block)

    /** #411 — the only process-wide door to anonymous crash reporting. */
    val crashReporting: CrashReporting by lazy {
        CrashReporting(
            consentStore = SharedPreferencesCrashConsentStore(this),
            sink = FirebaseCrashReportSink.createOrNoOp(),
            enabledForBuild = BuildConfig.CRASH_REPORTING_ENABLED,
            processStateSummarySink = processExitHistory
        )
    }

    private val unexpectedExitReporter by lazy {
        UnexpectedExitReporter(
            source = processExitHistory,
            cursorStore = SharedPreferencesProcessExitCursorStore(this),
            crashReporting = crashReporting,
            enabledForBuild = BuildConfig.CRASH_REPORTING_ENABLED
        )
    }

    val crashDiagnosticLedger by lazy { CrashDiagnosticLedger(this) }
    val crashContextTracker by lazy { CrashContextTracker(crashReporting, crashDiagnosticLedger) }
    private val diagnosticScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Spec-40 #281 — the local mute table's DAO, for the reviews' hide flow. */
    val audiobookDao: AudiobookDao get() = database.audiobookDao()

    /** #916 — the social layer's local facts (friendship state, blocks). */
    val socialDao: SocialDao get() = database.socialDao()

    /**
     * #916 — the social layer's local storage, per
     * `docs/specs/2026-09-16-social-layer.md` §5: the friendship request state
     * and the blocks live on the device. There is no shared base here yet — the
     * accepted link (Firebase) is a later slice, and this store must not
     * pretend otherwise.
     */
    val socialStore: SocialStore by lazy { SocialStore(socialDao) }

    /**
     * ADR-0047 / #867 — the «Імпортоване» queue: the links whose origin the
     * data does not recover, plus the two explicit actions on them.
     */
    val importedLibraryEntries: com.slukhayka.audiobooks.data.entries.ImportedLibraryEntries
        by lazy { com.slukhayka.audiobooks.data.entries.ImportedLibraryEntries(audiobookDao) }

    /**
     * ADR-0046 §3–4 / #870 — adding a book of ANY format by hand. The policy
     * refuses a fictitious Edition and an invented «want to read», so the UI
     * cannot write either.
     */
    val manualBookAdder: com.slukhayka.audiobooks.data.entries.ManualBookAdder
        by lazy { com.slukhayka.audiobooks.data.entries.ManualBookAdder(audiobookDao, database = database) }

    /**
     * ADR-0053 / #854 — the tracked Work: a manual Work whose audio no source
     * carries yet. Same persistence doors as the import upsert minus the
     * Source branch — the card, the Work and the Library Entry, and NOTHING
     * that would claim audio exists.
     */
    val trackedWorks: com.slukhayka.audiobooks.data.entries.TrackedWorks
        by lazy {
            com.slukhayka.audiobooks.data.entries.TrackedWorks(
                dao = audiobookDao,
                workRelationshipsSync = workRelationshipsSync,
                writeBatchRunner = { block -> database.withTransaction { block() } },
                // #856 (T3) — the same idempotent watch door the manual action
                // uses; arming it here is what makes the watch automatic.
                watchSource = { mergeKey, workId -> sourceWatchStore.watch(mergeKey, workId) }
            )
        }

    /**
     * #857 (T4) — the external-bibliography chain: Open Library primary,
     * Google Books confined to the ISBN fallback (#858). Both providers
     * default their transport and resolve the politeness gate at CALL time,
     * so this lazy value does not depend on install order.
     */
    val bibliographyChain: com.slukhayka.audiobooks.data.bibliography.BibliographyChain
        by lazy {
            com.slukhayka.audiobooks.data.bibliography.BibliographyChain(
                primary = com.slukhayka.audiobooks.data.bibliography.OpenLibraryBibliography()
                // No fallback yet: Google Books needs a Web Transport origin
                // (#858) that this build does not configure, and a keyless GB
                // answers 429. The search door is Open Library's alone anyway.
            )
        }

    /**
     * ADR-0046 / #1286 — the ONE reading-progress module: the write path
     * (journal, finish, re-read) and the read projections (active passes and
     * «Мій рік») from the same snapshot.
     */
    val readingProgressRecorder: com.slukhayka.audiobooks.data.entries.ReadingProgressRecorder
        by lazy { com.slukhayka.audiobooks.data.entries.ReadingProgressRecorder(audiobookDao, database = database) }

    /**
     * spec-52 US28 / #1174 — «покинути книгу»: the durable mark of a book the
     * listener said they are not coming back to, and the way back from it. The
     * mark rides the book's AUDIO Readthrough, so imports that never had one
     * gain it through the deterministic id the 45->46 backfill used; the undo
     * note of what the mark took away is durable too, so a cancel restores the
     * book exactly even across a restart.
     */
    val abandonedBooks: com.slukhayka.audiobooks.data.entries.AbandonedBooks
        by lazy {
            com.slukhayka.audiobooks.data.entries.AbandonedBooks(
                dao = audiobookDao,
                listeningState = listeningState,
                undo = com.slukhayka.audiobooks.data.entries.SharedPreferencesAbandonUndo(this)
            )
        }

    /**
     * #855 (T2) — the write half of the listener's cover Override: the cover
     * lands through the ordinary cover write path and the decision is
     * remembered, so no later external claim can undo it.
     */
    val coverOverrideStore: com.slukhayka.audiobooks.data.metadata.CoverOverrideStore
        by lazy { com.slukhayka.audiobooks.data.metadata.CoverOverrideStore(audiobookDao) }

    /**
     * Spec-51 (#689) — a listener's own collections, local-first: the store is
     * backed by the same Room database, never by a network round trip.
     */
    /**
     * Spec-51 (#691) — the ONE place that decides whether public collections
     * exist. The store is created from Firebase: when Firebase is NOT
     * configured the factory returns null, so public surfaces are honestly
     * ABSENT (nothing to render, publishing refuses with "no-shared-store")
     * while the local collections above keep working fully offline.
     */
    val publicCollectionsGate: com.slukhayka.audiobooks.data.collections.PublicCollectionsGate by lazy {
        com.slukhayka.audiobooks.data.collections.PublicCollectionsGate(
            com.slukhayka.audiobooks.data.collections.FirestoreListenerCollectionsSharedStore
                .create(this)
        )
    }

    val listenerCollections: com.slukhayka.audiobooks.data.collections.ListenerCollectionsStore by lazy {
        com.slukhayka.audiobooks.data.collections.RoomListenerCollectionsStore(
            database.listenerCollectionsDao()
        )
    }

    /** #399 — process-scoped local person-bookmark module. */
    val personBookmarks: PersonBookmarks by lazy {
        PersonBookmarks(audiobookDao) { mutation ->
            when (mutation) {
                PersonBookmarkSyncMutation.Sync -> personBookmarksSync.sync()
                is PersonBookmarkSyncMutation.Remove ->
                    personBookmarksSync.remove(mutation.kind, mutation.personId)
            }
        }
    }

    private val personBookmarksSync by lazy {
        PersonBookmarksSyncController(
            personBookmarks,
            listenerIdentity,
            FirestorePersonBookmarksSyncStore.create(this),
            SharedPreferencesPendingPersonBookmarkDeletes(this)
        )
    }

    /** #290 — local personalization controls; shared upload is not part of this graph. */
    val recommendationSettings: RecommendationSettingsStore by lazy {
        RecommendationSettingsStore(this) { recommendationJournal.clear() }
    }
    internal val recommendationJournal: com.slukhayka.audiobooks.data.recommend.RecommendationJournal by lazy {
        // Deliberately absent from both Android backup allowlists.
        val prefs = getSharedPreferences("local_recommendation_shelf", MODE_PRIVATE)
        com.slukhayka.audiobooks.data.recommend.RecommendationJournal(
            read = { prefs.getString("shelf", null) },
            write = { prefs.edit().putString("shelf", it).apply() },
            owner = { listenerReviews?.currentListenerId() },
            enabled = { recommendationSettings.state.value.localPersonalizationEnabled }
        )
    }

    val recommendationPreferences: RecommendationPreferences by lazy {
        RecommendationPreferences(audiobookDao, recommendationSettings,
            onNotInterestedAccepted = { recordAchievementFact(com.slukhayka.audiobooks.data.achievements.AchievementFact.NOT_INTERESTED_CHOSEN) })
    }

    /**
     * The ONE shared metadata store behind every consumer (imports, search
     * durations, search covers, the library cover pass, 4read recovery publish)
     * — a single Firestore client wrapping the default app, or null without Firebase keys
     * (no google-services.json): every shared-cache consumer then degrades
     * to today's behaviour by contract.
     */
    val sharedMetaStore: FirestoreBookMetaStore? by lazy {
        FirestoreBookMetaStore.create(this)
    }

    /**
     * Spec-33 — the shared search-result cache. Hoisted from the
     * [SourceCatalog] construction so the #469 tap-time cross-resolve (the
     * general replacement mapping) reads and writes the SAME collective
     * channel (a fresh entry serves a tap without touching any search
     * endpoint).
     */
    val searchCache: com.slukhayka.audiobooks.data.search.SearchCache? by lazy {
        com.slukhayka.audiobooks.data.search.FirestoreSearchCache.create(this)
    }

    /**
     * spec-49 T2 (649) — the general tap-time replacement mapping
     * (ADR-0037): union-first (zero requests), one parallel volley across
     * every direct source, MergeKey match, verdict memoized with the
     * availability TTL discipline (positive 6h / negative 15m). The
     * sluhayua-only #469 door was the first case of this rule. Best-effort by
     * contract — without direct adapters or a shared store it reports no
     * match and the honest door (refusal or browser) stays.
     *
     * ADR-0037: the refusal filters at composition — the resolver's own
     * seams stay pure. The refused members leave the union read here, and
     * the shared-cache entry is filtered behind a refusal-aware view, so a
     * refused direct source can never surface from any resolution path.
     */
    val directSourceResolve: com.slukhayka.audiobooks.data.catalog.SourceReplacementMapping by lazy {
        val directAdapters = sourceAdapters.filter {
            com.slukhayka.audiobooks.data.source.SourceAccessPolicy.modeFor(it.sourceId) ==
                com.slukhayka.audiobooks.data.source.SourceAccessMode.DIRECT
        }
        com.slukhayka.audiobooks.data.catalog.SourceReplacementMapping(
            directSearches = directAdapters.associate { adapter ->
                // ADR-0037 — a refused direct source never joins the volley:
                // its search answers empty (zero requests), so a refused
                // source can never become the mapped candidate.
                val search: suspend (String) -> List<com.slukhayka.audiobooks.data.source.SourceBook> =
                    { query ->
                        if (adapter.sourceId in sourceAudioRefusal.refusedSources.value) {
                            emptyList()
                        } else {
                            // #721 — the resolver consumes the SAME
                            // search-with-feed-fallback seam the global
                            // search serves, so a source without a search
                            // endpoint is just as findable by auto-mapping.
                            sourceCatalog.searchSource(adapter, query)
                        }
                    }
                adapter.sourceId to search
            },
            union = {
                val refused = sourceAudioRefusal.refusedSources.value
                val catalog = sourceCatalog.unifiedCatalog.value
                if (refused.isEmpty()) {
                    catalog
                } else {
                    catalog.map { result ->
                        val kept = result.sources.filter { it.sourceId !in refused }
                        if (kept.size == result.sources.size) result else result.copy(sources = kept)
                    }
                }
            },
            cache = searchCache?.refusalAware(sourceAudioRefusal.refusedSources),
            workIndex = { title, author, _ ->
                workIndexRefresher.lookup(title, author)?.let { entry ->
                    com.slukhayka.audiobooks.data.catalog.SourceReplacementMapping.Match(
                        sourceId = entry.sourceId,
                        url = entry.url,
                        title = title,
                        author = author,
                        narrator = "",
                        coverImageUrl = null
                    )
                }
            },
            // #526 — the bounded sitemap-candidate lane: at most three URLs of
            // one source, each verified by ONE book-page request before it is
            // trusted; the resolver never opens more than that.
            workIndexCandidates = { title, author, _ ->
                workIndexRefresher.candidates(title, author).map { entry ->
                    com.slukhayka.audiobooks.data.catalog.SourceReplacementMapping.Match(
                        sourceId = entry.sourceId,
                        url = entry.url,
                        title = title,
                        author = author,
                        narrator = "",
                        coverImageUrl = null
                    )
                }
            },
            verifyCandidate = { match ->
                sourceCatalog.verifyIndexCandidate(match.sourceId, match.url)
            },
            // #725 — a session-backed BROWSER match is usable only while the
            // listener's first-party session exists (ADR-0037 amendment).
            sessionAlive = { sourceId ->
                val home = com.slukhayka.audiobooks.data.source.SourceRegistry
                    .facts(sourceId)?.homeUrl.orEmpty()
                home.isNotBlank() && com.slukhayka.audiobooks.ui.catalog.hasUsableSourceSession(
                    com.slukhayka.audiobooks.data.source.AndroidSourceCookieProvider.cookieFor(home)
                )
            }
        )
    }

    /**
     * The local Work index: sitemap URLs (audiobook.co.ua, chytaylo,
     * sluhay.com) plus catalogue-card enumeration for the sources without a
     * book sitemap (knigi-online, sound-books, sluhayua), persisted between
     * launches under the catalog TTL. Consulted by [directSourceResolve] with
     * zero requests.
     */
    val workIndexRefresher: com.slukhayka.audiobooks.data.catalog.WorkIndexRefresher by lazy {
        val cards = HashMap<String, com.slukhayka.audiobooks.data.catalog.WorkIndexRefresher.CardSource>()
        for (sourceId in listOf("knigionline", "soundbooks", "sluhayua")) {
            cards[sourceId] = com.slukhayka.audiobooks.data.catalog.WorkIndexRefresher.CardSource { limit ->
                sourceAdapters.firstOrNull { it.sourceId == sourceId }?.fetchCatalog(limit).orEmpty()
            }
        }
        com.slukhayka.audiobooks.data.catalog.WorkIndexRefresher(
            fetcher = HttpFetcher(),
            store = com.slukhayka.audiobooks.data.catalog.WorkIndexStore(
                java.io.File(filesDir, "work_index.tsv")
            ),
            cardSources = cards,
            // #725 — sluhay's book sitemap is session-bound (Cloudflare): the
            // ONE shared host-aware provider reads the live WebView cookie
            // just-in-time; without a session the carrier contributes nothing.
            // ADR-0039 §8 traffic: one request per source per catalog TTL.
            cookieProvider = com.slukhayka.audiobooks.data.source.AndroidSourceCookieProvider,
            // #526 — ETag/Last-Modified of the sitemap lane survive a restart,
            // so the post-TTL sweep is conditional and a 304 extends the index.
            validatorStore = com.slukhayka.audiobooks.data.catalog.SitemapValidatorStore(
                java.io.File(filesDir, "sitemap_validators.tsv")
            )
        )
    }

    /**
     * ADR-0042 §1 — the persisted last availability verdict per Work, so the
     * library card keeps showing the honest state (and its time) across
     * restarts. Local and never synced, like the refusal.
     */
    val libraryAvailabilityStore: com.slukhayka.audiobooks.data.availability.LibraryAvailabilityStore by lazy {
        com.slukhayka.audiobooks.data.availability.LibraryAvailabilityStore(this)
    }

    /**
     * Spec-601 T3/T5 — the listener-submission seam: verification is the
     * player-verdict gate, the policy the anti-spam door, the publisher the
     * shared-base writer. A missing shared base (no Firebase keys) keeps the
     * local import alive and disables publication honestly.
     */
    val submissionVerification: com.slukhayka.audiobooks.data.ingest.SubmissionVerification by lazy {
        com.slukhayka.audiobooks.data.ingest.SubmissionVerification()
    }
    val submissionPolicy: com.slukhayka.audiobooks.data.ingest.SubmissionPolicy? by lazy {
        sharedMetaStore?.let {
            com.slukhayka.audiobooks.data.ingest.SubmissionPolicy(it, submissionVerification)
        }
    }
    val submissionPublisher: com.slukhayka.audiobooks.data.ingest.SubmissionPublisher? by lazy {
        sharedMetaStore?.let { store ->
            submissionPolicy?.let {
                com.slukhayka.audiobooks.data.ingest.SubmissionPublisher(store, it)
            }
        }
    }
    val listenerSubmissionFlow: com.slukhayka.audiobooks.data.ingest.ListenerSubmissionFlow by lazy {
        com.slukhayka.audiobooks.data.ingest.ListenerSubmissionFlow(
            fetchMetadata = { url ->
                // Spec-53 T2 — the in-app NewPipe engine; the yt-dlp binary
                // is no longer on the listener path.
                com.slukhayka.audiobooks.data.source.NewPipeMetadata.fetchMetadataJson(url)
            },
            importYouTube = { url, metadataJson, channelId, edits, selectedWatchUrls ->
                val imported = kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    libraryImport.importSubmittedYouTube(
                        url,
                        metadataJson,
                        channelId,
                        titleOverride = edits?.title,
                        authorOverride = edits?.author,
                        narratorOverride = edits?.narrator,
                        selectedWatchUrls = selectedWatchUrls,
                        // #1051 — the listener's own chapter order, carried in
                        // the preview edits beside their other corrections.
                        explicitOrder = edits?.chapterOrder
                    )
                }
                com.slukhayka.audiobooks.data.ingest.ListenerSubmissionFlow.ImportOutcome(
                    result = when (imported.result) {
                        LibraryImport.SubmittedImportResult.IMPORTED ->
                            com.slukhayka.audiobooks.data.ingest.ListenerSubmissionFlow.ImportResult.IMPORTED
                        LibraryImport.SubmittedImportResult.ALREADY_ADDED ->
                            com.slukhayka.audiobooks.data.ingest.ListenerSubmissionFlow.ImportResult.ALREADY_ADDED
                        LibraryImport.SubmittedImportResult.METADATA_FAILED ->
                            com.slukhayka.audiobooks.data.ingest.ListenerSubmissionFlow.ImportResult.METADATA_FAILED
                        LibraryImport.SubmittedImportResult.NO_PLAYABLE_TRACKS ->
                            com.slukhayka.audiobooks.data.ingest.ListenerSubmissionFlow.ImportResult.NO_PLAYABLE_TRACKS
                    },
                    bookId = imported.bookId,
                    sourceId = imported.sourceId
                )
            },
            fetchTgIdentity = { url ->
                val fetchUrl = com.slukhayka.audiobooks.data.ingest.tgPreviewFetchUrl(url)
                if (fetchUrl == null) {
                    null
                } else {
                    val html = runCatching { HttpFetcher().getText(fetchUrl) }.getOrNull()
                    val detail = html?.let { body ->
                        runCatching {
                            sourceAdapters.filterIsInstance<TgPreviewSourceAdapter>().first()
                                .parseCapturedPage(body, url)
                        }.getOrNull()
                    }
                    detail?.let {
                        com.slukhayka.audiobooks.data.ingest.ListenerSubmissionFlow.TgIdentity(
                            title = it.title,
                            author = it.author.takeIf { value -> value.isNotBlank() },
                            narrator = it.narrator.takeIf { value -> value.isNotBlank() },
                            coverUrl = it.coverImageUrl,
                            description = it.description.takeIf { value -> value.isNotBlank() }
                        )
                    }
                }
            },
            publisher = submissionPublisher,
            verification = submissionVerification,
            // Spec-53 T5 — the TG post also becomes MY card, watched for a
            // direct source; the metadata-only publication stands either way.
            importWatchingTelegram = { url, identity ->
                val imported = libraryImport.importWatchingTelegram(
                    url = url,
                    title = identity.title,
                    author = identity.author,
                    narrator = identity.narrator,
                    coverUrl = identity.coverUrl,
                    description = identity.description
                )
                val mergeKey = MergeKey.keyFor(identity.title.trim(), identity.author.orEmpty())
                val workId = mergeKey
                    .takeIf { it.isNotBlank() }
                    ?.let { audiobookDao.findWorkByMergeKey(it)?.id ?: it }
                    .orEmpty()
                com.slukhayka.audiobooks.data.ingest.ListenerSubmissionFlow.WatchingImport(
                    bookId = imported.bookId,
                    mergeKey = mergeKey,
                    workId = workId
                )
            },
            watchSource = { mergeKey, workId -> sourceWatchStore.watch(mergeKey, workId) },
            // Spec-53 T8 — offline is a queue, not a failure.
            isOnline = { isNetworkAvailable() },
            // Spec-53 T3 — restart-safe submission states (multi-slot).
            store = com.slukhayka.audiobooks.data.ingest.RoomSubmissionStateStore(audiobookDao),
            remainingToday = {
                val policy = submissionPolicy
                val uid = listenerIdentity.current()?.uid
                if (policy != null && !uid.isNullOrBlank()) policy.remainingToday(uid) else Int.MAX_VALUE
            },
            submitterId = { listenerIdentity.current()?.uid },
            // #1487 (slice 1) — a book page of a registered source: the host is
            // the ADR-0038 registry's (`sourceIdForUrl`), the page is imported
            // through the SAME door as a search result (fetchBookPage →
            // MergeKey upsert), and the listener's paste is an explicit save.
            resolveKnownSource = { url ->
                com.slukhayka.audiobooks.data.ingest.KnownSourceLinkResolver.resolve(url) {
                    com.slukhayka.audiobooks.data.source.sourceIdForUrl(it)
                }
            },
            importKnownSource = { link ->
                var isNew = false
                val entity = runCatching {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                        libraryImport.importFromSourceUrl(
                            link.sourceId,
                            link.url,
                            origin = com.slukhayka.audiobooks.data.entries.LibraryEntryOrigin.EXPLICIT_SAVE,
                            onNewBookImported = { isNew = true }
                        )
                    }
                }.getOrNull()
                // Null = the ordinary source door imported nothing (page has no
                // playable chapters / source refused); the flow turns that into
                // Refused(IMPORT_FAILED) instead of inventing a card.
                entity?.let {
                    com.slukhayka.audiobooks.data.ingest.ListenerSubmissionFlow.ImportOutcome(
                        result = if (isNew) {
                            com.slukhayka.audiobooks.data.ingest.ListenerSubmissionFlow.ImportResult.IMPORTED
                        } else {
                            com.slukhayka.audiobooks.data.ingest.ListenerSubmissionFlow.ImportResult.ALREADY_ADDED
                        },
                        bookId = it.id,
                        sourceId = link.sourceId
                    )
                }
            },
            // #1487 (slice 2) — ONE request for a page of an unknown host,
            // through the SAME politeness gate (the gate serves arbitrary
            // hosts; `HttpFetcher` only routes REGISTERED source hosts itself),
            // with a hard 2 MB byte cap before the parser ever sees the body.
            probePage = { url ->
                suspend fun boundedRead(): String? = runCatching {
                    com.slukhayka.audiobooks.data.source.HttpFetcher().getTextBounded(
                        url,
                        com.slukhayka.audiobooks.data.ingest.BookPageProbe.MAX_HTML_BYTES
                    )
                }.getOrNull()?.takeIf { it.isNotBlank() }
                val gate = com.slukhayka.audiobooks.data.source.SourceGateProvider.current
                val html = if (gate == null) {
                    runCatching { boundedRead() }.getOrNull()
                } else {
                    when (
                        val outcome = gate.run(
                            url,
                            com.slukhayka.audiobooks.data.source.SourceRequestClass.LISTENER_ACTION,
                            0L,
                            canWait = true
                        ) { boundedRead() }
                    ) {
                        is com.slukhayka.audiobooks.data.source.GateOutcome.Fresh -> outcome.value
                        is com.slukhayka.audiobooks.data.source.GateOutcome.Fetched -> outcome.value
                        else -> null
                    }
                }
                if (html.isNullOrBlank()) {
                    null
                } else {
                    com.slukhayka.audiobooks.data.ingest.BookPageProbe.parse(html, url)
                }
            },
            importProbedPage = { page ->
                var isNew = false
                val entity = runCatching {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                        libraryImport.importProbedPage(
                            page.toSourceBookDetail(),
                            onNewBookImported = { isNew = true }
                        )
                    }
                }.getOrNull()
                entity?.let {
                    com.slukhayka.audiobooks.data.ingest.ListenerSubmissionFlow.ImportOutcome(
                        result = if (isNew) {
                            com.slukhayka.audiobooks.data.ingest.ListenerSubmissionFlow.ImportResult.IMPORTED
                        } else {
                            com.slukhayka.audiobooks.data.ingest.ListenerSubmissionFlow.ImportResult.ALREADY_ADDED
                        },
                        bookId = it.id,
                        sourceId = com.slukhayka.audiobooks.data.source.UNKNOWN_SOURCE_ID
                    )
                }
            }
        )
    }


    /**
     * Spec-53 T8 — the honest connectivity read behind the deferred
     * submission queue. A missing service (tests, stripped builds) reads as
     * online, so the queue never blocks on a permission the app cannot see.
     */
    private fun isNetworkAvailable(): Boolean {
        val manager = getSystemService(android.net.ConnectivityManager::class.java) ?: return true
        val network = manager.activeNetwork ?: return false
        val capabilities = manager.getNetworkCapabilities(network) ?: return false
        return capabilities.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /**
     * #431 — one clean, cookie-free transport check shared by every recovered
     * 4read profile. A successful local WebView session is never itself a
     * reason to publish its URLs to another listener.
     */
    val sourceContentAssessments by lazy {
        com.slukhayka.audiobooks.data.metadata.SourceContentAssessmentStore(this)
    }

    private val cleanProfileProber: CleanProfileProber by lazy {
        val fetcher = HttpFetcher()
        CleanProfileProber { url, headers ->
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val result = fetcher.getSizedStreamResult(url, headers)
                result.sizedStream?.stream?.use { stream ->
                    if (com.slukhayka.audiobooks.data.metadata.cleanProfilePayloadPresent(stream)) {
                        CleanProfileProbeVerdict.PLAYABLE
                    } else {
                        CleanProfileProbeVerdict.UNAVAILABLE
                    }
                }
                    ?: if (result.status == 403 || result.status == 404) {
                        CleanProfileProbeVerdict.BLOCKED
                    } else {
                        CleanProfileProbeVerdict.UNAVAILABLE
                    }
            }
        }
    }

    internal val verifiedSourceProfilePublisher: VerifiedSourceProfilePublisher by lazy {
        VerifiedSourceProfilePublisher(sharedMetaStore, cleanProfileProber, contentAssessments = sourceContentAssessments)
    }

    internal val verifiedSourceProfileReader: VerifiedSourceProfileReader by lazy {
        VerifiedSourceProfileReader(sharedMetaStore, cleanProfileProber, contentAssessments = sourceContentAssessments)
    }

    /**
     * Spec-40 #277 (#278, #280) — listener reviews of a Work over Firestore
     * (`book_reviews`, keyed `${workId}_${uid}`). Null without Firebase keys
     * (no google-services.json): the book page then simply shows no «Відгуки»
     * block — degrade-never by contract.
     */
    val listenerReviews: FirestoreListenerReviewsStore? by lazy {
        FirestoreListenerReviewsStore.create(this)
    }

    /**
     * #739 — the bounded, TTL'd pass that fills the local listener aggregate
     * of the library rating from the shared reviews. Null-store (no Firebase
     * keys) simply means no pass runs and the rating stays source-only.
     */
    val libraryRatingRefresh: com.slukhayka.audiobooks.data.reviews.LibraryRatingRefresh by lazy {
        com.slukhayka.audiobooks.data.reviews.LibraryRatingRefresh(
            dao = database.audiobookDao(),
            reviews = listenerReviews
        )
    }

    /**
     * #522 — the collective catalogue lane. The transport is null without
     * Firebase keys: publishing and the delta then simply do not run, and the
     * local mirror keeps working.
     */
    private val collectiveCardStore: com.slukhayka.audiobooks.data.collective.CollectiveCardStore? by lazy {
        com.slukhayka.audiobooks.data.collective.FirestoreCollectiveCardStore.create(this)
    }

    /** #522 — offers a verified direct-source book's public card to the lane. */
    val collectiveCatalogPublisher: com.slukhayka.audiobooks.data.collective.CollectiveCatalogPublisher by lazy {
        com.slukhayka.audiobooks.data.collective.CollectiveCatalogPublisher(
            store = collectiveCardStore,
            book = { id -> database.audiobookDao().getAudiobookById(id)?.toAudiobookEntity() },
            sources = { id -> database.audiobookDao().getSourcesForBookSync(id) }
        )
    }

    /** #522 — the bounded cursor delta that mirrors other installs' cards. */
    val collectiveDeltaSync: com.slukhayka.audiobooks.data.collective.CollectiveDeltaSync by lazy {
        com.slukhayka.audiobooks.data.collective.CollectiveDeltaSync(
            store = collectiveCardStore,
            apply = { card -> sourceCatalog.applyCollectiveCard(card) != null },
            cursorStore = com.slukhayka.audiobooks.data.collective
                .SharedPreferencesCollectiveSyncCursorStore(this)
        )
    }

    /**
     * #523 — stale-while-revalidate over the collective Огляд blocks: the
     * persisted block answers instantly, and only a lease owner refreshes a
     * stale one through ONE source page.
     */
    /**
     * #1238 — the cross-device refresh lease. The transport is null without
     * Firebase keys: the object then always answers Unavailable, and the lane
     * degrades to the local stale-while-revalidate behaviour above.
     */
    private val collectiveSharedLease: com.slukhayka.audiobooks.data.collective.CollectiveSharedLease by lazy {
        com.slukhayka.audiobooks.data.collective.CollectiveSharedLease(
            com.slukhayka.audiobooks.data.collective.FirestoreCollectiveSharedLeaseStore.create(this)
        )
    }

    val collectiveFeedRefresh: com.slukhayka.audiobooks.data.collective.CollectiveFeedRefresh by lazy {
        com.slukhayka.audiobooks.data.collective.CollectiveFeedRefresh(
            store = com.slukhayka.audiobooks.data.collective.RoomCollectiveFeedBlockStore(
                database.audiobookDao()
            ),
            lease = com.slukhayka.audiobooks.data.collective.InMemoryCollectiveRefreshLease(),
            fetch = { blockKey ->
                val ref = com.slukhayka.audiobooks.data.collective.parseCollectiveBlockKey(blockKey)
                if (ref == null) {
                    com.slukhayka.audiobooks.data.collective.CollectiveRefreshOutcome.Empty
                } else {
                    sourceCatalog.collectiveBlockFetch(ref.sourceId, ref.kind)
                }
            },
            // #1238 — sharing is fenced: the owner publishes under its lease
            // grant, so a stale owner cannot overwrite the owner that took over.
            // The old unconditional `putBlock` hook is deliberately NOT wired:
            // with a lease configured it would bypass the fence.
            sharedLease = collectiveSharedLease
        )
    }

    /** #530 — the lightweight identity (title, author) of one book row. */
    suspend fun bookIdentity(bookId: String): Pair<String, String>? =
        database.audiobookDao().getAudiobookById(bookId)?.let { row ->
            val book = row.toAudiobookEntity()
            book.title to book.author
        }

    /**
     * #532 — the bundled cold-start seed, imported ONCE per install through
     * the ordinary merge-on-write path: a clean start shows a local «Огляд»
     * with no Firestore and no Source request.
     */
    val coldStartSeed: com.slukhayka.audiobooks.data.collective.ColdStartSeed by lazy {
        com.slukhayka.audiobooks.data.collective.ColdStartSeed(
            importer = com.slukhayka.audiobooks.data.collective.CatalogSeedImporter { entry ->
                // #532 — the seed must land in the LISTENER'S LIBRARY, not only
                // in the catalogue Mirror: both Огляд and Медіатека are
                // library-first (ADR-0041), so a Mirror-only row renders
                // nowhere (measured on-device: 23/23 imported, 0 visible).
                // upsertCatalogBook writes the library row from the card's own
                // public facts, with no network.
                val book = com.slukhayka.audiobooks.data.catalog.CatalogBook(
                    id = "seed-${entry.sourceId}-" +
                        Integer.toHexString(entry.sourceUrl.hashCode()),
                    title = entry.title,
                    author = entry.author,
                    url = entry.sourceUrl,
                    coverImageUrl = entry.coverUrl,
                    seriesTitle = entry.seriesTitle,
                    seriesIndex = entry.seriesIndex,
                    // ADR-0014 honest numbers: the card's claimed duration is
                    // NOT the real one (measured on-device: card said 28:53
                    // while the stream ran ~1 min). Writing the claim marks the
                    // row as "duration known", and DurationEnrichment then
                    // SKIPS it (it only fills books without a known duration) —
                    // so the lie would be permanent. 0 = unknown, and the
                    // enrichment fills the measured value.
                    totalDurationSeconds = 0L,
                    mergeKey = com.slukhayka.audiobooks.data.merge.MergeKey
                        .keyFor(entry.title, entry.author),
                    narrator = entry.narrator
                )
                val landed = libraryImport.upsertCatalogBook(book) != null
                // The Mirror claim rides along for discovery surfaces.
                sourceCatalog.applyCollectiveCard(entry)
                landed
            },
            // #1723 — the asset is parsed by the startup batch on IO, not while
            // this lazy is constructed on the main thread. runOnce() checks the
            // flag first, so a seeded install never awaits or re-parses it.
            seedLoader = {
                runCatching { startupValues.await().coldStartSeed }.getOrDefault(emptyList())
            },
            flag = com.slukhayka.audiobooks.data.collective.PrefsColdStartSeedFlag(this)
        )
    }

    /**
     * #528 — the repeatable pass that repairs chapter durations a short
     * interstitial already poisoned. Database-only: no probing on the start
     * path. #1723 — it owns no preferences at all: the old unused flag file was
     * still a synchronous disk read while this lazy was built on main.
     */
    val chapterDurationRepair: com.slukhayka.audiobooks.data.duration.ChapterDurationRepair by lazy {
        com.slukhayka.audiobooks.data.duration.ChapterDurationRepair(
            dao = database.audiobookDao(),
        )
    }

    /** #530 — the bounded cooldown records of failed Sources. */
    val sourceCooldownStore: com.slukhayka.audiobooks.data.editions.SourceCooldownStore by lazy {
        com.slukhayka.audiobooks.data.editions.SourceCooldownStore(
            java.io.File(filesDir, "source_cooldown.tsv")
        )
    }

    /** #530 — the ordered fallback offer of #519's action (zero requests). */
    val catalogFallbackOffer: com.slukhayka.audiobooks.data.editions.CatalogFallbackOffer by lazy {
        com.slukhayka.audiobooks.data.editions.CatalogFallbackOffer(
            dao = database.audiobookDao(),
            cooldown = sourceCooldownStore
        )
    }

    /** #527 — the persisted live download-permission verdicts (fail closed). */
    val sourceDownloadPermissions: com.slukhayka.audiobooks.data.source.SourceDownloadPermissionStore by lazy {
        com.slukhayka.audiobooks.data.source.SourceDownloadPermissionStore(
            java.io.File(filesDir, "download_permissions.tsv")
        )
    }

    /**
     * #527 — the ONE live rules check of the download gate: it reads a
     * source's robots.txt (one BACKGROUND request per declared source per
     * TTL) and records the verdict for the media path. Best-effort: a failed
     * or blank fetch never fabricates permission.
     */
    val sourceDownloadPermissionRefresh: com.slukhayka.audiobooks.data.source.SourceDownloadPermissionRefresh by lazy {
        com.slukhayka.audiobooks.data.source.SourceDownloadPermissionRefresh(
            fetcher = HttpFetcher(),
            store = sourceDownloadPermissions
        )
    }

    /** #527 — the shared block lane's transport (null without Firebase keys). */
    private val collectiveBlockStore: com.slukhayka.audiobooks.data.collective.CollectiveBlockStore? by lazy {
        com.slukhayka.audiobooks.data.collective.FirestoreCollectiveBlockStore.create(this)
    }

    /** #527 — mirrors other installs' observed blocks into the local snapshots. */
    val collectiveBlockSync: com.slukhayka.audiobooks.data.collective.CollectiveBlockSync by lazy {
        com.slukhayka.audiobooks.data.collective.CollectiveBlockSync(
            store = collectiveBlockStore,
            local = com.slukhayka.audiobooks.data.collective.RoomCollectiveFeedBlockStore(
                database.audiobookDao()
            ),
            cursorStore = com.slukhayka.audiobooks.data.collective
                .SharedPreferencesCollectiveBlockSyncCursorStore(this)
        )
    }

    /**
     * ADR-0023 (#348) — the narration-ratings store («Оцінка начитки»).
     * Null without Firebase keys: the rating UI simply does not render.
     */
    val narrationRatings: com.slukhayka.audiobooks.data.reviews.NarrationRatingsStore? by lazy {
        FirestoreNarrationRatingsStore.create(this)?.let { delegate ->
            com.slukhayka.audiobooks.data.reviews.AcceptedNarrationRatingsStore(delegate) { rating ->
                val id = com.slukhayka.audiobooks.data.reviews.NarrationRatingCodec.documentId(
                    rating.workId, rating.uid, rating.editionId
                )
                achievementRecorder.captureAcceptedReview("edition_ratings/$id")
            }
        }
    }

    /** ADR-0002: one Listening State Store shared by the player and the ViewModel. */
    val listeningState: ListeningStateStore by lazy { ListeningStateStore(database.audiobookDao()) }

    private val achievementScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val achievementStore: com.slukhayka.audiobooks.data.achievements.RoomAchievementStore by lazy {
        com.slukhayka.audiobooks.data.achievements.RoomAchievementStore(database.achievementDao())
    }

    /**
     * #705 (T7) — whether the listener chose to make their showcase public.
     * Separate from [achievementStore] on purpose: the pins are achievement
     * state, the consent is a decision about the network, and the two are
     * written at different moments (the second only after a write succeeded).
     */
    val showcaseConsent: com.slukhayka.audiobooks.data.achievements.ShowcaseConsentStore by lazy {
        com.slukhayka.audiobooks.data.achievements.ShowcaseConsentStore(this)
    }
    private val achievementRecorder by lazy {
        com.slukhayka.audiobooks.data.achievements.AchievementRecorder(achievementScope,
            achievementStore, listeningState::recordActualListeningTime,
            { android.util.Log.w("Achievements", "local progress write will retry", it) },
            // #1574 — the ONE pull after a real progress write; nothing watches
            // the DAO hot any more.
            onWritten = { achievements.refresh() })
    }

    /**
     * F18 — the day sequence the «Досягнення» screen's current-week strip
     * draws. It is the SAME sequence the rhythm awards read, parsed by the same
     * function ([com.slukhayka.audiobooks.data.achievements.ListeningRhythm.of]),
     * so the strip can never light up a day the awards do not count.
     */
    val achievementDays: Flow<List<ListeningRhythm.Day>> by lazy {
        database.achievementDao().observeListeningDays().map { rows ->
            rows.mapNotNull {
                ListeningRhythm.of(it.dateIso, it.verifiedListenedMillis)
            }
        }
    }

    val achievements by lazy {
        com.slukhayka.audiobooks.data.achievements.AchievementEngine(
            com.slukhayka.audiobooks.data.achievements.AchievementSnapshotSource(
                database.achievementDao(), achievementStore,
                com.slukhayka.audiobooks.data.source.SourceRegistry.ids(),
                // #1174 (друга смуга): «Не кидаю» reads the LIVE marks through
                // the mark owner's own flow, so the award, the library badge and
                // the book page answer "is this book abandoned?" with one
                // answer — and a mark only the database still carries (a
                // completion that arrived from another device) cannot close the
                // award for good.
                abandonedBookIds = abandonedBooks.observeLiveAbandonedBookIds(),
                // #701 (US37, US38) — the curated lists are assets, so the
                // composition hands them over as data. «Усі двері» needs no
                // extra wiring: the registry ids above already carry the doors,
                // and the default scam reader is the registry's own answer.
                // #1723 — the lists come from the startup batch on IO; the
                // provider reads them at match time, so building the engine on
                // main never opens an asset.
                curatedCollectionsProvider = {
                    completedStartupValues()?.collectionLists.orEmpty()
                },
                curatedUniversesProvider = {
                    completedStartupValues()?.universeLists.orEmpty()
                }), achievementStore,
            onFailure = { android.util.Log.w("Achievements", "local evaluation will retry", it) })
    }
    fun recordAcceptedReview(review: com.slukhayka.audiobooks.data.reviews.ListenerReview) {
        val id = com.slukhayka.audiobooks.data.reviews.ListenerReviewCodec.documentId(review.workId, review.uid)
        achievementRecorder.captureAcceptedReview("book_reviews/$id")
    }

    /** Enqueue a real acceptance without tying its persistence to the screen coroutine. */
    fun recordAchievementFact(fact: com.slukhayka.audiobooks.data.achievements.AchievementFact) {
        achievementRecorder.captureFact(fact)
    }

    /**
     * #1174 (друга смуга) — завершення книги знімає позначку «покинуто».
     *
     * The completion moment is the last one that can see the mark, so
     * [com.slukhayka.audiobooks.data.entries.AbandonedBooks.finish] captures
     * the «завершив після покинутого» fact BEFORE it rewrites the pass. That
     * capture goes through the store rather than the recorder's in-memory FIFO
     * on purpose: the row it talks about stops proving the fact the instant it
     * is written, so an ordering that only survives inside the process is not
     * enough here. One insert in a background coroutine costs nothing on the
     * completion path, and the FIFO stays what ADR-0060 made it — the carrier
     * for facts observed in player callbacks.
     */
    private fun clearAbandonMarkOnCompletion(bookId: String) {
        achievementScope.launch {
            runCatching {
                abandonedBooks.finish(bookId) {
                    achievementStore.recordFact(
                        com.slukhayka.audiobooks.data.achievements.AchievementFact.FINISHED_AFTER_ABANDON
                    )
                }
                // #1574 — direct store write, so it is its own explicit pull
                // (the recorder callback only covers queued writes).
                achievements.refresh()
            }.onFailure {
                // The completion itself has happened; only this write failed.
                // The badge stays hidden for a finished book either way, so the
                // listener sees nothing wrong — the log is where a stale mark
                // can be told from one that was taken away.
                android.util.Log.w("Achievements", "позначку «покинуто» не знято: $bookId", it)
            }
        }
    }

    /**
     * ADR-0051 (spec-43 T6): the visible switch of Progress Sync. Q24 keeps it
     * off until consent is stored, preserving existing saved choices.
     */
    val progressSyncSettings: ProgressSyncSettingsStore by lazy {
        ProgressSyncSettingsStore(this)
    }

    /**
     * ADR-0051 (spec-43 T6) — Progress Sync: pull before a resume, throttled
     * push at every save point, only under a real cloud profile (`local-…`
     * bootstraps never upload). Null Firestore store inside makes both paths
     * no-ops — degrade-never.
     */
    val progressSync: ProgressSyncController by lazy {
        ProgressSyncController(
            identity = listenerIdentity,
            mirror = listeningState,
            store = FirestoreListenerProgressSyncStore.create(this),
            ledger = SharedPreferencesProgressSyncLedger(this),
            isEnabled = { progressSyncSettings.enabled.value }
        )
    }

    /**
     * #581 W0.3 (ADR-0034) — the Work-relationship sync writer: Library
     * Entries and tombstones mirror to the `work_relationships` collection
     * the web reads. Same explicit-consent switch as Progress Sync (Q24,
     * ADR-0051); null store without Firebase keys makes it a no-op —
     * degrade-never.
     */
    val workRelationshipsSync: WorkRelationshipsSync by lazy {
        WorkRelationshipsSync(
            identity = listenerIdentity,
            store = FirestoreWorkRelationshipsStore.create(this),
            isEnabled = { progressSyncSettings.enabled.value }
        )
    }

    /**
     * Spec-38 T2 (#254): the persisted privacy choice — the settings screen
     * reads and writes it, startup installs it into [TransportPrivacy]. The
     * store itself is dumb; the route decision lives behind the door.
     */
    val privacySettings: PrivacySettingsStore by lazy {
        SharedPreferencesPrivacySettingsStore(this)
    }

    /**
     * Spec-40 #275 (t1): the silent listener identity — bootstraps itself on
     * first launch (anonymous auth elevated with generated credentials) and
     * answers ⚙️ Профіль. Without Firebase keys (no google-services.json)
     * it degrades to a local-only profile, so ⚙️ Профіль works everywhere.
     */
    val listenerIdentity: ListenerIdentity by lazy {
        FirebaseListenerIdentity.create(this)
            ?: LocalOnlyIdentity(SharedPreferencesLocalCredentialStore(this))
    }

    /**
     * Every verified source behind the adapter seam (spec-10 T4 + spec-13 T2).
     * sluhay (WebView-pattern, spec-13) joins now that its adapter parses the
     * captured page + fetches the inline playlist with the source Referer.
     * Spec-42 #427 — one shared host-aware Cookie provider replaces repeated
     * per-adapter lambdas: it reads the Cookie header just-in-time for the
     * concrete request host (never copying a cookie from one host to another).
     * The provider reads from the WebView's jar; JVM fixture tests wire a
     * fake via the same interface so no WebView is needed there.
     */
    internal val sourceAdapters: List<SourceAdapter> by lazy {
        // Spec-42 #427 — single shared host-aware cookie provider (no per-adapter lambdas).
        val sharedCookies = com.slukhayka.audiobooks.data.source.AndroidSourceCookieProvider
        listOf(
            FourReadAdapter(cookieProvider = sharedCookies),
            SoundBooksAdapter(),
            AudiobookMp3Adapter(),
            LihtarAdapter(),
            SluhayuaAdapter(),
            SluhayAdapter(cookieProvider = sharedCookies),
            // ADR-0038 — the same adapter, the sibling site: sluhayknigi.com
            // shares the DLE/playerjs machinery (spec-13); its own Referer
            // and cookie jar ride the SluhaySite config.
            SluhayAdapter(
                fetcher = HttpFetcher(referer = "https://sluhayknigi.com/"),
                site = SluhaySite(sourceId = "sluhayknigi", origin = "https://sluhayknigi.com"),
                cookieProvider = sharedCookies
            ),
            // Spec-47 T5 — audiobook.co.ua joins the registry (T1 verdict PASS,
            // server-fetch): its new feed feeds the «Новинки» rail, its
            // sitemap enumeration joins the union, and the adapter's search()
            // is the T1-measured honest empty (no server-side filtering).
            AudiobookCoUaAdapter(),
            // Spec-47 T3/T5 — chytaylo.com.ua joins the registry (T1 verdict
            // PASS, Next.js SSR): the /audiobooks listing feeds the union and
            // the new-arrivals rail, and its search() is the measured honest
            // empty (the site filters nothing server-side).
            ChytayloAdapter(),
            // Spec-47 T4/T5 — ukrainianaudiobooks.com joins the registry as a
            // WebView-pattern source (T1 verdict GATED — Cloudflare): its feed
            // hydrates through the live session cookies, discovery rides the
            // browser surface, and the import door works through the
            // captured-page seam (ADR-0006). In release builds the browser
            // door stays closed (ADR-0027) — the profile says so.
            UkrainianaudiobooksAdapter(cookieProvider = sharedCookies),
            // Spec-45 (#405) T2 (#490): the English source — catalogue/search
            // cards surface in the union and global search next to the
            // Ukrainian ones (book pages are T3 #491).
            LibriVoxAdapter(),
            // Spec-50 T4 — knigi-online.com.ua joins the registry (T1 verdict
            // PASS, server-fetch): its sitemap enumeration joins the union
            // and the AudioIgniter playlist feeds real chapters.
            KnigiOnlineAdapter(),
            // Spec-50 T4 — chitaka.com.ua joins the registry (T1 verdict
            // PASS, server-fetch): the /audioknigi/ listing feeds the union;
            // single-file books ride one chapter each (audio-only boundary).
            ChitakaAdapter(),
            // ADR-0035 / #606: the Telegram public-preview adapter — NOT a
            // browsable catalogue source (search/new are honestly empty); it
            // rides the captured-page seam so the submission door finds it
            // by sourceId without a downcast. A RED prototype verdict keeps
            // it metadata-only until playback without login is proven.
            TgPreviewSourceAdapter()
        )
    }

    /** Library Import: the five import doors + rescan over the shared adapters. */
    val libraryImport: LibraryImport by lazy {
        LibraryImport(
            database.audiobookDao(),
            this,
            sourceAdapters,
            popularityAssertionStore = PopularityAssertionStore(database.audiobookDao()),
            // Spec-26 T8 (#182): a new imported book whose series belongs to
            // a cached universe immediately re-validates that universe's
            // chain (cheap — one resolve) and spreads the update through the
            // shared base. Best-effort and silent — the import itself never
            // depends on it.
            onWorkImported = { workId ->
                runCatching { seriesUniverses.validateChainFor(workId) }
                // #522 — a verified import offers its public card to the
                // collective lane; best-effort, never blocks the import.
                runCatching { collectiveCatalogPublisher.publishVerified(workId) }
            },
            // Spec-32 T2/T3 (#232/#233): a resolved page writes its full
            // profile to the shared base (the next listener skips the page
            // fetch), and a card import reads a fresh profile back instead of
            // fetching. Null without Firebase keys: imports behave as before.
            profileStore = sharedMetaStore,
            verifiedProfileReader = verifiedSourceProfileReader,
            // #581 W0.3 — an imported Work mirrors as an `entry` row for the
            // web Медіатека (best-effort, silent on failure).
            workRelationshipsSync = workRelationshipsSync,
            // #618 — every local Edition's writes ride ONE Room transaction:
            // an injected failure rolls the whole Edition back instead of
            // leaving a half-written card (and its promoted files are removed).
            writeBatchRunner = { block -> database.withTransaction { block() } },
            onChapterOrderCommitted = { bookId, ids ->
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    playerManager.commitChapterOrder(bookId, ids)
                }
            },
            onChapterStructureCommitted = { repaired ->
                val playable = sourceCatalog.getPlayableChapters(repaired.id)
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    playerManager.clearCommittedChapterOrder(repaired.id)
                    if (playerManager.playerState.value.currentBook?.id == repaired.id) {
                        playerManager.loadAndPlayBook(
                            book = repaired,
                            chapters = playable.map { it.chapter },
                            playable = playable,
                            initialChapterIndex = 0,
                            initialPositionSeconds = 0,
                            autoPlay = false,
                            expectedChapterStructureVersion = playerManager.chapterStructureVersion(repaired.id)
                        )
                    }
                }
            }
        )
    }

    // Spec-45 (#405) T6 (#494): the persisted content-language preference —
    // the ONE source every content surface reads. SourceCatalog filters its
    // ephemeral surfaces on this flow, and the ViewModel feeds the persisted
    // WorkFeed Pager with it (both react live to a change).
    val contentLanguagePrefs: ContentLanguagePrefs by lazy { ContentLanguagePrefs(this) }

    /** ADR-0037 (spec-49 T1): the personal Source Audio Refusal preference. */
    val sourceAudioRefusal: SourceAudioRefusal by lazy { SourceAudioRefusal(this) }

    /**
     * ADR-0037 §6 (spec-49 T4): the personal Source Watch — «Чекає на
     * джерело». Local, never synced; the appearance check rides the
     * refreshes and mapping verdicts that already happen.
     */
    val sourceWatchStore: SourceWatchStore by lazy { SourceWatchStore(this) }

    /**
     * ADR-0052 §1–5 — the app-level mute for the two EVENT notification
     * families. Local, never synced: the settings screen writes it and both
     * posters read it at their posting seam.
     */
    val notificationPreferences: NotificationPreferences by lazy {
        NotificationPreferences(this)
    }

    /** #2062 — voluntary, default-off next-chapter Wi-Fi auto-download opt-in. */
    val nextChapterDownloadPrefs: NextChapterDownloadPrefs by lazy {
        NextChapterDownloadPrefs(this)
    }

    internal val nextChapterNetworkGate: AutoDownloadNetworkGate by lazy {
        AndroidAutoDownloadNetworkGate(this)
    }

    /**
     * #504 — the same-narration direct fallback resolver behind the
     * player's [chapterFallback] seam: sibling editions (Room rows),
     * chapter lists (the catalog path) and the refusal set (never fall
     * back onto a refused source).
     */
    val playbackFallbackResolver: PlaybackFallbackResolver by lazy {
        PlaybackFallbackResolver(
            siblingsFor = audiobookDao::getPlaybackSiblings,
            chaptersFor = sourceCatalog::getPlayableChapters,
            refusedSourceIds = { sourceAudioRefusal.refusedSources.value },
            sameEditionChapters = sourceCatalog::storedEditionSources,
        )
    }

    // Spec-45 (#405) R7 (#514): the persisted App Locale (interface language)
    // — read in MainActivity.attachBaseContext, written by the settings
    // toggle through [AppLocaleApplier]. Default = system.
    val appLocalePrefs: AppLocalePrefs by lazy { AppLocalePrefs(this) }

    /**
     * Spec-51 (#742) T2: the one-time First Language Choice — from the local
     * catalogue or its bundled snapshot, the listener answers once which
     * languages to show (the spec-45 prompt's fires-once discipline, the
     * multilingual question). One app-scoped owner; sync call sites run
     * [FirstLanguageChoiceEngine.evaluate] when they complete.
     */
    val firstLanguageChoice: FirstLanguageChoiceEngine by lazy {
        FirstLanguageChoiceEngine(contentLanguagePrefs) {
            audiobookDao.knownEditionLanguages().ifEmpty {
                // A fresh install already has a signed catalogue. Room imports it later.
                runCatching {
                    val text = assets.open(CatalogSnapshot.ASSET).bufferedReader().use { it.readText() }
                    CatalogSnapshot.parse(text).languages()
                }.getOrElse { emptyList() }
            }
        }
    }

    /** Source Catalog: browse/sync/search + chapter materialisation. */
    val sourceCatalog: SourceCatalog by lazy {
        // Spec-16: the curated smart-collection lists ride the context seam —
        // one JSON file per collection. #1723 — the startup batch loads them on
        // IO and the provider below reads them at match time, so this
        // constructor never opens an asset on main.
        // The live «Популярне зараз» list (OpenLibrary trending, keyless) and
        // the «Популярне у sluhay.com.ua» most-viewed list (spec-37) are
        // fetched over the shared HTTP transport on the union refresh.
        SourceCatalog(
            database.audiobookDao(),
            sourceAdapters,
            libraryImport,
            contentAssessments = sourceContentAssessments,
            popularityAssertionStore = PopularityAssertionStore(database.audiobookDao()),
            // #1723 — the curated lists are loaded by the startup batch on IO;
            // the provider is read at match time, so building this module on
            // main opens no asset.
            collectionLists = emptyList(),
            collectionListsProvider = {
                completedStartupValues()?.collectionLists.orEmpty()
            },
            liveCollectionSources = listOf(
                OpenLibraryTrendingSource(),
                SluhayuaPopularSource(),
                SoundBooksTopSource()
            ),
            // Spec-30 T2 (#217): search cards resolve their duration through
            // the client-first precedence (local DB → shared cache, fill-the-
            // gap + mirror). Null without Firebase keys — search then behaves
            // exactly as before.
            durationResolver = SearchDurationResolver(
                database.audiobookDao(),
                sharedMetaStore
            ),
            // Spec-30 T3 (#218): search cards resolve their canonical cover
            // the same way — a locally known cover wins, the shared cache
            // fills the gap and mirrors hits into the local database.
            coverResolver = SearchCoverResolver(
                database.audiobookDao(),
                sharedMetaStore
            ),
            // Spec-33 T2 (#227): the shared search-result cache — a fresh
            // hit serves the merged result without touching the 4read /
            // sluhayua search endpoints; a miss or a stale entry resolves
            // live and writes back best-effort. Null without Firebase keys:
            // search then behaves exactly as before. (#469: the same store
            // now also serves the tap-time sluhayua cross-resolve.)
            searchCache = searchCache,
            // Catalogue crawls land each page's merge-on-write block as ONE
            // Room transaction — one invalidation of the endless feed's
            // PagingSource per page instead of two per row (row-by-row
            // invalidations starved every freshly-switched feed generation,
            // which read as «фільтри не працюють» while the catalogue synced).
            writeBatchRunner = { block ->
                database.withTransaction { block() }
            },
            sharedFacetStore = sharedMetaStore,
            facetSyncCursorStore = SharedPreferencesFacetSyncCursorStore(this),
            submissionSyncCursorStore = SharedPreferencesSubmissionSyncCursorStore(this),
            sharedTombstoneSyncCursorStore = SharedPreferencesSharedTombstoneSyncCursorStore(this),
            // Spec #462 ID6 (#467): the persisted feed snapshots — Огляд's
            // feeds read the database first and hit the network only after
            // the TTL (новинки 6 год, каталог 24 год) or an explicit refresh.
            feedSnapshotStore = FeedSnapshotStore(database.audiobookDao()),
            // Spec-45 (#405) T5/T6: the ephemeral surfaces filter through the
            // persisted content-language preference — an empty selection is
            // inactive («Усі»); every change re-filters the next refresh/read.
            contentLanguageSelection = contentLanguagePrefs.languages,
            // ADR-0037 (spec-49 T1): playable pairing (and the legacy-page
            // materialization it rides) excludes every refused source —
            // metadata flows stay untouched.
            sourceAudioRefusal = sourceAudioRefusal.refusedSources,
            // #825 — the twin of the replacement resolver's sessionAlive
            // above: a session-backed BROWSER index match is usable only
            // while the listener's first-party session exists.
            sessionAlive = { sourceId ->
                val home = com.slukhayka.audiobooks.data.source.SourceRegistry
                    .facts(sourceId)?.homeUrl.orEmpty()
                home.isNotBlank() && com.slukhayka.audiobooks.ui.catalog.hasUsableSourceSession(
                    com.slukhayka.audiobooks.data.source.AndroidSourceCookieProvider.cookieFor(home)
                )
            }
        )
    }

    /** Offline Downloads: download/remove/cache-clear over the catalog's chapter fetch. */
    val offlineDownloads: OfflineDownloads by lazy {
        OfflineDownloads(
            database.audiobookDao(),
            this,
            sourceCatalog,
            // #527 — the persisted LIVE rules verdicts of the download gate.
            downloadPermissions = sourceDownloadPermissions,
            // #530 — a completed chapter records the Source's own success.
            sourceCooldown = sourceCooldownStore,
            // ADR-0037 (spec-49 T1): a refused-only book refuses the download
            // up front, before any pacing, fetch or file write.
            sourceAudioRefusal = sourceAudioRefusal.refusedSources,
            // Spec 2026-08-26: YouTube watch URLs resolve per-use before the fetch.
            streamUrlResolver = { url -> youTubeStreamResolver.resolve(url) },
            cookieProvider = {
                runCatching {
                    android.webkit.CookieManager.getInstance().getCookie("https://4read.org/")
                }.getOrNull().orEmpty()
            }
        )
    }

    /**
     * #394 — a PendingIntent may start only [DownloadNotificationService],
     * with no Activity or MainViewModel in this process. Keep the command
     * bridge at the application composition root for that lifecycle.
     */
    private val downloadNotificationActionScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val nextChapterAutoDownloadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    internal val downloadNotificationActions: DownloadNotificationActionCoordinator by lazy {
        DownloadNotificationActionCoordinator(downloadNotificationActionScope, ::executeDownloadNotificationAction)
    }

    private suspend fun executeDownloadNotificationAction(action: NotificationAction) {
        when (action) {
            is NotificationAction.Pause -> {
                offlineDownloads.pauseDownload(action.bookId)
                DownloadNotificationService.notifyPaused(this, action.bookId)
            }
            is NotificationAction.Continue -> continueDownloadFromNotification(action.bookId)
            is NotificationAction.Cancel -> {
                offlineDownloads.cancelDownload(action.bookId)
                DownloadNotificationService.stop(this)
            }
        }
    }

    private suspend fun continueDownloadFromNotification(bookId: String) = coroutineScope {
        // The app supports one active download. A notification action cannot
        // surface the UI toast, so it safely leaves the existing job alone.
        // Auto next-chapter work yields to this explicit manual action.
        offlineDownloads.cancelAutoDownload()
        if (offlineDownloads.hasActiveManualDownload()) return@coroutineScope

        val book = audiobookDao.getAudiobookById(bookId) ?: return@coroutineScope
        DownloadNotificationService.start(this@App, bookId, book.title, book.author)
        val downloadJob = currentCoroutineContext()[Job] ?: return@coroutineScope
        offlineDownloads.registerDownloadJob(bookId, downloadJob)
        val progressJob = launch {
            offlineDownloads.downloadBytesProgress.collect { progressByBook ->
                val progress = progressByBook[bookId] ?: return@collect
                DownloadNotificationService.updateProgress(
                    this@App,
                    bookId,
                    progress.completedChapters,
                    progress.totalChapters,
                    progress.totalBytes,
                    progress.isApproximate
                )
            }
        }
        try {
            // A notification is still an explicit listener action, but it
            // must not bypass the 4read browser-recovery gate.
            offlineDownloads.resumePendingBrowserRefresh(bookId)
                ?: offlineDownloads.continueDownload(bookId)
        } finally {
            progressJob.cancel()
            if (offlineDownloads.unregisterDownloadJob(bookId, downloadJob)) {
                DownloadNotificationService.stop(this@App)
            }
        }
    }

    /** Library Entries: delete/remove/favourite/metadata + library reads. */
    val libraryEntries: LibraryEntries by lazy {
        LibraryEntries(database.audiobookDao(), sourceAdapters, workRelationshipsSync)
    }

    /**
     * spec-18 T2 (#113): the throttled background duration-enrichment pass.
     * #740: the page fetch resolves each book's OWN source adapter — never a
     * fixed source; a source with no adapter degrades honestly.
     */
    val durationEnrichment: DurationEnrichment by lazy {
        // Spec-30 T4 (#219): a page-derived duration writes back to the
        // shared base so the next listener reads it instead of re-fetching.
        DurationEnrichment(
            database.audiobookDao(),
            adapterFor = { sourceId -> sourceAdapters.firstOrNull { it.sourceId == sourceId } },
            sharedStore = sharedMetaStore
        )
    }

    /**
     * spec-24 T8 (#169): the throttled background chapter-duration probing
     * pass. The chapter→track pairing rides the catalog seam
     * (getPlayableChapters — the player's own pairing); the transport is the
     * only network code (HEAD + ranged GET of the stream head).
     */
    val chapterDurationProbe: ChapterDurationProbe by lazy {
        // Spec-30 T4 (#219): a book total derived from probed chapters writes
        // back to the shared base — the costliest derivation must never repeat.
        ChapterDurationProbe(
            database.audiobookDao(),
            sourceCatalog::getPlayableChapters,
            // #516 — the probe rides the shared transport AND the per-source
            // header seam, so gated CDNs are provable under the app's own DNS.
            HttpStreamProber(extraHeadersProvider = ::headersFor),
            sharedStore = sharedMetaStore
        )
    }

    /**
     * Spec-25 (#171/#173): the lazy series-universe resolution — the curated
     * universe assets first (offline-capable for the seeded universes), then
     * the Wikidata provider for unseeded series, behind the same seam. The
     * transport is the adapters' degrade-never-throw fetcher; any failure
     * contributes nothing.
     */
    val seriesUniverses: SeriesUniverses by lazy {
        val wikidataFetcher = HttpFetcher()
        SeriesUniverses(
            database.audiobookDao(),
            // #1723 — empty here: the startup batch loads the JSON on IO and
            // the provider below reads the actual lists at resolve time.
            emptyList(),
            writeBatchRunner = { block -> database.withTransaction { block() } },
            curatedProvider = {
                runCatching { startupValues.await().universeLists }.getOrDefault(emptyList())
            },
            wikidata = WikidataSeriesProvider(
                // spec-26 T3 (#177): the status-aware transport feeds the
                // 429 retry policy — a rate-limited response retries with
                // exponential backoff instead of silently losing the
                // resolution.
                fetch = { url ->
                    val (status, body) = wikidataFetcher.getTextResult(url)
                    WikidataResponse(status, body)
                },
                // spec-26 T1 (#175): on-device uk → ru/en title translation
                // (ML Kit, free, no key) for books whose only Wikidata
                // labels are ru/en — best-effort, silent on failure.
                translator = MlKitTitleTranslator()
            ),
            // Spec-26 T5: the shared Firestore read layer between the Room
            // cache and Wikidata — a resolution another user wrote back is
            // read here instead of paying for Wikidata. Null without Firebase
            // keys (no google-services.json): the app then behaves exactly as
            // before.
            sharedStore = FirestoreUniverseStore.create(this)
        )
    }

    /**
     * Spec-26 T7 (#181) — the background refresh pass over the tiered
     * membership schedule.
     */
    val universeRefreshPass: UniverseRefreshPass by lazy {
        UniverseRefreshPass(database.audiobookDao(), seriesUniverses)
    }

    /**
     * Spec-24 T1 + #264 — the one-time stored-metadata scrub runner (titles
     * on audiobooks + works rows, descriptions on audiobooks). Idempotent: a
     * second run matches nothing, so repeated starts are safe.
     */
    val storedMetadataScrub: StoredMetadataScrub by lazy {
        StoredMetadataScrub(database.audiobookDao())
    }

    /**
     * The one-time scam-source purge: 4read's 52-second artefact rows leave
     * the library DB (fake Edition + chapters + sources + tracks + files),
     * while the Work and the library card stay as an honest «аудіо
     * недоступне». Idempotent — a second run finds nothing.
     */
    val scamSourcePurge: com.slukhayka.audiobooks.data.source.ScamSourcePurge by lazy {
        com.slukhayka.audiobooks.data.source.ScamSourcePurge(database.audiobookDao())
    }

    /**
     * #1101 — the repair pass for rows whose book is gone: bookmarks,
     * Listening State and the event trail left behind by the raw 4read purge
     * in the v32→v42 migrations, which deleted `audiobooks` rows without their
     * dependants and left no foreign key to catch them. Idempotent — a second
     * run finds no row whose `bookId` fails to resolve.
     */
    val orphanListeningStatePurge:
        com.slukhayka.audiobooks.data.listening.OrphanListeningStatePurge by lazy {
        com.slukhayka.audiobooks.data.listening.OrphanListeningStatePurge(database.audiobookDao())
    }

    /**
     * Spec-30 T3 (#218) — the library cover pass: fills the Медіатека rows
     * with NO local cover from the shared canonical base through the
     * existing cover write path. A startup one-shot (the library flow
     * re-emits on the write); the search resolver keeps it fresh afterwards.
     */
    val libraryCoverResolver: LibraryCoverResolver by lazy {
        LibraryCoverResolver(database.audiobookDao(), sharedMetaStore)
    }

    /**
     * Spec-27 (#184) BUG-002 — the one-time duplicate-Work merge runner.
     * Collapses library rows that share a hardened merge key (SEO-suffix
     * variants of one title), moving progress and bookmarks onto the
     * surviving card. Idempotent by construction and best-effort.
     */
    val duplicateWorkMerger: DuplicateWorkMerger by lazy {
        DuplicateWorkMerger(database.audiobookDao()) { block ->
            database.withTransaction { block() }
        }
    }

    /**
     * Spec-36 T1 (#244): the app-release check — the shared GitHub Releases
     * API is the source of truth, the daily throttle lives inside the module,
     * and the Огляд screen reads its flow directly (ADR-0008).
     */
    val updateChecker: UpdateChecker by lazy {
        UpdateChecker(
            fetcher = HttpFetcher(),
            store = SharedPreferencesUpdateCheckStore(this),
            installedVersionName = BuildConfig.VERSION_NAME
        )
    }

    /**
     * Spec 2026-08-26: the per-use YouTube stream resolution seam — playback
     * and offline downloads both resolve the persisted watch URL to a fresh
     * signed audio stream URL. One instance; NewPipe initialises once.
     */
    private val youTubeStreamResolver by lazy {
        YouTubeStreamResolver(NewPipeYouTubeExtractor::extract)
    }

    /** Single player manager; created lazily on first playback/service access. */
    val bookFeedbackStore by lazy {
        com.slukhayka.audiobooks.data.reviews.BookFeedbackStore(
            com.slukhayka.audiobooks.data.reviews.AndroidFeedbackPreferences(this)
        )
    }

    /**
     * #1722 — the 4read session cookie used for stream headers. Resolved from
     * the live WebView jar on IO at explicit refresh points and read as plain
     * memory by the player; `CookieManager.getCookie` must never run on the
     * main thread (it is a synchronous Binder call, and play/auto-advance do).
     */
    val streamCookieCache: StreamCookieCache by lazy {
        StreamCookieCache(
            provider = com.slukhayka.audiobooks.data.source.AndroidSourceCookieProvider,
            url = "https://4read.org/"
        )
    }

    val playerManager: AudioPlayerManager by lazy {
        // The player runs on the store; chapter materialisation (incl. the
        // 4read page fallback) stays on the catalog's chapter-fetch path.
        // ADR-0007: the fetcher yields chapter→track pairs (getPlayableChapters)
        // — the physical stream URLs live on the Source tracks.
        // Spec-32 T4 (#234): the self-healing seam — a 404/403 stream failure
        // re-resolves the book's source page and swaps the fresh URL in
        // (LibraryImport.refreshStreamUrl); the player then retries ONCE.
        AudioPlayerManager(
            this,
            listeningState,
            sourceCatalog::getPlayableChapters,
            streamUrlHealer = { bookId, chapterIndex, failedUrl ->
                libraryImport.refreshStreamUrl(bookId, chapterIndex, failedUrl)
            },
            // #504: a proven-remote 403/404 swaps the same chapter from a
            // direct source of the same narration (verified sibling), once
            // per chapter prepare. The manager still decides; this only
            // answers the lookup.
            chapterFallback = { book, chapterCount, chapterIndex, failedSourceId ->
                playbackFallbackResolver.resolve(book, chapterCount, chapterIndex, failedSourceId)
            },
            progressSync = progressSync,
            bookFetcher = libraryEntries::getBookSync,
            onBookCompleted = { bookId ->
                recommendationJournal.completed(bookId)
                bookFeedbackStore.completed(bookId)
                recordAchievementFact(com.slukhayka.audiobooks.data.achievements.AchievementFact.BOOK_COMPLETED)
                // #1174 (друга смуга): the end-of-book event is the completion
                // the awards read, so THIS is the door that both takes the
                // «покинуто» mark away and captures «завершив після покинутого»
                // — in that order, inside the one call.
                clearAbandonMarkOnCompletion(bookId)
            },
            onListeningObservation = { observation ->
                achievementRecorder.recordObservation(observation)
                if (observation is com.slukhayka.audiobooks.data.listening.ListeningObservation.Stopped) {
                    recommendationJournal.stopped()
                }
                if (observation is com.slukhayka.audiobooks.data.listening.ListeningObservation.Played) {
                    val state = playerManager.playerState.value
                    val edition = observation.bookId
                    if (edition != null && edition == state.currentBook?.id && recommendationJournal.tracks(edition)) {
                        if (recommendationJournal.played(edition, observation.millis,
                                playerManager.listeningEndMs(edition), state.playbackSpeed)) {
                            recommendationSettings.recordRecommendationPlaybackStart()
                        }
                    }
                }
            },
            onActualPlaybackStarted = { offline ->
                recordAchievementFact(com.slukhayka.audiobooks.data.achievements.AchievementFact.PLAYBACK_STARTED)
                if (offline) recordAchievementFact(com.slukhayka.audiobooks.data.achievements.AchievementFact.OFFLINE_PLAYBACK_STARTED)
                // ADR-0063 §4 — actual playback is Personal Intent: a card
                // materialized from the mirror becomes the listener's book, so
                // «Продовжити» keeps it after a restart. Opening the page
                // alone never reaches this callback.
                playerManager.playerState.value.currentBook?.let { book ->
                    val bookId = book.id
                    val work = book.mergeKey.ifBlank { book.workId.orEmpty().ifBlank { bookId } }
                    val chapters = playerManager.playerState.value.chapters
                    val duration = if (chapters.isNotEmpty() && chapters.all { it.durationSeconds > 0 })
                        chapters.sumOf { it.durationSeconds } * 1000L else book.totalDurationSeconds * 1000L
                    recommendationJournal.started(work, bookId, duration)
                    achievementScope.launch {
                        runCatching { libraryEntries.markPlaybackStarted(bookId) }
                    }
                }
            },
            // #1173 (T9): the arm of «до кінця розділу» is a durable counter,
            // not a TIMER_STOP event — the timer re-arms at a chapter boundary
            // and that event may never be written (#700).
            onEndOfChapterArmed = {
                achievementRecorder.captureCounter(
                    com.slukhayka.audiobooks.data.achievements.AchievementCounter.END_OF_CHAPTER_ARM)
            },
            // #701 (US45) — «Відновлювач», the stream-heal door: the player's
            // self-heal obtained a fresh URL and re-prepared with it. The
            // browser-recovery door writes the SAME fact (MainViewModel), so one
            // award reads both mechanisms.
            onStreamHealed = {
                recordAchievementFact(com.slukhayka.audiobooks.data.achievements.AchievementFact.SOURCE_RECOVERED)
            },
            // Spec 2026-08-26: YouTube watch URLs resolve per-use before setMediaItem.
            streamUrlResolver = { url -> youTubeStreamResolver.resolve(url) },
            // #1722 — play/auto-advance read the cached session cookie only;
            // the refresh below is the one Binder call and always runs on IO.
            cookieProvider = streamCookieCache::cachedHeader,
            refreshCookie = { streamCookieCache.refresh() }
        ).also { manager ->
            diagnosticScope.launch {
                manager.playerState.collect { state ->
                    crashContextTracker.updatePlayback(
                        PlaybackDiagnosticSnapshot(
                            state = when {
                                state.isBuffering -> DiagnosticPlaybackState.BUFFERING
                                state.isPlaying -> DiagnosticPlaybackState.PLAYING
                                state.currentBook != null -> DiagnosticPlaybackState.PAUSED
                                else -> DiagnosticPlaybackState.IDLE
                            },
                            audioOrigin = when {
                                state.isOfflineMode -> DiagnosticAudioOrigin.LOCAL
                                state.currentStreamUrl.isNotBlank() -> DiagnosticAudioOrigin.REMOTE
                                else -> DiagnosticAudioOrigin.NONE
                            },
                            castActive = manager.isCasting
                        )
                    )
                }
            }
            nextChapterAutoDownloadScope.launch(start = CoroutineStart.UNDISPATCHED) {
                manager.playbackStarted.collect { started ->
                    if (!manager.ownsPlayback(started)) return@collect
                    val chapters = manager.playerState.value.chapters
                    val nextChapterId = NextChapterAutoDownloadPolicy.triggerChapterId(
                        chapters = chapters,
                        currentChapterIndex = started.chapterIndex,
                        currentChapterId = started.chapterId,
                        enabled = nextChapterDownloadPrefs.enabled.value,
                        network = nextChapterNetworkGate.current()
                    ) ?: return@collect
                    offlineDownloads.triggerNextChapterAutoDownload(
                        bookId = started.bookId,
                        chapterId = nextChapterId,
                        scope = nextChapterAutoDownloadScope
                    ) {
                        nextChapterDownloadPrefs.enabled.value &&
                            NextChapterAutoDownloadPolicy.networkAllows(nextChapterNetworkGate.current())
                    }
                }
            }
        }
    }

    /**
     * ADR-0024 (#362): cast ownership — proxy, CastPlayer, session listener,
     * locks. Constructed lazily beside [playerManager] and installs itself as
     * its engine hook; without Google services it stays an inert no-op.
     */
    val castController: CastPlaybackController by lazy {
        CastPlaybackController(
            context = this,
            managerProvider = { playerManager },
            streamUrlHealer = { bookId, chapterIndex, failedUrl ->
                libraryImport.refreshStreamUrl(bookId, chapterIndex, failedUrl)
            },
            // #1751 — the cast proxy resolves a YouTube watch URL through the
            // same per-use resolver as the local engine, and the resolved
            // stream carries its real MIME family so the playlist declaration
            // can be proven before any bytes are served.
            streamUrlResolver = { url -> youTubeStreamResolver.resolveStream(url) },
            onActiveChanged = crashContextTracker::updateCastActive
        ).also { controller ->
            playerManager.attachCastHook(controller)
            controller.bind()
        }
    }

    override fun onTerminate() {
        // Simulated processes can share a JVM. A delayed catalog import must
        // not run against an Application that has already been torn down.
        startupScope.cancel()
        achievementScope.cancel()
        super.onTerminate()
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        // #1723 privacy exception: the route MUST be installed before the
        // first frame can start any network call (HomeScreen's LaunchedEffect
        // is not the only door), so this one preference read stays on main.
        // It is a single small prefs read; the expensive batch below is on IO.
        val persistedPrivacy = privacySettings.load()
        TransportPrivacy.install(persistedPrivacy)
        _privacyPrefs.value = persistedPrivacy
        privacyInstalled.complete(Unit)
        // #1741 — start the App Check install here, before the rest of startup
        // is laid out: Firebase is initialised on IO while main only registers
        // coroutines. Firestore-touching blocks below await it through
        // launchAfterAppCheck; the startup batch awaits it before the first
        // sourceCatalog construction.
        startupAppCheck.start(startupScope, privacyInstalled)
        // #1723 — the one startup batch: crash consent, showcase consent,
        // curated JSON and the cold-start seed. It starts HERE on IO and every
        // consumer below awaits it; the main thread never reads a preference
        // or opens an asset for these.
        // A local projection repair never waits for App Check or source hosts.
        startupScope.launch {
            try {
                val prefs = getSharedPreferences("work-search-projection", MODE_PRIVATE)
                database.audiobookDao().repairWorkSearchIndex(prefs.getInt("version", 0)) { version ->
                    check(prefs.edit().putInt("version", version).commit())
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Log.w("Startup", "search projection repair deferred", failure)
            }
        }
        val startup = startupValues
        startupScope.launch {
            try {
                val values = startup.await()
                _completedStartupValues.value = values
                // #1741 — constructing sourceCatalog opens the shared
                // Firestore stores; App Check must be installed first. The
                // values above are already published, so the first frame does
                // not wait for Firebase.
                startupAppCheck.awaitInstalled()
                // The catalogue may already have refreshed with the empty
                // provider value; re-match now that the curated lists exist.
                sourceCatalog.refreshCuratedCollections()
                showcaseConsent.seed(values.showcasePublished)
            } catch (failure: Exception) {
                // Degrade to the defaults the app had before startup saved
                // anything: Direct route, undecided consent, hidden showcase.
                // Errors (OOM) still crash: the batch must not hide them.
                Log.w("Startup", "startup reads failed; using defaults", failure)
            } finally {
                privacyInstalled.complete(Unit)
                startupApplied.complete(Unit)
            }
        }
        // #1722 — warm the player's 4read session cookie from the persisted
        // WebView jar. The read is a Binder call, so it runs on IO; play and
        // auto-advance then reuse the cached header without touching main.
        CoroutineScope(Dispatchers.IO).launch { streamCookieCache.refresh() }
        // #1574 — the start trigger: one explicit pull instead of a permanent
        // watcher; the first successful refresh is the silent backfill. #1723 —
        // wait for the curated lists (the awards read them) instead of building
        // the engine's asset-backed inputs on main.
        achievementScope.launch {
            startupApplied.await()
            achievements.refresh()
        }
        // ADR-0039 / spec #681 T3 (#684): the ONE politeness gate for every
        // HTML/API request to a Source host, with the persisted per-domain
        // budget. Installed before any module can touch the network.
        SourceGateProvider.install(
            SourceRequestGate(budgetStore = SharedPreferencesSourceGateBudgetStore(this))
        )
        // #1709 — both calls do I/O that startup must not do on the main
        // thread: start() reads prefs and drives Firebase, and inspectLatest()
        // reads ActivityManager's exit history over Binder and writes the
        // cursor prefs. They share ONE IO coroutine so the order is a fact, not
        // a hope: crash reporting is started before the exit reporter can
        // produce a report, and the reporter is the only reader/writer of its
        // cursor, so the watermark cannot race itself. The cursor write itself
        // uses apply() instead of commit() (SharedPreferencesProcessExitCursorStore).
        // #1723 — the consent comes from the startup batch, so the lazy
        // CrashReporting constructor never has to read prefs on main.
        startupScope.launch {
            val consent = runCatching { startup.await().crashConsent }.getOrNull()
            crashReporting.start(consent ?: com.slukhayka.audiobooks.data.diagnostics.CrashConsent.UNDECIDED)
            unexpectedExitReporter.inspectLatest()
        }
        // #1723 — the periodic worker may start at any moment once scheduled,
        // and its refresh touches Source hosts and builds sourceCatalog (whose
        // shared stores are Firestore); schedule it only after the persisted
        // route and the App Check install are in place.
        launchAfterAppCheck { PeopleNewArrivalWorker.schedule(this@App) }
        // #1741 — bookmark sync opens Firestore; the gate preserves the old
        // "attestation before the first request" order now that the install
        // runs on IO.
        launchAfterAppCheck { personBookmarksSync.sync() }
        // ADR-0042 — warm the local Work index on start (BACKGROUND traffic
        // through the Source Request Gate); the per-Work checks are driven by
        // the availability queue (visible cards first, a daily delta scan).
        launchAfterPrivacy {
            runCatching { workIndexRefresher.refreshIfStale() }
        }
        // Spec-38 T1 (#253): the batch installs the persisted privacy route
        // before this point completes; warm the real system WebView User-Agent
        // off the main thread (it initialises the WebView engine; until it
        // answers, requests carry the static fallback identity).
        CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                android.webkit.WebSettings.getDefaultUserAgent(this@App)
            }.onSuccess { BrowserIdentity.reportSystemUserAgent(it) }
        }
        // ADR-0002 (#138): cold start performs no network I/O during module
        // construction — the catalogue sync is an explicit composition-root
        // call, kicked off here (best-effort, never blocks startup).
        // #1741 — constructing sourceCatalog also opens its Firestore-backed
        // shared stores, so it waits for App Check.
        launchAfterAppCheck {
            runCatching { sourceCatalog.fetchCatalogSections() }
        }
        // Spec-24 T1: scrub SEO title suffixes from rows stored before the
        // write-path rule existed (audiobooks + works), plus the SEO
        // descriptions and the source's HTML entity in stored person names
        // (#964/#972). Best-effort and idempotent — a failing or repeated pass
        // never blocks startup.
        // Spec-27 (#184) BUG-002: right after the scrub (so both copies of a
        // duplicate read clean), the one-time duplicate-Work merge collapses
        // rows sharing a hardened identity — one card per book, with progress
        // and bookmarks carried onto the survivor.
        CoroutineScope(Dispatchers.IO).launch {
            runCatching { storedMetadataScrub.scrubOnce() }
            runCatching { duplicateWorkMerger.mergeOnce() }
            // Scam rows leave before anything can read them as a book.
            runCatching { scamSourcePurge.purgeOnce() }
            // #1101 — the scam purge cleans by Edition, so it cannot see the
            // rows the raw v32→v42 migrations orphaned: those have no book at
            // all. The repair pass runs after it and takes exactly those.
            runCatching { orphanListeningStatePurge.purgeOnce() }
        }
        // Spec-26 T6 (#180): pour the curated universe asset into the shared
        // base (one document per curated series, idempotent — a re-seed on a
        // later launch writes the same documents). A no-op without Firebase
        // keys (FirestoreUniverseStore.create returns null) and silent on any
        // failure — the local curated asset works either way.
        // #1741 — this block creates its own Firestore client; the gate keeps
        // the old "App Check installed before it" order.
        launchAfterAppCheck {
            CuratedSeed.seed(
                FirestoreUniverseStore.create(this@App),
                UniverseAssets.load(this@App)
            )
        }
        // Spec-30 T3 (#218): pour the curated canonical covers into the
        // shared base (one document per Work mergeKey — the SAME key the
        // read paths use, so the app's own reads see the curated value;
        // idempotent by contract), then fill the coverless library rows
        // from the shared base through the existing cover write path.
        // Both are best-effort and silent — a no-op without Firebase keys.
        // #1741 — sharedMetaStore and the cover resolver read Firestore, so
        // both wait for App Check.
        launchAfterAppCheck {
            CuratedCoverSeed.seed(
                sharedMetaStore,
                CuratedCoverAssets.load(this@App)
            )
            // resolve() is degrade-never by contract — no wrap needed.
            libraryCoverResolver.resolve()
        }
        // Spec-26 T7 (#181): the background universe-refresh pass — re-resolves
        // expired-tier memberships by priority (bounded per run, paced below
        // Wikidata's 429 window) so Wikidata changes reach every cache and the
        // shared base (T6 write-back) even for books no one opens. Best-effort
        // and silent; the loop itself never blocks startup.
        // #1741 — the pass reads/writes the shared universe store (Firestore).
        launchAfterAppCheck {
            while (true) {
                runCatching { universeRefreshPass.runOnce() }
                delay(UNIVERSE_REFRESH_INTERVAL_MILLIS)
            }
        }
        // A failed refresh never clears the offline mirror. Only signed rows enter Room.
        launchAfterAppCheck {
            delay(CATALOG_HYDRATION_START_DELAY_MILLIS)
            val prefs = getSharedPreferences(PREFS_CATALOG_HYDRATION, MODE_PRIVATE)
            var installed = prefs.getLong("installed", 0L)
            suspend fun applySnapshot(snapshot: CatalogSnapshot) {
                if (snapshot.revision <= installed) return
                val start = if (prefs.getLong("pending", 0L) == snapshot.revision) {
                    prefs.getInt("offset", 0).coerceIn(0, snapshot.rows.size)
                } else {
                    snapshot.unchangedPrefix(prefs.getInt("rows", 0), prefs.getString("digest", null))
                }
                // Persist the initial offset before Room starts. Later checkpoints
                // may lag on process death because replaying a batch is safe.
                fun checkpoint(offset: Int) = prefs.edit()
                    .putLong("pending", snapshot.revision).putInt("offset", offset)
                check(checkpoint(start).commit())
                sourceCatalog.importSnapshot(snapshot.rows.asSequence(), start) { checkpoint(it).apply() }
                installed = snapshot.revision
                prefs.edit().putLong("installed", installed).putInt("rows", snapshot.rows.size)
                    .putString("digest", snapshot.prefixDigest(snapshot.rows.size))
                    .remove("pending").remove("offset").apply()
            }
            try {
                val bundled = assets.open(CatalogSnapshot.ASSET).bufferedReader().use { reader ->
                    reader.readLine()
                    reader.readLine().split('\t')[1].toLong()
                }
                if (bundled > installed) {
                    val text = assets.open(CatalogSnapshot.ASSET).bufferedReader().use { it.readText() }
                    applySnapshot(CatalogSnapshot.parse(text))
                }
                val now = System.currentTimeMillis()
                val pending = prefs.getLong("pending", 0L)
                if (CatalogSnapshot.shouldCheckForUpdate(now, prefs.getLong("checked", 0L), installed, pending)) {
                    prefs.edit().putLong("checked", now).apply()
                    CatalogSnapshot.newer(HttpFetcher(), installed)?.let { applySnapshot(it) }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                android.util.Log.w("SourceCatalog", "Catalogue import interrupted", failure)
            }
        }
        // Spec-36 T1 (#244): the daily app-release check — lazy (seconds after
        // startup), throttled to once per day inside the module, best-effort
        // and silent. The Огляд screen reads the module's flow directly.
        launchAfterPrivacy {
            delay(UPDATE_CHECK_START_DELAY_MILLIS)
            runCatching { updateChecker.checkNow() }
        }
        // Spec-40 #275 (t1): the silent listener identity bootstrap. First
        // launch creates the profile (anonymous auth + generated credentials),
        // every later launch is a no-op returning the same one. Best-effort
        // and silent by contract — ensure() never throws outward anyway.
        // #1741 — the identity bootstraps anonymous auth and device bindings
        // through Firestore, so it waits for App Check.
        launchAfterAppCheck {
            try {
                val identity = listenerIdentity
                if (identity is FirebaseListenerIdentity) identity.ensureWithStartupBindingMigration()
                else identity.ensure()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Startup recovery retries on the next launch.
            }
        }
    }

    /**
     * Spec-30 T1 (#216) — install the reCAPTCHA Enterprise App Check provider
     * on the default Firebase app when the app is configured for it
     * (google-services.json present AND its `app_check` section carries the
     * reCAPTCHA site key — [FirebaseOptions.getRecaptchaSiteKey], written by
     * the Firebase console when App Check is configured).
     *
     * Either way the call is a silent no-op: without Firebase there is no
     * Firestore at all; without the site key the provider factory would throw
     * on first use, so it is not installed — Firestore reads stay public and
     * the shared-cache writes degrade through the stores' existing
     * best-effort paths (denied by the rules, dropped, never a crash).
     */
    private fun installAppCheckIfConfigured() {
        val app = FirebaseApp.getApps(this).firstOrNull()
            ?: FirebaseApp.initializeApp(this)
            ?: return
        if (app.options.recaptchaSiteKey.isNullOrBlank()) {
            Log.w(
                "AppCheck",
                "No reCAPTCHA site key in google-services.json — App Check skipped; " +
                    "shared-cache writes will be denied by the Firestore rules (silent degrade)."
            )
            return
        }
        FirebaseAppCheck.getInstance(app).installAppCheckProviderFactory(
            RecaptchaAppCheckProviderFactory.getInstance()
        )
    }

    companion object {
        /** Late-init singleton; safe because Application.onCreate runs before any component. */
        lateinit var instance: App
            private set

        /** How often the background universe-refresh pass wakes (6 hours). */
        private const val UNIVERSE_REFRESH_INTERVAL_MILLIS: Long = 6L * 60 * 60 * 1000

        /** Spec-36 T1 (#244): the release check starts this many ms after launch. */
        private const val UPDATE_CHECK_START_DELAY_MILLIS: Long = 10_000L

        private const val CATALOG_HYDRATION_START_DELAY_MILLIS: Long = 20_000L
        private const val PREFS_CATALOG_HYDRATION = "catalog_hydration"
    }
}

/**
 * ADR-0037 (spec-49 T2) — a refusal-aware [SearchCache] view for the
 * replacement mapping: reads drop every member of a refused source, so a
 * mixed shared entry can never surface a refused direct Source as the
 * match. Writes pass through untouched — the shared base stays a metadata
 * channel for every listener, never shaped by one device's refusal (the
 * refusal is personal, never synced).
 */
private fun com.slukhayka.audiobooks.data.search.SearchCache.refusalAware(
    refusedSources: kotlinx.coroutines.flow.StateFlow<Set<String>>
): com.slukhayka.audiobooks.data.search.SearchCache = object : com.slukhayka.audiobooks.data.search.SearchCache {
    override suspend fun readDocument(queryKey: String): Map<String, Any>? =
        this@refusalAware.readDocument(queryKey)

    override suspend fun writeDocument(queryKey: String, document: Map<String, Any>) {
        this@refusalAware.writeDocument(queryKey, document)
    }

    override fun nowMillis(): Long = this@refusalAware.nowMillis()

    override suspend fun getResults(query: String): List<com.slukhayka.audiobooks.data.source.GlobalSearchResult>? {
        val refused = refusedSources.value
        val results = this@refusalAware.getResults(query) ?: return null
        if (refused.isEmpty()) return results
        return results.map { result ->
            val kept = result.sources.filter { it.sourceId !in refused }
            if (kept.size == result.sources.size) result else result.copy(sources = kept)
        }
    }
}
