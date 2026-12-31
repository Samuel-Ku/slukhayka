package com.slukhayka.audiobooks

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.slukhayka.audiobooks.data.catalog.CatalogPerson
import com.slukhayka.audiobooks.data.diagnostics.AppVisibility
import com.slukhayka.audiobooks.data.db.PersonRole
import com.slukhayka.audiobooks.data.imports.KnownBookIdentity
import com.slukhayka.audiobooks.ui.MainViewModel
import com.slukhayka.audiobooks.ui.SelectedTab
import com.slukhayka.audiobooks.ui.adaptive.WindowLayout
import com.slukhayka.audiobooks.ui.adaptive.rememberShowsLeadingMiniPlayer
import com.slukhayka.audiobooks.ui.adaptive.rememberShowsPlayerPane
import com.slukhayka.audiobooks.ui.adaptive.rememberWindowLayout
import com.slukhayka.audiobooks.ui.adaptive.showsWideDetailPane
import com.slukhayka.audiobooks.ui.adaptive.showsWideExploreDetailPane
import com.slukhayka.audiobooks.ui.bookPersonPath
import com.slukhayka.audiobooks.ui.components.AppNavigationRail
import com.slukhayka.audiobooks.ui.components.MiniPlayerHost
import com.slukhayka.audiobooks.ui.components.MiniPlayerColumnWidth
import com.slukhayka.audiobooks.ui.components.PlayerPane
import com.slukhayka.audiobooks.ui.components.WideDetailPane
import com.slukhayka.audiobooks.ui.components.accessibilityModalBackground
import com.slukhayka.audiobooks.ui.components.accessibilityPane
import com.slukhayka.audiobooks.ui.library.ListenDismissUndo
import com.slukhayka.audiobooks.ui.screens.BookDetailScreen
import com.slukhayka.audiobooks.ui.screens.AuthorsIndexScreen
import com.slukhayka.audiobooks.ui.screens.SourceAudioRefusalScreen
import com.slukhayka.audiobooks.ui.screens.BookDetailLinkOrigin
import com.slukhayka.audiobooks.ui.screens.CollectionsIndexScreen
import com.slukhayka.audiobooks.ui.screens.CrashReportingConsentDialog
import com.slukhayka.audiobooks.ui.screens.GenreScreen
import com.slukhayka.audiobooks.ui.screens.HomeScreen
import com.slukhayka.audiobooks.ui.screens.rememberCatalogueCollectionBooks
import com.slukhayka.audiobooks.ui.screens.SettingsScreen
import com.slukhayka.audiobooks.ui.screens.openSystemNotificationSettings
import com.slukhayka.audiobooks.ui.screens.rememberSystemNotificationsEnabled
import com.slukhayka.audiobooks.ui.screens.SettingsDestination
import com.slukhayka.audiobooks.ui.screens.LibraryScreen
import com.slukhayka.audiobooks.ui.screens.ListenScreen
import com.slukhayka.audiobooks.ui.screens.AchievementsScreen
import com.slukhayka.audiobooks.ui.screens.AppLocaleScreen
import com.slukhayka.audiobooks.ui.screens.ContentLanguageScreen
import com.slukhayka.audiobooks.ui.screens.FirstLanguageChoiceScreen
import com.slukhayka.audiobooks.ui.screens.FriendsFeedState
import com.slukhayka.audiobooks.ui.screens.FriendsScreen
import com.slukhayka.audiobooks.ui.screens.NetworkPrivacyScreen
import com.slukhayka.audiobooks.ui.screens.PeopleScreen
import com.slukhayka.audiobooks.ui.screens.PersonBooksScreen
import com.slukhayka.audiobooks.ui.screens.PlayerScreen
import com.slukhayka.audiobooks.ui.screens.ProfileScreen
import com.slukhayka.audiobooks.ui.screens.RecommendationSettingsScreen
import com.slukhayka.audiobooks.ui.screens.SeriesIndexScreen
import com.slukhayka.audiobooks.ui.screens.SeriesScreen
import com.slukhayka.audiobooks.ui.screens.DownloadManagerScreen
import com.slukhayka.audiobooks.ui.screens.LibraryRatingScreen
import com.slukhayka.audiobooks.ui.screens.WebSourceBrowserScreen
import com.slukhayka.audiobooks.ui.screens.SourceWebViewSession
import com.slukhayka.audiobooks.ui.components.paperink.DockBackdrop
import com.slukhayka.audiobooks.ui.components.paperink.LocalDockContentInset
import com.slukhayka.audiobooks.ui.components.paperink.PaperInkNavItem
import com.slukhayka.audiobooks.ui.components.paperink.PaperInkNavigationBar
import com.slukhayka.audiobooks.ui.icons.PaperInkIcons
import com.slukhayka.audiobooks.ui.theme.AppThemeMode
import com.slukhayka.audiobooks.ui.theme.LocalHorizonGlass
import com.slukhayka.audiobooks.ui.theme.AppearancePreferencesStore
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import com.slukhayka.audiobooks.ui.theme.isPaperInkInkTheme
import com.slukhayka.audiobooks.ui.theme.PaperInkSystemBars
import com.slukhayka.audiobooks.ui.theme.PaperInkThemedContent
import com.slukhayka.audiobooks.ui.theme.systemBarAppearanceFor
import com.slukhayka.audiobooks.ui.theme.systemBarsDarkTheme

// Both rendering and system Back must honour the same overlay order.
internal fun shelfDetailOnTop(
    detailId: String?,
    selectedId: String?,
    underlyingBrowser: String?,
    browser: String?,
    underlyingChild: Boolean,
    childOpen: Boolean,
): Boolean = detailId != null && selectedId == detailId &&
    (browser == null || browser == underlyingBrowser) && (!childOpen || underlyingChild)

internal enum class SecondaryBookParent {
    SERIES,
    GENRE,
    TOP_100,
    PERSON
}

/**
 * #1235 — which «Огляд» parents keep their list beside the selected work.
 *
 * The owner's decision on #1208 (2026-10-11) makes this list exactly the four
 * book lists «Огляду»: genre, series, the library rating and a person's works.
 * It is a named predicate, not an inline pair of comparisons, so the phone and
 * wide routes cannot disagree about which parents own the list-detail contract.
 */
internal fun exploreParentKeepsListBesideDetail(parent: SecondaryBookParent?): Boolean =
    when (parent) {
        SecondaryBookParent.SERIES,
        SecondaryBookParent.GENRE,
        SecondaryBookParent.TOP_100,
        SecondaryBookParent.PERSON -> true

        null -> false
    }

internal data class SecondaryBookRouteFrame(
    val parent: SecondaryBookParent? = null,
    val originBookId: String = "",
    val detailBookId: String = "",
    val parentTitle: String = "",
    val parentUrl: String = "",
    val parentName: String = "",
    val parentPath: String = "",
    val parentRole: PersonRole? = null
) {
    fun withSelectedDetail(selectedBookId: String?, parentActive: Boolean): SecondaryBookRouteFrame =
        if (parent != null && parentActive && selectedBookId != null) {
            copy(detailBookId = selectedBookId)
        } else {
            this
        }

    fun ownsDetail(selectedBookId: String?, parentActive: Boolean): Boolean =
        parent != null && parentActive && detailBookId == selectedBookId

    fun afterParentState(parentActive: Boolean, childRouteOpen: Boolean): SecondaryBookRouteFrame =
        if (parent != null && !parentActive && !childRouteOpen) {
            SecondaryBookRouteFrame()
        } else {
            this
        }
}

private val SecondaryBookRouteFrameSaver = listSaver<SecondaryBookRouteFrame, String>(
    save = { frame ->
        listOf(
            frame.parent?.name.orEmpty(),
            frame.originBookId,
            frame.detailBookId,
            frame.parentTitle,
            frame.parentUrl,
            frame.parentName,
            frame.parentPath,
            frame.parentRole?.name.orEmpty()
        )
    },
    restore = { values ->
        SecondaryBookRouteFrame(
            parent = values[0].takeIf(String::isNotEmpty)?.let(SecondaryBookParent::valueOf),
            originBookId = values[1],
            detailBookId = values[2],
            parentTitle = values[3],
            parentUrl = values[4],
            parentName = values[5],
            parentPath = values[6],
            parentRole = values.getOrNull(7)
                ?.takeIf(String::isNotEmpty)
                ?.let(PersonRole::valueOf)
        )
    }
)

/** ADR-0052 §7 — a source-watch tap on a Work that has no Library Entry yet. */
internal data class PendingSourceImport(
    val sourceId: String,
    val sourceUrl: String,
    val identity: KnownBookIdentity?
)

/** The person-page path segment for a bookmark role (the BookDetailScreen idiom). */
internal fun personRoleSegment(role: PersonRole): String = when (role) {
    PersonRole.AUTHOR -> "avtor"
    PersonRole.NARRATOR -> "chitaet"
}

// FragmentActivity (not plain ComponentActivity): spec-40 #276 (t2) —
// androidx.biometric's BiometricPrompt attaches to a FragmentActivity, and
// the recovery-code gate in ⚙️ Профіль needs it. Compose is unaffected.
class MainActivity : FragmentActivity() {
    companion object {
        const val EXTRA_OPEN_PEOPLE_NEW = "openPeopleNew"
        /** Carried with [EXTRA_OPEN_PEOPLE_NEW] so the tap lands on the named person (ADR-0052 §6). */
        const val EXTRA_PEOPLE_NEW_NAME = "peopleNewName"
        const val EXTRA_PEOPLE_NEW_ROLE = "peopleNewRole"
        /** ADR-0052 §7 — the ordinary import door for a Work with no Library Entry. */
        const val EXTRA_OPEN_SOURCE_WORK = "openSourceWork"
        const val EXTRA_SOURCE_ID = "sourceId"
        const val EXTRA_SOURCE_URL = "sourceUrl"
        const val EXTRA_SOURCE_WORK_TITLE = "sourceWorkTitle"
        const val EXTRA_SOURCE_WORK_AUTHOR = "sourceWorkAuthor"
        const val EXTRA_SOURCE_WORK_NARRATOR = "sourceWorkNarrator"
        /** ADR-0052 §6 — the service (playback) notification opens the full player. */
        const val EXTRA_OPEN_PLAYER = "openPlayer"
    }

    // Compose state, not plain vars (#393 + ADR-0052 §6): the notification tap
    // must navigate on a WARM start too, and a `LaunchedEffect(Unit)` never
    // re-runs on `onNewIntent` (singleTop). Keying each effect on its field
    // makes the warm delivery visible to composition.
    internal var pendingBookId by mutableStateOf<String?>(null)
    internal var pendingPeopleNew by mutableStateOf(false)
    internal var pendingPeopleNewName by mutableStateOf<String?>(null)
    internal var pendingPeopleNewRole by mutableStateOf<PersonRole?>(null)
    internal var pendingSourceImport by mutableStateOf<PendingSourceImport?>(null)
    internal var pendingOpenPlayer by mutableStateOf(false)

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleDownloadIntent(intent)
    }

    private fun handleDownloadIntent(intent: android.content.Intent) {
        // ADR-0052 §6/§7 — the extras contract lives in routeNotificationIntent,
        // next to the builders the notification producers use. The tests exercise
        // the same reader, so a one-sided key rename cannot ship silently.
        val route = routeNotificationIntent(intent)
        if (route.openPeopleNew) {
            pendingPeopleNew = true
            // ADR-0052 §6 — the notification names a person; carry that identity
            // so the tap opens their page instead of the general feed. An absent
            // or malformed role degrades to the EXPLORE fallback, never a crash.
            pendingPeopleNewName = route.peopleNewName
            pendingPeopleNewRole = route.peopleNewRole
        }
        if (route.openPlayer) pendingOpenPlayer = true
        route.bookId?.let { pendingBookId = it }
        route.sourceImport?.let { pendingSourceImport = it }
        // Spec-53 T4 — a system share ("Поділитися → Слухайка") or a VIEW of
        // a supported link opens the submission door with the link prefilled.
        val shared = when (intent.action) {
            android.content.Intent.ACTION_SEND ->
                com.slukhayka.audiobooks.data.ingest.sharedSubmissionUrlOf(
                    intent.getStringExtra(android.content.Intent.EXTRA_TEXT)
                )
            android.content.Intent.ACTION_VIEW ->
                com.slukhayka.audiobooks.data.ingest.sharedSubmissionUrlOf(intent.dataString)
            else -> null
        }
        if (shared != null) {
            androidx.lifecycle.ViewModelProvider(this)[com.slukhayka.audiobooks.ui.MainViewModel::class.java]
                .onSharedSubmission(shared)
        }
    }

    override fun attachBaseContext(newBase: Context) {
        // Spec-45 (#405) — the UI language is a stored preference (system | uk | en);
        // SYSTEM leaves the context unpinned, a concrete locale localizes the app
        // AND Material/embedded library resources together.
        //
        // #1723 — this is the ONE startup read that stays synchronous, on
        // purpose: the locale must be known before the Activity context exists,
        // and a value applied after the first frame would re-create the
        // Activity (a visible language flash). The file is tiny and read once
        // per process here; every other startup preference moved to
        // StartupReads on IO.
        super.attachBaseContext(newBase.withAppLocale(AppLocalePrefs(newBase).locale))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        handleDownloadIntent(intent)
        super.onCreate(savedInstanceState)
        // #1478 — the Listen shelves' copy follows the STORED UI language, and
        // on API < 33 that choice is pinned on the Activity's context: rebuild
        // it after every (re)create so a language switch is reflected.
        androidx.lifecycle.ViewModelProvider(this)[com.slukhayka.audiobooks.ui.MainViewModel::class.java]
            .listenShelves.onUiLocaleApplied()
        // #532 — the cold-start seed MUST run at APP startup, not from a
        // screen's composition: a clean install opens on Слухати, so a
        // HomeScreen-only trigger left the bundled seed unimported (measured
        // on-device: no ColdStartSeed log, empty library offline).
        lifecycleScope.launch { App.instance.coldStartSeed.runOnce() }
        // #528 — repair chapter durations the interstitial poisoned.
        lifecycleScope.launch { App.instance.chapterDurationRepair.runOnce() }
        enableEdgeToEdge()
        
        setContent {
            // Plan 2026-2027 — the visible theme follows the listener's choice;
            // migrated screens resolve it to paper/ink, the rest to the legacy
            // light/dark pair, so one switch moves the whole app.
            //
            // #1723 — theme and density are the second deliberate synchronous
            // read: they decide the FIRST frame's colors and rhythm, and a
            // post-frame correction is exactly the visible flash the issue
            // forbids. The store reads one small prefs file once; every other
            // startup preference goes through StartupReads on IO.
            val appearance = remember { AppearancePreferencesStore(this) }
            val themeMode by appearance.themeMode.collectAsState()
            val density by appearance.density.collectAsState()
            val glass by appearance.glass.collectAsState()
            val systemDark = androidx.compose.foundation.isSystemInDarkTheme()
            val darkTheme = when (themeMode) {
                AppThemeMode.AUTO -> systemDark
                AppThemeMode.PAPER -> false
                AppThemeMode.INK -> true
            }
            androidx.compose.runtime.CompositionLocalProvider(
                com.slukhayka.audiobooks.ui.theme.LocalContentDensity provides density,
                com.slukhayka.audiobooks.ui.theme.LocalHorizonGlass provides (glass && android.os.Build.VERSION.SDK_INT >= 31)
            ) {
                AudiobookTheme(darkTheme = darkTheme) {
                    AudiobookApp(appearance = appearance)
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        App.instance.crashReporting.setAppVisibility(AppVisibility.FOREGROUND)
    }

    override fun onStop() {
        App.instance.crashReporting.setAppVisibility(AppVisibility.BACKGROUND)
        super.onStop()
    }
}

@Composable
fun AudiobookApp(
    viewModel: MainViewModel = viewModel(),
    // Optional for tests and previews: the app passes the one store it created
    // before the theme, so the switch and the rendered scheme cannot drift.
    appearance: AppearancePreferencesStore? = null,
) {
    val context = LocalContext.current
    val appearanceStore = appearance ?: remember { AppearancePreferencesStore(context) }
    val playerAlwaysInk by appearanceStore.playerAlwaysInk.collectAsState()
    // ADR-0052 — the two event families' app-level mutes, read by the notifiers
    // at their posting seam and by the settings section.
    val notificationPreferences = remember { App.instance.notificationPreferences }
    val notificationSourceAppearance by notificationPreferences.sourceAppearanceEnabled.collectAsState()
    val notificationPeopleNewArrivals by notificationPreferences.peopleNewArrivalsEnabled.collectAsState()
    val systemNotificationsEnabled = rememberSystemNotificationsEnabled()
    // #900 — the window's own width decides the navigation surface and (from
    // here on) which screens show a list with its detail beside it.
    val windowLayout = rememberWindowLayout()
    val selectedTab by viewModel.selectedTab.collectAsState()
    val selectedBookId by viewModel.selectedBookId.collectAsState()
    // A shelf tap opens details over the current route without changing the
    // player session. System Back and the toolbar must restore the same route.
    var shelfDetailId by rememberSaveable { mutableStateOf<String?>(null) }
    var shelfOriginId by rememberSaveable { mutableStateOf<String?>(null) }
    var shelfBrowser by rememberSaveable { mutableStateOf<String?>(null) }
    var shelfOverChild by rememberSaveable { mutableStateOf(false) }
    fun clearShelfRoute() {
        shelfDetailId = null
        shelfOriginId = null
        shelfBrowser = null
        shelfOverChild = false
    }
    fun returnToPlayer() {
        val origin = shelfOriginId
        clearShelfRoute()
        if (selectedBookId != origin) viewModel.selectBook(origin)
        viewModel.setShowFullPlayer(true)
    }
    var libraryImportOpen by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(selectedTab) {
        if (selectedTab != SelectedTab.LIBRARY) libraryImportOpen = false
    }
    var libraryBookFocusReturnId by rememberSaveable { mutableStateOf<String?>(null) }
    var settingsReturnDestination by rememberSaveable { mutableStateOf<SettingsDestination?>(null) }
    // #860 — Settings left the bottom bar: the gear opens it from a root, and
    // BACK must return to THAT root, not to the first one.
    var settingsReturnTab by rememberSaveable { mutableStateOf(SelectedTab.EXPLORE) }
    // #1812 — a gear is a FRESH entry: clear the row to restore, so the
    // one-shot return focus cannot steal the heading from the next visit.
    var settingsViaProfile by rememberSaveable { mutableStateOf(false) }
    val openSettings: (SelectedTab) -> Unit = { tab ->
        settingsViaProfile = false
        settingsReturnTab = tab
        settingsReturnDestination = null
        viewModel.selectTab(SelectedTab.SETTINGS)
    }
    // #871 — every tab renders inside TabSaveableHost (see its KDoc): a tab
    // leaves the composition when another is selected, so its rememberSaveable
    // state (scroll, filters, search) is kept keyed by the tab.
    var collectionBookReturns by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var collectionMemberOrigin by rememberSaveable { mutableStateOf<String?>(null) }
    val returnFromCollectionMember: () -> Boolean = {
        val origin = collectionBookReturns.lastOrNull()
        collectionMemberOrigin = null
        if (origin == null) false else {
            collectionBookReturns = collectionBookReturns.dropLast(1)
            viewModel.selectBook(origin)
            true
        }
    }
    var bookDetailChildOrigin by rememberSaveable { mutableStateOf<String?>(null) }
    var bookDetailChildEditionId by rememberSaveable { mutableStateOf<String?>(null) }
    var bookDetailChildRouteOpen by rememberSaveable { mutableStateOf(false) }
    var peopleFocusReturnPath by rememberSaveable { mutableStateOf<String?>(null) }
    var seriesIndexFocusReturnUrl by rememberSaveable { mutableStateOf<String?>(null) }
    var secondaryBookRoute by rememberSaveable(stateSaver = SecondaryBookRouteFrameSaver) {
        mutableStateOf(SecondaryBookRouteFrame())
    }
    val peopleListState = rememberLazyListState()
    val seriesIndexGridState = rememberLazyGridState()
    val seriesBookListState = rememberLazyListState()
    val genreBookListState = rememberLazyListState()
    val top100BookListState = rememberLazyListState()
    val personBookListState = rememberLazyListState()
    val showFullPlayer by viewModel.showFullPlayer.collectAsState()
    // Start beside the current page. Expansion lasts for this player visit.
    var playerExpanded by rememberSaveable(showFullPlayer) { mutableStateOf(false) }
    val playerPaneOpen = rememberShowsPlayerPane(showFullPlayer) && !playerExpanded
    // The AnimatedVisibility further down is the MODAL, so it is visible only
    // where the player is not a pane. On a window with room the content beside
    // the player stays visible and reachable, and the Scaffold must not hide it
    // from TalkBack the way it hides a modal background.
    val fullPlayerOverlayVisible = showFullPlayer && !playerPaneOpen
    val fullPlayerTransition = updateTransition(
        targetState = fullPlayerOverlayVisible,
        label = "full player"
    )
    val fullPlayerModalActive = shouldHideAppBackgroundForFullPlayerTransition(
        currentState = fullPlayerTransition.currentState,
        targetState = fullPlayerTransition.targetState
    )
    // F2 of the 2026-10-28 device audit — the system bars are chrome of the
    // CHOSEN theme, not of the system theme. `enableEdgeToEdge()` alone reads
    // Configuration.uiMode, so a forced «Папір» over a dark system drew white
    // icons on paper (1.05:1) and left the legacy window colour as a visible
    // band above the new paper body. Resolved once here, where both inputs
    // live: the outer legacy scheme states the app-wide choice, and the
    // full-screen player is the product's known always-ink exception.
    val appDarkTheme = isPaperInkInkTheme()
    val systemBarsDark = systemBarsDarkTheme(
        appDarkTheme = appDarkTheme,
        fullPlayerOverlayVisible = fullPlayerOverlayVisible,
        playerAlwaysInk = playerAlwaysInk,
    )
    PaperInkSystemBars(darkTheme = systemBarsDark)
    val systemBarsGround = systemBarAppearanceFor(systemBarsDark).ground
    var fullPlayerContentPresent by remember { mutableStateOf(false) }
    val miniPlayerDismissed by viewModel.miniPlayerDismissed.collectAsState()
    // #1705 — the root reads only whether a book is present, never the 1 Hz
    // PlayerState itself: the per-tick collection now lives inside
    // [MiniPlayerHost]. A position tick therefore invalidates only the bar, not
    // this composition (and the Scaffold's bottomBar slot that holds the
    // navigation bar with it).
    val barHasBook by viewModel.hasPlayerBook.collectAsState()
    // Only subscribe to shelves while Listen can supply its own transport.
    val listenHeroVisible = if (selectedTab == SelectedTab.LISTEN) {
        val shelves = viewModel.listenShelves.state.collectAsState()
        remember(shelves) { derivedStateOf { shelves.value.heroVisible } }.value
    } else false
    // #1205 — the bar's own gate, asked in the bar's OWN words
    // ([miniPlayerHasBook]): the leading column must not widen for a bar that
    // will draw nothing.
    val miniPlayerVisible = !miniPlayerDismissed &&
        selectedBookId == null && !listenHeroVisible
    // The bar leaves the leading column while the full player is open — pane or
    // modal. That is what the modal does today by covering it, and it is what
    // keeps the player pane on a window with room at the width the audit
    // measured (≈456 dp: the bar would otherwise take 280 dp of it).
    val leadingMiniPlayer = rememberShowsLeadingMiniPlayer(
        miniPlayerVisible && barHasBook && !showFullPlayer
    )
    // Every window without room for that column — every phone, portrait or
    // landscape — keeps the bar in the Scaffold's bottomBar exactly as it was.
    // Where the player IS a pane the bar has no slot at all: the pane is the
    // player, and a full-width strip under it would be the very layout the
    // owner's decision 2 moved away from (and would take ≈76 dp off the pane).
    val bottomMiniPlayer = miniPlayerVisible && !leadingMiniPlayer && !playerPaneOpen
    val narrationSwitchPrompt by viewModel.narrationSwitchPrompt.collectAsState()
    val crashReporting = App.instance.crashReporting
    val crashReportingState by crashReporting.state.collectAsState()
    val firstLanguageChoice = App.instance.firstLanguageChoice
    val profileOpen by viewModel.profileOpen.collectAsState()
    val firstChoicePending by firstLanguageChoice.visible.collectAsState()
    // A catalogue read can finish after the listener has already navigated away.
    val firstChoiceVisible = firstChoicePending && selectedTab == SelectedTab.LISTEN &&
        selectedBookId == null && shelfDetailId == null && !profileOpen && !showFullPlayer &&
        !crashReportingState.shouldShowPrompt && narrationSwitchPrompt == null
    val firstChoiceLanguages by firstLanguageChoice.languages.collectAsState()
    var appVisibility by remember { mutableStateOf(AppVisibility.FOREGROUND) }
    val lifecycleOwner = LocalLifecycleOwner.current
    // The ONE root host: achievement notices and the Listen «Повернути» offer
    // both ride it.
    val rootSnackbar = remember { SnackbarHostState() }
    // #1703 — the Listen undo is created at the ROOT, not inside the tab: its
    // scope must outlive a tab switch, because changing tabs leaves the tab's
    // composition (and would cancel a tab-owned `showSnackbar`). The host is
    // the same one, so the offer and its scope share one lifetime.
    val rootScope = rememberCoroutineScope()
    val rootTabStateHolder = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    var lastDisplayedBook by remember { mutableStateOf(selectedBookId) }
    val memberActionState by viewModel.catalogCardActionState.collectAsState()
    LaunchedEffect(memberActionState) {
        when (memberActionState) {
            is com.slukhayka.audiobooks.ui.catalog.CatalogCardActionState.Failed,
            is com.slukhayka.audiobooks.ui.catalog.CatalogCardActionState.BrowserRequired,
            is com.slukhayka.audiobooks.ui.catalog.CatalogCardActionState.Cancelled -> collectionMemberOrigin = null
            else -> Unit
        }
    }
    LaunchedEffect(selectedBookId) {
        val shelfBook = shelfDetailId
        if (selectedBookId == null || (shelfBook != null && selectedBookId != shelfBook &&
                shelfBook !in collectionBookReturns && collectionMemberOrigin != shelfBook)
        ) clearShelfRoute()
        val origin = collectionMemberOrigin
        if (origin != null && selectedBookId != null && selectedBookId != origin) {
            collectionBookReturns = collectionBookReturns + origin
            collectionMemberOrigin = null
            bookDetailChildRouteOpen = false
            bookDetailChildOrigin = null
            bookDetailChildEditionId = null
        }
        lastDisplayedBook?.takeIf { it != selectedBookId && it !in collectionBookReturns && it != shelfOriginId }?.let {
            rootTabStateHolder.removeState("book_detail_$it")
        }
        lastDisplayedBook = selectedBookId
        if (selectedBookId == null) {
            collectionBookReturns = emptyList()
            collectionMemberOrigin = null
        }
    }
    val listenDismissedMessage = stringResource(R.string.listen_dismissed_message)
    val listenUndoLabel = stringResource(R.string.listen_dismiss_undo)
    val listenDismissUndo = remember(rootSnackbar, rootScope, listenDismissedMessage, listenUndoLabel) {
        ListenDismissUndo(
            snackbarHostState = rootSnackbar,
            scope = rootScope,
            message = listenDismissedMessage,
            actionLabel = listenUndoLabel,
            onDismiss = viewModel.listenShelves::dismissBook,
            onUndo = viewModel.listenShelves::undismissBook,
        )
    }
    val allowAchievementNotices = !crashReportingState.shouldShowPrompt && !firstChoiceVisible &&
        narrationSwitchPrompt == null && !fullPlayerModalActive && !fullPlayerContentPresent
    LaunchedEffect(lifecycleOwner, allowAchievementNotices) {
        if (allowAchievementNotices) lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            // collect, not collectLatest: committing seenAt must not cancel this snackbar.
            App.instance.achievements.earned.collect {
                // ADR-0063 §7 — nothing is announced before the historical
                // snapshot has been recorded and silenced. The gate is the
                // engine's own fact, not a timing assumption: without it a
                // legacy unseen award could be claimed while `silencePending`
                // is still in flight, and §7 would hold by luck.
                if (!App.instance.achievements.backfilled) return@collect
                while (true) {
                    val earned = App.instance.achievements.takeNotice() ?: break
                    rootSnackbar.showSnackbar(
                        com.slukhayka.audiobooks.ui.achievements.achievementNotice(context, earned.id),
                        duration = SnackbarDuration.Short)
                }
            }
        }
    }

    // #705 (T7) — the showcase's outcome, shown where the action was taken. A
    // refusal reported on another screen (the library's snackbar) would arrive
    // at the wrong moment, or never.
    val showcasePublishMessage by viewModel.publishMessage.collectAsState()
    LaunchedEffect(showcasePublishMessage) {
        showcasePublishMessage?.let { message ->
            rootSnackbar.showSnackbar(message, duration = SnackbarDuration.Short)
            viewModel.consumePublishMessage()
        }
    }

    DisposableEffect(lifecycleOwner) {
        App.instance.crashContextTracker.updateAppVisibility(AppVisibility.FOREGROUND)
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> viewModel.onLocalAccessPaused()
                Lifecycle.Event.ON_RESUME -> viewModel.onLocalAccessResumed()
                else -> Unit
            }
            appVisibility = when (event) {
                Lifecycle.Event.ON_START,
                Lifecycle.Event.ON_RESUME -> AppVisibility.FOREGROUND
                Lifecycle.Event.ON_STOP -> AppVisibility.BACKGROUND
                else -> appVisibility
            }
            App.instance.crashContextTracker.updateAppVisibility(appVisibility)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    if (crashReportingState.shouldShowPrompt) {
        CrashReportConsentPrompt(
            onAllow = crashReporting::allowTriggeringReport,
            onDeny = crashReporting::denyTriggeringReport
        )
    }

    // Spec-51 (#742) T2: the one-time First Language Choice uses local catalogue data.
    // EVERY action (including dismissal)
    // answers permanently through the engine's persisted marker.
    if (firstChoiceVisible) {
        FirstLanguageChoiceScreen(
            languages = firstChoiceLanguages,
            onUkrainianOnly = {
                firstLanguageChoice.ukrainianOnly()
                viewModel.selectTab(SelectedTab.EXPLORE)
            },
            onDone = { languages ->
                firstLanguageChoice.apply(languages)
                viewModel.selectTab(SelectedTab.EXPLORE)
            }
        )
    }

    narrationSwitchPrompt?.let { prompt ->
        NarrationSwitchConfirmationPrompt(
            prompt = prompt,
            onConfirm = viewModel::confirmNarrationSwitch,
            onDismiss = viewModel::dismissNarrationSwitch
        )
    }

    // Android 13+ requires a runtime POST_NOTIFICATIONS grant for the media
    // playback notification to be visible (background audio itself still works
    // without it, but the transport controls would be hidden).
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* result ignored: audio plays either way */ }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            viewModel.playerState.first { it.isPlaying }
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // #393 + ADR-0052 §6: consume the notification tap to open book detail.
    // Keyed on the pending field (not Unit) so a WARM onNewIntent under
    // launchMode="singleTop" also navigates; the field is cleared on consume,
    // which is exactly the cold-start behaviour as before.
    val mainActivity = context as? MainActivity
    LaunchedEffect(mainActivity?.pendingBookId) {
        val activity = mainActivity ?: return@LaunchedEffect
        val bookId = activity.pendingBookId ?: return@LaunchedEffect
        activity.pendingBookId = null
        viewModel.selectBook(bookId)
    }
    LaunchedEffect(mainActivity?.pendingPeopleNew) {
        val activity = mainActivity ?: return@LaunchedEffect
        if (!activity.pendingPeopleNew) return@LaunchedEffect
        // ADR-0052 §6 — the alert names a person, so its tap opens THAT page;
        // the EXPLORE feed stays the fallback when no person can be resolved.
        val name = activity.pendingPeopleNewName
        val role = activity.pendingPeopleNewRole
        activity.pendingPeopleNew = false
        activity.pendingPeopleNewName = null
        activity.pendingPeopleNewRole = null
        if (!name.isNullOrBlank() && role != null) {
            viewModel.openPersonBooks(
                CatalogPerson(name, bookPersonPath(personRoleSegment(role), name), 0, role)
            )
        } else {
            viewModel.selectTab(SelectedTab.EXPLORE)
        }
    }
    LaunchedEffect(mainActivity?.pendingSourceImport) {
        val activity = mainActivity ?: return@LaunchedEffect
        val request = activity.pendingSourceImport ?: return@LaunchedEffect
        activity.pendingSourceImport = null
        viewModel.importWatchedSourceAndOpen(
            request.sourceId, request.sourceUrl, request.identity
        )
    }
    LaunchedEffect(mainActivity?.pendingOpenPlayer) {
        val activity = mainActivity ?: return@LaunchedEffect
        if (!activity.pendingOpenPlayer) return@LaunchedEffect
        activity.pendingOpenPlayer = false
        viewModel.setShowFullPlayer(true)
    }

    val selectedWebSource by viewModel.selectedWebSource.collectAsState()
    val shelfDetailOpen = shelfDetailOnTop(
        shelfDetailId, selectedBookId, shelfBrowser, selectedWebSource?.sourceId,
        shelfOverChild, bookDetailChildRouteOpen,
    )
    val hiddenAutomaticRecovery = selectedWebSource?.let {
        it.automaticRecovery && !it.cloudflareChallenge
    } == true
    val hiddenAuthors by viewModel.hiddenAuthors.collectAsState()
    val selectedSeries by viewModel.selectedSeries.collectAsState()
    val seriesIndexOpen by viewModel.seriesIndexOpen.collectAsState()
    val collectionsIndexOpen by viewModel.collectionsIndexOpen.collectAsState()
    val storageDestinationOpen by viewModel.storageDestinationOpen.collectAsState()
    val privacySettingsOpen by viewModel.privacySettingsOpen.collectAsState()
    val recommendationSettingsOpen by viewModel.recommendationSettingsOpen.collectAsState()
    val contentLanguagesOpen by viewModel.contentLanguagesOpen.collectAsState()
    val contentLanguageOptions by viewModel.contentLanguageOptions.collectAsState()
    val sourceAudioRefusalOpen by viewModel.sourceAudioRefusalOpen.collectAsState()
    val appLocaleOpen by viewModel.appLocaleOpen.collectAsState()
    // #704 (T6) — the «Досягнення» destination and its three inputs.
    val achievementsOpen by viewModel.achievementsOpen.collectAsState()
    val achievementsBoard by viewModel.achievementsBoard.collectAsState()
    val listenerTitle by viewModel.listenerTitle.collectAsState()
    val achievementShowcase by viewModel.achievementShowcase.collectAsState()
    // F18 — the hero's ring inputs and the current-week strip.
    val achievementProgress by viewModel.achievementProgress.collectAsState()
    val achievementWeek by viewModel.achievementWeek.collectAsState()
    // #705 (T7) — the showcase's public life: whether it is published, whether
    // there is a profile for it, and the pending consent.
    val showcasePublished by viewModel.showcasePublished.collectAsState()
    val showcasePublishable by viewModel.showcasePublishable.collectAsState()
    val showcasePreview by viewModel.showcasePreview.collectAsState()
    val profileState = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val selectedGenre by viewModel.selectedGenre.collectAsState()
    val selectedTop100 by viewModel.selectedTop100.collectAsState()
    val selectedPeopleKind by viewModel.selectedPeopleKind.collectAsState()
    val selectedPerson by viewModel.selectedPerson.collectAsState()
    val authorsIndexOpen by viewModel.authorsIndexOpen.collectAsState()
    val authorsIndexResults by viewModel.authorsIndexResults.collectAsState()
    // #898 — the listener's own pseudonym for the friends feed. The identity
    // resolves in the background (spec-40), so this is null for the first
    // frames; an empty feed renders the same empty state either way.
    val listenerProfile by viewModel.listenerIdentity.collectAsState()
    com.slukhayka.audiobooks.ui.screens.collections.CollectionVoteFeedback(
        viewModel.collectionVotes, listenerProfile?.uid, rootSnackbar,
        hostVisible = !fullPlayerModalActive && !fullPlayerContentPresent && !firstChoiceVisible &&
            !crashReportingState.shouldShowPrompt && narrationSwitchPrompt == null && showcasePreview == null,
    )
    // #916 — the real, locally stored social state (accepted friends, both
    // block directions). It is EMPTY until a friendship or a block is actually
    // recorded; the screen then shows its honest empty state rather than an
    // invented one (§6.4).
    val socialSnapshot by viewModel.socialSnapshot.collectAsState()
    val secondaryBookParentActive = when (secondaryBookRoute.parent) {
        SecondaryBookParent.SERIES -> selectedSeries != null
        SecondaryBookParent.GENRE -> selectedGenre != null
        SecondaryBookParent.TOP_100 -> selectedTop100
        SecondaryBookParent.PERSON -> selectedPerson != null
        null -> false
    }
    val effectiveSecondaryBookRoute = secondaryBookRoute.withSelectedDetail(
        selectedBookId = selectedBookId,
        parentActive = secondaryBookParentActive
    )
    val secondaryBookDetailOpen = effectiveSecondaryBookRoute.ownsDetail(
        selectedBookId = selectedBookId,
        parentActive = secondaryBookParentActive
    )
    LaunchedEffect(selectedBookId, secondaryBookParentActive) {
        if (effectiveSecondaryBookRoute != secondaryBookRoute) {
            secondaryBookRoute = effectiveSecondaryBookRoute
        } else {
            val retainedRoute = secondaryBookRoute.afterParentState(
                parentActive = secondaryBookParentActive,
                childRouteOpen = bookDetailChildRouteOpen
            )
            if (retainedRoute != secondaryBookRoute) {
                secondaryBookRoute = retainedRoute
            }
        }
    }
    val bookDetailChildFocusOrigin = bookDetailChildOrigin?.let { origin ->
        runCatching { BookDetailLinkOrigin.valueOf(origin) }.getOrNull()
    }

    fun closeBookDetailChildRoute() {
        bookDetailChildRouteOpen = false
        when (bookDetailChildFocusOrigin) {
            BookDetailLinkOrigin.SERIES -> {
                viewModel.closeSeries()
                if (secondaryBookRoute.parent == SecondaryBookParent.SERIES) {
                    if (secondaryBookRoute.parentTitle.isNotEmpty() &&
                        secondaryBookRoute.parentUrl.isNotEmpty()
                    ) {
                        viewModel.openSeries(
                            secondaryBookRoute.parentTitle,
                            secondaryBookRoute.parentUrl
                        )
                    }
                }
            }
            BookDetailLinkOrigin.AUTHOR,
            BookDetailLinkOrigin.NARRATOR -> {
                viewModel.closePersonBooks()
                if (secondaryBookRoute.parent == SecondaryBookParent.PERSON) {
                    if (secondaryBookRoute.parentName.isNotEmpty() &&
                        secondaryBookRoute.parentPath.isNotEmpty() &&
                        secondaryBookRoute.parentRole != null
                    ) {
                        viewModel.openPersonBooks(
                            CatalogPerson(
                                secondaryBookRoute.parentName,
                                secondaryBookRoute.parentPath,
                                0,
                                requireNotNull(secondaryBookRoute.parentRole)
                            )
                        )
                    }
                }
            }
            null -> Unit
        }
    }

    var profileOrigin by rememberSaveable { mutableStateOf(SelectedTab.LISTEN) }
    val returnToProfile: () -> Unit = {
        viewModel.selectTab(profileOrigin)
        viewModel.openProfileSettings()
    }
    val leaveSettings: () -> Unit = {
        if (settingsViaProfile) {
            settingsViaProfile = false
            returnToProfile()
        } else viewModel.selectTab(settingsReturnTab)
    }
    BackHandler(enabled = selectedTab == SelectedTab.FRIENDS && selectedBookId == null) {
        returnToProfile()
    }
    // #860 — from Settings, BACK returns to the root the gear was tapped on.
    // It is enabled only while Settings is the visible root, so it never
    // competes with the detail/player handler below.
    BackHandler(enabled = selectedTab == SelectedTab.SETTINGS && selectedBookId == null) {
        leaveSettings()
    }

    // Handle system back press
    BackHandler(enabled = selectedBookId != null ||
        selectedWebSource != null || selectedSeries != null || seriesIndexOpen || collectionsIndexOpen ||
        storageDestinationOpen || privacySettingsOpen || recommendationSettingsOpen || contentLanguagesOpen ||
        sourceAudioRefusalOpen || appLocaleOpen || achievementsOpen || profileOpen || selectedGenre != null ||
        selectedTop100 || selectedPeopleKind != null || selectedPerson != null ||
        authorsIndexOpen) {
        if (shelfDetailOpen) {
            returnToPlayer()
        } else if (selectedWebSource != null) {
            viewModel.closeWebSource()
        } else if (bookDetailChildRouteOpen) {
            closeBookDetailChildRoute()
        } else if (selectedBookId != null && returnFromCollectionMember()) {
            // The originating public collection remains in its book's saved state.
        } else if (secondaryBookDetailOpen || (selectedBookId != null && collectionsIndexOpen)) {
            bookDetailChildRouteOpen = false
            bookDetailChildOrigin = null
            bookDetailChildEditionId = null
            viewModel.selectBook(null)
        } else if (selectedSeries != null) {
            // A series opened FROM the index keeps the index underneath:
            // back closes the series page first, then the index.
            secondaryBookRoute = SecondaryBookRouteFrame()
            viewModel.closeSeries()
        } else if (seriesIndexOpen) {
            viewModel.closeSeriesIndex()
        } else if (collectionsIndexOpen) {
            viewModel.closeCollectionsIndex()
        } else if (storageDestinationOpen) {
            viewModel.closeStorageDestination()
        } else if (privacySettingsOpen) {
            viewModel.closePrivacySettings()
        } else if (recommendationSettingsOpen) {
            viewModel.closeRecommendationSettings()
        } else if (contentLanguagesOpen) {
            viewModel.closeContentLanguages()
        } else if (sourceAudioRefusalOpen) {
            viewModel.closeSourceAudioRefusal()
        } else if (appLocaleOpen) {
            viewModel.closeAppLocale()
        } else if (achievementsOpen) {
            viewModel.closeAchievements()
        } else if (profileOpen) {
            viewModel.closeProfileSettings()
        } else if (selectedGenre != null) {
            secondaryBookRoute = SecondaryBookRouteFrame()
            viewModel.closeGenre()
        } else if (selectedTop100) {
            secondaryBookRoute = SecondaryBookRouteFrame()
            viewModel.closeTop100()
        } else if (authorsIndexOpen && selectedPerson == null) {
            viewModel.closeAuthorsIndex()
        } else if (selectedPerson != null) {
            secondaryBookRoute = SecondaryBookRouteFrame()
            viewModel.closePersonBooks()
        } else if (selectedPeopleKind != null) {
            viewModel.closePeople()
        } else if (selectedBookId != null) {
            viewModel.selectBook(null)
        }
    }

    // #900 — the wide library layout: the list keeps its place and the page
    // opens beside it.
    val wideDetailPaneOpen = showsWideDetailPane(
        layout = windowLayout,
        tab = selectedTab,
        detailOpen = selectedBookId != null
    )

    // #900 — the Бібліотека list and the book page, wired ONCE so the wide
    // layout and the phone layout cannot drift into two different libraries
    // («лише інша розкладка тих самих», issue #900). These are values, not
    // screens: the wide branch places them side by side, the phone branches
    // place them one at a time, and both get the identical callbacks.
    val libraryRootContent: @Composable () -> Unit = {
        // Plan 2026-2027 — Медіатека is the direction's screen now: the whole
        // root (list, chrome and the wide pane) lives in one paper/ink scheme.
        PaperInkThemedContent {
        LibraryScreen(
            sourceCatalog = viewModel.sourceCatalog,
            onSearchAll = { query -> viewModel.selectTab(SelectedTab.EXPLORE); viewModel.updateSearchQuery(query) },
            onHideCompletedChange = viewModel::setFeedHideFinished,
            onOpenEdition = viewModel::openCollectionEdition,
            onOpenCollectionMember = { member, editionId ->
                rootScope.launch {
                    val local = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        viewModel.libraryEntries.getBookSync(member.key)
                            ?: member.libraryBook?.takeIf { member.result.sources.isEmpty() }
                    }
                    when {
                        editionId != null -> viewModel.openCollectionEdition(member.result, editionId)
                        local != null -> viewModel.selectBook(local.id)
                        member.result.sources.isNotEmpty() -> viewModel.openGlobalSearchResult(member.result)
                    }
                }
            },
            // #860 — the gear opens Settings from THIS root.
            onOpenSettings = { openSettings(SelectedTab.LIBRARY) },
            viewModel = viewModel,
            // ADR-0008 batch 1 (#154): the screen receives the
            // modules it reads from as parameters, wired here
            // from the single adapter (the ViewModel's public
            // module fields — the playerManager precedent).
            libraryEntries = viewModel.libraryEntries,
            listeningState = viewModel.listeningState,
            // ADR-0046 / #1286 — reading progress: writes AND projections.
            readingProgress = viewModel.readingProgress,
            // #401: person bookmarks module (ADR-0008).
            personBookmarks = App.instance.personBookmarks,
            onBookClick = { id ->
                libraryBookFocusReturnId = id
                viewModel.selectBook(id)
            },
            onPlayClick = { book ->
                viewModel.playAudiobook(book)
                viewModel.setShowFullPlayer(true)
            },
            showImportSheet = libraryImportOpen,
            onShowImportSheetChange = { libraryImportOpen = it },
            onBrowseClick = { viewModel.selectTab(SelectedTab.EXPLORE) },
            onPersonClick = { person ->
                viewModel.openPersonBooks(person)
            },
            // #900 — while the page sits BESIDE the list, focus belongs to the
            // page: the return-focus marker is held back (not consumed) so the
            // list can still restore the originating card when the pane closes.
            restoreFocusBookId = libraryBookFocusReturnId.takeIf { !wideDetailPaneOpen },
            onBookFocusRestored = { restoredId ->
                if (libraryBookFocusReturnId == restoredId) {
                    libraryBookFocusReturnId = null
                }
            }
        )
        }
    }

    // #1230 — the book page's local-access recovery doors. The SAF launchers
    // live here (the composition root), exactly like LibraryScreen's import
    // pickers; the page only names the book. A persistable read grant is
    // taken so the relinked document URI survives a process restart.
    var recoveryTargetBookId by remember { mutableStateOf<String?>(null) }
    val recoveryFileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        val bookId = recoveryTargetBookId
        recoveryTargetBookId = null
        if (uri != null && bookId != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            viewModel.recoverLocalAccessWithFile(bookId, uri)
        }
    }
    val recoveryFolderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        val bookId = recoveryTargetBookId
        recoveryTargetBookId = null
        if (uri != null && bookId != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            viewModel.recoverLocalAccessWithFolder(bookId, uri)
        }
    }

    // #2062 — the book page and the full player open the same SAF recovery
    // doors; one picker wiring keeps the actions identical on both surfaces.
    val openRecoveryFilePicker: (String) -> Unit = { bookId ->
        recoveryTargetBookId = bookId
        recoveryFileLauncher.launch(arrayOf("audio/*", "application/ogg", "application/mpeg"))
    }
    val openRecoveryFolderPicker: (String) -> Unit = { bookId ->
        recoveryTargetBookId = bookId
        recoveryFolderLauncher.launch(null)
    }

    val bookDetailContent: @Composable () -> Unit = {
        val detailBook by viewModel.selectedBook.collectAsState()
        val detailGenres = remember(detailBook?.workId) {
            detailBook?.workId?.let { viewModel.sourceCatalog.genresForWork(it) }
                ?: kotlinx.coroutines.flow.flowOf(emptyList())
        }
        val genreFacets by detailGenres.collectAsState(initial = emptyList())
        val detailStateId = selectedBookId.orEmpty()
        rootTabStateHolder.SaveableStateProvider("book_detail_$detailStateId") {
        BookDetailScreen(
            sourceCatalog = viewModel.sourceCatalog,
            onHideCompletedChange = viewModel::setFeedHideFinished,
            onOpenCollectionMember = { book, editionId ->
                val origin = selectedBookId
                rootScope.launch {
                    val local = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        viewModel.libraryEntries.getBookSync(book.key)
                            ?: book.libraryBook?.takeIf { book.result.sources.isEmpty() }
                    }
                    if (viewModel.selectedBookId.value != origin) return@launch
                    collectionMemberOrigin = origin
                    when {
                        editionId != null -> viewModel.openCollectionEdition(book.result, editionId)
                        local != null -> viewModel.selectBook(local.id)
                        book.result.sources.isNotEmpty() -> viewModel.openGlobalSearchResult(book.result)
                        else -> collectionMemberOrigin = null
                    }
                }
            },
            viewModel = viewModel,
            genreFacets = genreFacets,
            onSearchAll = { query ->
                collectionBookReturns = emptyList()
                collectionMemberOrigin = null
                viewModel.closePublicCollection()
                viewModel.closeCuratorProfile()
                viewModel.closeOverviewCollection()
                viewModel.selectTab(SelectedTab.EXPLORE)
                viewModel.updateSearchQuery(query)
            },
            onGenreClick = { genreId ->
                collectionBookReturns = emptyList()
                collectionMemberOrigin = null
                viewModel.closeOverviewCollection()
                viewModel.updateSearchQuery("")
                viewModel.selectBook(null)
                viewModel.setCatalogOverviewMode(true)
                viewModel.setFeedGenreFilters(setOf(genreId))
                viewModel.selectTab(SelectedTab.EXPLORE)
            },
            // ADR-0008 batch 4 (#159): the modules come in as
            // parameters from the composition root.
            listeningState = viewModel.listeningState,
            offlineDownloads = viewModel.offlineDownloads,
            // ADR-0011: the «Інші начитки» block reads the Work's
            // other rendition cards from the module.
            libraryEntries = viewModel.libraryEntries,
            personBookmarks = viewModel.personBookmarks,
            playerModalVisible = fullPlayerContentPresent || fullPlayerModalActive,
            returnFocusOrigin = bookDetailChildFocusOrigin
                ?.takeIf { bookDetailChildEditionId == selectedBookId },
            fullPlayerModalActive = fullPlayerModalActive,
            // #1230 — local-access recovery opens the SAF picker for THIS book.
            onRecoverAccessFile = openRecoveryFilePicker,
            onRecoverAccessFolder = openRecoveryFolderPicker,
            onChildRouteOpened = { origin ->
                shelfOverChild = false
                bookDetailChildRouteOpen = true
                bookDetailChildOrigin = origin.name
                bookDetailChildEditionId = selectedBookId
            },
            onReturnFocusRestored = { origin ->
                if (bookDetailChildOrigin == origin.name) {
                    bookDetailChildOrigin = null
                    bookDetailChildEditionId = null
                }
            }
        )
        }
    }

    // #1205 — the full player's body, wired ONCE for both placements: the
    // full-screen overlay on a window without room, the right pane on a window
    // with it. Two placements, one surface — the same rule #900 wrote for the
    // library («лише інша розкладка тих самих»), so the two routes cannot drift
    // into two players.
    val listeningSummary: @Composable () -> Unit = {
        val stats by remember(viewModel) { viewModel.listeningState.getAllListeningStats() }
            .collectAsState(initial = emptyList())
        val books by viewModel.libraryBooks.collectAsState()
        if (stats.isNotEmpty()) {
            com.slukhayka.audiobooks.ui.screens.ListeningStatsCard(stats, books.size, compact = true)
        }
    }

    val dismissPlayer: () -> Unit = {
        if (hiddenAutomaticRecovery) viewModel.closeWebSource()
        viewModel.setShowFullPlayer(false)
    }
    val playerContent: @Composable () -> Unit = {
        PlayerScreen(
            viewModel = viewModel,
            alwaysInk = playerAlwaysInk,
            onExpand = if (playerPaneOpen) ({ playerExpanded = true }) else null,
            onOpenBook = { id ->
                if (!shelfDetailOpen) shelfOriginId = selectedBookId
                shelfDetailId = id
                shelfBrowser = selectedWebSource?.sourceId
                shelfOverChild = bookDetailChildRouteOpen
                if (selectedBookId != id) viewModel.selectBook(id)
                viewModel.setShowFullPlayer(false)
            },
            // ADR-0008 batch 4 (#159): the module comes in as a parameter from
            // the composition root.
            libraryEntries = viewModel.libraryEntries,
            onRecoverAccessFile = openRecoveryFilePicker,
            onRecoverAccessFolder = openRecoveryFolderPicker,
            onDismiss = dismissPlayer
        )
    }

    // #1205 — ONE mini-player, two slots: the Scaffold's `bottomBar` on a
    // window without room, the leading column under the rail on a window with
    // it. The definition lives in one place on purpose — two placements of one
    // surface must not drift into two bars (the risk the #900 audit named).
    // Closed by a leftward swipe on the bar (TalkBack gets the same action from
    // the summary's actions menu); it returns when audio does.
    val miniPlayerContent: @Composable () -> Unit = {
        MiniPlayerHost(
            playerState = viewModel.playerState,
            viewedBookId = selectedBookId,
            onPlayPauseClick = {
                val current = viewModel.playerManager.playerState.value
                current.currentBook?.let { book ->
                    viewModel.togglePlaybackFromPlayer(
                        book.id,
                        current.currentChapterIndex,
                        current.currentPositionMs
                    )
                }
            },
            onRewind = { viewModel.playerManager.skipBackward(15) },
            onCloseClick = { viewModel.dismissMiniPlayer() },
            onBarClick = { viewModel.setShowFullPlayer(true) }
        )
    }

    // #900 / #1208 / #1235 — «Огляд»: does the list the work was opened FROM
    // stay beside the work's card? The answer lives in ui/adaptive (the one
    // place that decides layouts); it is read into a val HERE, before the list
    // lambdas, because those lists consult it to hold their focus-return marker
    // back.
    //
    // All four book lists of «Огляду» — genre, series, the library rating and a
    // person's works — go through the SAME predicate. Before an explicit tap
    // `secondaryBookDetailOpen` is false, so the list keeps the whole window;
    // there is no empty pane and no first-row auto-selection.
    val wideExploreParent = secondaryBookRoute.parent
    val wideExplorePaneOpen = showsWideExploreDetailPane(
        layout = windowLayout,
        tab = selectedTab,
        detailOpenFromParentList = secondaryBookDetailOpen &&
            exploreParentKeepsListBesideDetail(wideExploreParent)
    )

    // #900 — the «Огляд» book lists, wired ONCE for the same reason the library
    // is: the phone route pushes them full-screen, the wide route keeps them
    // beside the work's card, and both get identical callbacks and the same
    // scroll state.
    //
    // While the pane is open the focus-return marker is HELD BACK (not
    // consumed): the list must not steal focus from the card beside it, and
    // the marker has to survive until the pane closes so the list can restore
    // the originating row then — exactly the library's rule.
    val seriesListContent: @Composable () -> Unit = {
        SeriesScreen(
            viewModel = viewModel,
            onBackClick = {
                secondaryBookRoute = SecondaryBookRouteFrame()
                viewModel.closeSeries()
            },
            onBookClick = { id ->
                secondaryBookRoute = SecondaryBookRouteFrame(
                    parent = SecondaryBookParent.SERIES,
                    originBookId = id,
                    detailBookId = id,
                    parentTitle = selectedSeries?.title.orEmpty(),
                    parentUrl = selectedSeries?.url.orEmpty()
                )
                viewModel.selectBook(id)
            },
            restoreFocusBookId = secondaryBookRoute.originBookId.takeIf {
                !wideExplorePaneOpen && secondaryBookRoute.parent == SecondaryBookParent.SERIES
            },
            onBookFocusRestored = { restoredId ->
                if (secondaryBookRoute.parent == SecondaryBookParent.SERIES &&
                    secondaryBookRoute.originBookId == restoredId
                ) {
                    secondaryBookRoute = SecondaryBookRouteFrame()
                }
            },
            listState = seriesBookListState,
            onNeighbourClick = { work ->
                secondaryBookRoute = SecondaryBookRouteFrame(parent = SecondaryBookParent.SERIES,
                    originBookId = work.id, parentTitle = selectedSeries?.title.orEmpty(), parentUrl = selectedSeries?.url.orEmpty())
                viewModel.openSeriesNeighbour(work)
            }
        )
    }

    val genreListContent: @Composable () -> Unit = {
        GenreScreen(
            viewModel = viewModel,
            onBackClick = {
                secondaryBookRoute = SecondaryBookRouteFrame()
                viewModel.closeGenre()
            },
            onBookClick = { id ->
                secondaryBookRoute = SecondaryBookRouteFrame(
                    parent = SecondaryBookParent.GENRE,
                    originBookId = id,
                    detailBookId = id
                )
                viewModel.selectBook(id)
            },
            restoreFocusBookId = secondaryBookRoute.originBookId.takeIf {
                !wideExplorePaneOpen && secondaryBookRoute.parent == SecondaryBookParent.GENRE
            },
            onBookFocusRestored = { restoredId ->
                if (secondaryBookRoute.parent == SecondaryBookParent.GENRE &&
                    secondaryBookRoute.originBookId == restoredId
                ) {
                    secondaryBookRoute = SecondaryBookRouteFrame()
                }
            },
            listState = genreBookListState
        )
    }

    val top100ListContent: @Composable () -> Unit = {
        LibraryRatingScreen(
            viewModel = viewModel,
            onBackClick = {
                secondaryBookRoute = SecondaryBookRouteFrame()
                viewModel.closeTop100()
            },
            onBookClick = { id ->
                secondaryBookRoute = SecondaryBookRouteFrame(
                    parent = SecondaryBookParent.TOP_100,
                    originBookId = id,
                    detailBookId = id
                )
                viewModel.selectBook(id)
            },
            restoreFocusBookId = secondaryBookRoute.originBookId.takeIf {
                !wideExplorePaneOpen && secondaryBookRoute.parent == SecondaryBookParent.TOP_100
            },
            onBookFocusRestored = { restoredId ->
                if (secondaryBookRoute.parent == SecondaryBookParent.TOP_100 &&
                    secondaryBookRoute.originBookId == restoredId
                ) {
                    secondaryBookRoute = SecondaryBookRouteFrame()
                }
            },
            listState = top100BookListState
        )
    }

    val personListContent: @Composable () -> Unit = {
        PersonBooksScreen(
            viewModel = viewModel,
            personBookmarks = viewModel.personBookmarks,
            onBackClick = {
                secondaryBookRoute = SecondaryBookRouteFrame()
                viewModel.closePersonBooks()
            },
            onBookClick = { id ->
                secondaryBookRoute = SecondaryBookRouteFrame(
                    parent = SecondaryBookParent.PERSON,
                    originBookId = id,
                    detailBookId = id,
                    parentName = selectedPerson?.name.orEmpty(),
                    parentPath = selectedPerson?.path.orEmpty(),
                    parentRole = selectedPerson?.role
                )
                viewModel.selectBook(id)
            },
            restoreFocusBookId = secondaryBookRoute.originBookId.takeIf {
                !wideExplorePaneOpen && secondaryBookRoute.parent == SecondaryBookParent.PERSON
            },
            onBookFocusRestored = { restoredId ->
                if (secondaryBookRoute.parent == SecondaryBookParent.PERSON &&
                    secondaryBookRoute.originBookId == restoredId
                ) {
                    secondaryBookRoute = SecondaryBookRouteFrame()
                }
            },
            listState = personBookListState,
            onOpenCatalogueWork = { work ->
                secondaryBookRoute = SecondaryBookRouteFrame(parent = SecondaryBookParent.PERSON,
                    originBookId = work.workId, parentName = selectedPerson?.name.orEmpty(), parentPath = selectedPerson?.path.orEmpty(), parentRole = selectedPerson?.role)
                viewModel.openCataloguePersonWork(work)
            }
        )
    }

    // The same four lists the phone route pushes. Every parent that
    // [exploreParentKeepsListBesideDetail] names has an entry here, so the wide
    // branch below can always require a non-null content.
    val wideExploreListContent: (@Composable () -> Unit)? = when (wideExploreParent) {
        SecondaryBookParent.SERIES -> seriesListContent
        SecondaryBookParent.GENRE -> genreListContent
        SecondaryBookParent.TOP_100 -> top100ListContent
        SecondaryBookParent.PERSON -> personListContent
        null -> null
    }

    // #705 (T7) — the showcase's consent. Rendered at the top level so it is the
    // same sheet wherever the action was taken from, and so dismissing it can
    // only ever mean "nothing goes out".
    showcasePreview?.let { preview ->
        com.slukhayka.audiobooks.ui.screens.ShowcasePreviewSheet(
            preview = preview,
            onConfirm = { viewModel.confirmPublishShowcase() },
            onDismiss = { viewModel.dismissPublishShowcase() }
        )
    }

    val rootTabUnderDock = windowLayout == WindowLayout.COMPACT &&
        (selectedTab == SelectedTab.LISTEN || selectedTab == SelectedTab.EXPLORE || selectedTab == SelectedTab.LIBRARY) &&
        selectedBookId == null && selectedWebSource == null && !bookDetailChildRouteOpen &&
        selectedSeries == null && !seriesIndexOpen && !collectionsIndexOpen &&
        !storageDestinationOpen && !privacySettingsOpen && !recommendationSettingsOpen &&
        !contentLanguagesOpen && !sourceAudioRefusalOpen && !achievementsOpen &&
        !appLocaleOpen && !profileOpen && selectedGenre == null && !selectedTop100 &&
        !authorsIndexOpen && selectedPerson == null && selectedPeopleKind == null
    val dockBackdrop = if (rootTabUnderDock && LocalHorizonGlass.current &&
        LocalView.current.isHardwareAccelerated
    ) {
        val layer = rememberGraphicsLayer()
        remember(layer) { DockBackdrop(layer) }
    } else null

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            modifier = Modifier
                .testTag("app_background")
                .accessibilityModalBackground(
                    modalVisible = fullPlayerModalActive || crashReportingState.shouldShowPrompt ||
                        firstChoiceVisible || narrationSwitchPrompt != null ||
                        showcasePreview != null
                ),
            // F2 — the ground BEHIND the edge-to-edge bars comes from the same
            // resolved palette as the bar glyphs, so the strip above the status
            // bar cannot show legacy paper above a paper-ink body.
            containerColor = systemBarsGround,
            snackbarHost = {
                SnackbarHost(rootSnackbar,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp))
            },
            bottomBar = {
                // #1711 — only a bar that DRAWS something is emitted. An empty
                // Column is still a bottomBar placeable, so M3 Scaffold reports
                // bottomBarHeight = 0 and never falls back to
                // contentWindowInsets.bottom. On EXPANDED the rail replaces the
                // bar, so the Scaffold itself must hand the content the
                // navigation-bar inset.
                if (windowLayout == WindowLayout.COMPACT || bottomMiniPlayer) {
                    com.slukhayka.audiobooks.ui.components.paperink.ListeningDock(
                        joined = windowLayout == WindowLayout.COMPACT && bottomMiniPlayer,
                        backdrop = dockBackdrop,
                    ) {
                        // #1205 — the phone's slot for the bar. A window with
                        // room draws the same [miniPlayerContent] in its leading
                        // column instead (see AdaptiveNavigationLayout below),
                        // so this slot stays empty there and the content
                        // rectangle keeps its height.
                        if (bottomMiniPlayer) {
                            // #1711 — in the 600–839 dp band there is no
                            // AppBottomBar under the bar, so this line is the
                            // LAST thing the Scaffold draws at the bottom: it
                            // carries the navigation-bar inset itself. On a
                            // phone the AppBottomBar below already does.
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(
                                        if (windowLayout == WindowLayout.EXPANDED) {
                                            Modifier.navigationBarsPadding()
                                        } else {
                                            Modifier
                                        }
                                    )
                            ) {
                                miniPlayerContent()
                            }
                        }

                        // On a wide window the rail leads
                        // instead, so this slot draws nothing (see
                        // AdaptiveNavigationLayout).
                        AppBottomBarSlot(
                            layout = windowLayout,
                            selectedTab = selectedTab,
                            bookDetailOpen = selectedBookId != null,
                            onSelect = { tab ->
                                clearShelfRoute()
                                secondaryBookRoute = SecondaryBookRouteFrame()
                                bookDetailChildRouteOpen = false
                                bookDetailChildOrigin = null
                                bookDetailChildEditionId = null
                                viewModel.selectTab(tab)
                            }
                        )
                    }
                }
            }
        ) { innerPadding ->
            val bodyPadding = if (rootTabUnderDock) PaddingValues(
                start = innerPadding.calculateStartPadding(LocalLayoutDirection.current),
                top = innerPadding.calculateTopPadding(),
                end = innerPadding.calculateEndPadding(LocalLayoutDirection.current),
            ) else innerPadding
            val dockContentInset = if (rootTabUnderDock) {
                val ime = with(LocalDensity.current) { WindowInsets.ime.getBottom(this).toDp() }
                (innerPadding.calculateBottomPadding() - ime).coerceAtLeast(0.dp)
            } else 0.dp
            AdaptiveNavigationLayout(
                layout = windowLayout,
                selectedTab = selectedTab,
                bookDetailOpen = selectedBookId != null,
                onSelect = { tab ->
                    clearShelfRoute()
                    secondaryBookRoute = SecondaryBookRouteFrame()
                    bookDetailChildRouteOpen = false
                    bookDetailChildOrigin = null
                    bookDetailChildEditionId = null
                    viewModel.selectTab(tab)
                },
                // #1205 — the second slot of the same bar: the leading column,
                // under the rail, on a window with room for it. #1711 — with no
                // bottomBar on EXPANDED, this column sits outside the content
                // Box that pays the navigation-bar inset, so the slot carries
                // it itself (see AdaptiveNavigationLayout).
                miniPlayer = miniPlayerContent.takeIf { leadingMiniPlayer }
            ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bodyPadding)
                    // #1711 — the host has already paid these insets. Nested
                    // Scaffolds (IndexScreenScaffold, SettingsDestinationScaffold)
                    // and the player's own top bar must not add them a second
                    // time.
                    .consumeWindowInsets(bodyPadding)
                    // #1712 — the one IME padding for the whole window content.
                    // It sits on the content container, below the Scaffold
                    // whose contentWindowInsets carry the system bars, so one
                    // keyboard inset is applied once and consumed for the
                    // screens below.
                    .imePadding()
                    .then(dockBackdrop?.record ?: Modifier)
            ) {
                // #1205 — the Scaffold's content as ONE value: the phone
                // route draws it alone, a window with room draws it beside the
                // player pane (the file's own idiom — libraryRootContent,
                // bookDetailContent).
                val appContent: @Composable () -> Unit = {
                    when {
                        shelfDetailOpen -> bookDetailContent()

                        // Spec-13 T3: a WebView-pattern source's browser surface
                        // (4read + sluhay). Fullscreen pushed destination; 4read
                        // remains available in release for session recovery.
                        selectedWebSource != null -> WebSourceBrowserScreen(
                            viewModel = viewModel,
                            sourceId = selectedWebSource!!.sourceId,
                            homeUrl = selectedWebSource!!.homeUrl,
                            displayName = selectedWebSource!!.displayName,
                            recoveryBookId = selectedWebSource!!.recoveryBookId,
                            recoveryChapterIndex = selectedWebSource!!.recoveryChapterIndex,
                            recoveryPositionMs = selectedWebSource!!.recoveryPositionMs,
                            automaticRecovery = selectedWebSource!!.automaticRecovery,
                            cloudflareChallenge = selectedWebSource!!.cloudflareChallenge,
                            onCloudflareChallengeChanged = { required ->
                                viewModel.setRecoveryCloudflareChallenge(required)
                            },
                            onAutomaticRecoveryFailed = viewModel::failAutomaticBrowserRecovery,
                            onClose = { viewModel.closeWebSource() }
                        )

                        bookDetailChildRouteOpen &&
                            bookDetailChildFocusOrigin == BookDetailLinkOrigin.SERIES &&
                            selectedSeries != null -> SeriesScreen(
                            viewModel = viewModel,
                            onBackClick = { closeBookDetailChildRoute() },
                            onBookClick = { id ->
                                val childSeries = selectedSeries
                                closeBookDetailChildRoute()
                                bookDetailChildOrigin = null
                                bookDetailChildEditionId = null
                                if (childSeries != null) {
                                    viewModel.openSeries(childSeries.title, childSeries.url)
                                    secondaryBookRoute = SecondaryBookRouteFrame(
                                        parent = SecondaryBookParent.SERIES,
                                        originBookId = id,
                                        detailBookId = id,
                                        parentTitle = childSeries.title,
                                        parentUrl = childSeries.url
                                    )
                                }
                                viewModel.selectBook(id)
                            }
                        )

                        bookDetailChildRouteOpen &&
                            bookDetailChildFocusOrigin in setOf(
                                BookDetailLinkOrigin.AUTHOR,
                                BookDetailLinkOrigin.NARRATOR
                            ) && selectedPerson != null -> PersonBooksScreen(
                            viewModel = viewModel,
                            personBookmarks = viewModel.personBookmarks,
                            onBackClick = { closeBookDetailChildRoute() },
                            onBookClick = { id ->
                                val childPerson = selectedPerson
                                closeBookDetailChildRoute()
                                bookDetailChildOrigin = null
                                bookDetailChildEditionId = null
                                if (childPerson != null) {
                                    viewModel.openPersonBooks(
                                        CatalogPerson(
                                            childPerson.name,
                                            childPerson.path,
                                            0,
                                            childPerson.role
                                        )
                                    )
                                    secondaryBookRoute = SecondaryBookRouteFrame(
                                        parent = SecondaryBookParent.PERSON,
                                        originBookId = id,
                                        detailBookId = id,
                                        parentName = childPerson.name,
                                        parentPath = childPerson.path,
                                        parentRole = childPerson.role
                                    )
                                }
                                viewModel.selectBook(id)
                            }
                        )

                        // #900 / #1208 / #1235 — on a wide «Огляд», the book
                        // list the work was opened from (genre, series, rating
                        // or a person's works) keeps the left pane and the
                        // work's card takes the right: the same two screens the
                        // phone shows one at a time. The branch requires an
                        // EXPLICITLY opened book, so an idle wide window has no
                        // empty pane and no auto-selected first row.
                        wideExplorePaneOpen && !playerPaneOpen -> WideDetailPane(
                            list = requireNotNull(wideExploreListContent),
                            detail = bookDetailContent
                        )

                        // #1205 — the same rule as the library above: the player
                        // pane takes the card's share, the list keeps its own.
                        wideExplorePaneOpen -> requireNotNull(wideExploreListContent)()

                        // A book opened from a pushed catalogue list overlays
                        // that retained parent route. Closing details reveals the
                        // same list and lets it restore the originating card.
                        secondaryBookDetailOpen -> bookDetailContent()

                        // Series (cycle) page (spec #8 ticket T8).
                        selectedSeries != null -> seriesListContent()

                        // spec-28 (#189): the «Серії» index — every series from
                        // the catalogue sections; tapping one pushes the existing
                        // series page on top of this index.
                        seriesIndexOpen -> SeriesIndexScreen(
                            viewModel = viewModel,
                            onBackClick = { viewModel.closeSeriesIndex() },
                            onSeriesClick = { series ->
                                seriesIndexFocusReturnUrl = series.key
                                viewModel.openSeries(series.title, series.url)
                            },
                            restoreFocusSeriesUrl = seriesIndexFocusReturnUrl,
                            onSeriesFocusRestored = { restoredUrl ->
                                if (seriesIndexFocusReturnUrl == restoredUrl) {
                                    seriesIndexFocusReturnUrl = null
                                }
                            },
                            gridState = seriesIndexGridState
                        )

                        // spec-28 (#190): the «Колекції» index — every matched
                        // smart collection with its books; tapping a book
                        // resolves-and-plays it (same as the inline cards).
                        collectionsIndexOpen && selectedBookId == null -> {
                            val catalogScope by viewModel.catalogCollectionsIndex.collectAsState()
                            val scopeId = if (catalogScope) "catalog" else "personal"
                            rootTabStateHolder.SaveableStateProvider("collections_index_$scopeId") {
                                CollectionsIndexScreen(collectionScopeId = scopeId, viewModel = viewModel,
                                    sourceCatalog = viewModel.sourceCatalog,
                                    onBackClick = { viewModel.closeCollectionsIndex() },
                                    onBookClick = { result -> viewModel.openGlobalSearchResult(result) },
                                    onOpenEdition = viewModel::openCollectionEdition,
                                    onHideCompletedChange = viewModel::setFeedHideFinished,
                                    onSearchAll = { query -> viewModel.selectTab(SelectedTab.EXPLORE); viewModel.updateSearchQuery(query) })
                            }
                        }

                        // spec-28 (#194) destination, extended by #899: the
                        // settings row «Завантаження та пам'ять» opens the
                        // download manager (the queue and its controls) and keeps
                        // the storage tools (summary, rescan, destructive delete)
                        // beneath it.
                        storageDestinationOpen -> DownloadManagerScreen(
                            viewModel = viewModel,
                            autoDownloadPrefs = App.instance.nextChapterDownloadPrefs,
                            onBackClick = {
                                viewModel.closeStorageDestination()
                            }
                        )

                        // spec-38 T2 (#254): the «Приватність мережі» destination —
                        // the route choice, reached from Settings.
                        privacySettingsOpen -> NetworkPrivacyScreen(
                            viewModel = viewModel,
                            crashReporting = viewModel.crashReportingModule,
                            onBackClick = {
                                viewModel.closePrivacySettings()
                            }
                        )

                        recommendationSettingsOpen -> RecommendationSettingsScreen(
                            viewModel = viewModel,
                            onBackClick = {
                                viewModel.closeRecommendationSettings()
                            }
                        )

                        // Spec-45 (#405) T6 (#494): the «Мови контенту»
                        // destination — Settings. R6 (#513): the
                        // screen reads the PREFERENCE MODULE directly (ADR-0008);
                        // the ViewModel only owns navigation.
                        contentLanguagesOpen -> ContentLanguageScreen(
                            prefs = App.instance.contentLanguagePrefs,
                            // Spec-51 (#742): the offered list is the catalogue's
                            // real languages, never a hardcoded pair.
                            availableLanguages = contentLanguageOptions,
                            onBackClick = {
                                viewModel.closeContentLanguages()
                            }
                        )

                        // ADR-0037 (spec-49 T1): the «Аудіо джерел»
                        // destination — the screen reads the PREFERENCE MODULE
                        // directly (ADR-0008); the ViewModel owns navigation.
                        sourceAudioRefusalOpen -> SourceAudioRefusalScreen(
                            prefs = App.instance.sourceAudioRefusal,
                            sharedStore = App.instance.sharedMetaStore,
                            uidProvider = { App.instance.listenerIdentity.current()?.uid },
                            onBackClick = {
                                viewModel.closeSourceAudioRefusal()
                            }
                        )

                        // Spec-45 (#405) R7 (#514): the «Мова інтерфейсу»
                        // destination — Settings. The choice
                        // applies immediately through the platform applier.
                        // #704 (T6) — the «Досягнення» destination. What to show
                        // is decided by the board; the screen only renders it.
                        achievementsOpen -> AchievementsScreen(
                            board = achievementsBoard,
                            title = listenerTitle,
                            showcase = achievementShowcase,
                            onBackClick = { viewModel.closeAchievements() },
                            onTogglePin = { id -> viewModel.toggleAchievementPin(id) },
                            // #705 (T7) — the showcase goes public only through the
                            // consent sheet below; this screen only reports intent.
                            showcasePublished = showcasePublished,
                            showcasePublishable = showcasePublishable,
                            onPublishShowcase = { viewModel.requestPublishShowcase() },
                            onWithdrawShowcase = { viewModel.withdrawShowcase() },
                            // F18 — the hero ring and the registry statuses read
                            // the same snapshot the evaluator does; the strip reads
                            // the same day sequence the rhythm awards read.
                            progress = achievementProgress,
                            week = achievementWeek
                        )
                        appLocaleOpen -> AppLocaleScreen(
                            localePrefs = App.instance.appLocalePrefs,
                            // The choice applies immediately through the platform
                            // applier — the Activity comes from the composition
                            // context (the same idiom as the notification-tap
                            // handler above).
                            onApply = { locale ->
                                (context as? MainActivity)?.let { AppLocaleApplier.apply(it, locale) }
                            },
                            onBackClick = {
                                viewModel.closeAppLocale()
                            }
                        )

                        // spec-40 #275 (t1): the «Профіль» destination — the
                        // silent listener identity's visible surface, reached
                        // from Settings.
                        profileOpen -> profileState.SaveableStateProvider("profile") {
                            ProfileScreen(
                                identity = viewModel.listenerIdentityModule,
                                onNicknameSaved = { viewModel.attachListenerIdentity(viewModel.listenerIdentityModule) },
                                summary = {
                                    com.slukhayka.audiobooks.ui.screens.ProfileDestinations(
                                        onFriends = {
                                            profileOrigin = when (selectedTab) {
                                                SelectedTab.SETTINGS -> settingsReturnTab
                                                SelectedTab.FRIENDS -> profileOrigin
                                                else -> selectedTab
                                            }
                                            viewModel.selectTab(SelectedTab.FRIENDS)
                                        },
                                        onAchievements = viewModel::openAchievements,
                                        onSettings = {
                                            if (selectedTab == SelectedTab.SETTINGS) viewModel.closeProfileSettings()
                                            else {
                                                profileOrigin = selectedTab
                                                openSettings(selectedTab)
                                                settingsViaProfile = true
                                            }
                                        },
                                    )
                                    listeningSummary()
                                    val uid = listenerProfile?.uid.orEmpty()
                                    val reviews by androidx.compose.runtime.produceState(
                                        initialValue = emptyList<com.slukhayka.audiobooks.data.reviews.ListenerReview>(),
                                        key1 = uid,
                                    ) {
                                        value = App.instance.listenerReviews?.cachedRatings(uid).orEmpty()
                                    }
                                    val books by viewModel.libraryEntries.allBooks.collectAsState(initial = emptyList())
                                    val titles = remember(books) {
                                        books.associate { com.slukhayka.audiobooks.ui.reviewWorkIdFor(it.id, it.workId) to it.title }
                                    }
                                    com.slukhayka.audiobooks.ui.screens.ProfileRatings(
                                        reviews.filter { it.uid == uid }, titles,
                                    )
                                },
                                onBackClick = {
                                    viewModel.closeProfileSettings()
                                },
                                hiddenAuthors = hiddenAuthors,
                                onUnhideAuthor = { viewModel.unhideAuthor(it) },
                                progressSyncSettings = viewModel.progressSyncSettingsModule,
                                crashReporting = App.instance.crashReporting,
                                onClearSourceSession = SourceWebViewSession::clear
                            )
                        }

                        // Genre (category) page ("Аудіокниги жанру:").
                        selectedGenre != null -> genreListContent()

                        // #738 — the library rating (local, offline). The same
                        // content the wide branch keeps beside the work (#1235).
                        selectedTop100 -> top100ListContent()

                        authorsIndexOpen && selectedPerson == null -> {
                            // The full 10k-capable alphabetical projection is cold:
                            // collect it only while its destination is visible.
                            // #736 — the default list is the Медіатека's people; a
                            // search result set still spans the full index.
                            val catalogAuthors by viewModel.catalogAuthorsIndex.collectAsState()
                            val authorsFlow = remember(catalogAuthors) {
                                if (catalogAuthors) viewModel.sourceCatalog.catalogAuthors else viewModel.sourceCatalog.libraryAuthors
                            }
                            val canonicalAuthors by authorsFlow.collectAsState(initial = emptyList())
                            val authorList = authorsIndexResults ?: canonicalAuthors
                            AuthorsIndexScreen(
                                authors = authorList,
                                onBackClick = { viewModel.closeAuthorsIndex() },
                                onAuthorClick = { author ->
                                    val idx = authorList.indexOfFirst { it.id == author.id }
                                        .coerceAtLeast(0)
                                    viewModel.openAuthorPage(author, idx)
                                },
                                initialScrollIndex = viewModel.authorsIndexScrollIndex.collectAsState().value
                            )
                        }

                        // One person's books (opened from Виконавці/Автори index).
                        // The same content the wide branch keeps beside the work
                        // (#1235).
                        selectedPerson != null -> personListContent()

                        // Виконавці or Автори index.
                        selectedPeopleKind != null -> PeopleScreen(
                            viewModel = viewModel,
                            onBackClick = { viewModel.closePeople() },
                            onBookClick = { id -> viewModel.selectBook(id) },
                            onPersonClick = { person ->
                                peopleFocusReturnPath = person.path
                                viewModel.openPersonBooks(person)
                            },
                            restoreFocusPersonPath = peopleFocusReturnPath,
                            onPersonFocusRestored = { restoredPath ->
                                if (peopleFocusReturnPath == restoredPath) {
                                    peopleFocusReturnPath = null
                                }
                            },
                            listState = peopleListState
                        )

                        // #900 — a wide window keeps the Бібліотека list beside the
                        // opened book's page instead of replacing it: the SAME two
                        // screens, one click still, no second library to keep in
                        // sync. The phone path below is untouched.
                        wideDetailPaneOpen && !playerPaneOpen -> WideDetailPane(
                            list = libraryRootContent,
                            detail = bookDetailContent
                        )

                        // #1205 — with the player in the pane the page is NOT
                        // drawn twice: the list keeps its place and the player
                        // takes the page's share, exactly as the owner's decision
                        // says («правою панеллю замість сторінки книги»). Closing
                        // the player brings the page back where it was.
                        wideDetailPaneOpen -> libraryRootContent()

                        selectedBookId != null -> bookDetailContent()

                        else -> com.slukhayka.audiobooks.ui.components.TabSaveableHost(
                            tabKey = selectedTab.name,
                            holder = rootTabStateHolder
                        ) { when (selectedTab) {
                            // Spec-9: first tab is the listening panel, not the storefront.
                            // Plan 2026-2027, step 3: the Слухати tab is the first
                            // screen moved onto «Папір і голос». The other roots
                            // keep the legacy theme until their own migration, so a
                            // half-migrated screen cannot leak into another tab.
                            SelectedTab.LISTEN -> PaperInkThemedContent {
                                val playback = viewModel.playerState.collectAsState()
                                val playingBookId by remember(playback) {
                                    derivedStateOf { playback.value.takeIf { it.isPlaying }?.currentBook?.id }
                                }
                                ListenScreen(
                                    playingBookId = playingBookId,
                                    onHeroPause = { id ->
                                        val current = viewModel.playerState.value
                                        if (current.isPlaying && current.currentBook?.id == id) viewModel.playerManager.pause()
                                    },
                                    // #958 — the gear opens Settings from THIS root,
                                    // wired exactly as EXPLORE, LIBRARY and FRIENDS
                                    // already are (ADR-0049: the gear sits in the SAME
                                    // place on EVERY root). Without it the header
                                    // button fell through to ListenScreen's
                                    // `onOpenSettings = {}` default and did nothing.
                                    onOpenSettings = { openSettings(SelectedTab.LISTEN) },
                                    shelves = viewModel.listenShelves,
                                    onHeroChanged = viewModel::loadNextInSeries,
                                    onBookClick = { id -> viewModel.selectBook(id) },
                                    onPlayClick = { book ->
                                        viewModel.playAudiobook(book)
                                        viewModel.setShowFullPlayer(true)
                                    },
                                    onBrowseClick = { viewModel.selectTab(SelectedTab.EXPLORE) },
                                    onImportClick = {
                                        libraryImportOpen = true
                                        viewModel.selectTab(SelectedTab.LIBRARY)
                                    },
                                    // #1703 — dismissals are answered by the root
                                    // undo snackbar, so changing tabs cannot
                                    // silently consume the only way back.
                                    onDismissBook = { bookId -> listenDismissUndo.dismiss(bookId) }
                                )
                            }
                            // Plan 2026-2027: «Огляд» is the next screen on the
                            // direction. The header/search/chips are migrated;
                            // the rails follow while they keep their layout.
                            SelectedTab.EXPLORE -> PaperInkThemedContent { HomeScreen(
                                // #860 — the gear opens Settings from THIS root.
                                onOpenSettings = { openSettings(SelectedTab.EXPLORE) },
                                durationEnrichment = viewModel.durationEnrichment,
                                chapterDurationProbe = viewModel.chapterDurationProbe,
                                updateChecker = viewModel.updateChecker,
                                viewModel = viewModel,
                                // ADR-0008 batches 2 + contract (#156, #160): the
                                // modules come in as parameters from the
                                // composition root.
                                libraryEntries = viewModel.libraryEntries,
                                sourceCatalog = viewModel.sourceCatalog,
                                personBookmarks = App.instance.personBookmarks,
                                onBookClick = { id -> viewModel.selectBook(id) },
                                onPlayClick = { book ->
                                    viewModel.playAudiobook(book)
                                    viewModel.setShowFullPlayer(true)
                                },
                                // Spec-13 T3 + spec-15 T2: the «Більше книг на
                                // Sluhay» exit CTA (spec-28 #192, moved from
                                // Listen) renders only in debug builds — in
                                // release the same row would open an in-app
                                // browser that cannot exist. The 4read door is
                                // gone (#741): the source is scam.
                                onOpenWebSource = if (BuildConfig.DEBUG) {
                                    {
                                        viewModel.openWebSource(
                                            sourceId = "sluhay",
                                            homeUrl = "https://sluhay.com/",
                                            displayName = "Sluhay"
                                        )
                                    }
                                } else {
                                    null
                                }
                            ) }
                            SelectedTab.LIBRARY -> libraryRootContent()
                            SelectedTab.FRIENDS -> FriendsScreen(
                                // #916 — the state that EXISTS: the friendship and
                                // block facts read from the local store. Posts are
                                // still absent because no shared base holds them
                                // yet (§5: a post lives with an audience in the
                                // shared store, not on this device), so the feed
                                // honestly shows «friends, no posts» or «no
                                // friends» instead of invented content (§6.4).
                                feed = FriendsFeedState(
                                    friendsNow = socialSnapshot.friendsNow,
                                    posts = emptyList(),
                                    blocks = socialSnapshot.blocks,
                                    incoming = socialSnapshot.incomingRequests,
                                    outgoing = socialSnapshot.outgoingRequests,
                                ),
                                viewerPseudonym = listenerProfile?.nickname.orEmpty(),
                                playerOpen = showFullPlayer,
                                onAnswer = { name, accepted ->
                                    rootScope.launch {
                                        App.instance.socialStore.answerRequest(name, accepted)
                                    }
                                },
                                // A post's `sourceId` points at a Work/review; the
                                // book page opens by that same id.
                                onOpenBook = { id -> viewModel.selectBook(id) },
                                // ADR-0049 — the gear sits in the SAME place on
                                // every root.
                                onOpenSettings = { openSettings(SelectedTab.FRIENDS) },
                                onBack = returnToProfile,
                            )
                            SelectedTab.SETTINGS -> SettingsScreen(
                                returnDestination = settingsReturnDestination,
                                themeMode = appearanceStore.themeMode.collectAsState().value,
                                onThemeModeChange = appearanceStore::setThemeMode,
                                glass = appearanceStore.glass.collectAsState().value,
                                onGlassChange = appearanceStore::setGlass,
                                playerAlwaysInk = playerAlwaysInk,
                                onPlayerAlwaysInkChange = appearanceStore::setPlayerAlwaysInk,
                                notificationSourceAppearance = notificationSourceAppearance,
                                onNotificationSourceAppearanceChange =
                                    notificationPreferences::setSourceAppearanceEnabled,
                                notificationPeopleNewArrivals = notificationPeopleNewArrivals,
                                onNotificationPeopleNewArrivalsChange =
                                    notificationPreferences::setPeopleNewArrivalsEnabled,
                                systemNotificationsEnabled = systemNotificationsEnabled,
                                onOpenNotificationSettings = { channelId ->
                                    openSystemNotificationSettings(context, channelId)
                                },
                                density = appearanceStore.density.collectAsState().value,
                                onDensityChange = appearanceStore::setDensity,
                                onBackClick = leaveSettings,
                                onOpen = { destination ->
                                    settingsReturnDestination = destination
                                    when (destination) {
                                        SettingsDestination.Profile -> viewModel.openProfileSettings()
                                        SettingsDestination.Storage -> viewModel.openStorageDestination()
                                        SettingsDestination.NetworkPrivacy -> viewModel.openPrivacySettings()
                                        SettingsDestination.Recommendations -> viewModel.openRecommendationSettings()
                                        SettingsDestination.ContentLanguages -> viewModel.openContentLanguages()
                                        SettingsDestination.SourceAudioRefusal -> viewModel.openSourceAudioRefusal()
                                        SettingsDestination.AppLocale -> viewModel.openAppLocale()
                                        SettingsDestination.Achievements -> viewModel.openAchievements()
                                    }
                                }
                            )
                        }
                        }
                    }
                }

                // #1205 — from 840 dp the player takes the pane the opened
                // book's page would hold, and the page that would sit there is
                // not drawn twice (owner's decision: «правою панеллю замість
                // сторінки книги»). Below the line there is no pane: the same
                // content fills the window and the player is the full-screen
                // surface this file has always drawn over it.
                val profile = com.slukhayka.audiobooks.ui.components.paperink.HeaderProfile(
                    listenerProfile?.nickname.orEmpty(), viewModel::openProfileSettings,
                )
                androidx.compose.runtime.CompositionLocalProvider(
                    com.slukhayka.audiobooks.ui.components.paperink.LocalHeaderProfile provides profile,
                    LocalDockContentInset provides dockContentInset,
                ) {
                if (playerPaneOpen) {
                    PlayerPane(
                        playerPaneTitle = stringResource(R.string.pane_player),
                        content = appContent,
                        player = playerContent
                    )
                } else {
                    appContent()
                }
                }
            }
            }
        }

    // Full Screen Player Overlay — the placement for a window WITHOUT room for
    // the pane (#1205): the very same [playerContent], over the very same
    // content, with the pane absent.
    fullPlayerTransition.AnimatedVisibility(
        visible = { it },
        enter = slideInVertically(initialOffsetY = { it }),
        exit = slideOutVertically(targetOffsetY = { it }),
        modifier = Modifier.accessibilityPane(stringResource(R.string.pane_player))
    ) {
        DisposableEffect(Unit) {
            fullPlayerContentPresent = true
            onDispose { fullPlayerContentPresent = false }
        }
        playerContent()
    }

    // Give the player priority over Back handlers on the screen beneath it.
    BackHandler(enabled = showFullPlayer, onBack = dismissPlayer)

    com.slukhayka.audiobooks.ui.screens.BookFeedbackHost(
        viewModel.bookFeedback, viewModel.bookFeedbackStore,
        foreground = appVisibility == AppVisibility.FOREGROUND,
        allowAutomatic = !crashReportingState.shouldShowPrompt && !firstChoiceVisible && narrationSwitchPrompt == null
    )

    }
}

@Composable
internal fun CrashReportConsentPrompt(
    onAllow: () -> Unit,
    onDeny: () -> Unit
) {
    AlertDialog(
        onDismissRequest = { },
        title = { Text(stringResource(R.string.crash_reports_prompt_title)) },
        text = { Text(stringResource(R.string.crash_reports_prompt_body)) },
        confirmButton = {
            TextButton(onClick = onAllow) {
                Text(stringResource(R.string.crash_reports_allow))
            }
        },
        dismissButton = {
            TextButton(onClick = onDeny) {
                Text(stringResource(R.string.crash_reports_deny))
            }
        }
    )
}

@Composable
internal fun NarrationSwitchConfirmationPrompt(
    prompt: com.slukhayka.audiobooks.ui.NarrationSwitchPrompt,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val current = prompt.currentNarrator.ifBlank {
        stringResource(R.string.narration_switch_unknown_current)
    }
    val target = prompt.targetNarrator.ifBlank {
        stringResource(R.string.narration_switch_unknown_target)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.narration_switch_title)) },
        text = {
            Column {
                Text(stringResource(R.string.narration_switch_body, current, target, prompt.title))
                // #520 — name the found narration's source when it is known;
                // unknown provenance renders nothing rather than a guess.
                if (prompt.targetSourceName.isNotBlank()) {
                    Text(
                        text = stringResource(
                            R.string.narration_switch_source,
                            prompt.targetSourceName
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(R.string.narration_switch_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.narration_switch_cancel))
            }
        }
    )
}

internal fun shouldHideAppBackgroundForFullPlayerTransition(
    currentState: Boolean,
    targetState: Boolean
): Boolean = currentState || targetState

/**
 * Bottom navigation bar. Extracted from [AudiobookApp] so the spec #8 T4
 * acceptance (four named destinations) is unit-testable
 * without dragging in the whole app.
 */
@Composable
fun AppBottomBar(
    selectedTab: SelectedTab,
    bookDetailOpen: Boolean = false,
    onSelect: (SelectedTab) -> Unit
) {
    val tabs = listOf(
        SelectedTab.LISTEN,
        SelectedTab.EXPLORE,
        SelectedTab.LIBRARY,
    )
    // A full-screen book page is not one of the root destinations; nothing is
    // selected there, exactly as the old bar behaved.
    val selectedIndex = if (bookDetailOpen) -1 else tabs.indexOf(selectedTab)
    val items = listOf(
        PaperInkNavItem(
            label = stringResource(R.string.nav_listen),
            icon = PaperInkIcons.Headphones,
            testTag = "tab_listen",
        ),
        PaperInkNavItem(
            label = stringResource(R.string.nav_explore),
            icon = PaperInkIcons.Compass,
            testTag = "tab_explore",
        ),
        PaperInkNavItem(
            label = stringResource(R.string.nav_library),
            icon = PaperInkIcons.Library,
            testTag = "tab_library",
        ),
    )
    Box(
        modifier = Modifier
            .then(if (com.slukhayka.audiobooks.ui.components.paperink.LocalJoinedDock.current) Modifier
                else Modifier.windowInsetsPadding(WindowInsets.navigationBars))
            .testTag("bottom_navigation_bar")
    ) {
        // The bar follows whichever scheme the window shows (it is chrome, not
        // a night surface), and the pill/typography come from the direction.
        PaperInkThemedContent {
            PaperInkNavigationBar(
                items = items,
                selectedIndex = selectedIndex,
                onSelect = { index -> onSelect(tabs[index]) },
            )
        }
    }
}

/**
 * #900 — the bottom-navigation SLOT for a window's width.
 *
 * On a wide window the rail replaces the bar, so this deliberately renders
 * nothing: [AdaptiveNavigationLayout] draws the rail instead. Extracted (like
 * [AppBottomBar] itself) so the decision "rail INSTEAD of the bottom bar" is a
 * test over the two real surfaces, not a line of prose in the composition root.
 */
@Composable
fun AppBottomBarSlot(
    layout: WindowLayout,
    selectedTab: SelectedTab,
    bookDetailOpen: Boolean = false,
    onSelect: (SelectedTab) -> Unit
) {
    if (layout == WindowLayout.COMPACT) {
        AppBottomBar(
            selectedTab = selectedTab,
            bookDetailOpen = bookDetailOpen,
            onSelect = onSelect
        )
    }
}

/**
 * #900 — the navigation surface PLUS the content it leads.
 *
 * A phone window gets the content alone (its navigation lives in the
 * Scaffold's `bottomBar`). A wide window gets the rail leading, sharing the
 * same [SelectedTab] state and the same [onSelect] callback as the bar, so
 * switching surfaces never changes what a destination means.
 *
 * #1205 — the rail is a COLUMN, not a lone surface: when [miniPlayer] is
 * given, the bar sits under the rail inside that column, and the column is
 * widened to [MiniPlayerColumnWidth] to hold it. The point is the one the
 * owner named — the content rectangle stops paying for the bar's appearance,
 * so starting or stopping playback no longer pushes the whole screen up and
 * down; the shift is confined to the navigation column. [miniPlayer] is null
 * wherever the window has no room for that column: every phone keeps the bar
 * in the Scaffold's `bottomBar`, byte for byte.
 *
 * This is a different LAYOUT of the same screens, never a second set of them
 * (issue #900).
 */
@Composable
fun AdaptiveNavigationLayout(
    layout: WindowLayout,
    selectedTab: SelectedTab,
    bookDetailOpen: Boolean,
    onSelect: (SelectedTab) -> Unit,
    miniPlayer: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit
) {
    Row(modifier = Modifier.fillMaxSize()) {
        if (layout == WindowLayout.EXPANDED) {
            Column(
                modifier = Modifier
                    .fillMaxHeight()
                    .then(
                        if (miniPlayer == null) Modifier
                        else Modifier.width(MiniPlayerColumnWidth)
                    )
                    .testTag("navigation_column")
            ) {
                AppNavigationRail(
                    selectedTab = selectedTab,
                    bookDetailOpen = bookDetailOpen,
                    onSelect = onSelect,
                    modifier = Modifier
                        .weight(1f)
                        // The widened column is a navigation surface too: the
                        // rail's own tonal container fills it, with the same
                        // centred items it draws at 80 dp. A column sized by the
                        // rail itself (no mini-player) is left to the rail.
                        .then(if (miniPlayer == null) Modifier else Modifier.fillMaxWidth())
                )
                // #1711 — the content Box beside this column pays the
                // navigation-bar inset from the Scaffold; the column itself is
                // outside it, so the bar inside the column carries its own
                // bottom inset. Only the bar gets it — the rail stays full
                // height, and a column without a bar has no inset to carry.
                miniPlayer?.let { bar ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                    ) {
                        bar()
                    }
                }
            }
        }
        Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
            content()
        }
    }
}

