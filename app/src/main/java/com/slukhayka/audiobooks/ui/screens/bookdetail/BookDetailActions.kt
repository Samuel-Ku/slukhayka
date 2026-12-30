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
import androidx.compose.ui.graphics.Color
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
import com.slukhayka.audiobooks.data.catalog.CatalogBook
import com.slukhayka.audiobooks.data.catalog.CatalogPerson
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
import com.slukhayka.audiobooks.ui.screens.contentLanguageLabel
import com.slukhayka.audiobooks.ui.icons.PaperInkIconSizes
import com.slukhayka.audiobooks.ui.icons.PaperInkIcons
import com.slukhayka.audiobooks.ui.library.siblingNarrations
import com.slukhayka.audiobooks.ui.MainViewModel
import com.slukhayka.audiobooks.data.reviews.ReviewSaveResult
import com.slukhayka.audiobooks.ui.bookPersonPath
import com.slukhayka.audiobooks.ui.reviewWorkIdFor
import com.slukhayka.audiobooks.ui.components.BookmarkDialog
import com.slukhayka.audiobooks.ui.components.BookCoverImage
import com.slukhayka.audiobooks.ui.components.BookCoverSemantics
import com.slukhayka.audiobooks.ui.components.AppSectionHeader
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
import com.slukhayka.audiobooks.ui.library.ukPlural
import com.slukhayka.audiobooks.ui.theme.*

// #382: найдовший реальний лейбл кнопки — «Продовжити з HH:MM:SS»; такі лейбли
// не влазять в один рядок дій без розриву посередині слова («Продовж/ити»).
private const val PLAY_LABEL_ROW_LIMIT = 12

internal enum class BookDetailDownloadAction {
    Start,
    Cancel,
    Continue,
    Remove
}

internal fun bookDetailDownloadAction(
    isDownloading: Boolean,
    isPaused: Boolean,
    isDownloaded: Boolean
): BookDetailDownloadAction = when {
    isDownloading -> BookDetailDownloadAction.Cancel
    isPaused -> BookDetailDownloadAction.Continue
    isDownloaded -> BookDetailDownloadAction.Remove
    else -> BookDetailDownloadAction.Start
}

/**
 * Primary book actions reflow into a vertical stack at accessibility font
 * scale or when the play label alone is too long for one row (#382). The
 * visible and semantic controls are the same in both layouts;
 * nothing is hidden behind a TalkBack-only branch.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BookDetailPrimaryActions(
    workTitle: String,
    playLabel: String,
    streamOnly: Boolean,
    downloadAction: BookDetailDownloadAction,
    downloadProgress: Float,
    onPlay: () -> Unit,
    onDownload: () -> Unit,
    onAddBookmark: () -> Unit,
    bookmarkAvailable: Boolean = true,
    modifier: Modifier = Modifier,
    editionBook: AudiobookEntity? = null,
    resumeChapterLabel: String? = null,
    heroEditionId: String? = null,
) {
    val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale
    val progressPercent = (downloadProgress.coerceIn(0f, 1f) * 100).toInt()
    val downloadActionDescription = when (downloadAction) {
        BookDetailDownloadAction.Cancel -> stringResource(
            R.string.book_detail_download_in_progress,
            workTitle,
            progressPercent
        )
        BookDetailDownloadAction.Continue -> stringResource(
            R.string.book_detail_download_continue,
            workTitle,
            progressPercent
        )
        BookDetailDownloadAction.Remove -> stringResource(
            R.string.book_detail_download_remove,
            workTitle
        )
        BookDetailDownloadAction.Start -> stringResource(
            R.string.book_detail_download_add,
            workTitle
        )
    }
    val downloadState = stringResource(
        when (downloadAction) {
            BookDetailDownloadAction.Cancel -> R.string.book_detail_downloading
            BookDetailDownloadAction.Continue -> R.string.book_detail_download_paused
            BookDetailDownloadAction.Remove -> R.string.book_detail_downloaded
            BookDetailDownloadAction.Start -> R.string.book_detail_streaming
        }
    )
    val playAction = stringResource(R.string.book_detail_play_action, playLabel, workTitle)
    val bookmarkAction = stringResource(R.string.book_detail_add_bookmark, workTitle)
    val bookmarkUnavailable = stringResource(R.string.book_detail_bookmark_unavailable)

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (editionBook != null || !resumeChapterLabel.isNullOrBlank()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                editionBook?.let { edition ->
                    val shownInHero = edition.id == heroEditionId
                    val facts = buildList {
                        if (!shownInHero && edition.displayNarrator.isNotBlank()) {
                            add(stringResource(R.string.book_detail_narrator_label, edition.displayNarrator))
                        }
                        if (edition.language.isNotBlank()) add(contentLanguageLabel(edition.language))
                        if (!shownInHero && edition.totalDurationSeconds > 0L) add(MainViewModel.formatTime(edition.totalDurationSeconds))
                    }
                    if (facts.isNotEmpty()) {
                        Text(
                            text = facts.joinToString(" · "),
                            textAlign = TextAlign.Start,
                            style = PaperInkType.Meta,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("book_detail_playback_edition"),
                        )
                    }
                }
                if (!resumeChapterLabel.isNullOrBlank()) {
                    Text(
                        text = resumeChapterLabel,
                        style = PaperInkType.Label,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
        BoxWithConstraints(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            // #382: довгий лейбл сам по собі привід складати дії вертикально —
            // у рядку «Продовжити з HH:MM:SS» слову бракує місця навіть із
            // обтягнутим contentPadding. Короткі («Слухати», «Пауза») далі живуть
            // в одному рядку.
            val playLabelIsLong = playLabel.length > PLAY_LABEL_ROW_LIMIT
            val compactControls = LocalPaperInkDesign.current && maxWidth < 340.dp && fontScale < 1.25f &&
                (downloadAction == BookDetailDownloadAction.Start || downloadAction == BookDetailDownloadAction.Remove)
            val minimumRow = if (compactControls) 274.dp else 340.dp
            val stackActions = fontScale >= 1.5f || playLabelIsLong || maxWidth < minimumRow
            if (stackActions) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    BookDetailPlayButton(
                        label = playLabel,
                        actionDescription = playAction,
                        onClick = onPlay,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (!streamOnly) {
                        BookDetailDownloadButton(
                            action = downloadAction,
                            downloadProgress = downloadProgress,
                            actionDescription = downloadActionDescription,
                            state = downloadState,
                            onClick = onDownload,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    BookDetailBookmarkButton(
                        actionDescription = bookmarkAction,
                        onClick = onAddBookmark,
                        showLabel = true,
                        unavailableReason = bookmarkUnavailable.takeIf { !bookmarkAvailable },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BookDetailPlayButton(
                        label = playLabel,
                        actionDescription = playAction,
                        onClick = onPlay,
                        modifier = Modifier.weight(if (streamOnly) 1f else 1.2f)
                    )
                    if (!streamOnly) {
                        BookDetailDownloadButton(
                            action = downloadAction,
                            downloadProgress = downloadProgress,
                            actionDescription = downloadActionDescription,
                            state = downloadState,
                            onClick = onDownload,
                            modifier = if (compactControls) Modifier.size(48.dp) else Modifier.weight(1f),
                            iconOnly = compactControls,
                        )
                    }
                    BookDetailBookmarkButton(
                        actionDescription = bookmarkAction,
                        onClick = onAddBookmark,
                        showLabel = false,
                        unavailableReason = bookmarkUnavailable.takeIf { !bookmarkAvailable },
                        modifier = Modifier.size(if (compactControls) 48.dp else 54.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun BookDetailPlayButton(
    label: String,
    actionDescription: String,
    onClick: () -> Unit,
    modifier: Modifier
) {
    val paperInk = LocalPaperInkDesign.current
    Button(
        onClick = onClick,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (paperInk) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.primary,
            contentColor = if (paperInk) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.onPrimary,
        ),
        shape = RoundedCornerShape(AppDimens.RadiusPill),
        // #382: дефолтні 24dp по горизонталі плюс іконка з'їдали ширину слова
        // «Продовжити»; паддінг однаковий з download-кнопкою, підлога ширини
        // тримає найдовший лейбл на вузьких панелях.
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
        modifier = modifier
            .widthIn(min = 150.dp)
            .heightIn(min = if (paperInk) 56.dp else 50.dp)
            .testTag("play_book_button")
            .semantics { contentDescription = actionDescription }
    ) {
        Icon(
            imageVector = PaperInkIcons.Play,
            contentDescription = null,
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun BookDetailDownloadButton(
    action: BookDetailDownloadAction,
    downloadProgress: Float,
    actionDescription: String,
    state: String,
    onClick: () -> Unit,
    modifier: Modifier,
    iconOnly: Boolean = false
) {
    val paperInk = LocalPaperInkDesign.current
    OutlinedButton(
        onClick = onClick,
        shape = if (paperInk) {
            RoundedCornerShape(AppDimens.RadiusPill)
        } else {
            RoundedCornerShape(AppDimens.RadiusPanel)
        },
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            if (action == BookDetailDownloadAction.Remove) MaterialTheme.colorScheme.secondary
            else MaterialTheme.colorScheme.outlineVariant
        ),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = .065f),
            contentColor = if (action == BookDetailDownloadAction.Remove) MaterialTheme.colorScheme.secondary
            else MaterialTheme.colorScheme.onSurface
        ),
        // #382: спільний паддінг із play-кнопкою — жодних per-button налаштувань.
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
        modifier = modifier
            .then(if (paperInk) Modifier.horizonPanel(RoundedCornerShape(50)) else Modifier)
            .heightIn(min = if (paperInk) 56.dp else 50.dp)
            .testTag("download_offline_button")
            .semantics {
                contentDescription = actionDescription
                stateDescription = state
            }
    ) {
        if (iconOnly) {
            Icon(
                imageVector = if (action == BookDetailDownloadAction.Remove) PaperInkIcons.Downloaded else PaperInkIcons.Download,
                contentDescription = null,
                modifier = Modifier.size(com.slukhayka.audiobooks.ui.icons.PaperInkIconSizes.Chrome),
            )
        } else if (action == BookDetailDownloadAction.Cancel) {
            CircularProgressIndicator(
                progress = { downloadProgress.coerceIn(0.05f, 0.95f) },
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                stringResource(
                    R.string.book_detail_cancel_progress_short,
                    (downloadProgress.coerceIn(0f, 1f) * 100).toInt()
                )
            )
        } else {
            Icon(
                imageVector = if (action == BookDetailDownloadAction.Remove) {
                    PaperInkIcons.Downloaded
                } else {
                    PaperInkIcons.Download
                },
                contentDescription = null,
                modifier = Modifier.size(PaperInkIconSizes.CompactDisclosure)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = stringResource(
                    when (action) {
                        BookDetailDownloadAction.Continue -> R.string.book_detail_continue_short
                        BookDetailDownloadAction.Remove -> R.string.book_detail_offline_short
                        BookDetailDownloadAction.Start -> R.string.book_detail_download_short
                        BookDetailDownloadAction.Cancel -> error("handled above")
                    }
                ),
                style = MaterialTheme.typography.labelMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun BookDetailBookmarkButton(
    actionDescription: String,
    onClick: () -> Unit,
    showLabel: Boolean,
    unavailableReason: String?,
    modifier: Modifier = Modifier
) {
    val paperInk = LocalPaperInkDesign.current
    val enabled = unavailableReason == null
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = if (paperInk) {
            RoundedCornerShape(AppDimens.RadiusPill)
        } else {
            RoundedCornerShape(AppDimens.RadiusPanel)
        },
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        colors = ButtonDefaults.outlinedButtonColors(containerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = .065f)),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
        modifier = modifier
            .then(if (paperInk) Modifier.horizonPanel(RoundedCornerShape(50)) else Modifier)
            .heightIn(min = 50.dp)
            .testTag("bookmark_button")
            .semantics {
                contentDescription = actionDescription
                unavailableReason?.let { stateDescription = it }
            }
    ) {
        Icon(
            imageVector = PaperInkIcons.BookmarkAdd,
            contentDescription = null,
            tint = if (enabled) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        )
        if (showLabel) {
            Spacer(modifier = Modifier.width(6.dp))
            Text(stringResource(R.string.book_detail_add_bookmark_short), maxLines = 2)
        }
    }
}

