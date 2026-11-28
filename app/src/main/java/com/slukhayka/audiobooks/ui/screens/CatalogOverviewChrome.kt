package com.slukhayka.audiobooks.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.shape.RoundedCornerShape
import com.slukhayka.audiobooks.ui.theme.AppDimens
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.ui.theme.PaperInkDimens

@Composable
fun CatalogOverviewModeBar(catalog: Boolean, workCount: Int?, onSelect: (Boolean) -> Unit) {
    Surface(color = MaterialTheme.colorScheme.background) {
        Row(Modifier.fillMaxWidth().padding(horizontal = PaperInkDimens.SpacePage), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(shape = RoundedCornerShape(AppDimens.RadiusPill), selected = !catalog, onClick = { onSelect(false) },
                label = { Text(stringResource(R.string.catalog1826_collections), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("overview_mode_collections"))
            FilterChip(shape = RoundedCornerShape(AppDimens.RadiusPill), selected = catalog, onClick = { onSelect(true) },
                label = { Text(if (workCount == null) stringResource(R.string.catalog1826_all_books)
                    else stringResource(R.string.catalog1826_all_books_count, workCount), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("overview_mode_catalog"))
        }
    }
}

@Composable
fun CatalogBrowseMap(onGenres: () -> Unit, onAuthors: () -> Unit, onSeries: () -> Unit, onLanguages: () -> Unit) {
    val routes = listOf(R.string.catalog1826_genres to onGenres, R.string.catalog1826_authors to onAuthors,
        R.string.catalog1826_series to onSeries, R.string.catalog1826_languages to onLanguages)
    LazyRow(Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = PaperInkDimens.SpacePage), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(routes) { (label, action) ->
            TextButton(onClick = action, modifier = Modifier.testTag("catalog_browse_${when (label) { R.string.catalog1826_authors -> "authors"; R.string.catalog1826_series -> "series"; R.string.catalog1826_languages -> "languages"; else -> "genres" }}"), contentPadding = PaddingValues(horizontal = 4.dp)) { Text(stringResource(label), maxLines = 1) }
        }
    }
}

internal fun catalogLanguageLabel(tag: String): String {
    val locale = java.util.Locale.forLanguageTag(tag)
    return locale.getDisplayLanguage(locale).takeIf { it.isNotBlank() } ?: tag
}
