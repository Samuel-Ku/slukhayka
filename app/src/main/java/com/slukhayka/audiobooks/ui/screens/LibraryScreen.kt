package com.slukhayka.audiobooks.ui.screens

import android.content.Intent
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Today
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import com.slukhayka.audiobooks.ui.components.ChapterDragAutoScroll
import com.slukhayka.audiobooks.ui.components.ChapterDragHandle
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.ui.components.RootSearchField
import com.slukhayka.audiobooks.ui.components.paperink.PaperInkResumeAction
import com.slukhayka.audiobooks.ui.icons.PaperInkIconSizes
import com.slukhayka.audiobooks.ui.icons.PaperInkIcons
import com.slukhayka.audiobooks.data.catalog.CatalogPerson
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.BookmarkEntity
import com.slukhayka.audiobooks.data.db.PersonBookmarkKey
import com.slukhayka.audiobooks.data.db.PersonRole
import com.slukhayka.audiobooks.data.entries.AbandonBookPolicy
import com.slukhayka.audiobooks.data.entries.LibraryEntries
import com.slukhayka.audiobooks.data.listening.ListeningStateStore
import com.slukhayka.audiobooks.data.personbookmarks.PersonBookmarks
import com.slukhayka.audiobooks.data.availability.AvailabilityStatus
import com.slukhayka.audiobooks.data.availability.AvailabilityView
import com.slukhayka.audiobooks.data.source.sourceDisplayName
import com.slukhayka.audiobooks.ui.adaptive.rememberIsLandscapePhoneWindow
import com.slukhayka.audiobooks.ui.bookPersonPath
import com.slukhayka.audiobooks.data.imports.PlannedBook
import com.slukhayka.audiobooks.data.imports.ImportPlanner
import com.slukhayka.audiobooks.data.imports.LocalFolderGrouping
import com.slukhayka.audiobooks.data.imports.SourceRef
import com.slukhayka.audiobooks.ui.MainViewModel
import com.slukhayka.audiobooks.ui.components.SectionHeaderLevel
import com.slukhayka.audiobooks.ui.components.AppSectionHeader
import com.slukhayka.audiobooks.ui.components.BookCoverSemantics
import com.slukhayka.audiobooks.ui.components.BookCoverImage
import com.slukhayka.audiobooks.ui.SubmissionBadge
import com.slukhayka.audiobooks.ui.components.BookRow
import com.slukhayka.audiobooks.ui.components.EmptyState
import com.slukhayka.audiobooks.ui.components.EmptyStatePanel
import com.slukhayka.audiobooks.ui.components.EmptyStatePrimaryAction
import com.slukhayka.audiobooks.ui.components.EmptyStateQuietAction
import com.slukhayka.audiobooks.ui.components.EmptyStateRow
import com.slukhayka.audiobooks.ui.components.MetadataChip
import com.slukhayka.audiobooks.ui.components.PosterWidth
import com.slukhayka.audiobooks.ui.components.RestoreFocusAfterModal
import com.slukhayka.audiobooks.ui.components.accessibilityPane
import com.slukhayka.audiobooks.ui.components.accessibilityModalBackground
import com.slukhayka.audiobooks.ui.displayAuthor
import com.slukhayka.audiobooks.ui.library.LibraryBook
import com.slukhayka.audiobooks.ui.library.LibraryFilter
import com.slukhayka.audiobooks.ui.library.LibraryGridEntry
import com.slukhayka.audiobooks.ui.library.LibrarySort
import com.slukhayka.audiobooks.ui.library.ListeningStatsSummary
import com.slukhayka.audiobooks.ui.library.clearCacheConfirmText
import com.slukhayka.audiobooks.ui.library.SHEET_FILTERS
import com.slukhayka.audiobooks.ui.library.formatRemainingTime
import com.slukhayka.audiobooks.ui.library.LibraryReturnFocusEffect
import com.slukhayka.audiobooks.ui.library.libraryWorkKeysAt
import com.slukhayka.audiobooks.ui.library.projectLibraryBooks
import com.slukhayka.audiobooks.ui.library.libraryHeaderBookCount
import com.slukhayka.audiobooks.ui.library.libraryHeaderTotalSeconds
import com.slukhayka.audiobooks.ui.library.stringRemainingTimeUnits
import com.slukhayka.audiobooks.ui.screens.collections.ListenerCollectionPage
import com.slukhayka.audiobooks.ui.screens.collections.MyCollectionsBlock
import com.slukhayka.audiobooks.ui.theme.*
import kotlin.math.roundToInt
import androidx.compose.ui.platform.LocalClipboardManager
import com.slukhayka.audiobooks.data.ingest.sharedSubmissionUrlOf

/**
 * Wayfinder #39 — Медіатека as one unified library. Local files and 4read
 * books live side by side; the segmented status row (Усі / Нові / Слухаю /
 * Завершені / На пристрої, spec-28 #193, #1163) plus a filter sheet (Обрані /
 * Локальні / Онлайн, six sort modes, grid/list toggle) and client-side
 * search sit above a single book card that always shows author,
 * series+volume, progress, remaining time, download status and a small
 * source badge. Закладки and Статистика remain as sub-tabs.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    viewModel: MainViewModel,
    // ADR-0008 batch 1 (#154): the screen receives the modules it reads from
    // as parameters, wired from the composition root by the top-level app
    // composable — the injection idiom every other screen copies. Orchestration
    // (import, cache) and navigation stay on the ViewModel.
    libraryEntries: LibraryEntries,
    listeningState: ListeningStateStore,
    // ADR-0046 / #1286 — reading progress: the module owns the writes AND the
    // active/year projections from one snapshot, so this screen maps no rows.
    readingProgress: com.slukhayka.audiobooks.data.entries.ReadingProgressRecorder,
    // #401: person bookmarks — Flows read directly (ADR-0008).
    personBookmarks: PersonBookmarks,
    onBookClick: (String) -> Unit,
    onPlayClick: (AudiobookEntity) -> Unit,
    onBrowseClick: () -> Unit,
    showImportSheet: Boolean,
    onShowImportSheetChange: (Boolean) -> Unit,
    onPersonClick: (CatalogPerson) -> Unit = {},
    restoreFocusBookId: String? = null,
    onBookFocusRestored: (String) -> Unit = {},
    /** ADR-0049 / #860 — the gear opens Settings from THIS root. */
    onOpenSettings: () -> Unit = {},
    onSearchAll: ((String) -> Unit)? = null,
    onHideCompletedChange: (Boolean) -> Unit = {},
    onOpenEdition: ((com.slukhayka.audiobooks.data.source.GlobalSearchResult, String) -> Unit)? = null,
    sourceCatalog: com.slukhayka.audiobooks.data.catalog.SourceCatalog = viewModel.sourceCatalog,
    onOpenCollectionMember: ((DiscoveryCollectionBook, String?) -> Unit)? = null,
) {
    val libraryBooks by viewModel.libraryBooks.collectAsState()
    // #1066 — "empty" and "not read yet" are different states. Without this
    // the screen flashed the empty state on every cold start, and the list
    // changed size under a measuring frame.
    val libraryLoaded by viewModel.isLibraryLoaded.collectAsState()
    val libraryAvailability by viewModel.libraryAvailability.collectAsState()
    val bookDownloadCounts by viewModel.bookDownloadCounts.collectAsState()
    // Spec-56 T2 (#729) — every problem Work joins the Source Watch
    // automatically, idempotently and without a listener action.
    LaunchedEffect(libraryBooks) { viewModel.ensureProblemWorksWatched() }
    // ADR-0008: module flows are read directly — no forwarding StateFlow on
    // the ViewModel. getAllListeningStats() builds the (cold) flow, so it is
    // remembered once per composition instead of re-created on every frame.
    val allBookmarks by libraryEntries.allBookmarks.collectAsState(initial = emptyList())
    val allBooks by libraryEntries.allBooks.collectAsState(initial = emptyList())
    val listeningStats by remember { listeningState.getAllListeningStats() }
        .collectAsState(initial = emptyList())
    // #401: bookmarked people Flows collected directly (ADR-0008).
    // #1706: remembered so a recomposition does not rebuild the cold DAO Flow
    // and restart both Room observers while playback writes progress.
    val bookmarkedAuthors = rememberBookmarkedAuthors(personBookmarks)
    val bookmarkedNarrators = rememberBookmarkedNarrators(personBookmarks)
    val bookmarkedPeople = remember(bookmarkedAuthors, bookmarkedNarrators) {
        (bookmarkedAuthors.map { it to PersonRole.AUTHOR } +
            bookmarkedNarrators.map { it to PersonRole.NARRATOR })
            .sortedByDescending { it.first.createdAt }
    }
    val context = LocalContext.current
    // ADR-0008: suspend module calls from user actions run on the composition
    // scope (same pattern as playerManager's call-through).
    val scope = rememberCoroutineScope()

    // Spec #8 ticket T7: system file picker (SAF) → one picked audio file = one book.
    // ADR-0061: the picked document URI IS the book's only address, so the grant
    // must survive a reboot — without this line the file played once and became
    // unreadable on the next launch (the tree picker below always took it).
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (e: SecurityException) {
                Log.w("LibraryScreen", "Persistable grant refused for $uri", e)
            }
            viewModel.importLocalAudioFile(uri)
        }
    }

    // Spec #8 Block 4: SAF tree picker → recursively import every audio file
    // in the picked folder (files grouped into books by their sub-folder).
    // The persisted grant (wayfinder #48) keeps this folder re-importable on
    // later launches without a re-pick, and the tree uri travels with the
    // imported books as `sourceTreeUri`.
    val folderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            } catch (e: SecurityException) {
                Log.w("LibraryScreen", "Persistable grant refused for $uri", e)
            }
            viewModel.importLocalAudioFolder(uri)
        }
    }

    // Import-result feedback (Block 4): one-shot Snackbar from the ViewModel.
    val snackbarHostState = remember { SnackbarHostState() }
    // #1286 — the outcome of the last Readthrough record/finish, shown beside
    // the passes. Every branch (Recorded, Finished, Refused, Failed) is mapped,
    // so a refusal can never be read as a success.
    var progressMessageRes by remember { mutableStateOf<Int?>(null) }
    // Spec-53 T3 — awaiting-verdict badges + the quiet publication notice.
    val awaitingSubmissionBookIds by viewModel.awaitingSubmissionBookIds.collectAsState()
    // #837 — the honest per-book submission badge (state, not a promise).
    val submissionBadges by viewModel.submissionBadges.collectAsState()
    val watchingSubmissionBookIds by viewModel.watchingSubmissionBookIds.collectAsState()
    val deferredPublicationBookIds by viewModel.deferredPublicationBookIds.collectAsState()
    // spec-52 US28 (#1174) — the books the listener abandoned: the card says
    // «Покинуто» for as long as the mark is live (a finished book clears it).
    val abandonedBookIds by viewModel.abandonedBookIds.collectAsState()
    LaunchedEffect(Unit) {
        viewModel.refreshAwaitingSubmissions()
        // Spec-53 T8 — the deferred queue runs on open: one pass, no retries.
        viewModel.processDeferredSubmissions()
        // Spec-53 T12 — and so does the next-day publication pass; it really
        // publishes only once the day (and its budget) has rolled over.
        viewModel.processDeferredPublications()
    }
    LaunchedEffect(Unit) {
        viewModel.submissionPublished.collect {
            snackbarHostState.showSnackbar(context.getString(com.slukhayka.audiobooks.R.string.submission_published_toast))
        }
    }
    val importMessage by viewModel.importMessage.collectAsState()
    LaunchedEffect(importMessage) {
        importMessage?.let { message ->
            snackbarHostState.showSnackbar(message)
            viewModel.consumeImportMessage()
        }
    }
    // #1081 — a dead bookmark says so instead of doing nothing. The report was
    // «тап по закладці не робить нічого взагалі»; silence is the bug.
    val bookmarkMessage by viewModel.bookmarkMessage.collectAsState()
    LaunchedEffect(bookmarkMessage) {
        bookmarkMessage?.let { message ->
            snackbarHostState.showSnackbar(message)
            viewModel.consumeBookmarkMessage()
        }
    }
    // #1154 — and so does publishing: a refusal nobody sees would be the same
    // defect as no refusal at all, and the listener would believe their
    // collection had gone public.
    val publishMessage by viewModel.publishMessage.collectAsState()
    LaunchedEffect(publishMessage) {
        publishMessage?.let { message ->
            snackbarHostState.showSnackbar(message)
            viewModel.consumePublishMessage()
        }
    }

    // wayfinder #29: the smart-import preview — scan → plan → confirm → apply.
    // The plan is pure data; confirming calls apply, dismissing leaves zero
    // trace. Merge suggestions render as review rows, never silent merges.
    val importPreview by viewModel.importPreview.collectAsState()
    // spec-54 T06 (#873) — the subsection, its filters and the sorting are the
    // listener's PLACE in the library: they must survive switching the list to
    // the grid, leaving the tab and coming back. `remember` alone lost them the
    // moment the tab left the composition (see TabSaveableHost, #871).
    var activeTab by rememberSaveable { mutableStateOf(0) } // 0 = Книги, 1 = Закладки, 2 = Статистика, 3 = Люди
    var filter by rememberSaveable { mutableStateOf(LibraryFilter.ALL) }
    var sort by rememberSaveable { mutableStateOf(LibrarySort.RECENTLY_LISTENED) }
    var query by rememberSaveable { mutableStateOf("") }
    // ADR-0033 (amended 2026-09-18): one search pattern on every root screen —
    // Бібліотека keeps the same permanently visible field as Огляд, with no
    // 🔍 toggle and no auto-focus (opening the root must not raise the IME).
    // ✕ empties the query in place; Back clears a typed query (see
    // [LibrarySearchField]).
    // The list/grid choice is a VIEW of the same set: it must not reset the
    // filters or the sorting, and it must survive the same way they do.
    var gridMode by rememberSaveable { mutableStateOf(false) }
    // UI (v1.5 review): the ⋮ section menu replaced the four sub-tabs.
    var sectionMenuOpen by remember { mutableStateOf(false) }
    // #870 — the manual-add sheet: a format is not an Edition, and the policy
    // (not the sheet) refuses anything fiction-like.
    var manualAddOpen by rememberSaveable { mutableStateOf(false) }
    // The pinned status row scrolls itself to a rare filter the listener just
    // picked, so an active «Локальні» is never selected off-screen.
    val statusRowScrollState = rememberScrollState()
    BackHandler(enabled = activeTab != 0) { activeTab = 0 }
    // #867 — the triage queue is read when its subsection opens (and re-read
    // after every action), so the list is never a stale promise.
    LaunchedEffect(activeTab) {
        if (activeTab == 3) viewModel.refreshImportedEntries()
        // #885 / #1286 — the books tab shows the «Мій рік» hero and the year
        // tab shows the passes; both read the module's one snapshot. The module
        // supersedes its own older refresh, so this is not two racing reads.
        if (activeTab == 0 || activeTab == 4) readingProgress.refresh()
    }
    val sectionTitle = when (activeTab) {
        1 -> stringResource(R.string.lib_section_saved)
        3 -> stringResource(R.string.lib_section_imported)
        4 -> stringResource(R.string.lib_section_year)
        else -> stringResource(R.string.lib_statistics)
    }
    // #962 — the title RESOURCE (not the resolved string) is what the
    // extracted chrome composable takes: `stringResource` is a composable
    // read, and resolving it here only to pass the text on would move the
    // lookup out of the composable that draws it.
    val sectionTitleRes = when (activeTab) {
        1 -> R.string.lib_section_saved
        3 -> R.string.lib_section_imported
        4 -> R.string.lib_section_year
        else -> R.string.lib_statistics
    }
    val librarySubtitle = librarySizeLabel(libraryBooks)
    // #1284 — whether this is "the whole library" vs "narrowed down" is no
    // longer a screen variable: the projection owns both rules it used to name
    // (the entry form and whether the dense header summarises), so they cannot
    // drift apart here.
    // #885 — the prototype puts «Мій рік» ABOVE the section switch, as the first
    // block of the screen, so the state is read here and not inside the tab body.
    // #1286 — the module owns the projections; the hero reads the last good
    // year from the SAME state the year tab renders. A failed read keeps the
    // known value (the tab shows the retry), never a fake empty year.
    val progressState by readingProgress.state.collectAsState()
    val yearGoal = (progressState as? com.slukhayka.audiobooks.data.entries.ReadingProgressRecorder.State.Ready)
        ?.projection?.year
    // Spec-28 #193: the rare filters, sort and view toggle live in the sheet.
    var showFilterSheet by remember { mutableStateOf(false) }
    // Spec-601 T3/T5 — the «Надіслати посилання» sheet: paste a YouTube/TG
    // link; publication happens only after the imported copy really plays.
    var showSubmissionSheet by remember { mutableStateOf(false) }
    // Spec-53 T4 — a shared link opens the sheet prefilled; the clipboard
    // candidate is offered as a chip once the sheet is open.
    val sharedSubmissionUrl by viewModel.sharedSubmissionUrl.collectAsState()
    var submissionClipboardCandidate by remember { mutableStateOf<String?>(null) }
    val clipboardManager = LocalClipboardManager.current
    LaunchedEffect(sharedSubmissionUrl) {
        if (sharedSubmissionUrl != null) showSubmissionSheet = true
    }
    LaunchedEffect(showSubmissionSheet) {
        if (showSubmissionSheet) {
            val text = runCatching { clipboardManager.getText()?.text }.getOrNull()
            submissionClipboardCandidate = sharedSubmissionUrlOf(text)
        }
    }
    val filterFocusRequester = remember { FocusRequester() }
    val importFocusRequester = remember { FocusRequester() }
    val libraryHeadingFocusRequester = remember { FocusRequester() }
    val bookReturnFocusRequester = remember { FocusRequester() }
    val libraryGridState = rememberLazyGridState()
    // #962 — the chrome's own collections blocks. Read here, not inside the
    // extracted `libraryChrome`, because the same state also drives the
    // full-screen collection pages that stay in this scope.
    val listenerCollections by viewModel.listenerCollections.collectAsState()
    var openCollectionId by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { viewModel.refreshListenerCollections() }
    val publishedCollections by viewModel.publishedListenerCollections.collectAsState()
    var openPublishedDocumentId by rememberSaveable { mutableStateOf<String?>(null) }
    // Spec-51 (#691) — the public-name dialog. Its state lives HERE, in the
    // screen, because the action sits in `libraryChrome` while the dialog must
    // cover the screen.
    var renamingPseudonym by remember { mutableStateOf(false) }
    LaunchedEffect(viewModel.publicCollectionsAvailable) {
        if (viewModel.publicCollectionsAvailable) {
            viewModel.refreshMyPublishedCollections()
        }
    }
    val modalVisible = showFilterSheet || showImportSheet || showSubmissionSheet || importPreview != null

    RestoreFocusAfterModal(
        modalVisible = showFilterSheet,
        returnFocusRequester = filterFocusRequester
    )
    RestoreFocusAfterModal(
        modalVisible = showImportSheet,
        returnFocusRequester = importFocusRequester
    )
    RestoreFocusAfterModal(
        modalVisible = importPreview != null,
        returnFocusRequester = importFocusRequester
    )

    // spec-46 T08 (#569) — resolved outside `remember`: stringResource is a
    // composable read, the projection builder is a plain function.
    val denseTitle = if (query.isNotBlank()) {
        stringResource(R.string.lib_search_section_title)
    } else {
        stringResource(filter.labelRes)
    }
    // #1284 — ONE projection owns the whole book area: the filter/sort order,
    // the Work grouping and each card's primary narration, the shape of the
    // entry list, and both index mappings. The screen reads it and passes the
    // shape on to the renderer, so the entries and the layout can never be
    // built from two different assumptions (the old `browsing = false` had to
    // be written twice and kept in step by hand).
    val libraryProjection = remember(libraryBooks, filter, sort, query, gridMode, denseTitle) {
        projectLibraryBooks(
            books = libraryBooks,
            filter = filter,
            sort = sort,
            query = query,
            gridMode = gridMode,
            denseTitle = denseTitle
        )
    }
    // The dense header's total is CHROME (a composable read of the string
    // table); WHICH books it describes and WHETHER it appears are the
    // projection's rules (spec-46 T08 keeps the words out of the model).
    val denseTrailing = if (libraryProjection.summarisesRemaining) {
        libraryRemainingTotal(libraryProjection.shownBooks)
    } else {
        ""
    }
    val gridEntries = remember(libraryProjection, denseTrailing) {
        libraryProjection.entries(denseTrailing)
    }

    // Spec-56 T3 (#730) — tell the view model which Works are visible so their
    // availability checks jump the queue; the daily backlog waits. The keys come
    // from the entries THE GRID DRAWS (the projection's own mapping), never from
    // the pre-grouping book list.
    LaunchedEffect(activeTab, gridEntries) {
        if (activeTab != 0) return@LaunchedEffect
        snapshotFlow { libraryGridState.layoutInfo.visibleItemsInfo.map { it.index } }
            .collectLatest { indices ->
                viewModel.onAvailabilityVisible(libraryWorkKeysAt(gridEntries, indices))
            }
    }

    // #1285 — ONE resolved anchor for both the effect and the renderer. The
    // renderer attaches the focus requester to the card it draws, so it must be
    // told the card's SHOWN narration id; the token may be a narration that is
    // no longer drawn (the Work's primary changed while the details were open).
    // Resolving here, once, keeps the attachment and the scroll target equal by
    // construction instead of letting `requestFocus()` throw on an uninitialised
    // requester.
    val returnAnchorIndex = remember(restoreFocusBookId, gridEntries, libraryProjection) {
        restoreFocusBookId?.let { libraryProjection.indexOfReturnAnchor(gridEntries, it) } ?: -1
    }
    val returnAnchorBookId = gridEntries.getOrNull(returnAnchorIndex)?.shownBook?.book?.id
    // The effects stay in the UI adapter; the RULES (which entry is the anchor,
    // including a Work whose primary narration changed) live in the projection.
    LibraryReturnFocusEffect(
        anchorIndex = returnAnchorIndex,
        restoreFocusBookId = restoreFocusBookId,
        activeTab = activeTab,
        modalVisible = modalVisible,
        hasBooks = libraryBooks.isNotEmpty(),
        gridState = libraryGridState,
        bookFocusRequester = bookReturnFocusRequester,
        headingFocusRequester = libraryHeadingFocusRequester,
        onBookFocusRestored = onBookFocusRestored
    )

    Box(modifier = Modifier.fillMaxSize()) {
        LibraryModalUnderlay(
            modalVisible = modalVisible,
            modifier = Modifier.fillMaxSize()
        ) {
        // #962 — a wide window on a LANDSCAPE PHONE is 905 dp wide and only
        // 411 dp tall. Every wide rule fires, and the chrome they ask for
        // (header + year hero + tabs + search + chip row) measured 1402 px of
        // the 1440 px on the device, leaving the book grid ≈11 dp and no way
        // to scroll to it. So on that one window the chrome goes compact and
        // the content below takes the real height.
        // #962 — the wide-and-SHORT window is the only one that drops chrome;
        // a narrow portrait window keeps the full header and the year hero.
        val landscapePhone = rememberIsLandscapePhoneWindow()
        val chromeScrollState = rememberScrollState()
        Column(
            modifier = Modifier
                .fillMaxSize()
                .horizonBackground()
                .testTag("library_screen")
                .accessibilityPane(stringResource(com.slukhayka.audiobooks.R.string.a11y_library_pane))
        ) {
            // Top Header — the canonical tab header (v1.4 C5, ADR-0033):
            // title + honest subtitle, «+ Додати» and the ⋮ section menu. The
            // search no longer lives behind a 🔍 action: it is permanently
            // visible under this header (ADR-0033 amended 2026-09-18).
            //
            // UI (v1.5 review): the four sub-tabs are gone. «Закладки /
            // Статистика / Люди» are not peers of «Книги» — a tab row stacked
            // above the status chips meant two competing filter systems and
            // ~150 dp of chrome before the first book. They live in the ⋮ menu
            // now (one tap, just as discoverable) and the screen became a
            // single scroll of books.
            com.slukhayka.audiobooks.ui.components.paperink.PaperInkTabHeader(
                // spec-54 T06 (#873) — the root's name is the ONE resource the
                // bottom bar also uses; a hardcoded literal could drift from it.
                title = if (activeTab == 0) stringResource(R.string.nav_library) else sectionTitle,
                subtitle = if (activeTab == 0) librarySubtitle else null,
                // #885 (wave 3) — wordmark on every root, per the prototype.
                showBrandMark = activeTab == 0,
                headingTestTag = "library_heading",
                returnFocusRequester = libraryHeadingFocusRequester,
                compact = landscapePhone,
                onSettingsClick = onOpenSettings,
                actions = {
                    if (activeTab != 0) {
                        // A section is open: one explicit way back to the books
                        // (system back does the same).
                        IconButton(
                            onClick = { activeTab = 0 },
                            modifier = Modifier
                                .size(AppDimens.TouchTarget)
                                .testTag("library_section_back")
                        ) {
                            Icon(
                                imageVector = PaperInkIcons.ChevronLeft,
                                contentDescription = stringResource(
                                    com.slukhayka.audiobooks.R.string.a11y_library_back_to_books
                                )
                            )
                        }
                    } else {
                        LibraryHeaderActions(
                            bookmarksCount = allBookmarks.size,
                            peopleCount = bookmarkedPeople.size,
                            menuOpen = sectionMenuOpen,
                            onMenuOpenChange = { sectionMenuOpen = it },
                            onOpenSection = { activeTab = it },
                            // spec-54 T06 (#873) — «Полиці» are the listener's
                            // existing collections, opened where they live.
                            onOpenShelves = { viewModel.openCollectionsIndex() },
                            onOpenManualAdd = { manualAddOpen = true },
                            onAdd = { onShowImportSheetChange(true) },
                            importFocusRequester = importFocusRequester
                        )
                    }
                }
            )

            // #962 — everything between the header and the book list is the
            // CHROME, and the list is the CONTENT. On the wide-and-short
            // window the chrome sits in its own bounded, scrollable band so
            // the three things that happen when the window is short are all
            // honest: the list always keeps most of the height, the chrome is
            // never silently clipped (a clipped row is a row the listener
            // cannot reach at all — the defect), and it scrolls when it does
            // not fit. Portrait and tablet windows keep the plain Column they
            // always had, byte for byte.
            val chromeContent: @Composable () -> Unit = {
                libraryChrome(
                    activeTab = activeTab,
                    sectionTitleRes = sectionTitleRes,
                    query = query,
                    onQueryChange = { query = it },
                    filter = filter,
                    onFilterChange = { filter = it },
                    statusRowScrollState = statusRowScrollState,
                    filterFocusRequester = filterFocusRequester,
                    onShowFilterSheet = { showFilterSheet = true },
                    onBooks = { activeTab = 0 },
                    onShelves = { viewModel.openCollectionsIndex() },
                    onSaved = { activeTab = 1 },
                    libraryBooks = libraryBooks,
                    listenerCollections = listenerCollections,
                    publishedCollections = publishedCollections,
                    onOpenCollection = { openCollectionId = it },
                    onOpenPublishedCollection = { openPublishedDocumentId = it },
                    onRenamePseudonym = { renamingPseudonym = true }
                )
            }

            // #962 — the chrome band. It WRAPS its content and is capped at
            // [ChromeMaxHeight], so the book list below takes whatever height
            // is left: the band is CHROME, and chrome never wins the height
            // contest on a 411 dp window. A `weight(1f)` here would do the
            // opposite — the band would eat the whole leftover and hand the
            // grid back a sliver, which is the defect wearing a new hat.
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = ChromeMaxHeight)
                    .verticalScroll(chromeScrollState)
                    .testTag("library_chrome")
            ) {
                chromeContent()
            }

            // #1384 — the status strip is PINNED here, between the chrome band
            // and the book list, so the five statuses never slide up and down
            // with the header. Its own horizontal scroll is untouched (#885 /
            // #1165 keep the edge chip as the scroll affordance), and the
            // vertical padding gives it room to breathe from the band above and
            // the list below.
            if (activeTab == 0) {
                // F30b — 36 dp chips + 4 dp breathing above/below = a 44 dp
                // strip instead of 52; the chips keep their 48 dp touch zone
                // (`AppDimens.MinTouchTarget` in LibraryStatusRow).
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                ) {
                    libraryStatusStrip(
                        filter = filter,
                        onFilterChange = { filter = it },
                        scrollState = statusRowScrollState,
                        filterFocusRequester = filterFocusRequester,
                        onShowFilterSheet = { showFilterSheet = true }
                    )
                }
            }

            when (activeTab) {
                0 -> {
                    if (libraryLoaded && libraryBooks.isNotEmpty() && (filter != LibraryFilter.ALL || query.isNotBlank())) {
                        LibraryResultsSummary(
                            filter = filter,
                            count = libraryProjection.shownBooks.size,
                            onResetFilter = { filter = LibraryFilter.ALL }
                        )
                    }
                    when {
                        // Only claim the library is empty once it has
                        // actually been read (#1066). While the first read is
                        // in flight, show the same affordance SeriesScreen
                        // uses — a blank branch would read as a broken screen.
                        !libraryLoaded -> Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator()
                        }
                        libraryBooks.isEmpty() -> {
                            // #1766 — the state takes the height the chrome
                            // leaves over, so it sits in the middle of the
                            // page instead of hugging the filter strip.
                            LibraryEmptyState(
                                onImportClick = {
                                    importLauncher.launch(
                                        arrayOf("audio/*", "application/ogg", "application/mpeg")
                                    )
                                },
                                onBrowseClick = onBrowseClick,
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                            )
                        }

                        libraryProjection.shownBooks.isEmpty() -> EmptyState(
                            icon = PaperInkIcons.Search,
                            title = stringResource(R.string.lib_no_results_title),
                            body = stringResource(R.string.lib_no_results_body)
                        )

                        // #1206 — the book area is `LibraryBookGrid`, the same
                        // composable the snapshot test drives: the screen and
                        // the harness must not be able to disagree about the
                        // shape of the book area.
                        // #1284 — and the shape comes from the SAME projection
                        // that built the entries, so this call site no longer
                        // restates `browsing = false`.
                        else -> LibraryBookGrid(
                            entries = gridEntries,
                            shape = libraryProjection.shape,
                            availability = libraryAvailability,
                            downloadCounts = bookDownloadCounts,
                            // #1285 — the RESOLVED card's shown narration, not
                            // the raw token: see returnAnchorBookId above.
                            restoreFocusBookId = returnAnchorBookId,
                            bookReturnFocusRequester = bookReturnFocusRequester,
                            awaitingSubmissionBookIds = awaitingSubmissionBookIds,
                            submissionBadges = submissionBadges,
                            watchingSubmissionBookIds = watchingSubmissionBookIds,
                            deferredPublicationBookIds = deferredPublicationBookIds,
                            abandonedBookIds = abandonedBookIds,
                            onBookClick = onBookClick,
                            onPlayClick = onPlayClick,
                            onRecheck = { viewModel.recheckAvailability(it) },
                            gridState = libraryGridState,
                            // #962 — `weight(1f)` is the honest ask, "the rest
                            // of the screen": `fillMaxSize` inside a Column is
                            // measured against the whole window, so it both
                            // over-reported its height and pushed the rows it
                            // did lay out past the bottom edge.
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                1 -> {
                    // spec-54 T06 (#873) — «Збережене»: the people the listener
                    // follows AND the bookmarks they left, in ONE place, on the
                    // data that already exists (no new schema).
                    LazyColumn(
                        // #962 — "the rest of the column", not the whole window.
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentPadding = PaddingValues(bottom = AppDimens.SpaceAboveMiniPlayer, top = 8.dp)
                    ) {
                        item {
                            LibrarySavedSectionHeader(
                                text = stringResource(R.string.lib_section_people),
                                testTag = "library_saved_people_header",
                            )
                        }
                        if (bookmarkedPeople.isEmpty()) {
                            // #873 — an empty state carries a clear ACTION, not
                            // just an explanation. spec-46 T16 (#577): the
                            // canonical compact state, never a bare Text column.
                            item {
                                EmptyStateRow(
                                    icon = PaperInkIcons.Friends,
                                    title = stringResource(R.string.lib_saved_empty_people_title),
                                    body = stringResource(R.string.lib_saved_empty_people_body),
                                    modifier = Modifier.testTag("library_saved_people_empty"),
                                    action = {
                                        OutlinedButton(
                                            onClick = onBrowseClick,
                                            modifier = Modifier
                                                .heightIn(min = 48.dp)
                                                .testTag("library_saved_people_browse")
                                        ) {
                                            Text(stringResource(R.string.lib_find_book))
                                        }
                                    }
                                )
                            }
                        } else {
                            items(
                                bookmarkedPeople,
                                key = { "${it.second.storageValue}_${it.first.id}" }
                            ) { (entity, role) ->
                                BookmarkedPersonRow(
                                    displayName = entity.displayName,
                                    role = role,
                                    notifyEnabled = entity.notifyEnabled,
                                    onClick = {
                                        onPersonClick(
                                            CatalogPerson(
                                                name = entity.displayName,
                                                path = bookPersonPath(
                                                    if (role == PersonRole.AUTHOR) "avtor" else "chitaet",
                                                    entity.displayName
                                                ),
                                                bookCount = 0,
                                                role = role,
                                                // #955 — a stored bookmark already carries
                                                // the canonical person id; an author page
                                                // must read Works by it, not by the name.
                                                authorId = entity.id
                                                    .takeIf { role == PersonRole.AUTHOR }
                                            )
                                        )
                                    },
                                    onToggleNotify = { enabled ->
                                        val key = PersonBookmarkKey(role, entity.id)
                                        scope.launch {
                                            personBookmarks.setNotifyEnabled(key, enabled)
                                        }
                                    }
                                )
                            }
                        }
                        item {
                            LibrarySavedSectionHeader(
                                text = stringResource(R.string.lib_section_bookmarks),
                                testTag = "library_saved_bookmarks_header",
                            )
                        }
                        if (allBookmarks.isEmpty()) {
                            item {
                                // spec-46 T16 (#577): canonical compact state.
                                EmptyStateRow(
                                    icon = PaperInkIcons.Bookmark,
                                    title = stringResource(R.string.lib_saved_empty_bookmarks_title),
                                    body = stringResource(R.string.lib_saved_empty_bookmarks_body),
                                    modifier = Modifier.testTag("library_saved_bookmarks_empty"),
                                    action = {
                                        OutlinedButton(
                                            onClick = onBrowseClick,
                                            modifier = Modifier
                                                .heightIn(min = 48.dp)
                                                .testTag("library_saved_bookmarks_browse")
                                        ) {
                                            Text(stringResource(R.string.lib_find_book))
                                        }
                                    }
                                )
                            }
                        } else {
                            items(allBookmarks, key = { it.id }) { bookmark ->
                                val book = allBooks.find { it.id == bookmark.bookId }
                                GlobalBookmarkItem(
                                    bookmark = bookmark,
                                    bookTitle = book?.title
                                        ?: stringResource(R.string.lib_audiobook_fallback),
                                    onJumpClick = { viewModel.jumpToBookmark(bookmark) },
                                    onDeleteClick = {
                                        scope.launch { listeningState.deleteBookmark(bookmark.id) }
                                    }
                                )
                            }
                        }
                    }
                }

                2 -> {
                    LazyColumn(
                        // #962 — as above: the grid's siblings take the rest.
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentPadding = PaddingValues(bottom = AppDimens.SpaceAboveMiniPlayer)
                    ) {
                        // F30b (spec §5) — «Мій рік» moved here from the top of
                        // the books list: the year is a STATISTIC, so it opens
                        // the statistics section instead of crowding the shelf.
                        item {
                            yearGoal?.let { goal ->
                                Box(
                                    modifier = Modifier.padding(
                                        start = PaperInkDimens.SpacePage,
                                        end = PaperInkDimens.SpacePage,
                                        top = 8.dp
                                    )
                                ) {
                                    LibraryYearHero(goal = goal)
                                }
                            }
                        }
                        item {
                            ListeningStatsCard(listeningStats = listeningStats, totalBooks = libraryBooks.size)
                        }
                    }
                }

                4 -> {
                    // #876 / #1286 — «Мій рік»: the module publishes the yearly
                    // goal AND the active passes from ONE snapshot, so the two
                    // can never disagree here; this surface only renders them.
                    // The tab keeps the weight so the list takes the leftover
                    // height the way the original body did.
                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        LibraryReadingYearSection(
                            state = progressState,
                            message = progressMessageRes?.let { stringResource(it) },
                            onRecord = { pass, value ->
                                scope.launch {
                                    progressMessageRes =
                                        readingProgressMessageRes(readingProgress.record(pass.id, value = value))
                                }
                            },
                            onFinish = { pass ->
                                scope.launch {
                                    progressMessageRes =
                                        readingProgressMessageRes(readingProgress.finish(pass.id))
                                }
                            },
                            onRetry = { scope.launch { readingProgress.refresh() } }
                        )
                    }
                }

                3 -> {
                    // ADR-0047 / #867 — «Імпортоване»: a TEMPORARY home for the
                    // links whose origin the data does not recover, not a second
                    // library. Two explicit actions per row, and the subsection
                    // empties once every row is decided.
                    val importedEntries by viewModel.importedEntries.collectAsState()
                    if (importedEntries.isEmpty()) {
                        EmptyState(
                            icon = Icons.Outlined.Inbox,
                            title = stringResource(R.string.lib_imported_empty_title),
                            body = stringResource(R.string.lib_imported_empty_body)
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .testTag("library_imported_list"),
                            contentPadding = PaddingValues(bottom = AppDimens.SpaceAboveMiniPlayer, top = 8.dp)
                        ) {
                            item {
                                Text(
                                    text = stringResource(R.string.lib_imported_explain),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                                )
                            }
                            items(importedEntries, key = { it.bookId }) { entry ->
                                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                                    Text(
                                        text = entry.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        // #1673 (same class): without an explicit role
                                        // the title inherits the default black
                                        // LocalContentColor and vanishes on ink.
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Row {
                                        OutlinedButton(
                                            onClick = {
                                                viewModel.triageImported(
                                                    entry.bookId,
                                                    com.slukhayka.audiobooks.data.entries.LibraryEntryOriginPolicy.TriageAction.CONFIRM_PERSONAL
                                                )
                                            },
                                            modifier = Modifier
                                                .heightIn(min = 48.dp)
                                                .testTag("library_imported_confirm_${entry.bookId}")
                                        ) {
                                            Text(stringResource(R.string.lib_imported_confirm))
                                        }
                                        Spacer(modifier = Modifier.width(8.dp))
                                        OutlinedButton(
                                            onClick = {
                                                viewModel.triageImported(
                                                    entry.bookId,
                                                    com.slukhayka.audiobooks.data.entries.LibraryEntryOriginPolicy.TriageAction.REMOVE_LINK
                                                )
                                            },
                                            modifier = Modifier
                                                .heightIn(min = 48.dp)
                                                .testTag("library_imported_remove_${entry.bookId}")
                                        ) {
                                            Text(stringResource(R.string.lib_imported_remove))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(16.dp)
                .semantics { liveRegion = LiveRegionMode.Polite }
        )
        }

        if (showFilterSheet) {
            LibraryFilterSheet(
                filter = filter,
                sort = sort,
                gridMode = gridMode,
                onFilterChange = { filter = it },
                onSortChange = { sort = it },
                onGridModeChange = { gridMode = it },
                onDismiss = { showFilterSheet = false }
            )
        }

        if (manualAddOpen) {
            ManualBookAddSheet(
                onAdd = { request ->
                    manualAddOpen = false
                    scope.launch { viewModel.addManualBook(request) }
                },
                // ADR-0053 / #854 — the tracked Work: the listener's title and
                // author, no audio yet; the card lands in Медіатека at once.
                // #855 (T2) — plus the optional cover URL, from day one.
                onAddTracked = { title, author, coverUrl ->
                    manualAddOpen = false
                    scope.launch { viewModel.addTrackedWork(title, author, coverUrl) }
                },
                // #857 (T4) — the search goes through the bibliography chain;
                // a Deferred/Unavailable answer is an honest empty list here,
                // never a fabricated candidate (the sheet says so).
                onSearchBibliography = { query ->
                    val outcome = com.slukhayka.audiobooks.App.instance
                        .bibliographyChain.search(query)
                    // A Deferred/Unavailable answer is an honest empty list
                    // here, never a fabricated candidate (the sheet says so).
                    (outcome as? com.slukhayka.audiobooks.data.bibliography.BibliographyOutcome.Found)
                        ?.value ?: emptyList()
                },
                onDismiss = { manualAddOpen = false }
            )
        }

        if (showImportSheet) {
            LibraryImportSheet(
                onImportFile = {
                    onShowImportSheetChange(false)
                    importLauncher.launch(arrayOf("audio/*", "application/ogg", "application/mpeg"))
                },
                onImportFolder = {
                    onShowImportSheetChange(false)
                    folderLauncher.launch(null)
                },
                onSubmitLink = {
                    onShowImportSheetChange(false)
                    viewModel.dismissSubmission()
                    viewModel.refreshSubmissionRemaining()
                    showSubmissionSheet = true
                },
                onDismiss = { onShowImportSheetChange(false) }
            )
        }

        importPreview?.let { preview ->
            ImportPreviewDialog(
                preview = preview,
                onAcceptMerge = viewModel::acceptMergeInPreview,
                onRejectMerge = viewModel::rejectMergeInPreview,
                onReorderChapters = viewModel::reorderChaptersInPreview,
                onEditBookTitle = { bookId, title -> viewModel.editBookInPreview(bookId, title = title) },
                onSplitBook = viewModel::splitBookInPreview,
                onFolderGroupingChange = viewModel::changeFolderGroupingInPreview,
                onMergePlannedBooks = viewModel::mergePlannedBooksInPreview,
                onEditBookMetadata = { id, book ->
                    viewModel.editBookInPreview(id, book.title, book.author, book.narrator, book.seriesTitle.orEmpty(), book.seriesIndex, clearSeriesIndex = true)
                },
                onConfirm = viewModel::confirmImportPreview,
                onDismiss = viewModel::dismissImportPreview
            )
        }

        if (showSubmissionSheet) {
            val submissionState by viewModel.submissionState.collectAsState()
            val submissionRemaining by viewModel.submissionRemaining.collectAsState()
            val deferredLinks by viewModel.deferredSubmissions.collectAsState()
            val submissionPreview by viewModel.submissionPreview.collectAsState()
            val channelCard by viewModel.channelCard.collectAsState()
            val previewSelection by viewModel.previewSelection.collectAsState()
            val previewSeparateBooks by viewModel.previewSeparateBooks.collectAsState()
            val previewRun by viewModel.previewRun.collectAsState()
            // #1051 — the listener's own chapter order, or null while untouched.
            val previewOrder by viewModel.previewOrder.collectAsState()
            SubmissionSheet(
                state = submissionState,
                remainingToday = submissionRemaining,
                deferredLinks = deferredLinks,
                onRetryDeferred = { viewModel.retryDeferredSubmission(it) },
                onRemoveDeferred = { viewModel.removeDeferredSubmission(it) },
                preview = submissionPreview,
                onPreview = { viewModel.loadSubmissionPreview(it) },
                onClearPreview = { viewModel.clearSubmissionPreview() },
                onSubmitWithEdits = { url, edits ->
                    viewModel.clearSubmissionPreview()
                    viewModel.submitLink(url, edits)
                },
                // Spec-53 T10 — the whole-channel selection card.
                channelCard = channelCard,
                isChannelLink = viewModel::isChannelLink,
                isKnownSourceLink = viewModel::isKnownSourceLink,
                onOpenBrowser = viewModel::openWebFallback,
                onOpenChannel = { viewModel.openChannelCard(it) },
                channelCallbacks = ChannelCardCallbacks(
                    onClose = { viewModel.closeChannelCard() },
                    onRetryLoad = { viewModel.openChannelCard(channelCard?.url.orEmpty()) },
                    onTabSelect = { viewModel.switchChannelTab(it) },
                    onLoadMore = { viewModel.loadMoreChannelItems() },
                    onToggleItem = { viewModel.toggleChannelItem(it) },
                    onSelectLastN = { viewModel.selectChannelLastN(it) },
                    onToggleIncludeSkipped = { viewModel.toggleChannelIncludeSkipped() },
                    onStartImport = { viewModel.startChannelImport() },
                    onStopImport = { viewModel.stopChannelImport() }
                ),
                // Spec-53 T11 — the playlist preview's selection.
                playlistSelection = PlaylistSelectionState(
                    selected = previewSelection,
                    separateBooks = previewSeparateBooks,
                    run = previewRun
                ),
                playlistOrder = previewOrder,
                playlistCallbacks = PlaylistSelectionCallbacks(
                    onToggleEntry = { viewModel.togglePreviewEntry(it) },
                    onMoveEntry = { watchUrl, delta -> viewModel.movePreviewEntry(watchUrl, delta) },
                    onSelectAll = { viewModel.selectAllPreviewEntries() },
                    onSetSeparateBooks = { viewModel.setPreviewSeparateBooks(it) },
                    onAdd = { edits -> viewModel.addPreviewSelection(edits) },
                    onStop = { viewModel.stopPreviewRun() }
                ),
                onListen = { viewModel.listenToLastImported() },
                // Spec-53 T6 — the friendly dupe leads to the owned copy.
                onOpenBook = { bookId ->
                    showSubmissionSheet = false
                    viewModel.dismissSubmission()
                    onBookClick(bookId)
                },
                prefillUrl = sharedSubmissionUrl,
                clipboardCandidate = submissionClipboardCandidate,
                onSubmit = viewModel::submitLink,
                onDismiss = {
                    showSubmissionSheet = false
                    submissionClipboardCandidate = null
                    viewModel.consumeSharedSubmission()
                    viewModel.dismissSubmission()
                }
            )
        }

    // Spec-51 (#690) — the listener's OWN collection, opened from «Мої добірки».
    //
    // #1154 — this call is the link that was missing: the row already reported
    // its tap into `openCollectionId`, and nothing read it, so a collection
    // could be created and listed but never opened. The state lives here, in the
    // screen's own scope, because this page covers the screen.
    val collectionBooksById = remember(libraryBooks) {
        libraryBooks.associate { it.book.id to it.book }
    }
    val ownCollectionCards = rememberCatalogueCollectionBooks(sourceCatalog,
        listenerCollections.firstOrNull { it.id == openCollectionId }?.items?.map { it.bookId }.orEmpty())
    val completedCollectionKeys by sourceCatalog.finishedCatalogueKeys.collectAsState(initial = emptySet())
    val ownCollectionActionState by viewModel.catalogCardActionState.collectAsState()
    ListenerCollectionPage(
        actionState = ownCollectionActionState,
        onOpenBrowser = viewModel::openCatalogBrowserRequired,
        collections = listenerCollections,
        catalogueBooksById = ownCollectionCards,
        completedWorkKeys = completedCollectionKeys,
        onSearchAll = onSearchAll?.let { search -> { query ->
            openCollectionId = null
            search(query)
        } },
        onHideCompletedChange = onHideCompletedChange,
        onOpenEdition = onOpenEdition,
        openId = openCollectionId,
        booksById = collectionBooksById,
        onOpenBook = onBookClick,
        onClose = { openCollectionId = null },
        onRemoveBook = viewModel::removeBookFromCollection,
        onDelete = { collectionId ->
            viewModel.deleteListenerCollection(collectionId)
            openCollectionId = null
        },
        // #1154 — the explicit confirmation, and only it: this callback is
        // reached from the sheet's confirm button and nowhere else.
        onPublish = viewModel::confirmPublish
    )

    val ownPublished = publishedCollections.firstOrNull { it.documentId == openPublishedDocumentId }
    if (ownPublished != null) {
        val publishedCards = rememberCatalogueCollectionBooks(sourceCatalog, ownPublished.bookIds)
        com.slukhayka.audiobooks.ui.screens.collections.CollectionPage(
            title = ownPublished.title,
            onClose = { openPublishedDocumentId = null },
            testTag = "library_published_collection_page",
        ) {
            com.slukhayka.audiobooks.ui.screens.collections.PublicCollectionContent(
                collection = ownPublished,
                isOwn = true,
                originalAvailableLocally = com.slukhayka.audiobooks.data.collections.ForkPolicy.canFork(
                    ownPublished.bookIds, collectionBooksById.keys),
                availableBooks = collectionBooksById.values.toList(),
                catalogueBooksById = publishedCards,
                completedWorkKeys = completedCollectionKeys,
                onOpenMember = onOpenCollectionMember,
                onOpenBook = onBookClick,
                onOpenEdition = onOpenEdition,
                onHideCompletedChange = onHideCompletedChange,
                onSearchAll = onSearchAll?.let { search -> { query ->
                    openPublishedDocumentId = null
                    search(query)
                } },
                actionState = ownCollectionActionState,
                onOpenBrowser = viewModel::openCatalogBrowserRequired,
                onSaveForYou = {
                    viewModel.saveForkOfPublished(ownPublished.documentId)
                    openPublishedDocumentId = null
                },
                onDelete = {
                    viewModel.deleteOwnPublishedCollection(ownPublished.documentId)
                    openPublishedDocumentId = null
                },
            )
        }
    }

    // Spec-51 (#691) — the public name, changed after publishing. Seeded with
    // the name the store actually holds, so the listener edits what IS rather
    // than retyping what they think it is.
    if (renamingPseudonym) {
        com.slukhayka.audiobooks.ui.screens.collections.RenamePseudonymDialog(
            current = publishedCollections.firstOrNull { it.pseudonym.isNotBlank() }
                ?.pseudonym
                .orEmpty(),
            onConfirm = { pseudonym ->
                renamingPseudonym = false
                viewModel.renamePseudonym(pseudonym)
            },
            onDismiss = { renamingPseudonym = false }
        )
    }
    }

/**
 * Owns the complete non-modal library layer, including transient snackbar
 * feedback, so a sheet or import dialog is the only TalkBack surface left.
 */
@Composable
internal fun LibraryModalUnderlay(
    modalVisible: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    Box(
        modifier = modifier
            .testTag("library_modal_underlay")
            .accessibilityModalBackground(modalVisible),
        content = content
    )
}

@Composable
fun LibraryEmptyState(
    onImportClick: () -> Unit,
    onBrowseClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    // #1766 (audit U9/U13): the 2026 empty-state anatomy — Literata title, one
    // line, ONE primary action, the catalogue path demoted to a quiet link. The
    // legacy glyph is gone; the caller hands the panel the height it may own.
    EmptyStatePanel(
        title = stringResource(R.string.library_empty_title),
        body = stringResource(R.string.library_empty_body),
        modifier = modifier,
        action = {
            // #1775 (unslop U1) — the shared primary CTA. This surface used to
            // draw the same invitation at 12 dp while «Слухати» drew a full pill
            // and the book page 24 dp; the radius now has one owner.
            EmptyStatePrimaryAction(
                text = stringResource(R.string.lib_add_own_files),
                onClick = onImportClick,
                testTag = "library_empty_import",
            )
        },
        quietAction = {
            // #1775 — the shared quiet action (16 dp radius, 48 dp target),
            // so the second path is the same control as on «Слухати»/«Огляд».
            EmptyStateQuietAction(
                text = stringResource(R.string.lib_find_book),
                onClick = onBrowseClick,
                testTag = "library_empty_browse",
            )
        },
    )
}

/**
 * ADR-0042 §1 (spec-56 T1) — the card label for a problem Work, or null when
 * the Work has available audio (no noise). A pure projection of the policy's
 * state; the time is formatted here so the policy stays JVM-testable.
 */
@Composable
private fun availabilityLabel(view: AvailabilityView?): String? {
    if (view == null) return null
    return when (view.status) {
        AvailabilityStatus.CHECKING ->
            stringResource(R.string.library_availability_checking)
        AvailabilityStatus.NOT_FOUND ->
            stringResource(R.string.library_availability_not_found, formatCheckedAt(view.observedAtMs))
        AvailabilityStatus.FOUND ->
            stringResource(R.string.library_availability_found, sourceDisplayName(view.sourceId))
        AvailabilityStatus.REFUSED ->
            stringResource(R.string.library_availability_refused)
    }
}

private fun formatCheckedAt(observedAtMs: Long): String =
    if (observedAtMs <= 0L) {
        ""
    } else {
        java.text.SimpleDateFormat("d MMM, HH:mm", java.util.Locale.getDefault())
            .format(java.util.Date(observedAtMs))
    }

/**
 * The Медіатека top-bar actions (v1.5 review): the ⋮ section menu that replaced
 * the four sub-tabs, and the single «+ Додати» import action in the top-end
 * corner. Extracted so the screen and the snapshot goldens render the very same
 * corner instead of two lookalikes. The 🔍 search toggle is gone — the field is
 * permanently visible below the header (ADR-0033 amended 2026-09-18).
 */
@Composable
internal fun LibraryHeaderActions(
    bookmarksCount: Int,
    peopleCount: Int,
    menuOpen: Boolean,
    onMenuOpenChange: (Boolean) -> Unit,
    onOpenSection: (Int) -> Unit,
    /** spec-54 T06 (#873) — opens the listener's own collections (Полиці). */
    onOpenShelves: () -> Unit = {},
    /** #870 — «Додати книгу вручну»: any format, no fictitious Edition. */
    onOpenManualAdd: () -> Unit = {},
    onAdd: () -> Unit,
    importFocusRequester: FocusRequester
) {
    // ADR-0044 lowers OUR floor to 24 dp, but the header keeps 48 dp: the
    // vendor a11y gate that runs on the device (Google ATF, enabled inside
    // MainActivityAccessibilityTest) still reports a 48 dp touch target, and a
    // gate nobody can pass is worse than a slightly taller header. The design
    // win lives in the chip row, which is compact on purpose.
    LibraryHeaderActionsInner(
        bookmarksCount = bookmarksCount,
        peopleCount = peopleCount,
        menuOpen = menuOpen,
        onMenuOpenChange = onMenuOpenChange,
        onOpenSection = onOpenSection,
        onOpenShelves = onOpenShelves,
        onOpenManualAdd = onOpenManualAdd,
        onAdd = onAdd,
        importFocusRequester = importFocusRequester
    )
}

@Composable
internal fun LibraryHeaderActionsInner(
    bookmarksCount: Int,
    peopleCount: Int,
    menuOpen: Boolean,
    onMenuOpenChange: (Boolean) -> Unit,
    onOpenSection: (Int) -> Unit,
    onOpenShelves: () -> Unit = {},
    onOpenManualAdd: () -> Unit = {},
    onAdd: () -> Unit,
    importFocusRequester: FocusRequester
) {
    Box {
        // F34 (audit 28.10.2026): the header carried three different
        // affordances — ⋮ and «+» in tonal discs, the gear bare. The direction
        // draws every header action as a quiet 48 dp glyph, so the disc goes;
        // the tag and the spoken label stay.
        IconButton(
            onClick = { onMenuOpenChange(true) },
            modifier = Modifier
                .size(AppDimens.TouchTarget)
                .testTag("library_sections_menu")
        ) {
            Icon(
                imageVector = PaperInkIcons.More,
                contentDescription = stringResource(R.string.a11y_library_more_actions),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        DropdownMenu(
            expanded = menuOpen,
            onDismissRequest = { onMenuOpenChange(false) }
        ) {
            // spec-54 T06 (#873) — три підрозділи: Полиці (добірки живуть
            // там, де й жили), Збережене (люди + закладки на наявних даних)
            // і Статистика.
            DropdownMenuItem(
                text = { Text(stringResource(R.string.lib_section_shelves)) },
                onClick = {
                    onMenuOpenChange(false)
                    onOpenShelves()
                },
                modifier = Modifier.testTag("library_section_shelves")
            )
            DropdownMenuItem(
                text = {
                    Text(stringResource(R.string.lib_saved_count, bookmarksCount + peopleCount))
                },
                onClick = {
                    onMenuOpenChange(false)
                    onOpenSection(1)
                },
                modifier = Modifier.testTag("library_section_saved")
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.lib_section_year)) },
                onClick = {
                    onMenuOpenChange(false)
                    onOpenSection(4)
                },
                modifier = Modifier.testTag("library_section_year")
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.lib_section_imported)) },
                onClick = {
                    onMenuOpenChange(false)
                    onOpenSection(3)
                },
                modifier = Modifier.testTag("library_section_imported")
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.manual_add_menu)) },
                onClick = {
                    onMenuOpenChange(false)
                    onOpenManualAdd()
                },
                modifier = Modifier.testTag("library_manual_add")
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.lib_statistics)) },
                onClick = {
                    onMenuOpenChange(false)
                    onOpenSection(2)
                },
                modifier = Modifier.testTag("library_section_stats")
            )
            // The separate «Люди» entry is gone: people and bookmarks are ONE
            // subsection now («Збережене», вище).

        }
    }
    // UI (v1.5 review): the import action is the compact «+» icon in the
    // top-end corner — three equal 48 dp targets, no labelled pill stealing
    // the width the title needs. F34 — and no disc: a quiet glyph like the
    // gear beside it.
    IconButton(
        onClick = onAdd,
        modifier = Modifier
            .focusRequester(importFocusRequester)
            .size(AppDimens.TouchTarget)
            .testTag("library_add_button")
    ) {
        Icon(
            imageVector = PaperInkIcons.Plus,
            contentDescription = stringResource(R.string.a11y_library_add),
            tint = MaterialTheme.colorScheme.primary
        )
    }
}

/**
 * F30b — the Книги tab's tab row and its permanently visible search, in ONE
 * band: three tabs on the left, the shared 52 dp search row (≥140 dp) on the
 * right.
 *
 * Why one row. The audited chrome reached the first book at ≈400 dp; moving
 * «Мій рік» to «Статистика» and trimming paddings was not enough with the
 * search on its own 52 dp line. An icon-that-reveals-the-field would fit, but
 * ADR-0033 (amended 2026-09-18) forbids a reveal action: the single pattern is
 * the always-visible field, and spec §5's literal "рядок табів з іконкою
 * пошуку" is superseded by that ADR. So the field stays visible and moves INTO
 * the tab row.
 *
 * The row is inline from 400 dp — and only while three EQUAL tabs can hold the
 * widest label at the current fontScale (#1627 measures «Збережене»/«Shelves»
 * with a TextMeasurer, not with a guess). The shared field is measured from its
 * localized hint plus [PaperInkDimens.SearchFieldLeadingInset], with a 140 dp
 * floor, so the tabs get the width left beside that field and one line is
 * guaranteed only when `3 × widest ≤ that`. Below 400 dp, or when the labels do
 * not fit at enlarged text, the search takes its own line under the tabs (the
 * same fallback; #1627 also lets a label wrap there rather than be ellipsized).
 * Both branches keep the field visible without any action.
 */
@Composable
internal fun LibraryTabsWithSearch(
    booksSelected: Boolean,
    savedSelected: Boolean,
    onBooks: () -> Unit,
    onShelves: () -> Unit,
    onSaved: () -> Unit,
    query: String,
    onQueryChange: (String) -> Unit,
) {
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        // #1627 — the inline band draws three EQUAL tabs, so each one needs
        // the width of the WIDEST label. Measuring the label at the current
        // fontScale is the only honest way to know: at 411 dp/fontScale 1.15
        // «Збережене» needs ~86 dp per tab, which the 140 dp search pill leaves
        // no room for — the same row that works at fontScale 1.0 would ellipsize
        // it. When it does not fit, the search takes its own line (as it
        // already does below 400 dp) instead of truncating a tab.
        val textMeasurer = rememberTextMeasurer()
        val widestTab = with(LocalDensity.current) {
            val style = if (LocalPaperInkDesign.current) {
                com.slukhayka.audiobooks.ui.theme.PaperInkType.Tab
            } else {
                MaterialTheme.typography.titleSmall
            }
            // #1627 — the WIDEST of the three labels, not just the last one:
            // in English «Shelves» is wider than «Saved», so measuring by key
            // order would miss the real overflow at large font scales.
            listOf(
                R.string.lib_section_books,
                R.string.lib_section_shelves,
                R.string.lib_section_saved
            ).maxOf { label ->
                textMeasurer.measure(
                    text = AnnotatedString(stringResource(label)),
                    style = style
                ).size.width
            }.toDp()
        }
        val searchWidth = with(LocalDensity.current) {
            textMeasurer.measure(
                text = AnnotatedString(stringResource(R.string.lib_search_short_hint)),
                style = if (LocalPaperInkDesign.current) PaperInkType.Body else MaterialTheme.typography.bodyMedium
            ).size.width.toDp() + PaperInkDimens.SearchFieldLeadingInset
        }.coerceAtLeast(140.dp)
        // The first label is already centred in a wide touch target. Spend
        // part of its outer inset between the last tab and the search pill.
        val startInset = PaperInkDimens.SpaceSm
        val endInset = PaperInkDimens.SpaceLg
        val searchGap = PaperInkDimens.SpaceMd
        val tabsWidth = maxWidth - startInset - endInset - searchGap - searchWidth
        val inline = maxWidth >= 400.dp && widestTab * 3 <= tabsWidth
        if (inline) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = startInset, end = endInset),
                verticalAlignment = Alignment.CenterVertically
            ) {
                LibrarySectionTabs(
                    booksSelected = booksSelected,
                    savedSelected = savedSelected,
                    onBooks = onBooks,
                    onShelves = onShelves,
                    onSaved = onSaved,
                    modifier = Modifier.weight(1f),
                    horizontalPadding = 0.dp,
                    topPadding = 0.dp
                )
                Spacer(modifier = Modifier.width(searchGap))
                LibrarySearchField(
                    query = query,
                    onQueryChange = onQueryChange,
                    modifier = Modifier.width(searchWidth)
                )
            }
        } else {
            Column(modifier = Modifier.fillMaxWidth()) {
                LibrarySectionTabs(
                    booksSelected = booksSelected,
                    savedSelected = savedSelected,
                    onBooks = onBooks,
                    onShelves = onShelves,
                    onSaved = onSaved,
                    // #1627 — with the search on its own line the tabs own the
                    // row; at very large font scales a label may still need a
                    // second line. Wrapping keeps it readable; one-line
                    // ellipsis was the defect.
                    tabLabelMaxLines = 2
                )
                LibrarySearchField(
                    query = query,
                    onQueryChange = onQueryChange,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = PaperInkDimens.SpacePage)
                )
            }
        }
    }
}

/**
 * Бібліотека's scope of the one shared [RootSearchField] (ADR-0033 amended
 * 2026-09-18 / IA §4): **permanently visible, with no reveal toggle**, because
 * the single search pattern is the always-visible field. F30b keeps it INSIDE
 * the section-tab row (spec §5's "рядок табів з іконкою пошуку" is superseded
 * by the ADR: the action keeps no toggle and the field stays one tap cheaper),
 * which is what lets the books list start ≤240 dp from the top; the shared row
 * grows that band from 48 to 52 dp and the chrome test holds the ≤240 dp budget.
 *
 * The field used to be its own 44 dp pill in a 48 dp zone with a private icon,
 * ✕ target and Back handler. Those now live once in [RootSearchField] — 52 dp,
 * 16 dp corners, the 22 dp secondary-colour magnifier and the 48 dp ✕ — and
 * only the scope's strings and the tags this root's tests already use remain
 * here.
 */
@Composable
internal fun LibrarySearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    RootSearchField(
        query = query,
        onQueryChange = onQueryChange,
        hint = stringResource(R.string.lib_search_short_hint),
        label = stringResource(R.string.a11y_library_search),
        clearContentDescription = stringResource(R.string.a11y_library_clear_search),
        inputTag = "library_search",
        surfaceTag = "library_search_zone",
        clearTag = "library_search_clear",
        modifier = modifier,
    )
}

@Composable
internal fun LibraryResultsSummary(
    filter: LibraryFilter,
    count: Int,
    onResetFilter: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = PaperInkDimens.SpacePage),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val countLabel = pluralStringResource(R.plurals.lib_result_books, count, count)
        Text(
            text = stringResource(R.string.lib_filtered_results, stringResource(filter.labelRes), countLabel),
            style = PaperInkType.Meta,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f).testTag("library_results_summary"),
        )
        if (filter != LibraryFilter.ALL) {
            TextButton(onClick = onResetFilter, modifier = Modifier.testTag("library_reset_filter")) {
                Text(stringResource(R.string.lib_reset_status_filter))
            }
        }
    }
}

/**
 * UI (v1.5 review) — «Продовжити»: the one book the listener is inside right
 * now, as the first thing on the screen, with the resume action as a single
 * wide CTA. It scrolls with the list and reserves a readable progress line.
 */
@Composable
internal fun LibraryContinueCard(
    book: LibraryBook,
    onOpen: () -> Unit,
    onPlay: () -> Unit,
    modifier: Modifier = Modifier
) {
    val units = stringRemainingTimeUnits()
    val remaining = if (book.totalDurationSeconds > 0L) {
        formatRemainingTime(book.remainingSeconds, units)
    } else {
        null
    }
    val chapter = libraryChapterLabel(book)
    // The hero keeps the SAME contract as the list card (v1.5 review, found by
    // the device gate): the book's body is one contextual action tagged
    // `library_book_item_<id>`, and the resume CTA is a separate node. Merging
    // the whole card into one node both hid the CTA from TalkBack and removed
    // the book's only card node from the screen — the book had been lifted out
    // of its section, so nothing else carried the tag.
    val description = if (book.book.displayAuthor.isBlank()) {
        book.book.title
    } else {
        stringResource(
            R.string.a11y_library_entry_description,
            book.book.title,
            book.book.displayAuthor
        )
    }
    val state = libraryEntryStateDescription(book, availability = null)
    val openLabel = stringResource(R.string.a11y_library_open_book, book.book.title)
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("library_continue_card"),
        shape = RoundedCornerShape(PaperInkDimens.RadiusXl),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.62f)),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)),
    ) {
        val largeText = LocalDensity.current.fontScale >= 1.5f
        Column(modifier = Modifier.padding(PaperInkDimens.SpaceMd)) {
            Row(
                // The caller may hand in the route-return focus requester: this
                // row IS the book's card, so focus must be able to land here.
                verticalAlignment = Alignment.CenterVertically,
                modifier = modifier
                    .fillMaxWidth()
                    .focusProperties { canFocus = true }
                    .clickable(onClick = onOpen)
                    .testTag("library_book_item_${book.book.id}")
                    .clearAndSetSemantics {
                        contentDescription = description
                        stateDescription = state
                        role = Role.Button
                        onClick(label = openLabel) {
                            onOpen()
                            true
                        }
                    }
            ) {
                BookCoverImage(
                    book = book.book,
                    semantics = BookCoverSemantics.Decorative,
                    modifier = Modifier
                        .size(width = if (largeText) 40.dp else PaperInkDimens.CoverRowWidth, height = if (largeText) 60.dp else PaperInkDimens.CoverRowHeight)
                        .clip(RoundedCornerShape(AppDimens.RadiusCover)),
                    contentScale = ContentScale.Crop
                )
                Spacer(modifier = Modifier.width(PaperInkDimens.SpaceMd))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = book.book.title,
                        style = PaperInkType.RowTitle.copy(
                            lineBreak = androidx.compose.ui.text.style.LineBreak.Heading
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = book.book.displayAuthor,
                        style = PaperInkType.Meta,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val subtitle = chapter ?: librarySeriesLabel(book)
                    if (!subtitle.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(PaperInkDimens.SpaceXs))
                        Text(
                            text = subtitle,
                            style = PaperInkType.Label,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    book.knownPercent?.let { percent ->
                        Text(
                            text = stringResource(R.string.lib_progress_percent, percent),
                            style = PaperInkType.Meta,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
            if (book.knownPercent != null) {
                Spacer(modifier = Modifier.height(PaperInkDimens.SpaceSm))
                LinearProgressIndicator(
                    progress = { book.percent },
                    modifier = Modifier.fillMaxWidth().height(PaperInkDimens.ShelfProgressLine),
                    color = MaterialTheme.colorScheme.tertiary,
                    trackColor = MaterialTheme.colorScheme.outlineVariant,
                    drawStopIndicator = {}
                )
            }
            Spacer(modifier = Modifier.height(PaperInkDimens.SpaceSm))
            PaperInkResumeAction(
                text = if (remaining != null) {
                    stringResource(
                        R.string.lib_listen_continue_remaining,
                        stringResource(R.string.library_remaining, remaining),
                    )
                } else {
                    stringResource(R.string.lib_listen_continue)
                },
                onClick = onPlay,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("library_continue_play"),
            )
        }
    }
}

/**
 * #1205 (review S1) — how many tile columns the Медіатека's grid may draw.
 *
 * `Adaptive`, not `Fixed(2)`: the width the book area gets is not the window's,
 * it is whatever container the screen was handed — and since #1205 a wide window
 * can hand the Library's list pane as little as 192 dp. The mini-player's
 * leading column is 360 dp WIDE and the rail sits INSIDE it, not beside it, so
 * an 840 dp window gives the content 840 − 360 = 480 dp and the list pane
 * 0.4 × 480 = 192 dp.
 *
 * Two FIXED columns in that pane gave each tile ≈74 dp — under the canonical
 * [PosterWidth] poster (ADR-0033) and a column of truncated titles, which is the
 * defect the #900 audit warned about. An adaptive column keeps every tile at
 * least [PosterWidth] wide and draws fewer of them instead: at 192 dp it is ONE
 * tile of ≈160 dp rather than two squeezed 74 dp ones. On a roomy pane the tile
 * count follows the room the same way; on a phone window (411 dp, ≈184 dp per
 * tile) the two columns are byte-identical to the fixed pair this replaces.
 *
 * The listener's grid/list CHOICE is untouched — only the count follows the
 * width. `GridCells.Adaptive(minSize)` guarantees cells of at least `minSize`
 * for every container of at least that width, and the narrowest pane the app can
 * produce is 192 dp, so the tiles can no longer be squeezed below the poster.
 * That is also why there is no separate `widthIn(min = PosterWidth)` floor
 * (review of #1217): `Adaptive` already IS the floor for every reachable width,
 * and in the one container narrower than a poster, where such a floor would
 * fire, it would clip the tile where fitting it is the point.
 */
internal fun libraryGridColumns(gridMode: Boolean): GridCells =
    if (gridMode) GridCells.Adaptive(minSize = PosterWidth) else GridCells.Fixed(1)

/**
 * The stateless renderer of the Медіатека grid (v1.5 review).
 *
 * The screen and the snapshot test both go through this one function, so the
 * golden image can never document a layout the app does not ship. Every slot
 * keeps its own key and span: only books take a single grid cell.
 */
internal fun LazyGridScope.libraryGridContent(
    entries: List<LibraryGridEntry>,
    gridMode: Boolean,
    availability: Map<String, AvailabilityView>,
    downloadCounts: Map<String, com.slukhayka.audiobooks.data.db.BookDownloadCount>,
    restoreFocusBookId: String?,
    bookReturnFocusRequester: FocusRequester,
    awaitingSubmissionBookIds: Set<String>,
    watchingSubmissionBookIds: Set<String>,
    deferredPublicationBookIds: Set<String>,
    /** spec-52 US28 (#1174) — the books carrying the «Покинуто» mark. */
    abandonedBookIds: Set<String> = emptySet(),
    submissionBadges: Map<String, SubmissionBadge> = emptyMap(),
    onBookClick: (String) -> Unit,
    onPlayClick: (AudiobookEntity) -> Unit,
    onRecheck: (String) -> Unit
) {
    val card: @Composable (LibraryBook, Boolean) -> Unit = { entry, asTile ->
        LibraryBookCard(
            book = entry,
            grid = asTile,
            awaitingPlayback = entry.book.id in awaitingSubmissionBookIds,
            watchingSource = entry.book.id in watchingSubmissionBookIds,
            deferredPublication = entry.book.id in deferredPublicationBookIds,
            abandoned = entry.book.id in abandonedBookIds,
            submissionBadge = submissionBadges[entry.book.id] ?: SubmissionBadge.NONE,
            onListenNow = { onPlayClick(entry.book) },
            onClick = { onBookClick(entry.book.id) },
            modifier = if (entry.book.id == restoreFocusBookId) {
                Modifier.focusRequester(bookReturnFocusRequester)
            } else {
                Modifier
            },
            availability = availability[entry.book.mergeKey],
            onRecheck = { onRecheck(entry.book.id) },
            downloadCount = downloadCounts[entry.book.id]
        )
    }

    items(
        items = entries,
        key = { it.key },
        span = { entry ->
            if (entry is LibraryGridEntry.BookEntry) GridItemSpan(1) else GridItemSpan(maxLineSpan)
        }
    ) { gridEntry ->
        when (gridEntry) {
            is LibraryGridEntry.Continue -> LibraryContinueCard(
                book = gridEntry.book,
                // Same contract as a row: the book being returned to may live
                // here, and requesting focus on an unattached requester throws.
                modifier = if (gridEntry.book.book.id == restoreFocusBookId) {
                    Modifier.focusRequester(bookReturnFocusRequester)
                } else {
                    Modifier
                },
                onOpen = { onBookClick(gridEntry.book.book.id) },
                onPlay = { onPlayClick(gridEntry.book.book) }
            )

            // #885 (wave 2) — the canonical GROUP header, not a bespoke twin:
            // its count is the header's own secondary line and the trailing
            // text is its action slot. Collapsing first means the sizes set in
            // wave 1 land in ONE place instead of five.
            is LibraryGridEntry.Section -> AppSectionHeader(
                title = gridEntry.title,
                level = SectionHeaderLevel.GROUP,
                count = pluralStringResource(
                    R.plurals.book_count, gridEntry.count, gridEntry.count
                ),
                action = if (gridEntry.trailing.isNotBlank()) {
                    {
                        Text(
                            text = gridEntry.trailing,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    null
                }
            )

            is LibraryGridEntry.Shelf -> LibraryShelf(gridEntry.books) { card(it, true) }

            is LibraryGridEntry.BookEntry -> {
                // F30a — the Книги tab's list form is the canonical cover row
                // (BookRow: 58×87 cover, 112 dp row) in BOTH shapes. The shipped
                // tab is the list (`denseTab`), so the timeline dense row that
                // used to draw it is gone: a library list without covers was the
                // audit's F30. `card(…, gridMode)` is the one renderer call the
                // screen and the snapshots share, so the list and the tile can
                // no longer be built from different branches.
                card(gridEntry.book, gridMode)
            }
        }
    }
}

/** «58 книг · 143 год 20 хв» — the honest size of the whole library. */
@Composable
private fun librarySizeLabel(books: List<LibraryBook>): String {
    // ADR-0048 / #1890 — the header counts Works, not narrations. The count and
    // the duration are facts of the model ([libraryHeaderBookCount] /
    // [libraryHeaderTotalSeconds]); the plural and the formatted time are chrome.
    val count = libraryHeaderBookCount(books)
    // spec-46 T08 (#569) — the plural lives in the resource table, so the EN
    // build says «58 books» instead of a hardcoded Ukrainian form.
    val countLabel = pluralStringResource(R.plurals.book_count, count, count)
    val total = libraryHeaderTotalSeconds(books)
    return if (total > 0L) {
        "$countLabel · ${formatRemainingTime(total, stringRemainingTimeUnits())}"
    } else {
        countLabel
    }
}

/** «Розділ 5 із 14» — a real projection of playback state, or null. */
@Composable
private fun libraryChapterLabel(book: LibraryBook): String? {
    val index = book.progress?.currentChapterIndex ?: return null
    val total = book.book.totalChapters
    return if (total > 0) stringResource(R.string.lib_chapter_of, index + 1, total) else null
}

/**
 * «Сага · Книга 2» — the series line of the edition, or just the series title,
 * or null. spec-46 T08 (#569): the volume word is chrome, so it comes from the
 * resource table instead of the pure model.
 */
@Composable
private fun librarySeriesLabel(book: LibraryBook): String? {
    val series = book.book.seriesTitle?.takeIf { it.isNotBlank() } ?: return null
    val index = book.book.seriesIndex
    return if (index != null && index > 0) {
        stringResource(R.string.lib_series_volume, series, index)
    } else {
        series
    }
}

/**
 * The provenance chip's honest label. spec-46 T08 (#569): the local source's
 * registry display name is the Ukrainian «Локальна», and the chip is library
 * chrome — so it is resolved from resources here. Remote sources keep their
 * brand name (a proper noun, not chrome).
 */
@Composable
private fun librarySourceName(book: LibraryBook): String? {
    if (book.isLocal) return stringResource(R.string.lib_source_local)
    return book.sourceName.takeIf { it.isNotBlank() }
}

/** «разом 23 год 55 хв» — the honest listening time left in a filtered set. */
@Composable
private fun libraryRemainingTotal(books: List<LibraryBook>): String {
    val seconds = books.sumOf { it.remainingSeconds }
    if (seconds <= 0L) return ""
    return stringResource(
        R.string.lib_remaining_total,
        formatRemainingTime(seconds, stringRemainingTimeUnits())
    )
}

/** A full-width, horizontally scrolling shelf of cover tiles. */
@Composable
internal fun LibraryShelf(
    books: List<LibraryBook>,
    tile: @Composable (LibraryBook) -> Unit
) {
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(AppDimens.SpaceMd),
        contentPadding = PaddingValues(end = AppDimens.PageSides)
    ) {
        items(books, key = { it.book.id }) { book ->
            Box(modifier = Modifier.width(124.dp)) { tile(book) }
        }
    }
}

/** Which offline marker a book carries (#397), or none. */
private enum class OfflineState { NONE, PARTIAL, FULL }

private fun offlineStateOf(
    book: LibraryBook,
    downloadCount: com.slukhayka.audiobooks.data.db.BookDownloadCount?
): OfflineState = when {
    downloadCount != null &&
        downloadCount.downloaded > 0 &&
        downloadCount.downloaded < downloadCount.total -> OfflineState.PARTIAL

    book.book.isDownloaded -> OfflineState.FULL
    else -> OfflineState.NONE
}

/**
 * v1.5 review — the offline marker laid over the cover's top-end corner: a
 * cloud-with-check once the whole book is on disk, a compact «7/12» while only
 * some Source Tracks are. A solid scrim pill (never translucent, never bare
 * artwork) keeps it readable on any cover; the card's own state description is
 * what TalkBack announces, so the badge stays decorative.
 */
@Composable
private fun LibraryCoverOfflineBadge(
    book: LibraryBook,
    downloadCount: com.slukhayka.audiobooks.data.db.BookDownloadCount?,
    modifier: Modifier = Modifier
) {
    val state = offlineStateOf(book, downloadCount)
    if (state == OfflineState.NONE) return
    when (state) {
        OfflineState.FULL -> Box(
            modifier = modifier
                .size(20.dp)
                .testTag("library_offline_badge_${book.book.id}"),
            contentAlignment = Alignment.Center
        ) {
            // UI (v1.5 review): the cloud sits straight on the artwork — a disc
            // with a border read as a second, redundant circle. Legibility now
            // comes from a soft radial darkening that has no visible edge.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        brush = Brush.radialGradient(
                            colors = listOf(Color.Black.copy(alpha = 0.55f), Color.Transparent)
                        ),
                        shape = CircleShape
                    )
            )
            Icon(
                imageVector = PaperInkIcons.Downloaded,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(PaperInkIconSizes.Inline)
            )
        }

        OfflineState.PARTIAL -> Surface(
            shape = RoundedCornerShape(AppDimens.RadiusXs),
            // Text needs a solid backing, but no ring around it either.
            color = AppBadgeScrim,
            modifier = modifier.testTag("library_offline_badge_${book.book.id}")
        ) {
            Text(
                text = stringResource(
                    R.string.offline_partial_badge_compact,
                    downloadCount?.downloaded ?: 0,
                    downloadCount?.total ?: 0
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
            )
        }

        OfflineState.NONE -> Unit
    }
}

/**
 * spec-52 US28 (#1174) — the visible «Покинуто» mark of a book the listener
 * said they are not coming back to.
 *
 * It is the canonical non-interactive [MetadataChip], exactly like the
 * neighbouring provenance chip: a badge states a fact about the card, and the
 * screen reader announces it through the card's own state description (the
 * card clears its descendants' semantics), so the badge needs no touch target
 * of its own — cancel lives on the book page's ⋮ item.
 */
@Composable
private fun LibraryAbandonedBadge(bookId: String, modifier: Modifier = Modifier) {
    MetadataChip(
        text = stringResource(R.string.library_abandoned_badge),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary),
        modifier = modifier.testTag("library_abandoned_badge_$bookId")
    )
}

/**
 * The honest a11y state of a library entry: progress + offline/online + source
 * + the availability verdict of a problem Work (ADR-0042 §1).
 */
@Composable
private fun libraryEntryStateDescription(
    book: LibraryBook,
    availability: AvailabilityView?
): String {
    val progressState = if (book.totalDurationSeconds > 0L) {
        stringResource(
            R.string.a11y_library_progress,
            (book.percent * 100f).roundToInt(),
            formatRemainingTime(book.remainingSeconds, stringRemainingTimeUnits())
        )
    } else {
        stringResource(R.string.a11y_library_progress_unknown)
    }
    val sourceAvailability = when {
        book.isLocal -> stringResource(R.string.a11y_library_local)
        book.book.isDownloaded -> stringResource(R.string.a11y_library_offline)
        else -> stringResource(R.string.a11y_library_online)
    }
    // spec-46 T08 (#569) — a local book already says «Локальна книга»; repeating
    // the source registry's own «Локальна» right after both duplicated it for
    // TalkBack and leaked UK chrome into the EN run.
    val sourceState = book.sourceName
        .takeIf { it.isNotBlank() && !book.isLocal }
        ?.let { stringResource(R.string.a11y_library_source, it) }
    return listOfNotNull(
        progressState,
        sourceAvailability,
        sourceState,
        availabilityLabel(availability)
    ).joinToString(". ")
}

private fun availabilitySupportsRecheck(availability: AvailabilityView?): Boolean =
    when (availability?.status) {
        null, AvailabilityStatus.CHECKING, AvailabilityStatus.FOUND -> false
        AvailabilityStatus.NOT_FOUND, AvailabilityStatus.REFUSED -> true
    }

/**
 * The unified book card (wayfinder #39): cover, title, author, series+volume,
 * progress, remaining time, download status and a small source badge. The
 * [grid] flag switches between the compact row (list view) and the cover-first
 * tile (grid view) — one card for the whole library, wherever the book lives.
 */
@Composable
fun LibraryBookCard(
    book: LibraryBook,
    grid: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    availability: com.slukhayka.audiobooks.data.availability.AvailabilityView? = null,
    onRecheck: (() -> Unit)? = null,
    downloadCount: com.slukhayka.audiobooks.data.db.BookDownloadCount? = null,
    /** Spec-53 T3 — the submission awaits its real playback verdict. */
    awaitingPlayback: Boolean = false,
    /** Spec-53 T5 — a TG card waits for a direct source (the preview has no audio). */
    watchingSource: Boolean = false,
    /** Spec-53 T12 — the real verdict landed, the day's budget had not. */
    deferredPublication: Boolean = false,
    /** #837 — the honest moderation badge of MY submission of this book. */
    submissionBadge: SubmissionBadge = SubmissionBadge.NONE,
    /** spec-52 US28 (#1174) — the stored «Покинуто» mark of this book. */
    abandoned: Boolean = false,
    /** Spec-53 T3 — badge tap: open the book and start playing it. */
    onListenNow: (() -> Unit)? = null
) {
    // #1174 — the mark is shown (and spoken) only while it is LIVE: a finished
    // book never reads as abandoned, even while its stored pass still says so.
    val showAbandoned = AbandonBookPolicy.markIsLive(abandoned, book.isCompleted)
    val author = book.book.displayAuthor
    val description = if (author.isBlank()) {
        book.book.title
    } else {
        stringResource(
            com.slukhayka.audiobooks.R.string.a11y_library_entry_description,
            book.book.title,
            author
        )
    }
    // #837 — the moderation badge is SPOKEN, not just seen: the card clears
    // its descendants' semantics, so the honest state must ride the card's own
    // state description next to the offline state.
    val badgeState = if (submissionBadge != SubmissionBadge.NONE) {
        stringResource(submissionBadgeRes(submissionBadge))
    } else {
        null
    }
    val abandonedState = if (showAbandoned) stringResource(R.string.library_abandoned_badge) else null
    val state = listOfNotNull(
        libraryEntryStateDescription(book, availability).takeIf { it.isNotBlank() },
        abandonedState,
        badgeState
    ).joinToString(", ")
    val openLabel = stringResource(
        com.slukhayka.audiobooks.R.string.a11y_library_open_book,
        book.book.title
    )
    val recheckLabel = stringResource(
        com.slukhayka.audiobooks.R.string.a11y_library_recheck_sources,
        book.book.title
    )
    val recheck = if (availabilitySupportsRecheck(availability)) onRecheck else null
    val performOpen = onClick
    // UI (v1.5 review): the card BODY is one contextual action (unchanged
    // a11y contract), and the two actions a listener uses most — play now and
    // see the offline state — are real sibling nodes next to it, inside the
    // same surface. A card that swallowed its own play button would leave that
    // shortcut unreachable for TalkBack.
    val paperInk = com.slukhayka.audiobooks.ui.theme.LocalPaperInkDesign.current
    Card(
        modifier = (if (grid) modifier else Modifier)
            .fillMaxWidth()
            .clip(if (paperInk && !grid) RoundedCornerShape(0.dp) else MaterialTheme.shapes.medium),
        colors = CardDefaults.cardColors(
            // List rows and grid tiles are paper surfaces in the direction;
            // the legacy schemes keep their tonal container.
            containerColor = if (paperInk) {
                Color.Transparent
            } else {
                MaterialTheme.colorScheme.surfaceContainer
            }
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        if (grid) {
            Box(
                modifier = Modifier
                    .focusProperties { canFocus = true }
                    .clickable(onClick = performOpen)
                    .testTag("library_book_item_${book.book.id}")
                    .clearAndSetSemantics {
                        contentDescription = description
                        stateDescription = state
                        role = Role.Button
                        onClick(label = openLabel) {
                            performOpen()
                            true
                        }
                        if (recheck != null) {
                            customActions = listOf(
                                CustomAccessibilityAction(recheckLabel) {
                                    recheck()
                                    true
                                }
                            )
                        }
                    }
            ) {
                LibraryBookGridContent(book, availability, recheck, downloadCount, showAbandoned)
            }
        } else {
            // F30a — the list form is ONE canonical row that owns its whole
            // interaction area: no sibling spacer after the clickable block,
            // so #1165's "the press indication is the row" holds for the cover
            // row too (the geometry is pinned by
            // `LibraryListRowInteractionBoundsTest`).
            Box(
                modifier = modifier
                    .fillMaxWidth()
                    // Route-return focus must also work on touch-only devices.
                    .focusProperties { canFocus = true }
                    .clickable(onClick = performOpen)
                    .testTag("library_book_item_${book.book.id}")
                    .clearAndSetSemantics {
                        contentDescription = description
                        stateDescription = state
                        role = Role.Button
                        onClick(label = openLabel) {
                            performOpen()
                            true
                        }
                        if (recheck != null) {
                            customActions = listOf(
                                CustomAccessibilityAction(recheckLabel) {
                                    recheck()
                                    true
                                }
                            )
                        }
                    }
            ) {
                    // v1.4 E3 (ADR-0033): the library list row IS the canonical
                    // BookRow — #569 deleted the old library row wrapper (the
                    // library's own sixth row style) and moved its only consumer
                    // here, so the row is built by the canonical component
                    // directly. The card's own a11y contract (the contract tag,
                    // content/state description, role) still rides on the Box
                    // above; the row only carries the visuals.
                    BookRow(
                        title = book.book.title,
                        book = book.book,
                        author = book.book.displayAuthor.takeIf { it.isNotBlank() },
                        // The series line is a known fact about the edition, so it
                        // rides the stats slot (label line under the author).
                        stats = librarySeriesLabel(book),
                        progress = book.percent,
                        // F30a — the same tag the dense row carried, so the two
                        // suites that use it as the "this is the LIST, not a
                        // one-column grid of tiles" marker keep their anchor
                        // (LibraryGridBreakpointTest, LibraryUnknownDurationTest).
                        progressTestTag = "library_row_progress_${book.book.id}",
                        // A named row gives its title a `${tag}_title` test
                        // tag inside BookRow; the geometry test uses it instead
                        // of a text query, which also matches the cover's
                        // fallback title now that the cover is back.
                        testTag = "library_book_row_${book.book.id}",
                        coverBadge = {
                            LibraryCoverOfflineBadge(
                                book = book,
                                downloadCount = downloadCount,
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(3.dp)
                            )
                        },
                        trailing = {
                            val percent = book.knownPercent
                            if (percent != null && LocalDensity.current.fontScale < 1.5f) {
                                Text(
                                    text = stringResource(R.string.listen_progress_percent, percent),
                                    style = PaperInkType.Micro,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 6.dp),
                                )
                            }
                            Icon(
                                PaperInkIcons.ChevronRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(PaperInkIconSizes.Inline),
                            )
                        },
                        footnoteInColumn = true,
                        badges = {
                            // spec-52 US28 (#1174) — the state badge leads: it
                            // says where the book stands, provenance follows.
                            if (showAbandoned) {
                                LibraryAbandonedBadge(book.book.id)
                                Spacer(modifier = Modifier.width(AppDimens.SpaceXs))
                            }
                            // C4: the canonical provenance chip — the local
                            // SourceBadge was a pixel-duplicate of
                            // MetadataChip(source=…).
                            librarySourceName(book)?.let { MetadataChip(source = it) }
                            if (awaitingPlayback && onListenNow != null) {
                                Spacer(modifier = Modifier.width(AppDimens.SpaceXs))
                                Text(
                                    text = stringResource(com.slukhayka.audiobooks.R.string.submission_awaiting_badge),
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    softWrap = false,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .clickable(onClick = onListenNow)
                                        .testTag("submission_awaiting_badge_${book.book.id}")
                                )
                            }
                            if (watchingSource) {
                                // Spec-53 T5 — an honest badge on the TG card: no
                                // audio yet, a direct source is being watched for
                                // (spec-49 reports it).
                                Spacer(modifier = Modifier.width(AppDimens.SpaceXs))
                                Text(
                                    text = stringResource(R.string.submission_watching_source),
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    softWrap = false,
                                    // F4 — text, so the text role; `tertiary` is the graphic lamp.
                                    color = PaperInkColors.lampText,
                                    modifier = Modifier.testTag("submission_watching_badge_${book.book.id}")
                                )
                            }
                            if (deferredPublication) {
                                // Spec-53 T12 — the copy really played; the day's
                                // budget was gone, so the publication is promised
                                // for tomorrow instead of being refused. No second
                                // playback will be needed.
                                Spacer(modifier = Modifier.width(AppDimens.SpaceXs))
                                Text(
                                    text = stringResource(R.string.submission_deferred_publication_badge),
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    softWrap = false,
                                    color = MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.testTag("submission_deferred_publication_badge_${book.book.id}")
                                )
                            }
                            if (submissionBadge != SubmissionBadge.NONE) {
                                // #837 — the honest state of MY submission of this
                                // book: a queued candidate, an approved
                                // publication, or the curator's rejection. Never a
                                // promise, never before the fact.
                                Spacer(modifier = Modifier.width(AppDimens.SpaceXs))
                                Text(
                                    text = stringResource(submissionBadgeRes(submissionBadge)),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = when (submissionBadge) {
                                        SubmissionBadge.REJECTED -> MaterialTheme.colorScheme.error
                                        // F4 — the amber cue as TEXT: `tertiary` is the
                                        // graphic Lamp (3:1), 11 sp on paper measured
                                        // 3.80:1; lampText is the readable amber.
                                        SubmissionBadge.IN_SHARED_BASE -> PaperInkColors.lampText
                                        else -> MaterialTheme.colorScheme.secondary
                                    },
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier
                                        .wrapContentWidth()
                                        .testTag(
                                            "submission_badge_${submissionBadge.name.lowercase()}_${book.book.id}"
                                        )
                                )
                            }
                            // #397 — the offline state (cloud / «7 із 12») is not a
                            // title badge any more: it rides next to the play
                            // action, where it can never be pushed off-screen by a
                            // long title.
                        },
                        footnote = {
                            availabilityLabel(availability)?.let { label ->
                                // ADR-0042 §1 — the honest availability state of a
                                // problem Work, under the progress hairline; a
                                // clean Work has none. Spec-56 T2: a tap asks for
                                // a fresh, bounded re-check.
                                LibraryAvailabilityStatus(
                                    label = label,
                                    style = MaterialTheme.typography.labelSmall,
                                    bookId = book.book.id,
                                    onRecheck = recheck,
                                    modifier = Modifier.padding(bottom = AppDimens.SpaceXs)
                                )
                            }
                            // Always rendered, so every row is the same height: an
                            // unknown duration shows the honest «—» instead of a
                            // missing line.
                            Text(
                                text = stringResource(
                                    R.string.library_remaining,
                                    formatRemainingTime(book.remainingSeconds, stringRemainingTimeUnits())
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                modifier = Modifier.padding(bottom = AppDimens.SpaceXs)
                            )
                        }
                    )
            }
        }
    }
}

@Composable
private fun LibraryAvailabilityStatus(
    label: String,
    style: TextStyle,
    bookId: String,
    onRecheck: (() -> Unit)?,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE
) {
    val color = if (onRecheck != null) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val actionModifier = if (onRecheck != null) {
        Modifier
            .sizeIn(minWidth = AppDimens.MinTouchTarget)
            .testTag("availability_recheck_$bookId")
            .clip(MaterialTheme.shapes.small)
            .clickable(role = Role.Button, onClick = onRecheck)
    } else {
        Modifier
    }
    Row(
        modifier = modifier.heightIn(min = 32.dp).then(actionModifier),
        horizontalArrangement = Arrangement.spacedBy(AppDimens.SpaceXs, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (onRecheck != null) {
            Icon(
                imageVector = PaperInkIcons.Refresh,
                contentDescription = null,
                modifier = Modifier.size(PaperInkIconSizes.Inline),
                tint = color
            )
        }
        Text(
            text = label,
            style = style,
            color = color,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun LibraryBookGridContent(
    book: LibraryBook,
    availability: com.slukhayka.audiobooks.data.availability.AvailabilityView? = null,
    onRecheck: (() -> Unit)? = null,
    downloadCount: com.slukhayka.audiobooks.data.db.BookDownloadCount? = null,
    /** spec-52 US28 (#1174) — the live «Покинуто» mark of this book. */
    abandoned: Boolean = false
) {
    val paperInk = com.slukhayka.audiobooks.ui.theme.LocalPaperInkDesign.current
    Column {
        Box {
            BookCoverImage(
                book = book.book,
                semantics = BookCoverSemantics.Decorative,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(if (paperInk) 2f / 3f else 3f / 4f),
                contentScale = ContentScale.Crop
            )
            LibraryCoverOfflineBadge(
                book = book,
                downloadCount = downloadCount,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(3.dp)
            )
            // #1174 — on a tile the mark rides the artwork, opposite the
            // offline marker: the row under the progress bar holds exactly one
            // reserved line and a badge there would squeeze the provenance chip.
            if (abandoned) {
                LibraryAbandonedBadge(
                    bookId = book.book.id,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(3.dp)
                )
            }
        }
        // UI (v1.5 review, on-device): every tile reserves the SAME slots, so a
        // shelf or a grid row has one height instead of a ragged staircase.
        // A tile shorter than its neighbour looked like a bug, not like a book
        // with less metadata. What varies now is only the text inside a slot.
        Column(modifier = Modifier.padding(if (paperInk) 12.dp else 10.dp)) {
            Text(
                text = book.book.title,
                style = if (paperInk) {
                    PaperInkType.Meta.copy(fontWeight = FontWeight.SemiBold)
                } else {
                    MaterialTheme.typography.titleSmall
                },
                color = MaterialTheme.colorScheme.onSurface,
                minLines = 2,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                // An empty string still occupies its line — that is the point.
                text = book.book.displayAuthor,
                style = if (paperInk) PaperInkType.Micro else MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = librarySeriesLabel(book).orEmpty(),
                style = if (paperInk) PaperInkType.Micro else MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(6.dp))
            // #1187 — an unknown book length must not be drawn as a bar. At
            // `percent == 0f` an empty track reads exactly like "nothing
            // listened", while the same tile's a11y description says the
            // duration is unknown. The slot stays reserved either way, so the
            // provenance chip below does not jump.
            if (book.knownPercent != null) {
                // The tag lives on a WRAPPER: `clearAndSetSemantics` below clears
                // the bar's own semantics, so a tag placed on the indicator is
                // invisible to the test tree — and the absence test would then
                // pass for the wrong reason (#1187 review).
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .testTag("library_tile_progress_${book.book.id}")
                ) {
                    LinearProgressIndicator(
                        progress = { book.percent },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(AppDimens.RadiusProgress))
                            .clearAndSetSemantics { },
                        color = if (paperInk) {
                            MaterialTheme.colorScheme.tertiary
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                        trackColor = MaterialTheme.colorScheme.outlineVariant,
                        // #292 carried to the shelf: the M3 stop dot read as a stray
                        // amber marker crowding the provenance chip right below it
                        // (device review, 2026-09-16).
                        drawStopIndicator = {}
                    )
                }
            } else {
                Spacer(modifier = Modifier.height(4.dp))
            }
            // The provenance chip sits directly under this bar. 4 dp merged
            // the two amber elements into one smudge; the chip needs air.
            Spacer(modifier = Modifier.height(10.dp))
            // One reserved line: the verdict of a problem Work, or the source.
            // The remaining time lives in the list rows — on a 124 dp tile it
            // only ellipsised into noise.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 20.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                availabilityLabel(availability)?.let { label ->
                    LibraryAvailabilityStatus(
                        label = label,
                        style = if (paperInk) PaperInkType.Micro else MaterialTheme.typography.labelSmall,
                        bookId = book.book.id,
                        onRecheck = onRecheck,
                        modifier = Modifier.weight(1f),
                        maxLines = 1
                    )
                }
                // C4: the canonical provenance chip (the local SourceBadge
                // was a pixel-duplicate of MetadataChip(source=…)).
                librarySourceName(book)?.let { name ->
                    // Keep the retry target usable when the brand is wide at larger font scales.
                    val chipModifier = if (onRecheck != null) Modifier.weight(1f, fill = false) else Modifier
                    MetadataChip(modifier = chipModifier, source = name)
                }
                // #397 — the offline marker rides the artwork (LibraryCoverOfflineBadge).
            }
        }
    }
}

// #1168 — the three numbers are calendar-date arithmetic over verified
// milliseconds, not row counts: `take(7)` here read as «сім останніх днів»
// while silently bridging a silence, and nothing outside a composable could
// see it. The decision now lives in `ListeningStatsSummary`, pinned by a pure
// test; `today` is an argument so the snapshot golden does not read the wall
// clock.
@Composable
fun ListeningStatsCard(
    listeningStats: List<com.slukhayka.audiobooks.data.db.ListeningStatEntity>,
    totalBooks: Int,
    today: java.time.LocalDate = java.time.LocalDate.now(),
    compact: Boolean = false,
) {
    val summary = ListeningStatsSummary.of(listeningStats, today)
    if (compact) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 20.dp),
        ) {
            Text(
                text = listeningDuration(summary.weekMillis),
                style = PaperInkType.ScreenTitle,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.listening_last_week),
                style = PaperInkType.Meta,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(20.dp))
            ListeningWeekChart(today, summary.dailyMillis)
        }
        return
    }
    val todayMinutes = summary.todayMillis / 60_000L

    val weekHours = String.format(java.util.Locale.US, "%.1f", summary.weekMillis / 3_600_000.0)

    val streakDays = summary.streakDays

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp)
    ) {
        Text(
            text = stringResource(R.string.lib_stats_heading),
            style = PaperInkType.Heading.Section,
            color = MaterialTheme.colorScheme.onSurface
        )

        Spacer(modifier = Modifier.height(16.dp))

        ListeningWeekChart(today, summary.dailyMillis)
        Spacer(modifier = Modifier.height(16.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            StatItemCard(
                title = stringResource(R.string.lib_stats_today),
                value = stringResource(R.string.lib_stats_today_value, todayMinutes),
                icon = Icons.Outlined.Today,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f)
            )
            StatItemCard(
                title = stringResource(R.string.lib_stats_week),
                value = stringResource(R.string.lib_stats_week_value, weekHours),
                icon = Icons.Outlined.DateRange,
                color = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            StatItemCard(
                title = stringResource(R.string.lib_stats_streak),
                value = stringResource(R.string.lib_stats_streak_value, streakDays),
                icon = PaperInkIcons.Flame,
                color = AppStatStreak,
                modifier = Modifier.weight(1f)
            )
            StatItemCard(
                title = stringResource(R.string.lib_stats_total),
                value = stringResource(R.string.lib_stats_total_value, totalBooks),
                icon = PaperInkIcons.Book,
                color = AppStatLibrary,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun listeningDuration(millis: Long): String = when {
    millis <= 0L -> stringResource(R.string.lib_stats_today_value, 0L)
    millis < 60_000L -> stringResource(R.string.listen_elapsed_seconds, millis / 1_000L)
    else -> formatRemainingTime(millis / 1_000L, stringRemainingTimeUnits())
}

@Composable
private fun ListeningWeekChart(today: java.time.LocalDate, dailyMillis: List<Long>) {
    val peak = (dailyMillis.maxOrNull() ?: 0L).coerceAtLeast(60_000L)
    val accent = MaterialTheme.colorScheme.primary
    val muted = MaterialTheme.colorScheme.onSurface.copy(alpha = .14f)
    val bars = Brush.verticalGradient(listOf(accent, accent.copy(alpha = .22f)))
    val empty = androidx.compose.ui.graphics.SolidColor(muted)
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Bottom,
    ) {
        dailyMillis.forEachIndexed { index, millis ->
            val day = today.minusDays((dailyMillis.lastIndex - index).toLong()).dayOfWeek
            val duration = listeningDuration(millis)
            val label = day.getDisplayName(java.time.format.TextStyle.FULL, locale)
            Column(
                modifier = Modifier.weight(1f).clearAndSetSemantics {
                    contentDescription = "$label, $duration"
                },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    Modifier.width(22.dp)
                        .height((84.dp * (millis.toFloat() / peak)).coerceAtLeast(if (millis > 0) 7.dp else 3.dp))
                        .background(if (millis > 0) bars else empty, CircleShape)
                )
                Text(
                    text = day.getDisplayName(java.time.format.TextStyle.SHORT, locale),
                    style = PaperInkType.Micro,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
fun StatItemCard(
    title: String,
    value: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    color: Color,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier
            .clip(RoundedCornerShape(AppDimens.RadiusPanel))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(AppDimens.RadiusPanel)),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            horizontalAlignment = Alignment.Start
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(PaperInkIconSizes.Header)
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = title,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun GlobalBookmarkItem(
    bookmark: BookmarkEntity,
    bookTitle: String,
    onJumpClick: () -> Unit,
    onDeleteClick: () -> Unit
) {
    val bookmarkTime = MainViewModel.formatTime(bookmark.timestampSeconds)
    val jumpLabel = stringResource(
        com.slukhayka.audiobooks.R.string.a11y_library_jump_bookmark,
        bookTitle,
        bookmark.chapterTitle,
        bookmarkTime
    )
    val deleteLabel = stringResource(
        com.slukhayka.audiobooks.R.string.a11y_library_delete_bookmark,
        bookTitle,
        bookmark.chapterTitle,
        bookmarkTime
    )
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(AppDimens.RadiusCardLg))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(AppDimens.RadiusCardLg)),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = PaperInkIcons.Bookmark,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.size(PaperInkIconSizes.Header)
            )

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = bookTitle,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = bookmark.chapterTitle,
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    // Spec-27 (#204): «На 2:35:44: …» — never EN «At».
                    text = stringResource(
                        R.string.lib_bookmark_at,
                        MainViewModel.formatTime(bookmark.timestampSeconds),
                        bookmark.note
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            IconButton(
                onClick = onJumpClick,
                modifier = Modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .semantics { contentDescription = jumpLabel }
                    .testTag("bookmark_jump_${bookmark.id}")
            ) {
                Icon(
                    imageVector = PaperInkIcons.Play,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
            }

            IconButton(
                onClick = onDeleteClick,
                modifier = Modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .semantics { contentDescription = deleteLabel }
                    .testTag("bookmark_delete_${bookmark.id}")
            ) {
                Icon(
                    imageVector = PaperInkIcons.Trash,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

/**
 * Spec-27 (#184) BUG-001 — the destructive-action confirm: deletes every
 * downloaded file, quoting the exact scope (book count + bytes) so the
 * listener knows what is about to happen. The confirm button is the error
 * color (the destructive tone, never a neutral primary); dismissing leaves
 * every file untouched. Extracted so the dialog is snapshot-testable without
 * a [MainViewModel].
 */
@Composable
fun ClearCacheConfirmDialog(
    bookCount: Int,
    bytes: Long,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val title = stringResource(R.string.storage_delete_dialog_title)
    val resources = LocalContext.current.resources
    val confirmFocusRequester = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier
            .testTag("clear_cache_dialog")
            .accessibilityPane(title),
        title = {
            LaunchedEffect(Unit) {
                withFrameNanos { }
                confirmFocusRequester.requestFocus()
            }
            Text(
                title,
                modifier = Modifier
                    .focusRequester(confirmFocusRequester)
                    .focusable()
                    .testTag("clear_cache_dialog_heading")
                    .semantics { heading() }
            )
        },
        text = { Text(clearCacheConfirmText(bookCount, bytes, resources)) },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("clear_cache_confirm")
            ) {
                Text(stringResource(R.string.action_delete))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

@Composable
private fun ImportPreviewWithSummary(
    books: List<PlannedBook>,
    content: @Composable BoxScope.() -> Unit
) {
    val (newBooks, attachments) = books.partition { it.mergedIntoBookId == null }
    val summary = buildList {
        if (newBooks.size == 1) {
            val chapters = newBooks.single().chapters.size
            add(pluralStringResource(R.plurals.import_add_one_book_chapters, chapters, chapters))
        } else if (newBooks.isNotEmpty() || attachments.isEmpty()) {
            add(pluralStringResource(R.plurals.import_add_books, newBooks.size, newBooks.size))
        }
        for (group in attachments.groupBy { it.mergedIntoBookId }.values) {
            val chapters = group.sumOf { it.chapters.size }
            val title = group.first().suggestion?.existingTitle ?: stringResource(R.string.lib_import_existing_book)
            add(pluralStringResource(R.plurals.lib_import_attach_chapters, chapters, chapters, title))
        }
    }
    Column {
        Box(modifier = Modifier.weight(1f, fill = false), content = content)
        Text(
            text = summary.joinToString("\n"),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
                .heightIn(max = 96.dp)
                .verticalScroll(rememberScrollState())
                .semantics { liveRegion = LiveRegionMode.Polite }
        )
    }
}

/**
 * The smart-import preview dialog (wayfinder #29): scan → plan → confirm →
 * apply. Shows the planned books (grouping + natural order) and the #54
 * merge suggestions as review rows — the plan is pure data, nothing is
 * written until [onConfirm]. Dismissing leaves zero trace.
 */
@Composable
fun ImportPreviewDialog(
    preview: com.slukhayka.audiobooks.ui.MainViewModel.ImportPreviewState,
    onAcceptMerge: (String) -> Unit,
    onRejectMerge: (String) -> Unit,
    onReorderChapters: (String, List<Int>) -> Unit,
    onEditBookTitle: (String, String) -> Unit,
    // #1052 — the listener's answer to «що означає вибрана тека?».
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    onSplitBook: (String, Int) -> Unit = { _, _ -> },
    onEditBookMetadata: (String, com.slukhayka.audiobooks.data.imports.PlannedBook) -> Unit = { id, book -> onEditBookTitle(id, book.title) },
    onFolderGroupingChange: (com.slukhayka.audiobooks.data.imports.LocalFolderGrouping) -> Unit = {},
    onMergePlannedBooks: (String, String) -> Unit = { _, _ -> }
) {
    val folder = preview.plan.source as? SourceRef.Folder
    val hasRootFiles = preview.plan.books.any { book -> book.chapters.any { it.file.parentFolder.isNullOrBlank() } }
    val headingFocusRequester = remember { FocusRequester() }
    // #1049 — which planned book the rename field is open for, if any.
    var renamingBookId by remember { mutableStateOf<String?>(null) }
    var lastEditingBookId by remember { mutableStateOf<String?>(null) }
    val editFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    val groupingFocusRequesters = remember { mutableMapOf<LocalFolderGrouping, FocusRequester>() }
    val resetHeadingFocusRequester = remember { FocusRequester() }
    var pendingGrouping by remember { mutableStateOf<LocalFolderGrouping?>(null) }
    var lastGroupingMode by remember { mutableStateOf<LocalFolderGrouping?>(null) }
    var mergingBookId by remember { mutableStateOf<String?>(null) }
    var lastMergingBookId by remember { mutableStateOf<String?>(null) }
    val mergeFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    val mergeHeadingFocusRequester = remember { FocusRequester() }
    val applying = preview.applying
    if (renamingBookId == null && pendingGrouping == null && mergingBookId == null) AlertDialog(
        // #1242 — while the confirmed write is in flight, closing the window is
        // not a cancel: the plan is frozen and the writes are not rolled back.
        onDismissRequest = { if (!applying) onDismiss() },
        modifier = Modifier
            .accessibilityPane(stringResource(R.string.a11y_library_import_preview_pane))
            .testTag("library_import_preview_dialog"),
        title = {
            LaunchedEffect(headingFocusRequester) {
                // The preview window is recreated after editing. Its controls
                // must be attached to this window before focus can return.
                val target = lastGroupingMode?.let { groupingFocusRequesters[it] }
                    ?: mergeFocusRequesters[lastMergingBookId]
                    ?: editFocusRequesters[lastEditingBookId] ?: headingFocusRequester
                withFrameNanos { }
                runCatching { target.requestFocus() }
                withFrameNanos { }
                val restored = runCatching { target.requestFocus() }.getOrDefault(false)
                if (!restored) headingFocusRequester.requestFocus()
                lastEditingBookId = null
                lastGroupingMode = null
                lastMergingBookId = null
            }
            Text(
                stringResource(R.string.a11y_library_import_preview_title),
                modifier = Modifier
                    .focusRequester(headingFocusRequester)
                    .focusable()
                    .semantics { heading() }
                    .testTag("library_import_preview_heading")
            )
        },
        text = {
            ImportPreviewWithSummary(preview.plan.books) {

            val previewScrollState = rememberScrollState()
            val previewAutoScroll = remember {
                ChapterDragAutoScroll(
                    previewScrollState,
                    viewportTop = 0f,
                    viewportBottom = 0f,
                    edgePx = 72f,
                    stepPx = 48f
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .onGloballyPositioned { coordinates ->
                        val bounds = coordinates.boundsInWindow()
                        previewAutoScroll.update(bounds.top, bounds.bottom)
                    }
                    .verticalScroll(previewScrollState)
            ) {
                Text(
                    text = stringResource(R.string.lib_import_preview_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (preview.retryable) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.lib_import_retry_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("library_import_preview_retry_body")
                    )
                }
                if (folder != null && hasRootFiles) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        if (folder.displayName.isNullOrBlank()) stringResource(R.string.lib_import_folder_unknown)
                        else stringResource(R.string.lib_import_folder_name, folder.displayName),
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(stringResource(R.string.lib_import_folder_grouping_hint), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Column(Modifier.fillMaxWidth().selectableGroup()) {
                        LocalFolderGrouping.entries.forEach { mode ->
                            Row(
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                    .focusRequester(groupingFocusRequesters.getOrPut(mode) { FocusRequester() })
                                    .focusProperties { canFocus = true }
                                    .selectable(selected = folder.grouping == mode, role = Role.RadioButton,
                                        onClick = {
                                            if (folder.grouping != mode) {
                                                if (ImportPlanner.groupingChangeDiscardsCorrections(preview.plan)) {
                                                    lastGroupingMode = mode
                                                    pendingGrouping = mode
                                                } else onFolderGroupingChange(mode)
                                            }
                                        })
                                    .testTag(if (mode == LocalFolderGrouping.ONE_BOOK) "import_folder_grouping_one" else "import_folder_grouping_separate"),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(selected = folder.grouping == mode, onClick = null)
                                Text(stringResource(if (mode == LocalFolderGrouping.ONE_BOOK) R.string.submission_playlist_one_book else R.string.submission_playlist_separate))
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                val untitled = stringResource(R.string.lib_untitled)
                val existingBook = stringResource(R.string.lib_import_existing_book)
                preview.plan.books.forEach { book ->
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = book.title.ifBlank { untitled },
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = pluralStringResource(
                                        R.plurals.lib_import_file_count,
                                        book.chapters.size,
                                        book.chapters.size
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (book.title.isBlank() && book.mergedIntoBookId == null) {
                                Text(stringResource(R.string.lib_import_title_required),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            }
                            val metadata = buildList {
                                if (book.author.isNotBlank()) add(stringResource(R.string.book_detail_author_label, book.author))
                                if (book.narrator.isNotBlank()) add(stringResource(R.string.book_detail_narrator_label, book.narrator))
                                book.seriesTitle?.takeIf { it.isNotBlank() }?.let { series ->
                                    add(if (book.seriesIndex != null) stringResource(R.string.book_detail_series_pill_index, series, book.seriesIndex)
                                        else stringResource(R.string.book_detail_series_pill, series))
                                }
                            }
                            if (metadata.isNotEmpty()) {
                                Text(metadata.joinToString("\n"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            // #1049 / #1052 — the plan is still editable here,
                            // which is the whole point of a preview: the order
                            // the source gave can be wrong (a YouTube playlist
                            // arrives newest-first, #1051) and a folder of
                            // loose files becomes a heap of one-chapter books
                            // (#1052). Both are the listener's call, never a
                            // guess of ours.
                            BookCorrectionRow(
                                book = book,
                                autoScroll = previewAutoScroll,
                                onMoveChapter = { from, to ->
                                    onReorderChapters(
                                        book.id,
                                        movedOrder(book.chapters.size, from, to)
                                    )
                                },
                                onRename = { lastEditingBookId = book.id; renamingBookId = book.id },
                                editFocusRequester = editFocusRequesters.getOrPut(book.id) { FocusRequester() },
                                onSplit = { index -> onSplitBook(book.id, index) }
                            )
                            if (preview.plan.books.size > 1) {
                                TextButton(
                                    onClick = { lastMergingBookId = book.id; mergingBookId = book.id },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                        .focusRequester(mergeFocusRequesters.getOrPut(book.id) { FocusRequester() })
                                        .focusProperties { canFocus = true }
                                        .testTag("import_preview_merge_${book.id}")
                                ) { Text(stringResource(R.string.lib_import_merge_planned)) }
                            }
                            val suggestion = book.suggestion
                            if (suggestion != null && book.mergedIntoBookId == null) {
                                Text(
                                    text = stringResource(
                                        R.string.lib_import_similar,
                                        suggestion.existingTitle,
                                        suggestion.reason
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TextButton(onClick = { onAcceptMerge(book.id) }) {
                                        Text(stringResource(R.string.lib_import_connect))
                                    }
                                    TextButton(onClick = { onRejectMerge(book.id) }) {
                                        Text(stringResource(R.string.lib_import_not_this))
                                    }
                                }
                            } else if (book.mergedIntoBookId != null) {
                                Text(
                                    text = stringResource(
                                        R.string.lib_import_will_merge,
                                        suggestion?.existingTitle ?: existingBook
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    // F4 — body text: the lamp graphic role fails 4.5:1.
                                    color = PaperInkColors.lampText
                                )
                            }
                        }
                    }
                }
            }

                if (applying) {
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.35f))
                            .clickable(enabled = true) { }
                            .testTag("library_import_preview_busy"),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator()
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                enabled = !applying &&
                    preview.plan.books.isNotEmpty() &&
                    preview.plan.books.none { it.title.isBlank() && it.mergedIntoBookId == null },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("library_import_preview_confirm")
            ) {
                Text(
                    if (preview.retryable) {
                        stringResource(R.string.lib_import_retry)
                    } else {
                        stringResource(R.string.submission_preview_add)
                    }
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !applying,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("library_import_preview_cancel")
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )

    mergingBookId?.let { sourceId ->
        AlertDialog(
            onDismissRequest = { mergingBookId = null },
            modifier = Modifier.accessibilityPane(stringResource(R.string.lib_import_merge_choose_title))
                .testTag("import_preview_merge_dialog"),
            title = {
                LaunchedEffect(sourceId) { mergeHeadingFocusRequester.requestFocus() }
                Text(stringResource(R.string.lib_import_merge_choose_title),
                    modifier = Modifier.focusRequester(mergeHeadingFocusRequester).focusable().semantics { heading() })
            },
            text = {
                Column(Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.lib_import_merge_choose_hint), style = MaterialTheme.typography.bodySmall)
                    preview.plan.books.filter { it.id != sourceId }.forEach { target ->
                        TextButton(
                            onClick = {
                                onMergePlannedBooks(sourceId, target.id)
                                lastMergingBookId = null
                                lastEditingBookId = target.id
                                mergingBookId = null
                            },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .testTag("import_preview_merge_target_${target.id}")
                        ) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(target.title.ifBlank { stringResource(R.string.lib_untitled) },
                                    style = MaterialTheme.typography.titleSmall)
                                if (target.author.isNotBlank()) Text(target.author, style = MaterialTheme.typography.bodySmall)
                                Text(pluralStringResource(R.plurals.lib_import_file_count, target.chapters.size, target.chapters.size),
                                    style = MaterialTheme.typography.labelSmall)
                                Text(target.chapters.joinToString("\n") { chapter ->
                                    listOfNotNull(chapter.file.parentFolder?.takeIf { it.isNotBlank() }, chapter.file.fileName).joinToString("/")
                                }, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { mergingBookId = null },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("import_preview_merge_cancel")) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    pendingGrouping?.let { mode ->
        AlertDialog(
            onDismissRequest = { pendingGrouping = null },
            modifier = Modifier.accessibilityPane(stringResource(R.string.lib_import_grouping_reset_title))
                .testTag("import_folder_grouping_reset_dialog"),
            title = {
                LaunchedEffect(mode) { resetHeadingFocusRequester.requestFocus() }
                Text(stringResource(R.string.lib_import_grouping_reset_title),
                    modifier = Modifier.focusRequester(resetHeadingFocusRequester).focusable().semantics { heading() })
            },
            text = { Text(stringResource(R.string.lib_import_grouping_reset_message)) },
            confirmButton = {
                TextButton(onClick = { onFolderGroupingChange(mode); pendingGrouping = null },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.heightIn(min = 48.dp).testTag("import_folder_grouping_reset_confirm")) {
                    Text(stringResource(R.string.lib_import_grouping_reset_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingGrouping = null },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("import_folder_grouping_reset_cancel")) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    renamingBookId?.let { bookId ->
        val book = preview.plan.books.firstOrNull { it.id == bookId }
        if (book != null) {
            com.slukhayka.audiobooks.ui.components.MetadataCorrectionDialog(
                initialTitle = book.title,
                initialAuthor = book.author,
                initialNarrator = book.narrator,
                initialSeriesTitle = book.seriesTitle,
                initialSeriesIndex = book.seriesIndex,
                onSave = { _, _, _, _ -> },
                onSaveWithSeries = { title, author, narrator, series, volume ->
                    onEditBookMetadata(bookId, book.copy(title = title, author = author, narrator = narrator, seriesTitle = series, seriesIndex = volume))
                    renamingBookId = null
                },
                onDismiss = { renamingBookId = null }
            )
        }
    }
}

/**
 * #1049 — the order control for one planned book. Moving a chapter moves it
 * **with its track**: `ImportPlanner.reorderChapters` reorders the planned
 * `chapters` list, and ADR-0007 pairs chapter→track by index, so a change that
 * touched only a title would play the wrong audio (the same reason
 * `LibraryImport.refreshStreamUrl` refuses to heal a reordered page at all).
 *
 * The buttons are the honest minimum for a preview: one step up, one step
 * down. A drag handle would need the whole row to be a drag target inside a
 * bounded, scrolled dialog — arrows say the same thing without a gesture the
 * listener has to discover.
 */
@Composable
private fun BookCorrectionRow(
    book: com.slukhayka.audiobooks.data.imports.PlannedBook,
    autoScroll: ChapterDragAutoScroll?,
    onMoveChapter: (Int, Int) -> Unit,
    onRename: () -> Unit,
    editFocusRequester: FocusRequester,
    onSplit: (Int) -> Unit
) {
    Column(modifier = Modifier.padding(top = 4.dp)) {
        TextButton(
            onClick = onRename,
            modifier = Modifier
                .heightIn(min = 48.dp)
                .focusRequester(editFocusRequester)
                .focusProperties { canFocus = true }
                .testTag("import_preview_rename_${book.id}")
        ) {
            Text(stringResource(R.string.book_detail_correct_metadata))
        }
        if (book.chapters.size > 1) {
            Text(
                text = stringResource(R.string.lib_import_chapter_order),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            val dragDensity = androidx.compose.ui.platform.LocalDensity.current
            book.chapters.forEachIndexed { index, chapter ->
                // #1188 — key by the file identity so a continuing drag
                // follows the CHAPTER, not the list slot.
                key(chapter.file.uri ?: chapter.file.fileName) {
                var dragRowHeightPx by remember { mutableFloatStateOf(with(dragDensity) { 48.dp.toPx() }) }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.onGloballyPositioned { dragRowHeightPx = it.size.height.toFloat() }
                ) {
                    Text(
                        text = "${index + 1}. ${chapter.title.ifBlank { chapter.file.fileName }}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    // #1188 — drag starts only from this handle; the rest of
                    // the row keeps scrolling, and the arrows stay.
                    ChapterDragHandle(
                        index = index,
                        count = book.chapters.size,
                        onMove = onMoveChapter,
                        enabled = true,
                        autoScroll = autoScroll,
                        rowHeightPx = dragRowHeightPx,
                        modifier = Modifier.testTag("import_preview_drag_${book.id}_$index")
                    )
                    TextButton(
                        onClick = { onMoveChapter(index, index - 1) },
                        enabled = index > 0,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("import_preview_up_${book.id}_$index")
                    ) {
                        Text(stringResource(R.string.lib_import_move_up))
                    }
                    TextButton(
                        onClick = { onMoveChapter(index, index + 1) },
                        enabled = index < book.chapters.size - 1,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("import_preview_down_${book.id}_$index")
                    ) {
                        Text(stringResource(R.string.lib_import_move_down))
                    }
                }
                if (index > 0) {
                    TextButton(
                        onClick = { onSplit(index) },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("import_preview_split_${book.id}_$index")
                    ) { Text(stringResource(R.string.lib_import_split_here)) }
                }
                }
            }
        }
    }
}

/**
 * The permutation that moves the chapter at [from] one step toward [to],
 * leaving every other position untouched. Built here so the UI never has to
 * reason about index arithmetic, and so the planner keeps receiving a plain
 * permutation of the CURRENT indices (its own contract).
 */
internal fun movedOrder(size: Int, from: Int, to: Int): List<Int> {
    if (from !in 0 until size || to !in 0 until size || from == to) return List(size) { it }
    val order = MutableList(size) { it }
    val moved = order.removeAt(from)
    order.add(to, moved)
    return order
}

/**
 * #1673 (F3/F4 contrast) — a section heading on «Моє → Збережене».
 *
 * The two headings used to set only a typography style and no `color`, so they
 * inherited `LocalContentColor`. In the Ink theme nothing on that path sets it,
 * so it stayed the default black on a near-black page — the headings were
 * almost invisible (visible in the Paper theme, where black on paper works).
 * The heading now names its role explicitly, and [LibrarySavedHeaderInkTest]
 * pins both the role and an ink snapshot.
 */
@Composable
internal fun LibrarySavedSectionHeader(
    text: String,
    testTag: String,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag(testTag),
    )
}

/**
 * #401 — one bookmarked person row in the Медіатека «Люди» tab.
 * Always bookmarked (this list only shows bookmarked people);
 * long-press toggles notifyEnabled without deleting the bookmark.
 */
@Composable
fun BookmarkedPersonRow(
    displayName: String,
    role: PersonRole,
    notifyEnabled: Boolean,
    onClick: () -> Unit,
    onToggleNotify: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    var showContextMenu by remember { mutableStateOf(false) }
    var currentNotifyEnabled by remember(notifyEnabled) { mutableStateOf(notifyEnabled) }
    // spec-46 T08 (#569) — every label of the row is a resource, so the EN
    // build has no Ukrainian left in the «Збережене» list.
    val stateText = stringResource(
        if (currentNotifyEnabled) R.string.lib_person_state_on else R.string.lib_person_state_off
    )
    val roleText = stringResource(
        if (role == PersonRole.AUTHOR) {
            R.string.lib_person_role_author
        } else {
            R.string.lib_person_role_narrator
        }
    )
    val notifyText = stringResource(
        if (currentNotifyEnabled) R.string.lib_person_notify_on else R.string.lib_person_notify_off
    )

    Box(modifier = modifier) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)
                .defaultMinSize(minHeight = 48.dp)
                .clip(RoundedCornerShape(AppDimens.RadiusCardLg))
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(AppDimens.RadiusCardLg))
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = { showContextMenu = true }
                )
                .semantics(mergeDescendants = true) {
                    stateDescription = stateText
                }
                .testTag("bookmarked_person_${displayName.hashCode()}"),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = PaperInkIcons.Person,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(PaperInkIconSizes.Inline)
                    )
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = displayName,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = roleText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = notifyText,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (currentNotifyEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Icon(
                    imageVector = PaperInkIcons.Bookmark,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(PaperInkIconSizes.Inline)
                )
            }
        }

        DropdownMenu(
            expanded = showContextMenu,
            onDismissRequest = { showContextMenu = false }
        ) {
            DropdownMenuItem(
                text = {
                    Text(
                        stringResource(
                            if (currentNotifyEnabled) {
                                R.string.lib_person_notify_disable
                            } else {
                                R.string.lib_person_notify_enable
                            }
                        )
                    )
                },
                onClick = {
                    currentNotifyEnabled = !currentNotifyEnabled
                    onToggleNotify(currentNotifyEnabled)
                    showContextMenu = false
                }
            )
        }
    }
}

/** #837 — the card badge's honest label. */
private fun submissionBadgeRes(badge: SubmissionBadge): Int = when (badge) {
    SubmissionBadge.PENDING_MODERATION -> R.string.submission_badge_pending_moderation
    SubmissionBadge.IN_SHARED_BASE -> R.string.submission_badge_in_shared_base
    SubmissionBadge.REJECTED -> R.string.submission_badge_rejected
    SubmissionBadge.NONE -> R.string.submission_badge_pending_moderation
}

/** #876 — the per-format label of the reading year. */
@androidx.compose.runtime.Composable
private fun readingFormatLabel(
    format: com.slukhayka.audiobooks.data.entries.ReadingFormat
): String = when (format) {
    com.slukhayka.audiobooks.data.entries.ReadingFormat.AUDIO ->
        stringResource(R.string.lib_format_audio)
    com.slukhayka.audiobooks.data.entries.ReadingFormat.PAPER ->
        stringResource(R.string.manual_add_format_paper)
    com.slukhayka.audiobooks.data.entries.ReadingFormat.EBOOK ->
        stringResource(R.string.manual_add_format_ebook)
}

/** #876 — one active pass with its own value field and two honest actions. */
@androidx.compose.runtime.Composable
private fun ReadingProgressRow(
    pass: com.slukhayka.audiobooks.data.entries.Readthrough,
    onRecord: (Int) -> Unit,
    onFinish: () -> Unit
) {
    var raw by androidx.compose.runtime.saveable.rememberSaveable(pass.id) {
        androidx.compose.runtime.mutableStateOf("")
    }
    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(
            text = stringResource(
                R.string.lib_year_format,
                readingFormatLabel(pass.format),
                pass.units.value
            ),
            style = MaterialTheme.typography.titleSmall
        )
        androidx.compose.foundation.layout.Row(
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = raw,
                onValueChange = { input -> raw = input.filter { it.isDigit() } },
                label = { Text(stringResource(R.string.lib_year_record_hint)) },
                singleLine = true,
                modifier = Modifier
                    .width(160.dp)
                    .testTag("reading_value_${pass.id}")
            )
            Spacer(modifier = Modifier.width(8.dp))
            Button(
                onClick = { raw.toIntOrNull()?.let(onRecord) },
                enabled = raw.toIntOrNull() != null,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("reading_record_${pass.id}")
            ) {
                Text(stringResource(R.string.lib_year_record))
            }
            Spacer(modifier = Modifier.width(8.dp))
            OutlinedButton(
                onClick = onFinish,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("reading_finish_${pass.id}")
            ) {
                Text(stringResource(R.string.lib_year_finish))
            }
        }
    }
}

/**
 * #1286 — the «Мій рік» surface, rendered from the module's ONE state.
 *
 * `Loading` is not the empty state: nothing has been read yet. A first read
 * failure gets an explicit retry instead of the «no finished passes» lie; a
 * later failure keeps the known projection and only adds the retry line. The
 * active passes and the year come from the SAME snapshot, so the list the
 * listener can still move and the goal above it cannot disagree.
 */
@Composable
fun LibraryReadingYearSection(
    state: com.slukhayka.audiobooks.data.entries.ReadingProgressRecorder.State,
    message: String?,
    onRecord: (com.slukhayka.audiobooks.data.entries.Readthrough, Int) -> Unit,
    onFinish: (com.slukhayka.audiobooks.data.entries.Readthrough) -> Unit,
    onRetry: () -> Unit
) {
    when (state) {
        com.slukhayka.audiobooks.data.entries.ReadingProgressRecorder.State.Loading -> {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("reading_year_loading"),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator()
            }
        }

        is com.slukhayka.audiobooks.data.entries.ReadingProgressRecorder.State.Failed -> {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp)
                    .testTag("reading_year_failed"),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                EmptyState(
                    icon = Icons.Outlined.CalendarMonth,
                    title = stringResource(R.string.lib_year_error_title),
                    body = stringResource(R.string.lib_year_error_body)
                )
                Button(
                    onClick = onRetry,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("reading_year_retry")
                ) {
                    Text(stringResource(R.string.feedback_retry))
                }
            }
        }

        is com.slukhayka.audiobooks.data.entries.ReadingProgressRecorder.State.Ready -> {
            val projection = state.projection
            // A successful read with nothing to show keeps the original empty
            // words — this is a real empty library, not a failed read.
            if (projection.year.totalFinished == 0 && projection.active.isEmpty()) {
                EmptyState(
                    icon = Icons.Outlined.CalendarMonth,
                    title = stringResource(R.string.lib_year_empty_title),
                    body = stringResource(R.string.lib_year_empty_body)
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("library_year"),
                    contentPadding = PaddingValues(bottom = AppDimens.SpaceAboveMiniPlayer, top = 8.dp)
                ) {
                    item {
                        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                            Text(
                                text = stringResource(R.string.lib_year_heading, projection.year.year),
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.testTag("reading_year_heading")
                            )
                            Text(
                                text = stringResource(R.string.lib_year_total, projection.year.totalFinished),
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.testTag("reading_year_total")
                            )
                            projection.year.finishedByFormat.toSortedMap().forEach { (format, count) ->
                                Text(
                                    text = stringResource(
                                        R.string.lib_year_format,
                                        readingFormatLabel(format),
                                        count
                                    ),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Text(
                                text = stringResource(R.string.lib_year_rule),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            // #1286 — the honest outcome of the last action, INCLUDING
                            // the refusal and the storage failure; never only a success.
                            if (message != null) {
                                Text(
                                    text = message,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .padding(top = 8.dp)
                                        .testTag("reading_progress_message")
                                )
                            }
                            if (state.refreshFailed) {
                                Text(
                                    text = stringResource(R.string.lib_year_refresh_failed),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier
                                        .padding(top = 8.dp)
                                        .testTag("reading_year_stale")
                                )
                                OutlinedButton(
                                    onClick = onRetry,
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("reading_year_retry")
                                ) {
                                    Text(stringResource(R.string.feedback_retry))
                                }
                            }
                        }
                    }
                    // #876 — the passes still in the listener's hands: ONE journal
                    // record per action, in the format's own unit, and finishing
                    // belongs to that pass alone.
                    items(projection.active, key = { it.id }) { pass ->
                        ReadingProgressRow(
                            pass = pass,
                            onRecord = { value -> onRecord(pass, value) },
                            onFinish = { onFinish(pass) }
                        )
                    }
                }
            }
        }
    }
}

/** #1286 — every mutation outcome has its own words; a refusal is not a success. */
internal fun readingProgressMessageRes(
    result: com.slukhayka.audiobooks.data.entries.ReadingProgressRecorder.Result
): Int = when (result) {
    is com.slukhayka.audiobooks.data.entries.ReadingProgressRecorder.Result.Recorded ->
        R.string.lib_year_recorded
    is com.slukhayka.audiobooks.data.entries.ReadingProgressRecorder.Result.Finished ->
        R.string.lib_year_finished
    is com.slukhayka.audiobooks.data.entries.ReadingProgressRecorder.Result.Failed ->
        R.string.lib_year_save_failed
    is com.slukhayka.audiobooks.data.entries.ReadingProgressRecorder.Result.Refused ->
        when (result.reason) {
            com.slukhayka.audiobooks.data.entries.ReadingProgressRecorder.REASON_UNKNOWN_PASS ->
                R.string.lib_year_refused_unknown
            else -> R.string.lib_year_refused_closed
        }
}

/**
 * #962 — the ceiling the chrome band may take in a wide-and-short window.
 *
 * The band is the ONLY scrollable thing above the list, so it must never be
 * allowed to swallow the window: at this cap a 411 dp landscape window still
 * hands the list most of its height, while the ordinary portrait window is
 * far taller than 280 dp and keeps the plain header + hero + tabs + search +
 * chips stack it always had.
 */
private val ChromeMaxHeight: Dp = 280.dp

/**
 * #1384 — the status strip, PINNED outside the scrolling chrome band.
 *
 * The row used to live inside `libraryChrome`, which sits in a 280 dp
 * `verticalScroll` band (#962). That made the five statuses slide up and down
 * with the rest of the chrome — a horizontal control that visibly moves
 * vertically when the listener scrolls the header, which reads as the row
 * drifting rather than the page scrolling.
 *
 * The row is now rendered by the screen AFTER the chrome band and BEFORE the
 * book list: it never moves vertically, while the horizontal scroll of the
 * chips themselves is unchanged (the half-visible chip at the edge stays the
 * scroll affordance #885/#1165 documented).
 */
@Composable
private fun libraryStatusStrip(
    filter: LibraryFilter,
    onFilterChange: (LibraryFilter) -> Unit,
    scrollState: androidx.compose.foundation.ScrollState,
    filterFocusRequester: FocusRequester,
    onShowFilterSheet: () -> Unit
) {
    // Spec-28 #193 + design guide §6.3: the five one-tap statuses
    // on ONE horizontally scrolled line — never wrapped onto a
    // second row. The rare-filter launcher (Обрані / Локальні /
    // Онлайн) rides the same line and keeps its accent + its own
    // name while active, so a non-default filter stays visible.
    //
    // #1165 — the row itself reveals whichever chip carries the
    // selection (the active status, or this launcher while a rare
    // filter is active). The screen used to scroll the line here,
    // and for every one-tap status that meant «back to the start»:
    // the LAST chip — «Завантажені» when #1165 was filed, «На пристрої»
    // since #1163 — stayed under the right window edge while selected: the
    // #390 defect the #885 redesign brought back.
    val isSheetFilterActive = filter in SHEET_FILTERS
    LibraryStatusRow(
        selected = filter,
        onSelect = onFilterChange,
        scrollState = scrollState,
        trailing = {
            FilterChip(
                selected = isSheetFilterActive,
                onClick = onShowFilterSheet,
                label = {
                    Text(
                        if (isSheetFilterActive) {
                            stringResource(filter.labelRes)
                        } else {
                            stringResource(R.string.lib_filter)
                        }
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = PaperInkIcons.Filter,
                        contentDescription = null,
                        modifier = Modifier.size(FilterChipDefaults.IconSize)
                    )
                },
                shape = CircleShape,
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.onBackground,
                    selectedLabelColor = MaterialTheme.colorScheme.background,
                    containerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = .07f),
                    labelColor = MaterialTheme.colorScheme.onSurface
                ),
                border = FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = isSheetFilterActive,
                    borderColor = MaterialTheme.colorScheme.outlineVariant,
                    selectedBorderColor = Color.Transparent
                ),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .focusRequester(filterFocusRequester)
                    .testTag("library_filter_button")
            )
        }
    )
}

/**
 * #962 — the Library's CHROME: everything above the book list, and nothing
 * else.
 *
 * Extracted from [LibraryScreen] so the wide-and-short (landscape phone)
 * window can put it in its own bounded, scrollable band without a second copy
 * of the header, the year hero, the section switch, the search field, the
 * status chips and the collections blocks. The screen keeps ownership of the
 * state ([yearGoal], [query], [filter], the scroll state and the focus
 * requesters); this composable only draws it, so the portrait path and the
 * landscape path can never drift apart.
 *
 * Collections state comes in as values because the SAME state also drives the
 * full-screen collection pages, which stay in the screen's scope.
 */
@Composable
internal fun libraryChrome(
    activeTab: Int,
    sectionTitleRes: Int,
    query: String,
    onQueryChange: (String) -> Unit,
    filter: LibraryFilter,
    onFilterChange: (LibraryFilter) -> Unit,
    statusRowScrollState: androidx.compose.foundation.ScrollState,
    filterFocusRequester: FocusRequester,
    onShowFilterSheet: () -> Unit,
    onBooks: () -> Unit,
    onShelves: () -> Unit,
    onSaved: () -> Unit,
    libraryBooks: List<LibraryBook>,
    listenerCollections: List<com.slukhayka.audiobooks.data.collections.ListenerCollection>,
    publishedCollections: List<com.slukhayka.audiobooks.data.collections.PublishedCollection>,
    onOpenCollection: (String) -> Unit,
    onOpenPublishedCollection: (String) -> Unit,
    /** Spec-51 (#691) — opens the public-name dialog; the dialog itself lives in the screen. */
    onRenamePseudonym: () -> Unit
) {
    // #885 — the prototype («Нічна бібліотека») switches between
    // «Книги / Полиці / Збережене» with a visible control at the top,
    // instead of hiding two of the three behind the overflow menu.
    // F30b — «Мій рік» no longer opens the screen: the audited chrome was
    // ≈400 dp to the first row and the hero was 97 of it, reporting a count
    // that does not lead anywhere. It now lives in «Статистика» (spec §5), so
    // the books list starts one bar lower and the year is still two taps away.
    if (activeTab == 0) {
        // F30b — tabs + the permanently visible search in ONE band (ADR-0033:
        // no reveal toggle), so the books list starts ≤240 dp from the top.
        LibraryTabsWithSearch(
            booksSelected = true,
            savedSelected = false,
            onBooks = onBooks,
            onShelves = onShelves,
            onSaved = onSaved,
            query = query,
            onQueryChange = onQueryChange
        )
    } else if (activeTab == 1) {
        // The saved section has no search of its own; its tabs stay exactly as
        // before and the books-tab band above is the only search.
        LibrarySectionTabs(
            booksSelected = false,
            savedSelected = true,
            onBooks = onBooks,
            onShelves = onShelves,
            onSaved = onSaved
        )
    }

    if (activeTab != 0) return


    // Spec-51 (#690) — the listener's own collections, right in the
    // Library. Local-first, and honestly empty when there are none.
    MyCollectionsBlock(
        rows = listenerCollections.map { collection ->
            com.slukhayka.audiobooks.ui.screens.collections.MyCollectionRow(
                id = collection.id,
                title = collection.title,
                bookCount = collection.items.size,
                // The cover of the FIRST real item, or null — the
                // block then draws nothing rather than a fake.
                coverUrl = collection.coverBookId
                    ?.let { coverId ->
                        libraryBooks.firstOrNull { it.book.id == coverId }
                            ?.book?.coverImageUrl
                    }
            )
        },
        onOpen = onOpenCollection
    )

    // Spec-51 (#691) — the listener's OWN published collections,
    // read back from the shared store. Rendered ONLY when a shared
    // store is configured (the gate), so an unconfigured build
    // shows no public surface at all.
    com.slukhayka.audiobooks.ui.screens.collections.PublishedCollectionsBlock(
        rows = publishedCollections.map { published ->
            com.slukhayka.audiobooks.ui.screens.collections.PublishedCollectionRow(
                documentId = published.documentId,
                title = published.title,
                bookCount = published.bookIds.size,
                pseudonym = published.pseudonym,
                average = com.slukhayka.audiobooks.data.collections.CollectionRating.average(
                    published.ratingSum,
                    published.ratingCount
                ),
                ratingCount = published.ratingCount,
                hidden = published.hidden
            )
        },
        onOpen = onOpenPublishedCollection,
        onRenamePseudonym = onRenamePseudonym
    )

    // Spec-28 #194: the storage line and «Видалити завантажені
    // файли» moved to the «Завантаження та пам'ять» destination
    // (⋮ overflow) — nothing destructive sits on the main screen.
}

/**
 * #885 — «Мій рік у книжках», now the top of the «Статистика» tab (F30b,
 * #1580/#1617, moved it out of the books list). Reuses the SAME year data the
 * separate year view shows, so the two can never disagree.
 *
 * F28 of the 2026-10-28 device audit (issue #1625): the card was still amber
 * M3 — `primaryContainer` + `displaySmall`. The direction's statistic is a
 * printed INK plate, the same language as the achievements hero panel
 * (`AchievementHeroPanel`): ink stays ink in both app themes because a number
 * that anchors the screen reads as print, not as another tinted card. So
 * `StatXL` (Literata 48/52) carries the finished count, the year uses the
 * lamp TEXT role (`LampNight`: 10.37:1 on the paper plate, 9.28:1 on the ink
 * plate — F4; the 6.2:1 figure is `LampInk` as text on paper, a different
 * pairing that never lands on this plate) and the units use `Meta`.
 *
 * No progress bar: a yearly TARGET does not exist in the domain
 * ([com.slukhayka.audiobooks.data.entries.YearlyReadingGoal] carries only what
 * was finished), so no invented "12".
 */
@Composable
internal fun LibraryYearHero(
    goal: com.slukhayka.audiobooks.data.entries.YearlyReadingGoal
) {
    Surface(
        color = libraryYearPlateColor(inkTheme = isPaperInkInkTheme()),
        contentColor = PaperInkPalette.Chalk,
        shape = RoundedCornerShape(PaperInkDimens.RadiusXl),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("library_year_hero")
    ) {
        Column(modifier = Modifier.padding(PaperInkDimens.SpaceXl)) {
            Text(
                text = stringResource(R.string.lib_year_hero_title, goal.year),
                style = PaperInkType.Label,
                color = PaperInkPalette.LampNight,
                modifier = Modifier.testTag("library_year_hero_title")
            )
            Spacer(modifier = Modifier.height(PaperInkDimens.SpaceSm))
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = goal.totalFinished.toString(),
                    style = PaperInkType.StatXL,
                    color = PaperInkPalette.Chalk,
                    modifier = Modifier.testTag("library_year_hero_count")
                )
                Spacer(modifier = Modifier.width(PaperInkDimens.SpaceMd))
                Text(
                    text = stringResource(R.string.lib_year_hero_units),
                    style = PaperInkType.Meta,
                    color = PaperInkPalette.DustNight,
                    modifier = Modifier
                        .padding(bottom = 2.dp)
                        .testTag("library_year_hero_units")
                )
            }
        }
    }
}

/** #885 — Книги | Полиці | Збережене, the prototype's top-level switch. */
@Composable
// `internal`, not `private`: the tab switcher had NO golden at all, so its
// shape (equal tabs, 48 dp, underline inset 22 % each side) could be changed
// with nothing noticing. Visibility only — no behaviour change.
internal fun LibrarySectionTabs(
    booksSelected: Boolean,
    savedSelected: Boolean,
    onBooks: () -> Unit,
    onShelves: () -> Unit,
    onSaved: () -> Unit,
    modifier: Modifier = Modifier,
    // F30b — the inline tab+search row owns the page padding, so the tabs get
    // zero here; standalone callers keep the historical 16.
    horizontalPadding: Dp = 16.dp,
    topPadding: Dp = 4.dp,
    /** #1627 — 1 in the inline band (must fit), 2 in the two-band fallback. */
    tabLabelMaxLines: Int = 1,
) {
    val items = listOf(
        Triple(stringResource(R.string.lib_section_books), booksSelected, "library_tab_books" to onBooks),
        Triple(stringResource(R.string.lib_section_shelves), !booksSelected && !savedSelected, "library_tab_shelves" to onShelves),
        Triple(stringResource(R.string.lib_section_saved), savedSelected, "library_tab_saved" to onSaved),
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = horizontalPadding, end = horizontalPadding, top = topPadding)
            .selectableGroup(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        items.forEach { (label, selected, action) ->
            // #885 (wave 3) — the prototype's tabs are EQUAL, 48 px tall, with
            // the underline inset 22 % from each side (`:1137-1140`), i.e. 56 %
            // of the tab. The app had wrap-content tabs with no minimum height
            // and a fixed 24 dp underline, so the mark bore no relation to the
            // tab it marked. `weight(1f)` is what makes "equal" true — and it is
            // also what gives the underline a tab width to be a fraction OF.
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag(action.first)
                    .selectable(selected = selected, role = Role.Tab, onClick = action.second)
            ) {
                val paperInk = com.slukhayka.audiobooks.ui.theme.LocalPaperInkDesign.current
                Text(
                    text = label,
                    maxLines = tabLabelMaxLines,
                    overflow = TextOverflow.Ellipsis,
                    style = if (paperInk) {
                        com.slukhayka.audiobooks.ui.theme.PaperInkType.Tab
                    } else {
                        MaterialTheme.typography.titleSmall
                    },
                    color = if (selected) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.padding(vertical = 8.dp)
                )
                Box(
                    modifier = Modifier
                        .height(3.dp)
                        // 22 % inset on each side = 56 % of the tab, centred.
                        .then(
                            if (selected) Modifier.fillMaxWidth(0.56f)
                            else Modifier.width(0.dp)
                        )
                        .background(
                            // Unslop audit 2026-11-01 (U3): the lamp role belongs to
                            // sound, not to navigation. A selected tab is a quiet
                            // action state, so it uses verdigris in both vocabularies;
                            // amber here made «Książki» look like playback next to the
                            // verdigris filter chip right below it.
                            if (selected) MaterialTheme.colorScheme.primary else Color.Transparent
                        )
                )
            }
        }
    }
}
