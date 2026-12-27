package com.slukhayka.audiobooks.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import com.slukhayka.audiobooks.data.catalog.CatalogSeries
import com.slukhayka.audiobooks.ui.MainViewModel
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.ui.icons.PaperInkIcons
import com.slukhayka.audiobooks.ui.components.EmptyState
import com.slukhayka.audiobooks.ui.components.IndexScreenScaffold
import com.slukhayka.audiobooks.ui.theme.*

/**
 * spec-28 (#189) — the «Серії» index: every series aggregated from the
 * catalogue sections (the «Цикли» row), deduplicated by URL. Pushed from the
 * Огляд nav row; tapping a series opens the existing series page
 * ([SeriesScreen]) with its books and universe context. No new data source —
 * the screen only indexes what the catalogue parser already produces.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SeriesIndexScreen(
    viewModel: MainViewModel,
    onBackClick: () -> Unit,
    onSeriesClick: (CatalogSeries) -> Unit,
    restoreFocusSeriesUrl: String? = null,
    onSeriesFocusRestored: (String) -> Unit = {},
    gridState: LazyGridState = rememberLazyGridState()
) {
    val loadState by viewModel.seriesIndexState.collectAsState()
    val series = loadState.items
    val shelfTitle by viewModel.seriesShelfTitle.collectAsState()

    // spec-28 (#202): the chrome is the shared index scaffold — title, back
    // arrow, insets and container colour live in one place; only the content
    // differs per screen.
    // v1.4 E6 (ADR-0033): the honest count rides the scaffold's subtitle
    // (R10), never a free-standing list row.
    IndexScreenScaffold(
        title = shelfTitle ?: stringResource(R.string.series_index_title),
        onBackClick = onBackClick,
        subtitle = pluralStringResource(R.plurals.series_count, series.size, series.size)
    ) { padding ->
        SeriesIndexContent(
            series = series,
            onSeriesClick = onSeriesClick,
            restoreFocusSeriesUrl = restoreFocusSeriesUrl,
            onSeriesFocusRestored = onSeriesFocusRestored,
            gridState = gridState,
            isLoading = loadState.isLoading,
            failed = loadState.failed,
            onRetry = if (loadState.canRetry) viewModel::retrySeriesIndex else null,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        )
    }
}

/**
 * The «Серії» index body: one text row per series
 * under a count line, or a no-series placeholder. Public and stateless (pure
 * `@Composable` inputs — no ViewModel) so the snapshot seam pins both the
 * populated grid and the empty state from fixture data.
 */
@Composable
fun SeriesIndexContent(
    series: List<CatalogSeries>,
    onSeriesClick: (CatalogSeries) -> Unit,
    modifier: Modifier = Modifier,
    restoreFocusSeriesUrl: String? = null,
    onSeriesFocusRestored: (String) -> Unit = {},
    gridState: LazyGridState = rememberLazyGridState(),
    isLoading: Boolean = false,
    failed: Boolean = false,
    onRetry: (() -> Unit)? = null
) {
    val loadingLabel = stringResource(R.string.secondary_loading)
    val errorLabel = stringResource(R.string.secondary_state_error)
    val retryLabel = stringResource(R.string.home_search_retry)
    val sectionLabel = stringResource(R.string.series_index_title)
    val describe: androidx.compose.ui.semantics.SemanticsPropertyReceiver.() -> Unit = {
        when {
            isLoading -> {
                stateDescription = loadingLabel
                progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate
            }
            failed -> stateDescription = errorLabel
        }
        if (!isLoading && onRetry != null) {
            customActions = listOf(CustomAccessibilityAction(retryLabel) { onRetry(); true })
        }
    }
    val tagged = modifier.testTag("series_index_screen")
    val statusModifier = if (series.isEmpty() && (isLoading || failed)) tagged.clearAndSetSemantics {
        contentDescription = sectionLabel
        describe()
    } else tagged.semantics(properties = describe)
    if (series.isEmpty()) {
        // No-series state: the shared index placeholder, never a crash — the
        // catalogue may simply not have synced yet (spec-28 #202). v1.4 E6
        // (#575): the placeholder is chrome, so it comes from the resources
        // and the English run is clean.
        EmptyState(
            icon = PaperInkIcons.Book,
            title = stringResource(R.string.series_index_empty),
            body = "",
            modifier = statusModifier
        )
        return
    }

    val returnFocusRequester = remember { FocusRequester() }
    LaunchedEffect(restoreFocusSeriesUrl, series) {
        val url = restoreFocusSeriesUrl ?: return@LaunchedEffect
        val seriesIndex = series.indexOfFirst { it.key == url }
        if (seriesIndex < 0) return@LaunchedEffect
        // The count moved into the scaffold's subtitle (v1.4 E6); cards
        // start at item zero now.
        gridState.scrollToItem(seriesIndex)
        withFrameNanos { }
        if (runCatching { returnFocusRequester.requestFocus() }.getOrDefault(false)) {
            onSeriesFocusRestored(url)
        }
    }

    LazyVerticalGrid(
        // A single column keeps long names legible while preserving the saved grid position.
        columns = GridCells.Fixed(1),
        state = gridState,
        modifier = statusModifier,
        contentPadding = PaddingValues(
            start = PaperInkDimens.SpacePage, end = PaperInkDimens.SpacePage,
            top = 8.dp, bottom = AppDimens.SpaceAboveMiniPlayer,
        ),
    ) {
        items(series, key = { it.key }) { entry ->
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth()
                        .testTag("catalog_series_${entry.key.hashCode()}")
                        .then(if (entry.key == restoreFocusSeriesUrl) Modifier.focusRequester(returnFocusRequester) else Modifier)
                        .clickable(role = Role.Button) { onSeriesClick(entry) }
                        .heightIn(min = 68.dp)
                        .padding(vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(entry.title, style = PaperInkType.Body)
                        entry.workCount?.let {
                            Text(stringResource(R.string.catalog1826_work_count, it),
                                style = PaperInkType.Meta, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Icon(PaperInkIcons.ChevronRight, contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f))
            }
        }
    }
}
