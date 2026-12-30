package com.slukhayka.audiobooks.ui.screens.bookdetail

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import com.slukhayka.audiobooks.ui.screens.contentLanguageLabel
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.slukhayka.audiobooks.data.catalog.CatalogBook
import com.slukhayka.audiobooks.data.catalog.CatalogPerson
import com.slukhayka.audiobooks.data.db.GenreFacetOption
import com.slukhayka.audiobooks.data.facets.NormalizedGenre
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.BookmarkEntity
import com.slukhayka.audiobooks.data.db.ChapterEntity
import com.slukhayka.audiobooks.data.db.PersonBookmarkKey
import com.slukhayka.audiobooks.data.db.DownloadState
import com.slukhayka.audiobooks.data.db.PersonRole
import com.slukhayka.audiobooks.data.downloads.OfflineDownloads
import com.slukhayka.audiobooks.data.entries.LibraryEntries
import com.slukhayka.audiobooks.data.listening.ListeningStateStore
import com.slukhayka.audiobooks.data.personbookmarks.PersonBookmarks
import com.slukhayka.audiobooks.data.source.sourceDisplayName
import com.slukhayka.audiobooks.data.source.sourceIdForUrl
import com.slukhayka.audiobooks.data.source.streamOnlyFor
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.ui.icons.PaperInkIcons
import com.slukhayka.audiobooks.ui.icons.PaperInkIconSizes
import com.slukhayka.audiobooks.ui.screens.BookDetailLinkOrigin
import com.slukhayka.audiobooks.ui.screens.PersonBookmarkControl
import com.slukhayka.audiobooks.ui.screens.BookDetailPresentation
import com.slukhayka.audiobooks.ui.screens.BookDetailSourcePresentation
import com.slukhayka.audiobooks.ui.screens.NarrationRatingRow
import com.slukhayka.audiobooks.ui.screens.ReviewStarsRow
import com.slukhayka.audiobooks.ui.screens.PersonBookmarkButton
import com.slukhayka.audiobooks.ui.library.siblingNarrations
import com.slukhayka.audiobooks.ui.MainViewModel
import com.slukhayka.audiobooks.data.reviews.ReviewSaveResult
import com.slukhayka.audiobooks.ui.bookPersonPath
import com.slukhayka.audiobooks.ui.reviewWorkIdFor
import com.slukhayka.audiobooks.ui.components.BookmarkDialog
import com.slukhayka.audiobooks.ui.components.BookCoverImage
import com.slukhayka.audiobooks.ui.components.BookCoverSemantics
import com.slukhayka.audiobooks.ui.components.AppSectionHeader
import com.slukhayka.audiobooks.ui.components.BookRow
import com.slukhayka.audiobooks.ui.components.MetadataChip
import com.slukhayka.audiobooks.ui.components.PosterCard
import com.slukhayka.audiobooks.ui.components.RestoreFocusAfterModal
import com.slukhayka.audiobooks.ui.components.accessibilityModalBackground
import com.slukhayka.audiobooks.ui.components.accessibilityPane
import com.slukhayka.audiobooks.ui.displayAuthor
import com.slukhayka.audiobooks.ui.displayNarrator
import com.slukhayka.audiobooks.ui.library.BookPlayState
import com.slukhayka.audiobooks.ui.library.bookPlayLabel
import com.slukhayka.audiobooks.ui.library.bookPlayState
import com.slukhayka.audiobooks.ui.library.bookPositionAndTotal
import com.slukhayka.audiobooks.ui.theme.*

/** Keep playback in the identity block, before secondary metadata on phones. */
@Composable
fun BookDetailIdentityHeader(
    book: AudiobookEntity,
    presentation: BookDetailPresentation,
    universeName: String? = null,
    narrationAverage: Double? = null,
    narrationVoteCount: Int = 0,
    ownNarrationRating: Int? = null,
    canRateNarration: Boolean = false,
    /** #1383 — why rating is unavailable, or null when it is possible. */
    narrationRateUnavailableReason: Int? = null,
    onRateNarration: (Int) -> Unit = {},
    onDeleteNarrationRating: (() -> Unit)? = null,
    narrationRatingDeleteFocusRequester: FocusRequester? = null,
    onAuthorClick: (String) -> Unit = {},
    onNarratorClick: (String) -> Unit = {},
    onSeriesClick: (String, String) -> Unit = { _, _ -> },
    requestInitialFocus: Boolean = true,
    onInitialFocusHandled: () -> Unit = {},
    returnFocusOrigin: BookDetailLinkOrigin? = null,
    onChildRouteOpened: (BookDetailLinkOrigin) -> Unit = {},
    onReturnFocusRestored: (BookDetailLinkOrigin) -> Unit = {},
    authorBookmark: PersonBookmarkControl = PersonBookmarkControl(),
    narratorBookmark: PersonBookmarkControl = PersonBookmarkControl(),
    genreFacets: List<GenreFacetOption>? = null,
    onGenreClick: ((String) -> Unit)? = null,
    artworkAccent: Color? = null,
    onArtworkLoaded: ((android.graphics.drawable.Drawable) -> Unit)? = null,
    playbackActions: (@Composable () -> Unit)? = null,
) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("book_detail_cover")
            .padding(horizontal = PaperInkDimens.SpacePage)
            .padding(top = 8.dp, bottom = 4.dp),
    ) {
        val inlineCover = maxWidth >= 300.dp && LocalDensity.current.fontScale < 1.5f
        val coverWidth = when {
            !inlineCover -> 96.dp
            maxWidth < 340.dp -> maxWidth * .31f
            else -> (maxWidth * .35f).coerceAtMost(164.dp)
        }
        var aspect by remember(book.id, book.coverImageUrl) { mutableStateOf(2f / 3f) }
        val cover: @Composable () -> Unit = {
            val shape = RoundedCornerShape(12.dp)
            val glow = if (LocalHorizonGlass.current) artworkAccent else null
            val intensity = if (LocalPaperInkDarkTheme.current) .52f else .16f
            BookCoverImage(
                book = book,
                semantics = BookCoverSemantics.Decorative,
                modifier = Modifier
                    .width(coverWidth)
                    .aspectRatio(aspect)
                    .drawBehind {
                        if (glow != null) {
                            val radius = size.maxDimension * 1.15f
                            drawCircle(
                                brush = Brush.radialGradient(
                                    0f to glow.copy(alpha = intensity),
                                    .42f to glow.copy(alpha = intensity * .72f),
                                    1f to glow.copy(alpha = 0f),
                                    radius = radius,
                                ),
                                radius = radius,
                            )
                        }
                    }
                    .shadow(18.dp, shape)
                    .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = .14f), shape)
                    .testTag("book_detail_cover_art"),
                contentScale = ContentScale.Fit,
                onImageLoaded = { image ->
                    if (image.intrinsicWidth > 0 && image.intrinsicHeight > 0) {
                        aspect = (image.intrinsicWidth.toFloat() / image.intrinsicHeight).coerceIn(.6f, 1.6f)
                    }
                    onArtworkLoaded?.invoke(image)
                },
                typographicFallback = false,
            )
        }
        Column(Modifier.fillMaxWidth()) {
            BookDetailCanonicalSummary(
                presentation = presentation,
                startAligned = true,
                entryFocusKey = book.id,
                universeName = universeName,
                narrationAverage = narrationAverage,
                narrationVoteCount = narrationVoteCount,
                ownNarrationRating = ownNarrationRating,
                canRateNarration = canRateNarration,
                narrationRateUnavailableReason = narrationRateUnavailableReason,
                onRateNarration = onRateNarration,
                onDeleteNarrationRating = onDeleteNarrationRating,
                narrationRatingDeleteFocusRequester = narrationRatingDeleteFocusRequester,
                onAuthorClick = onAuthorClick,
                onNarratorClick = onNarratorClick,
                onSeriesClick = onSeriesClick,
                requestInitialFocus = requestInitialFocus,
                onInitialFocusHandled = onInitialFocusHandled,
                returnFocusOrigin = returnFocusOrigin,
                onChildRouteOpened = onChildRouteOpened,
                onReturnFocusRestored = onReturnFocusRestored,
                authorBookmark = authorBookmark,
                narratorBookmark = narratorBookmark,
                genreFacets = genreFacets,
                onGenreClick = onGenreClick,
                playbackActions = playbackActions,
                cover = cover,
                inlineCover = inlineCover,
                language = book.language,
            )
        }
    }
}

/** The production Work/Edition summary consumed by both the page and snapshots. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BookDetailCanonicalSummary(
    presentation: BookDetailPresentation,
    // F31 — the compact hero puts this summary BESIDE the cover, so its text
    // reads from the start edge instead of being centred. Standalone callers
    // (snapshots, tests) keep the centred default.
    startAligned: Boolean = false,
    entryFocusKey: Any = presentation.title,
    universeName: String? = null,
    narrationAverage: Double? = null,
    narrationVoteCount: Int = 0,
    ownNarrationRating: Int? = null,
    canRateNarration: Boolean = false,
    /** #1383 — why rating is unavailable, or null when it is possible. */
    narrationRateUnavailableReason: Int? = null,
    onRateNarration: (Int) -> Unit = {},
    onDeleteNarrationRating: (() -> Unit)? = null,
    narrationRatingDeleteFocusRequester: FocusRequester? = null,
    onAuthorClick: (String) -> Unit = {},
    onNarratorClick: (String) -> Unit = {},
    onSeriesClick: (String, String) -> Unit = { _, _ -> },
    requestInitialFocus: Boolean = true,
    onInitialFocusHandled: () -> Unit = {},
    returnFocusOrigin: BookDetailLinkOrigin? = null,
    onChildRouteOpened: (BookDetailLinkOrigin) -> Unit = {},
    onReturnFocusRestored: (BookDetailLinkOrigin) -> Unit = {},
    authorBookmark: PersonBookmarkControl = PersonBookmarkControl(),
    narratorBookmark: PersonBookmarkControl = PersonBookmarkControl(),
    genreFacets: List<GenreFacetOption>? = null,
    onGenreClick: ((String) -> Unit)? = null,
    playbackActions: (@Composable () -> Unit)? = null,
    cover: (@Composable () -> Unit)? = null,
    inlineCover: Boolean = false,
    language: String = "",
) {
    val currentEditionState = stringResource(R.string.book_detail_current_edition)
    val titleFocusRequester = remember(entryFocusKey) { FocusRequester() }
    val authorFocusRequester = remember { FocusRequester() }
    val narratorFocusRequester = remember { FocusRequester() }
    val seriesFocusRequester = remember { FocusRequester() }
    LaunchedEffect(entryFocusKey, requestInitialFocus, returnFocusOrigin) {
        if (requestInitialFocus && returnFocusOrigin == null) {
            withFrameNanos { }
            val focused = titleFocusRequester.requestFocus()
            if (focused) onInitialFocusHandled()
        }
    }
    LaunchedEffect(returnFocusOrigin) {
        val origin = returnFocusOrigin ?: return@LaunchedEffect
        withFrameNanos { }
        val restored = when (origin) {
            BookDetailLinkOrigin.AUTHOR -> authorFocusRequester.requestFocus()
            BookDetailLinkOrigin.NARRATOR -> narratorFocusRequester.requestFocus()
            BookDetailLinkOrigin.SERIES -> seriesFocusRequester.requestFocus()
        }
        if (restored) onReturnFocusRestored(origin)
    }
    val identity: @Composable () -> Unit = {
        Text(
            text = presentation.title,
            style = when {
                inlineCover -> PaperInkType.BookTitlePlayer.copy(fontSize = 25.sp, lineHeight = 29.sp)
                else -> MaterialTheme.typography.headlineMedium
            },
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = if (startAligned) Int.MAX_VALUE else 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = if (startAligned) TextAlign.Start else TextAlign.Center,
            modifier = Modifier
                .testTag("book_detail_title")
                .focusRequester(titleFocusRequester)
                .focusable()
                .semantics { heading() }
        )
        if (presentation.author.isNotBlank()) {
            BoxWithConstraints(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = if (startAligned) Alignment.CenterStart else Alignment.Center
            ) {
                val textMaxWidth = (maxWidth - 48.dp).coerceAtLeast(0.dp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (startAligned) presentation.author
                            else stringResource(R.string.book_detail_author_label, presentation.author),
                        style = if (startAligned) PaperInkType.Body else PaperInkType.SectionTitle,
                        color = if (startAligned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        textAlign = if (startAligned) TextAlign.Start else TextAlign.Center,
                        modifier = Modifier
                            .widthIn(max = textMaxWidth)
                            .focusRequester(authorFocusRequester)
                            .focusProperties { canFocus = true }
                            // #766 B — ORDER MATTERS: with heightIn applied BEFORE
                            // clickable, the touch target measured the text's natural
                            // height (~40dp) even though the layout box was 48dp, and
                            // ATF (TouchTargetSizeCheck) flagged it. The clickable must
                            // wrap the constrained layout.
                            .testTag("book_detail_author_link")
                            .clickable {
                                onChildRouteOpened(BookDetailLinkOrigin.AUTHOR)
                                onAuthorClick(presentation.author)
                            }
                            .heightIn(min = 48.dp)
                            .wrapContentHeight(Alignment.CenterVertically)
                    )
                    PersonBookmarkButton(
                        isBookmarked = authorBookmark.isBookmarked,
                        notifyEnabled = authorBookmark.notifyEnabled,
                        personName = presentation.author,
                        onToggle = authorBookmark.onToggle,
                        onToggleNotify = authorBookmark.onToggleNotify,
                        testTag = "book_detail_author_bookmark"
                    )
                }
            }
        }
        FlowRow(
            modifier = Modifier.testTag("book_detail_metadata_chips"),
            itemVerticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(
                8.dp,
                if (startAligned) Alignment.Start else Alignment.CenterHorizontally,
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val genres = if (!genreFacets.isNullOrEmpty()) {
                genreFacets.map { NormalizedGenre(it.id, it.label) }.distinctBy { it.id }
            } else {
                com.slukhayka.audiobooks.ui.components.sourceGenreLabels(presentation.genre)
            }
            genres.forEach { genre ->
                // The whole target stays at least 48 dp; the visual label hugs its text.
                Box(
                    modifier = Modifier
                        .testTag("book_detail_genre_${genre.id}")
                        .then(if (onGenreClick != null) Modifier
                            .clickable(role = Role.Button) { onGenreClick(genre.id) }
                            .sizeIn(minWidth = AppDimens.TouchTarget, minHeight = AppDimens.TouchTarget)
                        else Modifier),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = genre.label,
                            style = PaperInkType.Meta,
                            color = if (onGenreClick != null) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (onGenreClick != null) {
                            Spacer(Modifier.width(4.dp))
                            Icon(
                                PaperInkIcons.ChevronRight,
                                null,
                                Modifier.size(PaperInkIconSizes.CompactDisclosure),
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }
            if (language.isNotBlank()) {
                Text(contentLanguageLabel(language), style = PaperInkType.Meta, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (presentation.narrator.isNotBlank()) {
            BoxWithConstraints(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = if (startAligned) Alignment.CenterStart else Alignment.Center
            ) {
                val textMaxWidth = (maxWidth - 48.dp).coerceAtLeast(0.dp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(
                            if (startAligned) R.string.player_narrated_by else R.string.book_detail_narrator_label,
                            presentation.narrator
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = if (startAligned) TextAlign.Start else TextAlign.Center,
                        modifier = Modifier
                            .widthIn(max = textMaxWidth)
                            .focusRequester(narratorFocusRequester)
                            .focusProperties { canFocus = true }
                            // #766 B — ORDER MATTERS: with heightIn applied BEFORE
                            // clickable, the touch target measured the text's natural
                            // height (~40dp) even though the layout box was 48dp, and
                            // ATF (TouchTargetSizeCheck) flagged it. The clickable must
                            // wrap the constrained layout.
                            .testTag("book_detail_narrator_link")
                            .clickable {
                                onChildRouteOpened(BookDetailLinkOrigin.NARRATOR)
                                onNarratorClick(presentation.narrator)
                            }
                            .heightIn(min = 48.dp)
                            .wrapContentHeight(Alignment.CenterVertically)
                            .semantics { stateDescription = currentEditionState }
                    )
                    PersonBookmarkButton(
                        isBookmarked = narratorBookmark.isBookmarked,
                        notifyEnabled = narratorBookmark.notifyEnabled,
                        personName = presentation.narrator,
                        onToggle = narratorBookmark.onToggle,
                        onToggleNotify = narratorBookmark.onToggleNotify,
                        testTag = "book_detail_narrator_bookmark"
                    )
                }
            }
        }
        val chaptersKnown = presentation.totalChapters > 0
        val durationKnown = presentation.totalDurationSeconds > 0L
        val facts = buildList {
            if (chaptersKnown) add(pluralStringResource(
                R.plurals.chapter_count, presentation.totalChapters, presentation.totalChapters
            ))
            if (durationKnown) add(MainViewModel.formatTime(presentation.totalDurationSeconds))
        }
        if (facts.isNotEmpty()) {
            Text(
                text = facts.joinToString(" · "),
                style = PaperInkType.Meta,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("book_detail_playback_edition"),
            )
        }
    }
    if (cover != null && inlineCover) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            cover()
            Column(Modifier.weight(1f)) { identity() }
        }
    } else {
        if (cover != null) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { cover() }
            Spacer(Modifier.height(12.dp))
        }
        identity()
    }
    playbackActions?.let { actions ->
        Spacer(Modifier.height(12.dp))
        actions()
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .5f))
    }
    // ADR-0023: only the current narration is rated here.
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = if (startAligned) Alignment.CenterStart else Alignment.Center,
    ) {
        NarrationRatingRow(
            average = narrationAverage,
            voteCount = narrationVoteCount,
            ownRating = ownNarrationRating,
            canRate = canRateNarration,
            unavailableReasonRes = narrationRateUnavailableReason,
            onRate = onRateNarration,
            onDeleteOwn = onDeleteNarrationRating,
            deleteFocusRequester = narrationRatingDeleteFocusRequester,
            startAligned = startAligned,
            compact = startAligned,
            modifier = Modifier.padding(vertical = 4.dp)
        )
    }
    if (playbackActions != null && (canRateNarration || narrationAverage != null)) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .5f))
    }
    universeName?.takeIf(String::isNotBlank)?.let { name ->
        Spacer(modifier = Modifier.height(AppDimens.SpaceSm))
        BookUniverseLine(name)
    }
    val seriesTitle = presentation.seriesTitle.orEmpty()
    if (seriesTitle.isNotBlank()) {
        Spacer(modifier = Modifier.height(AppDimens.SpaceSm))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("book_detail_series_row"),
            horizontalArrangement = if (startAligned) Arrangement.Start else Arrangement.Center
        ) {
            SeriesPill(
                seriesTitle = seriesTitle,
                seriesIndex = presentation.seriesIndex ?: 0,
                modifier = Modifier.focusRequester(seriesFocusRequester)
                    .focusProperties { canFocus = true },
                onClick = {
                    presentation.seriesUrl?.takeIf(String::isNotBlank)?.let { url ->
                        onChildRouteOpened(BookDetailLinkOrigin.SERIES)
                        onSeriesClick(seriesTitle, url)
                    }
                }
            )
        }
    }
}

@Composable
fun BookDetailDescription(presentation: BookDetailPresentation) {
    val description = presentation.description
    if (description.isBlank()) return
    var expanded by rememberSaveable(description) { mutableStateOf(false) }
    var truncated by remember(description) { mutableStateOf(false) }
    AppSectionHeader(
        title = stringResource(R.string.book_detail_about),
        horizontalPadding = 0.dp,
        topPadding = 8.dp
    )
    Text(
        text = description,
        style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 23.sp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = if (expanded) Int.MAX_VALUE else 5,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { if (!expanded) truncated = it.hasVisualOverflow },
        modifier = Modifier.testTag("book_detail_description")
    )
    if (expanded || truncated) {
        TextButton(
            onClick = { expanded = !expanded },
            contentPadding = PaddingValues(0.dp),
            modifier = Modifier.heightIn(min = 48.dp).testTag("book_detail_description_toggle")
        ) {
            Text(stringResource(if (expanded) R.string.book_detail_less else R.string.book_detail_read_more))
            Icon(
                if (expanded) PaperInkIcons.ChevronUp else PaperInkIcons.ChevronDown,
                null,
                Modifier.size(PaperInkIconSizes.CompactAction)
            )
        }
    }
}

@Composable
fun BookDetailSourceSection(
    presentation: BookDetailPresentation,
    assessmentActions: SourceAssessmentActions? = null
) {
    if (presentation.sources.isEmpty()) return
    // v1.4 E4 / spec-46 T10 (#571, ADR-0033): the «Джерело/Джерела» heading is
    // the canonical AppSectionHeader — the last free-standing `Text(titleMedium
    // Bold)` + heading() on the book page. The singular/plural split (#572)
    // stays: one source is not a «Джерела» section.
    AppSectionHeader(
        title = stringResource(
            if (presentation.sources.size == 1) R.string.book_detail_source_heading_one
            else R.string.book_detail_source_heading_many
        )
    )
    presentation.sources.forEach { source ->
        WorkSourceRowCard(
            source = source,
            workTitle = presentation.title,
            assessmentActions = assessmentActions
        )
    }
}

/**
 * Spec-23 T5/#426 — one informational row of the book page's «Джерела»
 * section: a source that carries the Work.
 *
 * v1.4 E4 / spec-46 T10 (#571, ADR-0033): the row is the canonical [BookRow]
 * now — «divider not border» (ADR-0018) — instead of its own bordered
 * `Surface`. Slots: the source icon is [BookRow]'s `leading`, the two state
 * markers («Поточна» / «Тільки стрімінг») ride the `badges` chip slot, the
 * source's rating is the `stats` fact line, and the source's DIFFERING
 * metadata (narrator/genres/description — the work's own values are already in
 * the summary above) rides the free-form `footnote` block inside the text
 * column. No `trailing` and no [BookRow] click: the block is informational —
 * playback picks the source through the shared coordinator, so a detail-page
 * tap must never become an implicit source switch.
 * [isCurrent] marks the source the library row itself came from. Pure
 * `@Composable` — pinned by the snapshot seam from fixture rows.
 */
@Composable
fun WorkSourceRowCard(
    source: BookDetailSourcePresentation,
    workTitle: String = "",
    assessmentActions: SourceAssessmentActions? = null
) {
    // The canonical BookRow stays informational and unclickable; its
    // assessment facts and actions live in a sibling block below it.
    Column(Modifier.fillMaxWidth()) {
        WorkSourceRowContent(source, workTitle)
        SourceAssessmentBlock(source, assessmentActions)
    }
}

@Composable
private fun WorkSourceRowContent(
    source: BookDetailSourcePresentation,
    workTitle: String
) {
    val contextualTitle = workTitle.takeIf(String::isNotBlank)
        ?: stringResource(R.string.book_detail_accent_book)
    val actionDescription = if (source.selectable) {
        stringResource(R.string.book_detail_play_source, contextualTitle, source.name)
    } else {
        stringResource(R.string.book_detail_source_summary, source.name, contextualTitle)
    }
    val sourceState = stringResource(
        if (source.isCurrent) R.string.book_detail_current_source
        else R.string.book_detail_other_source
    ).let { base ->
        if (source.streamOnly) stringResource(R.string.book_detail_source_stream_only, base) else base
    }
    BookRow(
        title = source.name,
        leading = {
            Icon(
                imageVector = if (source.selectable) PaperInkIcons.Play else Icons.Outlined.Public,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .size(AppDimens.TouchTarget)
                    .padding(14.dp)
            )
        },
        badges = {
            // «Поточна» / «Тільки стрімінг» are chip slots (E4 AC4). Both are
            // non-interactive MetadataChip facts, never a second control.
            if (source.isCurrent) {
                MetadataChip(
                    modifier = Modifier.testTag(SourceStateChipTags.CURRENT),
                    source = stringResource(R.string.book_detail_source_current)
                )
            }
            if (source.streamOnly) {
                if (source.isCurrent) Spacer(modifier = Modifier.width(AppDimens.SpaceXs))
                MetadataChip(
                    modifier = Modifier.testTag(SourceStateChipTags.STREAM_ONLY),
                    text = stringResource(R.string.book_detail_stream_only)
                )
            }
        },
        stats = source.rating?.let { rating ->
            stringResource(
                R.string.book_detail_source_rating,
                "%.1f".format(java.util.Locale.US, rating)
            )
        },
        statsIcon = if (source.rating != null) PaperInkIcons.Star else null,
        footnoteInColumn = true,
        footnote = {
            source.differingNarrator?.let { narrator ->
                Text(
                    text = stringResource(R.string.book_detail_source_narrator, narrator),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (source.differingGenres.isNotEmpty()) {
                Text(
                    text = stringResource(
                        R.string.book_detail_source_genres,
                        source.differingGenres.joinToString(" · ")
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            source.differingDescription?.let { description ->
                Text(
                    text = stringResource(R.string.book_detail_source_description, description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        stateDescription = sourceState,
        contentDescription = actionDescription,
        selected = source.isCurrent,
        testTag = "work_source_${source.sourceId}"
    )
}

/** Test seams for the two «Джерела» state chips (spec-46 T10, E4 AC4). */
object SourceStateChipTags {
    const val CURRENT = "source_state_current_chip"
    const val STREAM_ONLY = "source_state_stream_only_chip"
}

/**
 * ADR-0011 — one row of the book page's «Інші начитки» section: another
 * rendition of the same Work. The narrator is the rendition identity
 * (ADR-0010); the row shows it plus the source the card came from, and
 * tapping it opens that card — the narration selection.
 *
 * v1.4 E4 / spec-46 T10 (#571, ADR-0033): the canonical [BookRow] — the
 * rendition icon is the `leading` slot, the language is the `badges` chip
 * slot (spec-45 #495), the source name is the `stats` fact line, and the
 * rendition's own average (ADR-0023) rides the `trailing` slot so it stays
 * end-aligned outside the merged text block. This is the one book-page row
 * that keeps a click: it opens another narration. Pure `@Composable`.
 */
@Composable
fun NarrationRowCard(
    sibling: com.slukhayka.audiobooks.data.db.AudiobookEntity,
    average: Double? = null,
    voteCount: Int = 0,
    onClick: () -> Unit
) {
    val narrator = sibling.narrator.takeIf { it.isNotBlank() }
        ?: stringResource(R.string.book_detail_unknown_narrator)
    val sourceName = sourceDisplayName(sourceIdForUrl(sibling.sourceUrl))
    val actionDescription = stringResource(
        R.string.book_detail_open_edition,
        narrator,
        sibling.title,
        sourceName
    )
    val otherEditionState = stringResource(R.string.book_detail_other_edition)
    BookRow(
        title = narrator,
        leading = {
            Icon(
                imageVector = Icons.Outlined.RecordVoiceOver,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .size(AppDimens.TouchTarget)
                    .padding(14.dp)
            )
        },
        badges = {
            // Spec-45 (#405) T7 (#495): this rendition's language — one
            // EN/UA chip next to the narrator; unknown renders nothing.
            if (sibling.language.isNotBlank()) {
                MetadataChip(language = sibling.language)
            }
        },
        stats = sourceName,
        trailing = {
            // ADR-0023 (#357): this rendition's own average — shown only when
            // votes exist (honest absence, ADR-0014).
            if (average != null) {
                Column(horizontalAlignment = Alignment.End) {
                    ReviewStarsRow(rating = kotlin.math.round(average).toInt(), starSize = PaperInkIconSizes.DismissBadge)
                    Text(
                        text = String.format(java.util.Locale.US, "%.1f", average) + " · $voteCount",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("narration_rating_average_${sibling.id}")
                    )
                }
            }
        },
        stateDescription = otherEditionState,
        contentDescription = actionDescription,
        onClick = onClick,
        testTag = "narration_${sibling.id}"
    )
}
