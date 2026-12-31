package com.slukhayka.audiobooks.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.slukhayka.audiobooks.data.catalog.SourceCatalog
import com.slukhayka.audiobooks.data.catalog.CatalogBook
import com.slukhayka.audiobooks.data.catalog.CatalogPerson
import com.slukhayka.audiobooks.data.db.GenreFacetOption
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.BookmarkEntity
import com.slukhayka.audiobooks.data.db.ChapterEntity
import com.slukhayka.audiobooks.data.db.PersonBookmarkKey
import com.slukhayka.audiobooks.data.db.DownloadState
import com.slukhayka.audiobooks.data.db.PersonRole
import com.slukhayka.audiobooks.data.downloads.OfflineDownloads
import com.slukhayka.audiobooks.data.entries.AbandonBookPolicy
import com.slukhayka.audiobooks.data.entries.LibraryEntries
import com.slukhayka.audiobooks.data.imports.NarrationClaimPolicy
import com.slukhayka.audiobooks.data.listening.ListeningStateStore
import com.slukhayka.audiobooks.data.listening.bookProgress
import com.slukhayka.audiobooks.player.calculateBookListeningTime
import com.slukhayka.audiobooks.data.personbookmarks.PersonBookmarks
import com.slukhayka.audiobooks.data.source.sourceDisplayName
import com.slukhayka.audiobooks.data.source.sourceIdForUrl
import com.slukhayka.audiobooks.data.source.streamOnlyFor
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.ui.icons.PaperInkIcons
import com.slukhayka.audiobooks.ui.icons.PaperInkIconSizes
import com.slukhayka.audiobooks.ui.library.siblingNarrations
import com.slukhayka.audiobooks.ui.MainViewModel
import com.slukhayka.audiobooks.data.reviews.ReviewDeleteResult
import com.slukhayka.audiobooks.data.reviews.ReviewSaveResult
import com.slukhayka.audiobooks.ui.bookPersonPath
import com.slukhayka.audiobooks.ui.reviewWorkIdFor
import com.slukhayka.audiobooks.ui.components.BookmarkDialog
import com.slukhayka.audiobooks.ui.components.paperink.horizonCoverAccent
import androidx.compose.ui.graphics.Color
import com.slukhayka.audiobooks.ui.components.BookCoverImage
import com.slukhayka.audiobooks.ui.components.BookCoverSemantics
import com.slukhayka.audiobooks.ui.components.AppSectionHeader
import com.slukhayka.audiobooks.ui.components.MetadataChip
import com.slukhayka.audiobooks.ui.components.MetadataCorrectionDialog
import com.slukhayka.audiobooks.ui.components.PosterCard
import com.slukhayka.audiobooks.ui.components.RestoreFocusAfterModal
import com.slukhayka.audiobooks.ui.components.accessibilityModalBackground
import com.slukhayka.audiobooks.ui.components.accessibilityPane
import com.slukhayka.audiobooks.ui.displayAuthor
import com.slukhayka.audiobooks.ui.displayNarrator
import com.slukhayka.audiobooks.ui.library.BookPlayState
import com.slukhayka.audiobooks.ui.library.bookPlayState
import com.slukhayka.audiobooks.ui.library.ukPlural
import com.slukhayka.audiobooks.ui.theme.*
import com.slukhayka.audiobooks.ui.screens.bookdetail.*

/**
 * #1628 — what the size line under the book actions may state.
 *
 * The line is a FACT, never a placeholder: when neither the live download
 * progress nor an estimate knows a real byte count, the block is absent.
 * Before this seam the fallback rendered a bare «невідомо» under «Додати до
 * добірки», which reads as a broken label rather than "size not known yet".
 */
internal sealed interface BookDetailSizeLine {
    /** Live/paused download progress; [totalBytes] is absent/0 when unknown. */
    data class Downloading(
        val completedChapters: Int,
        val totalChapters: Int,
        val downloadedBytes: Long,
        val totalBytes: Long?
    ) : BookDetailSizeLine

    /** A pre-download estimate in whole MB. */
    data class Estimated(val mb: Long, val approximate: Boolean) : BookDetailSizeLine

    /** Nothing real to say — the line must not render. */
    data object Hidden : BookDetailSizeLine
}

private const val BYTES_PER_MB = 1024L * 1024L

internal fun bookDetailSizeLine(
    hasBytesProgress: Boolean,
    completedChapters: Int,
    totalChapters: Int,
    downloadedBytes: Long,
    totalBytes: Long?,
    estimatedTotalBytes: Long?,
    estimatedApproximate: Boolean
): BookDetailSizeLine = when {
    hasBytesProgress -> BookDetailSizeLine.Downloading(
        completedChapters = completedChapters,
        totalChapters = totalChapters,
        downloadedBytes = downloadedBytes,
        totalBytes = totalBytes
    )
    // The line speaks in WHOLE megabytes: an estimate below one MB would
    // render as «0 МБ», which is the same kind of non-fact as a bare
    // «невідомо» — hide it (the base branch also required mb > 0).
    estimatedTotalBytes != null && estimatedTotalBytes >= BYTES_PER_MB ->
        BookDetailSizeLine.Estimated(
            mb = estimatedTotalBytes / BYTES_PER_MB,
            approximate = estimatedApproximate
        )
    else -> BookDetailSizeLine.Hidden
}

/**
 * #1628 — the size line's ONE rendering. [BookDetailSizeLine.Hidden] renders
 * NOTHING: the Robolectric test pins the absence, so a future "just show
 * невідомо" fallback cannot slip back in behind the green pure test.
 */
@Composable
internal fun BookDetailSizeText(sizeLine: BookDetailSizeLine) {
    when (sizeLine) {
        is BookDetailSizeLine.Downloading -> {
            val downloadedMb = sizeLine.downloadedBytes / BYTES_PER_MB
            val totalBytes = sizeLine.totalBytes
            val sizeText = if (totalBytes != null && totalBytes > 0L) {
                stringResource(
                    R.string.book_detail_download_progress,
                    sizeLine.completedChapters,
                    sizeLine.totalChapters,
                    downloadedMb,
                    totalBytes / BYTES_PER_MB,
                    (sizeLine.downloadedBytes * 100 / totalBytes).toInt()
                )
            } else {
                stringResource(
                    R.string.book_detail_download_progress_unknown_total,
                    sizeLine.completedChapters,
                    sizeLine.totalChapters,
                    downloadedMb
                )
            }
            Text(
                text = sizeText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp)
            )
        }
        is BookDetailSizeLine.Estimated -> Text(
            text = stringResource(
                R.string.book_detail_file_size,
                stringResource(
                    if (sizeLine.approximate) R.string.book_detail_size_approximate else R.string.book_detail_size_format,
                    sizeLine.mb
                )
            ),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp)
        )
        BookDetailSizeLine.Hidden -> Unit
    }
}

@Composable
internal fun BookDetailTopBar(actions: @Composable RowScope.() -> Unit) {
    // The host has already consumed the status bar. The list can scroll behind this row.
    Box(
        modifier = Modifier.fillMaxWidth().padding(horizontal = PaperInkDimens.SpacePage),
        contentAlignment = Alignment.CenterEnd
    ) {
        Row(
            modifier = Modifier.horizonPanel(RoundedCornerShape(50), filmOpacity = .48f),
            verticalAlignment = Alignment.CenterVertically,
            content = actions
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BookDetailCollectionRow(onAdd: () -> Unit, sizeLine: BookDetailSizeLine) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically
    ) {
        TextButton(
            onClick = onAdd,
            contentPadding = PaddingValues(0.dp),
            modifier = Modifier.heightIn(min = 48.dp).testTag("add_to_collection_open")
        ) {
            Icon(PaperInkIcons.Plus, null, Modifier.size(PaperInkIconSizes.CompactAction))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.book_detail_add_to_collection), style = MaterialTheme.typography.labelLarge)
        }
        BookDetailSizeText(sizeLine)
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun BookDetailScreen(
    viewModel: MainViewModel,
    // ADR-0008 batch 4 (#159): the screen receives the modules it acts on as
    // parameters, wired from the composition root — the injection idiom
    // settled by #154. Bookmark creation, download and the selection flow
    // stay orchestrated by the ViewModel.
    listeningState: ListeningStateStore,
    offlineDownloads: OfflineDownloads,
    // ADR-0011: the screen reads the other rendition cards of the same Work
    // (the «Інші начитки» block) straight from the module.
    libraryEntries: LibraryEntries,
    personBookmarks: PersonBookmarks,
    playerModalVisible: Boolean = false,
    returnFocusOrigin: BookDetailLinkOrigin? = null,
    fullPlayerModalActive: Boolean = false,
    // #1230 — SAF doors live in the composition root (the same place
    // LibraryScreen keeps its pickers); the page only names the book.
    onRecoverAccessFile: (String) -> Unit = {},
    onRecoverAccessFolder: (String) -> Unit = {},
    onChildRouteOpened: (BookDetailLinkOrigin) -> Unit = {},
    onReturnFocusRestored: (BookDetailLinkOrigin) -> Unit = {},
    genreFacets: List<GenreFacetOption> = emptyList(),
    onGenreClick: ((String) -> Unit)? = null,
    onSearchAll: ((String) -> Unit)? = null,
    sourceCatalog: SourceCatalog = viewModel.sourceCatalog,
    onOpenCollectionMember: ((DiscoveryCollectionBook, String?) -> Unit)? = null,
    onHideCompletedChange: (Boolean) -> Unit = {},
) {
    val bookRow by viewModel.selectedBook.collectAsState()
    val book = bookRow?.toAudiobookEntity()
    val chapters by viewModel.selectedBookChapters.collectAsState()
    val bookmarks by viewModel.selectedBookBookmarks.collectAsState()
    val relatedBooks by viewModel.relatedBooks.collectAsState()
    // Spec-25 (#171): the book's series universe — the «Всесвіт» line under
    // the series pill. Null until the lazy resolution cached it (silent).
    val bookUniverse by viewModel.selectedBookUniverse.collectAsState()
    val playerState by viewModel.playerState.collectAsState()
    val downloadingBookId by viewModel.downloadingBookId.collectAsState()
    val downloadMessage by viewModel.downloadMessage.collectAsState()
    // #741: the 4read browser-recovery suggestion is gone; the download
    // failure stays honest text only.

    // Spec-15 T5: what every source carrying the Work says about it.
    val sourceProfiles by viewModel.sourceProfiles.collectAsState()
    // Spec-23 T5: every Edition carrying the Work — the «Джерела» section.
    val bookSources by viewModel.bookSources.collectAsState()
    // #397 — partial-offline counts (badge) and the open book's downloaded
    // chapter indices (per-chapter delete).
    val bookDownloadCounts by viewModel.bookDownloadCounts.collectAsState()
    val downloadedIndices by viewModel.selectedBookDownloadedIndices.collectAsState()

    // #40 decision 1: the favourite toggle lives on the book page itself.
    val favoriteBooks by viewModel.libraryEntries.getFavoriteAudiobooks()
        .collectAsState(initial = emptyList())

    var activeTab by remember { mutableStateOf(0) } // 0 = Chapters, 1 = Bookmarks
    // Spec-51 (#689) — the listener's own collections, read from the local store.
    var showAddToCollection by remember { mutableStateOf(false) }
    val listenerCollections by viewModel.listenerCollections.collectAsState()
    var showDeleteSheet by remember { mutableStateOf(false) }
    // #382 (spec-27): видалення переїхало в ⋮ меню шапки — тригер сам по собі
    // не запускає видалення, лише відкриває список рідкісних дій.
    var showOverflowMenu by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var bookmarkToDelete by remember { mutableStateOf<BookmarkEntity?>(null) }
    var bookmarkDeleteOrigin by remember { mutableStateOf<FocusRequester?>(null) }
    // #397 — the chapter whose offline copy is pending deletion.
    var pendingChapterDeleteIndex by remember { mutableStateOf<Int?>(null) }
    // #396 — selective download: long-press a chapter to pick several.
    var selectionMode by remember { mutableStateOf(false) }
    val selectedChapterIds = remember { mutableStateListOf<String>() }
    val selectedDownloadSize by viewModel.selectedDownloadSize.collectAsState()
    var revealChapterId by remember { mutableStateOf<String?>(null) }
    var playerReturnFocusChapterId by remember { mutableStateOf<String?>(null) }
    var playerReturnFocusRequester by remember { mutableStateOf<FocusRequester?>(null) }
    val deleteTriggerFocusRequester = remember { FocusRequester() }

    RestoreFocusAfterModal(
        modalVisible = playerModalVisible,
        returnFocusRequester = playerReturnFocusRequester,
        onFocusRestored = {
            revealChapterId = playerReturnFocusChapterId
            playerReturnFocusChapterId = null
            playerReturnFocusRequester = null
        }
    )

    // Spec-40 #277/#278/#280 — «Відгуки»: form open/edit state, delete
    // confirmation target. The store itself rides MainViewModel (null
    // without Firebase keys → no block rendered).
    var showReviewForm by remember { mutableStateOf(false) }
    var editingReview by remember { mutableStateOf<com.slukhayka.audiobooks.data.reviews.ListenerReview?>(null) }
    var reviewToDelete by remember { mutableStateOf<com.slukhayka.audiobooks.data.reviews.ListenerReview?>(null) }
    var reviewSaveInProgress by remember { mutableStateOf(false) }
    var reviewSaveError by remember { mutableStateOf<String?>(null) }
    val reviewDeleteFocusRequester = remember { FocusRequester() }
    val narrationRatingDeleteFocusRequester = remember { FocusRequester() }

    val currentBook = book ?: return
    var bookmarkPosition by remember(currentBook.id) { mutableStateOf<BookDetailBookmarkPosition?>(null) }
    // #396 — price only the selected chapters, cancelably.
    LaunchedEffect(selectionMode, selectedChapterIds.toList()) {
        if (selectionMode) {
            viewModel.estimateSelectedChaptersSize(currentBook.id, selectedChapterIds.toSet())
        }
    }
    // ADR-0037 §2/§4 (spec-49 T3) — the honest unavailable state and the
    // Source Watch (§6, the T4 seam): the refused-only page offers the
    // watch, never a browser door.
    val audioUnavailable by viewModel.bookAudioUnavailable.collectAsState()
    // #1230 — the local-access state of the open book (a local book whose
    // files cannot be read). Its ordered door list is the shared recovery
    // seam; the network suggestion is last.
    val localAccess by viewModel.bookLocalAccess.collectAsState()
    val bookWatched by viewModel.bookWatched.collectAsState()
    val narrationClaimDone by viewModel.narrationClaimDone.collectAsState()
    // Spec-53 T7 — the correction dialog and the shared-base gate.
    val bookPublishedSubmission by viewModel.bookPublishedSubmission.collectAsState()
    var showMetadataDialog by remember(currentBook.id) { mutableStateOf(false) }
    var chapterOrderSnapshot by remember(currentBook.id) { mutableStateOf<List<ChapterEntity>?>(null) }
    var savingChapterOrder by remember { mutableStateOf(false) }
    var chapterOrderError by remember { mutableStateOf<String?>(null) }
    val chapterOrderScope = rememberCoroutineScope()
    RestoreFocusAfterModal(modalVisible = chapterOrderSnapshot != null, returnFocusRequester = deleteTriggerFocusRequester)
    val chapterOrderChangedMessage = stringResource(R.string.chapter_order_changed)
    val chapterOrderFailedMessage = stringResource(R.string.chapter_order_failed)
    var initialTitleFocusPending by remember(currentBook.id) { mutableStateOf(true) }
    val isDownloadingThis = downloadingBookId == currentBook.id
    val isDownloadPaused = currentBook.downloadState == DownloadState.PAUSED
    val downloadAction = bookDetailDownloadAction(
        isDownloading = isDownloadingThis,
        isPaused = isDownloadPaused,
        isDownloaded = currentBook.isDownloaded
    )
    // #392 — estimated size and live download progress
    var estimatedSize by remember(currentBook.id) {
        mutableStateOf<OfflineDownloads.EstimatedSize?>(null)
    }
    LaunchedEffect(currentBook.id) {
        if (!currentBook.isDownloaded && !isDownloadingThis) {
            estimatedSize = try { offlineDownloads.estimateOfflineSize(currentBook.id) } catch (_: Exception) { null }
        }
    }
    val downloadBytesMap by offlineDownloads.downloadBytesProgress.collectAsState()
    val bytesProgress = downloadBytesMap[currentBook.id]
    // ADR-0011: the other rendition cards of this Work — the «Інші начитки»
    // block. Cold flow collected once per composition; the pure filter is
    // JVM-tested (siblingNarrations).
    // ADR-0063 — the detail's sibling renditions come from every materialized
    // book, not only the personal shelf: a mirror card can have several
    // narrations the listener has not saved yet.
    val allBooks by libraryEntries.materializedBooks.collectAsState(initial = emptyList())
    val siblingCards = remember(currentBook.id, currentBook.mergeKey, allBooks) {
        siblingNarrations(allBooks, currentBook.id, currentBook.mergeKey ?: "")
    }
    // ADR-0023 (#357): each sibling card's Edition id → its own narration
    // ratings (loaded once per Work by the reviews trigger above).
    var siblingEditionIds by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    LaunchedEffect(siblingCards) {
        siblingEditionIds = siblingCards.mapNotNull { sib ->
            viewModel.editionIdForBook(sib.id)?.let { sib.id to it }
        }.toMap()
    }
    // Spec-10 T6: stream-only sources (lihtar — its ToS forbids reproduction)
    // hide the download action; the repository refuses anyway, in depth.
    // ADR-0008: the pure stream-only decision is read from the source helpers
    // directly — no forwarding function on the ViewModel.
    val streamOnly = streamOnlyFor(sourceIdForUrl(currentBook.sourceUrl))
    // ADR-0008: suspend module calls from user actions run on the composition
    // scope (same pattern as playerManager's call-through).
    val scope = rememberCoroutineScope()

    val authorIdentity = remember(currentBook.author) {
        currentBook.author.takeIf { it.isNotBlank() }
            ?.let { personBookmarks.identity(PersonRole.AUTHOR, it) }
    }
    val narratorIdentity = remember(currentBook.narrator) {
        currentBook.narrator.takeIf { it.isNotBlank() }
            ?.let { personBookmarks.identity(PersonRole.NARRATOR, it) }
    }
    val authorBookmarkFlow = remember(authorIdentity) {
        authorIdentity?.let {
            personBookmarks.observePersonBookmark(it.role.storageValue, it.id)
        } ?: flowOf(null)
    }
    val narratorBookmarkFlow = remember(narratorIdentity) {
        narratorIdentity?.let {
            personBookmarks.observePersonBookmark(it.role.storageValue, it.id)
        } ?: flowOf(null)
    }
    val authorBookmark by authorBookmarkFlow.collectAsState(initial = null)
    val narratorBookmark by narratorBookmarkFlow.collectAsState(initial = null)

    // Spec-40 #277 — reviews anchor to the WORK (shared across narrations);
    // a row without a Works identity anchors to itself.
    val reviewsWorkId = reviewWorkIdFor(currentBook.id, currentBook.workId)

    // Spec-40 #277/#278/#280 — «Відгуки» state. Collected at the composable
    // root (LazyListScope blocks are not composable contexts); the store
    // itself rides MainViewModel (null without Firebase keys → no block).
    val listenerProfile by viewModel.listenerIdentity.collectAsState()
    val bookReviews by viewModel.bookReviews.collectAsState()
    // Spec-51 (#692) — the published collections that contain this book.
    val loadedCollections by viewModel.collectionsWithBook.collectAsState()
    // The first composition can precede this book’s load effect.
    val collectionsWithBook = remember(loadedCollections, currentBook.id) {
        loadedCollections.filter { currentBook.id in it.bookIds }
    }
    // #696 — a collection the listener reported leaves their surfaces at once.
    val reportedCollectionIds by viewModel.reportedCollectionIds.collectAsState()
    var openPublicCollectionId by rememberSaveable(currentBook.id) { mutableStateOf<String?>(null) }
    val collectionRows = remember(collectionsWithBook, reportedCollectionIds) {
        com.slukhayka.audiobooks.data.collections.CollectionRanking
            .top(collectionsWithBook.filterNot { it.documentId in reportedCollectionIds })
            .map { published ->
            com.slukhayka.audiobooks.ui.screens.collections.CollectionWithBookRow(
                documentId = published.documentId,
                title = published.title,
                pseudonym = published.pseudonym,
                average = com.slukhayka.audiobooks.data.collections.CollectionRating.average(
                    published.ratingSum,
                    published.ratingCount
                ),
                ratingCount = published.ratingCount
            )
        }
    }
    val pendingReviewKeys by viewModel.pendingReviewKeys.collectAsState()
    // Spec-620 (#623) — the headline average counts only CONFIRMED reviews: a
    // pending card is not yet a vote, and a pending EDIT keeps the previous
    // confirmed rating instead of moving the number before acceptance.
    val confirmedReviewRatings by viewModel.confirmedReviewRatings.collectAsState()
    val hiddenConfirmedReviewCount by viewModel.hiddenConfirmedReviewCount.collectAsState()

    // ADR-0023 (#348): narration ratings of this Work + THIS card's Edition id.
    val narrationRatings by viewModel.narrationRatings.collectAsState()
    var currentEditionId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(currentBook.id) {
        currentEditionId = viewModel.editionIdForBook(currentBook.id)
    }
    val editionNarrationRatings = remember(narrationRatings, currentEditionId) {
        currentEditionId?.let { id -> narrationRatings.filter { it.editionId == id } }.orEmpty()
    }
    val narrationAverage = remember(editionNarrationRatings) {
        editionNarrationRatings.map { it.rating }.takeIf(List<Int>::isNotEmpty)
            ?.let { votes -> votes.average() }
    }
    val ownNarrationRating = remember(editionNarrationRatings, listenerProfile) {
        listenerProfile?.uid?.let { uid -> editionNarrationRatings.firstOrNull { it.uid == uid } }
    }
    // #358 — the delete confirmation lives here (destructive action never
    // looks neutral, spec-27); the row only raises the request.
    var showNarrationRatingDeleteConfirm by remember { mutableStateOf(false) }
    val sourceAssessmentRevision by viewModel.sourceAssessmentRevision.collectAsState()
    val sourceAssessmentActions = remember(viewModel) {
        SourceAssessmentActions(
            onReport = { source, finding, evidence ->
                val sourceId = source.assessmentSourceId
                val editionId = source.editionId
                if (sourceId != null && editionId != null) {
                    viewModel.reportSourceContentProblem(sourceId, editionId, finding, evidence)
                }
            },
            onRecheckAfterListening = { source, finding, evidence ->
                val sourceId = source.assessmentSourceId
                val editionId = source.editionId
                if (sourceId != null && editionId != null) {
                    viewModel.confirmSourceContentAfterListening(sourceId, editionId, finding, evidence)
                }
            },
            onOpenSource = { source ->
                if (source.url.isNotBlank()) {
                    viewModel.openWebSource(source.sourceId, source.url, source.name)
                }
            }
        )
    }
    val detailPresentation = remember(
        currentBook,
        sourceProfiles,
        bookSources,
        confirmedReviewRatings,
        sourceAssessmentRevision
    ) {
        bookDetailPresentation(
            book = currentBook,
            sourceProfiles = sourceProfiles,
            playableSources = bookSources,
            listenerRatings = confirmedReviewRatings,
            contentAssessments = viewModel.sourceContentAssessments
        )
    }
    LaunchedEffect(currentBook.id) {
        viewModel.loadCollectionsWithBook(currentBook.id)
    }
    LaunchedEffect(reviewsWorkId) {
        viewModel.loadReviews(reviewsWorkId)
        // Spec-40 #281 — the local mute list rides every branch read.
        viewModel.loadHiddenAuthors()
        // ADR-0023 (#348) — the narration ratings ride the same trigger.
        viewModel.loadNarrationRatings(reviewsWorkId)
    }

    // #358 — delete confirmation quoting the exact scope (spec-27). The new
    // destructive surface joins the same modal focus contract as reviews and
    // bookmarks: focus enters its heading and returns to the exact launcher.
    RestoreFocusAfterModal(
        modalVisible = showNarrationRatingDeleteConfirm,
        returnFocusRequester = narrationRatingDeleteFocusRequester,
        fallbackFocusRequester = deleteTriggerFocusRequester
    )
    if (showNarrationRatingDeleteConfirm && currentEditionId != null) {
        val editionId = currentEditionId.orEmpty()
        // v1.4 E4 / spec-46 T11 (#572): the dialog moved next to its sibling
        // modals and onto string resources — behaviour unchanged.
        NarrationRatingDeleteConfirmation(
            narrator = detailPresentation.narrator,
            onConfirm = {
                viewModel.deleteOwnNarrationRating(reviewsWorkId, editionId)
                showNarrationRatingDeleteConfirm = false
            },
            onDismiss = { showNarrationRatingDeleteConfirm = false }
        )
    }

    // Spec-40 #278 — THIS Work's editions from the local DB, labeled by
    // narrator: the edition-tag dropdown's options.
    val workEditionNarrators = remember(currentBook.id, currentBook.mergeKey, allBooks) {
        if (currentBook.mergeKey.isBlank()) emptyList()
        else allBooks
            .filter { it.mergeKey == currentBook.mergeKey }
            .map { it.displayNarrator }
            .filter { it.isNotBlank() }
            .distinct()
    }

    // Offline-download outcome feedback: the repository may find no audio for
    // a catalogue book whose page could not be fetched — surface that instead
    // of the button silently doing nothing.
    val snackbarHostState = remember { SnackbarHostState() }
    // #1230 — the local-access recovery says what happened on THIS page; the
    // library snackbar may not be composed behind the book page on a phone.
    val localRecoveryMessage by viewModel.localRecoveryMessage.collectAsState()
    LaunchedEffect(localRecoveryMessage) {
        localRecoveryMessage?.let { message ->
            snackbarHostState.showSnackbar(message)
            viewModel.consumeLocalRecoveryMessage()
        }
    }
    // ADR-0037 §4 — the merged-confirmation snackbar, consumed once so a
    // rotation never repeats it.
    val context = LocalContext.current
    LaunchedEffect(narrationClaimDone) {
        if (narrationClaimDone) {
            snackbarHostState.showSnackbar(context.getString(R.string.narration_claim_done))
            viewModel.consumeNarrationClaimDone()
        }
    }
    LaunchedEffect(downloadMessage) {
        downloadMessage?.let { message ->
            // #741: the download failure is honest text only — no 4read
            // browser-recovery door is offered from the UI any more.
            snackbarHostState.showSnackbar(message)
            viewModel.consumeDownloadMessage()
            viewModel.consumeDownloadRecovery()
        }
    }
    val reviewQueuedMessage = stringResource(R.string.book_detail_review_save_queued)
    val reviewFailureMessage = stringResource(R.string.book_detail_review_save_error)
    val reviewDeleteFailureMessage = stringResource(R.string.book_detail_review_delete_error)
    val collectionReportedMessage = stringResource(R.string.collection_reported)
    val collectionReportUndoLabel = stringResource(R.string.collection_report_undo)
    val collectionReportErrorMessage = stringResource(R.string.collection_report_error)
    val reviewRetryLabel = stringResource(R.string.feedback_retry)
    LaunchedEffect(viewModel, snackbarHostState, reviewsWorkId) {
        viewModel.reviewSaveResults.collect { event ->
            if (event.workId != reviewsWorkId) return@collect
            reviewSaveInProgress = false
            when (event.result) {
                ReviewSaveResult.FAILED -> {
                    reviewSaveError = reviewFailureMessage
                    if (reviewFailureNeedsSnackbar(showReviewForm)) {
                        // #626 — retry resends the EXACT failed payload.
                        val action = snackbarHostState.showSnackbar(
                            message = reviewFailureMessage,
                            actionLabel = reviewRetryLabel
                        )
                        if (action == SnackbarResult.ActionPerformed) {
                            viewModel.retryReview(reviewsWorkId)
                        }
                    }
                }
                ReviewSaveResult.PUBLISHED -> {
                    // The queue event already closed the form and announced
                    // acceptance. Publication retires state without a second,
                    // misleading success announcement.
                    reviewSaveError = null
                }
                ReviewSaveResult.QUEUED -> {
                    reviewSaveError = null
                    showReviewForm = false
                    editingReview = null
                    snackbarHostState.showSnackbar(reviewQueuedMessage)
                }
            }
        }
    }

    // Spec-51 (#696) — a report hides the collection for the reporter at once
    // and offers to cancel only that LOCAL hide; the complaint stands.
    LaunchedEffect(viewModel, snackbarHostState) {
        viewModel.collectionReportResults.collect { (documentId, stored) ->
            if (stored) {
                openPublicCollectionId = null
                val action = snackbarHostState.showSnackbar(
                    message = collectionReportedMessage,
                    actionLabel = collectionReportUndoLabel
                )
                if (action == SnackbarResult.ActionPerformed) {
                    viewModel.unhideReportedCollection(documentId)
                }
            } else {
                snackbarHostState.showSnackbar(collectionReportErrorMessage)
            }
        }
    }

    // Spec-620 (#626) — a failed delete is honest and retryable: the confirmed
    // card is back on screen, and the snackbar carries the retry action.
    LaunchedEffect(viewModel, snackbarHostState, reviewsWorkId) {
        viewModel.reviewDeleteResults.collect { event ->
            if (event.workId != reviewsWorkId) return@collect
            if (event.result == ReviewDeleteResult.FAILED) {
                val action = snackbarHostState.showSnackbar(
                    message = reviewDeleteFailureMessage,
                    actionLabel = reviewRetryLabel
                )
                if (action == SnackbarResult.ActionPerformed) {
                    viewModel.retryReview(reviewsWorkId)
                }
            }
        }
    }

    // Related books ("Можливо, Тебе зацікавить:") — load once per opened book;
    // navigating to a related book re-triggers this via the new book id.
    LaunchedEffect(currentBook.id) {
        viewModel.loadRelatedBooks(currentBook.id)
    }

    // #40 decision 1: the other volumes of the book's series («У серії»),
    // fetched once per opened book through the catalog seam. The series
    // fetch is session-cached, so this row costs nothing once the series
    // page loaded.
    val inSeriesBooks = rememberSeriesBooks(
        currentBookId = currentBook.id,
        seriesUrl = currentBook.seriesUrl
    ) { url ->
        viewModel.sourceCatalog.fetchSeriesBooks(url)
    }

    // #40 decision 1: the main button reflects the book's real state — plain
    // start, resume-with-position, re-listen of a finished book, or the live
    // Playing label while this book is on the player. Position and total run
    // on the same rule as the library card (spec-16 T4) — the ONE shared
    // `bookProgress`, which is also what the abandon offer below reads.
    val progress = viewModel.libraryEntries.recentProgress
        .collectAsState(initial = emptyList()).value
        .firstOrNull { it.bookId == currentBook.id }
    val progressFacts = bookProgress(
        chapters = chapters,
        progress = progress,
        bookTotalDurationSeconds = currentBook.totalDurationSeconds
    )
    val bookListeningTime = remember(
        chapters,
        currentBook.id,
        currentBook.totalDurationSeconds,
        currentBook.totalChapters,
        currentBook.preferredSpeed,
        progress?.currentChapterIndex,
        progress?.currentPositionSeconds,
        playerState.currentBook?.id,
        playerState.currentChapterIndex,
        playerState.currentPositionMs,
        playerState.durationMs,
        playerState.playbackSpeed,
    ) {
        val loaded = playerState.currentBook?.id == currentBook.id
        val chapterIndex = if (loaded) playerState.currentChapterIndex
            else progress?.currentChapterIndex ?: 0
        val positionMs = if (loaded) playerState.currentPositionMs
            else (progress?.currentPositionSeconds ?: 0L) * 1_000L
        val chapterDurationMs = if (loaded) playerState.durationMs else 0L
        val speed = when {
            loaded -> playerState.playbackSpeed
            currentBook.preferredSpeed != null -> currentBook.preferredSpeed!!
            else -> 1f
        }
        calculateBookListeningTime(
            chapters = chapters,
            currentChapterIndex = chapterIndex,
            currentPositionMs = positionMs,
            currentChapterDurationMs = chapterDurationMs,
            bookTotalDurationSeconds = currentBook.totalDurationSeconds,
            playbackSpeed = speed,
            expectedChapterCount = currentBook.totalChapters.takeIf { it > 0 } ?: chapters.size,
        )
    }
    val playState = bookPlayState(
        // "Playing" means the audio is ACTUALLY playing, not merely that the
        // player has this book loaded: a restored-but-paused session must read
        // «Продовжити з …», never a play/pause label (2026-08-17 bug report —
        // the old check was loaded-only, so the button always showed «Грає»
        // whether paused or playing).
        isPlayingThisBook = playerState.currentBook?.id == currentBook.id && playerState.isPlaying,
        progress = progress,
        cumulativePositionSeconds = progressFacts.cumulativePositionSeconds,
        totalDurationSeconds = progressFacts.totalDurationSeconds
    )
    // spec-52 US28 (#1174) — «покинути книгу». The offer is pure policy over the
    // Listening State fact, the SHARED completion verdict (the same one the
    // library's «Завершені» uses — never a second guess here) and the stored
    // mark, which arrives on the same flow as the library badge, so the ⋮ item
    // and the badge never disagree.
    val abandonedBookIds by viewModel.abandonedBookIds.collectAsState()
    val abandonOffer = AbandonBookPolicy.offer(
        storedAbandoned = currentBook.id in abandonedBookIds,
        hasListeningState = progress != null,
        bookProgress = progressFacts
    )
    val bookmarkPositionForOpenBook = bookDetailBookmarkPosition(
        bookId = currentBook.id,
        chapters = chapters,
        playerBookId = playerState.currentBook?.id,
        playerChapterIndex = playerState.currentChapterIndex,
        playerPositionMs = playerState.currentPositionMs,
        progress = progress
    )
    val paneTitle = stringResource(R.string.book_detail_pane_title, detailPresentation.title)
    val onDownloadClick: () -> Unit = {
        when (downloadAction) {
            BookDetailDownloadAction.Cancel -> viewModel.cancelDownload(currentBook.id)
            BookDetailDownloadAction.Continue -> viewModel.continueDownload(currentBook.id)
            BookDetailDownloadAction.Remove -> scope.launch {
                offlineDownloads.removeOfflineDownload(currentBook.id)
            }
            BookDetailDownloadAction.Start -> viewModel.downloadBookOffline(currentBook.id)
        }
    }

    var artworkAccent by remember(currentBook.id, currentBook.coverImageUrl) { mutableStateOf<Color?>(null) }
    PaperInkThemedContent {
    Scaffold(
        modifier = Modifier.horizonBackground(artworkAccent ?: horizonCoverAccent(currentBook.title)).accessibilityModalBackground(
            modalVisible = showAddToCollection || bookmarkPosition != null || showDeleteSheet || showDeleteDialog ||
                showReviewForm || bookmarkToDelete != null || reviewToDelete != null ||
                showNarrationRatingDeleteConfirm || chapterOrderSnapshot != null || showMetadataDialog
        ),
        bottomBar = {
            // #396 — the selective-download bar: selected count + priced
            // selected download, a "download all" escape hatch, and cancel.
            if (selectionMode) {
                val size = selectedDownloadSize
                val sizeLabel = when {
                    size?.totalBytes != null && size.totalBytes!! > 0 ->
                        if (size.isApproximate) {
                            stringResource(R.string.book_detail_size_approximate, size.totalBytes!! / (1024 * 1024))
                        } else {
                            stringResource(R.string.book_detail_size_format, size.totalBytes!! / (1024 * 1024))
                        }
                    else -> stringResource(R.string.book_detail_size_unknown)
                }
                Surface(tonalElevation = 3.dp) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = stringResource(
                                R.string.book_detail_selected_count,
                                selectedChapterIds.size,
                                chapters.size
                            ),
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = {
                                if (!isDownloadingThis) {
                                    viewModel.downloadSelectedChapters(currentBook.id, selectedChapterIds.toSet())
                                    selectionMode = false
                                    selectedChapterIds.clear()
                                }
                            },
                            enabled = selectedChapterIds.isNotEmpty() && !isDownloadingThis,
                            modifier = Modifier.testTag("book_detail_download_selected")
                        ) {
                            Text(
                                stringResource(
                                    R.string.book_detail_download_selected,
                                    selectedChapterIds.size,
                                    sizeLabel
                                )
                            )
                        }
                        TextButton(
                            onClick = {
                                if (!isDownloadingThis) {
                                    viewModel.downloadBookOffline(currentBook.id)
                                    selectionMode = false
                                    selectedChapterIds.clear()
                                }
                            },
                            enabled = !isDownloadingThis,
                            modifier = Modifier.testTag("book_detail_download_all")
                        ) {
                            Text(stringResource(R.string.book_detail_download_all))
                        }
                    }
                }
            }
        },
        topBar = {
            BookDetailTopBar {
                // #40 decision 1: the favourite toggle lives on the book
                // page itself — the place where the user decides a book is
                // worth keeping at hand.
                val isFavoriteThis = favoriteBooks.any { it.id == currentBook.id }
                // ADR-0063 — a book opened from the catalogue mirror is
                // only materialized technically. «Зберегти в бібліотеку»
                // is the explicit act that makes it personal; a personal
                // book hides this item.
                val bookOrigin by remember(currentBook.id) {
                    libraryEntries.observeOrigin(currentBook.id)
                }.collectAsState(initial = null)
                val isPersonalBook = bookOrigin
                    ?.let(com.slukhayka.audiobooks.data.entries.LibraryEntryOriginPolicy::isPersonal)
                    ?: false
                // Issue #752: the manual «Прослухано» state is the stored
                // Listening State flag (not the percent-derived finish).
                val isListenedThis = progress?.isCompleted == true
                val listenedStateDescription = stringResource(
                    if (isListenedThis) R.string.book_detail_listened_state_on
                    else R.string.book_detail_listened_state_off
                )
                FavoriteButton(
                    isFavorite = isFavoriteThis,
                    bookTitle = currentBook.title,
                    onToggle = {
                        scope.launch {
                            viewModel.libraryEntries.toggleFavorite(
                                currentBook.id,
                                !isFavoriteThis
                            )
                        }
                    }
                )
                // #382 (spec-27): deletion is a rare action — it lives in
                // the ⋮ overflow, not next to Favorite/Download. The
                // confirmation flow (Wayfinder #28 sheet) is untouched:
                // only the entry point moved.
                Box {
                    IconButton(
                        onClick = { showOverflowMenu = true },
                        modifier = Modifier
                            .size(AppDimens.TouchTarget)
                            // Фокус повертається сюди ж: ⋮ — нова точка входу
                            // видалення, контракт модалок не змінювався.
                            .focusRequester(deleteTriggerFocusRequester)
                            .testTag("book_detail_delete_trigger")
                    ) {
                        Icon(
                            imageVector = PaperInkIcons.More,
                            contentDescription = stringResource(R.string.book_detail_more_actions),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    DropdownMenu(
                        expanded = showOverflowMenu,
                        onDismissRequest = { showOverflowMenu = false }
                    ) {
                        // #741: the 4read "open on site" item is gone —
                        // the source is scam and its release browser door
                        // is retired.
                        if (currentBook.sourceUrl.contains("sluhay.com") && !currentBook.sourceUrl.contains("sluhay.com.ua")) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.a11y_book_detail_open_sluhay, currentBook.title)) },
                                leadingIcon = { Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null) },
                                onClick = {
                                    showOverflowMenu = false
                                    viewModel.openWebSource("sluhay", "https://sluhay.com/", "Sluhay")
                                }
                            )
                        }
                        DropdownMenuItem(
                            text = {
                                Text(
                                    stringResource(
                                        if (isListenedThis) R.string.book_detail_unmark_listened
                                        else R.string.book_detail_mark_listened
                                    )
                                )
                            },
                            leadingIcon = {
                                Icon(PaperInkIcons.Check, contentDescription = null)
                            },
                            modifier = Modifier
                                .testTag("book_detail_listened_toggle")
                                .semantics { stateDescription = listenedStateDescription },
                            onClick = {
                                showOverflowMenu = false
                                viewModel.setCompleted(currentBook.id, !isListenedThis)
                            }
                        )
                        // spec-52 US28 (#1174) — «покинути книгу»: offered
                        // only for a book the listener really started and
                        // has not finished, and once marked, this same slot
                        // is the way back. The decision is the pure policy;
                        // the item renders it (both edges are tested).
                        BookAbandonMenuItem(
                            offer = abandonOffer,
                            onAbandon = {
                                showOverflowMenu = false
                                viewModel.abandonBook(currentBook.id)
                            },
                            onCancel = {
                                showOverflowMenu = false
                                viewModel.cancelAbandonBook(currentBook.id)
                            }
                        )
                        if (chapters.size > 1) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.chapter_order_edit)) },
                                leadingIcon = { Icon(PaperInkIcons.Edit, contentDescription = null) },
                                modifier = Modifier.testTag("book_detail_chapter_order"),
                                onClick = {
                                    showOverflowMenu = false
                                    chapterOrderError = null
                                    chapterOrderSnapshot = chapters.toList()
                                }
                            )
                        }
                        // Spec-53 T7 — a bad parse is fixable, locally…
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.book_detail_correct_metadata)) },
                            leadingIcon = { Icon(PaperInkIcons.Edit, contentDescription = null) },
                            modifier = Modifier.testTag("book_detail_correct_metadata"),
                            onClick = {
                                showOverflowMenu = false
                                showMetadataDialog = true
                            }
                        )
                        // …and only a published submission can be corrected
                        // in the shared base; otherwise the action is absent.
                        if (bookPublishedSubmission) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.book_detail_update_published)) },
                                leadingIcon = { Icon(PaperInkIcons.Upload, contentDescription = null) },
                                modifier = Modifier.testTag("book_detail_update_published"),
                                onClick = {
                                    showOverflowMenu = false
                                    viewModel.updatePublishedMetadata(
                                        currentBook.id,
                                        currentBook.title,
                                        currentBook.author,
                                        currentBook.narrator
                                    )
                                }
                            )
                        }
                        if (!isPersonalBook) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.book_detail_save_to_library)) },
                                leadingIcon = { Icon(PaperInkIcons.BookmarkAdd, contentDescription = null) },
                                modifier = Modifier.testTag("book_detail_save_to_library"),
                                onClick = {
                                    showOverflowMenu = false
                                    viewModel.saveToLibrary(currentBook.id)
                                }
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.a11y_book_detail_delete_work, currentBook.title)) },
                            leadingIcon = {
                                Icon(
                                    imageVector = PaperInkIcons.Trash,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error
                                )
                            },
                            onClick = {
                                showOverflowMenu = false
                                showDeleteSheet = true
                            }
                        )
                    }
                }
            }
        },
        containerColor = androidx.compose.ui.graphics.Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onBackground,
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
    ) { padding ->
        val layoutDirection = LocalLayoutDirection.current
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    start = padding.calculateStartPadding(layoutDirection),
                    end = padding.calculateEndPadding(layoutDirection),
                    bottom = padding.calculateBottomPadding(),
                )
                .consumeWindowInsets(padding)
                .accessibilityPane(paneTitle)
                .testTag("book_detail_screen"),
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding(),
                bottom = AppDimens.SpaceAboveMiniPlayer,
            ),
        ) {
            // Book Header Section
            item {
                BookDetailIdentityHeader(
                        listeningTime = bookListeningTime,
                        onArtworkLoaded = { artworkAccent = extractArtworkAccent(it) },
                        playbackActions = {
                            Column(Modifier.fillMaxWidth()) {
                                BookDetailPrimaryActions(
                                    workTitle = currentBook.title,
                                    playLabel = when (playState) {
                                        BookPlayState.Unstarted -> stringResource(R.string.book_detail_play_start)
                                        BookPlayState.Playing -> stringResource(R.string.book_detail_play_pause)
                                        BookPlayState.Finished -> stringResource(R.string.book_detail_play_relisten)
                                        is BookPlayState.InProgress -> stringResource(R.string.lib_continue_label)
                                    },
                                    streamOnly = streamOnly,
                                    downloadAction = downloadAction,
                                    downloadProgress = currentBook.downloadProgress,
                                    onPlay = {
                                        when (playState) {
                                            BookPlayState.Playing -> viewModel.playerManager.pause()
                                            BookPlayState.Finished -> viewModel.relistenBook(currentBook)
                                            else -> viewModel.playAudiobook(currentBook)
                                        }
                                        if (playState !is BookPlayState.Playing) {
                                            viewModel.setShowFullPlayer(true)
                                        }
                                    },
                                    onDownload = onDownloadClick,
                                    onAddBookmark = {
                                        bookmarkPosition = bookmarkPositionForOpenBook
                                    },
                                    bookmarkAvailable = bookmarkPositionForOpenBook != null,
                                    // The identity block already names this edition and its language.
                                    resumeChapterLabel = if (playState is BookPlayState.InProgress) {
                                        val time = MainViewModel.formatTime(playState.resumePositionSeconds)
                                        if (currentBook.totalChapters > 0) {
                                            val chapter = stringResource(
                                                R.string.listen_chapter_of,
                                                (progress?.currentChapterIndex ?: 0) + 1,
                                                currentBook.totalChapters,
                                            )
                                            "$chapter · $time"
                                        } else {
                                            stringResource(R.string.book_detail_play_resume, time)
                                        }
                                    } else null,
                                )
                                BookDetailCollectionRow(
                                    onAdd = {
                                        viewModel.refreshListenerCollections()
                                        showAddToCollection = true
                                    },
                                    sizeLine = if (streamOnly || currentBook.isDownloaded && !isDownloadingThis) {
                                        BookDetailSizeLine.Hidden
                                    } else bookDetailSizeLine(
                                        hasBytesProgress = bytesProgress != null,
                                        completedChapters = bytesProgress?.completedChapters ?: 0,
                                        totalChapters = bytesProgress?.totalChapters ?: 0,
                                        downloadedBytes = bytesProgress?.downloadedBytes ?: 0L,
                                        totalBytes = bytesProgress?.totalBytes,
                                        estimatedTotalBytes = estimatedSize?.totalBytes?.takeUnless { isDownloadingThis },
                                        estimatedApproximate = estimatedSize?.isApproximate == true
                                    )
                                )
                            }
                        },
                        book = currentBook,
                        presentation = detailPresentation,
                        genreFacets = genreFacets,
                        onGenreClick = onGenreClick,
                        universeName = bookUniverse?.universeName,
                        requestInitialFocus = initialTitleFocusPending,
                        onInitialFocusHandled = { initialTitleFocusPending = false },
                        returnFocusOrigin = returnFocusOrigin,
                        onChildRouteOpened = onChildRouteOpened,
                        onReturnFocusRestored = { origin ->
                            // Returning to this recreated screen consumes its entry focus.
                            // Clearing the route origin must not focus the title afterward.
                            initialTitleFocusPending = false
                            onReturnFocusRestored(origin)
                        },
                        narrationAverage = narrationAverage,
                        narrationVoteCount = editionNarrationRatings.size,
                        ownNarrationRating = ownNarrationRating?.rating,
                        canRateNarration = viewModel.narrationRatingsStore != null &&
                            listenerProfile != null && currentEditionId != null,
                        // #1383 — same three gates, one source of truth: the
                        // reason comes from the pure helper, so the screen can
                        // never claim the rating is possible while refusing it
                        // (or the reverse). When it is null the listener can
                        // rate and no message is drawn.
                        narrationRateUnavailableReason = narrationRateUnavailableReason(
                            hasRatingsBackend = viewModel.narrationRatingsStore != null,
                            hasListenerIdentity = listenerProfile != null,
                            hasEdition = currentEditionId != null
                        ),
                        onRateNarration = { stars ->
                            val editionId = currentEditionId
                            if (editionId != null && ownNarrationRating?.rating != stars) {
                                // Re-tapping the already-set star is a no-op —
                                // never a rewrite with a fresh editedAt (#358).
                                viewModel.saveNarrationRating(
                                    workId = reviewsWorkId,
                                    editionId = editionId,
                                    rating = stars,
                                    editingCreatedAt = ownNarrationRating?.createdAt
                                )
                            }
                        },
                        onDeleteNarrationRating = ownNarrationRating?.let {
                            { showNarrationRatingDeleteConfirm = true }
                        },
                        narrationRatingDeleteFocusRequester = narrationRatingDeleteFocusRequester,
                        onAuthorClick = { author ->
                            viewModel.openPersonBooks(
                                CatalogPerson(
                                    author,
                                    bookPersonPath("avtor", author),
                                    0,
                                    PersonRole.AUTHOR
                                )
                            )
                        },
                        onNarratorClick = { narrator ->
                            viewModel.openPersonBooks(
                                CatalogPerson(
                                    narrator,
                                    bookPersonPath("chitaet", narrator),
                                    0,
                                    PersonRole.NARRATOR
                                )
                            )
                        },
                        onSeriesClick = { title, url -> viewModel.openSeries(title, url) },
                        authorBookmark = PersonBookmarkControl(
                            isBookmarked = authorBookmark != null,
                            notifyEnabled = authorBookmark?.notifyEnabled ?: true,
                            onToggle = {
                                authorIdentity?.let { identity ->
                                    scope.launch { personBookmarks.toggle(identity) }
                                }
                            },
                            onToggleNotify = { enabled ->
                                authorIdentity?.let { identity ->
                                    scope.launch {
                                        personBookmarks.setNotifyEnabled(
                                            PersonBookmarkKey(identity.role, identity.id),
                                            enabled
                                        )
                                    }
                                }
                            }
                        ),
                        narratorBookmark = PersonBookmarkControl(
                            isBookmarked = narratorBookmark != null,
                            notifyEnabled = narratorBookmark?.notifyEnabled ?: true,
                            onToggle = {
                                narratorIdentity?.let { identity ->
                                    scope.launch { personBookmarks.toggle(identity) }
                                }
                            },
                            onToggleNotify = { enabled ->
                                narratorIdentity?.let { identity ->
                                    scope.launch {
                                        personBookmarks.setNotifyEnabled(
                                            PersonBookmarkKey(identity.role, identity.id),
                                            enabled
                                        )
                                    }
                                }
                            }
                        )
                    )
            }

            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = PaperInkDimens.SpacePage),
                    horizontalAlignment = Alignment.Start
                ) {
                    // #397 — honest partial offline on the Edition header.
                    bookDownloadCounts[currentBook.id]
                        ?.takeIf { it.downloaded > 0 && it.downloaded < it.total }
                        ?.let { count ->
                            Text(
                                text = stringResource(
                                    R.string.offline_partial_badge,
                                    count.downloaded,
                                    count.total
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.padding(start = 4.dp, top = 4.dp)
                            )
                        }

                    BookDetailDescription(detailPresentation)

                    // ADR-0037 §4 (spec-49 T3) — the honest «аудіо недоступне»
                    // state: every source that can play this book is refused.
                    // No browser door exists for a refusal — the page offers
                    // the Source Watch action instead.
                    //
                    // #1230 — for a local book the FIRST door is the listener's
                    // own file/folder, not the network. The shared recovery
                    // seam decides the order; the panel renders it verbatim.
                    val recoveryState = localAccess
                    if (recoveryState?.recoverable == true) {
                        LocalAccessRecoveryPanel(
                            state = recoveryState,
                            bookWatched = bookWatched,
                            onRecoverFile = { onRecoverAccessFile(currentBook.id) },
                            onRecoverFolder = { onRecoverAccessFolder(currentBook.id) },
                            onRescanKnownFolder = { viewModel.rescanLocalFolderForBook(currentBook.id) },
                            onWatch = { viewModel.watchCurrentBook() },
                            onStopWatching = { viewModel.stopWatchingCurrentBook() }
                        )
                    } else if (audioUnavailable) {
                        val unavailable = stringResource(R.string.book_detail_audio_unavailable)
                        Surface(
                            shape = RoundedCornerShape(AppDimens.RadiusPanel),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                                .semantics { contentDescription = unavailable }
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                                Text(
                                    text = unavailable,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                if (bookWatched) {
                                    TextButton(onClick = { viewModel.stopWatchingCurrentBook() }) {
                                        Text(stringResource(R.string.book_detail_watching))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(stringResource(R.string.book_detail_stop_watching))
                                    }
                                } else {
                                    TextButton(onClick = { viewModel.watchCurrentBook() }) {
                                        Text(stringResource(R.string.book_detail_watch_action))
                                    }
                                }
                            }
                        }
                    }

                    // ADR-0011: «Інші начитки» — the other rendition cards of
                    // the same Work. Tapping one opens that card (its own
                    // narrator, chapters, progress) — the narration selection.
                    if (siblingCards.isNotEmpty()) {
                        // v1.4 C1 (ADR-0033): the canonical section header.
                        AppSectionHeader(
                            title = stringResource(R.string.book_detail_other_narrations)
                        )
                        siblingCards.forEach { sibling ->
                            // ADR-0023 (#348/#357): each rendition carries ITS
                            // OWN narration average — the comparison point.
                            val siblingStats = run {
                                val eid = siblingEditionIds[sibling.id]
                                val votes = eid?.let { id -> narrationRatings.filter { it.editionId == id } }
                                    .orEmpty()
                                votes.takeIf { it.isNotEmpty() }?.let { Pair(it.map { r -> r.rating }.average(), it.size) }
                            }
                            NarrationRowCard(
                                sibling = sibling,
                                average = siblingStats?.first,
                                voteCount = siblingStats?.second ?: 0,
                                onClick = { viewModel.openNarration(sibling) }
                            )
                            // ADR-0037 §4 (spec-49 T3): the one-tap claim that
                            // this sibling IS the same narration. Offered when
                            // the sibling names a narrator (the found side's
                            // page assertion); absent stays absent (ADR-0014).
                            if (NarrationClaimPolicy.claimable(
                                    NarrationClaimPolicy.Narration(narrator = currentBook.narrator),
                                    NarrationClaimPolicy.Narration(narrator = sibling.narrator)
                                ).available
                            ) {
                                TextButton(
                                    onClick = { viewModel.claimNarration(sibling.id, sibling.narrator) },
                                    modifier = Modifier
                                        .padding(start = 8.dp)
                                        .testTag("narration_claim_${sibling.id}")
                                ) {
                                    Text(stringResource(R.string.narration_claim_action))
                                }
                            }
                        }
                    }

                    // Spec-23 T5/#426: «Джерела» is informational — it shows
                    // which sources carry the Work and whether a browser is
                    // required. Playback chooses the shared source order.
                    BookDetailSourceSection(
                        presentation = detailPresentation,
                        assessmentActions = sourceAssessmentActions
                    )

                    Spacer(modifier = Modifier.height(20.dp))



                }
            }

            // Tab row (Chapters vs Bookmarks)
            item {
                TabRow(
                    selectedTabIndex = activeTab,
                    containerColor = MaterialTheme.colorScheme.background,
                    contentColor = MaterialTheme.colorScheme.primary,
                    divider = { HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant) }
                ) {
                    Tab(
                        selected = activeTab == 0,
                        onClick = { activeTab = 0 },
                        text = {
                            Text(
                                text = stringResource(R.string.book_detail_chapters_tab, chapters.size),
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    )
                    Tab(
                        selected = activeTab == 1,
                        onClick = { activeTab = 1 },
                        text = {
                            Text(
                                text = stringResource(R.string.book_detail_bookmarks_tab, bookmarks.size),
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    )
                }
            }

            // Chapter list
            if (activeTab == 0) {
                itemsIndexed(chapters) { index, chapter ->
                    val chapterFocusRequester = remember(chapter.id) { FocusRequester() }
                    val reveal = remember(chapter.id) { BringIntoViewRequester() }
                    if (revealChapterId == chapter.id) {
                        // Restoring focus alone can leave the chapter clipped at the viewport edge.
                        LaunchedEffect(reveal) {
                            reveal.bringIntoView()
                            revealChapterId = null
                        }
                    }
                    LaunchedEffect(
                        playerReturnFocusChapterId,
                        chapterFocusRequester
                    ) {
                        if (playerReturnFocusChapterId == chapter.id) {
                            // Playback inserts the mini-player and can recreate
                            // this lazy row. Reconnect the stable chapter id to
                            // the requester attached to the current live Card.
                            playerReturnFocusRequester = chapterFocusRequester
                        }
                    }
                    val isCurrentChapter = playerState.currentBook?.id == currentBook.id &&
                        playerState.currentChapterIndex == index
                    val isPlayingThis = isCurrentChapter && playerState.isPlaying

                    ChapterRowItem(
                        chapter = chapter,
                        index = index,
                        isCurrent = isCurrentChapter,
                        isPlaying = isPlayingThis,
                        focusRequester = chapterFocusRequester,
                        modifier = Modifier.bringIntoViewRequester(reveal),
                        onPlayClick = {
                            // Make the activated row the modal's real focus
                            // origin before the background focusRestorer takes
                            // its snapshot. Compose test clicks, unlike keyboard
                            // activation, do not focus the node automatically.
                            chapterFocusRequester.requestFocus()
                            playerReturnFocusChapterId = chapter.id
                            playerReturnFocusRequester = chapterFocusRequester
                            if (isCurrentChapter) {
                                viewModel.playerManager.play()
                            } else {
                                viewModel.playAudiobook(currentBook, chapterIndex = index, chapterId = chapter.id)
                            }
                            viewModel.setShowFullPlayer(true)
                        },
                        onPauseClick = { viewModel.playerManager.pause() },
                        isDownloadedCopy = downloadedIndices.contains(index),
                        onDeleteCopy = { pendingChapterDeleteIndex = index },
                        selectionMode = selectionMode,
                        isSelected = chapter.id in selectedChapterIds,
                        selectable = !downloadedIndices.contains(index),
                        onLongClick = {
                            if (!selectionMode) selectionMode = true
                            if (!downloadedIndices.contains(index)) {
                                if (chapter.id in selectedChapterIds) selectedChapterIds.remove(chapter.id)
                                else selectedChapterIds.add(chapter.id)
                            }
                        },
                        onToggleSelect = {
                            if (chapter.id in selectedChapterIds) selectedChapterIds.remove(chapter.id)
                            else selectedChapterIds.add(chapter.id)
                        }
                    )
                }
            } else {
                // Bookmarks list
                if (bookmarks.isEmpty()) {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(32.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = stringResource(R.string.book_detail_no_bookmarks),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else {
                    items(bookmarks, key = { it.id }) { bookmark ->
                        val bookmarkDeleteFocusRequester = remember(bookmark.id) { FocusRequester() }
                        BookmarkRowItem(
                            bookmark = bookmark,
                            workTitle = currentBook.title,
                            onJumpClick = { viewModel.jumpToBookmark(bookmark) },
                            onDeleteClick = {
                                bookmarkDeleteOrigin = bookmarkDeleteFocusRequester
                                bookmarkToDelete = bookmark
                            },
                            deleteFocusRequester = bookmarkDeleteFocusRequester
                        )
                    }
                }
            }

            // v1.4 E4 / spec-46 T11 (#572, ADR-0033): the «Ваші враження»
            // door that used to sit after the chapter list is gone — the
            // «Відгуки» block below is the single entry to feedback on the
            // book page (ADR-0014 «one tool, one place»). The ADR-0032
            // post-completion prompt and the player's own chapter-sheet door
            // are different surfaces and keep BookFeedbackEntry.

            // Related books from the book page ("Можливо, Тебе зацікавить:").
            if (relatedBooks.isNotEmpty()) {
                item {
                    // v1.4 C1 (ADR-0033): the canonical section header.
                    AppSectionHeader(
                        title = stringResource(R.string.book_detail_maybe_interest)
                    )
                }
                item {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(relatedBooks, key = { it.id }) { related ->
                            // v1.4 C2 (ADR-0033): the canonical PosterCard.
                            PosterCard(
                                title = related.title,
                                coverUrl = related.coverImageUrl,
                                onClick = { viewModel.selectBook(related.id) },
                                testTag = "catalog_book_${related.id}"
                            )
                        }
                    }
                }
            }

            // #40 decision 1: the other volumes of the book's series ("У
            // серії"), the book itself excluded. The series fetch is session-
            // cached, so this row costs nothing once the series page loaded.
            if (inSeriesBooks.isNotEmpty()) {
                item {
                    // v1.4 C1 (ADR-0033): the canonical section header.
                    AppSectionHeader(
                        title = stringResource(R.string.book_detail_in_series)
                    )
                }
                item {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(inSeriesBooks, key = { it.id }) { seriesBook ->
                            // v1.4 C2 (ADR-0033): the canonical PosterCard.
                            PosterCard(
                                title = seriesBook.title,
                                coverUrl = seriesBook.coverImageUrl,
                                onClick = { viewModel.selectBook(seriesBook.id) },
                                testTag = "catalog_book_${seriesBook.id}"
                            )
                        }
                    }
                }
            }

            // Spec-40 #277/#278/#280 — «Відгуки», the bottom block of the
            // book page. Reviews anchor to the WORK (shared across
            // narrations); without the store (no Firebase keys) the block
            // degrades to absent — never a fake state.
            if (viewModel.listenerReviews != null) {
                // Spec-51 (#692) — «Добірки з цією книгою»: the ranked public
                // collections containing this book. No rows → no block at all.
                item(key = "collections_with_book") {
                    com.slukhayka.audiobooks.ui.screens.collections.CollectionsWithBookBlock(
                        rows = collectionRows,
                        onOpen = { documentId -> openPublicCollectionId = documentId }
                    )
                }

                item(key = "reviews_header") {
                    // v1.4 C1 (ADR-0033): the canonical section header — the
                    // review count rides the header's count slot (R10), the
                    // write action rides its action slot.
                    AppSectionHeader(
                        title = stringResource(R.string.book_detail_reviews_title),
                        count = pluralStringResource(
                            R.plurals.book_detail_review_count,
                            bookReviews.size,
                            bookReviews.size
                        ),
                        action = if (listenerProfile != null) {
                            {
                                // Writing needs a listener identity — until
                                // lane-a's seam answers, the block stays
                                // honestly read-only.
                                Button(
                                    onClick = {
                                        editingReview = null
                                        reviewSaveError = null
                                        showReviewForm = true
                                    },
                                    shape = RoundedCornerShape(AppDimens.RadiusCard)
                                ) {
                                    Text(stringResource(R.string.profile_write_review))
                                }
                            }
                        } else {
                            null
                        }
                    )
                }

                if (hiddenConfirmedReviewCount > 0) {
                    item(key = "reviews_hidden_note") {
                        Text(
                            text = pluralStringResource(
                                R.plurals.book_detail_reviews_hidden_note,
                                hiddenConfirmedReviewCount,
                                hiddenConfirmedReviewCount
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp)
                        )
                    }
                }

                // Spec-40 #279 — the honest headline average: flat mean over
                // every source WITH a rating and every listener review. No
                // addends → no row at all (ADR-0014: zeros are never drawn);
                // the source's own ★ stays a separate row as before.
                item(key = "reviews_average") {
                    val average = detailPresentation.combinedAverage
                    if (average != null) {
                        val combinedSummary = stringResource(
                            R.string.book_detail_review_combined_summary,
                            average.value,
                            average.count
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp)
                                .clearAndSetSemantics {
                                    contentDescription = combinedSummary
                                },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = PaperInkIcons.Star,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(PaperInkIconSizes.CompactAction)
                            )
                            Spacer(modifier = Modifier.size(6.dp))
                            Text(
                                text = "%.1f".format(java.util.Locale.US, average.value),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(modifier = Modifier.size(8.dp))
                            Text(
                                text = pluralStringResource(
                                    R.plurals.book_detail_rating_sources,
                                    average.count,
                                    average.count
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                if (bookReviews.isEmpty()) {
                    item(key = "reviews_empty") {
                        Text(
                            text = stringResource(R.string.book_detail_reviews_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                        )
                    }
                } else {
                    items(
                        bookReviews,
                        key = { com.slukhayka.audiobooks.data.reviews.ListenerReviewCodec.documentId(it.workId, it.uid) }
                    ) { review ->
                        ReviewCard(
                            review = review,
                            workTitle = currentBook.title,
                            isOwn = listenerProfile?.uid == review.uid,
                            isPending = com.slukhayka.audiobooks.data.reviews.ListenerReviewCodec
                                .documentId(review.workId, review.uid) in pendingReviewKeys,
                            onEdit = {
                                editingReview = review
                                reviewSaveError = null
                                showReviewForm = true
                            },
                            onDelete = { reviewToDelete = review },
                            onHideAuthor = { viewModel.hideAuthor(review.authorName) },
                            deleteFocusRequester = if (listenerProfile?.uid == review.uid) {
                                reviewDeleteFocusRequester
                            } else {
                                null
                            }
                        )
                    }

                    // Spec-40 #282 — the source's own visitors' comments: a
                    // plainly-labelled simple list UNDER our cards, never mixed
                    // into them (parsed texts have no author/date/rating and do
                    // not survive card form). Absent sources render nothing.
                    sourceProfiles
                        .filter { it.visitorComments.isNotEmpty() }
                        .forEach { profile ->
                            item(key = "visitor_comments_${profile.sourceId}") {
                                VisitorCommentsSubblock(profile)
                            }
                        }
                }            }
        }
    }

    if (showAddToCollection) {
        com.slukhayka.audiobooks.ui.screens.collections.AddToCollectionSheet(
            collections = listenerCollections,
            bookId = currentBook.id,
            onDismiss = { showAddToCollection = false },
            onToggle = { collectionId, add, reason ->
                if (add) {
                    viewModel.addBookToCollection(collectionId, currentBook.id, reason)
                } else {
                    viewModel.removeBookFromCollection(collectionId, currentBook.id)
                }
            },
            onCreate = { title, description ->
                viewModel.createListenerCollection(title, description)
            }
        )
    }

    val selectedBookmarkPosition = bookmarkPosition?.takeIf { it.chapter.bookId == currentBook.id }
    if (selectedBookmarkPosition != null) {
        val currentChapterIndex = selectedBookmarkPosition.chapterIndex
        val currentChapterTitle = selectedBookmarkPosition.chapter.title
        val timestampSeconds = selectedBookmarkPosition.timestampSeconds
        val timestampLabel = MainViewModel.formatTime(timestampSeconds)
        val bookmarkSavedMessage = stringResource(
            R.string.book_detail_bookmark_saved,
            currentChapterTitle,
            timestampLabel
        )
        val bookmarkSaveError = stringResource(R.string.book_detail_bookmark_save_error)
        val defaultBookmarkNote = stringResource(
            R.string.book_detail_bookmark_default_note,
            timestampLabel
        )

        BookmarkDialog(
            timestampSeconds = timestampSeconds,
            chapterTitle = currentChapterTitle,
            onDismiss = { bookmarkPosition = null },
            onSave = { note ->
                scope.launch {
                    runCatching {
                        listeningState.addBookmark(
                            BookmarkEntity(
                                bookId = currentBook.id,
                                chapterIndex = currentChapterIndex,
                                chapterTitle = currentChapterTitle,
                                timestampSeconds = timestampSeconds,
                                note = note.trim().ifBlank { defaultBookmarkNote }
                            ),
                            chapterId = selectedBookmarkPosition.chapter.id
                        )
                    }.onSuccess {
                        snackbarHostState.showSnackbar(bookmarkSavedMessage)
                    }.onFailure {
                        snackbarHostState.showSnackbar(bookmarkSaveError)
                    }
                }
            }
        )
    }

    RestoreFocusAfterModal(
        modalVisible = bookmarkToDelete != null,
        returnFocusRequester = bookmarkDeleteOrigin,
        fallbackFocusRequester = deleteTriggerFocusRequester,
        onFocusRestored = { bookmarkDeleteOrigin = null }
    )
    bookmarkToDelete?.let { doomed ->
        val deletedMessage = stringResource(R.string.book_detail_bookmark_deleted)
        val deleteError = stringResource(R.string.book_detail_bookmark_delete_error)
        BookmarkDeleteConfirmation(
            workTitle = currentBook.title,
            bookmark = doomed,
            onConfirm = {
                bookmarkToDelete = null
                scope.launch {
                    runCatching { listeningState.deleteBookmark(doomed.id) }
                        .onSuccess { snackbarHostState.showSnackbar(deletedMessage) }
                        .onFailure { snackbarHostState.showSnackbar(deleteError) }
                }
            },
            onDismiss = { bookmarkToDelete = null }
        )
    }

    // #397 — deleting ONE chapter's offline copy keeps the rest of the book.
    pendingChapterDeleteIndex?.let { chapterIndex ->
        AlertDialog(
            onDismissRequest = { pendingChapterDeleteIndex = null },
            title = { Text(stringResource(R.string.book_detail_chapter_delete_copy)) },
            text = { Text(stringResource(R.string.book_detail_chapter_delete_copy_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    pendingChapterDeleteIndex = null
                    viewModel.removeChapterDownload(currentBook.id, chapterIndex)
                }) {
                    Text(stringResource(R.string.book_detail_bookmark_delete_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingChapterDeleteIndex = null }) {
                    Text(stringResource(R.string.book_detail_cancel))
                }
            }
        )
    }

    chapterOrderSnapshot?.let { snapshot ->
        com.slukhayka.audiobooks.ui.components.ChapterOrderDialog(
            chapters = snapshot,
            saving = savingChapterOrder,
            errorMessage = chapterOrderError,
            onDismiss = { chapterOrderSnapshot = null },
            onSave = { ids ->
                chapterOrderScope.launch {
                    savingChapterOrder = true
                    chapterOrderError = null
                    try {
                        when (viewModel.reorderImportedChapters(currentBook.id, snapshot.map { it.id }, ids)) {
                            com.slukhayka.audiobooks.data.imports.ChapterReorderResult.APPLIED,
                            com.slukhayka.audiobooks.data.imports.ChapterReorderResult.UNCHANGED -> chapterOrderSnapshot = null
                            com.slukhayka.audiobooks.data.imports.ChapterReorderResult.STALE -> chapterOrderError = chapterOrderChangedMessage
                            else -> chapterOrderError = chapterOrderFailedMessage
                        }
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        chapterOrderError = chapterOrderFailedMessage
                    } finally {
                        savingChapterOrder = false
                    }
                }
            }
        )
    }

    // Spec-53 T7 — the metadata correction form.
    if (showMetadataDialog) {
        MetadataCorrectionDialog(
            initialTitle = currentBook.title,
            initialAuthor = currentBook.author,
            initialNarrator = currentBook.narrator,
            onDismiss = { showMetadataDialog = false },
            // #855 (T2) — the book page edits the cover too.
            onSave = { title, author, narrator, coverUrl ->
                showMetadataDialog = false
                viewModel.correctBookMetadata(currentBook.id, title, author, narrator, coverUrl)
            },
            initialCoverUrl = currentBook.coverImageUrl.orEmpty()
        )
    }

    // Three-level deletion (wayfinder #28): removing from the library must
    // never silently destroy the user's audio files. This owner also keeps
    // focus on the exact launcher across sheet -> confirmation transitions.
    BookDeleteModalLifecycle(
        workTitle = currentBook.title,
        isDownloaded = currentBook.isDownloaded || currentBook.downloadState == DownloadState.PAUSED,
        showOptions = showDeleteSheet,
        showConfirmation = showDeleteDialog,
        returnFocusRequester = deleteTriggerFocusRequester,
        onRemoveFromLibrary = { viewModel.removeFromLibrary(currentBook.id) },
        onDeleteDownloadedCopy = {
            scope.launch { offlineDownloads.removeOfflineDownload(currentBook.id) }
        },
        onConfirmDelete = { viewModel.deleteBook(currentBook.id) },
        onOptionsDismiss = { showDeleteSheet = false },
        onRequestConfirmation = { showDeleteDialog = true },
        onConfirmationDismiss = { showDeleteDialog = false }
    )

    // Spec-40 #277/#278 — the review write/edit form (one form for both
    // modes; edit prefills stars/body/tag and re-sets under the same key).
    if (showReviewForm && viewModel.listenerReviews != null) {
        ListenerReviewFormSheet(
            bookTitle = currentBook.title,
            editing = editingReview,
            editionOptions = workEditionNarrators,
            defaultEditionTag = currentBook.displayNarrator,
            isSaving = reviewSaveInProgress,
            errorMessage = reviewSaveError,
            onSave = { rating, body, tag ->
                reviewSaveError = null
                reviewSaveInProgress = true
                viewModel.saveReview(reviewsWorkId, rating, body, tag, editingReview)
            },
            onDismiss = {
                if (!reviewSaveInProgress) {
                    showReviewForm = false
                    editingReview = null
                    reviewSaveError = null
                }
            }
        )
    }

    // Spec-40 #277 — deleting a review is destructive: a confirmation that
    // quotes exactly what is removed (spec-27 «destructive never neutral»).
    ReviewDeleteConfirmationOwner(
        workTitle = currentBook.title,
        review = reviewToDelete,
        returnFocusRequester = reviewDeleteFocusRequester,
        fallbackFocusRequester = deleteTriggerFocusRequester,
        onConfirm = { doomed ->
            viewModel.deleteOwnReview(doomed.workId, doomed.uid)
            reviewToDelete = null
        },
        onDismiss = { reviewToDelete = null }
    )

    // Spec-51 (#692) — reading a curated collection straight from the book
    // page. The sheet is read-only plus «Зберегти собі» (#695).
    val openPublicCollection = collectionsWithBook.firstOrNull {
        it.documentId == openPublicCollectionId && it.documentId !in reportedCollectionIds
    }
    if (openPublicCollection != null) {
        // #694 — the viewer's own stars for the opened collection; the author
        // never sees the voting control at all.
        val vote = com.slukhayka.audiobooks.ui.screens.collections.collectionVoteControls(
            viewModel.collectionVotes, openPublicCollection, listenerProfile?.uid, currentBook.id,
        )
        val authorActions = publicCollectionAuthorActions(openPublicCollection.authorId, listenerProfile?.uid)
        val personalCollectionBooks by libraryEntries.allBooks.collectAsState(initial = emptyList())
        val publicCards = rememberCatalogueCollectionBooks(sourceCatalog, openPublicCollection.bookIds)
        val publicCompleted by sourceCatalog.finishedCatalogueKeys.collectAsState(initial = emptySet())
        val publicActionState by viewModel.catalogCardActionState.collectAsState()
        com.slukhayka.audiobooks.ui.screens.collections.CollectionPage(
            title = openPublicCollection.title, onClose = { openPublicCollectionId = null },
            testTag = "book_detail_public_collection_page",
        ) {
            com.slukhayka.audiobooks.ui.screens.collections.PublicCollectionContent(
                collection = openPublicCollection,
                availableBooks = allBooks,
                catalogueBooksById = publicCards,
                completedWorkKeys = publicCompleted,
                onSearchAll = onSearchAll,
                onOpenMember = onOpenCollectionMember?.let { openMember -> { card, editionId ->
                    if ((card.key == currentBook.id || card.libraryBook?.id == currentBook.id ||
                        card.result.catalogWorkId?.takeIf(String::isNotBlank)?.let { it == currentBook.workId } == true) &&
                        (editionId == null || editionId == currentEditionId)) {
                        openPublicCollectionId = null
                    } else openMember(card, editionId)
                } },
                onHideCompletedChange = onHideCompletedChange,
                actionState = publicActionState,
                onOpenBrowser = viewModel::openCatalogBrowserRequired,
                // #695 — one rule for the gate, shared with the domain.
                originalAvailableLocally = com.slukhayka.audiobooks.data.collections.ForkPolicy
                    .canFork(
                        openPublicCollection.bookIds,
                        personalCollectionBooks.mapTo(mutableSetOf()) { it.id }
                    ),
                onSaveForYou = {
                    viewModel.saveForkOfPublished(openPublicCollection.documentId)
                    openPublicCollectionId = null
                },
                myStars = vote.stars,
                isOwn = authorActions.isOwn,
                onVote = if (authorActions.isOwn) ({ _: Int -> }) else vote.onVote,
                onReport = if (!authorActions.canReport) {
                    null
                } else {
                    {
                        viewModel.reportCollection(
                            bookId = currentBook.id,
                            documentId = openPublicCollection.documentId,
                            collectionId = openPublicCollection.collectionId
                        )
                    }
                }
            )
        }
    }
    }
}

internal fun reviewFailureNeedsSnackbar(formVisible: Boolean): Boolean = !formVisible

/** The exact Book Detail control that launched a pushed child destination. */
enum class BookDetailLinkOrigin {
    AUTHOR,
    NARRATOR,
    SERIES
}

data class PersonBookmarkControl(
    val isBookmarked: Boolean = false,
    val notifyEnabled: Boolean = true,
    val onToggle: () -> Unit = {},
    val onToggleNotify: (Boolean) -> Unit = {}
)

/**
 * #1506: the «У серії» row is state of ONE opened book, not of the screen.
 *
 * `remember(currentBookId)` makes a book switch drop the previous volumes in
 * the first frame — before any fetch — and `LaunchedEffect(currentBookId, …)`
 * cancels the previous fetch, so a late answer cannot be applied to the next
 * book. The loader stays a parameter so the invalidation rule is testable
 * without a ViewModel or network.
 */
@Composable
internal fun rememberSeriesBooks(
    currentBookId: String,
    seriesUrl: String?,
    load: suspend (String) -> List<AudiobookEntity>
): List<AudiobookEntity> {
    var inSeriesBooks by remember(currentBookId) {
        mutableStateOf<List<AudiobookEntity>>(emptyList())
    }
    LaunchedEffect(currentBookId, seriesUrl) {
        val url = seriesUrl?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        val loaded = try {
            load(url)
        } catch (e: Exception) {
            emptyList()
        }
        inSeriesBooks = loaded.filterNot { it.id == currentBookId }
    }
    return inSeriesBooks
}
