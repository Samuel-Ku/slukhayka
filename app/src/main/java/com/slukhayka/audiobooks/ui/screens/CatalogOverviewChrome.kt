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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.ui.theme.PaperInkDimens

@Composable
fun CatalogOverviewModeBar(catalog: Boolean, workCount: Int?, onSelect: (Boolean) -> Unit) {
    val collectionsCaption = stringResource(R.string.catalog1826_collections)
    val catalogCaption = if (workCount == null) stringResource(R.string.catalog1826_all_books)
        else stringResource(R.string.catalog1826_all_books_count, workCount)
    val compactCatalogCaption = if (workCount == null) stringResource(R.string.catalog1826_catalog_short)
        else stringResource(R.string.catalog1826_catalog_short_count, workCount)
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val labelStyle = MaterialTheme.typography.labelLarge
    Surface(color = MaterialTheme.colorScheme.background) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = PaperInkDimens.SpacePage)) {
            // Include chip padding and a small rounding allowance in the measured widths.
            fun captionWidth(caption: String) = with(density) {
                textMeasurer.measure(caption, style = labelStyle, maxLines = 1, softWrap = false).size.width.toDp()
            } + 36.dp
            val collectionsWidth = captionWidth(collectionsCaption)
            val catalogWidth = captionWidth(catalogCaption)
            val useRow = collectionsWidth + catalogWidth + 8.dp <= maxWidth
            val visibleCatalogCaption = if (catalogWidth <= maxWidth) catalogCaption else compactCatalogCaption
            @Composable
            fun modeChip(selected: Boolean, caption: String, fullCaption: String, tag: String,
                         modifier: Modifier, action: () -> Unit) {
                FilterChip(
                    shape = RoundedCornerShape(AppDimens.RadiusPill),
                    selected = selected,
                    onClick = action,
                    label = { Text(caption, style = labelStyle, maxLines = 1, softWrap = false) },
                    modifier = modifier.heightIn(min = 48.dp).testTag(tag).semantics {
                        if (caption != fullCaption) contentDescription = fullCaption
                    },
                )
            }
            if (useRow) {
                val extra = (maxWidth - collectionsWidth - catalogWidth - 8.dp) / 2
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    modeChip(!catalog, collectionsCaption, collectionsCaption, "overview_mode_collections",
                        Modifier.width(collectionsWidth + extra)) { onSelect(false) }
                    modeChip(catalog, catalogCaption, catalogCaption, "overview_mode_catalog",
                        Modifier.width(catalogWidth + extra)) { onSelect(true) }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    modeChip(!catalog, collectionsCaption, collectionsCaption, "overview_mode_collections",
                        Modifier.fillMaxWidth()) { onSelect(false) }
                    modeChip(catalog, visibleCatalogCaption, catalogCaption, "overview_mode_catalog",
                        Modifier.fillMaxWidth()) { onSelect(true) }
                }
            }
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

/**
 * Spec: catalog language names render in the CURRENT App Locale (the same
 * dimension as [contentLanguageDisplayName]), not in the language's own locale.
 * Pure over an explicit [locale] so the rule is JVM-testable.
 */
fun catalogLanguageDisplayName(tag: String, locale: java.util.Locale = java.util.Locale.getDefault()): String {
    val name = java.util.Locale.forLanguageTag(tag).getDisplayLanguage(locale)
    return name.takeIf { it.isNotBlank() } ?: tag
}

/** Alias kept for the existing call sites and tests. */
fun catalogLanguageLabel(tag: String, locale: java.util.Locale = java.util.Locale.getDefault()): String =
    catalogLanguageDisplayName(tag, locale)
