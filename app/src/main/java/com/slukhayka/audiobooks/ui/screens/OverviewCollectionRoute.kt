package com.slukhayka.audiobooks.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.res.pluralStringResource
import com.slukhayka.audiobooks.ui.theme.AppDimens
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import com.slukhayka.audiobooks.data.catalog.SourceCatalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.slukhayka.audiobooks.ui.icons.PaperInkIcons
import com.slukhayka.audiobooks.ui.theme.PaperInkType
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.data.catalog.CatalogBook
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.merge.MergeKey
import com.slukhayka.audiobooks.data.source.GlobalSearchResult
import com.slukhayka.audiobooks.data.source.GlobalSearchSource
import com.slukhayka.audiobooks.data.source.sourceDisplayName
import com.slukhayka.audiobooks.data.source.sourceIdForUrl
import com.slukhayka.audiobooks.ui.components.AppSectionHeader

internal data class OverviewCollectionRoute(
    val title: String,
    val books: List<DiscoveryCollectionBook>,
    val onOpen: (DiscoveryCollectionBook) -> Unit,
    val workIds: Map<String, String> = emptyMap()
)

@Composable
internal fun OverviewShelfHeader(title: String, onShowAll: (() -> Unit)?, collapsedCount: Int? = null) {
    if (collapsedCount != null && onShowAll != null) {
        AppSectionHeader(
            title = title,
            modifier = Modifier
                .testTag("overview_see_all_$title")
                .clickable(role = Role.Button, onClickLabel = stringResource(R.string.catalog1826_see_all), onClick = onShowAll)
                .heightIn(min = AppDimens.TouchTarget),
            topPadding = AppDimens.SpaceSm,
            action = {
                Text(pluralStringResource(R.plurals.book_count, collapsedCount, collapsedCount), style = PaperInkType.Meta)
                Icon(PaperInkIcons.ChevronRight, contentDescription = null)
            },
        )
        return
    }
    if (onShowAll == null) {
        AppSectionHeader(title = title, topPadding = AppDimens.SpaceSection)
    } else {
        AppSectionHeader(title = title, topPadding = AppDimens.SpaceSection, action = {
            val label = stringResource(R.string.catalog1826_see_all)
            TextButton(
                onClick = onShowAll,
                modifier = Modifier.testTag("overview_see_all_$title").semantics { contentDescription = label },
            ) {
                val ink = MaterialTheme.colorScheme.onSurfaceVariant
                Text(stringResource(R.string.lib_filter_all), style = PaperInkType.Meta, color = ink)
                Icon(PaperInkIcons.ChevronRight, contentDescription = null, tint = ink)
            }
        })
    }
}

internal fun CatalogBook.discoveryResult() = GlobalSearchResult(
    title = title, author = author, narrator = narrator,
    catalogWorkId = workId?.takeIf(String::isNotBlank),
    mergeKey = mergeKey.ifBlank { MergeKey.keyFor(title, author) },
    coverImageUrl = coverImageUrl, durationSeconds = totalDurationSeconds.takeIf { it > 0 },
    sources = url.takeIf { it.isNotBlank() }?.let { link ->
        val sourceId = sourceIdForUrl(link)
        listOf(GlobalSearchSource(sourceId, sourceDisplayName(sourceId), link))
    }.orEmpty()
)

internal fun AudiobookEntity.discoveryResult() = GlobalSearchResult(
    title = title, author = author, narrator = narrator,
    mergeKey = mergeKey.ifBlank { MergeKey.keyFor(title, author) },
    coverImageUrl = coverImageUrl, durationSeconds = totalDurationSeconds.takeIf { it > 0 },
    catalogWorkId = workId?.takeIf(String::isNotBlank),
    sources = sourceUrl.takeIf { it.isNotBlank() }?.let { link ->
        val sourceId = sourceIdForUrl(link)
        listOf(GlobalSearchSource(sourceId, sourceDisplayName(sourceId), link, language = language))
    }.orEmpty(), language = language
)

@Composable
internal fun rememberCatalogueCollectionBooks(sourceCatalog: SourceCatalog, ids: List<String>): Map<String, DiscoveryCollectionBook> {
    val books by produceState<Map<String, DiscoveryCollectionBook>>(emptyMap(), sourceCatalog, ids) {
        val workIds = sourceCatalog.collectionWorkIds(ids)
        val cards = sourceCatalog.collectionCards(ids)
        val localByWork = sourceCatalog.narrationsForWorks(workIds.values.distinct())
        val keys = (ids + workIds.values).distinct()
        val genres = sourceCatalog.genresForCollection(keys)
        val editions = sourceCatalog.collectionEditionMetadata(keys)
        value = withContext(Dispatchers.Default) {
            val editionsByWork = editions.groupBy { it.workId }
            ids.mapNotNull { id ->
                val workId = workIds[id] ?: cards[id]?.catalogWorkId ?: return@mapNotNull null
                val local = localByWork[workId].orEmpty().firstOrNull { it.id == id } ?: localByWork[workId].orEmpty().firstOrNull()
                val card = cards[id] ?: local?.discoveryResult()?.copy(sources = emptyList(), catalogWorkId = workId) ?: return@mapNotNull null
                val signals = editionsByWork[workId].orEmpty()
                id to DiscoveryCollectionBook(card, memberKey = id, libraryBook = local, genres = genres[workId].orEmpty(),
                    languages = signals.mapNotNull { it.language?.takeIf(String::isNotBlank) }.toSet(),
                    editions = signals.map { DiscoveryCollectionEdition(it.editionId, it.language, it.durationSeconds, it.narrator) })
            }.toMap()
        }
    }
    return books
}
