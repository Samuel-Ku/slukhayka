package com.slukhayka.audiobooks.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import com.slukhayka.audiobooks.ui.theme.PaperInkType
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
fun CatalogOverviewModeBar(
    catalog: Boolean,
    workCount: Int?,
    onSelect: (Boolean) -> Unit,
    inRail: Boolean = false,
) {
    val collectionsCaption = stringResource(R.string.catalog1826_collections)
    val catalogCaption = if (workCount == null) stringResource(R.string.catalog1826_all_books)
        else stringResource(R.string.catalog1826_all_books_count, workCount)
    val compactCatalogCaption = if (workCount == null) stringResource(R.string.catalog1826_catalog_short)
        else stringResource(R.string.catalog1826_catalog_short_count, workCount)
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val labelStyle = PaperInkType.BodyStrong
    Surface(color = Color.Transparent, contentColor = MaterialTheme.colorScheme.onBackground) {
        BoxWithConstraints(
            if (inRail) Modifier else Modifier.fillMaxWidth().padding(horizontal = PaperInkDimens.SpacePage).padding(top = PaperInkDimens.SpaceMd, bottom = PaperInkDimens.SpaceXs)
        ) {
            // Reserve the same width for either state so the routes never jump on selection.
            fun captionWidth(caption: String) = with(density) {
                textMeasurer.measure(caption, style = labelStyle, maxLines = 1, softWrap = false).size.width.toDp()
            } + 16.dp
            val collectionsWidth = captionWidth(collectionsCaption)
            val catalogWidth = captionWidth(catalogCaption)
            val useRow = collectionsWidth + catalogWidth + 8.dp <= maxWidth
            val visibleCatalogCaption = if (catalogWidth <= maxWidth) catalogCaption else compactCatalogCaption
            @Composable
            fun ModeTab(selected: Boolean, caption: String, fullCaption: String, tag: String,
                        modifier: Modifier, action: () -> Unit) {
                Box(
                    modifier = modifier
                        .testTag(tag)
                        .selectable(selected, role = Role.Tab, onClick = action)
                        .heightIn(min = PaperInkDimens.TouchTarget)
                        .semantics { if (caption != fullCaption) contentDescription = fullCaption },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = caption,
                        style = labelStyle,
                        color = if (selected) MaterialTheme.colorScheme.onSurface
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = PaperInkDimens.SpaceSm),
                    )
                    if (selected) {
                        HorizontalDivider(
                            modifier = Modifier.align(Alignment.BottomCenter),
                            thickness = 2.dp,
                            color = MaterialTheme.colorScheme.tertiary,
                        )
                    }
                }
            }
            if (useRow) {
                Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ModeTab(!catalog, collectionsCaption, collectionsCaption, "overview_mode_collections",
                        Modifier.width(collectionsWidth)) { onSelect(false) }
                    ModeTab(catalog, catalogCaption, catalogCaption, "overview_mode_catalog",
                        Modifier.width(catalogWidth)) { onSelect(true) }
                }
            } else {
                Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    ModeTab(!catalog, collectionsCaption, collectionsCaption, "overview_mode_collections",
                        Modifier.fillMaxWidth()) { onSelect(false) }
                    ModeTab(catalog, visibleCatalogCaption, catalogCaption, "overview_mode_catalog",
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
            val tag = when (label) {
                R.string.catalog1826_authors -> "authors"
                R.string.catalog1826_series -> "series"
                R.string.catalog1826_languages -> "languages"
                else -> "genres"
            }
            TextButton(
                onClick = action,
                modifier = Modifier.heightIn(min = PaperInkDimens.TouchTarget).testTag("catalog_browse_$tag"),
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
                contentPadding = PaddingValues(horizontal = 6.dp),
            ) {
                Text(stringResource(label), style = PaperInkType.RowTitle, maxLines = 1)
            }
        }
    }
}

/**
 * Spec slk-20261202-371b33 — catalog language names render in the CURRENT App
 * Locale (same dimension as [contentLanguageDisplayName]), never in the content
 * language's own locale. Pure over an explicit [locale] so the fallback rule is
 * JVM-testable.
 */
fun catalogLanguageDisplayName(tag: String, locale: java.util.Locale): String {
    val name = java.util.Locale.forLanguageTag(tag).getDisplayLanguage(locale)
    if (name.isBlank() || name.equals(tag, ignoreCase = true)) return tag
    return name.replaceFirstChar { it.titlecase(locale) }
}

/** The label a catalog-language chip/summary shows for [tag] in the App Locale. */
@Composable
internal fun catalogLanguageLabel(tag: String): String = when (tag) {
    "uk" -> stringResource(R.string.content_language_uk)
    "en" -> stringResource(R.string.content_language_en)
    else -> catalogLanguageDisplayName(tag, androidx.compose.ui.platform.LocalConfiguration.current.locales[0])
}
