package com.slukhayka.audiobooks.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.slukhayka.audiobooks.data.universe.SeriesRef
import com.slukhayka.audiobooks.data.db.WorkEntity
import com.slukhayka.audiobooks.data.universe.SeriesUniverseContext
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.ui.MainViewModel
import com.slukhayka.audiobooks.ui.components.BookRow
import com.slukhayka.audiobooks.ui.components.AppSectionHeader
import com.slukhayka.audiobooks.ui.components.EmptyState
import com.slukhayka.audiobooks.ui.components.IndexScreenScaffold
import com.slukhayka.audiobooks.ui.components.MetadataChip
import com.slukhayka.audiobooks.ui.components.SectionHeaderLevel
import com.slukhayka.audiobooks.ui.theme.*

/**
 * Full-screen list of every book in a 4read.org series (cycle) — spec #8
 * ticket T8. Opened from the "Цикли" row of the Explore screen; the book list
 * is fetched (and upserted) from the series page, then rendered as the
 * standard [BookRow] rows.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SeriesScreen(
    viewModel: MainViewModel,
    onBackClick: () -> Unit,
    onBookClick: (String) -> Unit,
    restoreFocusBookId: String? = null,
    onBookFocusRestored: (String) -> Unit = {},
    listState: LazyListState = rememberLazyListState(),
    onNeighbourClick: (WorkEntity) -> Unit = viewModel::openSeriesNeighbour
) {
    val catalogContext by viewModel.catalogSeriesContext.collectAsState()
    val positions by viewModel.catalogSeriesPositions.collectAsState()
    val series by viewModel.selectedSeries.collectAsState()
    val books by viewModel.seriesBooks.collectAsState()
    val ownedLoading by viewModel.isSeriesLoading.collectAsState()
    val neighboursLoading by viewModel.seriesNeighboursLoading.collectAsState()
    val isLoading = ownedLoading || neighboursLoading
    val loadFailed by viewModel.seriesLoadFailed.collectAsState()
    // Spec-25 (#171): the universe of the opened series (header block).
    val seriesUniverse by viewModel.selectedSeriesUniverse.collectAsState()
    // #734 — the cycle's Дзеркало neighbours (known, not owned).
    val neighbours by viewModel.seriesNeighbours.collectAsState()
    val progress by viewModel.selectedSeriesProgress.collectAsState()

    val ownWorks = remember(books) { com.slukhayka.audiobooks.ui.library.workCards(books).map { it.primary } }
    val totalWorks = remember(ownWorks, neighbours) { (ownWorks.map { it.workId ?: it.mergeKey.ifBlank { it.id } } + neighbours.map { it.id }).distinct().size }
    val catalogOrder = remember(ownWorks, neighbours, positions) {
        (ownWorks.map { SeriesDisplayEntry(it, null) } + neighbours.map { SeriesDisplayEntry(null, it) })
            .distinctBy { it.key }.sortedWith(compareBy<SeriesDisplayEntry> { positions[it.key] ?: it.position ?: Int.MAX_VALUE }.thenBy { it.title }.thenBy { it.key })
    }
    val currentSeries = series ?: return
    val progressLabel = stringResource(R.string.series_known_progress, progress.finishedWorks, progress.knownWorks)
    val gapNumbers = progress.gaps.joinToString(", ") { gap ->
        if (gap.first == gap.last) gap.first.toString() else "${gap.first}–${gap.last}"
    }
    val gapsLabel = if (gapNumbers.isNotEmpty()) stringResource(R.string.series_number_gaps, gapNumbers) else null
    val returnFocusRequester = remember { FocusRequester() }

    // v1.4 E6 (ADR-0033): the honest count rides the scaffold's subtitle
    // (R10), rendered only when it is real (ADR-0014).
    IndexScreenScaffold(
        title = currentSeries.title,
        onBackClick = onBackClick,
        subtitle = if (!isLoading && !loadFailed && totalWorks > 0) {
            pluralStringResource(R.plurals.book_in_cycle_count, totalWorks, totalWorks)
        } else {
            null
        }
    ) { padding ->
        LaunchedEffect(restoreFocusBookId, ownWorks, neighbours, isLoading, loadFailed, seriesUniverse) {
            val bookId = restoreFocusBookId ?: return@LaunchedEffect
            if (isLoading || loadFailed) return@LaunchedEffect
            val ownedIndex = ownWorks.indexOfFirst { it.id == bookId }
            val neighbourIndex = neighbours.indexOfFirst { it.id == bookId }
            val bookIndex = if (catalogContext) catalogOrder.indexOfFirst { it.key == bookId || it.book?.id == bookId } else if (ownedIndex >= 0) ownedIndex else if (neighbourIndex >= 0)
                ownWorks.size + (if (ownWorks.isNotEmpty()) 1 else 0) + neighbourIndex else -1
            if (bookIndex < 0) return@LaunchedEffect
            // The count moved into the scaffold's subtitle (v1.4 E6); only
            // the universe block (when present) precedes the rows now.
            val headerOffset = if (seriesUniverse != null) 1 else 0
            listState.scrollToItem(bookIndex + headerOffset)
            withFrameNanos { }
            if (runCatching { returnFocusRequester.requestFocus() }.getOrDefault(false)) {
                onBookFocusRestored(bookId)
            }
        }
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .testTag("series_screen")
                .semantics {
                    if (!isLoading && !loadFailed && progress.knownWorks > 0) {
                        stateDescription = listOfNotNull(progressLabel, gapsLabel).joinToString(". ")
                        progressBarRangeInfo = ProgressBarRangeInfo(progress.finishedWorks.toFloat(), 0f..progress.knownWorks.toFloat())
                    }
                },
            contentPadding = PaddingValues(bottom = AppDimens.SpaceAboveMiniPlayer, top = 8.dp)
        ) {
            when {
                isLoading -> {
                    item {
                        val loadingLabel = stringResource(R.string.secondary_loading)
                        EmptyState(
                            icon = Icons.Filled.Info,
                            title = loadingLabel,
                            body = "",
                            iconContent = {
                                CircularProgressIndicator(
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .size(28.dp)
                                        .semantics { contentDescription = loadingLabel }
                                )
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(48.dp)
                        )
                    }
                }

                loadFailed -> {
                    item {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(48.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            EmptyState(
                                icon = Icons.Filled.Warning,
                                title = stringResource(R.string.secondary_series_error),
                                body = "",
                                stateDescription = stringResource(R.string.secondary_state_error),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }

                ownWorks.isEmpty() && neighbours.isEmpty() -> {
                    item {
                        EmptyState(
                            icon = Icons.Filled.Info,
                            title = stringResource(R.string.secondary_series_empty),
                            body = "",
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(48.dp)
                        )
                    }
                }

                else -> {
                    // Spec-25 (#171): the universe block — name, position in
                    // the universe, tappable precedes/follows chips. Absent
                    // for an unseeded series (silent).
                    seriesUniverse?.let { universe ->
                        item {
                            SeriesUniverseHeader(
                                context = universe,
                                onOpenSeries = { ref ->
                                    viewModel.openSeries(ref.title, ref.url.orEmpty())
                                }
                            )
                        }
                    }
                    // The count lives in the scaffold's subtitle (v1.4 E6,
                    // ADR-0033; spec-27 #186 BUG-005/006 pluralization
                    // preserved).
                    if (catalogContext) {
                        items(catalogOrder, key = { it.key }) { entry ->
                            val focusModifier = if (entry.key == restoreFocusBookId || entry.book?.id == restoreFocusBookId)
                                Modifier.focusRequester(returnFocusRequester) else Modifier
                            entry.book?.let { book ->
                                BookRow(book = book, onClick = { onBookClick(book.id) },
                                    onPlayClick = { viewModel.playAudiobook(book); viewModel.setShowFullPlayer(true) }, modifier = focusModifier)
                            }
                            entry.work?.let { work -> SeriesNeighbourRow(work, { onNeighbourClick(work) }, focusModifier) }
                        }
                    } else {
                    items(ownWorks, key = { it.workId ?: it.mergeKey.ifBlank { it.id } }) { book ->
                        BookRow(
                            book = book,
                            onClick = { onBookClick(book.id) },
                            onPlayClick = {
                                viewModel.playAudiobook(book)
                                viewModel.setShowFullPlayer(true)
                            },
                            modifier = if (book.id == restoreFocusBookId) {
                                Modifier.focusRequester(returnFocusRequester)
                            } else {
                                Modifier
                            }
                        )
                    }
                    // #734 — neighbours from the Дзеркало: known but not owned
                    // Works of this cycle, marked and imported on tap.
                    if (neighbours.isNotEmpty()) {
                        if (ownWorks.isNotEmpty()) {
                            item(key = "series_mirror_header") {
                                AppSectionHeader(title = stringResource(R.string.series_mirror_neighbours), level = SectionHeaderLevel.GROUP)
                            }
                        }
                        items(neighbours, key = { "mirror-${it.id}" }) { work ->
                            SeriesNeighbourRow(
                                work = work,
                                onClick = { onNeighbourClick(work) },
                                modifier = if (work.id == restoreFocusBookId) Modifier.focusRequester(returnFocusRequester) else Modifier
                            )
                        }
                    }
                    }
                }
            }
        }
    }
}

/**
 * #734 — one Дзеркало neighbour row of a series: a known Work the listener
 * does not own yet, marked as a find and opened (imported) on tap.
 */
@Composable
private fun SeriesNeighbourRow(work: WorkEntity, onClick: () -> Unit, modifier: Modifier = Modifier) {
    BookRow(title = work.title, author = work.author.takeIf { it.isNotBlank() }, coverUrl = work.coverImageUrl,
        onClick = onClick, modifier = modifier,
        testTag = "series_neighbour_${work.id}",
        footnote = { MetadataChip(text = stringResource(R.string.author_mirror_neighbour)) })
}

/**
 * Spec-25 (#171) — the series screen's universe header: the universe name,
 * the series' position inside it and the tappable «Передує: …» /
 * «Продовжує: …» chips that jump between related series in reading order.
 * Public (not private) so the snapshot seam can pin the block with fixture
 * data; renders nothing itself for a single-series universe beyond the name.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SeriesUniverseHeader(
    context: SeriesUniverseContext,
    onOpenSeries: (SeriesRef) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .testTag("series_universe_header")
    ) {
        Text(
            text = stringResource(R.string.book_detail_universe_line, context.universeName),
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.semantics { heading() }
        )
        if (context.totalInUniverse > 1) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = stringResource(
                    R.string.series_cycle_position,
                    context.position,
                    context.totalInUniverse
                ),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (context.precedes != null || context.follows != null) {
            Spacer(modifier = Modifier.height(6.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                context.precedes?.let { ref ->
                    AssistChip(
                        onClick = { onOpenSeries(ref) },
                        label = { Text(stringResource(R.string.bookdetail_precedes, ref.title)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
                context.follows?.let { ref ->
                    AssistChip(
                        onClick = { onOpenSeries(ref) },
                        label = { Text(stringResource(R.string.bookdetail_continues, ref.title)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
        }
    }
}

private data class SeriesDisplayEntry(val book: com.slukhayka.audiobooks.data.db.AudiobookEntity?, val work: WorkEntity?) {
    val key: String get() = work?.id ?: requireNotNull(book).let { owned -> owned.workId ?: owned.mergeKey.ifBlank { owned.id } }
    val position: Int? get() = work?.seriesIndex ?: book?.seriesIndex
    val title: String get() = work?.title ?: book!!.title
}
